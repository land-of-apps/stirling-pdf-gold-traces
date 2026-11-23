package stirling.software.proprietary.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.sun.net.httpserver.HttpServer;

import stirling.software.common.model.ApplicationProperties;
import stirling.software.proprietary.accountlink.AccountLinkClient;
import stirling.software.proprietary.accountlink.AccountLinkProperties;
import stirling.software.proprietary.accountlink.DeviceCredentialRepository;
import stirling.software.proprietary.accountlink.DeviceCredentialStore;
import stirling.software.proprietary.accountlink.EntitlementCache;
import stirling.software.proprietary.model.UserLicenseSettings;
import stirling.software.proprietary.security.configuration.ee.KeygenLicenseVerifier.License;
import stirling.software.proprietary.security.configuration.ee.LicenseKeyChecker;
import stirling.software.proprietary.security.repository.UserLicenseSettingsRepository;
import stirling.software.proprietary.security.service.UserService;

import tools.jackson.databind.ObjectMapper;

/**
 * How many user accounts a self-hosted instance may create, when that instance is linked to a SaaS
 * team, on a real database and against a real (local) SaaS endpoint.
 *
 * <p>Everything below the service is the production path: Postgres holds the licence settings and
 * the device credential, {@link AccountLinkClient} makes a real HTTP call and parses the real
 * response body, and {@link EntitlementCache} holds what came back. Only the licence check and the
 * user count are stubbed, because a genuine licence key cannot be minted in a test.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
@Import({UserLimitFromLinkedTeamDbTest.Beans.class, UserLicenseSettingsService.class})
class UserLimitFromLinkedTeamDbTest {

    @Container
    static PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    /** Body the stub SaaS returns for the entitlement call; swapped per test. */
    private static final AtomicReference<String> SAAS_BODY = new AtomicReference<>("{}");

    /** Status the stub SaaS answers with; 500 stands in for the SaaS side being unavailable. */
    private static final AtomicInteger SAAS_STATUS = new AtomicInteger(200);

    private static HttpServer saas;

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
        registry.add("stirling.test.saas-base-url", UserLimitFromLinkedTeamDbTest::saasBaseUrl);
    }

    static String saasBaseUrl() {
        startSaas();
        return "http://127.0.0.1:" + saas.getAddress().getPort();
    }

    static synchronized void startSaas() {
        if (saas != null) {
            return;
        }
        try {
            saas = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException("could not start the stub SaaS endpoint", e);
        }
        saas.createContext(
                "/api/v1/instance/entitlement",
                exchange -> {
                    byte[] body = SAAS_BODY.get().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(SAAS_STATUS.get(), body.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(body);
                    }
                });
        saas.start();
    }

    @Autowired private UserLicenseSettingsService service;
    @Autowired private UserLicenseSettingsRepository settingsRepository;
    @Autowired private DeviceCredentialStore credentialStore;
    @Autowired private EntitlementCache entitlementCache;

    @MockitoBean private UserService userService;
    @MockitoBean private LicenseKeyChecker licenseKeyChecker;

    @BeforeEach
    void linkedInstanceWithNoLicence() {
        when(userService.getTotalUsersCount()).thenReturn(0L);
        when(licenseKeyChecker.getPremiumLicenseEnabledResult()).thenReturn(License.NORMAL);
        credentialStore.save("device-1", "secret-1", 42L);
        service.initializeGrandfatheredCount();
        entitlementCache.invalidate();
    }

    @AfterEach
    void forgetTheEntitlement() {
        SAAS_STATUS.set(200);
        entitlementCache.invalidate();
    }

    private static String entitlement(String licensedUsersField) {
        return "{\"subscribed\":true,\"freeRemainingUnits\":0,\"periodSpendUnits\":0,"
                + "\"periodCapUnits\":null,\"state\":\"ENTITLED\""
                + licensedUsersField
                + "}";
    }

    @Test
    void theSeatsTheLinkedTeamPaidForBecomeTheUserLimit() {
        SAAS_BODY.set(entitlement(",\"licensedUsers\":25"));

        assertEquals(
                25,
                service.calculateMaxAllowedUsers(),
                "an instance linked to a 25-seat team should be allowed 25 user accounts");
    }

    @Test
    void aLicenceOutranksTheSeatsTheLinkedTeamPaidFor() {
        SAAS_BODY.set(entitlement(",\"licensedUsers\":25"));
        when(licenseKeyChecker.getPremiumLicenseEnabledResult()).thenReturn(License.ENTERPRISE);
        UserLicenseSettings settings = service.getOrCreateSettings();
        settings.setLicenseMaxUsers(3);
        settingsRepository.save(settings);

        assertEquals(
                3,
                service.calculateMaxAllowedUsers(),
                "a licence for 3 seats must win over the 25 the linked team was sold");
    }

    @Test
    void aLinkedTeamThatNamesNoSeatCountLeavesTheOldLimitAlone() {
        SAAS_BODY.set(entitlement(""));

        assertEquals(
                5,
                service.calculateMaxAllowedUsers(),
                "a SaaS reply with no seat count must fall back to the limit the instance had");
    }

    @Test
    void theSeatCountSurvivesTheSaasBecomingUnreachable() {
        SAAS_BODY.set(entitlement(",\"licensedUsers\":25"));
        service.calculateMaxAllowedUsers();

        SAAS_STATUS.set(500);
        entitlementCache.invalidate();

        assertEquals(
                25,
                service.calculateMaxAllowedUsers(),
                "an instance that cannot reach SaaS keeps the last seat count it was told");
    }

    @SpringBootConfiguration
    @EntityScan(
            basePackages = {
                "stirling.software.proprietary.model",
                "stirling.software.proprietary.security.model",
                "stirling.software.proprietary.accountlink"
            })
    @EnableJpaRepositories(
            basePackages = {
                "stirling.software.proprietary.security.repository",
                "stirling.software.proprietary.accountlink"
            })
    static class TestApp {}

    /**
     * The production beans of the linked-instance path, wired by Spring rather than by hand: the
     * service's constructor differs between the revisions under review, so the test must not name
     * its arguments.
     */
    static class Beans {

        @Bean
        ApplicationProperties applicationProperties() {
            return new ApplicationProperties();
        }

        @Bean
        AccountLinkProperties accountLinkProperties(
                @Value("${stirling.test.saas-base-url}") String baseUrl) {
            AccountLinkProperties properties = new AccountLinkProperties();
            properties.setEnabled(true);
            properties.setSaasBaseUrl(baseUrl);
            properties.setEntitlementCacheSeconds(300);
            properties.setRequestTimeoutSeconds(5);
            return properties;
        }

        @Bean
        AccountLinkClient accountLinkClient(AccountLinkProperties properties) {
            return new AccountLinkClient(properties, new ObjectMapper());
        }

        @Bean
        DeviceCredentialStore deviceCredentialStore(DeviceCredentialRepository repository) {
            return new DeviceCredentialStore(repository);
        }

        @Bean
        EntitlementCache entitlementCache(
                DeviceCredentialStore store,
                AccountLinkClient client,
                AccountLinkProperties properties) {
            return new EntitlementCache(store, client, properties);
        }
    }
}
