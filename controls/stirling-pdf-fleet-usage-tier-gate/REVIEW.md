# AppMap Behavioral Review: Instance usage statistics opened to every licence tier, admin-only kept

**Revisions:** `appmap-head` (3ae2fbefa7) vs `appmap-base` (adb8a2f9b9) · **Date:** 2026-09-16 ·
**Commits:** `3ae2fbefa7` fix(usage): make fleet statistics available across tiers without unauthorized UI requests (PR 7959)

> ⚠️ **How this review works.** Eighty-four of the project's JUnit tests were recorded on both
> revisions with the AppMap Java agent (a gold trace: the security filters and gates a request
> passes through, the application code it reaches, the SQL it runs). Seventy-one come from the
> project's own suite, chosen one per subsystem with the refusals the suite already had. Thirteen
> were added at stage 5 of the protocol, after the first comparison showed that nothing in the
> baseline ran the code this change touches. The two sets were compared. Timing and data values are
> excluded, so every change below is a real difference in what ran. Three caveats, stated once.
> The database is in-memory H2, the project's default at runtime, not Postgres. Nothing on either
> revision drives the changed endpoint through the HTTP security filter chain, so the admin check is
> observed at the method-security interceptor, which is where this application enforces it. The
> tests added at stage 5 assert the head revision's stated behavior, so on the base revision four
> proprietary tests and three saas tests fail by design and their recordings show the old behavior.

## What the change does

An administrator of a self-hosted Stirling-PDF server has a usage card in the portal: how many
editors are deployed, how many were active this month, how many PDFs were processed. Before this
change the server answered that card only on an Enterprise licence. Every other tier got a 403,
even though the document-processing events the card counts had already been made available to all
tiers. The change removes the Enterprise requirement from the self-hosted endpoint and keeps the
rule that only an administrator may read it. It also narrows what the figures mean, on the
self-hosted server and on the team-scoped SaaS server alike: an active editor is a person who ran
a document operation from the web interface in the last thirty days, and processed PDFs are counted
over the same thirty days rather than since the beginning of time. Figures appear when recording is
at the BASIC level or above, where before they needed STANDARD. Disabled recording still yields no
figures. The other thirteen Enterprise-only endpoints keep their licence gate.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 0 | none |
| 🟢 Low | 1 · The gate that keeps the endpoint admin-only has no test through the HTTP filter chain, on either revision (#1) | none before merge. A chain-level test would close the last gap |

Not merge blocking. Every recorded difference between the two revisions is one the description
names, and every recorded behavior the description names is confirmed by a recording. Nothing
else changed in the eighty-four traces.

## Findings

### 🟢 Low

- **1** · The admin-only rule is enforced by `@PreAuthorize("hasRole('ADMIN')")` on the controller
  and nowhere else: the URL-level rules in
  `app/proprietary/src/main/java/stirling/software/proprietary/security/configuration/SecurityConfiguration.java`
  (line 355 on HEAD) say only `anyRequest().authenticated()`. The recordings show the interceptor refusing a
  non-admin and an anonymous caller, but they reach it by calling the controller bean, not by
  sending a request through the JWT and API-key filters. No test on either revision does that for
  this endpoint. The rule is intact and observed. A live-server test with an admin token and a user
  token would make it observed at the chain as well.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behavior compared | ⚠️ 8 changed, 0 new, 0 removed of 84 | all eight are stage 5 traces of the changed code. The 71 baseline traces are unchanged |
| Behavior changed in code the PR did not touch | ✅ none | every changed node is in FleetUsageController, SaasFleetUsageController, or the two renamed queries |
| Places that should have the check but do not | ✅ | the licence gate is removed from one endpoint on purpose and still refuses on the control endpoint. The admin check runs on both revisions |
| Tests and recordings for the new behavior | ✅ after stage 5 · ❌ before it | the project's own tests for these two controllers mock the repository and never reach the gate or the database |
| Database queries | ✅ as described | one query replaced per subproject: `type <> ?` became `type in (?,?)`. The second count moved from the epoch to a 30-day bound, visible in the parameters, not the SQL text |
| HTTP responses | ✅ not applicable | no recorded request reaches these endpoints over HTTP on either revision |
| Intended changes confirmed by a recording | ✅ | admin served on a Normal licence, non-admin and signed-out refused, control endpoint still refused, figures at BASIC, 30-day window, document types only |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature List

1. **Remove the Enterprise licence requirement** from the self-hosted instance usage endpoint (`@EnterpriseEndpoint` removed from `FleetUsageController`).
2. **Keep the endpoint admin-only** (`@PreAuthorize("hasRole('ADMIN')")` unchanged on the class).
3. **Count active editors as distinct web users with a document operation** (`PDF_PROCESS` or `FILE_OPERATION`) instead of any web event other than `UI_DATA`, in both controllers and both repository queries.
4. **Count processed PDFs over the last thirty days** instead of since the epoch, in both controllers.
5. **Show figures at BASIC recording or above** instead of STANDARD, in both controllers.
6. **Keep the SaaS endpoint team-scoped** (unchanged: `isAuthenticated()`, members of the caller's team).

The frontend changes (the access gate hook, the query key, the labels) are outside the recording.

### Coverage Matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| Licence requirement removed | `FleetUsageLicenceTierTest#adminOnNormalLicenceReadsInstanceStatistics` (fails on base: aspect refuses 403), `#adminOnEnterpriseLicenceReadsInstanceStatistics` (aspect runs on base, absent on head) | ✅ added at stage 5, and it is the drift |
| Licence gate intact elsewhere | `FleetUsageLicenceTierTest#auditStatisticsStayEnterpriseOnlyForAnAdminOnNormalLicence` | ✅ added at stage 5, unchanged between revisions |
| Admin-only kept | `#nonAdminIsRefusedEvenOnEnterpriseLicence`, `#signedOutIsRefused` | ✅ added at stage 5, unchanged. ❌ not through the HTTP chain → #1 |
| Active editors: document operations, 30 days | `FleetUsageStatsDbTest#activeEditorsAreThoseWithADocumentOperationFromTheWebInTheLastThirtyDays`, `SaasFleetUsageStatsDbTest#activeEditorsAreTeamMembersWithADocumentOperationInTheLastThirtyDays` (both fail on base: a browsing event counted) | ✅ added at stage 5, and it is the drift |
| Processed PDFs: 30 days | `FleetUsageStatsDbTest#pdfsProcessedCountsOnlyTheLastThirtyDays`, `SaasFleetUsageStatsDbTest#pdfsProcessedCountsTheTeamsLastThirtyDaysOnly` (both fail on base: a 40-day-old row counted) | ✅ added at stage 5 |
| Figures at BASIC | `FleetUsageStatsDbTest#figuresAppearWhenRecordingIsAtBasicLevel`, `SaasFleetUsageStatsDbTest#figuresAppearWhenRecordingIsAtBasicLevel` (both fail on base: null) | ✅ added at stage 5 |
| Disabled recording yields no figures | `FleetUsageStatsDbTest#noFiguresWhenRecordingIsDisabled`, `SaasFleetUsageStatsDbTest#noFiguresWhenRecordingIsDisabled` | ✅ added at stage 5, unchanged |
| Team scope kept on SaaS | `SaasFleetUsageStatsDbTest` (an outsider's rows are seeded and not counted) | ✅ added at stage 5 |
| Everything else the application does | 71 baseline traces | ✅ unchanged |

Before stage 5 every row but the last was ❌: `covers` found no baseline running
`FleetUsageController`, `SaasFleetUsageController`, `PersistentAuditEventRepository`, the two
renamed queries, `EnterpriseEndpointAspect`, `PremiumEndpointAspect`, or the method-security
interceptor.

### Suggested Labels

None needed. The stage 2 configuration already labels `EnterpriseEndpointAspect.checkEnterpriseAccess`
and `PremiumEndpointAspect.checkPremiumAccess` as `license.gate`, and Spring Security's
`AuthorizationManagerBeforeMethodInterceptor.invoke` as `security.authorization`. Both labels appear
in the stage 5 recordings.

### Behavioral Drift

Eight traces changed, all added at stage 5, none from the baseline.

    admin, Normal licence, GET instance statistics

    base:  interceptor (security.authorization) allows
             -> EnterpriseEndpointAspect.checkEnterpriseAccess (license.gate)
                  raises ResponseStatusException 403 "requires an Enterprise license"
           the controller never runs

    head:  interceptor (security.authorization) allows
             -> FleetUsageController.fleetStats
                  -> count users  -> the figures
           the aspect is not in the path

    admin, Enterprise licence: on base the aspect runs and allows, on head it is absent.
    Same outcome, one node fewer. Intended.

    non-admin, or nobody signed in: the interceptor refuses on both revisions before the
    controller runs (AuthorizationDeniedException, AuthenticationCredentialsNotFoundException).
    Unchanged.

    admin, Normal licence, GET audit statistics (the control): the aspect refuses 403 on both
    revisions. Unchanged. The gate is gone from one endpoint, not from the application.

    the figures, real database, recording at STANDARD

    base:  select count(distinct principal) from audit_events
             where source=? and type<>? and timestamp>?          -- any web event but UI_DATA
           select count(id) from audit_events
             where type in (?,?) and source=? and timestamp>?     -- bound: the epoch

    head:  select count(distinct principal) from audit_events
             where source=? and type in (?,?) and timestamp>?     -- PDF_PROCESS, FILE_OPERATION
           select count(id) from audit_events
             where type in (?,?) and source=? and timestamp>?     -- bound: now minus 30 days

    the figures, recording at BASIC: on base the level check fails and neither count runs. On
    head both counts run. The saas traces show the same two shapes with `principal in (?,?)`
    added for the team's members.

The seventy-one baseline traces, which cover the MCP security chain, the API-key filter, login,
users, invitations, the licence tier checks, fourteen persistence stores, the failure-events API,
the policy engine, storage encryption, audit, form detection, signing, PDF accessibility and the
saas authentication, entitlement and billing paths, are byte-for-byte unchanged in digest between
the two revisions.

</details>

<details>
<summary><b>Setup notes</b></summary>

**Recorder.** AppMap Java agent 1.30.1, resolved by the com.appland.appmap Gradle plugin 1.2.0,
JUnit recordings, one per test. The plugin's own `appmap` task is skipped by Gradle 9.7.1 as
NO-SOURCE (it extends the Test task and owns no test classes), so the agent is attached to each
recorded subproject's real test task behind `-Pappmap`. Record command per subproject:
`../../gradlew test -Pappmap -PnoSpotless -PappmapIgnoreTestFailures=true --console=plain` with
`STIRLING_FLAVOR=saas`, built by the engine from `framework: gradle`. `-PappmapIgnoreTestFailures`
sets `ignoreFailures = true` on the test task so a failing assertion still yields its recording.
`-PnoSpotless` skips the formatter that otherwise runs before every compile.

**appmap.yml.** One per recorded subproject (app/proprietary, app/saas), `appmap_dir: build/appmap`.
`stirling.software` in full, with four pure helpers excluded. The project's JWT, API-key, MCP and
Supabase filters labeled `security.authentication`. The Enterprise and Premium aspects, the
Enterprise filter and the licence service labeled `license.gate`. Spring Security's
`AuthorizationFilter.doFilter` and `AuthorizationManagerBeforeMethodInterceptor.invoke` labeled
`security.authorization`. `org.springframework.security.web` and `org.springframework.web.filter`
shallow, with the chain wrappers, firewall, matchers, context holders and header writers excluded.

**Deviation: JDK.** The build asks for Java 25 and the foojay resolver downloaded Temurin 25.0.4.1.
The machine's JDK 20 launches Gradle. No Homebrew install was needed.

**Deviation: database.** In-memory H2 through `@DataJpaTest`, the project's default engine at
runtime. No container runtime was available, so Postgres was not used. The changed queries are
JPQL rendered by Hibernate. A Postgres-specific difference in the rendered SQL would not be visible.

**Deviation: HTTP chain.** No test on either revision sends a request for these endpoints through
the security filter chain (finding #1).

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
