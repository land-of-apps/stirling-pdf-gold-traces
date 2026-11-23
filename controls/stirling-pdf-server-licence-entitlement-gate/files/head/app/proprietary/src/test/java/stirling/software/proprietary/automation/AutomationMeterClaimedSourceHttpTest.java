package stirling.software.proprietary.automation;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import stirling.software.proprietary.accountlink.EntitlementCache;
import stirling.software.proprietary.accountlink.EntitlementState;
import stirling.software.proprietary.accountlink.InstanceEntitlement;
import stirling.software.proprietary.accountlink.UsageMeterService;
import stirling.software.proprietary.billing.UnitCalcPolicy;
import stirling.software.proprietary.security.configuration.ee.DynamicLicenseService;
import stirling.software.proprietary.security.configuration.ee.KeygenLicenseVerifier.License;
import stirling.software.proprietary.security.configuration.ee.LicenseKeyChecker;

/**
 * What a browser-run automation is charged, driven over HTTP with the body the browser actually
 * sends. The run reports itself to the server after the fact, so the body is the only account of
 * what happened. These tests vary one thing, the kind of run the body claims, and watch whether the
 * report is costed and reaches the meter at all.
 *
 * <p>The instance has a synced allowance, so a run that is charged costs its inputs out before it
 * reaches the meter, and a run that is exempt does neither. On the base revision the body has no
 * such field and every report is charged, which is why the first test fails there and its recording
 * shows the old behaviour.
 */
class AutomationMeterClaimedSourceHttpTest {

    private LicenseKeyChecker licenceKey;
    private EntitlementCache entitlements;
    private ObjectProvider<UsageMeterService> meterProvider;
    private MockMvc mockMvc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void wire() {
        licenceKey = mock(LicenseKeyChecker.class);
        entitlements = mock(EntitlementCache.class);
        meterProvider = mock(ObjectProvider.class);
        when(entitlements.current()).thenReturn(Optional.of(synced()));
        when(meterProvider.getIfAvailable()).thenReturn(mock(UsageMeterService.class));

        AccountLinkAutomationRunBiller biller =
                new AccountLinkAutomationRunBiller(
                        entitlements, meterProvider, new DynamicLicenseService(licenceKey));
        ObjectProvider<AutomationRunBiller> billerProvider = mock(ObjectProvider.class);
        when(billerProvider.getIfAvailable()).thenReturn(biller);
        mockMvc =
                MockMvcBuilders.standaloneSetup(new AutomationMeterController(billerProvider))
                        .build();
    }

    @Test
    void aServerLicenceRunThatCallsItselfAnAutomateRunNeverReachesTheMeter() throws Exception {
        licensed(License.SERVER);

        report("\"AUTOMATE\"");

        verify(meterProvider, never()).getIfAvailable();
    }

    @Test
    void aServerLicenceRunThatCallsItselfAProcessorRunReachesTheMeter() throws Exception {
        licensed(License.SERVER);

        report("\"PROCESSOR\"");

        verify(meterProvider).getIfAvailable();
    }

    @Test
    void aRunThatNamesNoKindAtAllReachesTheMeter() throws Exception {
        licensed(License.SERVER);

        report(null);

        verify(meterProvider).getIfAvailable();
    }

    @Test
    void anOrdinaryLicenceReachesTheMeterWhateverTheRunCallsItself() throws Exception {
        licensed(License.NORMAL);

        report("\"AUTOMATE\"");

        verify(meterProvider).getIfAvailable();
    }

    @Test
    void anEnterpriseLicenceNeverReachesTheMeterWhateverTheRunCallsItself() throws Exception {
        licensed(License.ENTERPRISE);

        report("\"PROCESSOR\"");

        verify(meterProvider, never()).getIfAvailable();
    }

    /** A synced allowance, so a run that is charged actually costs its inputs out. */
    private static InstanceEntitlement synced() {
        LocalDateTime period = LocalDateTime.of(2026, 6, 1, 0, 0);
        return new InstanceEntitlement(
                true,
                0,
                0,
                100L,
                EntitlementState.OK,
                new UnitCalcPolicy(1, 1_048_576L, 1, 1000),
                period,
                period.plusMonths(1),
                null);
    }

    private void licensed(License installed) {
        when(licenceKey.premiumTier()).thenReturn(installed);
        when(licenceKey.getLicenseKeyResult()).thenReturn(installed);
    }

    /** The report a finished browser run posts: two input documents and, optionally, its kind. */
    private void report(String claimedSource) throws Exception {
        String body =
                "{\"automationName\":\"My run\",\"operations\":[\"compress\"],"
                        + "\"inputs\":[{\"pages\":3,\"bytes\":1000},{\"pages\":0,\"bytes\":2048}]"
                        + (claimedSource == null ? "" : ",\"source\":" + claimedSource)
                        + "}";
        mockMvc.perform(
                        post("/api/v1/automation/meter")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isAccepted());
    }
}
