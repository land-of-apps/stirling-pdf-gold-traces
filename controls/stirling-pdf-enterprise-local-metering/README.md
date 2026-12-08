# Stirling-PDF: Enterprise work is metered in the instance's own ledger

<!-- cover:start -->
## At a glance

Stirling-PDF counts the PDF work a server does in a local usage ledger. On BASE, a server on an Enterprise licence let the work through but recorded none of it, so its usage page showed nothing. PR 7994 records Enterprise work in the server's own ledger, and deliberately keeps it away from the cloud meter, so licensed work never turns into pay-as-you-go charges. **Data integrity, SQL, licensing.** Control case: the defect is on BASE and HEAD fixes it.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `131489a8df`): each request passes the gate and `afterCompletion` writes nothing. The test fails: the ledger is empty.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `1a185c4668`): after each request, `accrue` adds its cost to the server's own ledger (`update account_link_free_tier_usage`).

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
    BASE           131489a8df   the merge base of the pull request with main
    HEAD           1a185c4668   the tip of the pull request branch
    state          merged 14 Sep 2026 as d2d11011d; later work on main has added a Server-licence
                   path beside it, see below
    pull request   7994 "Keep Enterprise processing unlimited with local usage metering"
    known bug      none reported against the change itself

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

Seven files, 466 lines added. The change decides what an Enterprise-licensed self-hosted instance
records about the work it does. The review is in [REVIEW.md](REVIEW.md).

## What the application does

A self-hosted instance can be put under a combined billing scheme. Every request passes through
`InstanceEntitlementInterceptor`. Before the request runs, `InstanceEntitlementGate` decides
whether it may proceed at all. After it finishes successfully, the interceptor works out what the
request cost in units and records that cost somewhere.

There are two places a cost can be recorded. The **local ledger** is two tables in the instance's
own database: one row anchoring the current month, and one row per billing category holding the
units spent this month. It is what holds an unlinked instance to its free monthly allowance. The
**cloud meter** is the hosted service, which an instance only talks to once it has been linked to
a paying team. That is where pay-as-you-go spend is counted.

An Enterprise licence has always meant "never blocked". The question this change answers is
whether an Enterprise instance's work should also be written down.

## What the change does

It writes it down, locally. The gate keeps letting Enterprise requests through, unchanged. What
changes is the two lines after the request has finished: before the change the interceptor
returned early for an Enterprise request and recorded nothing at all. After it, an Enterprise
request is costed and added to the local ledger, alongside the free-tier requests that were
already being recorded there. The cloud meter is deliberately not involved, so an Enterprise
instance that is also linked to a team cannot turn its own licensed work into pay-as-you-go
charges.

## Stage 1: what was known

The pull request number, its title, the branch tip and the merge base. The diff was read at
stage 4.

## Stage 2: the baseline, on BASE

The instrumentation and manifest built for case
[stirling-pdf-signing-session-owner-fetch](../stirling-pdf-signing-session-owner-fetch/), applied
unchanged to `app/proprietary`: the same 49 existing tests of the project's own suite, recorded
twice, checked stable, then blessed. No test was written at this stage.

## Stage 3: the change applied

The same instrumentation and the same manifest on the branch tip.

## Stage 4: the drift and the coverage, before adding anything

The comparison is silent: of the 49 recordings, 0 changed, 0 were added, 0 were removed, no query
appeared or disappeared, and no interface changed.

The coverage question says why. None of the 49 recordings mentions
`InstanceEntitlementInterceptor`, `InstanceEntitlementGate` or `FreeTierUsageService`. The
combined-billing path is in the part of the subproject the baseline does not reach, so the silence
means nothing looked, not that nothing changed.

Behaviours the change touches that no recording covered:

1. Whether an Enterprise instance's work is recorded at all.
2. What that recording costs the instance in database work, per request.
3. What the recorded usage means if the instance stops being Enterprise.
4. Whether two requests finishing at the same moment are both counted.
5. Whether a manual tool is still free on an Enterprise instance.

## Stage 5: going deep on those behaviours, on both branches

One class, five tests, `EnterpriseUsageLedgerDbTest`. The gate, the interceptor and the ledger are
the production beans, wired by Spring, and the ledger's read-modify-write, its monthly sum and its
unique constraints run against a real Postgres 16 in a container through Testcontainers rather
than the in-memory database the project defaults to. Only the licence check is stubbed, because a
genuine licence key cannot be minted in a test. The free monthly allowance is set to three units
so a test can spend all of it.

| Test | BASE | HEAD |
| --- | --- | --- |
| one Enterprise request is written into the local ledger | fails, the ledger stays empty | passes, one unit recorded |
| three Enterprise requests are all counted, in one row | fails, the ledger stays empty | passes, three units in one row |
| what Enterprise spent is still spent when the licence lapses | fails, the next request is allowed | passes, the next request is refused |
| two requests finishing at the same moment are both counted | fails, the ledger stays empty | passes, two units recorded |
| a manual tool costs an Enterprise instance nothing | passes | passes |

The four failures on the base revision are the old behaviour recorded, not a broken test: before
the change there was nothing in the ledger to assert on.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged nothing**, and the coverage question at stage 4 said why:
  no recording in the baseline runs the metering path.
- **The stage 5 tests confirm the change does what it says.** Enterprise work is recorded locally
  and the cloud meter is never consulted, on any of the five recordings.
- **Every Enterprise request now does database work it did not do before.** This is the first
  finding, and only runtime shows its size. The recordings go from zero statements after the
  request to a read of the period row, an attempted update of the usage row and, the first time
  each month, an insert, inside three more transactions than before. All of it on the thread that
  just served the request, after the response has been decided. An Enterprise instance that
  previously touched no table on this path now writes to one on every successful API, AI or
  automation call.
- **An Enterprise licence that lapses leaves the instance with no free allowance.** This is the
  second finding, and it is the consequence of choosing the free-tier ledger as the place to
  record licensed work. The two are the same tables and the same monthly sum, so work an Enterprise
  customer did while fully licensed is subtracted from the allowance an unlicensed instance gets.
  In the test, three Enterprise requests are enough: the moment the licence stops reading as
  Enterprise, the next billable request is refused with "free allowance exhausted", and nothing
  restores it until the month rolls over. The pull request's own test asserts this as intended
  behaviour. What the recording adds is how little it takes and that there is no path back. On a
  real instance, an expired licence turns into a hard stop on API, AI and automation work rather
  than a fall back to the free tier.
- **The concurrency is sound, and only the real database proves it.** Two requests finishing
  together both landed. The recording shows why it was not luck: both threads tried to insert the
  month's anchor row, Postgres refused the second with a duplicate-key violation, the service
  caught it and read the winner's row, and both units were added. The pull request's own
  integration test runs on the in-memory database and single-threaded, so it cannot show this.
- **What was ruled out.** No change to any authorization or licence check, no new outbound HTTP,
  no cloud-meter call on any Enterprise path, no change to the manual-tool bypass, no new query on
  any path the 49 baseline recordings cover, and no interface change.
- **The result.** A finding, medium severity, because a lapsed licence now blocks the instance
  outright instead of demoting it. The feature works as described. Its costs are a per-request
  database write on instances that had none, and a free allowance that Enterprise usage silently
  consumes.

What upstream should be told: licensed units are accrued into the same free monthly allowance the instance falls back on, so a lapsed licence blocks the instance for the rest of the month instead of demoting it, and a separate category or an exclusion would fix that.

## What main looks like now

The change merged on 14 Sep. Since then a Server-licence path has been added beside it: a direct
call to a PDF tool API under a Server licence is allowed and is recorded nowhere, neither locally
nor in the cloud. So main now treats the two paid tiers differently (Server work is invisible,
Enterprise work is written into the free-tier ledger) and the lapsed-licence consequence above
applies to Enterprise only. Nothing on main floors or separates the Enterprise units, so the
finding stands as written.

## Size, coverage, and what it cost

`app/proprietary`: 679 Java source files, about 78,000 lines of main code, 291 test files, about
64,000 lines, 2,816 test methods.

- **Tests written to build the baseline: none.** It is the project's own tests.
- **Traces in the baseline coming in: 49**, built once in case 7846 and reused since.
- **Behavioural coverage, estimated: a quarter to a third of the subproject**, judged by which
  classes and boundaries the recordings reach: 158 application classes, 27 of 50 controllers, all
  10 request filters, 14 of 40 repositories. Combined billing is in the uncovered part, which is
  why the comparison was silent.
- **Tests added for this pull request: five**, in one class. Two are enough to show the change
  works. The lapsed-licence test and the concurrent test are the ones that produced the findings,
  and the manual-tool test is the negative branch that shows metering did not spread.
- **Tests worth keeping: all five.** They need a container runtime and take about twenty seconds
  together, most of it starting Postgres.
- **Traces worth keeping: five**, about 180 KB. The baseline grows from 49 to 54.

The pull request ships good tests of its own: a real HTTP, multipart, real-PDF integration test,
a wiring test over the gate's rules, and an expanded interceptor unit test. They run on the
in-memory database, single-threaded, so what the five tests here add is a real database, the
concurrent case, and the cost per request made visible as recorded statements.

## Where the tests live and what they run against

- All five are JUnit tests in the repository and run under the project's own Gradle build on both
  branches.
- They run against a real Postgres 16 started by Testcontainers, so a container runtime is needed.
  Podman works through the same socket as Docker, and the class skips itself when neither is
  present. No credentials are involved.
- The only stubbed thing is the licence check, which cannot be produced genuinely in a test. The
  cloud meter and the entitlement cache are absent rather than mocked, because an unlinked
  instance never reaches them, and their absence is part of what the recordings prove.
- Four of the five fail on the base revision by design: that failure is the behaviour under
  review, recorded.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first
    files/base/        every file the setup added on top of BASE: the root and subproject build
                       files, appmap.yml, the gold trace manifest, the 54 sanitized baselines, and
                       the stage 5 test class
    files/head/        the same on top of HEAD, with everything re-recorded there
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison

Nothing here is sent to the upstream project.

## Reproduce the review

Needs git, Node, the AppMap CLI at `~/.appmap/bin/appmap` (3.201 or newer) or `appmap` on PATH, and
the skills from getappmap/skills, which the script clones next to this folder if they are absent.

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare

Re-recording needs a JDK 17 or newer to launch Gradle, network access for the build, and a
container runtime for this case's own tests. If Maven Central rate limits the machine, point
Gradle at a mirror first.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
