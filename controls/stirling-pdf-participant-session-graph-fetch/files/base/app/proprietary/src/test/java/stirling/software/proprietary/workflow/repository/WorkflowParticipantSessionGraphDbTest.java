package stirling.software.proprietary.workflow.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import stirling.software.proprietary.security.database.repository.UserRepository;
import stirling.software.proprietary.security.model.User;
import stirling.software.proprietary.storage.model.ShareAccessRole;
import stirling.software.proprietary.storage.model.StoredFile;
import stirling.software.proprietary.storage.repository.StoredFileRepository;
import stirling.software.proprietary.workflow.dto.WorkflowSessionResponse;
import stirling.software.proprietary.workflow.model.WorkflowParticipant;
import stirling.software.proprietary.workflow.model.WorkflowSession;
import stirling.software.proprietary.workflow.model.WorkflowType;
import stirling.software.proprietary.workflow.util.WorkflowMapper;

/**
 * Participant-facing endpoints load a participant by share token and map the session after the
 * loading transaction has ended, on a session that normally holds more than one participant. The
 * finder used here is the one those endpoints call on this revision.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
class WorkflowParticipantSessionGraphDbTest {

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

    @Autowired private WorkflowParticipantRepository participantRepository;
    @Autowired private WorkflowSessionRepository sessionRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private StoredFileRepository storedFileRepository;

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void aParticipantTokenOnATwoSignerSessionMapsTheSessionOutsideATransaction() {
        String token = seedSession(2);

        WorkflowParticipant participant =
                participantRepository.findByShareToken(token).orElseThrow();
        WorkflowSessionResponse response =
                WorkflowMapper.toResponse(participant.getWorkflowSession(), null, false);

        assertEquals(2, response.getParticipantCount());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void aParticipantTokenOnASingleSignerSessionMapsTheSessionOutsideATransaction() {
        String token = seedSession(1);

        WorkflowParticipant participant =
                participantRepository.findByShareToken(token).orElseThrow();
        WorkflowSessionResponse response =
                WorkflowMapper.toResponse(participant.getWorkflowSession(), null, false);

        assertEquals(1, response.getParticipantCount());
    }

    /** Persists an owner, a stored file and a session with the given number of participants. */
    private String seedSession(int participantCount) {
        String token = UUID.randomUUID().toString();

        User owner = new User();
        owner.setUsername("owner-" + token);
        owner.setPassword("x");
        owner = userRepository.save(owner);

        StoredFile file = new StoredFile();
        file.setOwner(owner);
        file.setOriginalFilename("doc.pdf");
        file.setStorageKey("key-" + token);
        file = storedFileRepository.save(file);

        WorkflowSession session = new WorkflowSession();
        session.setOwner(owner);
        session.setWorkflowType(WorkflowType.SIGNING);
        session.setDocumentName("doc.pdf");
        session.setOriginalFile(file);

        for (int i = 0; i < participantCount; i++) {
            WorkflowParticipant participant = new WorkflowParticipant();
            participant.setEmail("participant" + i + "@example.com");
            participant.setShareToken(i == 0 ? token : UUID.randomUUID().toString());
            participant.setAccessRole(ShareAccessRole.EDITOR);
            session.addParticipant(participant);
        }

        sessionRepository.save(session);
        return token;
    }

    @SpringBootConfiguration
    @EntityScan(
            basePackages = {
                "stirling.software.proprietary.workflow.model",
                "stirling.software.proprietary.storage.model",
                "stirling.software.proprietary.security.model",
                "stirling.software.proprietary.model"
            })
    @EnableJpaRepositories(
            basePackages = {
                "stirling.software.proprietary.workflow.repository",
                "stirling.software.proprietary.storage.repository",
                "stirling.software.proprietary.security.database.repository"
            })
    static class TestApp {}
}
