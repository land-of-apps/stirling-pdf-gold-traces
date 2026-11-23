package stirling.software.proprietary.security.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import stirling.software.common.model.ApplicationProperties;
import stirling.software.proprietary.access.repository.ResourceGrantRepository;
import stirling.software.proprietary.accountlink.EntitlementCache;
import stirling.software.proprietary.integration.repository.IntegrationConfigRepository;
import stirling.software.proprietary.model.Team;
import stirling.software.proprietary.security.configuration.ee.LicenseKeyChecker;
import stirling.software.proprietary.security.database.repository.AuthorityRepository;
import stirling.software.proprietary.security.database.repository.PersistentLoginRepository;
import stirling.software.proprietary.security.database.repository.UserRepository;
import stirling.software.proprietary.security.model.User;
import stirling.software.proprietary.security.model.exception.UserLimitExceededException;
import stirling.software.proprietary.security.repository.TeamRepository;
import stirling.software.proprietary.security.repository.UserLicenseSettingsRepository;
import stirling.software.proprietary.security.session.SessionPersistentRegistry;
import stirling.software.proprietary.service.UserLicenseSettingsService;
import stirling.software.proprietary.storage.repository.FileShareAccessRepository;
import stirling.software.proprietary.storage.repository.FileShareRepository;
import stirling.software.proprietary.storage.repository.StorageCleanupEntryRepository;
import stirling.software.proprietary.storage.repository.StoredFileRepository;
import stirling.software.proprietary.workflow.repository.WorkflowParticipantRepository;
import stirling.software.proprietary.workflow.repository.WorkflowSessionRepository;
import stirling.software.proprietary.workflow.service.UserServerCertificateService;

/**
 * Admission against the licensed user limit, through the user service and against a real (H2)
 * database, with the transaction boundaries the application has: each call to {@link
 * UserService#saveUserCore} runs as its own unit of work, as a request handler's call does. The
 * unit tests mock the repositories, so neither the count nor the insert nor what sits between them
 * is visible there.
 *
 * <p>No licence is installed, so the limit is the default of five. Each test starts with four
 * accounts, one seat free. The race test holds one signup open, uncommitted, while a second signup
 * arrives for the same last seat. The database's lock wait is lengthened so that a signup made to
 * queue behind another is not cut short by H2's one-second default.
 */
@DataJpaTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:admission;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000"
        })
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class UserAdmissionDbTest {

    @Autowired private UserRepository userRepository;
    @Autowired private TeamRepository teamRepository;
    @Autowired private UserLicenseSettingsRepository settingsRepository;
    @Autowired private TransactionTemplate tx;
    @Autowired private UserService userService;
    @Autowired private UserLicenseSettingsService licenceSettings;
    @Autowired private TeamMembershipService teamMembershipService;
    @Autowired private DatabaseServiceInterface databaseService;

    private Team team;
    private int limit;

    @BeforeEach
    void fourOfFiveSeatsTaken() throws Exception {
        reset(teamMembershipService, databaseService);
        tx.executeWithoutResult(
                status -> {
                    userRepository.deleteAll();
                    teamRepository.deleteAll();
                    settingsRepository.deleteAll();
                    team = new Team();
                    team.setName("Default");
                    team = teamRepository.save(team);
                });
        limit = licenceSettings.calculateMaxAllowedUsers();
        tx.executeWithoutResult(
                status -> {
                    for (int i = 1; i < limit; i++) {
                        User u = new User();
                        u.setUsername("seat-" + i);
                        u.setTeam(team);
                        userRepository.save(u);
                    }
                });
        assertThat(userRepository.count()).isEqualTo(limit - 1);
    }

    @Test
    void theLastFreeSeatIsGivenToASignup() throws Exception {
        userService.saveUserCore(request("newcomer"));

        assertThat(userRepository.count()).isEqualTo(limit);
        verify(databaseService).exportDatabase();
    }

    @Test
    void aSignupAtTheLimitIsRefusedAndNothingIsWritten() throws Exception {
        userService.saveUserCore(request("last-seat"));

        assertThatThrownBy(() -> userService.saveUserCore(request("one-too-many")))
                .isInstanceOf(UserLimitExceededException.class);
        assertThat(userRepository.count()).isEqualTo(limit);
        assertThat(userRepository.findByUsernameIgnoreCase("one-too-many")).isEmpty();
    }

    @Test
    void twoSignupsRacingForTheLastSeatAdmitOnlyOne() throws Exception {
        CountDownLatch firstHasCountedAndInserted = new CountDownLatch(1);
        CountDownLatch secondIsDone = new CountDownLatch(1);
        AtomicInteger admitted = new AtomicInteger();
        AtomicReference<Throwable> unexpected = new AtomicReference<>();

        // The first signup is held open: its unit of work has counted and inserted but has not
        // committed when the second arrives.
        Thread first =
                new Thread(
                        () ->
                                tx.executeWithoutResult(
                                        status -> {
                                            try {
                                                userService.saveUserCore(request("racer-one"));
                                                admitted.incrementAndGet();
                                            } catch (Exception e) {
                                                unexpected.set(e);
                                            }
                                            firstHasCountedAndInserted.countDown();
                                            try {
                                                secondIsDone.await(5, TimeUnit.SECONDS);
                                            } catch (InterruptedException e) {
                                                Thread.currentThread().interrupt();
                                            }
                                        }),
                        "first-signup");
        Thread second =
                new Thread(
                        () -> {
                            try {
                                firstHasCountedAndInserted.await(10, TimeUnit.SECONDS);
                                userService.saveUserCore(request("racer-two"));
                                admitted.incrementAndGet();
                            } catch (UserLimitExceededException refused) {
                                // the seat was taken
                            } catch (Exception e) {
                                unexpected.set(e);
                            } finally {
                                secondIsDone.countDown();
                            }
                        },
                        "second-signup");
        first.start();
        second.start();
        first.join(30_000);
        second.join(30_000);

        assertThat(unexpected.get()).isNull();
        assertThat(admitted.get()).isEqualTo(1);
        assertThat(userRepository.count()).isEqualTo(limit);
    }

    @Test
    void aFailureAfterTheRowIsWrittenLeavesNoAccountBehind() throws Exception {
        doThrow(new IllegalStateException("membership sync failed"))
                .when(teamMembershipService)
                .syncMembership(any());

        assertThatThrownBy(() -> userService.saveUserCore(request("half-made")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(userRepository.findByUsernameIgnoreCase("half-made")).isEmpty();
        assertThat(userRepository.count()).isEqualTo(limit - 1);
    }

    @Test
    void aFailedBackupDoesNotUndoTheSignup() throws Exception {
        doThrow(new IllegalStateException("backup failed")).when(databaseService).exportDatabase();

        userService.saveUserCore(request("backed-up-later"));

        assertThat(userRepository.findByUsernameIgnoreCase("backed-up-later")).isPresent();
        verify(databaseService).exportDatabase();
    }

    @Test
    void anInternalAccountIsAdmittedAtTheLimitWithoutTheCheck() throws Exception {
        userService.saveUserCore(request("last-seat"));

        userService.saveUserCore(
                SaveUserRequest.builder()
                        .username("internal-api-user")
                        .team(team)
                        .bypassUserLimit(true)
                        .build());

        assertThat(userRepository.count()).isEqualTo(limit + 1);
    }

    private SaveUserRequest request(String username) {
        return SaveUserRequest.builder().username(username).team(team).enabled(false).build();
    }

    /**
     * The persistence slice plus the two services under test, wired the way the application wires
     * them: real repositories, real licence settings service with no licence installed, and the
     * collaborators that have nothing to decide here mocked.
     */
    @SpringBootConfiguration
    @AutoConfigurationPackage(basePackages = "stirling.software.proprietary")
    static class TestApp {
        @Bean
        TeamMembershipService teamMembershipService() {
            TeamMembershipService m = mock(TeamMembershipService.class);
            doNothing().when(m).syncMembership(any());
            return m;
        }

        @Bean
        DatabaseServiceInterface databaseService() {
            return mock(DatabaseServiceInterface.class);
        }

        @Bean
        UserService userService(
                UserRepository users,
                TeamRepository teams,
                AuthorityRepository authorities,
                PersistentLoginRepository persistentLogins,
                WorkflowParticipantRepository participants,
                WorkflowSessionRepository sessions,
                StoredFileRepository files,
                StorageCleanupEntryRepository cleanups,
                FileShareRepository shares,
                FileShareAccessRepository shareAccesses,
                ResourceGrantRepository grants,
                IntegrationConfigRepository integrations,
                TeamMembershipService membership,
                DatabaseServiceInterface database,
                ObjectProvider<UserLicenseSettingsService> licenceSettings) {
            return new UserService(
                    users,
                    teams,
                    authorities,
                    mock(PasswordEncoder.class),
                    mock(MessageSource.class),
                    mock(SessionPersistentRegistry.class),
                    database,
                    new ApplicationProperties().getSecurity().getOauth2(),
                    persistentLogins,
                    mock(UserServerCertificateService.class),
                    participants,
                    sessions,
                    files,
                    cleanups,
                    shares,
                    shareAccesses,
                    grants,
                    integrations,
                    membership,
                    mock(ApiKeyAuthenticationService.class),
                    licenceSettings);
        }

        @Bean
        UserLicenseSettingsService userLicenseSettingsService(
                UserLicenseSettingsRepository settings,
                UserService users,
                ObjectProvider<LicenseKeyChecker> licenceChecker,
                ObjectProvider<EntitlementCache> entitlement) {
            return new UserLicenseSettingsService(
                    settings, users, new ApplicationProperties(), licenceChecker, entitlement);
        }
    }
}
