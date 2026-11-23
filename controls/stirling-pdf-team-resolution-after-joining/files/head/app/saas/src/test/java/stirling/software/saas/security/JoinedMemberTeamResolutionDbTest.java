package stirling.software.saas.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Constructor;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import stirling.software.common.model.enumeration.TeamRole;
import stirling.software.proprietary.model.Team;
import stirling.software.proprietary.model.TeamMembership;
import stirling.software.proprietary.model.api.usage.FleetUsageStats;
import stirling.software.proprietary.security.database.repository.UserRepository;
import stirling.software.proprietary.security.model.User;
import stirling.software.proprietary.security.repository.TeamMembershipRepository;
import stirling.software.proprietary.security.repository.TeamRepository;
import stirling.software.saas.accountlink.LeaderTeamResolver;
import stirling.software.saas.usage.SaasFleetUsageController;

/**
 * Which team a signed-in person's pages belong to, once they have joined somebody else's team.
 *
 * <p>Accepting an invitation repoints {@code users.team_id} at the joined team and keeps the home
 * membership, so the person has two membership rows and the older of the two is permanently the
 * home team. Only a real database holding both rows can say which team the read endpoints pick,
 * which is why this runs against Postgres in a container rather than against mocked repositories.
 *
 * <p>The endpoints are built reflectively so that the identical test source runs on both
 * revisions: the constructors gained a collaborator, the behaviour under test did not.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
class JoinedMemberTeamResolutionDbTest {

    @Container
    static PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
    }

    @Autowired private UserRepository users;
    @Autowired private TeamRepository teams;
    @Autowired private TeamMembershipRepository memberships;

    @PersistenceContext private EntityManager em;

    private Team team(String name) {
        Team team = new Team();
        team.setName(name);
        return teams.saveAndFlush(team);
    }

    private User person(String username, Team billedAgainst) {
        User user = new User();
        user.setUsername(username);
        user.setTeam(billedAgainst);
        return users.saveAndFlush(user);
    }

    private void membership(User user, Team team, TeamRole role, LocalDateTime joined) {
        TeamMembership row = new TeamMembership();
        row.setUser(user);
        row.setTeam(team);
        row.setRole(role);
        row.setInvitedAt(joined);
        TeamMembership saved = memberships.saveAndFlush(row);
        em.createQuery("update TeamMembership tm set tm.createdAt = :ts where tm.id = :id")
                .setParameter("ts", joined)
                .setParameter("id", saved.getMembershipId())
                .executeUpdate();
    }

    /** A person who leads their own home team and has since joined a colleague's team. */
    private User someoneWhoJoinedAnotherTeam(Team home, Team joined) {
        User user = person("joiner@acme.test", joined);
        membership(user, home, TeamRole.LEADER, LocalDateTime.of(2026, 1, 1, 0, 0));
        membership(user, joined, TeamRole.MEMBER, LocalDateTime.of(2026, 6, 1, 0, 0));
        return user;
    }

    private void fill(Team team, int people, String prefix) {
        for (int i = 0; i < people; i++) {
            User other = person(prefix + i + "@acme.test", team);
            membership(other, team, TeamRole.MEMBER, LocalDateTime.of(2026, 2, 1, 0, 0));
        }
    }

    private Authentication signedInAs(User user) {
        em.flush();
        em.clear();
        User reloaded = users.findById(user.getId()).orElseThrow();
        return new UsernamePasswordAuthenticationToken(reloaded, null, List.of());
    }

    /**
     * Build a production component whose constructor differs between the two revisions: real
     * repositories where the parameter matches one, a resolver built the same way where the
     * parameter is one of this package's own collaborators, and a stand-in for everything else.
     */
    private <T> T wire(Class<T> type) {
        Constructor<?> constructor = type.getDeclaredConstructors()[0];
        for (Constructor<?> candidate : type.getDeclaredConstructors()) {
            if (candidate.getParameterCount() > constructor.getParameterCount()) {
                constructor = candidate;
            }
        }
        Object[] arguments = new Object[constructor.getParameterCount()];
        Class<?>[] parameters = constructor.getParameterTypes();
        for (int i = 0; i < parameters.length; i++) {
            arguments[i] = collaborator(parameters[i]);
        }
        constructor.setAccessible(true);
        try {
            return type.cast(constructor.newInstance(arguments));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot build " + type.getName(), e);
        }
    }

    private Object collaborator(Class<?> type) {
        if (type.isAssignableFrom(UserRepository.class)) {
            return users;
        }
        if (type.isAssignableFrom(TeamMembershipRepository.class)) {
            return memberships;
        }
        if (type.getPackageName().equals("stirling.software.saas.security")) {
            return wire(type);
        }
        return Mockito.mock(type);
    }

    @Test
    void theUsagePageCountsTheTeamThePersonIsBilledAgainst() {
        Team home = team("the joiner's own team");
        Team joined = team("the team they joined");
        User joiner = someoneWhoJoinedAnotherTeam(home, joined);
        fill(home, 2, "home");
        fill(joined, 4, "colleague");

        SaasFleetUsageController usage = wire(SaasFleetUsageController.class);
        ResponseEntity<FleetUsageStats> response = usage.fleetStats(signedInAs(joiner));

        assertNotNull(response.getBody());
        assertEquals(
                5L,
                response.getBody().editorsDeployed(),
                "the usage page should count the team the person is billed against, which holds"
                        + " them and four colleagues, not their own home team");
    }

    @Test
    void bindingAnInstanceNeedsLeadershipOfTheTeamThePersonIsBilledAgainst() {
        Team home = team("the joiner's own team");
        Team joined = team("the team they joined");
        User joiner = someoneWhoJoinedAnotherTeam(home, joined);

        LeaderTeamResolver resolver = wire(LeaderTeamResolver.class);
        LeaderTeamResolver.LeaderTeam resolved = resolver.resolve(signedInAs(joiner));

        assertEquals(
                HttpStatus.FORBIDDEN,
                resolved.error(),
                "the person only leads their own home team, so binding an instance to the team"
                        + " they are billed against should be refused");
        assertNull(resolved.teamId(), "a refused binding should name no team");
    }

    @Test
    void someoneWhoHasNeverJoinedAnotherTeamIsUnaffected() {
        Team own = team("a team of one");
        User leader = person("leader@acme.test", own);
        membership(leader, own, TeamRole.LEADER, LocalDateTime.of(2026, 1, 1, 0, 0));

        LeaderTeamResolver resolver = wire(LeaderTeamResolver.class);
        LeaderTeamResolver.LeaderTeam resolved = resolver.resolve(signedInAs(leader));

        assertNull(resolved.error(), "the leader of their only team may bind an instance");
        assertEquals(own.getId(), resolved.teamId());
    }

    @SpringBootConfiguration
    @EntityScan(
            basePackages = {
                "stirling.software.proprietary.model",
                "stirling.software.proprietary.security.model",
                "stirling.software.saas.model"
            })
    @EnableJpaRepositories(
            basePackages = {
                "stirling.software.proprietary.security.database.repository",
                "stirling.software.proprietary.security.repository",
                "stirling.software.saas.repository"
            })
    static class TestApp {}
}
