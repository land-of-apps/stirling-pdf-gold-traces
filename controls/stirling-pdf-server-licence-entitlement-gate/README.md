# Stirling-PDF: a Server licence stops paying for direct API calls and Automate runs

<!-- cover:start -->
## At a glance

A Stirling-PDF Server licence is meant to cover direct API calls and Automate runs. On BASE, those calls were still metered against the free allowance, and once it was spent they were refused, even with the licence installed. PR 8032 serves them whatever the allowance and writes nothing to either ledger. **Licensing, web requests.** Control case: the defect is on BASE and HEAD fixes it.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `ffca42e5dd`): the interceptor checks the spent balance and refuses the licensed API call. The test fails.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `ba6d6d420a`): the interceptor recognises a direct API tool call under a Server licence (`matches`) and serves it without checking the balance.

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
    what it is     PDF toolbox with a web editor, an admin portal, licence tiers, and a hosted (SaaS) edition
    stack          Java 25, Spring Boot 4.0, Spring Security 7 with JWT and API keys, JPA with H2 by default
                   (Postgres optional), Gradle 9 multi-project (app/common, app/core, app/proprietary, app/saas)
    BASE           ffca42e5dd   the commit before the change (its first parent, confirmed with git)
    HEAD           ba6d6d420a   the change (squash commit of PR 8032)
    merged         16 Sep 2026
    pull request   8032 "Preserve Server licence access to API and Automate"
    known bug      none

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

This is a foresight trial. The protocol in [../PROTOCOL.md](../../PROTOCOL.md) was run as the
reviewer of a merged pull request with no reported defect, and the case says what it found. The
review is in [REVIEW.md](REVIEW.md). Each stage is recorded below as it happened, with what was
known at the time.

## What the application does

A Stirling-PDF server that someone runs themselves has a monthly allowance of processing credits.
A gate decides, for every request, whether the work is free, paid for out of that allowance, or
refused because the allowance is gone. Interactive use of the tools in the browser is always free.
Work driven by an API key, by the AI tools, or by an automation is billable. A server can also be
linked to a team on the hosted service, in which case the allowance comes from there instead of
from the local monthly grant. Separately, the owner can install a licence key: Normal, Server, or
Enterprise. An Enterprise key already made all of this free.

Some automations run in the browser rather than on the server. When one finishes, the browser posts
a report of what it did to a metering endpoint, and that report is what the run is billed on.

## What the change did

An installed Server licence now covers two things that used to be charged: a direct call to a PDF
tool made with an API key, and a run of the Automate tool. Those calls are served even when the
allowance is spent, and nothing is written to either the local ledger or the cloud one. Policy runs,
AI tools and automation steps the server dispatches to itself keep paying as before. A team
allowance that raises the tier the server reports is not an installed Server licence and buys
nothing. The licence is read for each decision, so removing it puts the charging back.

## Stage 1: what was known

The pull request number, its title, and the two commits. The merge commit is a squash commit with
one parent, so BASE is that parent, confirmed with `git log --format=%P`. Nothing else from the
description or the diff was read until stage 4, and the description itself was read at stage 6.

## Stage 2: the baseline, built with the gold trace skill on BASE

The setup skill's three commits from the first trial in this repository
([stirling-pdf-fleet-usage-tier-gate](../stirling-pdf-fleet-usage-tier-gate/)) cherry-picked onto
`appmap-b-base` at ffca42e5dd, then the gold traces skill's bootstrap. That trial's README records
every tooling trap this setup already hit: the Gradle plugin's own `appmap` task being skipped as
NO-SOURCE under Gradle 9 and the agent being attached to each subproject's real test task behind
`-Pappmap` instead, `-PnoSpotless` because the formatter needs a JDK 21 or newer launcher,
`-PappmapIgnoreTestFailures` so a failing assertion still yields its recording, the JDK 25 toolchain
fetched by the foojay resolver. The configuration, the exclusions and the labels are that trial's,
unchanged.

- **Recording depth, decided from the stack.** `stirling.software` in full. The project's own
  request filters labeled `security.authentication` and `security.authorization`, the licence
  aspects and the licence service `license.gate`, Spring Security's URL-level authorization filter
  and the method-security interceptor `security.authorization`,
  `org.springframework.security.web` and `org.springframework.web.filter` shallow with the chain
  wrappers, firewall, matchers and header writers excluded. Two `appmap.yml` files, one per recorded
  subproject, each with its own `gold_traces`.
- **Coverage.** The first trial's seventy-one entries were re-recorded on this BASE, which is two
  days and many commits later than that trial's. Nineteen more were added, because the subsystem
  this trial sits in is the entitlement gate and the billing it feeds, and that subsystem is covered
  here as a subsystem rather than aimed at any diff:

      instance entitlement   a real PDF converted over HTTP on a live server past a spent grant and
                             the usage persisted, a failed conversion that accrues nothing, the gate
                             wired the way the application wires it, an Enterprise licence removed
                             and credit enforcement returning, an unlinked instance blocked with its
                             grant spent, the request boundary turning a block into 402, a gate that
                             throws letting the request through, an API-key tool call billed as API
      automation billing     a run's inputs billed and stamped on the audit record, an empty run
                             billing nothing, an Enterprise licence skipping the accrual
      licence tier           an endpoint marked for the Server tier refused on a lower licence, a
                             licence bought and revoked opening and closing the Enterprise paths on
                             the running filter, a live server held to the recovery paths until a
                             team is activated
      saas                   an automation run charged under the API source, a caller with no team
                             charged nothing, usage posted to the billing service, and a failing
                             billing service leaving the row marked failed without raising

  Every entry's recording path was taken from a recording the agent produced, never guessed.
  `check --record` recorded all ninety entries twice and found them stable. Sanitized, the proprietary baseline is 1.3 MB and the saas baseline
  164 KB.
- **What the suite already had.** This subsystem is unusually well tested for a unit-test suite: one
  live-server integration test drives a real multipart PDF conversion through the gate and the meter
  against H2, and there are three sizeable Mockito test classes for the gate, its wiring and the
  request boundary. What none of them do is put a real licence service, a real gate and a real
  ledger together, which is what stage 5 ended up adding.

## Stage 3: the change applied

`appmap-b-head` at ba6d6d420a, the setup commits cherry-picked with no conflicts. The same entries
re-recorded with the same config.

- `update --dry-run` on the proprietary subproject: "Would bless 8, seeded 0, unchanged 62 (of 70)".
  **The stage 2 baseline alone flagged the change**, before any of the diff was read.
- One saas entry could not be recorded on HEAD at all. The change turns
  `SaasAutomationRunBillerTest.chargesComputedUnitsAsWebAutomation` into a parameterized test, and
  the JUnit recorder writes no recording for a parameterized invocation, so the entry cannot exist
  on both revisions. It was dropped from both manifests and the behavior it covered was picked up
  at stage 5. That left 70 and 19 entries.
- `check --record` on HEAD reported five entries as drifting between its two runs. Three Gradle
  builds were running on this machine at that moment. Re-run later, only one of the five drifted again:
  `UserAdmissionLockDbTest.twoConcurrentAdmissionsCannotBothTakeTheLastSeat`, which races two
  threads for the last licence seat. Its BASE recording was kept on both branches so the comparison
  is not polluted by it, and this is stated here rather than quietly fixed.

## Stage 4: the drift and the coverage, before adding anything

The eight traces that moved are the whole of the entitlement subsystem the baseline reaches: the two
live-server conversions, the two gate-wiring tests, three request-boundary tests, and the database
test of policy automation billing. Nothing else in the seventy moved, and one saas trace moved.

The diff was then read for the coverage matrix. It adds one question to the licence service, "is an
installed Server licence present", a new reason the gate can allow for, and a second argument to the
gate saying the request is a direct tool API call. The request boundary works that argument out from
the billing category and whether the request is a policy run, and skips both ledgers when the gate
answers with the new reason. Automation runs gain a kind, Automate or Processor, which the browser
sends in the report it posts, and the self-hosted biller skips the accrual for an Automate run on a
Server licence. The hosted edition answers "no installed licence" and ignores the kind.

`covers` on the baselines: the gate and the request boundary are run by the traces that moved, so
they are covered. `DynamicLicenseService`, the class that answers the new licence question, appears
in **no** recording on either revision, even though twelve traces call it. The configuration names
four of its methods explicitly and instruments only those, and the new one is not among them. The
decision that grants the exemption is therefore invisible in the traces and is observed only by
what it stops the gate doing.

Behaviors the change touches that no unit or integration test covered on either branch, written down
before anything was added:

1. The licence question and the gate and the ledger together. Every test of the gate mocks the
   licence service, and every test of the request boundary mocks the gate, so no test on either
   branch shows a real licence deciding and a real ledger being written or left alone.
2. What the exemption does not cover, against the same real parts: a policy run, an AI tool call,
   an ordinary licence, and a team allowance that raises the reported tier without a key installed.
3. The kind of run, which the browser supplies in the report it posts. Nothing on either branch
   drives the metering endpoint over HTTP with a body and watches what the claim does to the charge.

## Stage 5: going deep on those behaviors, on both branches

- **Recording depth** was not widened. The subsystem was already recorded in full at stage 2. What
  was missing was a test that put the real parts together.
- **Twelve tests added**, in the project's own styles, first on HEAD and then cherry-picked onto
  BASE. All twelve pass on HEAD. Three fail on BASE by design, which is the change, recorded.
  - `ServerLicenceApiExemptionDbTest` (proprietary, 7 tests, `@DataJpaTest` on H2). The real gate,
    the real request boundary and the real local ledger, with only the licence key reader, the link
    store and the cloud cache stood in for. A direct tool call with an API key on a Server licence is
    served and writes nothing to the ledger (fails on BASE: one unit is charged). The same call is
    served with the grant spent (fails on BASE: refused with 402). A policy run, an AI tool call, an
    ordinary licence and a team allowance without an installed key are each still refused with the
    grant spent (pass on both). An interactive tool call with no API key is free and writes nothing
    (passes on both).
  - `AutomationMeterClaimedSourceHttpTest` (proprietary, 5 tests, the metering endpoint over HTTP
    with the body a browser posts). The same inputs, the same licence, and only the kind the body
    claims differs. A Server licence and a body claiming Automate: the run is never costed and never
    reaches the meter (fails on BASE, where the field does not exist and the run is charged). The
    same body claiming Processor: costed and metered. A body claiming nothing: costed and metered.
    An ordinary licence: costed whatever the body claims. An Enterprise licence: never costed.
- **One test was rewritten after its first recording.** The first version of the metering tests left
  the instance's allowance unsynced, so the charged path and the exempt path reached the same two
  functions and differed only inside a mock. The difference showed as a failing test on BASE and not
  as a changed recording. Giving the instance a synced allowance makes the charged path cost its
  inputs out through the unit calculator, which is recorded, so the two paths now differ in the
  recording as well. That is a lesson about writing a test for a trace: the thing that changes has
  to happen in instrumented code, not behind a mock.
- **Recorded on both sides.** `check --record` found all twelve stable on both branches, failures
  included. `-PappmapIgnoreTestFailures` is what makes the failing recordings exist.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged the change**, at stage 3, before the diff was read: eight
  traces of the entitlement gate and its request boundary moved, and nothing else did. This is the
  opposite of the first two trials in this repository, where the project's own tests did not reach
  the changed code at all.
- **The stage 5 tests showed what the drift means.** Sixteen of the eighty-two proprietary traces
  and one of the nineteen saas traces changed. Eight are the stage 2 entries. Eight are the added
  ones. Every changed node is in the gate, the request boundary, the automation biller, the metering
  endpoint, or a test whose mocked gate had to follow the gate's new argument.
- **The result.** The change does what it says, and the recordings show one thing the description
  does not mention. On a Server licence the exemption for a browser-run automation is decided by the
  kind the browser claims in the report it posts, and nothing on the server corroborates that claim:
  two recordings of the same work, the same licence and the same inputs, differing only in one word
  in the request body, are charged and not charged. The review names it as a low finding. The
  description says the source is passed through the metering handler and that a missing source keeps
  Processor billing, which is true, and it does not say who decides the source.
- **One existing defect, reported and not scored.** The browser-run metering path is a self-report
  on both revisions. The run happens in the browser and the server learns of it only when the
  browser posts the report, so a browser that posts nothing is charged nothing. The change adds a
  field to that report rather than a new trust.
- **One finding about the recording rather than the change.** The licence service is invisible in
  every recording in this case, because the configuration inherited from the first trial names four
  of its methods and instruments only those. The decision that grants the exemption is not in the
  traces. The exemption is still visible by its effect, but a reviewer reading the diagrams cannot
  see the licence being read. The configuration should name the new method, and the reason the
  other four are also absent is worth chasing.

## Tooling notes

Everything in the first trial's tooling section still applies. New here:

- The JUnit recorder writes no recording for a parameterized test invocation. A change that turns an
  ordinary test into a parameterized one therefore removes a gold trace, and the entry has to be
  dropped from both revisions rather than followed.
- `EnterpriseProcessingHttpIntegrationTest` asserts that a request finishes within five seconds. Under
  the agent it does not, so that test fails on both branches while the recording it produces is
  complete and stable. It is kept, because it is the only live-server recording of this subsystem,
  and `-PappmapIgnoreTestFailures` is what lets it be kept. A gold set that includes a test with a
  wall-clock deadline has to expect this.
- A `methods:` entry in `appmap.yml` instruments only the methods it names. A release that adds a
  method to a class covered by such an entry adds code the recording cannot see, and nothing warns
  about it. `covers` is what found it.
- Three trials recording on one machine at once made five entries look nondeterministic in one run
  and one in the next. Run-to-run stability is a property of the machine as well as of the test.

## Where the tests live and what they run against

- All tests are JUnit tests in the repository and run under the project's own Gradle build on both
  branches.
- The database tests run against in-memory H2 through `@DataJpaTest`, which is the project's default
  engine at runtime. No container runtime was available on this machine, so Postgres was not used.
  What the stand-in cannot show is a difference in how Postgres would plan the ledger's upsert and
  its `SUM`, which the change does not touch.
- Remote services are mocked by the project's own tests: the hosted billing service is a mocked REST
  template, the Supabase user service is a Mockito mock, the Keygen licence verifier has offline
  tests only, Stripe is mocked. The project has no contract test, recorded fixture, or schema
  comparison that checks those mocks against the real services.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first, with setup notes at the end
    files/base/        every file the setup added or changed on top of BASE: the root and two
                       subproject build files, the two appmap.yml files, the two manifests, the
                       sanitized baselines, the two stage 5 test classes, .gitignore,
                       .gitattributes, the AGENTS.md pointer line
    files/head/        the same on top of HEAD
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison for both subprojects

Nothing here is sent to the upstream project.

## Reproduce the review

Needs git, Node, the AppMap CLI at `~/.appmap/bin/appmap` (3.201 or newer) or `appmap` on PATH, and
the skills from getappmap/skills (the script clones them next to this folder if absent).

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare

Re-recording needs a JDK 17 or newer to launch Gradle, network access for Gradle to download the
Java 25 toolchain and the dependencies, and about fifteen minutes per branch. No database is needed.
The tests use in-memory H2.

## The commits the setup made

On `appmap-b-base`:

    d65b6870d  config: AppMap recording of proprietary and saas tests via the Gradle plugin
    9c08e7cb6  exclusions: leave filter-chain plumbing and pure helpers out of the recordings
    caeddb837  commands: gold-traces manifests with the Gradle record command, one per recorded subproject
    facc39d02  chore(gold-traces): establish baseline on ffca42e5dd
    7670cae1e  stage 5: what a Server licence exempts, and what a browser run claims it is
    b78de1c4d  chore(gold-traces): baseline for the Server licence and automation source coverage
    83427b216  chore(gold-traces): mark the committed baselines binary
    51e8e2993  stage 5: cost the automation run out, so an exempt run and a charged one differ in the recording
    e243898dd  chore(gold-traces): re-record the automation source coverage on the base branch

On `appmap-b-head`, the first four cherry-picked (bc09e7ae1, a5452aa78, 2d3064726, 2b81481a3), then:

    51b7bb159  stage 5: what a Server licence exempts, and what a browser run claims it is
    d42aa1901  chore(gold-traces): gold update for the Server licence entitlement change
    d18e4bb97  chore(gold-traces): mark the committed baselines binary
    c803ba683  stage 5: cost the automation run out, so an exempt run and a charged one differ in the recording

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
