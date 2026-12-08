# Stirling-PDF: The linked-instance CORS wildcard given only to unknown origins

<!-- cover:start -->
## At a glance

A browser only lets a web page call another site if that site's CORS rules allow it. Stirling-PDF's hosted service has paths that linked self-hosted servers read, and on BASE those paths answered every origin with an 'any origin, no credentials' rule, including the hosted portal itself, which then lost its sign-in on those paths. PR 7884 chooses the rule by origin: allow-listed origins keep credentials, and only unknown origins get the wildcard. **Web requests, access control.** Control case: the defect is on BASE and HEAD fixes it.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `7337fc22c2`): the filter applies the path's wildcard rule to the portal's own origin, so credentials are not allowed. The test fails.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `91cbd9700f`): the filter first checks the origin (`checkOrigin`), finds it on the allow-list, and applies the allow-list rule with credentials.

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
    BASE           7337fc22c2   the commit before the change
    HEAD           91cbd9700f   the change (squash commit of PR 7884)
    merged         8 Sep 2026
    pull request   7884 "Give the linked-instance CORS wildcard only to unknown origins"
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

Stirling-PDF's hosted edition (the saas flavor) serves many teams from one server. A team can link
its own self-hosted Stirling-PDF server to its hosted account, and that linked server's browser
pages read billing data (wallet, spending cap, invoices, procurement, the roster of linked servers)
straight from the hosted server. A browser only lets a page read a response from another origin
(scheme, host and port) when the server says so in its CORS headers. A linked server can sit on
any address, so the hosted server cannot list its origin in advance. Before this change the saas
security configuration gave the paths a linked server reads an any-origin rule with no
credentials and a small set of allowed headers, and gave every other path the credentialed
allow-list of the hosted product's own origins.

## What the change did

The rule is chosen by origin instead of by path. A request whose `Origin` the allow-list accepts
gets the allow-list rule, with credentials and the wider header set, even on the paths a linked
server reads. Only an origin the allow-list would refuse falls through to the any-origin rule, and
only on those paths. A request with no `Origin` header gets the allow-list. With account linking
switched off nothing changes: the allow-list is the only rule.

## Stage 1: what was known

The pull request number, its title, and the two commits. Nothing else from the description or
the diff was read until stage 4, and the description itself was read at stage 6.

## Stage 2: the baseline, built with the gold trace skill on BASE

The setup skill's commits and then the gold traces skill's bootstrap, on `appmap-base`.

- **Setup reused from the first trial.** The three setup commits of
  [stirling-pdf-fleet-usage-tier-gate](../stirling-pdf-fleet-usage-tier-gate/) (config, exclusions,
  commands) applied to this BASE as a patch, with no conflicts. The Gradle wiring, the JDK 25
  toolchain through the foojay resolver, `-PnoSpotless`, `-PappmapIgnoreTestFailures`, the two
  `appmap.yml` files and their exclusions and labels are the ones that trial describes. The build
  compiled and the recorded classes ran green before anything was recorded. The full suite was
  not run again for this trial.
- **Recording depth, extended for this subsystem.** The application builds its cross-origin rules
  in its security configuration, but the decision for a request is made by Spring: the rule
  lookup (`UrlBasedCorsConfigurationSource.getCorsConfiguration`), the origin, method and header
  checks (`CorsConfiguration.checkOrigin`, `checkHttpMethod`, `checkHeaders`) and the processor
  that writes the answer or refuses the request (`DefaultCorsProcessor.processRequest`,
  `handleInternal`, `rejectRequest`). The inherited depth recorded none of that: every CORS
  recording showed only the rule builder being called. A fourth config commit records those
  methods and labels them `security.cors`, a project label since the taxonomy has no CORS entry,
  together with the two rule builders, `SupabaseSecurityConfig.corsConfigurationSource` and
  `SecurityConfiguration.corsConfigurationSource`. The label entry for the proprietary builder had
  to be placed before the plain `stirling.software` entry, or that entry wins and the label is
  lost.
- **Baseline entries.** Trial 1's 56 proprietary and 15 saas entries were the starting point.
  Seven of them name tests that do not exist on 8 Sep: the account-link billing database tests
  (`FreeTierUsageServiceDbTest`, `UsageMeterServiceDbTest`, `PolicyAutomationBillingDbTest`), the
  two form detection controller tests, the licence seat race (`UserAdmissionLockDbTest`) and the
  saas billing parity test. One saas test method was renamed since, so
  `InstanceControllerTest.entitlement_resolvesTeamFromTokenAndMapsSnapshot` stands in for the
  purchased-allowance test. Trial 1's own stage 5 entries were left out. That leaves 50
  proprietary and 13 saas entries from the project's own tests, re-recorded on this BASE.
- **The CORS subsystem, covered as a subsystem.** Its tests on BASE: `SecurityConfigurationTest`
  (plain JUnit, the self-hosted rule builder), `SupabaseSecurityConfigMoreTest` (Mockito, with a
  `Cors` group for the allow-list and a `LinkedInstanceCors` group for the any-origin rule),
  `CorsDefaultsTest` (asserts on constants, records nothing of the application) and the core
  module's `WebMvcConfigTest` (core is not a recorded subproject). Eight entries were added: the
  two self-hosted builder tests (no origins configured, operator origins configured) and six saas
  tests (defaults, operator override, no loopback in production, a configured wildcard, PATCH
  allowed on a linked-instance path, and the refusal with account linking off). Two of the
  linked-instance tests, `portalReadsAllowAnyOrigin` and `otherPathsUnchanged`, are
  `@ParameterizedTest` methods, and the agent's JUnit recorder writes no recording for those, so
  the plain tests stand for the group.
- **Result.** 52 proprietary and 20 saas entries. `check --record` recorded each twice and found
  all stable. 696 KB and 156 KB sanitized. Twenty proprietary and seven saas entries carry the
  engine's small-trace warning: the refusals, the Mockito-shaped tests that are the only
  recordings of their subsystem, and the CORS builder tests, which are four to eight events each.

## Stage 3: the change applied

`appmap-head` at 91cbd9700f, the five commits cherry-picked with no conflicts. The same 72
entries re-recorded with the same config: `check --record` found all stable. `update --dry-run`
reported "Would bless 0, unchanged 52" for proprietary and "Would bless 5, unchanged 15" for
saas. The five are the four `Cors` group tests and `patchAllowed`. `flagOffKeepsAllowList` did not
move. The baseline alone flagged drift in the subsystem the change touched.

## Stage 4: the drift and the coverage, before adding anything

`appmap-review compare` of the fresh HEAD recordings against the BASE baselines: saas 5 changed
of 20, proprietary 0 of 52, no SQL, no API difference. The diff touches two files:
`SupabaseSecurityConfig.corsConfigurationSource` (37 lines) and its test class (125 lines).

The five moved for two reasons. Four, the `Cors` group, gained a `getCorsConfiguration` node
because HEAD rewrote the test's helper: it used to downcast the source and read its rule map, and
now resolves a rule through the source with a request. That is drift in the test, not in the
application. The fifth, `patchAllowed`, gained `getCorsConfiguration` and `checkOrigin` inside the
rule lookup: on HEAD the application checks the request's origin against the allow-list while
choosing which rule applies. That is the change.

`covers` found the rule builder in six saas baselines, Spring's rule lookup and origin check in
two (`patchAllowed`, `flagOffKeepsAllowList`), and nothing running `DefaultCorsProcessor` or
`CorsFilter`. The any-origin rule's builder, `linkedInstanceCors`, is private and is not recorded.

Behaviors the change touches that no unit or integration test covered on either branch, written
down before anything was added:

1. The decision as a browser meets it, through the CORS filter, on a path a linked server reads:
   which rule an allow-listed origin gets and which rule an unknown origin gets. Every test on
   both branches reads the rule objects back and inspects them. HEAD's own new tests do the same,
   and most of them are parameterized, so the recorder cannot see them.
2. The hosted product's own preflight on such a path, asking to send its `X-Browser-Id` header.
3. The refusals: an unknown origin off those paths, an unknown origin with account linking off,
   and the narrower header set of the any-origin rule.
4. A request with no `Origin` header.

## Stage 5: going deep on those behaviors, on both branches

- **Recording depth** was already widened at stage 2 (`security.cors`). Nothing was added.
- **Eight tests added**, `LinkedInstanceCorsFilterTest` in app/saas, plain JUnit with the Mockito
  mocks the sibling class uses to build the configuration. Each builds the rules with the
  operator's allow-list set to one portal origin, so nothing depends on the built-in default
  origins, runs a request through Spring's own `CorsFilter`, the filter the security chain
  installs for the `corsConfigurationSource` bean, and reads the answer. First on HEAD, then
  cherry-picked onto BASE with no conflicts. All pass on HEAD.
  - A linked server on an unknown origin reads its wallet: allowed for any origin, no credentials
    (both branches).
  - The portal on its allow-listed origin reads the wallet: answered with its own origin and
    credentials allowed (fails on BASE: `*`).
  - The portal's preflight asking to send `X-Browser-Id` on the wallet path: accepted (fails on
    BASE: 403).
  - A linked server's preflight for PATCH: accepted with the wildcard, no credentials (both).
  - A linked server's preflight asking for `X-Browser-Id`: refused 403, the any-origin rule
    allows fewer headers (both).
  - An unknown origin on a documents path: refused 403 before the request reaches the
    application (both).
  - No `Origin` header: passed through with no CORS headers (both).
  - Account linking off, unknown origin on the wallet path: refused 403 (both).
- **Recorded on both sides.** `discover` reported each as adding coverage no entry had:
  `CorsFilter.doFilterInternal`, `DefaultCorsProcessor.processRequest`, `handleInternal`,
  `rejectRequest`, `CorsConfiguration.checkHeaders`. `check --record` found all eight stable on
  both branches, failures included. On HEAD `update` blessed the five explained drifts and seeded
  the eight. On BASE it seeded the eight.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged the subsystem.** Five saas traces moved and none
  elsewhere. One of the five showed the application's change (the origin check inside the rule
  lookup). The other four showed HEAD's rewrite of a test helper, which the diff explained.
- **The stage 5 tests showed the change and nothing else.** Eleven of 28 saas traces changed in
  the final compare, all in the code the diff touched or in the tests HEAD rewrote. Two stage 5
  traces changed outcome: the portal's request on a linked-instance path gets its own origin with
  credentials instead of `*`, and its preflight for `X-Browser-Id` is accepted where BASE
  refused it with `rejectRequest`. Four more changed shape only: on HEAD every request from an
  unknown origin passes through the allow-list lookup and origin check before it reaches the
  any-origin rule, and the answer is the same as on BASE. The refusal with account linking off
  and the request with no `Origin` did not move. The 52 proprietary traces did not move.
- **The result.** The change does what it says and the recordings show nothing else changed.
  Every claim in the description that a recording can test was confirmed: the allow-listed origin
  keeps credentials on the shared paths, the unknown origin gets the wildcard without credentials,
  the unknown origin is refused elsewhere, a request with no `Origin` gets the allow-list, and the
  flag off leaves only the allow-list. The review in [REVIEW.md](REVIEW.md) has no merge-blocking
  finding. It notes one low finding that is a gap in the project's tests rather than in the
  change: no test on either branch sends a cross-origin request through the assembled saas
  security filter chain on a live server, so the decision is observed in Spring's CORS filter fed
  by the bean, not in the chain that installs it.

## Tooling notes

- The AppMap Java agent's JUnit recorder writes no recording for a `@ParameterizedTest` method.
  Four of the project's CORS tests, and most of the tests HEAD adds, are parameterized. The
  manifest entries and the stage 5 tests are plain `@Test` methods for that reason.
- A `methods` entry that labels a method must come before the plain entry that records its
  package, or the plain entry wins and the label is silently dropped. Two `methods` entries with
  the same exact `path` are also unsafe: the first wins. The saas label was merged into the
  existing `stirling.software.saas.security` entry.
- A Spring `CorsConfigurationSource` returned as a lambda is not a recorded method. What is
  recorded is what the lambda calls: the inner rule lookup and the origin check.
- `check --record` of the 52-entry proprietary set took 15 to 25 minutes per branch on this
  machine, which was shared with other trials. The Gradle passes were two to three minutes each.
  Most of the time was the engine sanitizing one recording per CLI call.
- The other tooling notes of the first trial apply unchanged: the Gradle plugin's `appmap` task is
  skipped as NO-SOURCE under Gradle 9, `--tests Outer.method` selects a method inside a `@Nested`
  class, the engine snapshots the recording directory by modification time and size.

## Where the tests live and what they run against

- All tests are JUnit tests in the repository and run under the project's own Gradle build on
  both branches.
- No database is involved in the behavior this change touches. The database tests in the baseline
  run against in-memory H2 through `@DataJpaTest`, the project's default engine at runtime. No
  container runtime was available on this machine, so Postgres was not used.
- Remote services are mocked by the project's own tests: the Supabase user service is a Mockito
  mock, the JWKS endpoint for the MCP OAuth tests is a MockWebServer, Stripe is mocked, the Keygen
  licence verifier has offline tests only. The project has no contract test, recorded fixture, or
  schema comparison that checks those mocks against the real services.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first, with setup notes at the end
    files/base/        every file the setup added or changed on top of BASE: the root and two
                       subproject build files, the two appmap.yml files, the two manifests, the
                       sanitized baselines, the stage 5 test class, .gitignore, .gitattributes,
                       the AGENTS.md pointer line
    files/head/        the same on top of HEAD, with the stage 5 baselines re-recorded there and
                       the five explained drifts blessed
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison for both subprojects

Nothing here is sent to the upstream project.

## Reproduce the review

Needs git, Node, the AppMap CLI at `~/.appmap/bin/appmap` (3.201 or newer) or `appmap` on PATH,
and the skills from getappmap/skills (the script clones them next to this folder if absent).

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare

Re-recording needs a JDK 17 or newer to launch Gradle, network access for Gradle to download the
Java 25 toolchain and the dependencies, and about five minutes of Gradle per branch plus the
engine's sanitizing time. No database is needed. The tests use in-memory H2.

## The commits the setup made

On `appmap-base`:

    e2044e173 config: AppMap recording of proprietary and saas tests via the Gradle plugin
    658ee95b5 exclusions: leave filter-chain plumbing and pure helpers out of the recordings
    3777fffe4 commands: gold-traces manifests with the Gradle record command, one per recorded subproject
    36e07de6d config: record the CORS decision in org.springframework.web.cors and the CORS rule builders, labeled security.cors
    461439277 chore(gold-traces): establish baseline
    59e03ebdb stage 5: the cross-origin decision through the CORS filter, on both branches   (cherry-picked from appmap-head)
    c8e0ce7fb chore(gold-traces): baseline for the CORS filter coverage

On `appmap-head`, the first five cherry-picked (f8eb373bc, e7496ebbf, 19438ae43, 7a55bbd4f, c3dfdff00), then:

    f07d7c884 stage 5: the cross-origin decision through the CORS filter, on both branches
    8b8f408c2 chore(gold-traces): gold update for the linked-instance CORS change

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
