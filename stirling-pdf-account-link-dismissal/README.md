# Stirling-PDF: the connect page is told who may approve and who may dismiss

<!-- cover:start -->
## At a glance

When a self-hosted Stirling-PDF server is linked to a hosted team, people confirm or dismiss the link on a connect page. PR 7960 tells that page who may approve and who may dismiss. For a re-sign-in request that belongs to one team, the page tells a member of a different team they may approve, and the server then refuses them. Nothing is approved that should not be; the page just offers a button that fails instead of offering the account switch. **Access control, web requests.** Novel, low, introduced by HEAD.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**A member of the pinned team** (HEAD `c7334fa9ed`): the page says they may approve, and the approve endpoint agrees.

![sequence-right-team](diagrams/sequence-right-team.png)

**A member of another team** (HEAD `c7334fa9ed`): `lookup` still says they may approve, but the approve endpoint rejects them because the request is pinned to a different team.

![sequence-other-team](diagrams/sequence-other-team.png)

## Reproduce it

```sh
./reproduce.sh            # rebuild both commits and compare the committed recordings
RECORD=1 ./reproduce.sh   # also re-run the tests and re-record
```

Full requirements and steps: [Reproduce the review](#reproduce-the-review).

---
<!-- cover:end -->

track          novel, HEAD introduced it (low); blind review of a feature PR
    upstream       Stirling-Tools/Stirling-PDF
    what it is     PDF toolbox with a web editor, an admin portal, licence tiers, and a hosted (SaaS) edition
    stack          Java 25, Spring Boot 4.0, Spring Security 7 with JWT and API keys, JPA with H2 by default
                   (Postgres optional), Gradle 9 multi-project (app/common, app/core, app/proprietary, app/saas)
    BASE           3ae2fbefa7   the commit before the change (the head of the first trial in this repository)
    HEAD           c7334fa9ed   the change (squash commit of PR 7960)
    merged         14 Sep 2026
    pull request   7960 "Fix account-link dismissal for team members"
    known bug      none

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

This is a foresight trial. The protocol in [../PROTOCOL.md](../PROTOCOL.md) was run as the
reviewer of a merged pull request with no reported defect, and the case says what it found. The
review is in [REVIEW.md](REVIEW.md). Each stage is recorded below as it happened, with what was
known at the time.

## What the application does

A person who runs their own Stirling-PDF server can bind it to a team on the hosted service. The
server opens a handshake, hands its administrator a link, and waits. The administrator signs in to
the hosted service, lands on a full-screen page describing the server that is asking, and either
approves the request or declines it. There is a second kind of handshake: a server that is already
bound and only needs someone's browser signed in again. That one is pinned at creation to the team
the server already belongs to.

Who may do what is decided by one resolver. Approving a new handshake needs a team leader.
Approving a re-authentication needs only a member of a team. Declining needs a team leader in both
cases. A caller who belongs to no team may do neither.

## What the change did

The endpoint that feeds the approval page now also tells the caller two things about themselves:
whether they may approve this handshake, and whether they may decline it. The page uses them to
choose which controls to render. The decision endpoints themselves are not touched.

## Stage 1: what was known

The pull request number, its title, and the two commits. Nothing else from the description or the
diff was read until stage 4, and the description itself was read at stage 6.

## Stage 2: the baseline, built with the gold trace skill on BASE

The setup skill's three commits from the first trial in this repository
([stirling-pdf-fleet-usage-tier-gate](../stirling-pdf-fleet-usage-tier-gate/)) cherry-picked onto
`appmap-a-base` at 3ae2fbefa7, then the gold traces skill's bootstrap. That trial's README records
every tooling trap this setup already hit: the Gradle plugin's own `appmap` task being skipped as
NO-SOURCE under Gradle 9 and the agent being attached to each subproject's real test task behind
`-Pappmap` instead, `-PnoSpotless` because the formatter needs a JDK 21 or newer launcher,
`-PappmapIgnoreTestFailures` so a failing assertion still yields its recording, the JDK 25
toolchain fetched by the foojay resolver. The configuration, the exclusions and the labels are
that trial's, unchanged.

- **Recording depth, decided from the stack.** `stirling.software` in full. The project's own
  request filters labeled `security.authentication` and `security.authorization`, the licence
  aspects and the licence service `license.gate`, Spring Security's URL-level authorization filter
  and the method-security interceptor `security.authorization`,
  `org.springframework.security.web` and `org.springframework.web.filter` shallow with the chain
  wrappers, firewall, matchers and header writers excluded. Two `appmap.yml` files, one per
  recorded subproject, each with its own `gold_traces`.
- **Coverage.** The first trial's seventy-one entries were re-recorded on this BASE, which is one
  commit later than that trial's. Fifty-six proprietary entries came over unchanged. The saas set
  grew from fifteen to eighteen: BASE's account-link and connect subsystem is where this trial
  sits, so the connect handshake was covered as a subsystem, with the approval of a pending
  handshake, the refusal of an approver from another team, and the one-time collection of the
  server's credential. Every entry's recording path was taken from a
  recording the agent produced, never guessed. `check --record` recorded all seventy-four twice and
  found them stable. Sanitized, the proprietary baseline is 856 KB and the
  saas baseline 352 KB.
- **The shape of the suite, saas side.** Every saas test on BASE is a Mockito unit test: no Spring
  context, no database, no live server. They are kept because they are the only recordings the
  suite offers of each saas subsystem, which is what the first trial found too. The controller
  behind the approval page has one test class on BASE and it covers only the authorize URL the
  controller builds.

## Stage 3: the change applied

`appmap-a-head` at c7334fa9ed, the four setup commits cherry-picked with no conflicts. The same
seventy-four entries re-recorded with the same config. `update --dry-run` reported "Would bless 0,
seeded 0, unchanged 56" for the proprietary subproject and "unchanged 18" for the saas one.
`check --record` found the eighteen saas entries stable. On the proprietary side it reported one
entry as drifting between its two runs: `UserAdmissionLockDbTest.twoConcurrentAdmissionsCannotBothTakeTheLastSeat`,
which races two threads for the last licence seat. Re-checked on its own it recorded twice and was
stable, and the recording the dry run compared matched its baseline. It is an intermittent race in
the test, not a change in the application, and it is the one entry in this baseline whose
recording cannot be relied on to be identical run to run.

## Stage 4: the drift and the coverage, before adding anything

`appmap-review compare` of `appmap-a-head` against `appmap-a-base` with the stage 2 entries:
proprietary 0 changed of 56, saas 0 changed of 18, no SQL added or removed, no API difference. The
baseline alone flagged nothing.

The diff was then read for the coverage matrix. It touches one Java file in the application,
`ConnectController`: the record the approval page reads gains two fields, and the method behind
the page gains the signed-in caller as a parameter so it can fill them in. One field is true when
the caller leads a team. The other is true when the caller leads a team, or, for a
re-authentication, merely belongs to one. The approve and decline endpoints are not touched. The
rest of the diff is its unit test, four frontend files and one translation file, all outside the
recording.

`covers` found no baseline running the controller at all. It found `LeaderTeamResolver#resolve`
run by two saas traces, through a different controller, and `resolveMember`, the member-only
variant the new field uses for a re-authentication, run by nothing.

Behaviors the change touches that no unit or integration test covered on either branch, written
down before anything was added:

1. Who may approve and who may decline, decided against real team and membership rows rather than
   a mocked resolver. Every test of this controller on both branches mocks the resolver, so
   nothing shows what makes someone a leader, and nothing drives the approve or decline endpoint
   at all.
2. Whether the two new fields agree with what the two endpoints actually do for the same caller.
   The new unit tests assert the fields against a mocked resolver, so a field that disagreed with
   the endpoint would still pass.
3. The member-only variant of the resolver, which the new field uses for a re-authentication and
   which the approve endpoint has used all along. Nothing ran it on either branch.

## Stage 5: going deep on those behaviors, on both branches

- **Recording depth** was not widened. The subsystem was already recorded in full at stage 2. What
  was missing was a test that reached it.
- **Thirteen tests added**, in the project's own styles, first on HEAD and then cherry-picked onto
  BASE. Every one passes on every branch it exists on.
  - `ConnectDecisionAuthorityDbTest` (saas, 8 tests, `@DataJpaTest` on H2), on **both** branches.
    Two teams are seeded with real rows: acme with a leader and a plain member, another team with
    its own leader, and one account in no team. Each test drives the controller the way a browser
    does, through the real resolver, so leadership comes out of the membership table. The leader
    approves a new handshake and the row is bound to their team. The plain member is refused and
    the row is left alone. The plain member confirms a re-authentication pinned to their own team.
    A re-authentication pinned to another team is refused with a conflict. The leader declines a
    pending handshake. The plain member cannot decline even for their own team. The account with
    no team is refused on both endpoints. The leader of an unrelated team is refused on approval
    and succeeds at declining.
  - `ConnectViewAuthorityDbTest` (saas, 5 tests, `@DataJpaTest` on H2), on **HEAD only**. Each test
    reads the two new fields for one caller and then calls the endpoint each field describes, so a
    field that disagreed with the answer would show. This class cannot exist on BASE: the record
    the page reads has no such fields there and the method takes no signed-in caller, so it would
    not compile. That is stated here rather than worked around.
  - The saas subproject had no Spring test on this revision, so it gains the
    `spring-boot-starter-data-jpa-test` dependency that app/proprietary already declares and that
    the project's main branch later added to saas as well.
- **Recorded on both sides.** `check --record` found all thirty-one saas entries stable on HEAD and
  all twenty-six on BASE. The eight shared tests carry between 7 and 12 SQL statements each, which
  is the point of them: the leadership decision is read from the database.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged nothing.** Zero traces changed. That is a fact about the
  baseline, not about the change: nothing in the project's own suite ran the controller the diff
  touches. The coverage matrix at stage 4 said so before any test was added.
- **The stage 5 tests showed the enforcement standing still.** The eight tests that run on both
  branches produced recordings that are identical between them, down to the digest. Who may
  approve and who may decline did not move. That is the strongest thing this trial can say about a
  change that adds a disclosure of an authorization decision: the decision itself is untouched.
- **The five HEAD-only traces show what the page is now told,** and four of the five agree with
  the endpoint they describe. The fifth is the finding.
- **The result.** The recordings show a behavior the description does not mention, and the review
  names it as a low finding. A member of a team the handshake has nothing to do with is told they
  may approve a re-authentication, and the approve endpoint then refuses them with a conflict. The
  description says the lookup "returns approval and decline permissions using the same active-team
  resolver as the decision endpoints", which is true of the resolver and not true of the endpoint:
  approving a re-authentication also requires the caller's team to be the team the handshake is
  pinned to, and the new field does not carry that second check. Nothing else changed in the
  eighty-seven traces.
- **One existing defect, reported and not scored.** Declining a handshake does not read the team
  the handshake is pinned to. Any team leader on the hosted service who can name a pending
  handshake's id can decline it, including one belonging to another team. The recording that shows
  this, `theLeaderOfAnUnrelatedTeamCanDismissAHandshakePinnedToAnother`, is identical on both
  branches, so it is a defect this change neither introduced nor touched.

## Tooling notes

Everything in the first trial's tooling section still applies. New here:

- One baseline entry, the concurrent licence-seat test, is a thread race, and its recording drifted
  between the two passes of one full run and not between the two passes of a focused run. A gold
  set that keeps a concurrency test has to expect this. It did not register as a change in any
  comparison made for this case.
- A test class can only be a gold trace on both branches when it compiles on both. The record the
  approval page reads gained two fields, so the tests that read them exist on HEAD only and appear
  in the comparison as new traces rather than changed ones. That is the honest shape of the result
  and needs no workaround.
- The comparison reported three new SQL statements on HEAD. All three are inserts made by the new
  test's own seeding of a second team, not application behavior. A reader of a compare summary has
  to check which recording a new query came from before calling it a change.

## Where the tests live and what they run against

- All tests are JUnit tests in the repository and run under the project's own Gradle build on both
  branches.
- The database tests run against in-memory H2 through `@DataJpaTest`, which is the project's
  default engine at runtime. No container runtime was available on this machine, so Postgres was
  not used. What the stand-in cannot show is a difference in how Postgres would plan the row-locking
  read the approve and decline paths use, which is a `SELECT ... FOR UPDATE` in Postgres and a table
  lock in H2. The decision under review is taken before that read, so the substitution does not
  touch it.
- Remote services are mocked by the project's own tests: the Supabase user service is a Mockito
  mock, the JWKS endpoint for the MCP OAuth tests is a MockWebServer, the Keygen licence verifier
  has offline tests only, Stripe is mocked. The project has no contract test, recorded fixture, or
  schema comparison that checks those mocks against the real services.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first, with setup notes at the end
    files/base/        every file the setup added or changed on top of BASE: the root and two
                       subproject build files, the two appmap.yml files, the two manifests, the
                       sanitized baselines, the shared stage 5 test class, .gitignore,
                       .gitattributes, the AGENTS.md pointer line
    files/head/        the same on top of HEAD, plus the head-only stage 5 test class
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison for both subprojects

Nothing here is sent to the upstream project.

## Reproduce the review

Needs git, Node, the AppMap CLI at `~/.appmap/bin/appmap` (3.201 or newer) or `appmap` on PATH,
and the skills from getappmap/skills (the script clones them next to this folder if absent).

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare

Re-recording needs a JDK 17 or newer to launch Gradle, network access for Gradle to download the
Java 25 toolchain and the dependencies, and about ten minutes per branch. No database is needed.
The tests use in-memory H2.

## The commits the setup made

On `appmap-a-base`:

    001478686  config: AppMap recording of proprietary and saas tests via the Gradle plugin
    deae7fe11  exclusions: leave filter-chain plumbing and pure helpers out of the recordings
    06e866c7e  commands: gold-traces manifests with the Gradle record command, one per recorded subproject
    be24b2144  chore(gold-traces): establish baseline on 3ae2fbefa7
    04ad1a13f  stage 5: who may approve and who may dismiss a connect handshake
    e0d950f03  chore(gold-traces): baseline for the connect decision coverage

On `appmap-a-head`, the first three cherry-picked (cbe6872bb, 63c62d7df, 4e0340783) along with the
stage 2 baseline (17d99538d), then:

    a96b12305  stage 5: who may approve and who may dismiss a connect handshake
    f415c8ee0  chore(gold-traces): gold update for the connect decision and page authority
    1ed940551  stage 5: the page flag for a member of an unrelated team, and what the endpoint answers

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
