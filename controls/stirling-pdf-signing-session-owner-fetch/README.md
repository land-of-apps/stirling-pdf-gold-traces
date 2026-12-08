# Stirling-PDF: the signing session owner is fetched with the session

<!-- cover:start -->
## At a glance

When a signing session is finalised, Stirling-PDF loads the session with its participants and then needs the session's owner. On BASE, the query did not load the owner, so reading it after the query returned failed with a LazyInitializationException. PR 7846 adds the owner to the same query. **Resiliency, SQL.** Control case: the defect is on BASE and HEAD fixes it.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `bcb2b45022`): one query for the session and participants; reading the owner afterwards raises `LazyInitializationException`.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `3ab5f55c1e`): the same query now joins the owner (and its authorities come back), so the owner can be read after it returns.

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
    what it is     PDF toolbox with a web editor, an admin portal, licence tiers, and signing workflows
    stack          Java 25, Spring Boot 4.0, Spring Security 7 with JWT and API keys, JPA with H2 by default
                   (Postgres optional), Gradle 9 multi-project (app/common, app/core, app/proprietary, app/saas)
    BASE           bcb2b45022   the commit before the change
    HEAD           3ab5f55c1e   the change (squash commit of PR 7846)
    merged         07 Sep 2026
    pull request   7846 "Fetch the session owner when loading a signing session for finalisation"
    known bug      none reported against the change itself

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

This is a foresight trial. The protocol in [../PROTOCOL.md](../../PROTOCOL.md) was run as the reviewer
of a merged pull request, and this file says what it found, stage by stage, with what was known at
the time. The review is in [REVIEW.md](REVIEW.md).

## What the application does

A signing workflow in Stirling-PDF has an owner, a document, and participants who sign it. When the
last participant has signed, the server finalises the document: it applies the wet signatures and,
if the workflow asks for one, appends a summary page that names the owner and lists who signed and
when. The session is loaded from the database by one repository query and the document is then
built outside any transaction.

## What the change did

It added the owner to that query. One line of JPQL in
`WorkflowSessionRepository.findBySessionIdWithParticipants`, which fetched the participants and now
fetches the owner as well. No other file, and by the author's own note no test, because the
workflow entities use `jsonb` columns and a test on the project's default H2 engine would have
needed scaffolding for a one-line change.

## Stage 1: what was known

The pull request number, its title, and the two commits. The description and the diff were not read
until stage 4.

## Stage 2: the baseline, built with the gold trace skill on BASE

- **Toolchain.** The build asks for Java 25 through the foojay toolchain resolver. Maven Central
  answered every request from this machine with HTTP 429, so a machine-local Gradle init script
  points the build at the Google mirror of Maven Central and keeps the AppMap agent's own
  resolution off the plugin portal. That file is not part of the case and is not committed
  anywhere. With it, dependency resolution and the agent at 1.30.1 both work.
- **Ordinary clone, not a worktree.** Recorded first in a linked git worktree, where the agent
  prints "Current git repository is an unsupported configuration" and writes no git metadata. In an
  ordinary clone the metadata is correct, so the case was recorded there.
- **Recording depth, decided from the stack.** `stirling.software` in full, with the project's own
  request filters labelled (`security.authentication`, `security.authorization`, `license.gate`),
  the licence aspects and licence service labelled, Spring Security's authorization filter and
  method interceptor labelled, and the Spring Security and servlet filter chains shallow. Three
  boundaries were added for this case and kept narrow: the transaction interceptor, the Spring Data
  repository methods, and the outbound HTTP client. Without them a query that stops being issued,
  or a transaction that stops opening, leaves no trace at all, and a layer that is not recorded
  looks exactly like a layer that did nothing.
- **Coverage, from the project's own tests only.** No test was written at this stage. Forty-nine of
  the project's existing tests were recorded and blessed as the baseline, covering login and the
  API-key filter, the MCP security chain, rate limiting, users and invitations, teams, the policy
  engine, storage and encryption, audit, failure events, certificates and signature validation,
  PDF accessibility, and a spread of persistence tests.

## Stage 3: the change applied

`appmap-head` at 3ab5f55c1e with the same instrumentation cherry-picked. The same 49 entries
re-recorded with the same config, all stable across two recordings.

## Stage 4: the drift and the coverage, before adding anything

The comparison of the 49 head recordings against the 49 baselines: nothing changed, no SQL added or
removed, no API difference. That result is about the baseline, not about the change. The skill's
`covers` question said so plainly: no baseline recording runs `WorkflowSession`, none runs
`findBySessionIdWithParticipants`, none runs `SigningFinalizationService`. The three recordings
whose names contain "workflow" drive certificate validation, which is a different path.

Reading the diff for the coverage matrix then showed why. The change touches one query method, and
the behaviour that depends on it, finalising a document with a summary page, needs a real PDF, wet
signature images and a storage backend, so it is out of reach of a test at this level. What is in
reach is the fetch graph itself: whether the session, once the query has returned and the
persistence context is gone, can still name its owner.

Behaviours the change touches that no test covered on either revision, written down before anything
was added:

1. Loading a signing session from a database at all. Every existing workflow test mocks the
   repository.
2. Reading the owner of a loaded session after the loading transaction has ended, which is what
   the summary page does.
3. Reading the participants of a loaded session in the same state, which the change must not break.

## Stage 5: going deep on those behaviours, on both branches

- **Recording depth** was widened once, at stage 2, and not again.
- **One test class, two tests**, written in the project's own style and placed on both branches:
  `WorkflowSessionFinalisationFetchDbTest`, a `@DataJpaTest` against Postgres 16 in a container,
  skipped when Docker is absent. Postgres rather than H2 because the workflow entities use `jsonb`
  columns, which is the reason the pull request gives for shipping no test. The class opts out of
  the test-managed transaction, seeds a session with an owner and one signer in its own
  transaction, then calls the repository with no transaction open, which is how finalisation calls
  it in production with open session in view disabled.
  - `theSessionCanStillNameItsOwnerAfterTheQueryReturns` fails on BASE with
    `org.hibernate.LazyInitializationException: Could not initialize proxy [User#1] - no session`
    and passes on HEAD.
  - `theSessionCanStillListItsParticipantsAfterTheQueryReturns` passes on both and guards the
    fetch the change had to preserve.
- **Recorded on both sides.** `discover` reported both as adding coverage no existing entry has,
  and `check --record` found both stable on both branches, the failure included.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged nothing.** Zero of 49 traces changed. The coverage question
  at stage 4 said why before any test existed: nothing in the baseline runs the changed code.
- **The stage 5 tests showed the change.** Both new traces differ between the branches, and the
  difference is the query: the session query gains a join on `users` and the owner's columns.
- **They also showed one thing the description does not mention.** On HEAD every session load
  issues a second query for the owner's authorities, because `User.authorities` is eager, and the
  owner row pulled into the session object includes the password hash and API key columns while
  only the username is read. One extra round trip per load, and credentials held in memory for the
  length of finalisation. That is the finding, low severity, in [REVIEW.md](REVIEW.md).
- **The existing defect on BASE is reported and not scored.** The base failure is the bug the
  change fixes.
- **The result.** A finding, low severity. The change does what it says.

## Size, coverage, and what it cost

The subject is one subproject of a large application: `app/proprietary` is 679 Java source files
and about 78,000 lines of main code, with 291 test files, about 64,000 lines, and 2,816 test
methods.

- **Tests written to build the baseline: none.** The baseline is made of tests the project already
  had. That is the model. Existing tests give breadth, and breadth is all a baseline needs.
- **Traces in the baseline: 49**, about 750 KB sanitized, roughly 15 KB each. They were chosen one
  to three per subsystem from the existing suite, preferring the ones with integration shape and
  keeping the refusal cases.
- **Behavioural coverage, estimated: a quarter to a third of the subproject's behaviour, and most
  of its entry points.** The 49 traces run 158 distinct application classes. By kind, they reach 27
  of 50 controller classes, 10 of 10 request filters, 14 of 40 repositories, and 7 of 61 service
  classes. The entry points and the security and persistence boundaries are well covered, which is
  where behaviour is decided. Internal services are not, because so many of the project's tests are
  Mockito unit tests that never reach them. Treat the figure as an estimate from class names and
  recorded call trees, not a measurement.
- **Tests added for this pull request: two**, in one class. That was enough to turn "nothing
  changed" into a recorded difference and a finding, and enough to reproduce the original failure
  on the base revision.
- **Tests worth keeping: both.** One proves the owner is loaded with the session, which is the
  whole point of the change and the thing a future refactor of the query would silently undo. The
  other proves the participants still are. They are ordinary JUnit tests and they stay in the
  suite.
- **Traces worth keeping: two**, one per test, about 21 KB. The baseline grows from 49 to 51.

The shape of the cost is worth stating plainly. The baseline is a one-off that writes no tests. Per
pull request the recurring cost is a re-record and a comparison, which is a CI job, and a test only
when the comparison says nothing reached the change. Here that was one class of two tests for a
one-line change, and the permanent addition to the repository is those two tests and their two
traces.

## Where the tests live and what they run against

- Both tests are JUnit tests in the repository and run under the project's own Gradle build on both
  branches.
- They run against Postgres 16 in a container through Testcontainers, and skip themselves when no
  container runtime is present. Postgres is used because the workflow entities map `jsonb` columns.
- No remote service is involved on this path, so nothing is mocked.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first
    files/base/        every file the setup added on top of BASE: the root and subproject build
                       files, appmap.yml, the gold trace manifest, the 51 sanitized baselines,
                       the stage 5 test class, .gitignore, .gitattributes
    files/head/        the same on top of HEAD, with the stage 5 baselines re-recorded there
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison

Nothing here is sent to the upstream project.

## Reproduce the review

Needs git, Node, the AppMap CLI at `~/.appmap/bin/appmap` (3.201 or newer) or `appmap` on PATH, and
the skills from getappmap/skills, which the script clones next to this folder if they are absent.

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare

Re-recording needs a JDK 17 or newer to launch Gradle, a container runtime for the two Postgres
tests, and network access for Gradle to download the Java 25 toolchain and the dependencies. If
Maven Central rate limits the machine, point Gradle at a mirror before re-recording.

## The commits the setup made

On `appmap-base`:

    b1be5216b AppMap instrumentation and gold traces for the proprietary subproject
    bfbe86243 Stage 5 test: signing session fetch graph seen from finalisation
    8e7e36758 Baseline gold traces for the signing session fetch tests

On `appmap-head`, the instrumentation commit shared with BASE, then:

    937880542 Upstream PR 7846: fetch the session owner when loading a signing session
    09a3ce3c6 Stage 5 test and baseline traces on the head branch
    af455e0a3 Gold update for the signing session fetch change

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
