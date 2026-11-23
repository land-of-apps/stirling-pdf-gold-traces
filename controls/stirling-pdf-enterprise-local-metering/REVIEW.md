# AppMap Behavioral Review: Enterprise work is metered in the instance's own ledger

**Revisions:** `appmap-head` (1a185c4668) vs `appmap-base` (131489a8df) · **Date:** 2026-09-17 ·
**Commit:** `1a185c4668` Meter Enterprise requests locally instead of skipping them (PR 7994, merged 14 Sep 2026 as `d2d11011d`)

> ⚠️ **How this review works.** Fifty-four test runs were recorded on both revisions with the
> AppMap Java agent. A recording is the tree of calls a test made, the gates it passed through,
> the SQL it ran and the outbound HTTP it made. Forty-nine come from the project's own suite and
> make up the baseline. Five were added at stage 5 of the protocol, after the first comparison
> came back silent because no baseline recording reaches the metering path. Timing and data
> values are excluded from the comparison, so every difference below is a real difference in what
> ran. One caveat, stated once. The five added tests run against PostgreSQL 16 in a container,
> which matters for the concurrency finding because the in-memory database the project's own
> tests use does not enforce the constraint that the race relies on.

## What the change does

A Stirling instance with an Enterprise licence is allowed to do billable work, and that has not
changed. What changes is what happens after the request has been served. Before, an Enterprise
request was simply not counted. Now it is costed and added to the instance's own usage ledger,
the same ledger the free tier uses. The hosted pay-as-you-go meter is deliberately not called,
which is the point of the change: licensed work must not turn into hosted spend.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 1 · licensed work spends the free monthly allowance, so an instance whose licence lapses is blocked outright rather than demoted to the free tier (#1) | decide whether a lapse should demote or block |
| 🟢 Low | 1 · every billable request on an Enterprise instance now writes to the database on the request thread (#2) | none before merge |

Not merge blocking. The feature behaves as described and the hosted meter is demonstrably never
reached. Both findings are consequences that live outside the diff.

## Findings

### 1 · 🟡 MEDIUM — an Enterprise instance whose licence lapses stops serving instead of dropping to the free tier

**File:** [app/proprietary/src/main/java/stirling/software/proprietary/accountlink/FreeTierUsageService.java](app/proprietary/src/main/java/stirling/software/proprietary/accountlink/FreeTierUsageService.java) ·
**Evidence:** focused trace
`EnterpriseUsageLedgerDbTest#whatEnterpriseSpentIsStillSpentWhenTheLicenceLapses`

**Background.** The instance keeps one monthly ledger. An unlicensed instance is allowed a small
free allowance and is blocked when the month's sum reaches it. Enterprise units are now added to
that same sum, and the gate reads the sum without asking which licence each unit was spent under.

```
Enterprise request served
      |
      v
afterCompletion -> accrue 1 unit into the free tier ledger
      |
      v  ... normal volume, allowance consumed within minutes
      |
licence expires or fails to validate
      |
      v
gate reads the month's sum -> already at the allowance
      |
      +--> blocked, FREE_TIER_EXHAUSTED, until the month rolls   [the finding]
```

**What is right.** Keeping the hosted meter out of the Enterprise path is the property the change
exists to preserve, and the recordings demonstrate it rather than asserting it: across all five,
the hosted meter is never called and the entitlement cache is never read. The ledger write itself
is the right shape, an addition in SQL rather than a read followed by a write.

**What is off.** The recorded test sets the allowance to three units, does three Enterprise
requests, then makes the licence read as an ordinary one, and the gate blocks with
`FREE_TIER_EXHAUSTED`. The pull request's own test asserts the same outcome, so the direction is
intended. What running it adds is the scale: an Enterprise instance at normal volume exhausts a
free allowance within minutes, so the day its licence expires it does not fall back to the free
tier, it stops serving billable work until the monthly period rolls. There is no floor, no
separate category, and no way back inside the month.

**Fix.** Record Enterprise units in their own category, or exclude units accrued under an
Enterprise reason from the free tier sum, so a lapse demotes the instance to whatever the free
allowance would have been rather than to nothing.

### 🟢 Low

- **2** · Metering adds database work to the request thread —
  [InstanceEntitlementInterceptor.java](app/proprietary/src/main/java/stirling/software/proprietary/accountlink/InstanceEntitlementInterceptor.java)
  `afterCompletion` — on base that method returned immediately for an Enterprise licence and
  touched no table at all. On head the recording shows the unit calculation, a select of the
  month's period row, an update of the counter, and on the first request of the month an insert,
  so three transactions become six on that first request and two extra statements on every
  request after it. `afterCompletion` runs while the request is still being handled, so those
  round trips are added to the request's own lifetime. Accrual is wrapped so a failure to record
  cannot fail the request it rode in on, which is right.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behaviour compared | ⚠️ 5 changed, 0 new, 0 removed of 54 | all five are the stage 5 traces. The 49 baseline traces are identical on the two revisions |
| Behaviour changed in code the pull request did not touch | ⚠️ the usage service and its repositories | the pull request adds two lines, and those two lines pull in the period read, the counter update and the extra transactions that live in code it does not touch, see #2 |
| Places that should have the check but do not | 🟡 → #1 | nothing distinguishes units spent under a licence from units spent under the free allowance |
| Tests and recordings for the new behaviour | ⚠️ partly | the pull request ships a test, on the in-memory database and one thread, so the race in the concurrency recording is exercised here for the first time |
| Database queries | ⚠️ 3 new | the period select, the counter update and the counter insert, all on the metering path, none of them on a path the baseline covers |
| HTTP responses | ✅ clean | no new outbound call. The hosted meter and the entitlement cache stay out of the Enterprise path on every recording |
| Intended changes confirmed by a recording | ✅ | a successful billable request leaves the ledger empty on base and records one unit on head, and a manual tool records nothing on either revision, that recording being identical between them |
| Concurrency | ✅ holds | two requests finishing together both land a unit. The recording shows two threads, two attempts at the month's anchor row, a duplicate key violation on the loser, and the loser reading the winner's row and continuing |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature list

1. **Keep the Enterprise licence allowed** at the gate, with its own reason, unchanged.
2. **Cost an Enterprise request** after the response, with the same calculator the free tier uses.
3. **Accrue the units into the instance's own ledger**, and not into the hosted meter.

### Coverage matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| Enterprise work reaches the local ledger | `EnterpriseUsageLedgerDbTest#enterpriseWorkIsWrittenIntoTheInstancesOwnLedger` | ✅ added at stage 5, fails on base, and it is the drift |
| Every billable request is counted | `EnterpriseUsageLedgerDbTest#everyEnterpriseRequestIsCounted` | ✅ added at stage 5 |
| What Enterprise spent is still spent after a lapse | `EnterpriseUsageLedgerDbTest#whatEnterpriseSpentIsStillSpentWhenTheLicenceLapses` | ✅ added at stage 5 → #1 |
| Two requests finishing together | `EnterpriseUsageLedgerDbTest#twoRequestsFinishingAtTheSameMomentAreBothCounted` | ✅ added at stage 5, and it needs the container database |
| Manual tools stay unmetered | `EnterpriseUsageLedgerDbTest#aManualToolCostsAnEnterpriseInstanceNothing` | ✅ added at stage 5, identical on both revisions |
| **What a lapse should cost, as a product decision** | **no test anywhere** | ❌ **uncovered** → #1 |

### Suggested labels

- **`sql`** — [FreeTierUsageService.java](app/proprietary/src/main/java/stirling/software/proprietary/accountlink/FreeTierUsageService.java) `accrue` — the whole of #2 is this method appearing on a path that previously issued no statement, which a comparison shows only if the ledger writes are labelled.
- **`security.authorization`** — the gate's `evaluate` — #1 is a licensing decision changing because of a counter, and the gate is where that decision is recorded.

### Behavioural drift

The intended drift is the metering call tree appearing inside `afterCompletion`, in the five
stage 5 recordings. Around it: no change to the gate's ordering or to the licence check, no
authorization step added or removed, no new outbound call, the entitlement cache not consulted,
and nothing asynchronous or mail related involved. Retry behaviour is exercised rather than
argued, since the period anchor race is caught and retried once and that path appears in the
concurrent recording.

Nothing on this path calls a remote service, so nothing was mocked and the mock drift question
does not arise. The absence is part of the result: the recordings prove the hosted client is not
reached.

</details>

## Setup notes

Recording is the AppMap Java agent attached to the Gradle test task, in an ordinary clone rather
than a linked worktree, because the agent collects no git metadata inside one. The five added
tests run against PostgreSQL 16 in a container through Testcontainers, which works with Podman as
well as Docker, and they skip themselves when no container runtime is present. The container
matters here rather than being a convenience: the concurrency recording depends on the database
enforcing the unique constraint the race runs into, which the project's default in-memory
database does not.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
