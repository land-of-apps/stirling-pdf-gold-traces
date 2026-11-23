package stirling.software.saas.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.filter.CorsFilter;

import stirling.software.common.model.ApplicationProperties;
import stirling.software.proprietary.security.service.ApiKeyAuthenticationService;
import stirling.software.proprietary.security.service.TeamService;
import stirling.software.proprietary.security.service.UserService;
import stirling.software.saas.service.SaasTeamService;
import stirling.software.saas.service.SupabaseUserService;

/**
 * The cross-origin decision as a browser meets it: the rules {@link SupabaseSecurityConfig} builds,
 * run through Spring's own {@link CorsFilter}, which is what the security chain installs. The
 * existing tests read the rule objects back and inspect them. These send requests and read the
 * answer: which {@code Access-Control-Allow-*} headers come back, whether credentials are allowed,
 * and whether the request is refused outright.
 *
 * <p>The operator's allow-list is set explicitly so the test does not depend on the built-in
 * default origins. A linked self-hosted instance sits on an origin no allow-list could contain.
 */
@ExtendWith(MockitoExtension.class)
class LinkedInstanceCorsFilterTest {

    private static final String PORTAL = "https://portal.example.test";
    private static final String SELF_HOSTED = "http://54.175.155.236:7779";
    private static final String WALLET = "/api/v1/payg/wallet";
    private static final String DOCUMENTS = "/api/v1/proprietary/ui-data/documents";

    @Mock private UserService userService;
    @Mock private TeamService teamService;
    @Mock private SupabaseUserService supabaseUserService;
    @Mock private SaasTeamService saasTeamService;
    @Mock private ApiKeyAuthenticationService apiKeyAuthenticationService;

    @Test
    void aLinkedInstanceOnAnUnknownOriginMayReadItsWallet() throws Exception {
        MockHttpServletResponse response = send(filter(true), get(WALLET, SELF_HOSTED));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isEqualTo("*");
        assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)).isNull();
    }

    @Test
    void thePortalOnAnAllowListedOriginKeepsItsCredentialsOnALinkedInstancePath()
            throws Exception {
        MockHttpServletResponse response = send(filter(true), get(WALLET, PORTAL));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isEqualTo(PORTAL);
        assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS))
                .isEqualTo("true");
    }

    @Test
    void thePortalsPreflightWithItsBrowserIdHeaderIsAcceptedOnALinkedInstancePath()
            throws Exception {
        MockHttpServletResponse response =
                send(filter(true), preflight(WALLET, PORTAL, "GET", "X-Browser-Id"));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isEqualTo(PORTAL);
        assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS))
                .containsIgnoringCase("X-Browser-Id");
    }

    @Test
    void aLinkedInstancesPreflightIsAcceptedWithoutCredentials() throws Exception {
        MockHttpServletResponse response =
                send(filter(true), preflight(WALLET, SELF_HOSTED, "PATCH", "Authorization"));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isEqualTo("*");
        assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)).isNull();
    }

    @Test
    void aLinkedInstanceMayNotSendThePortalsBrowserIdHeader() throws Exception {
        MockHttpServletResponse response =
                send(filter(true), preflight(WALLET, SELF_HOSTED, "GET", "X-Browser-Id"));

        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void anUnknownOriginIsRefusedOffTheLinkedInstancePaths() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(true).doFilter(get(DOCUMENTS, SELF_HOSTED), response, chain);

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void aRequestWithoutAnOriginIsNotACrossOriginRequest() throws Exception {
        MockHttpServletResponse response =
                send(filter(true), new MockHttpServletRequest("GET", WALLET));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isNull();
    }

    @Test
    void withAccountLinkingOffAnUnknownOriginIsRefusedOnTheLinkedInstancePaths()
            throws Exception {
        MockHttpServletResponse response = send(filter(false), get(WALLET, SELF_HOSTED));

        assertThat(response.getStatus()).isEqualTo(403);
    }

    private CorsFilter filter(boolean accountLinkEnabled) {
        ApplicationProperties props = new ApplicationProperties();
        props.getSystem().setCorsAllowedOrigins(List.of(PORTAL));
        SupabaseSecurityConfig config =
                new SupabaseSecurityConfig(
                        userService,
                        teamService,
                        supabaseUserService,
                        saasTeamService,
                        props,
                        apiKeyAuthenticationService,
                        new MockEnvironment());
        ReflectionTestUtils.setField(config, "accountLinkEnabled", accountLinkEnabled);
        return new CorsFilter(config.corsConfigurationSource());
    }

    private static MockHttpServletRequest get(String path, String origin) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.addHeader(HttpHeaders.ORIGIN, origin);
        return request;
    }

    private static MockHttpServletRequest preflight(
            String path, String origin, String method, String requestedHeader) {
        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", path);
        request.addHeader(HttpHeaders.ORIGIN, origin);
        request.addHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method);
        request.addHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, requestedHeader);
        return request;
    }

    private static MockHttpServletResponse send(CorsFilter filter, MockHttpServletRequest request)
            throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }
}
