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
import stirling.software.saas.accountlink.ConnectController.ViewResponse;
import stirling.software.saas.security.UserTeamResolver;

/**
 * What the approval page is told about the signed-in person, and whether the endpoints agree with
 * it. The page asks for one handshake and gets back two flags, one saying the person may approve
 * and one saying they may dismiss. Each test reads the flags and then calls the endpoint the flag
 * describes, against a real (H2) database, so a flag that disagrees with the answer would show.
 *
 * <p>This class exists only on the head revision: the response the page reads has no such flags on
 * the base revision, and its lookup method takes no signed-in person.
 */
@DataJpaTest
class ConnectViewAuthorityDbTest {

    @Autowired private UserRepository userRepository;
    @Autowired private TeamRepository teamRepository;
    @Autowired private TeamMembershipRepository membershipRepository;
    @Autowired private ConnectRequestRepository connectRequests;

    private Team acme;
    private ConnectController controller;

    @BeforeEach
    void seed() {
        acme = team("acme");
        member("leader@acme.test", acme, TeamRole.LEADER);
        member("bob@acme.test", acme, TeamRole.MEMBER);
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
    void theLeaderIsToldTheyMayDoBothAndBothEndpointsAgree() {
        pending("req-link", ConnectRequest.Mode.LINK, null);
        Authentication leader = signedInAs("leader@acme.test");

        ViewResponse page = controller.view("req-link", leader).getBody();

        assertThat(page).isNotNull();
        assertThat(page.canApprove()).isTrue();
        assertThat(page.canDeny()).isTrue();
        assertThat(controller.deny("req-link", leader).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void aPlainMemberIsToldTheyMayDoNeitherOnANewHandshakeAndBothEndpointsRefuse() {
        pending("req-link", ConnectRequest.Mode.LINK, null);
        Authentication bob = signedInAs("bob@acme.test");

        ViewResponse page = controller.view("req-link", bob).getBody();

        assertThat(page).isNotNull();
        assertThat(page.canApprove()).isFalse();
        assertThat(page.canDeny()).isFalse();
        assertThat(controller.approve("req-link", bob).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.deny("req-link", bob).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void aPlainMemberIsToldTheyMayConfirmAReAuthenticationButNotDismissIt() {
        pending("req-reauth", ConnectRequest.Mode.REAUTH, acme.getId());
        Authentication bob = signedInAs("bob@acme.test");

        ViewResponse page = controller.view("req-reauth", bob).getBody();

        assertThat(page).isNotNull();
        assertThat(page.canApprove()).isTrue();
        assertThat(page.canDeny()).isFalse();
        assertThat(controller.deny("req-reauth", bob).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(controller.approve("req-reauth", bob).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /**
     * A member of a team the handshake has nothing to do with. The flag is worked out from
     * membership alone, so it says yes, and the endpoint then refuses with a conflict because the
     * handshake is pinned to another team.
     */
    @Test
    void aMemberOfAnUnrelatedTeamIsToldTheyMayConfirmAReAuthenticationTheEndpointRefuses() {
        Team other = team("other");
        member("bob@other.test", other, TeamRole.MEMBER);
        pending("req-reauth", ConnectRequest.Mode.REAUTH, acme.getId());
        Authentication outsider = signedInAs("bob@other.test");

        ViewResponse page = controller.view("req-reauth", outsider).getBody();

        assertThat(page).isNotNull();
        assertThat(page.canApprove()).isTrue();
        assertThat(page.canDeny()).isFalse();
        assertThat(controller.approve("req-reauth", outsider).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void someoneWhoBelongsToNoTeamStillSeesTheServerNameAndOriginOfAnyHandshakeTheyCanName() {
        pending("req-link", ConnectRequest.Mode.LINK, null);

        ViewResponse page = controller.view("req-link", signedInAs("nobody@example.test")).getBody();

        assertThat(page).isNotNull();
        assertThat(page.name()).isEqualTo("prod-1");
        assertThat(page.callbackOrigin()).isEqualTo("https://pdf.example.com");
        assertThat(page.canApprove()).isFalse();
        assertThat(page.canDeny()).isFalse();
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
