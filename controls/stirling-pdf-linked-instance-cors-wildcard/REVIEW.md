# AppMap Behavioral Review: The linked-instance CORS wildcard given only to unknown origins

**Revisions:** `appmap-head` (91cbd9700f) vs `appmap-base` (7337fc22c2) · **Date:** 2026-09-17 ·
**Commits:** `91cbd9700f` Give the linked-instance CORS wildcard only to unknown origins (PR 7884)

> ⚠️ **How this review works.** Eighty of the project's JUnit tests were recorded on both
> revisions with the AppMap Java agent (a gold trace: the security filters and gates a request
> passes through, the application code it reaches, the SQL it runs). Seventy-two come from the
> project's own suite, chosen one per subsystem with the refusals the suite already had. Eight
> were added at stage 5 of the protocol, after the first comparison showed that nothing on either
> revision drives the cross-origin decision through the CORS filter itself. The two sets were
> compared. Timing and data values are excluded, so every change below is a real difference in
> what ran. Three caveats, stated once. Nothing on either revision sends a cross-origin request
> through the assembled saas security filter chain on a live server, so the decision is observed
> in Spring's CORS filter fed by the application's rules, which is the filter that chain installs.
> Four of the project's CORS tests and most of the tests the head revision adds are parameterized,
> and the recorder writes no recording for those. The tests added at stage 5 assert the head
> revision's stated behavior, so on the base revision two of them fail by design and their
> recordings show the old behavior.

## What the change does

A team on the hosted edition of Stirling-PDF can link its own self-hosted server, and that
server's browser pages read billing data from the hosted server. A browser only lets a page read
another origin's response when the server's CORS headers allow it. The hosted server has two
rules: an allow-list of its own origins, with credentials and a wide set of headers, and an
any-origin rule without credentials for the paths a linked server reads, because a linked
server's origin cannot be known in advance. Before this change the rule was picked by path, so
the hosted product's own pages got the any-origin rule on those paths, and their preflight, which
asks to send an `X-Browser-Id` header that rule does not allow, was refused. After the change the
rule is picked by origin: an origin on the allow-list keeps the allow-list rule everywhere, and
only an origin the allow-list would refuse falls through to the any-origin rule, and only on those
paths. A request with no `Origin` header gets the allow-list. With account linking off nothing
changes.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 0 | none |
| 🟢 Low | 1 · The cross-origin decision has no test through the assembled security filter chain, on either revision (#1) | none before merge. A live-server test would close the last gap |

Not merge blocking. Every recorded difference between the two revisions is one the description
names or one the description's own test rewrite explains, and every recorded behavior the
description names is confirmed by a recording. Nothing else changed in the eighty traces.

## Findings

### 🟢 Low

- **1** · The saas security chain installs the CORS filter from the `corsConfigurationSource` bean
  in `app/saas/src/main/java/stirling/software/saas/security/SupabaseSecurityConfig.java` (line 103
  on HEAD, `http.cors(Customizer.withDefaults())`). The recordings show that filter deciding
  correctly for every origin and path combination, but they reach it by handing the bean's rules
  to a `CorsFilter` in the test, not by sending a request through the chain on a live server. No
  test on either revision does that for this decision. The rule is intact and observed. A
  live-server test with an allow-listed origin and an unknown origin against a linked-instance
  path would make it observed at the chain as well.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behavior compared | ⚠️ 11 changed, 0 new, 0 removed of 80 | all eleven are saas traces of the CORS subsystem. The 52 proprietary traces and the other 17 saas traces are unchanged |
| Behavior changed in code the PR did not touch | ✅ none | every changed node is in `SupabaseSecurityConfig.corsConfigurationSource`, in Spring's CORS lookup and checks that it calls, or in the test helper HEAD rewrote |
| Places that should have the check but do not | ✅ | the any-origin rule still refuses the portal's header set, an unknown origin is still refused off the linked-instance paths, and with account linking off nothing but the allow-list exists. All recorded on both revisions |
| Tests and recordings for the new behavior | ✅ after stage 5 · ❌ before it | the project's tests inspect the rule objects and never run the filter, and the head revision's new tests are parameterized and cannot be recorded |
| Database queries | ✅ not applicable | no query is involved in this decision |
| HTTP responses | ✅ as described | the portal's preflight for `X-Browser-Id` on a linked-instance path answers 200 on HEAD where BASE answered 403 (`rejectRequest`). Unknown origins answer as before |
| Intended changes confirmed by a recording | ✅ | allow-listed origin keeps its own origin and credentials on a linked-instance path, unknown origin gets `*` without credentials, unknown origin refused elsewhere, no `Origin` passes through untouched, flag off leaves only the allow-list |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature List

1. **Pick the CORS rule by origin, not by path** (`corsConfigurationSource` returns a source that resolves the allow-list first and consults the linked-instance rules only for an origin the allow-list refuses).
2. **Keep the allow-list rule, with credentials and the wider header set, for allow-listed origins on the linked-instance paths** (the portal, the desktop app's webview origins, loopback outside production).
3. **Keep the any-origin, no-credentials rule for unknown origins on the linked-instance paths** (unchanged in effect).
4. **Give a request with no `Origin` header the allow-list** (a same-origin request is not a cross-origin request).
5. **Leave everything else as it was**: unknown origins refused off those paths, and the plain allow-list when account linking is off.

The rewritten test helper and the new parameterized tests are outside the recording.

### Coverage Matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| Rule picked by origin | `SupabaseSecurityConfigMoreTest#patchAllowed` (changed: `checkOrigin` now runs inside the rule lookup), every stage 5 test from an unknown origin (changed shape: the allow-list lookup and origin check precede the any-origin rule) | ✅ baseline and stage 5, and it is the drift |
| Allow-listed origin keeps credentials on a linked-instance path | `LinkedInstanceCorsFilterTest#thePortalOnAnAllowListedOriginKeepsItsCredentialsOnALinkedInstancePath` (fails on base: `*`), `#thePortalsPreflightWithItsBrowserIdHeaderIsAcceptedOnALinkedInstancePath` (fails on base: 403) | ✅ added at stage 5, and it is the drift |
| Unknown origin gets the wildcard without credentials | `#aLinkedInstanceOnAnUnknownOriginMayReadItsWallet`, `#aLinkedInstancesPreflightIsAcceptedWithoutCredentials` | ✅ added at stage 5, same outcome on both revisions |
| The any-origin rule allows fewer headers | `#aLinkedInstanceMayNotSendThePortalsBrowserIdHeader` (403 on both) | ✅ added at stage 5, unchanged |
| Unknown origin refused off the linked-instance paths | `#anUnknownOriginIsRefusedOffTheLinkedInstancePaths` (403 on both) | ✅ added at stage 5, unchanged |
| No `Origin` header | `#aRequestWithoutAnOriginIsNotACrossOriginRequest` | ✅ added at stage 5, unchanged in digest |
| Account linking off | `SupabaseSecurityConfigMoreTest#flagOffKeepsAllowList`, `LinkedInstanceCorsFilterTest#withAccountLinkingOffAnUnknownOriginIsRefusedOnTheLinkedInstancePaths` | ✅ baseline and stage 5, unchanged |
| Through the assembled security filter chain | no test | ❌ → #1 |
| Everything else the application does | 52 proprietary and 13 other saas traces | ✅ unchanged |

Before stage 5 the second to sixth rows were ❌: `covers` found the rule builder in six saas
baselines and Spring's rule lookup and origin check in two, and nothing running
`DefaultCorsProcessor` or `CorsFilter`.

### Suggested Labels

None needed. The stage 2 configuration labels `SupabaseSecurityConfig.corsConfigurationSource`,
`SecurityConfiguration.corsConfigurationSource`, Spring's `CorsConfiguration.checkOrigin`,
`checkHttpMethod`, `checkHeaders`, `UrlBasedCorsConfigurationSource.getCorsConfiguration` and
`DefaultCorsProcessor.processRequest`, `handleInternal`, `rejectRequest` as `security.cors`, a
project label. Every changed node in this review carries it.

### Behavioral Drift

Eleven saas traces changed. Five from the baseline, six from stage 5.

    the portal (an allow-listed origin), GET /api/v1/payg/wallet

    base:  CorsFilter -> rule lookup by path -> the any-origin rule
             -> processor: checkOrigin "*", checkHttpMethod, checkHeaders
             -> Access-Control-Allow-Origin: *, no credentials

    head:  CorsFilter -> rule lookup: allow-list rule for /**,
                         checkOrigin(portal) (security.cors) accepts -> the allow-list rule
             -> processor: checkOrigin, checkHttpMethod, checkHeaders
             -> Access-Control-Allow-Origin: the portal, Access-Control-Allow-Credentials: true

    the portal's preflight, OPTIONS /api/v1/payg/wallet, Access-Control-Request-Headers: X-Browser-Id

    base:  the any-origin rule -> checkHeaders refuses X-Browser-Id -> rejectRequest 403
    head:  the allow-list rule -> checkHeaders allows it -> 200. rejectRequest leaves the path.

    a linked server (an unknown origin), on a linked-instance path

    base:  rule lookup by path -> the any-origin rule -> "*" without credentials
    head:  allow-list lookup, checkOrigin refuses -> linked-instance lookup -> the any-origin
           rule -> "*" without credentials. Two nodes more, the same answer. Intended.

    an unknown origin off those paths: refused 403 on both. On head the refusal comes after the
    same two lookups. Account linking off: the plain allow-list, unchanged in shape and answer.
    No Origin header: passed through, unchanged.

    the four `Cors` group baseline traces: one `getCorsConfiguration` node added, because HEAD's
    test helper resolves a rule through the source instead of reading the rule map. Test-side,
    explained by the diff, blessed.

The fifty-two proprietary traces, which cover the MCP security chain, the API-key filter, login,
users, invitations, the licence tier checks, the persistence stores, the failure-events API, the
policy engine, storage encryption, audit, signing and certificates, PDF accessibility and the
self-hosted CORS rule builder, and the other thirteen saas traces, are unchanged in digest
between the two revisions.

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
Enterprise filter and the licence service labeled `license.gate`. Spring Security's
`AuthorizationFilter.doFilter` and `AuthorizationManagerBeforeMethodInterceptor.invoke` labeled
`security.authorization`. Added for this trial: `org.springframework.web.cors` rule lookup,
checks and processor, and the two rule builders, labeled `security.cors`.
`org.springframework.security.web` and `org.springframework.web.filter` shallow, with the chain
wrappers, firewall, matchers, context holders and header writers excluded.

**Deviation: parameterized tests.** The agent's JUnit recorder writes no recording for a
`@ParameterizedTest`. The linked-instance group's two parameterized tests on BASE, and the six
HEAD adds, are not in the baseline. The stage 5 tests are plain `@Test` methods.

**Deviation: filter chain.** No test on either revision sends a cross-origin request through the
assembled saas security chain on a live server (finding #1).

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
