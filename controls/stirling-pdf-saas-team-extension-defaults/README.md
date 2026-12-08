# Stirling-PDF: one meaning for a team's seat number

<!-- cover:start -->
## At a glance

On the hosted service, a team's seat number meant two things: seats bought, and a default of one for a team that bought nothing. On BASE, a self-hosted server linked to a one-person cloud account took that default of one as its user limit and locked the server down to a single user. PR 7932 gives the number one meaning, treats 'bought nothing' as the free allowance of five, and lets a linked server keep the larger of its own limit and the hosted answer. **Licensing, data meaning, web requests.** Control case: the defect is on BASE and HEAD fixes it.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `e1f94f711d`): the entitlement from the hosted service says one seat, and the server's limit becomes one. The test fails.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `c6a373ad33`): the same calls, but 'bought nothing' now means the free allowance, and the server keeps the larger of its own limit and the hosted one.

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
    BASE           e1f94f711d   the merge base of the pull request with main
    HEAD           c6a373ad33   the tip of the pull request branch
    state          merged 11 Sep 2026 as ec9c21ae1; later work on main has tightened the seat guard
                   around the constant this change introduced, see below
    pull request   7932 "Give saas_team_extensions.max_seats one meaning"
    known bug      none reported against the change itself

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

Thirteen files, 254 lines added and 44 removed, across both the self-hosted subproject and the
hosted one. The review is in [REVIEW.md](REVIEW.md).

## What the application does

The hosted service keeps one sidecar row per team holding two numbers: the seats the team has,
and the seats it is using. Three parts of the product read the first number, and each of them
reads it to mean something different:

- the hosted seat guard, which admits a member only while seats used is below seats held.
- The team and wallet pages, which report "you have bought N seats".
- A linked self-hosted instance, which asks the hosted service how many seats its team has and
  uses the answer as the ceiling on the user accounts it will create locally.

A team that has bought nothing still has a row, and that row carried `1`. A team on an unlimited
arrangement carries the largest number the type can hold, as a sentinel. So the same field held a
purchase, a free allowance and "no ceiling at all", and each reader guessed which it was looking
at.

## What the change does

It gives the number one meaning. "How many seats were bought" becomes a single method that
answers "none" for both the free allowance and the sentinel, and the pages and the instance-side
entitlement both call it instead of reading the raw field. A team that has bought nothing is
described by the free allowance of five rather than by one, in the row's defaults, in what a new
personal team is created with, and in what is returned when a team has no row at all. And a
linked instance takes the larger of its own grandfathered limit and the hosted answer, so the
hosted number can raise its ceiling but never lower it.

## Stage 1: what was known

The pull request number, its title, the branch tip and the merge base. The diff was read at
stage 4.

## Stage 2: the baseline, on BASE

The instrumentation and manifests built for the earlier cases, applied unchanged to both
subprojects: fifty-three recordings from `app/proprietary` and thirty-eight from `app/saas`,
ninety-one in total, all from the project's own existing tests, recorded twice, checked stable,
then blessed. No test was written at this stage.

## Stage 3: the change applied

The same instrumentation and the same manifests on the branch tip.

## Stage 4: the drift and the coverage, before adding anything

Both comparisons are silent. Of the fifty-three self-hosted recordings and the thirty-eight
hosted ones, none changed, none was added, none was removed, no query appeared or disappeared, and
no interface changed.

The coverage question says why. `PaygWalletController`, `InstanceController` and
`UserLicenseSettingsService` are each reached by the baseline, but `SaasTeamExtensions`,
`SaasTeamService` and `SaasTeamExtensionService` (where the seat number is written, defaulted and
enforced) are reached by nothing at all. The silence means nothing looked at the part of the
change that decides the numbers.

Behaviours the change touches that no recording covered:

1. What a linked instance's user limit becomes when the hosted team is smaller than the instance.
2. What it becomes when the hosted account is one person's own.
3. How many members the hosted seat guard admits to a personal team.
4. What seat figure is read for a team that has no sidecar row.

## Stage 5: going deep on those behaviours, on both branches

Two classes, six tests, one per subproject. Both run against a real Postgres 16 in a container
through Testcontainers rather than the in-memory database the project defaults to, so the seat
guard's conditional update and the JPA defaults are the real ones.

`UserLimitFromASmallLinkedTeamDbTest`, self-hosted side, uses the production account-link client,
device credential store, entitlement cache and licence-settings service, with a local HTTP server
standing in for the hosted entitlement endpoint. Only the licence check and the user count are
stubbed, because a genuine licence key cannot be minted in a test.

| Test | BASE | HEAD |
| --- | --- | --- |
| a personal cloud account does not lock a fresh instance down to itself | fails, limit becomes 1 | passes, limit stays 5 |
| a team smaller than the instance cannot evict the accounts it already has | fails, limit becomes 3 for 12 accounts | passes, limit is 12 |
| a team bigger than the instance still sets the limit | passes, 25 | passes, 25 |

`PersonalTeamSeatCeilingDbTest`, hosted side, uses the real repository and the real atomic seat
guard against the real database.

| Test | BASE | HEAD |
| --- | --- | --- |
| a personal team holds only the one person whose team it is | passes, 1 admitted | fails, 5 admitted |
| the seats page shows the free allowance for a team that has bought nothing | fails, reads 1 | passes, reads 5 |
| a standard team is not held to the sidecar default | passes, every member admitted | passes, every member admitted |

Failures on either side are that revision's behaviour recorded, not broken tests.

## Stage 6: what was found, and by which stage

- **The stage 2 baselines alone flagged nothing**, in either subproject, and the coverage question
  at stage 4 said why: nothing in ninety-one recordings runs the classes that own the seat number.
- **The change fixes a real defect, and the recordings show it fixed.** On the base revision,
  linking a fresh self-hosted instance to an ordinary personal cloud account drops the instance's
  user limit to one, and linking an instance that already holds twelve accounts to a three-seat
  team drops it to three, leaving nine accounts over the limit. Both are repaired on the head
  revision.
- **The fix costs nothing at runtime.** Same single call to the hosted endpoint, same two
  statements, same transaction shape, same call tree. Only the returned number differs. Worth
  stating because it is the rarer result: a behavioural fix with no runtime footprint.
- **The personal-team seat guard now admits five people instead of one.** This is the finding, and
  only runtime shows it: the guard is one conditional update statement whose ceiling comes from
  the row's default, so raising the default raises the ceiling. The recording goes from
  twenty-four events and four statements, one member admitted, to forty-eight events and eight
  statements, five admitted. Nothing in the change mentions a personal team's capacity. It is
  latent rather than live, because the first invitation converts a personal team to a standard one
  before any member arrives, so no path meets the ceiling today.
- **What was ruled out.** No new or removed statement anywhere, no change to any authorization or
  licence check, no new outbound call, no transaction-boundary change, no interface change.
- **The result.** A defect repaired, plus one latent consequence worth naming, a finding of low
  severity because no path reaches the raised ceiling today. Nothing here argues against the
  change.

What upstream should be told: raising the sidecar default also raises a personal team's seat ceiling from one to five, which is latent only because the first invitation converts the team, and it is worth a decision from whoever owns hosted capacity.

## What main looks like now

Since the merge, the seat guard's exemption for standard teams has been removed, so the condition
is now `seatsUsed < maxSeats` for every team, and the row's default is the free allowance of five
that this change introduced. On main today a team holding a row it never bought seats for stops
admitting members at five, where before this change it would have stopped at one if personal and
never stopped at all if standard. Teams converted from personal to standard carry the unlimited
sentinel and are unaffected. That is a question for whoever owns hosted capacity, not a fault of
this change.

## Size, coverage, and what it cost

`app/proprietary`: 679 Java source files, about 78,000 lines of main code, 291 test files, about
64,000 lines, 2,816 test methods. `app/saas` is the smaller, newer subproject alongside it.

- **Tests written to build the baselines: none.** They are the project's own tests.
- **Traces in the baselines coming in: 91**, fifty-three self-hosted and thirty-eight hosted,
  built in the earlier cases and reused.
- **Behavioural coverage, estimated: a quarter to a third of the self-hosted subproject**, judged
  by which classes and boundaries the recordings reach: 158 application classes, 27 of 50
  controllers, all 10 request filters, 14 of 40 repositories. The hosted side's team and seat
  management is in the uncovered part, which is why both comparisons were silent.
- **Tests added for this pull request: six**, three per subproject. Two of the six produced the
  evidence that the defect is real. One produced the finding. One is the unchanged control. Two
  pin the numbers that are read elsewhere.
- **Tests worth keeping: all six**, with one caveat: the personal-team test is written as the
  question "how many people does a personal team hold", and whoever owns hosted capacity should
  decide the answer and make it the assertion rather than leaving it as a recorded observation.
  They need a container runtime and take about twenty seconds together, most of it starting
  Postgres.
- **Traces worth keeping: six**, about 200 KB. The baselines grow from 53 to 56 self-hosted and
  from 38 to 41 hosted.

The pull request ships good unit tests of its own over the new seat method and the two controllers
that call it. What the six here add is the real database, so the guard's conditional update and
the JPA defaults are exercised rather than constructed by hand, and the two linked-instance cases
the unit tests cannot reach.

## Where the tests live and what they run against

- All six are JUnit tests in the repository and run under the project's own Gradle build on both
  branches.
- They run against a real Postgres 16 started by Testcontainers, so a container runtime is needed.
  Podman works through the same socket as Docker, and the classes skip themselves when neither is
  present. No credentials are involved.
- The hosted entitlement endpoint is a local HTTP server, which is a behaviour stub: it proves
  what the instance does with an answer of a given shape, not that the hosted service still
  answers in that shape. Nothing in this project checks the second thing today.
- The licence check and the user count on the self-hosted side are stubbed, because neither can be
  produced genuinely in a test.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first
    files/base/        every file the setup added on top of BASE: the root and subproject build
                       files, both appmap.yml files, both gold trace manifests, the 97 sanitized
                       baselines, and the two stage 5 test classes
    files/head/        the same on top of HEAD, with everything re-recorded there
    reproduce.sh       rebuilds both branches in ./repo and runs both comparisons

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
