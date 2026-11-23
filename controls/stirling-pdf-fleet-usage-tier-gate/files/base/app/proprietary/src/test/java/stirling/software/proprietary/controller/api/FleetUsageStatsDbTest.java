package stirling.software.proprietary.controller.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

import stirling.software.common.model.ApplicationProperties;
import stirling.software.proprietary.config.AuditConfigurationProperties;
import stirling.software.proprietary.model.api.usage.FleetUsageStats;
import stirling.software.proprietary.model.security.PersistentAuditEvent;
import stirling.software.proprietary.repository.PersistentAuditEventRepository;
import stirling.software.proprietary.security.database.repository.UserRepository;
import stirling.software.proprietary.security.model.User;

/**
 * The instance-wide usage figures against a real (H2) database: which audit rows count as an
 * active editor, which count as a processed PDF, and at which audit level the figures appear at
 * all. The unit test mocks the repository, so none of this is visible there.
 *
 * <p>Seed: three users. alice edited a PDF from the web UI ten days ago, bob only browsed the
 * interface five days ago (an HTTP_REQUEST event), carol edited a PDF forty days ago, and a
 * background job ran a file operation two days ago. Stated behavior: active editors and processed PDFs are document
 * operations from the web UI in the last thirty days, so each figure is 1.
 */
@DataJpaTest
class FleetUsageStatsDbTest {

    private static final Instant NOW = Instant.now();

    @Autowired private UserRepository userRepository;
    @Autowired private PersistentAuditEventRepository auditRepository;

    @BeforeEach
    void seed() {
        for (String name : new String[] {"alice", "bob", "carol"}) {
            User u = new User();
            u.setUsername(name);
            userRepository.save(u);
        }
        event("alice", "PDF_PROCESS", "WEB", NOW.minus(10, ChronoUnit.DAYS));
        event("bob", "HTTP_REQUEST", "WEB", NOW.minus(5, ChronoUnit.DAYS));
        event("carol", "PDF_PROCESS", "WEB", NOW.minus(40, ChronoUnit.DAYS));
        event("alice", "FILE_OPERATION", "SYSTEM", NOW.minus(2, ChronoUnit.DAYS));
    }

    @Test
    void figuresAppearWhenRecordingIsAtBasicLevel() {
        FleetUsageStats stats = controller(true, 1).fleetStats();

        assertThat(stats.editorsDeployed()).isEqualTo(3L);
        assertThat(stats.activeThisMonth()).isNotNull();
        assertThat(stats.pdfsProcessed()).isNotNull();
    }

    @Test
    void activeEditorsAreThoseWithADocumentOperationFromTheWebInTheLastThirtyDays() {
        FleetUsageStats stats = controller(true, 2).fleetStats();

        assertThat(stats.editorsDeployed()).isEqualTo(3L);
        assertThat(stats.activeThisMonth()).isEqualTo(1L);
    }

    @Test
    void pdfsProcessedCountsOnlyTheLastThirtyDays() {
        FleetUsageStats stats = controller(true, 2).fleetStats();

        assertThat(stats.pdfsProcessed()).isEqualTo(1L);
    }

    @Test
    void noFiguresWhenRecordingIsDisabled() {
        FleetUsageStats stats = controller(false, 2).fleetStats();

        assertThat(stats.editorsDeployed()).isEqualTo(3L);
        assertThat(stats.activeThisMonth()).isNull();
        assertThat(stats.pdfsProcessed()).isNull();
    }

    private FleetUsageController controller(boolean enabled, int level) {
        return new FleetUsageController(auditRepository, userRepository, audit(enabled, level));
    }

    private static AuditConfigurationProperties audit(boolean enabled, int level) {
        ApplicationProperties props = new ApplicationProperties();
        props.getPremium().getEnterpriseFeatures().getAudit().setEnabled(enabled);
        props.getPremium().getEnterpriseFeatures().getAudit().setLevel(level);
        return new AuditConfigurationProperties(props);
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
                "stirling.software.proprietary.repository"
            })
    static class TestApp {}
}
