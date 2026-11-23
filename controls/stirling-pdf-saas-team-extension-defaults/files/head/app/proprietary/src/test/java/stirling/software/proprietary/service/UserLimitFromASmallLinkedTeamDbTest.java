package stirling.software.proprietary.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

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
import stirling.software.proprietary.security.configuration.ee.KeygenLicenseVerifier.License;
import stirling.software.proprietary.security.configuration.ee.LicenseKeyChecker;
import stirling.software.proprietary.security.service.UserService;

import tools.jackson.databind.ObjectMapper;

/**
 * What a linked instance is allowed when the team it is linked to is smaller than the instance
 * itself, on a real database and against a real (local) SaaS endpoint.
 *
 * <p>Companion to {@link UserLimitFromLinkedTeamDbTest}, which covers a team larger than the free
 * allowance. Everything below the service is the production path; only the licence check and the
 * user count are stubbed.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
@Import({UserLimitFromASmallLinkedTeamDbTest.Beans.class, UserLicenseSettingsService.class})
class UserLimitFromASmallLinkedTeamDbTest {

    @Container
    static PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    /** Users an installation gets before it buys anything, and the floor under a linked team. */
    private static final int FREE_ALLOWANCE = 5;

    /** Body the stub SaaS returns for the entitlement call; swapped per test. */
    private static final AtomicReference<String> SAAS_BODY = new AtomicReference<>("{}");

    private static HttpServer saas;

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
        registry.add(
                "stirling.test.saas-base-url", UserLimitFromASmallLinkedTeamDbTest::saasBaseUrl);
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
                    exchange.sendResponseHeaders(200, body.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(body);
                    }
                });
        saas.start();
    }

    @Autowired private UserLicenseSettingsService service;
    @Autowired private DeviceCredentialStore credentialStore;
    @Autowired private EntitlementCache entitlementCache;

    @MockitoBean private UserService userService;
    @MockitoBean private LicenseKeyChecker licenseKeyChecker;

    @BeforeEach
    void linkedInstanceWithNoLicence() {
        when(licenseKeyChecker.getPremiumLicenseEnabledResult()).thenReturn(License.NORMAL);
        credentialStore.save("device-1", "secret-1", 42L);
        entitlementCache.invalidate();
    }

    /** An instance that has {@code existing} accounts already, then links to the cloud. */
    private void anInstanceHolding(int existing) {
        when(userService.getTotalUsersCount()).thenReturn((long) existing);
        service.initializeGrandfatheredCount();
    }

    private static String entitlementNaming(int licensedUsers) {
        return "{\"subscribed\":true,\"freeRemainingUnits\":0,\"periodSpendUnits\":0,"
                + "\"periodCapUnits\":null,\"state\":\"ENTITLED\",\"licensedUsers\":"
                + licensedUsers
                + "}";
    }

    @Test
    void aSoloCloudAccountDoesNotLockTheInstanceDownToItself() {
        anInstanceHolding(1);
        SAAS_BODY.set(entitlementNaming(1));

        assertEquals(
                FREE_ALLOWANCE,
                service.calculateMaxAllowedUsers(),
                "signing in to the cloud with a personal account must not cut a fresh"
                        + " installation's allowance to the one seat that account holds");
    }

    @Test
    void aTeamSmallerThanTheInstanceCannotEvictTheAccountsItAlreadyHas() {
        anInstanceHolding(12);
        SAAS_BODY.set(entitlementNaming(3));

        int allowed = service.calculateMaxAllowedUsers();

        assertTrue(
                allowed >= 12,
                "an instance with 12 accounts was told it may have "
                        + allowed
                        + ": linking must not put existing users over the limit");
    }

    @Test
    void aTeamBiggerThanTheInstanceStillSetsTheLimit() {
        anInstanceHolding(12);
        SAAS_BODY.set(entitlementNaming(25));

        assertEquals(
                25,
                service.calculateMaxAllowedUsers(),
                "a team bought for 25 users is still the number the instance honours");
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
