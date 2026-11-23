package stirling.software.proprietary.policy.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import jakarta.persistence.EntityManager;

import stirling.software.common.model.ApplicationProperties;
import stirling.software.proprietary.model.Team;
import stirling.software.proprietary.policy.config.FolderAccessGuard;
import stirling.software.proprietary.policy.config.PolicyAccessGuard;

import stirling.software.proprietary.policy.controller.ProcessingFolderController;
import stirling.software.proprietary.policy.engine.PolicyRunner;
import stirling.software.proprietary.policy.engine.PolicyValidator;
import stirling.software.proprietary.policy.ledger.ProcessedLedger;
import stirling.software.proprietary.policy.model.InputSpec;
import stirling.software.proprietary.policy.model.PipelineInput;
import stirling.software.proprietary.policy.model.Policy;
import stirling.software.proprietary.policy.source.Source;
import stirling.software.proprietary.policy.source.SourceAccessGuard;
import stirling.software.proprietary.policy.source.SourceStore;
import stirling.software.proprietary.policy.store.PolicyStore;
import stirling.software.proprietary.policy.trigger.PolicyTriggerManager;
import stirling.software.proprietary.security.model.User;
import stirling.software.proprietary.security.service.UserService;
import stirling.software.proprietary.storage.model.Folder;
import stirling.software.proprietary.storage.model.StoredFile;
import stirling.software.proprietary.storage.provider.StorageProvider;
import stirling.software.proprietary.storage.service.FileStorageService;

/**
 * Whether a processing folder can read the files in a storage folder belonging to somebody else,
 * on a real database.
 *
 * <p>Two accounts exist and only one of them owns the folder under test, which is the whole point:
 * a mocked repository answers whatever the test tells it to, so it cannot say whether the query
 * that runs in production is scoped to the caller. Here the rows are real, the queries are the
 * production queries, and the answer comes from the database.
 *
 * <p>The beans are wired by Spring rather than by hand because their constructors differ between
 * the revisions under review, so the test must not name their arguments.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
@Import({
    OtherPeoplesStorageFolderDbTest.Beans.class,
    StorageFolderInputSource.class,
    ProcessingFolderController.class
})
class OtherPeoplesStorageFolderDbTest {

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

    private static final String POLICY_ID = "pf-1";
    private static final String SOURCE_ID = "src-1";

    @Autowired private EntityManager entityManager;
    @Autowired private StorageFolderInputSource inputSource;
    @Autowired private ProcessingFolderController controller;

    @MockitoBean private UserService userService;
    @MockitoBean private StorageProvider storageProvider;
    @MockitoBean private FileStorageService fileStorageService;
    @MockitoBean private PolicyStore policyStore;
    @MockitoBean private SourceStore sourceStore;
    @MockitoBean private PolicyValidator policyValidator;
    @MockitoBean private PolicyRunner policyRunner;
    @MockitoBean private PolicyTriggerManager policyTriggerManager;
    @MockitoBean private ProcessedLedger processedLedger;
    @MockitoBean private PolicyAccessGuard policyAccessGuard;
    @MockitoBean private FolderAccessGuard folderAccessGuard;
    @MockitoBean private SourceAccessGuard sourceAccessGuard;

    private User adam;
    private Folder adamsFolder;
    private Folder beasFolder;

    @BeforeEach
    void twoAccountsAndAFolderEach() {
        Team team = new Team();
        team.setName("acme");
        entityManager.persist(team);

        adam = person("adam", team);
        User bea = person("bea", team);
        adamsFolder = folder(adam, "adam's folder");
        beasFolder = folder(bea, "bea's folder");
        file(bea, beasFolder, "bea-contract.pdf");
        file(bea, beasFolder, "bea-payroll.pdf");
        file(adam, adamsFolder, "adam-notes.pdf");
        entityManager.flush();

        when(userService.getCurrentUsername()).thenReturn("adam");
        when(userService.findByUsername(anyString())).thenReturn(Optional.empty());
        when(userService.findByUsername("adam")).thenReturn(Optional.of(adam));
        when(fileStorageService.requireAuthenticatedUser()).thenReturn(adam);
        when(policyAccessGuard.canAccess(any(Policy.class))).thenReturn(true);
        when(processedLedger.statesFor(anyString(), any())).thenReturn(Map.of());
    }

    private User person(String username, Team team) {
        User user = new User();
        user.setUsername(username);
        user.setPassword("x");
        user.setTeam(team);
        entityManager.persist(user);
        return user;
    }

    private Folder folder(User owner, String name) {
        Folder folder = new Folder();
        folder.setId(UUID.randomUUID());
        folder.setOwner(owner);
        folder.setName(name);
        entityManager.persist(folder);
        return folder;
    }

    private void file(User owner, Folder folder, String name) {
        StoredFile file = new StoredFile();
        file.setOwner(owner);
        file.setFolder(folder);
        file.setOriginalFilename(name);
        file.setContentType("application/pdf");
        file.setSizeBytes(1024);
        file.setStorageKey("key-" + name);
        entityManager.persist(file);
    }

    /** Adam's processing folder, pointed at whichever storage folder the test names. */
    private void adamsProcessingFolderReads(Folder folder) {
        Policy policy =
                new Policy(
                        POLICY_ID,
                        "Adam's processing folder",
                        "adam",
                        true,
                        false,
                        "",
                        List.of(PipelineInput.manual(SOURCE_ID)),
                        List.of(),
                        null,
                        List.of(),
                        null,
                        null,
                        Policy.SURFACE_PROCESSING_FOLDER,
                        List.of());
        when(policyStore.get(POLICY_ID)).thenReturn(Optional.of(policy));
        when(sourceStore.get(SOURCE_ID)).thenReturn(Optional.of(source(folder)));
    }

    private static Source source(Folder folder) {
        return new Source(
                SOURCE_ID,
                "storage",
                "storage-folder",
                Map.of("folderId", folder.getId().toString()),
                true,
                "adam",
                null);
    }

    private static InputSpec spec(Folder folder) {
        return new InputSpec("storage-folder", Map.of("folderId", folder.getId().toString()));
    }

    @Test
    void theFileListOfAProcessingFolderShowsNobodyElsesFiles() {
        adamsProcessingFolderReads(beasFolder);

        assertThrows(
                ResponseStatusException.class,
                () -> controller.files(POLICY_ID),
                "a processing folder pointed at somebody else's storage folder should be"
                        + " refused, not answered with that person's file names");
    }

    @Test
    void aRunOverSomebodyElsesStorageFolderPicksUpNoWork() {
        assertThrows(
                IllegalArgumentException.class,
                () -> inputSource.resolve(spec(beasFolder), new NoLedger()),
                "resolving a source that names somebody else's storage folder should be"
                        + " refused, not answered with that person's files as work to process");
    }

    @Test
    void savingASourceThatNamesSomebodyElsesFolderIsRefused() {
        assertThrows(
                IllegalArgumentException.class,
                () -> inputSource.validate(spec(beasFolder)),
                "the folder a source names must belong to the person configuring it");
    }

    @Test
    void aPersonsOwnStorageFolderIsStillReadable() throws Exception {
        adamsProcessingFolderReads(adamsFolder);

        assertEquals(
                List.of("adam-notes.pdf"),
                controller.files(POLICY_ID).stream()
                        .map(ProcessingFolderController.MountedFileView::name)
                        .toList(),
                "the owner's own processing folder should still list the owner's own files");
        assertEquals(
                1,
                inputSource.resolve(spec(adamsFolder), new NoLedger()).size(),
                "the owner's own file should still be picked up as work");
    }

    /** A ledger that claims everything and remembers nothing; the ledger is not under test. */
    private static final class NoLedger implements ResolveContext {

        @Override
        public boolean claim(String identity, String gate, java.util.function.Supplier<String> h) {
            return true;
        }

        @Override
        public void settle(String identity, String gate, String contentHash, boolean success) {}

        @Override
        public boolean allSettledDone(String identity) {
            return false;
        }

        @Override
        public void reportPresent(java.util.Collection<String> identities) {}
    }

    @SpringBootConfiguration
    @EntityScan(
            basePackages = {
                "stirling.software.proprietary.model",
                "stirling.software.proprietary.security.model",
                "stirling.software.proprietary.storage.model",
                "stirling.software.proprietary.workflow.model"
            })
    @EnableJpaRepositories(
            basePackages = {
                "stirling.software.proprietary.security.repository",
                "stirling.software.proprietary.storage.repository"
            })
    static class TestApp {}

    static class Beans {

        @Bean
        ApplicationProperties applicationProperties() {
            ApplicationProperties properties = new ApplicationProperties();
            properties.getSecurity().setEnableLogin(true);
            properties.getStorage().setEnabled(true);
            return properties;
        }
    }
}
