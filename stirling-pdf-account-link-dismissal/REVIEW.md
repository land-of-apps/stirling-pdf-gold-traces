# AppMap Behavioral Review: the connect page is told who may approve and who may dismiss

**Revisions:** `appmap-a-head` (c7334fa9ed) vs `appmap-a-base` (3ae2fbefa7) · **Date:** 2026-09-17 ·
**Commits:** `c7334fa9ed` Fix account-link dismissal for team members (PR 7960)

> ⚠️ **How this review works.** Eighty-seven of the project's JUnit tests were recorded on both
> revisions with the AppMap Java agent (a gold trace: the security filters and gates a request
> passes through, the application code it reaches, the SQL it runs). Seventy-four come from the
> project's own suite, chosen one per subsystem with the refusals the suite already had. Thirteen
> were added at stage 5 of the protocol, after the first comparison showed that nothing in the
> baseline ran the code this change touches. The two sets were compared. Timing and data values are
> excluded, so every change below is a real difference in what ran. Three caveats, stated once. The
> database is in-memory H2, the project's default at runtime, not Postgres. Five of the thirteen
> added tests read fields that do not exist on the base revision, so they run on the head revision
> only and appear below as new recordings rather than changed ones. Nothing on either revision
> drives these endpoints over HTTP through the security filter chain, so the "signed in" rule on
> them is observed where the application enforces it, at the method-security interceptor.

## What the change does

Someone who runs their own Stirling-PDF server can bind it to a team on the hosted service. The
server opens a request, hands its administrator a link, and waits. The administrator signs in, lands
on a full-screen page describing the server that is asking, and either approves the request or
declines it. A team member who is not the team's leader could reach that page and could do neither,
with nothing on the page to let them leave it. The change has the page's lookup endpoint report two
things about the signed-in person: whether they may approve this request, and whether they may
decline it. The page uses them to offer a member a **Dismiss** control, which clears the request the
browser remembers and returns to the application without declining anything on the server. The
approve and decline endpoints are not touched, and what they allow is unchanged.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 0 | none |
| 🟢 Low | 2 · The "may approve" field ignores the team a re-authentication is pinned to, so a member of another team is offered a control the server then refuses (#1). Declining a request does not read that pinned team either, which is older than this change (#2) | none before merge. #1 is a one-line change to the field. #2 predates this change and should be raised on its own |

Not merge blocking. The authorization decision itself did not move: the eight recordings that drive
the approve and decline endpoints on both revisions are identical between them. One of the five
recordings of the new fields shows the page saying yes where the endpoint says no.

## Findings

### 1 · 🟢 LOW. A member of another team is told they may connect the server, and then cannot

**File:** [app/saas/src/main/java/stirling/software/saas/accountlink/ConnectController.java:192](app/saas/src/main/java/stirling/software/saas/accountlink/ConnectController.java) ·
**Evidence:** `ConnectViewAuthorityDbTest.aMemberOfAnUnrelatedTeamIsToldTheyMayConfirmAReAuthenticationTheEndpointRefuses` (new on head)

**Background.** A server that is already bound to a team sometimes needs a person's browser signed
in again. That kind of request is pinned, when it is created, to the team the server already belongs
to. Approving one needs only membership of a team, not leadership, so the new "may approve" field is
worked out from membership. The approve endpoint applies a second rule the field does not: the
approver's team has to be the pinned team, and if it is not, the endpoint answers with a conflict so
the page can tell the person they are signed in to the wrong account.

```
  a member of team B opens the link for a request pinned to team A

  page asks for the request       ->  may approve?  member of a team -> yes
                                      may decline?  leads a team     -> no
  page shows an enabled "Connect server" control

  person presses it
  approve endpoint                ->  member of a team?  yes
                                  ->  team B is the pinned team A?  no
                                  ->  409, "you are signed in to a different account"
```

**What is right.** The refusal still happens. Nothing is approved that should not be, the pinned
team is still enforced, and the two fields match the endpoints in every other case the recordings
cover: a leader is offered both, a plain member of the right team is offered approval and not
declining, a person in no team is offered neither.

**What is off.** The description says the lookup "returns approval and decline permissions using the
same active-team resolver as the decision endpoints". It uses the same resolver and not the same
rule. For a pinned request the endpoint has one more test than the field does, so a member of any
other team on the service is shown a control that will fail. The page has a path for exactly this
person, "Use a different account", and the new field steers them away from it.

**Fix.** Carry the pinned team out of the lookup, which already reads the row, and apply the same
test the endpoint applies, so the page can offer the account switch instead.

```java
// ConnectView gains the pinned team id, which lookup already has in hand
boolean canApprove;
if (v.mode() == ConnectRequest.Mode.REAUTH) {
    LeaderTeam member = leaderTeams.resolveMember(auth);
    canApprove = !member.isError() && member.teamId().equals(v.teamId());
} else {
    canApprove = canDeny;
}
```

The regression test is the recording named above, asserting the field is false where it now asserts
the conflict that follows it.

### 2 · 🟢 LOW. Any team leader on the service can decline someone else's pending request

**File:** [app/saas/src/main/java/stirling/software/saas/accountlink/ConnectController.java:243](app/saas/src/main/java/stirling/software/saas/accountlink/ConnectController.java) ·
**Evidence:** `ConnectDecisionAuthorityDbTest.theLeaderOfAnUnrelatedTeamCanDismissAHandshakePinnedToAnother` (identical on both revisions)

This is older than the change under review and is reported, not attributed to it. Declining asks
only whether the caller leads some team. It never reads the team the request is pinned to, while
approving does. So a leader of any team who can name a pending request's id can decline it, and the
server waiting on it is told no. Request ids are 32 random bytes and are not published, so this
needs the id to leak, but the asymmetry with approval is the point: the same row is protected on one
path and not the other. The fix is one line in the decline endpoint, the same pinned-team check the
approve path already makes.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behavior compared | ⚠️ 0 changed, 5 new, 0 removed of 87 | run-to-run noise such as timings and generated values is ignored, so every reported difference is a real difference in what ran. The five new ones are the head-only recordings of the two new fields |
| Behavior changed in code the PR did not touch | ✅ none | nothing outside `ConnectController` moved, and the 74 baseline recordings are byte-identical in digest between the revisions |
| Places that should have the check but do not | ⚠️ → #1, #2 | the new field is missing the pinned-team rule the endpoint applies, and the decline endpoint is missing it outright |
| Tests and recordings for the new behavior | ✅ after stage 5 · ❌ before it | the project's own test for this controller mocks the resolver and drives neither the approve nor the decline endpoint |
| Database queries | ✅ as described | no application query changed. The three queries the comparison reports as new are inserts made by the added test's own seeding of a second team |
| HTTP responses | ✅ not applicable | no recorded request reaches these endpoints over HTTP on either revision |
| Intended changes confirmed by a recording | ✅ | leader offered both, plain member offered neither on a new request, plain member offered approval and not declining on a re-authentication, person with no team offered neither. The endpoints answer the same way in each case |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature List

1. **The lookup endpoint reports whether the signed-in person may approve this request** (`canApprove` on `ViewResponse`).
2. **The lookup endpoint reports whether the signed-in person may decline this request** (`canDeny` on `ViewResponse`).
3. **"May decline" is true only for a team leader**, the rule the decline endpoint applies.
4. **"May approve" is true for a team member when the request is a re-authentication**, and for a team leader otherwise.
5. **The lookup endpoint still answers with the request's details to any signed-in caller**, unchanged.
6. **The approve and decline endpoints are unchanged.**

The frontend changes (the Dismiss control, the remembered request, the account-switch path) are
outside the recording.

### Coverage Matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| May decline reported, leader only | `ConnectViewAuthorityDbTest.theLeaderIsToldTheyMayDoBothAndBothEndpointsAgree`, `#aPlainMemberIsToldTheyMayDoNeitherOnANewHandshakeAndBothEndpointsRefuse` | ✅ added at stage 5, head only |
| May approve reported, member on a re-authentication | `ConnectViewAuthorityDbTest.aPlainMemberIsToldTheyMayConfirmAReAuthenticationButNotDismissIt` | ✅ added at stage 5, head only |
| **May approve ignores the pinned team** | `ConnectViewAuthorityDbTest.aMemberOfAnUnrelatedTeamIsToldTheyMayConfirmAReAuthenticationTheEndpointRefuses` | ❌ **the field and the endpoint disagree** → #1 |
| Details still shown to any signed-in caller | `ConnectViewAuthorityDbTest.someoneWhoBelongsToNoTeamStillSeesTheServerNameAndOriginOfAnyHandshakeTheyCanName` | ✅ added at stage 5, head only |
| Approval unchanged: leader, member, re-authentication, pinned team, no team | `ConnectDecisionAuthorityDbTest`, five tests | ✅ added at stage 5, identical on both revisions |
| Declining unchanged: leader, member, no team | `ConnectDecisionAuthorityDbTest`, three tests | ✅ added at stage 5, identical on both revisions |
| **Declining ignores the pinned team** | `ConnectDecisionAuthorityDbTest.theLeaderOfAnUnrelatedTeamCanDismissAHandshakePinnedToAnother` | ❌ **older than this change** → #2 |
| Everything else the application does | 74 baseline traces | ✅ unchanged |

Before stage 5 every row but the last was ❌: `covers` found no baseline running `ConnectController`,
and none running `LeaderTeamResolver#resolveMember`, the member-only rule the new field uses.

### Suggested Labels

- **`security.authorization`**, [app/saas/src/main/java/stirling/software/saas/accountlink/LeaderTeamResolver.java:41](app/saas/src/main/java/stirling/software/saas/accountlink/LeaderTeamResolver.java) `resolve` and `resolveMember`. This pair is the whole authorization decision for the account-link paths, and it carries no label, so a future review sees the calls without knowing what they decide.

### Behavioral Drift

Nothing changed. Five recordings are new, all of them on the head revision, all of them of the two
new fields. The eight recordings that drive the decision itself are identical between the revisions:

    a team leader approves a new request

    both revisions:  leaderTeams.resolve -> current user -> user's team -> is leader? yes
                       -> ConnectRequestService.approve
                            select ... from account_link_connect_request where request_id=? for update
                            update account_link_connect_request set status='APPROVED', team_id=?, ...
                     200

    a plain member approves the same request

    both revisions:  leaderTeams.resolve -> is leader? no -> 403
                     the request row is not read and not written

    a plain member confirms a re-authentication pinned to their own team

    both revisions:  leaderTeams.resolveMember -> has a team? yes -> approve -> 200

    declining, leader and member

    both revisions:  leaderTeams.resolve decides, and the row is read for update only when it allows

The five new recordings each read the two fields and then call the endpoint each field describes.
Four agree. The fifth is finding #1.

The seventy-four baseline recordings, which cover the MCP security chain, the API-key filter, login,
users, invitations, the licence tier checks, fourteen persistence stores, the failure-events API,
the policy engine, storage encryption, audit, form detection, signing, PDF accessibility and the
saas authentication, account-link, connect, entitlement and billing paths, are byte-for-byte
unchanged in digest between the two revisions.

</details>

<details>
<summary><b>Setup notes</b></summary>

**Recorder.** AppMap Java agent 1.30.1, resolved by the com.appland.appmap Gradle plugin 1.2.0,
JUnit recordings, one per test. The plugin's own `appmap` task is skipped by Gradle 9.7.1 as
NO-SOURCE, so the agent is attached to each recorded subproject's real test task behind `-Pappmap`.
Record command per subproject: `../../gradlew test -Pappmap -PnoSpotless
-PappmapIgnoreTestFailures=true --console=plain` with `STIRLING_FLAVOR=saas`, built by the engine
from `framework: gradle`.

**appmap.yml.** One per recorded subproject (app/proprietary, app/saas), `appmap_dir: build/appmap`.
`stirling.software` in full, with four pure helpers excluded. The project's JWT, API-key, MCP and
Supabase filters labeled `security.authentication`. The Enterprise and Premium aspects, the
Enterprise filter and the licence service labeled `license.gate`. Spring Security's
`AuthorizationFilter.doFilter` and `AuthorizationManagerBeforeMethodInterceptor.invoke` labeled
`security.authorization`. The same configuration as the first trial in this repository.

**Deviation: database.** In-memory H2 through `@DataJpaTest`, the project's default engine at
runtime. No container runtime was available, so Postgres was not used. The row-locking read the
approve and decline paths make is a `SELECT ... FOR UPDATE` on Postgres and a table lock on H2. The
decision under review is taken before that read.

**Deviation: one test class runs on the head revision only.** The record the approval page reads has
no `canApprove` or `canDeny` on the base revision and the lookup method takes no signed-in caller,
so `ConnectViewAuthorityDbTest` would not compile there. Its five recordings are new rather than
changed.

**Deviation: one baseline entry is a thread race.**
`UserAdmissionLockDbTest.twoConcurrentAdmissionsCannotBothTakeTheLastSeat` races two threads for the
last licence seat and drifted between the two passes of one full recording run. Re-checked on its
own it was stable, and it registered as unchanged in every comparison made here.

**Invocation record.**

    node $SKILL/appmap-gold-traces/assets/manage.mjs check  --dir app/proprietary/gold_traces --record
    node $SKILL/appmap-gold-traces/assets/manage.mjs update --dir app/proprietary/gold_traces --dry-run
    node $SKILL/appmap-gold-traces/assets/manage.mjs check  --dir app/saas/gold_traces --record
    node $SKILL/appmap-gold-traces/assets/manage.mjs covers --dir app/saas/gold_traces --name ConnectController
    node $SKILL/appmap-gold-traces/assets/manage.mjs update --dir app/saas/gold_traces
    node $SKILL/appmap-review/assets/review.mjs compare --base appmap-a-base --head appmap-a-head --dir app/proprietary/gold_traces
    node $SKILL/appmap-review/assets/review.mjs compare --base appmap-a-base --head appmap-a-head --dir app/saas/gold_traces
    Run in: the repository root of the Stirling-PDF clone, on each branch in turn.

</details>

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
