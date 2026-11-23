# AppMap Behavioral Review: Concurrent signups stopped from exceeding the licensed user limit

**Revisions:** `appmap-head` (ec1df15b05) vs `appmap-base` (a8c597da95) · **Date:** 2026-09-17 ·
**Commits:** `ec1df15b05` fix(licensing): stop concurrent signups exceeding the licensed user limit (PR 7806)

> ⚠️ **How this review works.** Seventy-seven of the project's JUnit tests were recorded on both
> revisions with the AppMap Java agent (a gold trace: the security filters and gates a request
> passes through, the application code it reaches, the SQL it runs). Seventy-one come from the
> project's own suite, chosen one per subsystem with the refusals the suite already had. Six were
> added at stage 5 of the protocol, after the first comparison showed that nothing in the baseline
> ran the code this change touches. The two sets were compared. Timing and data values are
> excluded, so every change below is a real difference in what ran. Three caveats, stated once.
> The database is in-memory H2, the project's default at runtime, not Postgres. A recording shows
> what each signup ran and how many rows were written, not wall-clock time or the order of two
> threads, so the race test forces its interleaving and the waiting is inferred from the outcome.
> The tests added at stage 5 assert the head revision's stated behavior, so on the base revision
> three of them fail by design and their recordings show the old behavior.

## What the change does

A self-hosted Stirling-PDF server admits only as many accounts as its licence allows. Before an
account is created the server counts the accounts it has and refuses if one more would be too
many. Before this change the count and the insert were two separate steps with nothing holding
them together, so two signups arriving at the last free seat could both count room and both be
created, leaving the server one account over its licence. The change takes a write lock on the
licence settings row before counting and runs the whole signup in one transaction, so the second
signup waits for the first to finish, counts again, and is refused. It also moves the database
backup that follows every signup to after the transaction commits, and a backup that fails no
longer fails the signup.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 1 · A failed database backup after a signup is now logged and swallowed, where before it failed the signup. The description says the uncontended path is unchanged (#1) | say so in the change record, and decide whether a failed backup should reach an administrator by another route |
| 🟢 Low | 1 · A failure after the account row is written now rolls the account back, where before it left a half-made account behind (#2) | none. Note it as a behavior change |

Not merge blocking. The concurrency fix does what the description says: at the last free seat one
signup is admitted where the base revision admitted two, and the uncontended admission and
refusal are unchanged in outcome. Two recorded differences are in the uncontended path the
description says is unchanged, and one of them changes what happens when the backup fails.

## Findings

### 1 · 🟡 MEDIUM: A backup that fails after a signup is now only in the log

**File:** [app/proprietary/src/main/java/stirling/software/proprietary/security/service/UserService.java:591](app/proprietary/src/main/java/stirling/software/proprietary/security/service/UserService.java) (`exportAfterCommit`, the `afterCommit` handler) · **Evidence:** `UserAdmissionDbTest#aFailedBackupDoesNotUndoTheSignup`, changed between revisions, and `#theLastFreeSeatIsGivenToASignup`

**Background.** After every account is created the server exports a backup of its database
(`DatabaseService.exportDatabase`, on the Enterprise edition followed by a notification mail).
Before this change the export ran inside `saveUserCore`, the method that creates the account,
right after the row was written. The change makes `saveUserCore` a transaction and moves the
export to a hook that runs once the transaction commits.

```
base:  saveUserCore -> count -> insert users -> exportDatabase
                                                    |
                                          fails -> exception out of saveUserCore
                                                   the caller reports a failed signup
                                                   the row is already committed

head:  saveUserCore [transaction] -> lock -> count -> insert users -> commit
                                                                        |
                                                            afterCommit -> exportDatabase
                                                                              |
                                                                    fails -> log.error, swallowed
                                                                             the signup has succeeded
```

**What is right.** The export must not run inside the transaction: it opens its own connection,
so it would not see the new row, and on the Enterprise edition it waits on a mail server with no
timeout while the licence lock is held. Moving it after the commit is the right place, and a
committed account should not be reported as a failed signup.

**What is off.** The person signing up, or the administrator adding them, now gets a success
where before they got an error, and the backup that was supposed to follow did not happen. The
only trace of it is an error line in the server log. The description says "No behaviour change in
the uncontended path", and this is the uncontended path. Whoever relied on a signup failing when
the backup failed, or on the backup existing after a successful signup, is not told.

**Fix.** Record the change where people will read it: the description, the release notes. Then
decide how a failed post-signup backup reaches an administrator, for example the same admin
notification the failure-events subsystem already has, and add a test that a failed export is
reported there. The stage 5 test `aFailedBackupDoesNotUndoTheSignup` pins the new behavior on the
signup side.

### 🟢 Low

- **2** · A failure after the account row is written, in the membership sync or anything else
  before the transaction commits, now rolls the account back
  ([UserService.java:506](app/proprietary/src/main/java/stirling/software/proprietary/security/service/UserService.java),
  `@Transactional(rollbackFor = Exception.class)`). On the base revision the row had already been
  committed on its own and stayed behind as a half-made account. This is an improvement, and it
  follows from the transaction the description adds, but it is a change in the uncontended path
  that the description's scope statement does not count. Evidence:
  `UserAdmissionDbTest#aFailureAfterTheRowIsWrittenLeavesNoAccountBehind`, which fails on the base
  revision with the row present.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behavior compared | ⚠️ 6 changed, 0 new, 0 removed of 77 | all six are stage 5 traces of the signup path. The 57 proprietary baseline traces and the 14 saas traces are unchanged |
| Behavior changed in code the PR did not touch | ✅ none | every changed node is in `UserService.saveUserCore`, `UserLicenseSettingsService`, `UserLicenseSettingsRepository` or the after-commit hook the diff adds |
| Places that should have the check but do not | ✅ | the bypass for internal accounts skips the check on both revisions, as intended, and every caller of `saveUserCore` reaches the lock through a transaction |
| Tests and recordings for the new behavior | ✅ after stage 5 · ❌ before it | the project's tests of this path mock the repositories. The head revision's own database test drives the repository lock, not the user service, and exists on the head only |
| Database queries | ✅ as described, one query new | `select ... from user_license_settings where id=? for update` before the count on head. The count, the lookup and the three inserts are unchanged |
| HTTP responses | ✅ not applicable | no recorded request reaches these endpoints over HTTP on either revision |
| Intended changes confirmed by a recording | ✅ | one admitted at the last seat where base admitted two, the locked read before the count, the export after commit, the refusal at the limit with nothing written |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature List

1. **Read the licence settings row under a write lock** (`UserLicenseSettingsRepository.findSettingsForUpdate`, `lockSettings`).
2. **Serialize admission behind that lock** (`UserLicenseSettingsService.lockForUserAdmission`, mandatory propagation, called from `UserService.enforceUserLimit` before the count).
3. **Run the whole of `saveUserCore` in one transaction** so the lock is held until the insert commits and a failure rolls the account back.
4. **Resolve the allowed maximum before taking the lock** and compare the count inline instead of through `wouldExceedLimit`.
5. **Run the database export after the commit** and log, not throw, when it fails.
6. **Leave the bypass for internal accounts as it was.**

The new database test and the unit test for the deferred export are outside the recording.

### Coverage Matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| Locked read of the licence row | every `UserAdmissionDbTest` trace except the bypass (`for update` select on head, absent on base) | ✅ added at stage 5, and it is the drift |
| Admission serialized | `UserAdmissionDbTest#twoSignupsRacingForTheLastSeatAdmitOnlyOne` (fails on base: two admitted) | ✅ added at stage 5, and it is the drift |
| Signup in one transaction | `#aFailureAfterTheRowIsWrittenLeavesNoAccountBehind` (fails on base: the row stays) | ✅ added at stage 5 → #2 |
| Maximum resolved before the lock, count compared inline | `#aSignupAtTheLimitIsRefusedAndNothingIsWritten`, `#theLastFreeSeatIsGivenToASignup` (same outcome on both revisions, `wouldExceedLimit` leaves the path) | ✅ added at stage 5 |
| Export after commit, failure swallowed | `#aFailedBackupDoesNotUndoTheSignup` (fails on base: the failure escapes), `#theLastFreeSeatIsGivenToASignup` (`afterCommit` node on head) | ✅ added at stage 5 → #1 |
| Bypass for internal accounts | `#anInternalAccountIsAdmittedAtTheLimitWithoutTheCheck` | ✅ added at stage 5, same outcome on both revisions |
| The limit arithmetic and the callers that check first | `UserLicenseSettingsServiceMoreTest#wouldExceedLimit_true`, `UserLicenseSettingsServiceTest#enterpriseLicense_returnsLicenseSeatsOnly`, `#noLicense_returnsGrandfatheredLimit`, `UserControllerTest#registerCreatesUserWhenValid`, `InviteLinkControllerTest#generateInviteLinkBlocksOnLicenseLimit`, `InviteLinkControllerMoreTest#refusesAtLicenceLimit` | ✅ baseline, unchanged |
| Everything else the application does | 57 proprietary and 14 saas traces | ✅ unchanged |

Before stage 5 the first six rows were ❌: `covers` found `saveUserCore` in three Mockito
baselines with no SQL and nothing running the licence settings repository, the lock, the export
or the membership sync.

### Suggested Labels

- **`license.gate`** for [UserService.java:626](app/proprietary/src/main/java/stirling/software/proprietary/security/service/UserService.java) `enforceUserLimit`: the last line of defence on the limit is a private method, which the agent does not record, so the decision is visible only through `calculateMaxAllowedUsers` (labeled) and the lock. Making it package-private, or moving the count-and-compare into the labeled service, would put the decision itself in the recording.

### Behavioral Drift

Six traces changed, all added at stage 5, none from the baseline.

    one signup at the last free seat

    base:  saveUserCore
             -> wouldExceedLimit (license.gate)
                  -> count(*) from users, lookup of the internal account
                  -> calculateMaxAllowedUsers (license.gate) -> settings row read twice
             -> insert users, authorities, user_settings
             -> exportDatabase

    head:  saveUserCore [transaction]
             -> calculateMaxAllowedUsers (license.gate) -> settings row read
             -> lockForUserAdmission -> lockSettings -> findSettingsForUpdate
                  -> select ... from user_license_settings where id=? for update
             -> count(*) from users, lookup of the internal account
             -> insert users, authorities, user_settings
             -> commit -> afterCommit -> exportDatabase

    two signups for the last seat, the first held open until the second is done

    base:  two counts of four, two inserts. Six accounts on a licence for five.
    head:  the first locks, counts four, inserts. The second locks (waits), counts five,
           UserLimitExceededException. One insert. Five accounts.

    at the limit: refused on both revisions, nothing written. On head the locked read precedes
    the count. Same outcome.

    a failure after the insert: on base the row stays. On head the transaction rolls back and
    no row remains (#2).

    a failed export: on base the exception leaves saveUserCore with the row committed. On head
    the export runs in afterCommit, its failure is logged, saveUserCore has already returned (#1).

    the bypass: the check does not run on either revision. Same shape.

The fifty-seven proprietary baseline traces, which cover the MCP security chain, the API-key
filter, login, users, invitations, the licence tier checks, the limit arithmetic, the persistence
stores, the failure-events API, the policy engine, storage encryption, audit, signing and
certificates, PDF accessibility and rate limiting, and the fourteen saas traces, are unchanged in
digest between the two revisions.

</details>

<details>
<summary><b>Setup notes</b></summary>

**Recorder.** AppMap Java agent 1.30.1, resolved by the com.appland.appmap Gradle plugin 1.2.0,
JUnit recordings, one per test. The plugin's own `appmap` task is skipped by Gradle 9.7.1 as
NO-SOURCE, so the agent is attached to each recorded subproject's real test task behind
`-Pappmap`. Record command per subproject:
`../../gradlew test -Pappmap -PnoSpotless -PappmapIgnoreTestFailures=true --console=plain` with
`STIRLING_FLAVOR=saas`, built by the engine from `framework: gradle`.

**appmap.yml.** One per recorded subproject (app/proprietary, app/saas), `appmap_dir: build/appmap`.
`stirling.software` in full, with four pure helpers excluded. The project's JWT, API-key, MCP and
Supabase filters labeled `security.authentication`. The Enterprise and Premium aspects, the
Enterprise filter and the licence service labeled `license.gate`. Added for this trial:
`UserLicenseSettingsService.wouldExceedLimit`, `calculateMaxAllowedUsers` and
`getAvailableUserSlots` labeled `license.gate`. Spring Security's `AuthorizationFilter.doFilter`
and `AuthorizationManagerBeforeMethodInterceptor.invoke` labeled `security.authorization`.
`org.springframework.security.web` and `org.springframework.web.filter` shallow, with the chain
wrappers, firewall, matchers, context holders and header writers excluded.

**Deviation: database.** In-memory H2 through `@DataJpaTest`, the project's default engine at
runtime, with a lock wait of ten seconds set on the test's own database URL. No container runtime
was available, so Postgres was not used. Lock waits, timeouts and deadlock detection differ
between the engines.

**Deviation: concurrency.** The race test forces the interleaving (the first signup is held open
until the second has finished or has queued for five seconds). The recording shows the shape of
what each signup ran and the rows written, not the waiting.

**Deviation: JDK.** The build asks for Java 25 and the foojay resolver downloaded Temurin 25.0.4.1.
The machine's JDK 20 launches Gradle.

**Invocation record.**

    node $SKILL/appmap-gold-traces/assets/manage.mjs check  --dir app/proprietary/gold_traces --record
    node $SKILL/appmap-gold-traces/assets/manage.mjs update --dir app/proprietary/gold_traces
    node $SKILL/appmap-gold-traces/assets/manage.mjs check  --dir app/saas/gold_traces --record
    node $SKILL/appmap-gold-traces/assets/manage.mjs update --dir app/saas/gold_traces
    node $SKILL/appmap-review/assets/review.mjs compare --base appmap-base --head appmap-head --dir app/proprietary/gold_traces
    node $SKILL/appmap-review/assets/review.mjs compare --base appmap-base --head appmap-head --dir app/saas/gold_traces
    Run in: the repository root of the Stirling-PDF clone, on each branch in turn.

</details>

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
