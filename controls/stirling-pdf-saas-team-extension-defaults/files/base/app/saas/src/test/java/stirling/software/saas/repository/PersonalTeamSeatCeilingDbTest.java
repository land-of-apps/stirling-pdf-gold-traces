package stirling.software.saas.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import stirling.software.proprietary.model.Team;
import stirling.software.proprietary.security.repository.TeamRepository;
import stirling.software.saas.model.SaasTeamExtensions;
import stirling.software.saas.service.SaasTeamExtensionService;

/**
 * How many members a personal team admits, on a real database. The ceiling is enforced by the
 * conditional update in {@link SaasTeamExtensionsRepository#incrementSeatsUsed(Long)} rather than
 * in Java, so only a database that runs the statement can say what it is.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
class PersonalTeamSeatCeilingDbTest {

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

    @Autowired private SaasTeamExtensionsRepository extensions;
    @Autowired private TeamRepository teams;

    /** A team whose sidecar row is created without anything being bought. */
    private SaasTeamExtensions aTeamNobodyHasPaidFor(String name, boolean personal) {
        Team team = new Team();
        team.setName(name);
        Team saved = teams.saveAndFlush(team);

        SaasTeamExtensions row = new SaasTeamExtensions();
        row.setTeam(saved);
        row.setIsPersonal(personal);
        row.setTeamType(
                personal
                        ? SaasTeamExtensions.TEAM_TYPE_PERSONAL
                        : SaasTeamExtensions.TEAM_TYPE_STANDARD);
        return extensions.saveAndFlush(row);
    }

    /** Members admitted before the seat guard starts refusing. */
    private int membersAdmitted(SaasTeamExtensions row) {
        int admitted = 0;
        while (admitted < 50 && extensions.incrementSeatsUsed(row.getTeamId()) == 1) {
            admitted++;
        }
        return admitted;
    }

    @Test
    void aPersonalTeamHoldsOnlyTheOnePersonWhoseTeamItIs() {
        SaasTeamExtensions row = aTeamNobodyHasPaidFor("someone's own team", true);

        assertEquals(
                1,
                membersAdmitted(row),
                "a personal team is one person's own team, so the seat guard should let one"
                        + " member in and refuse the rest");
    }

    @Test
    void theSeatsPageShowsTheFreeAllowanceForATeamThatHasBoughtNothing() {
        Team team = new Team();
        team.setName("a team with no sidecar row");
        Team saved = teams.saveAndFlush(team);

        SaasTeamExtensionService service = new SaasTeamExtensionService(extensions);

        assertEquals(
                5,
                service.getMaxSeats(saved),
                "the seat figure the team page and the linked instance both read should be the"
                        + " free allowance, not one seat");
    }

    @Test
    void aStandardTeamIsNotHeldToTheSidecarDefault() {
        SaasTeamExtensions row = aTeamNobodyHasPaidFor("a shared team", false);

        assertEquals(
                50,
                membersAdmitted(row),
                "cloud capacity is not enforced for a standard team, so the guard should admit"
                        + " every member offered to it");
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
                "stirling.software.proprietary.security.repository",
                "stirling.software.saas.repository"
            })
    static class TestApp {}
}
