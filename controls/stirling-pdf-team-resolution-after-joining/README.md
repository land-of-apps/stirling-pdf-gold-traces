# Stirling-PDF: which team a person's pages belong to once they have joined another team

<!-- cover:start -->
## At a glance

On the hosted service a person can belong to more than one team, and their account records which team they are billed against. On BASE, the pages and checks picked the person's oldest team membership instead, so after joining another team they saw and acted for the wrong team, including the leadership check for linking a server. PR 7797 resolves the team from the account's own team id. **Access control, billing, SQL.** Control case: the defect is on BASE and HEAD fixes it.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `235d8fde37`): the resolver takes the person's oldest membership. The test fails.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `815d655bae`): `UserTeamResolver` reads the account's team id and the membership for that team, and checks leadership there.

![sequence-head](diagrams/sequence-head.png)

## Reproduce it

```sh
./reproduce.sh            # rebuild both commits and compare the committed recordings
RECORD=1 ./reproduce.sh   # also re-run the tests and re-record
```

Full requirements and steps: [Reproduce the review](#reproduce-the-review).

---
<!-- cover:end -->

track          control, defect on BASE fixed by HEAD; blind review of a feature PR, the finding is what the PR fixes
    upstream       Stirling-Tools/Stirling-PDF
    what it is     PDF toolbox with a web editor, an admin portal, licence tiers, and a hosted
                   service that self-hosted instances can link themselves to
    stack          Java 25, Spring Boot 4.0, Spring Security 7 with JWT and API keys, JPA with H2 by
                   default (Postgres optional), Gradle 9 multi-project (app/common, app/core,
                   app/proprietary, app/saas)
    BASE           235d8fde37   the merge base of the pull request with main
    HEAD           815d655bae   the tip of the pull request branch
    state          merged 7 Sep 2026 as 1b0941c4f
    pull request   7797 "fix(billing): resolve a user's team from users.team_id, not their oldest
                   membership"
    known bug      none reported against the change itself

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

Nineteen files, 452 lines added and 172 removed, almost all in the hosted subproject. The review is
in [REVIEW.md](REVIEW.md).

## What the application does

Every signed-in person in the hosted service belongs to a team, and the team decides almost
everything they see: the wallet and plan pages, the invoices, the payment method, the usage
figures, who may change the spending cap, and which team a self-hosted instance gets bound to when
they link one.

Two records say which team that is, and they can disagree. The `users.team_id` column on the
person's own row is what billing charges against, and accepting an invitation repoints it at the
team they joined. The membership table holds one row per team they belong to, and accepting an
invitation *adds* a row without removing the one for their own original team.

## What the change does

Before it, the read endpoints picked the person's oldest membership row. After it, they read
`users.team_id`, and take the role from the membership row for that team. The rule now lives in one
new class, `UserTeamResolver`, which the wallet, invoices, payment-method, procurement, legal,
usage and account-link paths all call, and the old "oldest membership" query is deleted.

## Stage 1: what was known

The pull request number, its title, the branch tip and the merge base. The diff was read at
stage 4.

## Stage 2: the baseline, on BASE

The instrumentation and manifest built for the earlier hosted cases, applied unchanged: thirty-eight
recordings of `app/saas`, all from the project's own existing tests, recorded twice, checked stable,
then blessed. No test was written at this stage.

## Stage 3: the change applied

The same instrumentation and the same manifest on the branch tip.

## Stage 4: the drift and the coverage, before adding anything

The comparison is not silent this time: five of the thirty-eight recordings changed, no recording
was added or removed, no query appeared or disappeared, and no interface changed. The five are the
three wallet tests, the team-leader security test and the fleet-usage test, and in each of them the
head recording simply has calls to `UserTeamResolver.teamId` and `UserTeamResolver.isLeader` where
the base recording had the controller doing the work inline.

That is drift *observed* rather than drift *judged*, and on its own it proves only that the new
resolver is on the path. It cannot say which team either revision picks, because all five tests
hand the controller a mocked repository, and a mock returns whatever the test told it to. The
question the change exists to answer (a person with two memberships, whose oldest is not the team
they are billed against) cannot be posed to a mock at all.

Behaviours the change touches that no recording covered:

1. Which team the usage figures count, for someone who has joined another team.
2. Which team an account link binds an instance to, and whether leadership is checked against the
   team the person is billed against or some other team they happen to lead.
3. Whether anything changes for the ordinary person who has only ever had one team.

## Stage 5: going deep on those behaviours, on both branches

One class, three tests, against a real Postgres 16 in a container through Testcontainers rather
than the in-memory database the project defaults to, because the whole scenario is two rows in the
membership table with different creation times and a foreign key pointing at the newer one.

The fixture is a genuine joined member: they lead their own home team, they later accepted an
invitation into a colleague's team, `users.team_id` points at the colleague's team, and both
membership rows survive. The home team holds three people, the joined team five.

The endpoints under test are built reflectively, filling each constructor parameter with a real
repository, a resolver built the same way, or a stand-in. That is what lets the identical test
source run on both revisions: the constructors gained a collaborator, but the behaviour under test
did not.

| Test | BASE | HEAD |
| --- | --- | --- |
| the usage page counts the team the person is billed against | fails, counts 3, the home team | passes, counts 5 |
| binding an instance needs leadership of the team the person is billed against | fails, binding is allowed | passes, refused with 403 |
| someone who has never joined another team is unaffected | passes | passes |

Failures on either side are that revision's behaviour recorded, not broken tests.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline saw the new call but could not judge it.** Five recordings changed, and
  every one of the changes is "the resolver is now called". The stage 4 coverage question is what
  turned that into the real question, and the answer needed a database.
- **The change fixes a real defect, and the recordings show it fixed.** On the base revision a
  person who has joined another team is shown their old home team's figures while being charged
  against the team they joined. The usage page counted three people instead of five, from a
  different team.
- **The same defect was an authorization mismatch, not only a reporting one, and the pull request
  does not say so.** On the base revision, that person could bind a self-hosted instance, because
  the check was "do you lead your oldest team" and they do lead their own home team. The instance
  was then bound to the home team while their usage was billed to the joined one. On the head
  revision the same call is refused, because they are only a member of the team they are billed
  against. Anything the account link grants (the device credential, the entitlement the instance
  reads, the usage it reports) was being attached to a team on the strength of a role held
  somewhere else.
- **A pre-existing defect the recordings put a number on.** The usage endpoint loads the team's
  memberships and then reads each member's username, and each of those reads pulls that member's
  authority rows in a separate statement: two extra statements for a three-person team, four for a
  five-person team. It is on both revisions, it is on main today, and it is not this change's
  fault. But this change makes it bigger in the common case, because the team now resolved is the
  shared team rather than a personal one.
- **What was ruled out.** No new outbound call, no transaction-boundary change, no interface
  change, and no net new query: the head replaces the old "all memberships ordered by age, joined
  to teams" query with a narrower "membership for this team and this user" one, and the usage path
  drops a query outright because the team no longer has to be looked up at all.
- **The result.** A defect repaired, with a security-relevant half the description does not
  mention. That half is a finding of medium severity, because binding an instance on the strength
  of a role held in another team needs an existing account rather than a stranger. Alongside it a
  pre-existing N+1 worth a separate issue, a finding of low severity because it costs one query
  per team member on a single reporting endpoint. Nothing here argues against the change.

What upstream should be told: the old rule was deciding authorization as well as display, so the description should say that a joined member could bind an instance on the strength of leading another team, and the usage endpoint's per member authority query is worth fixing separately.

## A gap in the recording itself, worth reporting to AppMap

`TeamSecurityExpressions.isCurrentUserTeamLeader()` is the method Spring Security calls to decide
whether a caller may change a team's spending cap, and it appears in none of the forty-one
recordings, on either revision, although the class is instrumented and three of its sibling methods
(`isTeamLeader`, `isTeamMember`, `currentUserTeamId`) are recorded from the same tests. The methods
that vanish are the no-argument ones whose names read like property getters (`isCurrentUserTeamLeader()`,
the private `getCurrentUser()`) which is consistent with the agent skipping bean accessors. The
effect is that an authorization decision is invisible in the trace: on the head revision it is only
visible at all because the work moved into `UserTeamResolver.isLeader(User)`, which takes an
argument.

## Size, coverage, and what it cost

`app/saas` is the hosted subproject. The `app/proprietary` subproject alongside it is 679 Java
source files, about 78,000 lines of main code, 291 test files, about 64,000 lines, 2,816 test
methods.

- **Tests written to build the baseline: none.** They are the project's own tests.
- **Traces in the baseline coming in: 38**, built in the earlier cases and reused.
- **Behavioural coverage, estimated: a quarter to a third**, judged by which classes and boundaries
  the recordings reach rather than by lines. For this change the more useful measure is different:
  the baseline reached five of the changed flows, and judged none of them, because every one of
  those five runs against mocked repositories. Reach is not the same as evidence.
- **Tests added for this pull request: three.** Two produced the evidence, one is the control.
- **Tests worth keeping: all three.** They are the only tests in the repository that hold two
  memberships for one person, which is the shape the whole change is about. They need a container
  runtime and take about fifteen seconds together, most of it starting Postgres.
- **Traces worth keeping: three**, about 78 KB. The hosted baseline grows from 38 to 41.

The pull request ships good tests of its own, including a real-database one that pins the two-row
fixture at the repository level. What the three here add is the endpoints: the usage figure and the
account-link authority decision, driven end to end on both revisions.

## Where the tests live and what they run against

- All three are JUnit tests in the repository and run under the project's own Gradle build on both
  branches.
- They run against a real Postgres 16 started by Testcontainers, so a container runtime is needed.
  Podman works through the same socket as Docker, and the class skips itself when neither is
  present. No credentials are involved.
- Nothing on these paths calls a remote service, so nothing is mocked out to the network. The
  collaborators that are stood in for (the audit repository, the audit configuration) are not
  read on the path under test.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first
    files/base/        every file the setup added on top of BASE: the root and subproject build
                       files, the appmap.yml, the gold trace manifest, the 41 sanitized baselines,
                       and the stage 5 test class
    files/head/        the same on top of HEAD, with everything re-recorded there
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison

Nothing here is sent to the upstream project.

## Reproduce the review

Needs git, Node, the AppMap CLI at `~/.appmap/bin/appmap` (3.201 or newer) or `appmap` on PATH, and
the skills from getappmap/skills, which the script clones next to this folder if they are absent.

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare
