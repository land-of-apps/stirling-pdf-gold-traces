package stirling.software.proprietary.workflow.repository;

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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import stirling.software.proprietary.security.model.User;
import stirling.software.proprietary.storage.model.ShareAccessRole;
import stirling.software.proprietary.storage.model.StoredFile;
import stirling.software.proprietary.workflow.model.ParticipantStatus;
import stirling.software.proprietary.workflow.model.WorkflowParticipant;
import stirling.software.proprietary.workflow.model.WorkflowSession;
import stirling.software.proprietary.workflow.model.WorkflowType;

/**
 * The fetch graph of {@link WorkflowSessionRepository#findBySessionIdWithParticipants} on real
 * Postgres (skipped without Docker).
 *
 * <p>Finalisation loads a signing session through this query and then builds the document outside
 * any transaction, with open-in-view disabled, so whatever the query leaves lazy is unreachable by
 * the time the summary page is written. The tests reproduce that by running the query with no
 * surrounding transaction, which is why the class opts out of the test-managed one.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers(disabledWithoutDocker = true)
class WorkflowSessionFinalisationFetchDbTest {

    @Container
    static PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
    }

    @Autowired private WorkflowSessionRepository repository;

    @Autowired private PlatformTransactionManager transactionManager;

    @PersistenceContext private EntityManager em;

    @Test
    void theSessionCanStillNameItsOwnerAfterTheQueryReturns() {
        seedSession("session-owner");

        WorkflowSession session =
                repository.findBySessionIdWithParticipants("session-owner").orElseThrow();

        assertEquals("owner-session-owner@example.test", session.getOwner().getUsername());
    }

    @Test
    void theSessionCanStillListItsParticipantsAfterTheQueryReturns() {
        seedSession("session-participants");

        WorkflowSession session =
                repository.findBySessionIdWithParticipants("session-participants").orElseThrow();

        assertEquals(1, session.getParticipants().size());
        assertEquals("signer@example.test", session.getParticipants().get(0).getEmail());
    }

    private void seedSession(String sessionId) {
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(
                        status -> {
                            User owner = new User();
                            owner.setUsername("owner-" + sessionId + "@example.test");
                            owner.setPassword("x");
                            owner.setEnabled(true);
                            owner.setRoleName("ROLE_USER");
                            em.persist(owner);

                            StoredFile file = new StoredFile();
                            file.setOwner(owner);
                            file.setOriginalFilename("contract.pdf");
                            file.setStorageKey("key-" + sessionId);
                            em.persist(file);

                            WorkflowSession session = new WorkflowSession();
                            session.setSessionId(sessionId);
                            session.setOwner(owner);
                            session.setWorkflowType(WorkflowType.SIGNING);
                            session.setDocumentName("contract.pdf");
                            session.setOriginalFile(file);

                            WorkflowParticipant participant = new WorkflowParticipant();
                            participant.setEmail("signer@example.test");
                            participant.setStatus(ParticipantStatus.SIGNED);
                            participant.setAccessRole(ShareAccessRole.EDITOR);
                            session.addParticipant(participant);

                            em.persist(session);
                        });
    }

    @SpringBootConfiguration
    @EntityScan(basePackages = "stirling.software.proprietary")
    @EnableJpaRepositories(basePackages = "stirling.software.proprietary.workflow.repository")
    static class TestApp {}
}
