package stirling.software.saas.accountlink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.time.LocalDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import stirling.software.common.model.ApplicationProperties;
import stirling.software.common.model.enumeration.TeamRole;
import stirling.software.proprietary.model.Team;
import stirling.software.proprietary.model.TeamMembership;
import stirling.software.proprietary.security.database.repository.UserRepository;
import stirling.software.proprietary.security.model.User;
import stirling.software.proprietary.security.repository.TeamMembershipRepository;
import stirling.software.proprietary.security.repository.TeamRepository;
import stirling.software.saas.security.UserTeamResolver;

/**
 * Who may approve and who may dismiss a "connect this server" handshake, decided against a real
 * (H2) database rather than a mocked resolver. The handshake is how a self-hosted Stirling-PDF
 * server is bound to a team: the server opens a request, a person signs in to the hosted service
 * and either approves it or dismisses it.
 *
 * <p>The seed is two teams. acme has a leader and a plain member. other has its own leader. One
 * more account belongs to no team at all. Every test drives the controller the way a browser does,
 * through the real {@link LeaderTeamResolver} and {@link UserTeamResolver}, so the roles come out
 * of the membership table.
 */
@DataJpaTest
class ConnectDecisionAuthorityDbTest {

    @Autowired private UserRepository userRepository;
    @Autowired private TeamRepository teamRepository;
    @Autowired private TeamMembershipRepository membershipRepository;
    @Autowired private ConnectRequestRepository connectRequests;

    private Team acme;
    private Team other;
    private ConnectController controller;

    @BeforeEach
    void seed() {
        acme = team("acme");
        other = team("other");
        member("leader@acme.test", acme, TeamRole.LEADER);
        member("bob@acme.test", acme, TeamRole.MEMBER);
        member("leader@other.test", other, TeamRole.LEADER);
        stray("nobody@example.test");

        ConnectRequestService service =
                new ConnectRequestService(connectRequests, mock(AccountLinkService.class));
        LeaderTeamResolver leaderTeams =
                new LeaderTeamResolver(new UserTeamResolver(membershipRepository), userRepository);
        controller =
                new ConnectController(
                        service,
                        leaderTeams,
                        mock(AccountLinkService.class),
                        new ApplicationProperties());
    }

    @Test
    void theTeamLeaderApprovesAHandshakeAndTheRequestIsBoundToTheirTeam() {
        pending("req-link", ConnectRequest.Mode.LINK, null);

        ResponseEntity<?> response = controller.approve("req-link", signedInAs("leader@acme.test"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(stored("req-link").getStatus()).isEqualTo(ConnectRequest.Status.APPROVED);
        assertThat(stored("req-link").getTeamId()).isEqualTo(acme.getId());
    }

    @Test
    void aPlainMemberIsRefusedAndTheRequestIsLeftAlone() {
        pending("req-link", ConnectRequest.Mode.LINK, null);

        ResponseEntity<?> response = controller.approve("req-link", signedInAs("bob@acme.test"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(stored("req-link").getStatus()).isEqualTo(ConnectRequest.Status.PENDING);
    }

    @Test
    void aPlainMemberMayConfirmAReAuthenticationPinnedToTheirOwnTeam() {
        pending("req-reauth", ConnectRequest.Mode.REAUTH, acme.getId());

        ResponseEntity<?> response = controller.approve("req-reauth", signedInAs("bob@acme.test"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(stored("req-reauth").getStatus()).isEqualTo(ConnectRequest.Status.APPROVED);
    }

    @Test
    void aReAuthenticationPinnedToAnotherTeamIsRefusedWithAConflict() {
        pending("req-reauth", ConnectRequest.Mode.REAUTH, other.getId());

        ResponseEntity<?> response = controller.approve("req-reauth", signedInAs("bob@acme.test"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(stored("req-reauth").getStatus()).isEqualTo(ConnectRequest.Status.PENDING);
    }

    @Test
    void theTeamLeaderDismissesAPendingHandshake() {
        pending("req-link", ConnectRequest.Mode.LINK, null);

        ResponseEntity<Void> response = controller.deny("req-link", signedInAs("leader@acme.test"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(stored("req-link").getStatus()).isEqualTo(ConnectRequest.Status.DENIED);
    }

    @Test
    void aPlainMemberCannotDismissAHandshakeEvenForTheirOwnTeam() {
        pending("req-reauth", ConnectRequest.Mode.REAUTH, acme.getId());

        ResponseEntity<Void> response = controller.deny("req-reauth", signedInAs("bob@acme.test"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(stored("req-reauth").getStatus()).isEqualTo(ConnectRequest.Status.PENDING);
    }

    @Test
    void someoneWhoBelongsToNoTeamCanNeitherApproveNorDismiss() {
        pending("req-link", ConnectRequest.Mode.LINK, null);

        Authentication auth = signedInAs("nobody@example.test");

        assertThat(controller.approve("req-link", auth).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.deny("req-link", auth).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(stored("req-link").getStatus()).isEqualTo(ConnectRequest.Status.PENDING);
    }

    /**
     * The leader of a team the handshake has nothing to do with. Approval refuses with a conflict,
     * because the request is pinned. Dismissal does not look at the pinning at all.
     */
    @Test
    void theLeaderOfAnUnrelatedTeamCanDismissAHandshakePinnedToAnother() {
        pending("req-reauth", ConnectRequest.Mode.REAUTH, acme.getId());

        Authentication outsider = signedInAs("leader@other.test");

        assertThat(controller.approve("req-reauth", outsider).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(controller.deny("req-reauth", outsider).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(stored("req-reauth").getStatus()).isEqualTo(ConnectRequest.Status.DENIED);
    }

    private ConnectRequest stored(String requestId) {
        return connectRequests.findByRequestId(requestId).orElseThrow();
    }

    private void pending(String requestId, ConnectRequest.Mode mode, Long pinnedTeamId) {
        ConnectRequest request = new ConnectRequest();
        request.setRequestId(requestId);
        request.setName("prod-1");
        request.setCallbackUrl("https://pdf.example.com/connect/callback");
        request.setCallbackOrigin("https://pdf.example.com");
        request.setNonce("nonce-1");
        request.setClaimSecretHash("0".repeat(64));
        request.setMode(mode);
        request.setStatus(ConnectRequest.Status.PENDING);
        request.setTeamId(pinnedTeamId);
        request.setRequesterIp("203.0.113.7");
        request.setExpiresAt(LocalDateTime.now().plusMinutes(30));
        connectRequests.save(request);
    }

    private static Authentication signedInAs(String username) {
        return new UsernamePasswordAuthenticationToken(username, null, java.util.List.of());
    }

    private Team team(String name) {
        Team team = new Team();
        team.setName(name);
        return teamRepository.save(team);
    }

    private User member(String username, Team team, TeamRole role) {
        User user = stray(username);
        user.setTeam(team);
        user = userRepository.save(user);
        TeamMembership membership = new TeamMembership();
        membership.setUser(user);
        membership.setTeam(team);
        membership.setRole(role);
        membership.setInvitedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        membershipRepository.save(membership);
        return user;
    }

    private User stray(String username) {
        User user = new User();
        user.setUsername(username);
        return userRepository.save(user);
    }

    @SpringBootConfiguration
    @EntityScan(
            basePackages = {
                "stirling.software.proprietary.security.model",
                "stirling.software.proprietary.model",
                "stirling.software.saas.accountlink"
            })
    @EnableJpaRepositories(
            basePackages = {
                "stirling.software.proprietary.security.database.repository",
                "stirling.software.proprietary.security.repository",
                "stirling.software.saas.accountlink"
            })
    static class TestApp {}
}
