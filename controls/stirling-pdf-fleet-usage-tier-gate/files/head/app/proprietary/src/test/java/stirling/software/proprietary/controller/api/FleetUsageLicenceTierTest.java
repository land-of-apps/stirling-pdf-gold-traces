package stirling.software.proprietary.controller.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import stirling.software.proprietary.config.AuditConfigurationProperties;
import stirling.software.proprietary.repository.PersistentAuditEventRepository;
import stirling.software.proprietary.security.config.EnterpriseEndpointAspect;
import stirling.software.proprietary.security.database.repository.UserRepository;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Who may read the instance-wide usage figures, decided where the application decides it: the
 * method-security interceptor behind {@code @PreAuthorize} and the licence aspect behind
 * {@code @EnterpriseEndpoint}, both running as they do in the application context. The audit
 * dashboard's statistics endpoint, which stays Enterprise-only, is the control: it shows the
 * licence gate still refuses where it is meant to.
 */
class FleetUsageLicenceTierTest {

    private AnnotationConfigApplicationContext context;
    private UserRepository users;
    private PersistentAuditEventRepository events;

    private void startWithLicence(boolean runningEE) {
        users = mock(UserRepository.class);
        events = mock(PersistentAuditEventRepository.class);
        AuditConfigurationProperties auditConfig = mock(AuditConfigurationProperties.class);
        context = new AnnotationConfigApplicationContext();
        context.register(Gates.class);
        context.registerBean(UserRepository.class, () -> users);
        context.registerBean(PersistentAuditEventRepository.class, () -> events);
        context.registerBean(AuditConfigurationProperties.class, () -> auditConfig);
        context.registerBean(ObjectMapper.class, () -> JsonMapper.builder().build());
        context.registerBean(
                EnterpriseEndpointAspect.class, () -> new EnterpriseEndpointAspect(runningEE));
        context.registerBean(FleetUsageController.class);
        context.registerBean(AuditRestController.class);
        context.refresh();
        when(users.countByUsernameNot(anyString())).thenReturn(3L);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (context != null) {
            context.close();
        }
    }

    @Test
    void adminOnNormalLicenceReadsInstanceStatistics() {
        startWithLicence(false);
        authenticate("ROLE_ADMIN");

        FleetUsageController controller = context.getBean(FleetUsageController.class);

        assertThat(controller.fleetStats().editorsDeployed()).isEqualTo(3L);
    }

    @Test
    void adminOnEnterpriseLicenceReadsInstanceStatistics() {
        startWithLicence(true);
        authenticate("ROLE_ADMIN");

        FleetUsageController controller = context.getBean(FleetUsageController.class);

        assertThat(controller.fleetStats().editorsDeployed()).isEqualTo(3L);
    }

    @Test
    void nonAdminIsRefusedEvenOnEnterpriseLicence() {
        startWithLicence(true);
        authenticate("ROLE_USER");

        FleetUsageController controller = context.getBean(FleetUsageController.class);

        assertThatThrownBy(controller::fleetStats).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(users, events);
    }

    @Test
    void signedOutIsRefused() {
        startWithLicence(true);

        FleetUsageController controller = context.getBean(FleetUsageController.class);

        assertThatThrownBy(controller::fleetStats)
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        verifyNoInteractions(users, events);
    }

    @Test
    void auditStatisticsStayEnterpriseOnlyForAnAdminOnNormalLicence() {
        startWithLicence(false);
        authenticate("ROLE_ADMIN");

        AuditRestController audit = context.getBean(AuditRestController.class);

        assertThatThrownBy(() -> audit.getAuditStats("week"))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(events);
    }

    private void authenticate(String role) {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                "someone", null, AuthorityUtils.createAuthorityList(role)));
    }

    @Configuration
    @EnableAspectJAutoProxy
    @EnableMethodSecurity
    static class Gates {}
}
