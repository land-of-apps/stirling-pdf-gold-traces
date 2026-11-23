# AppMap Behavioral Review: a Server licence stops paying for direct API calls and Automate runs

**Revisions:** `appmap-b-head` (ba6d6d420a) vs `appmap-b-base` (ffca42e5dd) · **Date:** 2026-09-17 ·
**Commits:** `ba6d6d420a` Preserve Server licence access to API and Automate (PR 8032)

> ⚠️ **How this review works.** One hundred and one of the project's JUnit tests were recorded on
> both revisions with the AppMap Java agent (a gold trace: the security filters and gates a request
> passes through, the application code it reaches, the SQL it runs). Eighty-nine come from the
> project's own suite, chosen one per subsystem with the refusals the suite already had. Twelve were
> added at stage 5 of the protocol, after the first comparison showed which parts of the entitlement
> gate had moved and which of them no test reaches with its real collaborators. The two sets were
> compared. Timing and data values are excluded, so every change below is a real difference in what
> ran. Four caveats, stated once. The database is in-memory H2, the project's default at runtime,
> not Postgres. The class that answers the new licence question does not appear in any recording on
> either revision, because the recording configuration names four of its methods and instruments
> only those, so the licence decision is observed by its effect rather than directly. Three of the
> twelve added tests assert the head revision's behavior and so fail on the base revision by
> design, and their recordings show the old behavior. One live-server test asserts a five-second
> completion deadline that the instrumented run exceeds, so it fails on both revisions while its
> recording is complete and stable.

## What the change does

Someone who runs their own Stirling-PDF server gets a monthly allowance of processing credits. A
gate decides for every request whether the work is free, paid for out of that allowance, or refused
because the allowance is gone. Interactive use in the browser has always been free, and calls made
with an API key, the AI tools, and automations have been billable. This change makes an installed Server
licence cover two of those: a direct call to a PDF tool made with an API key, and a run of the
Automate tool. Those calls are served even when the allowance is spent, and nothing is written to
either the local ledger or the cloud one. Policy runs, AI tools and automation steps the server
dispatches to itself keep paying. A team allowance that raises the tier the server reports is not an
installed licence and buys nothing. The licence is read for each decision, so taking it away puts the
charging back.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 0 | none |
| 🟢 Low | 2 · On a Server licence the exemption for a browser-run automation is decided by the kind of run the browser claims, and nothing on the server corroborates it (#1). The class that answers the new licence question is instrumented for four named methods only, so the decision is absent from every recording (#2) | none before merge. #1 is worth a sentence in the description and a look at what could corroborate the claim. #2 is a one-line change to the recording configuration |

Not merge blocking. Everything the description says the change does is confirmed by a recording, and
everything it says stays the same is confirmed by a recording. Seventeen of the one hundred and one
recordings changed and every changed node is in the code the change touches.

## Findings

### 1 · 🟢 LOW. The browser says which kind of run it was, and that decides whether it is charged

**File:** [app/proprietary/src/main/java/stirling/software/proprietary/automation/AccountLinkAutomationRunBiller.java:55](app/proprietary/src/main/java/stirling/software/proprietary/automation/AccountLinkAutomationRunBiller.java) ·
**Evidence:** `AutomationMeterClaimedSourceHttpTest.aServerLicenceRunThatCallsItselfAnAutomateRunNeverReachesTheMeter` and `#aServerLicenceRunThatCallsItselfAProcessorRunReachesTheMeter`

**Background.** Some automations run in the person's browser rather than on the server. When one
finishes, the browser posts a short report to a metering endpoint saying how many documents it
processed, and that report is the only thing the run is billed on. The change adds one more field to
that report: the kind of run, Automate or Processor. On a Server licence an Automate run is free and
a Processor run still costs credits.

```
  the browser posts its report to /api/v1/automation/meter

  {"automationName": "...", "inputs": [ ... ], "source": "PROCESSOR"}
        -> cost the inputs out -> accrue against the allowance

  {"automationName": "...", "inputs": [ ... ], "source": "AUTOMATE"}
        -> installed Server licence?  yes -> return, nothing costed, nothing accrued

  the two recordings differ only in that word. Nothing on the server says
  which kind of run actually happened.
```

**What is right.** The rule itself is applied exactly as described, and the recordings confirm every
boundary of it: a report that names no kind keeps the Processor billing, an ordinary licence is
charged whatever the report claims, and an Enterprise licence is charged nothing either way. The
work the server does itself, policy runs and internally dispatched steps, does not go through this
endpoint at all and is unaffected.

**What is off.** On a Server licence the charge now turns on a word the client chose. Two recordings
of the same work, the same licence and the same inputs, differing only in that word, are charged and
not charged. The description says the source is passed through the metering handler and that a
missing source keeps Processor billing, both of which are true, and it does not say that the source
is the client's own account of the run. That is worth stating, because it is the first time this
field decides money.

**Fix.** Either say so in the description, or give the server something to check the claim against.
The Automate tool and the Processor already differ in what the server sees during the run (the
Processor dispatches its steps through the server with the automation marker header, the Automate
tool does not), so a server-side signal exists to be correlated with the report.

### 2 · 🟢 LOW. The licence decision that grants the exemption is in none of the recordings

**File:** [app/proprietary/appmap.yml](files/head/app/proprietary/appmap.yml) ·
**Evidence:** `covers --name DynamicLicenseService` finds 0 of 82 baselines, on both revisions, while twelve of them call it

This is a finding about the recording, not about the change, and it is inherited from the
configuration the first trial in this repository wrote. `DynamicLicenseService` is the class that
answers "is an installed Server licence present". The configuration lists four of its methods by
name and instruments only those, so the new method is not recorded, and neither, in these
recordings, are the other four. The exemption is still visible in the traces, because the gate stops
reading the ledger and the meter writes nothing, but a reviewer reading the diagrams cannot see the
licence being read. Add the new method to the list, and check why the four already named do not
appear either.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behavior compared | ⚠️ 17 changed, 0 new, 0 removed of 101 | run-to-run noise such as timings and generated values is ignored, so every reported difference is a real difference in what ran. Eight of the seventeen are recordings that existed before the change was read |
| Behavior changed in code the PR did not touch | ✅ none | every changed node is in the gate, the request boundary, the automation biller, the metering endpoint, or a test whose mocked gate had to follow the gate's new argument |
| Places that should have the check but do not | ✅ | the exemption is refused for policy runs, AI tools, an ordinary licence and a team allowance without an installed key, each confirmed by a recording that is identical on both revisions |
| Tests and recordings for the new behavior | ✅ after stage 5 · ⚠️ before it | the project's own tests for this subsystem mock the licence service or the gate, so no recording put a real licence, a real gate and a real ledger together |
| Database queries | ✅ as described | no query changed. On the exempt path the ledger's read and its write both disappear, which is the whole of the change's database effect |
| HTTP responses | ✅ as described | a direct tool call that answered 402 with the allowance spent is now served. The metering endpoint answers 202 on both revisions |
| Intended changes confirmed by a recording | ✅ | the exemption itself, both ledgers skipped, the allowance-spent case, the four cases it does not cover, and the browser-run automation exemption |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature List

1. **A new licence question, "is an installed Server licence present"** ([DynamicLicenseService.java:40](app/proprietary/src/main/java/stirling/software/proprietary/security/configuration/ee/DynamicLicenseService.java)), read from the installed key rather than the tier the server reports.
2. **The gate allows a direct tool API call on that licence** with a new reason ([InstanceEntitlementGate.java:65](app/proprietary/src/main/java/stirling/software/proprietary/accountlink/InstanceEntitlementGate.java)), before it reads the link, the allowance or the ledger.
3. **The request boundary decides what counts as a direct tool API call**: billed as API and not a policy run ([InstanceEntitlementInterceptor.java:108](app/proprietary/src/main/java/stirling/software/proprietary/accountlink/InstanceEntitlementInterceptor.java)).
4. **Neither ledger is written for such a call** ([InstanceEntitlementInterceptor.java:191](app/proprietary/src/main/java/stirling/software/proprietary/accountlink/InstanceEntitlementInterceptor.java)).
5. **An automation run carries a kind**, Automate or Processor, supplied by the browser and defaulted to Processor when absent ([AutomationMeterController.java:78](app/proprietary/src/main/java/stirling/software/proprietary/automation/AutomationMeterController.java)).
6. **The self-hosted biller skips the accrual for an Automate run on that licence** ([AccountLinkAutomationRunBiller.java:55](app/proprietary/src/main/java/stirling/software/proprietary/automation/AccountLinkAutomationRunBiller.java)).
7. **The hosted edition answers "no installed licence"** and charges both kinds as before.

The frontend changes (the two files that send the kind) are outside the recording.

### Coverage Matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| Direct tool API call exempt, both ledgers skipped | `ServerLicenceApiExemptionDbTest.aServerLicenceApiToolCallWritesNothingToTheLocalLedger` (fails on base: one unit charged) | ✅ added at stage 5, and it is the drift |
| Exempt even with the allowance spent | `#aServerLicenceApiToolCallIsStillServedOnceTheGrantIsSpent` (fails on base: refused with 402) | ✅ added at stage 5, and it is the drift |
| Policy runs still pay | `#aServerLicenceProcessorRunIsStillRefusedOnceTheGrantIsSpent` | ✅ added at stage 5, same outcome on both revisions |
| AI tools still pay | `#aServerLicenceAiToolCallIsStillRefusedOnceTheGrantIsSpent` | ✅ added at stage 5, same outcome on both revisions |
| A team allowance is not an installed licence | `#aTeamAllowanceThatRaisesTheTierIsNotAnInstalledServerLicence` | ✅ added at stage 5, same outcome on both revisions |
| An ordinary licence still pays | `#anOrdinaryLicenceApiToolCallIsStillRefusedOnceTheGrantIsSpent` | ✅ added at stage 5, same outcome on both revisions |
| Interactive use still free | `#anInteractiveToolCallIsFreeAndWritesNothingOnAServerLicence` | ✅ added at stage 5, unchanged recording |
| Automate run exempt on that licence | `AutomationMeterClaimedSourceHttpTest.aServerLicenceRunThatCallsItselfAnAutomateRunNeverReachesTheMeter` (fails on base) | ✅ added at stage 5, and it is the drift |
| **Who decides the kind of run** | the same test paired with `#aServerLicenceRunThatCallsItselfAProcessorRunReachesTheMeter` | ⚠️ **the client decides** → #1 |
| A missing kind keeps Processor billing | `#aRunThatNamesNoKindAtAllReachesTheMeter` | ✅ added at stage 5 |
| An ordinary and an Enterprise licence | `#anOrdinaryLicenceReachesTheMeterWhateverTheRunCallsItself`, `#anEnterpriseLicenceNeverReachesTheMeterWhateverTheRunCallsItself` | ✅ added at stage 5, unchanged recordings |
| The licence question itself | nothing | ❌ **not instrumented** → #2 |
| The gate and the request boundary, the project's own tests | `InstanceEntitlementGateWiringTest` ×2, `InstanceEntitlementInterceptorTest` ×3, `EnterpriseProcessingHttpIntegrationTest` ×2, `PolicyAutomationBillingDbTest` | ✅ from the stage 2 baseline, and they are the drift the baseline flagged |
| Everything else the application does | 82 baseline traces | ✅ unchanged |

### Suggested Labels

- **`license.gate`**, [app/proprietary/src/main/java/stirling/software/proprietary/security/configuration/ee/DynamicLicenseService.java:40](app/proprietary/src/main/java/stirling/software/proprietary/security/configuration/ee/DynamicLicenseService.java) `hasServerLicense`. This is now a gate of its own: it decides whether a call is billed. It is not in the configuration's list of instrumented methods for this class, so it carries no label and appears in no recording (#2).
- **`license.gate`**, [app/proprietary/src/main/java/stirling/software/proprietary/accountlink/InstanceEntitlementGate.java:53](app/proprietary/src/main/java/stirling/software/proprietary/accountlink/InstanceEntitlementGate.java) `evaluate`. The gate is recorded and is where the allow-or-block decision is made, but it carries no label, so a reviewer reading a diagram has to know the class name to know what it decides.

### Behavioral Drift

Seventeen recordings changed, eight of them from the baseline that existed before any of the diff
was read.

    a direct tool call with an API key, Server licence, allowance intact

    base:  request boundary -> classify as API
             -> gate.evaluate(billable)
                  -> read the local ledger's balance
                  -> allow, reason FREE_TIER
           afterCompletion -> cost the file out -> insert one unit into the ledger

    head:  request boundary -> classify as API, not a policy run
             -> gate.evaluate(billable, directToolApi)
                  -> allow, reason SERVER_LICENSE
                  the ledger is not read
           afterCompletion -> returns at once, nothing costed, nothing written

    the same call with the allowance spent

    base:  gate blocks, reason FREE_TIER_EXHAUSTED, the boundary answers 402
    head:  gate allows, reason SERVER_LICENSE, the call is served

    a policy run, an AI tool call, an ordinary licence, a team allowance without a key

    both:  the gate reads the ledger and blocks with the allowance spent. The recordings
           differ only in that the gate is entered through its two-argument form on head,
           which is the mechanical part of the change.

    a browser-run automation reporting itself

    base:  the report is costed out through the unit calculator and reaches the meter,
           whatever it claims to be
    head:  a report claiming Automate on a Server licence is neither costed nor metered.
           A report claiming Processor, or claiming nothing, is costed and metered.

The eight baseline recordings that moved are the two live-server conversions, the two gate-wiring
tests, three request-boundary tests and the database test of policy automation billing. Two of them,
`PolicyAutomationBillingDbTest` and the saas `PaygBillingParityTest`, moved only because their mocked
gate had to follow the gate's new argument, which is mechanical propagation from the diff and carries
no behavior. The other eighty-four recordings, which cover the MCP security chain, the API-key
filter, login, users, invitations, the licence tier gates, fourteen persistence stores, the
failure-events API, the policy engine, storage encryption, audit, form detection, signing, PDF
accessibility and the saas authentication, entitlement and billing paths, are byte-for-byte
unchanged in digest between the two revisions.

</details>

<details>
<summary><b>Setup notes</b></summary>

**Recorder.** AppMap Java agent 1.30.1, resolved by the com.appland.appmap Gradle plugin 1.2.0,
JUnit recordings, one per test. The plugin's own `appmap` task is skipped by Gradle 9.7.1 as
NO-SOURCE, so the agent is attached to each recorded subproject's real test task behind `-Pappmap`.
Record command per subproject: `../../gradlew test -Pappmap -PnoSpotless
-PappmapIgnoreTestFailures=true --console=plain` with `STIRLING_FLAVOR=saas`, built by the engine
from `framework: gradle`.

**appmap.yml.** One per recorded subproject (app/proprietary, app/saas), `appmap_dir: build/appmap`.
`stirling.software` in full, with four pure helpers excluded. The project's JWT, API-key, MCP and
Supabase filters labeled `security.authentication`. The Enterprise and Premium aspects, the
Enterprise filter and the licence service labeled `license.gate`. Spring Security's
`AuthorizationFilter.doFilter` and `AuthorizationManagerBeforeMethodInterceptor.invoke` labeled
`security.authorization`. The same configuration as the first trial in this repository, whose
`methods:` entry for the licence service is finding #2.

**Deviation: database.** In-memory H2 through `@DataJpaTest`, the project's default engine at
runtime. No container runtime was available, so Postgres was not used.

**Deviation: one entry could not follow the change.** The change turns
`SaasAutomationRunBillerTest.chargesComputedUnitsAsWebAutomation` into a parameterized test, and the
JUnit recorder writes no recording for a parameterized invocation, so that entry was dropped from
both revisions. The behavior it covered is in the stage 5 entries.

**Deviation: two tests fail for reasons that are not the change.**
`EnterpriseProcessingHttpIntegrationTest` asserts a five-second completion deadline that the
instrumented run exceeds, on both revisions. Its recordings are complete and stable and are kept.
`UserAdmissionLockDbTest.twoConcurrentAdmissionsCannotBothTakeTheLastSeat` races two threads for the
last licence seat and its recording drifts now and then. The base recording was kept on both
revisions so the comparison is not polluted by it.

**Invocation record.**

    node $SKILL/appmap-gold-traces/assets/manage.mjs check  --dir app/proprietary/gold_traces --record
    node $SKILL/appmap-gold-traces/assets/manage.mjs update --dir app/proprietary/gold_traces --dry-run
    node $SKILL/appmap-gold-traces/assets/manage.mjs covers --dir app/proprietary/gold_traces --name DynamicLicenseService
    node $SKILL/appmap-gold-traces/assets/manage.mjs update --dir app/proprietary/gold_traces --record
    node $SKILL/appmap-gold-traces/assets/manage.mjs check  --dir app/saas/gold_traces --record
    node $SKILL/appmap-gold-traces/assets/manage.mjs update --dir app/saas/gold_traces --record
    node $SKILL/appmap-review/assets/review.mjs compare --base appmap-b-base --head appmap-b-head --dir app/proprietary/gold_traces
    node $SKILL/appmap-review/assets/review.mjs compare --base appmap-b-base --head appmap-b-head --dir app/saas/gold_traces
    Run in: the repository root of the Stirling-PDF clone, on each branch in turn.

</details>

Repositories, commits and pull request numbers are named. The people who wrote them are not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
