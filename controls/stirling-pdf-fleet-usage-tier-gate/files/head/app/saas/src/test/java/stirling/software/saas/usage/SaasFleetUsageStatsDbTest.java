package stirling.software.saas.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.security.core.Authentication;

import stirling.software.common.model.ApplicationProperties;
import stirling.software.common.model.enumeration.TeamRole;
import stirling.software.proprietary.config.AuditConfigurationProperties;
import stirling.software.proprietary.model.Team;
import stirling.software.proprietary.model.TeamMembership;
import stirling.software.proprietary.model.api.usage.FleetUsageStats;
import stirling.software.proprietary.model.security.PersistentAuditEvent;
import stirling.software.proprietary.repository.PersistentAuditEventRepository;
import stirling.software.proprietary.security.database.repository.UserRepository;
import stirling.software.proprietary.security.model.User;
import stirling.software.proprietary.security.repository.TeamMembershipRepository;
import stirling.software.proprietary.security.repository.TeamRepository;
import stirling.software.saas.security.UserTeamResolver;

/**
 * The team-scoped usage figures against a real (H2) database. The unit test mocks the
 * repositories, so which rows the team-scoped queries count is not visible there.
 *
 * <p>Seed: a team of two (leader, bob) and one outsider (eve). leader edited a PDF from the web UI
 * ten days ago and ran a file operation forty days ago, bob only browsed the interface five days ago
 * (an HTTP_REQUEST event), eve edited a PDF three days ago. Stated behavior: the leader's team has two members, one
 * active editor and one processed PDF in the last thirty days.
 */
@DataJpaTest
class SaasFleetUsageStatsDbTest {

    private static final Instant NOW = Instant.now();

    @Autowired private UserRepository userRepository;
    @Autowired private TeamRepository teamRepository;
    @Autowired private TeamMembershipRepository membershipRepository;
    @Autowired private PersistentAuditEventRepository auditRepository;

    private User leader;
    private Team acme;

    @BeforeEach
    void seed() {
        acme = teamRepository.save(named("acme"));
        Team other = teamRepository.save(named("other"));
        leader = user("leader@acme.test", acme);
        User bob = user("bob@acme.test", acme);
        User eve = user("eve@other.test", other);
        membership(leader, acme, TeamRole.LEADER);
        membership(bob, acme, TeamRole.MEMBER);
        membership(eve, other, TeamRole.LEADER);
        event("leader@acme.test", "PDF_PROCESS", "WEB", NOW.minus(10, ChronoUnit.DAYS));
        event("leader@acme.test", "FILE_OPERATION", "WEB", NOW.minus(40, ChronoUnit.DAYS));
        event("bob@acme.test", "HTTP_REQUEST", "WEB", NOW.minus(5, ChronoUnit.DAYS));
        event("eve@other.test", "PDF_PROCESS", "WEB", NOW.minus(3, ChronoUnit.DAYS));
    }

    @Test
    void figuresAppearWhenRecordingIsAtBasicLevel() {
        FleetUsageStats stats = controller(true, 1).fleetStats(authAs(leader)).getBody();

        assertThat(stats.editorsDeployed()).isEqualTo(2L);
        assertThat(stats.activeThisMonth()).isNotNull();
        assertThat(stats.pdfsProcessed()).isNotNull();
    }

    @Test
    void activeEditorsAreTeamMembersWithADocumentOperationInTheLastThirtyDays() {
        FleetUsageStats stats = controller(true, 2).fleetStats(authAs(leader)).getBody();

        assertThat(stats.editorsDeployed()).isEqualTo(2L);
        assertThat(stats.activeThisMonth()).isEqualTo(1L);
    }

    @Test
    void pdfsProcessedCountsTheTeamsLastThirtyDaysOnly() {
        FleetUsageStats stats = controller(true, 2).fleetStats(authAs(leader)).getBody();

        assertThat(stats.pdfsProcessed()).isEqualTo(1L);
    }

    @Test
    void noFiguresWhenRecordingIsDisabled() {
        FleetUsageStats stats = controller(false, 2).fleetStats(authAs(leader)).getBody();

        assertThat(stats.editorsDeployed()).isEqualTo(2L);
        assertThat(stats.activeThisMonth()).isNull();
        assertThat(stats.pdfsProcessed()).isNull();
    }

    private SaasFleetUsageController controller(boolean enabled, int level) {
        UserTeamResolver teams = mock(UserTeamResolver.class);
        when(teams.teamId(any())).thenReturn(Optional.of(acme.getId()));
        return new SaasFleetUsageController(
                userRepository, membershipRepository, teams, auditRepository, audit(enabled, level));
    }

    private static Authentication authAs(User user) {
        Authentication auth = mock(Authentication.class);
        when(auth.getPrincipal()).thenReturn(user);
        return auth;
    }

    private static AuditConfigurationProperties audit(boolean enabled, int level) {
        ApplicationProperties props = new ApplicationProperties();
        props.getPremium().getEnterpriseFeatures().getAudit().setEnabled(enabled);
        props.getPremium().getEnterpriseFeatures().getAudit().setLevel(level);
        return new AuditConfigurationProperties(props);
    }

    private static Team named(String name) {
        Team t = new Team();
        t.setName(name);
        return t;
    }

    private User user(String username, Team team) {
        User u = new User();
        u.setUsername(username);
        u.setTeam(team);
        return userRepository.save(u);
    }

    private void membership(User user, Team team, TeamRole role) {
        TeamMembership m = new TeamMembership();
        m.setUser(user);
        m.setTeam(team);
        m.setRole(role);
        m.setInvitedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        membershipRepository.save(m);
    }

    private void event(String principal, String type, String source, Instant at) {
        auditRepository.save(
                PersistentAuditEvent.builder()
                        .principal(principal)
                        .type(type)
                        .source(source)
                        .data("{}")
                        .timestamp(at)
                        .build());
    }

    @SpringBootConfiguration
    @EntityScan(
            basePackages = {
                "stirling.software.proprietary.security.model",
                "stirling.software.proprietary.model"
            })
    @EnableJpaRepositories(
            basePackages = {
                "stirling.software.proprietary.security.database.repository",
                "stirling.software.proprietary.security.repository",
                "stirling.software.proprietary.repository"
            })
    static class TestApp {}
}
