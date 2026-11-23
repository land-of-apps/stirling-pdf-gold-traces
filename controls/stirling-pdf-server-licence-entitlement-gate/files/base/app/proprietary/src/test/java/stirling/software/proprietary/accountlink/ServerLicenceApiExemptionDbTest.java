package stirling.software.proprietary.accountlink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockMultipartHttpServletRequest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;

import stirling.software.common.annotations.AutoJobPostMapping;
import stirling.software.common.util.TempFileManager;
import stirling.software.proprietary.security.configuration.ee.DynamicLicenseService;
import stirling.software.proprietary.security.configuration.ee.KeygenLicenseVerifier.License;
import stirling.software.proprietary.security.configuration.ee.LicenseKeyChecker;
import stirling.software.proprietary.security.model.ApiKeyAuthenticationToken;
import stirling.software.proprietary.security.model.User;

/**
 * Which calls a self-hosted server pays for, decided by the real gate and the real request boundary
 * over a real (H2) local ledger. The server is not linked to a hosted team, so the ledger the tests
 * read is the local monthly grant that every unlinked instance gets.
 *
 * <p>The tests are written to the head revision's stated behaviour. On the base revision the two
 * that describe the Server licence exemption fail, and their recordings show the old behaviour,
 * which is the point of recording them on both branches.
 */
@DataJpaTest
class ServerLicenceApiExemptionDbTest {

    private static final String TOOL_PATH = "/api/v1/general/merge";
    private static final String POLICY_RUN_PATH = "/api/v1/policies/run";
    private static final String AI_TOOL_PATH = "/api/v1/ai/tools/summarize";

    @Autowired private FreeTierPeriodRepository periods;
    @Autowired private FreeTierUsageCounterRepository counters;
    @Autowired private MeteredInputSignatureRepository signatures;

    private LicenseKeyChecker licenceKey;
    private DeviceCredentialStore credentials;
    private EntitlementCache entitlements;
    private LocalUsageService localUsage;
    private ObjectProvider<UsageMeterService> meterProvider;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void wire() {
        licenceKey = mock(LicenseKeyChecker.class);
        credentials = mock(DeviceCredentialStore.class);
        entitlements = mock(EntitlementCache.class);
        localUsage = mock(LocalUsageService.class);
        meterProvider = mock(ObjectProvider.class);
        when(credentials.isLinked()).thenReturn(false);
        when(entitlements.current()).thenReturn(Optional.empty());
        when(meterProvider.getIfAvailable()).thenReturn(null);
    }

    @AfterEach
    void clearAuth() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aServerLicenceApiToolCallWritesNothingToTheLocalLedger() {
        licensed(License.SERVER);
        FreeTierUsageService ledger = ledgerWithGrant(1000);
        withApiKey();

        boolean allowed = handle(interceptor(ledger), TOOL_PATH);

        assertThat(allowed).isTrue();
        assertThat(ledger.balance().usedUnits()).isZero();
    }

    @Test
    void aServerLicenceApiToolCallIsStillServedOnceTheGrantIsSpent() {
        licensed(License.SERVER);
        FreeTierUsageService ledger = ledgerWithGrant(0);
        withApiKey();

        assertThat(handle(interceptor(ledger), TOOL_PATH)).isTrue();
    }

    @Test
    void aServerLicenceProcessorRunIsStillRefusedOnceTheGrantIsSpent() {
        licensed(License.SERVER);
        FreeTierUsageService ledger = ledgerWithGrant(0);
        withApiKey();

        assertThat(handle(interceptor(ledger), POLICY_RUN_PATH)).isFalse();
    }

    @Test
    void aServerLicenceAiToolCallIsStillRefusedOnceTheGrantIsSpent() {
        licensed(License.SERVER);
        FreeTierUsageService ledger = ledgerWithGrant(0);
        withApiKey();

        assertThat(handle(interceptor(ledger), AI_TOOL_PATH)).isFalse();
    }

    /**
     * A team allowance can raise the tier the server reports without a Server key ever being
     * installed. The exemption is meant to follow the installed key, so this call is still paid
     * for.
     */
    @Test
    void aTeamAllowanceThatRaisesTheTierIsNotAnInstalledServerLicence() {
        when(licenceKey.premiumTier()).thenReturn(License.SERVER);
        when(licenceKey.getLicenseKeyResult()).thenReturn(License.NORMAL);
        FreeTierUsageService ledger = ledgerWithGrant(0);
        withApiKey();

        assertThat(handle(interceptor(ledger), TOOL_PATH)).isFalse();
    }

    @Test
    void anOrdinaryLicenceApiToolCallIsStillRefusedOnceTheGrantIsSpent() {
        licensed(License.NORMAL);
        FreeTierUsageService ledger = ledgerWithGrant(0);
        withApiKey();

        assertThat(handle(interceptor(ledger), TOOL_PATH)).isFalse();
    }

    /** Nobody signed in with an API key: an interactive tool call, free on every licence. */
    @Test
    void anInteractiveToolCallIsFreeAndWritesNothingOnAServerLicence() {
        licensed(License.SERVER);
        FreeTierUsageService ledger = ledgerWithGrant(1000);

        assertThat(handle(interceptor(ledger), TOOL_PATH)).isTrue();
        assertThat(ledger.balance().usedUnits()).isZero();
    }

    private void licensed(License installed) {
        when(licenceKey.premiumTier()).thenReturn(installed);
        when(licenceKey.getLicenseKeyResult()).thenReturn(installed);
    }

    private FreeTierUsageService ledgerWithGrant(long grantUnits) {
        AccountLinkProperties properties = new AccountLinkProperties();
        properties.setFreeTierUnits(grantUnits);
        return new FreeTierUsageService(periods, counters, signatures, properties);
    }

    private InstanceEntitlementInterceptor interceptor(FreeTierUsageService ledger) {
        AccountLinkProperties properties = new AccountLinkProperties();
        properties.setEnabled(true);
        InstanceEntitlementGate gate =
                new InstanceEntitlementGate(
                        properties,
                        credentials,
                        entitlements,
                        localUsage,
                        ledger,
                        new DynamicLicenseService(licenceKey));
        return new InstanceEntitlementInterceptor(
                gate, entitlements, meterProvider, ledger, mock(TempFileManager.class));
    }

    /** One request through the boundary: the gate decides, then the meter is given its chance. */
    private boolean handle(InstanceEntitlementInterceptor interceptor, String path) {
        MockMultipartHttpServletRequest request = new MockMultipartHttpServletRequest();
        request.setRequestURI(path);
        request.addFile(
                new MockMultipartFile(
                        "fileInput", "doc.bin", "application/octet-stream", "x".getBytes()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean allowed;
        try {
            allowed = interceptor.preHandle(request, response, toolHandler());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        if (allowed) {
            interceptor.afterCompletion(request, response, toolHandler(), null);
        }
        return allowed;
    }

    private static void withApiKey() {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new ApiKeyAuthenticationToken(
                                new User(),
                                "test-api-key",
                                List.of(new SimpleGrantedAuthority("ROLE_API"))));
    }

    private static HandlerMethod toolHandler() {
        try {
            Method m = Fixture.class.getDeclaredMethod("tool");
            return new HandlerMethod(new Fixture(), m);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    static class Fixture {
        @AutoJobPostMapping(value = "/tool", resourceWeight = 1)
        public void tool() {}
    }

    @SpringBootConfiguration
    @AutoConfigurationPackage
    static class TestApp {}
}
