# Stirling-PDF: a linked team's seat count becomes the instance's user limit

<!-- cover:start -->
## At a glance

A self-hosted Stirling-PDF server can be linked to a team on the hosted service and take its licence from there. On BASE, the seats that team paid for never reached the server: the server's user limit ignored them and stayed at the old grandfathered number. PR 7872 carries the team's seat count through and uses it as the user limit when there is no paid local licence. **Licensing, web requests, access control.** Control case: the defect is on BASE and HEAD fixes it.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `3ab5f55c1e`): the user limit comes from local settings only; the linked team is never asked. The test fails.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `4795ab975`): with no paid local licence, the server fetches the linked team's entitlement and uses its seat count as the limit.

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
    BASE           3ab5f55c1e   the merge base of the pull request with main
    HEAD           4795ab975    the tip of the pull request branch
    state          merged 9 Sep 2026 as a8c597da9; later work on main has moved on, see below
    pull request   7872 "feat(licensing): take Team capacity from SaaS, with the licence as fallback"
                   (branch tip titled "fix(licensing): let a valid licence outrank the SaaS allowance")
    known bug      none reported against the change itself

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

Nine files, 162 lines added. The change decides how many user accounts a self-hosted instance may
create when that instance is linked to a paying team on the hosted service. The review is in
[REVIEW.md](REVIEW.md).

## What the application does

A self-hosted instance works out its own user limit in `UserLicenseSettingsService`. Before this
change there were two answers: with a paid licence the limit is the number of seats the licence
grants, and with no licence it is the "grandfathered" limit, which is five accounts on a new
install or the number of accounts that already existed when the limit was introduced.

Separately, an instance can be linked to a team on the hosted service. It holds a device
credential in its own database, calls the hosted service for an entitlement, and keeps the answer
in `EntitlementCache` for five minutes. Until this change that entitlement only governed billing:
how many units of work remain, whether the team is subscribed, whether the credential was revoked.
It said nothing about user accounts.

## What the change does

It carries a seat count from the hosted service through to the instance's user limit. The hosted
service's entitlement endpoint now reports the linked team's `maxSeats` from its own database as
`licensedUsers`, the instance's client parses that field, and the instance uses it as the user
limit when, and only when, there is no paid local licence. A local licence still wins, which is
what the title means. If the hosted service names no seat count, the instance keeps the
grandfathered limit it had.

## Stage 1: what was known

The pull request number, its title, the branch tip and the merge base. The diff was read at
stage 4.

## Stage 2: the baseline, on BASE

Two baselines, because the change is in two subprojects.

The instrumentation and manifest built for case
[stirling-pdf-signing-session-owner-fetch](../stirling-pdf-signing-session-owner-fetch/), applied
unchanged to `app/proprietary`: the same 49 existing tests, recorded twice, stable, then blessed.

Then a new one for `app/saas`, which no earlier case had touched: the same style of
instrumentation, the whole subproject's own test suite recorded once to see what exists (1,285
recordings), then 38 of them chosen for breadth across account linking, device-credential
authentication, entitlement, billing, charging, usage ingestion, the wallet, hosted-service
authentication, team security and outbound usage reporting. Recorded twice, stable, blessed. No
test was written at this stage on either side.

## Stage 3: the change applied

The same instrumentation and the same two manifests on the branch tip.

## Stage 4: the drift and the coverage, before adding anything

Both comparisons are silent. The 49 proprietary recordings: 0 changed, 0 new, 0 removed, no SQL
added or removed, no API difference. The 38 hosted-service recordings: the same.

The coverage question says why. Searching the 49 proprietary recordings for the classes the diff
changes finds nothing: no recording mentions `UserLicenseSettingsService`, `AccountLinkClient`,
`EntitlementCache` or `InstanceEntitlement`. On the hosted side the recordings do run the
entitlement endpoint, but only through the fields that existed before, and the controller's own
test replaces the database with a mock. So neither silence means "the change had no effect".
Nothing looked.

Behaviours the change touches that no recording covered on either revision:

1. What limit an unlicensed instance linked to a paying team ends up with.
2. Whether a local licence really does win over the seat count the hosted service reports.
3. What happens when the hosted service reports no seat count at all.
4. What happens to the limit when the hosted service stops answering.

## Stage 5: going deep on those behaviours, on both branches

One class, four tests, `UserLimitFromLinkedTeamDbTest`. Everything below the service under test is
the production path: a real Postgres 16 in a container through Testcontainers holds the licence
settings row and the device credential, the real `AccountLinkClient` makes a real HTTP request and
parses the real response body, and the real `EntitlementCache` holds what came back. The hosted
service itself is a local stub HTTP server, because that is the remote system. The licence check
and the user count are stubbed, because a genuine licence key cannot be minted in a test. The
service is built by Spring rather than by hand, since its constructor differs between the two
revisions.

| Test | BASE | HEAD |
| --- | --- | --- |
| the team's 25 seats become the instance's limit | fails, the limit is 5 | passes, the limit is 25 |
| a licence for 3 seats beats the team's 25 | passes | passes |
| a reply that names no seat count leaves the limit alone | passes | passes |
| the last seat count survives the hosted service failing | fails, the limit drops to 5 | passes, the limit stays 25 |

## Stage 6: what was found, and by which stage

- **The stage 2 baselines alone flagged nothing**, on either side, and the coverage question at
  stage 4 said why: nothing recorded runs the licensing or account-link code.
- **The stage 5 tests confirm the change does what it says.** The two failures on the base
  revision are the old behaviour: an unlicensed instance linked to a team that paid for 25 seats
  was held to five accounts. A licence still wins on both revisions, and the recordings show why
  that is not an accident of the assertion: with a licence present, the head recording never calls
  the cache at all.
- **The change moves a network call onto request threads that never had one.** This is the
  finding, and it is only visible at runtime. Working out the user limit is not a background job:
  it runs while serving the admin user list, creating a user, and generating or accepting an
  invite. On the head revision the recordings show that same call now reading the device
  credential from the database and then making an outbound HTTP request to the hosted service,
  inside the caller's thread, whenever the five-minute cache has expired. The client's timeout is
  ten seconds, so a hosted service that accepts connections and answers slowly adds up to ten
  seconds to an admin page load, once per five minutes.
- **A revoked or failing link quietly shrinks the limit.** When the hosted service answers 401 or
  403 the cache replaces its snapshot with a revoked entitlement, which carries no seat count, so
  the limit falls back to the grandfathered five. An instance that was running 25 accounts on a
  team's seats does not just lose new signups. It is already over the limit it has just been
  given. The same happens on a first-ever failure, before any answer has been cached. The
  recorded "survives the hosted service failing" test shows the benign half of this, where a
  previous answer is still held.
- **What was ruled out.** No new SQL on any existing path, no change to any authorization check,
  no change to transaction boundaries, no new repository call outside the credential read
  described above, and no API breaking change on either subproject.
- **The result.** A finding, medium severity, because a revoked or unreachable link silently
  drops a running instance's user limit to five. The feature works, and its cost is a synchronous
  call to a remote service on a user-facing path plus that silent reduction of the limit.

What upstream should be told: a revoked or never reachable link carries no seat count and so drops the limit to five, and refreshing the entitlement on a schedule rather than on whichever request finds the cache expired would keep a slow hosted service off the admin page.

## What main looks like now

The change merged on 9 Sep and later work has already addressed the second half of the finding.
On main today the seat count is written into the instance's own licence settings row and read back
when the hosted service has nothing to say, and the number taken from the hosted service is
floored at the grandfathered limit, so a revoked or unreachable link can no longer push an
instance below the limit it had. The first half is still there: working out the user limit still
reads the credential and calls the hosted service in the caller's thread, and now also writes the
settings row when the seat count has changed.

## Size, coverage, and what it cost

Two subprojects this time.

`app/proprietary`: 679 Java source files, about 78,000 lines of main code, 291 test files, about
64,000 lines, 2,816 test methods. `app/saas` is smaller and was baselined here for the first time.

- **Tests written to build the baselines: none.** Both baselines are the project's own tests.
- **Traces in the baselines coming in: 49 proprietary** (built once in case 7846, reused since)
  **and 38 hosted-service**, chosen from 1,285 recordings produced by that subproject's suite.
- **Behavioural coverage, estimated: a quarter to a third of the proprietary subproject**, and
  roughly the same on the hosted side once duplicates are dropped. Licensing sits in the
  uncovered part on both sides, which is why a change to it produced two silent comparisons.
- **Tests added for this pull request: four**, in one class. Two are enough to show the change
  works. The other two are the ones that answer "what happens when the remote service says
  nothing, or nothing useful", which is where the finding came from.
- **Tests worth keeping: all four.** They need a container runtime and take about twenty seconds
  together, most of it starting Postgres.
- **Traces worth keeping: four**, about 90 KB. The proprietary baseline grows from 49 to 53.

The pull request does ship five unit tests of its own for the precedence rules. They use a mocked
cache, so they prove the branching and nothing about the database read, the HTTP call, the parsing
of the new field, or what happens when the remote service fails.

## Where the tests live and what they run against

- All four are JUnit tests in the repository and run under the project's own Gradle build on both
  branches.
- They run against a real Postgres 16 started by Testcontainers, so a container runtime is needed.
  Podman works through the same socket as Docker, and the class skips itself when neither is
  present. No credentials are involved.
- The only mocked things are the hosted service, which is a local stub HTTP server rather than a
  mocking framework, and the licence check and user count, which cannot be produced genuinely in a
  test. Two of the four fail on the base revision by design: that failure is the behaviour under
  review, recorded.
- The stub answers the shape this application's own client parses. Nothing in either repository
  checks that shape against the hosted service's published contract, and that gap is called out in
  the review rather than papered over.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first
    files/base/        every file the setup added on top of BASE: the root and subproject build
                       files, both appmap.yml files, both gold trace manifests, the 53 proprietary
                       and 38 hosted-service sanitized baselines, the stage 5 test class
    files/head/        the same on top of HEAD, with everything re-recorded there
    reproduce.sh       rebuilds both branches in ./repo and runs the comparisons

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
