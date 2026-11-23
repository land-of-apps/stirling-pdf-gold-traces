package stirling.software.proprietary.accountlink;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockMultipartHttpServletRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import stirling.software.common.model.ApplicationProperties;
import stirling.software.common.service.LicenseServiceInterface;
import stirling.software.common.util.TempFileManager;
import stirling.software.common.util.TempFileRegistry;

/**
 * What an Enterprise-licensed self-hosted instance leaves behind in its own database when it does
 * billable work, and what that spending means once the licence stops being Enterprise.
 *
 * <p>The gate, the interceptor and the local ledger are the production beans, and the ledger's
 * upsert, its {@code SUM} and its unique constraint run against a real Postgres rather than an
 * in-memory database. Only the licence check is stubbed, since a real licence key cannot be minted
 * in a test, and the cloud meter and entitlement cache are absent because an unlinked instance
 * never reaches them.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(EnterpriseUsageLedgerDbTest.Beans.class)
class EnterpriseUsageLedgerDbTest {

    @Container
    static PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    /** The whole monthly allowance of an unlicensed instance in this fixture. */
    private static final long GRANT_UNITS = 3;

    /** Whether the stub licence reads as Enterprise; swapped inside a test. */
    private static final AtomicBoolean ENTERPRISE = new AtomicBoolean(true);

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
    }

    @Autowired private InstanceEntitlementInterceptor interceptor;
    @Autowired private InstanceEntitlementGate gate;
    @Autowired private FreeTierUsageService localLedger;
    @Autowired private FreeTierUsageCounterRepository counters;
    @Autowired private FreeTierPeriodRepository periods;

    @MockitoBean private EntitlementCache entitlementCache;
    @MockitoBean private LocalUsageService localUsageService;

    @BeforeEach
    void anEnterpriseInstanceThatIsNotLinked() {
        ENTERPRISE.set(true);
    }

    @AfterEach
    void emptyTheLedger() {
        counters.deleteAll();
        periods.deleteAll();
    }

    /** One successful billable request, as the interceptor sees it: a one-unit document. */
    private void aBillableRequestSucceeds() throws Exception {
        MockMultipartHttpServletRequest request = new MockMultipartHttpServletRequest();
        request.setMethod("POST");
        request.setRequestURI("/api/v1/ai/tools/summarise");
        request.addFile(new MockMultipartFile("file", "doc.txt", "text/plain", new byte[] {1, 2}));
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(
                interceptor.preHandle(request, response, new Object()),
                "an Enterprise instance must never be turned away from billable work");
        interceptor.afterCompletion(request, response, new Object(), null);
    }

    @Test
    void enterpriseWorkIsWrittenIntoTheInstancesOwnLedger() throws Exception {
        aBillableRequestSucceeds();

        assertEquals(
                1,
                localLedger.balance().usedUnits(),
                "the work an Enterprise instance did should be recorded locally");
    }

    @Test
    void everyEnterpriseRequestIsCounted() throws Exception {
        aBillableRequestSucceeds();
        aBillableRequestSucceeds();
        aBillableRequestSucceeds();

        assertEquals(
                3,
                localLedger.balance().usedUnits(),
                "three requests should cost three units, not one");
        assertEquals(
                1, counters.count(), "the three should share one row per category, not three rows");
    }

    @Test
    void whatEnterpriseSpentIsStillSpentWhenTheLicenceLapses() throws Exception {
        for (int request = 0; request < GRANT_UNITS; request++) {
            aBillableRequestSucceeds();
        }

        ENTERPRISE.set(false);

        assertFalse(
                gate.evaluate(true).allowed(),
                "once the licence stops being Enterprise the instance is held to a free allowance"
                        + " its Enterprise work has already spent");
        assertEquals(
                GateDecision.Reason.FREE_TIER_EXHAUSTED,
                gate.evaluate(true).reason(),
                "and the reason it is given is that the free allowance is gone");
    }

    @Test
    void twoRequestsFinishingAtTheSameMomentAreBothCounted() throws Exception {
        CountDownLatch startTogether = new CountDownLatch(1);
        CountDownLatch bothDone = new CountDownLatch(2);
        for (int worker = 0; worker < 2; worker++) {
            new Thread(
                            () -> {
                                try {
                                    startTogether.await();
                                    aBillableRequestSucceeds();
                                } catch (Exception e) {
                                    throw new IllegalStateException(e);
                                } finally {
                                    bothDone.countDown();
                                }
                            })
                    .start();
        }
        startTogether.countDown();
        assertTrue(bothDone.await(30, TimeUnit.SECONDS), "both requests should have finished");

        assertEquals(
                2,
                localLedger.balance().usedUnits(),
                "neither request's unit should be lost to the other's write");
    }

    @Test
    void aManualToolCostsAnEnterpriseInstanceNothing() throws Exception {
        MockMultipartHttpServletRequest request = new MockMultipartHttpServletRequest();
        request.setMethod("POST");
        request.setRequestURI("/api/v1/general/rotate-pdf");
        request.addFile(new MockMultipartFile("file", "doc.txt", "text/plain", new byte[] {1, 2}));
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request, response, new Object()));
        interceptor.afterCompletion(request, response, new Object(), null);

        assertEquals(
                0,
                localLedger.balance().usedUnits(),
                "a tool a person drives by hand is free and must leave the ledger alone");
    }

    @SpringBootConfiguration
    @EntityScan(basePackages = "stirling.software.proprietary.accountlink")
    @EnableJpaRepositories(basePackages = "stirling.software.proprietary.accountlink")
    static class TestApp {}

    /** The production gate, interceptor and ledger, wired by Spring rather than by hand. */
    static class Beans {

        @Bean
        AccountLinkProperties accountLinkProperties() {
            AccountLinkProperties properties = new AccountLinkProperties();
            properties.setEnabled(true);
            properties.setFreeTierUnits(GRANT_UNITS);
            return properties;
        }

        @Bean
        LicenseServiceInterface licenseService() {
            return new LicenseServiceInterface() {
                @Override
                public String getLicenseTypeName() {
                    return ENTERPRISE.get() ? "ENTERPRISE" : "NORMAL";
                }

                @Override
                public boolean isRunningProOrHigher() {
                    return ENTERPRISE.get();
                }

                @Override
                public boolean isRunningEE() {
                    return ENTERPRISE.get();
                }
            };
        }

        @Bean
        DeviceCredentialStore deviceCredentialStore(DeviceCredentialRepository repository) {
            return new DeviceCredentialStore(repository);
        }

        @Bean
        FreeTierUsageService freeTierUsageService(
                FreeTierPeriodRepository periods,
                FreeTierUsageCounterRepository counters,
                MeteredInputSignatureRepository signatures,
                AccountLinkProperties properties) {
            return new FreeTierUsageService(periods, counters, signatures, properties);
        }

        @Bean
        InstanceEntitlementGate instanceEntitlementGate(
                AccountLinkProperties properties,
                DeviceCredentialStore credentialStore,
                EntitlementCache entitlementCache,
                AccountLinkSyncStateRepository syncStates,
                LocalUsageService localUsageService,
                FreeTierUsageService freeTierUsageService,
                LicenseServiceInterface licenseService) {
            return new InstanceEntitlementGate(
                    properties,
                    credentialStore,
                    entitlementCache,
                    syncStates,
                    localUsageService,
                    freeTierUsageService,
                    licenseService);
        }

        @Bean
        TempFileManager tempFileManager() {
            return new TempFileManager(new TempFileRegistry(), new ApplicationProperties());
        }

        @Bean
        InstanceEntitlementInterceptor instanceEntitlementInterceptor(
                InstanceEntitlementGate gate,
                EntitlementCache entitlementCache,
                ObjectProvider<UsageMeterService> meterProvider,
                FreeTierUsageService freeTierUsageService,
                TempFileManager tempFileManager) {
            return new InstanceEntitlementInterceptor(
                    gate, entitlementCache, meterProvider, freeTierUsageService, tempFileManager);
        }
    }
}
