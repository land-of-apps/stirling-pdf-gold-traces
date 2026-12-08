# Stirling-PDF: Instance usage statistics opened to every licence tier

<!-- cover:start -->
## At a glance

The admin portal shows a card of instance usage figures. On BASE, the server endpoint behind it was marked Enterprise-only, so on every other licence tier the card's request was refused with a 403 on every screen. PR 7959 opens the endpoint to admins on every tier and keeps it admin-only. **Access control, web requests.** Control case: the defect is on BASE and HEAD fixes it.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `adb8a2f9b9`): the Enterprise check runs before the handler and refuses the admin with a 403.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `3ae2fbefa7`): there is no Enterprise check; `fleetStats` returns the figures to the admin.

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
    BASE           adb8a2f9b9   the commit before the change
    HEAD           3ae2fbefa7   the change (squash commit of PR 7959)
    merged         14 Sep 2026
    pull request   7959 "fix(usage): make fleet statistics available across tiers without unauthorized UI requests"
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

Stirling-PDF is a self-hosted PDF toolbox with a web editor. Administrators have a portal with a
usage card: editors deployed, editors active this month, PDFs processed. The card is fed by an
endpoint that counts rows in the audit event table. Features are gated by licence tier (Normal,
Server, Enterprise). A hosted edition (the saas flavor) serves many teams from one server and
scopes the same card to the caller's team.

## What the change did

The card asked the server for the figures on every screen, but the self-hosted endpoint was
marked Enterprise-only, so every other tier got a 403. The change removes the Enterprise
requirement from that endpoint and keeps it admin-only. It also redefines the figures on both
editions: an active editor is a person who ran a document operation from the web interface in
the last thirty days, processed PDFs are counted over the same thirty days rather than since the
beginning of time, and the figures appear when audit recording is at BASIC or above rather than
STANDARD. The browser side stops asking unless it has a confirmed admin session.

## Stage 1: what was known

The pull request number, its title, and the two commits. Nothing else from the description or
the diff was read until stage 4, and the description itself was read at stage 6.

## Stage 2: the baseline, built with the gold trace skill on BASE

The setup skill's three commits, then the gold traces skill's bootstrap, on `appmap-base`.

- **Toolchain.** The build asks for Java 25. `settings.gradle` applies the foojay toolchain
  resolver, so the first compile downloaded Temurin 25.0.4.1 (x64) into `~/.gradle/jdks`. The
  machine has only JDK 20, which is enough to launch Gradle 9.7.1. No Homebrew install was
  needed. Every compile depends on the spotless formatter unless `-PnoSpotless` is passed. On the
  JDK 20 daemon the formatter fails (google-java-format 1.35 needs javac classes from 21 or newer),
  and on a 25 daemon it rewrote nine saas source files during the first run, which were reverted.
  The record command passes `-PnoSpotless`.
- **Build and tests as-is.** `STIRLING_FLAVOR=saas ./gradlew :proprietary:test :saas:test`:
  proprietary 549 classes, 3148 tests, 0 failures, 120 skipped (they need Docker: S3, Valkey,
  Postgres, SFTP, SMB, FTP). saas 255 classes, 1362 tests, 0 failures. Four minutes.
- **Recording.** The com.appland.appmap Gradle plugin 1.2.0, the latest on the plugin portal,
  applied on app/proprietary and app/saas. It resolves agent 1.30.1. Its own `appmap` task extends
  Gradle's Test task and owns no test classes, so Gradle 9 skips it as NO-SOURCE and the agent is
  never attached. The agent is attached instead to each subproject's real test task behind
  `-Pappmap`, using the plugin's `appmapAgent` configuration for the jar, with the task marked never
  up to date and not cacheable under that property (the build cache is on and would otherwise
  replay a run and write no recordings). `-PappmapIgnoreTestFailures` sets `ignoreFailures` on the
  test task so a failing assertion still yields its recording (`-x` and `--continue` do not do
  this: the engine fails the run on a non-zero exit).
- **Layout.** One `appmap.yml` and one `gold_traces` per recorded subproject, with
  `appmap_dir: build/appmap`, the plugin's per-project output. Commands run from the subproject
  directory with `runner: ../../gradlew test` and `STIRLING_FLAVOR=saas`. One shared config at
  the root would have needed the plugin to point every subproject at it and would have mixed two
  subprojects' recordings in one directory.
- **Recording depth, decided from the stack.** `stirling.software` in full (proprietary, common,
  core, saas). The project's own request filters labeled: the JWT and API-key filters, the MCP
  API-key filter and the saas Supabase filter `security.authentication`, the MCP account-binding
  filter `security.authorization`. The licence gate labeled `license.gate`: the Enterprise and
  Premium endpoint aspects, the Enterprise endpoint filter, and the licence service. Spring
  Security's `AuthorizationFilter.doFilter` and, because the application has 135 `@PreAuthorize`
  annotations, `AuthorizationManagerBeforeMethodInterceptor.invoke`, both `security.authorization`.
  `org.springframework.security.web` and `org.springframework.web.filter` shallow. This is the depth
  a Spring Security application with a licence gate gets under the protocol.
- **Exclusions.** Spring Security 7's `ObservationFilterChainDecorator` wraps every filter call and
  the firewall request wrapper enumerates headers dozens of times per request. The OpenIsle list
  (chain wrappers, firewall, matchers, context holders, header writers, servlet filter plumbing)
  plus four pure project helpers (a JSON schema property builder, an enum label lookup, two
  per-glyph PDF text callbacks), each with a comment saying why. The largest MCP trace went from
  202 KB to 86 KB and the PDF accessibility report from 209 KB to 87 KB.
- **The shape of the suite.** The application's main security chain has no live-server test on
  BASE, and the JWT filter's own test class is `@Disabled`. What exists: four `@SpringBootTest`
  classes on live Jetty (three for the MCP server's own chain, one for the failure-events API),
  fifteen `@DataJpaTest` classes on H2, eighteen controller tests through standalone MockMvc, and
  Mockito unit tests for the rest. The saas subproject has no Spring test at all on BASE. No test
  drives the Enterprise or Premium endpoint aspect.
- **Coverage, from the project's own tests.** Fifty-five candidate classes were bulk recorded and
  measured, then one to three tests per subsystem were chosen by the skill's rule: integration
  shape first, fewest events, negative branches kept. Every entry's path came from `discover`.
  `check --record` recorded every entry twice and found all stable. Fifty-six proprietary entries
  and fifteen saas entries were seeded, 964 KB and 156 KB sanitized:

      mcp security chain   valid key served (HTTP), no key 401, wrong key 401, valid token but no
                           account 403, expired token, oversized body 413            (live server)
      api-key filter       accepted, no credentials 401, disabled account 403
      login                correct password, wrong password, anonymous current-user 401  (MockMvc)
      persistence          licence seat race, billing team, storage keys, blob swap, failure
                           event isolation, free tier, usage meter, policy billing, assets,
                           source counter, policy store, admin roster                (SQL, H2)
      failure events API   bind and update, another team's rows hidden, report without operation
      users, invitations   create, duplicate, anonymous 403, accept, licence seat limit, bad email
      licence tier         Normal refused and Enterprise allowed (license.gate), cluster gate refused
      policy engine        run, another team's asset rejected, sources, webhooks, paused source
      storage encryption   status, active key 409
      audit                statistics, source tagging
      form detection, signatures, signing workflow, certificates, PDF accessibility, tessdata
      rate limiting        one bucket per user
      saas                 Supabase token accepted, malformed 401, unknown key 401, anonymous
                           upgrade, account link leader and non-leader 403, device credential,
                           instance entitlement, entitlement guard 402, entitlement cache,
                           charging, billing parity, wallet cap, roles

  Twenty-one entries carry the engine's "contains only N events" warning. They are the refusals,
  and they are kept for that reason, as the skill allows. The two fleet usage controllers' tests
  came up in the census like every other candidate: the proprietary one runs one project function
  per test and the saas one was flagged unit-shaped by `discover` (four code objects, no SQL, no
  HTTP), so neither entered the baseline under the same rule that excluded the other unit tests.
- **Two facts the notes for this case predicted differently.** MockMvc requests do carry an HTTP
  event with agent 1.30.1 on Spring 7, so the MockMvc traces have one. A live-server request
  refused by the filter chain before the servlet carries none, and the agent also writes stray
  `request_recording` files during live-server tests, which the engine lists and the manifest
  ignores.

## Stage 3: the change applied

`appmap-head` at 3ae2fbefa7, the four setup commits cherry-picked with no conflicts. The same 71
entries re-recorded with the same config: `check --record` found all stable on HEAD, and
`update --dry-run` reported "Would bless 0, unchanged 56" and "unchanged 15".

## Stage 4: the drift and the coverage, before adding anything

`appmap-review compare` of the fresh HEAD recordings against the BASE baselines: proprietary
0 changed of 56, saas 0 changed of 15, no SQL added or removed, no API difference. The CLI
compare and the engine agreed, so the digest divergence noted for OpenIsle did not arise here:
nothing changed anywhere the baseline runs. The baseline alone flagged nothing.

The diff was then read for the coverage matrix. It touches `FleetUsageController` (annotation
removed, gate STANDARD to BASIC, the active-editors query replaced, the PDF count window moved
from the epoch to thirty days), two renamed queries in `PersistentAuditEventRepository`
(`type <> :excludeType` became `type IN :types`, plain and team-scoped), `SaasFleetUsageController`
(the same three figure changes), two updated unit tests and one new test, and five frontend files.
`covers` found no baseline running either controller, the repository, the changed queries, the
Enterprise or Premium aspect, or the method-security interceptor. The one hit was
`UserTeamResolver`, unchanged, run by three saas traces.

Behaviors the change touches that no unit or integration test covered on either branch, written
down before anything was added:

1. The licence tier decision on this endpoint. On BASE an admin on a Normal licence is refused by
   `EnterpriseEndpointAspect`. Nothing showed that refusal, and nothing contrasted it with the
   thirteen other Enterprise-gated endpoints that should still refuse.
2. The admin-only rule. The URL rules in `SecurityConfiguration` say only
   `anyRequest().authenticated()`, so admin enforcement rests on `@PreAuthorize("hasRole('ADMIN')")`
   through the method-security interceptor. HEAD adds a method-level test for it. BASE has none.
   No test on either branch sends a request through the HTTP filter chain to this endpoint.
3. The figures against a real database: which rows make an active editor, which make a processed
   PDF, and at which recording level figures appear. Both branches' tests mock the repository.

## Stage 5: going deep on those behaviors, on both branches

- **Recording depth** was not widened. The aspect and the interceptor were already labeled at
  stage 2. The baseline had no test that reached them.
- **Thirteen tests added**, in the project's own styles, first on HEAD and then cherry-picked
  onto BASE with no conflicts. All pass on HEAD.
  - `FleetUsageLicenceTierTest` (proprietary, 5): a small Spring context with method security and
    the aspect, the way the application wires them. An admin on a Normal licence reads the
    statistics (fails on BASE: the aspect answers 403). An admin on an Enterprise licence reads
    them (passes on both). A signed-in non-admin is refused (both). Nobody signed in is refused
    (both). The control: an admin on a Normal licence asking for audit statistics is still refused
    403 by the aspect (both).
  - `FleetUsageStatsDbTest` (proprietary, 4, `@DataJpaTest` on H2): three users, a web PDF
    operation ten days old, a web browsing event five days old, a web PDF operation forty days
    old, a background file operation two days old. Figures appear at BASIC (fails on BASE: null).
    Active editors is 1 (fails on BASE: 2, the browsing event counted). Processed PDFs is 1 (fails
    on BASE: 2, the forty-day-old row counted). Disabled recording yields no figures (both).
  - `SaasFleetUsageStatsDbTest` (saas, 4): the same shape with a team of two and an outsider whose
    rows must not count. The saas subproject had no `@DataJpaTest` on this revision, so it gains
    the `spring-boot-starter-data-jpa-test` dependency that app/proprietary already declares and
    that the project's main branch later added to saas as well.
- **Recorded on both sides.** `discover` reported every one as adding coverage no existing entry
  had. `check --record` found all thirteen stable on both branches, failures included.
  `-PappmapIgnoreTestFailures` is what makes the failing recordings exist.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged nothing.** Zero traces changed. That is a fact about the
  baseline, not about the change: the project's own tests for these two controllers are unit
  tests with a mocked repository, so no trace ran the code the diff touched. The coverage matrix at
  stage 4 said so before any test was added.
- **The stage 5 tests showed the change and nothing else.** Eight of the thirteen new traces
  changed between the branches, and every changed node is in the code the diff touched: the
  aspect leaves the path of the fleet usage endpoint, and the two count queries change exactly as
  described (`type in (?,?)` for document operations, the thirty-day bound in the parameters, the
  BASIC gate). The five that did not change are the ones the description says are unchanged: the
  non-admin and signed-out refusals, the control endpoint's licence refusal, disabled recording on
  both editions.
- **The result.** The change does what it says and the recordings show nothing else changed. The
  review in [REVIEW.md](REVIEW.md) has no merge-blocking finding. It notes one low finding that is
  a gap in the project's tests rather than in the change: the admin-only rule on this endpoint is
  observed at the method-security interceptor on both branches, but no test on either branch
  sends a request for it through the HTTP filter chain.

## Tooling notes

- The com.appland.appmap Gradle plugin 1.2.0 does not attach the agent under Gradle 9: its
  `appmap` task is a Test task with no test classes and is skipped as NO-SOURCE. The workaround is
  in both subprojects' `build.gradle`, behind `-Pappmap`.
- Gradle's `--tests Outer.method` selects a method inside a `@Nested` class, and the engine's
  `Class.method` form is passed through a shell, so the `Outer$Inner.method` form was avoided.
- The engine snapshots the recording directory by modification time and size, so nothing has to
  be cleared between runs.
- The CLI compare and the engine's dry run agreed at every step here. The compare digest
  limitation for filter-chain events outside an HTTP request did not come into play.

## Where the tests live and what they run against

- All tests are JUnit tests in the repository and run under the project's own Gradle build on
  both branches.
- The database tests run against in-memory H2 through `@DataJpaTest`, which is the project's
  default engine at runtime. No container runtime was available on this machine, so Postgres was
  not used. The changed queries are JPQL rendered by Hibernate. What the stand-in cannot show is a
  difference in how Postgres would render or plan `type IN (...)` against the audit table, and a
  change to a native query or a migration would have needed the real engine.
- Remote services are mocked by the project's own tests: the Supabase user service is a Mockito
  mock, the JWKS endpoint for the MCP OAuth tests is a MockWebServer, the Keygen licence verifier
  has offline tests only and its live tests are excluded by design, Stripe is mocked. The project
  has no contract test, recorded fixture, or schema comparison that checks those mocks against
  the real services.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first, with setup notes at the end
    files/base/        every file the setup added or changed on top of BASE: the root and two
                       subproject build files, the two appmap.yml files, the two manifests, the
                       sanitized baselines, the three stage 5 test classes, .gitignore,
                       .gitattributes, the AGENTS.md pointer line
    files/head/        the same on top of HEAD, with the stage 5 baselines re-recorded there
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison for both subprojects

Nothing here is sent to the upstream project.

## Reproduce the review

Needs git, Node, the AppMap CLI at `~/.appmap/bin/appmap` (3.201 or newer) or `appmap` on PATH,
and the skills from getappmap/skills (the script clones them next to this folder if absent).

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare

Re-recording needs a JDK 17 or newer to launch Gradle, network access for Gradle to download the
Java 25 toolchain and the dependencies, and about five minutes per branch. No database is needed.
The tests use in-memory H2.

## The commits the setup made

On `appmap-base`:

    ed14c04e5 config: AppMap recording of proprietary and saas tests via the Gradle plugin
    d0bf420c4 exclusions: leave filter-chain plumbing and pure helpers out of the recordings
    83731e8c1 commands: gold-traces manifests with the Gradle record command, one per recorded subproject
    6dcf54a3c chore(gold-traces): establish baseline
    c7d8a9b56 stage 5: fleet usage access and figures, on both branches   (cherry-picked from appmap-head)
    9a64a85f2 chore(gold-traces): baseline for the fleet usage coverage

On `appmap-head`, the first four cherry-picked (001478686, deae7fe11, 06e866c7e, 869f210cc), then:

    7fa857381 stage 5: fleet usage access and figures, on both branches
    45b29cf6a chore(gold-traces): gold update for the fleet usage change

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
