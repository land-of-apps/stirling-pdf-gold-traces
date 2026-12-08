# Stirling-PDF: Concurrent signups stopped from exceeding the licensed user limit

<!-- cover:start -->
## At a glance

A self-hosted Stirling-PDF server admits only as many accounts as its licence allows. On BASE, two signups arriving at the same moment for the last free seat were both admitted. PR 7806 fixes that with a lock on the licence row. The review also found that a failed backup after a signup is now only logged, where before it failed the signup, which the PR does not mention. **Concurrency, SQL, access control.** Control case (fixed by HEAD), plus one medium undeclared change.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `a8c597da95`): both signups count the users and both insert a row. The test fails: two accounts for one seat.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `ec1df15b05`): each signup first locks the licence row. The second waits, counts with the first user present, and is refused with `UserLimitExceededException`.

![sequence-head](diagrams/sequence-head.png)

## Reproduce it

```sh
./reproduce.sh            # rebuild both commits and compare the committed recordings
RECORD=1 ./reproduce.sh   # also re-run the tests and re-record
```

Full requirements and steps: [Reproduce the review](#reproduce-the-review).

---
<!-- cover:end -->

track          control, defect on BASE fixed by HEAD, found blind; plus a novel undeclared behaviour change HEAD introduced
    upstream       Stirling-Tools/Stirling-PDF
    what it is     PDF toolbox with a web editor, an admin portal, licence tiers, and a hosted (SaaS) edition
    stack          Java 25, Spring Boot 4.0, Spring Security 7 with JWT and API keys, JPA with H2 by default
                   (Postgres optional), Gradle 9 multi-project (app/common, app/core, app/proprietary, app/saas)
    BASE           a8c597da95   the commit before the change (committed 2026-09-09 13:12 UTC)
    HEAD           ec1df15b05   the change, squash commit of PR 7806 (committed 2026-09-09 13:14 UTC)
    merged         9 Sep 2026
    pull request   7806 "fix(licensing): stop concurrent signups exceeding the licensed user limit"
    known bug      none reported as an issue. The PR fixes a race it describes: two signups
                   at once could both be admitted for the last licensed seat
    found          on BASE, two signups for the last seat are both admitted (the defect the PR
                   fixes, reproduced by a forced interleaving); and on HEAD a failed post-signup
                   database backup is logged and swallowed where before it failed the signup,
                   which the PR description's "no behaviour change in the uncontended path" does
                   not say
    kind           concurrency (BASE), then an undeclared behaviour change (HEAD)

This case was run as a foresight trial. The protocol in [../PROTOCOL.md](../PROTOCOL.md) was run as the
reviewer of a merged pull request with no reported defect, and the case says what it found. The
review is in [REVIEW.md](REVIEW.md). Each stage is recorded below as it happened, with what was
known at the time.

## What the application does

A self-hosted Stirling-PDF server admits a limited number of user accounts. The limit comes from
the licence: a default of five with no licence, the grandfathered count of an older install, the
seats of an Enterprise licence, unlimited on a Server licence, or the allowance of a linked hosted
team. Every way an account comes into being asks the licence settings service whether one more
user would exceed the limit, and the user service asks once more, as the last line of defence,
just before it writes the row. After the row is written the server exports a backup of its
database.

## What the change did

The last line of defence is made safe against two signups arriving at once. Before counting, the
user service takes a write lock on the licence settings row, a single row every server has, and
the whole of `saveUserCore` runs in one transaction, so the lock is held until the new row is
committed. A second signup queues behind the lock, then counts with the first user already
present, and is refused. The lock method is declared to require a surrounding transaction, so a
call without one fails loudly instead of quietly running unlocked. The database export no longer
runs inside the signup: it is registered to run after the transaction commits, and a failure of
the export is logged rather than thrown.

## Stage 1: what was known

The pull request number, its title, and the two commits. Nothing else from the description or
the diff was read until stage 4, and the description itself was read at stage 6.

## Stage 2: the baseline, built with the gold trace skill on BASE

The setup skill's commits and then the gold traces skill's bootstrap, on `appmap-base`.

- **Setup reused from the first trial.** The three setup commits of
  [stirling-pdf-fleet-usage-tier-gate](https://github.com/evlawler/goldtrace-foresight/tree/main/stirling-pdf-fleet-usage-tier-gate) (config, exclusions,
  commands) applied to this BASE as a patch, with no conflicts. The Gradle wiring, the JDK 25
  toolchain through the foojay resolver, `-PnoSpotless`, `-PappmapIgnoreTestFailures`, the two
  `appmap.yml` files and their exclusions and labels are the ones that trial describes. The build
  compiled and the recorded classes ran green before anything was recorded. The full suite was
  not run again for this trial.
- **Recording depth, extended for this subsystem.** The licence gate labels of the first trial
  cover the aspects that refuse Enterprise and Premium endpoints and the service that says which
  licence is running. The user limit is a licence gate of the same kind, decided in
  `UserLicenseSettingsService`. A fourth config commit labels its `wouldExceedLimit`,
  `calculateMaxAllowedUsers` and `getAvailableUserSlots` as `license.gate` in both `appmap.yml`
  files, placed before the plain `stirling.software` entry so the label takes. The user service's
  own last check, `enforceUserLimit`, is private and the agent does not record private methods.
  SQL is captured by the agent's built-in hooks, so a lock taken in the database is visible as a
  statement without any further configuration.
- **Baseline entries.** Trial 1's 56 proprietary and 15 saas entries were the starting point.
  Seven of them name tests that do not exist on 9 Sep: the account-link billing database tests
  (`FreeTierUsageServiceDbTest`, `UsageMeterServiceDbTest`, `PolicyAutomationBillingDbTest`), the
  two form detection controller tests, the saas billing parity test, and `UserAdmissionLockDbTest`,
  which this pull request itself adds. One saas test method was renamed since, so
  `InstanceControllerTest.entitlement_resolvesTeamFromTokenAndMapsSnapshot` stands in for the
  purchased-allowance test. Trial 1's own stage 5 entries were left out. That leaves 50
  proprietary and 13 saas entries from the project's own tests, re-recorded on this BASE.
- **The signup and licence path, covered as a subsystem.** Its tests on BASE are Mockito unit
  tests with the repositories mocked: `UserServiceTest`, `UserServiceMoreTest`,
  `UserLicenseSettingsServiceTest` and `UserLicenseSettingsServiceMoreTest`, the controller tests
  through standalone MockMvc (`UserControllerTest`, `InviteLinkControllerTest`,
  `InviteLinkControllerMoreTest`), and the single sign-on success handler tests. The baseline
  already carried self-registration, the duplicate, the invitation accepted and the invitation
  blocked at the limit from trial 1. Seven entries were added: a user created below the limit,
  refused at the limit with nothing saved, an internal account admitted with the bypass flag, the
  limit check itself, the allowed maximum on an Enterprise licence and with no licence, and an
  invitation refused at redemption once the workspace has filled up.
- **Result.** 57 proprietary and 14 saas entries. `check --record` recorded each twice and found
  all stable. 752 KB and 124 KB sanitized. Twenty-one proprietary entries and one saas entry carry
  the engine's small-trace warning: the refusals and the Mockito-shaped tests that are the only
  recordings of their subsystem.

## Stage 3: the change applied

`appmap-head` at ec1df15b05, the five commits cherry-picked with no conflicts. The same 71
entries re-recorded with the same config: `check --record` found all stable. `update --dry-run`
reported "Would bless 0, unchanged 57" and "Would bless 0, unchanged 14". The baseline alone
flagged nothing.

## Stage 4: the drift and the coverage, before adding anything

`appmap-review compare` of the fresh HEAD recordings against the BASE baselines: proprietary 0
changed of 57, saas 0 of 14, no SQL, no API difference. The project's own tests of this path mock
the repositories, so no trace ran the code the diff touched.

The diff touches five files: `UserLicenseSettingsRepository` gains a query that reads the
singleton row under a write lock (`findSettingsForUpdate`, `lockSettings`),
`UserLicenseSettingsService` gains `lockForUserAdmission` with mandatory transaction propagation,
`UserService.saveUserCore` becomes `@Transactional(rollbackFor = Exception.class)`, its
`enforceUserLimit` resolves the maximum, takes the lock, counts and compares instead of calling
`wouldExceedLimit`, and its database export moves into an after-commit synchronization whose
failure is logged. Two test files: a new `UserAdmissionLockDbTest` that drives the repository lock
directly from two threads, and a `UserServiceTest` case for the deferred export.

`covers` found `saveUserCore` in three baselines (all Mockito, no SQL) and the licence settings
service in three, and nothing running `UserLicenseSettingsRepository`, the lock, the export, the
team membership sync, or a real `UserRepository` on this path. Every caller of `saveUserCore` goes
through the Spring proxy (the two controllers, the invitation controller, the startup setup) or
is inside `processSSOPostLogin`'s own transaction, so the mandatory propagation is met everywhere
the application calls it.

Behaviors the change touches that no unit or integration test covered on either branch, written
down before anything was added:

1. Admission against a real database through the user service: the last free seat given, the
   next signup refused with nothing written, and which statements run between the count and the
   insert.
2. Two signups racing for the last seat. On BASE both should be admitted, on HEAD one. HEAD's own
   test exists on HEAD only and drives the repository lock with a hand-written count and insert,
   not the user service. A recording cannot show time or the order of two threads, and its digest
   excludes both, so a race can only be recorded if the interleaving is forced and the shape of
   what each signup ran is compared.
3. The transaction boundary of `saveUserCore`: a failure after the row is written.
4. The database export: where it runs relative to the signup, and what a failed export does to
   the signup.
5. The bypass for internal accounts, which must skip the check on both branches.

## Stage 5: going deep on those behaviors, on both branches

- **Recording depth** was already widened at stage 2 (`license.gate` on the limit service). SQL
  is captured by default. Nothing was added.
- **Six tests added**, `UserAdmissionDbTest` in app/proprietary, a `@DataJpaTest` on H2 in the
  project's own style, with the real user service and the real licence settings service wired
  from real repositories and the collaborators that decide nothing here mocked. Test-managed
  transactions are switched off so each `saveUserCore` call is its own unit of work, as a request
  handler's call is. No licence is installed, so the limit is the default of five, and each test
  starts with four accounts. H2's lock wait is lengthened from its one-second default so a signup
  made to queue is not cut short. First on HEAD, then cherry-picked onto BASE with no conflicts.
  All pass on HEAD.
  - The last free seat is given to a signup and the backup runs (both branches).
  - At the limit the next signup is refused with `UserLimitExceededException` and nothing is
    written (both branches).
  - Two signups racing for the last seat: the first is held open, uncommitted, after it has
    counted and inserted, and the second arrives. On HEAD the second queues behind the lock until
    the first commits after five seconds, then counts five and is refused: one admitted, count at
    the limit. On BASE the second counts four, inserts and commits, then the first commits: two
    admitted, count one over (fails on BASE: `expected: 1 but was: 2`).
  - The membership sync fails after the row is written: the signup fails and no account is left
    behind (fails on BASE: the row stays, its write was already committed on its own).
  - The database backup fails: the account is kept and the signup succeeds (fails on BASE: the
    backup failure surfaces as `IllegalStateException` out of the signup, with the row written).
  - An internal account with the bypass flag is admitted at the limit without the check (both).
- **Recorded on both sides.** `discover` reported each as adding coverage no entry had: the
  licence settings repository, the real `UserRepository` count and lookup, the SQL of the path.
  `check --record` found all six stable on both branches, failures included. The race is stable
  because its interleaving is forced: the recording's shape does not depend on time. On HEAD
  `update` seeded the six. On BASE it seeded the six.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged nothing.** That is a fact about the project's tests, which
  mock the repositories on this path, not about the change. The coverage matrix at stage 4 said so
  before any test was added.
- **The stage 5 tests showed the change, and one thing more.** All six new traces changed
  between the branches, and every changed node is in the code the diff touched. On HEAD the
  `license.gate` call `wouldExceedLimit` leaves the signup path and `lockForUserAdmission`,
  `lockSettings` and `findSettingsForUpdate` enter it, with a `select ... from
  user_license_settings ... for update` before the count. The race recording has two `insert into
  users` on BASE and one on HEAD, with a refusal in its place. The membership failure leaves no
  row on HEAD. An `afterCommit` node appears on HEAD where the export used to run inline, and the
  export's failure no longer leaves the signup.
- **What a recording can and cannot show here.** It shows, per signup, which statements ran and
  in what order within that signup, that the locked read precedes the count on HEAD, and how many
  rows the two signups wrote between them. It does not show wall-clock time, the order of the two
  threads, or that the second signup waited. The test forces the order so the shape is stable. The
  waiting is inferred from the outcome, not recorded.
- **The result.** The recordings show a behavior change the description does not mention. The
  description says the change is "no behaviour change in the uncontended path". Two recorded
  differences are in the uncontended path. The database export moves to after the commit and a
  failed export is now logged and swallowed where before it failed the signup: that is finding #1,
  medium, since a failed backup is no longer visible to anyone but a log reader. A failure after
  the row is written now rolls the account back where before it left a half-made account behind:
  that is finding #2, low, an improvement that follows from the transaction the description does
  add but that its scope statement does not count. The concurrency fix itself does what the
  description says: one admitted at the last seat where BASE admitted two, and the uncontended
  admission and refusal are unchanged in outcome. The review is in [REVIEW.md](REVIEW.md).
- **Existing defect, not scored.** On BASE two signups for the last seat are both admitted. That
  is the defect the change fixes, and the stage 5 race recorded it. On BASE a failed backup also
  surfaced as a failed signup after the account had been created. Both are existing behavior.
- **Which stage made it visible.** Stage 5. The stage 2 baseline of 71 project tests recorded
  the signup path only through Mockito, so the compare at stage 4 said 0 changed and the
  `update --dry-run` said bless nothing, on a change that adds a row lock and a transaction.
  Source inspection of the diff at stage 4 gave the hypotheses (a lock before the count, an
  export moved to after commit). The six stage 5 tests against a real database, cherry-picked
  onto both branches, turned them into recorded facts: 3 of 6 fail on BASE (`expected: 1 but
  was: 2`, the row left behind, the backup failure out of the signup) and 6 of 6 pass on HEAD,
  with the `select ... for update` and the `afterCommit` node present only in the HEAD traces.
- **Not an artifact of tracing.** The same six tests with the AppMap Gradle plugin removed
  from the build, no agent attached and no recording written: BASE 3 failed of 6, HEAD 0 of 6
  (`files/evidence/no-agent-control-2026-09-21.log`, and the "Control" section of
  [WALKTHROUGH.md](WALKTHROUGH.md)). Omitting `-Pappmap` was not enough: the plugin attaches the
  agent once applied.

## Tooling notes

- A `@DataJpaTest` can run against a database URL of its own with
  `@AutoConfigureTestDatabase(replace = NONE)` and `properties = "spring.datasource.url=..."`. That
  is how the test lengthens H2's lock wait (`LOCK_TIMEOUT=10000`). With the default embedded
  database a signup queued behind the lock for more than a second fails with a lock timeout
  instead of being refused.
- Two services that depend on each other (`UserService` and `UserLicenseSettingsService`, one
  through an `ObjectProvider`) can be wired as two `@Bean` methods in the test configuration. The
  provider resolves lazily.
- Some of the project's entities declare `jsonb` columns, which H2 does not know, so their tables
  fail to create when the whole `stirling.software.proprietary` package is scanned. The failures
  are warnings, and the tables are not used on this path.
- The agent's JUnit recorder writes no recording for a `@ParameterizedTest`. None of the tests
  here are parameterized.
- `check --record` of the 57-entry proprietary set took 15 to 25 minutes per branch on this
  machine, which was shared with other trials. The Gradle passes were two to three minutes each.
  Most of the time was the engine sanitizing one recording per CLI call.
- The other tooling notes of the first trial apply unchanged.

## Where the tests live and what they run against

- All tests are JUnit tests in the repository and run under the project's own Gradle build on
  both branches.
- The database tests run against in-memory H2 through `@DataJpaTest`, the project's default engine
  at runtime. No container runtime was available on this machine, so Postgres was not used. What
  the stand-in cannot show is how Postgres serializes two transactions on the locked row: H2's
  `for update` blocks the second reader the same way, but lock waits, timeouts and deadlock
  detection differ between the engines, and a production race would run on whichever the server
  uses.
- Remote services are mocked by the project's own tests: the Supabase user service is a Mockito
  mock, the JWKS endpoint for the MCP OAuth tests is a MockWebServer, Stripe is mocked, the Keygen
  licence verifier has offline tests only. The database export, which on the Enterprise edition
  ends in a notification mail, is a mock in the stage 5 tests. The project has no contract test,
  recorded fixture, or schema comparison that checks those mocks against the real services.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first, with setup notes at the end
    files/base/        every file the setup added or changed on top of BASE: the root and two
                       subproject build files, the two appmap.yml files, the two manifests, the
                       sanitized baselines, the stage 5 test class, .gitignore, .gitattributes,
                       the AGENTS.md pointer line
    files/head/        the same on top of HEAD, with the stage 5 baselines re-recorded there
    reproduce.sh       preflight, fresh clone, the six focused tests under the agent on both branches
    bin/preflight.sh   dependency check run first by reproduce.sh
    files/evidence/    the clean-clone log and the no-agent log, both dated 2026-09-21
    WALKTHROUGH.md     the same step by step with the expected output

Nothing here is sent to the upstream project.

## Reproduce the review

Step by step with the expected output at each step: [WALKTHROUGH.md](WALKTHROUGH.md).
Unattended:

    ./reproduce.sh              preflight, fresh clone, six focused tests under the agent on base
                                (2026-09-09 13:12 UTC) and head (2026-09-09 13:14 UTC), traces copied out

Needs git, JDK 25, python3, the AppMap CLI and Java agent (the preflight names anything missing
and stops before the first test). No database. The tests use in-memory H2. About eight minutes.
The log of the 2026-09-21 run on a clone that did not exist before it is in
`files/evidence/reproduce-clean-2026-09-21.log`, and its recordings under `traces/`.

## The commits the setup made

On `appmap-base`:

    beb054226 config: AppMap recording of proprietary and saas tests via the Gradle plugin
    622522873 exclusions: leave filter-chain plumbing and pure helpers out of the recordings
    b0c782572 commands: gold-traces manifests with the Gradle record command, one per recorded subproject
    3bb9b964d config: label the licence user-limit decision (UserLicenseSettingsService) license.gate
    57e5b9d83 chore(gold-traces): establish baseline
    89a15c930 stage 5: admission against the licensed user limit through the user service on a real database, on both branches   (cherry-picked from appmap-head)
    e35d7f7dc chore(gold-traces): baseline for the admission coverage

On `appmap-head`, the first five cherry-picked (1b22467b6, fc2036df5, 6a9784ebd, 20e7a9c71, 87f14efae), then:

    cd3142daf stage 5: admission against the licensed user limit through the user service on a real database, on both branches
    c80837418 chore(gold-traces): gold update for the concurrent signup change

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
