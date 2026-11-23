# AppMap Behavioral Review: a linked team's seat count becomes the instance's user limit

**Revisions:** `appmap-head` (4795ab975) vs `appmap-base` (3ab5f55c1e) · **Date:** 2026-09-17 ·
**Commit:** `4795ab975` Report the linked team's seat count and use it as the user limit (PR 7872, merged 9 Sep 2026 as `a8c597da9`)

> ⚠️ **How this review works.** Ninety-one test runs were recorded on both revisions with the
> AppMap Java agent. A recording is the tree of calls a test made, the security gates it passed
> through, the SQL it ran and the outbound HTTP it made. Forty-nine come from the self-hosted
> subproject's own suite and thirty-eight from the hosted service's, and those eighty-seven are
> the baseline. Four were added at stage 5 of the protocol, after both comparisons came back
> silent because neither baseline reaches the changed code. Timing and data values are excluded
> from the comparison, so every difference below is a real difference in what ran. Two caveats,
> stated once. The change spans two subprojects, so there are two baselines rather than one, and
> the reviewed revision is the merge rather than today's main, which has moved on in the ways
> noted at the end of the drift section.

## What the change does

A self-hosted Stirling instance can be linked to a team on the hosted service. This change makes
the hosted service report how many seats that team has bought, and makes the self-hosted instance
use that number as the maximum number of user accounts it will allow, when it has no paid licence
of its own. An instance with a licence keeps its licence's number.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 1 · a link that is revoked, or that has never been reachable, silently drops a running instance's user limit to five (#1) | decide what an unknown answer should mean, later work on main has partly done this |
| 🟢 Low | 1 · working out the user limit now reads the database and calls the hosted service on ordinary request paths (#2) | none before merge |

Not merge blocking. The feature behaves as described and a licence really does outrank the hosted
service's number. Both findings are consequences that are not in the diff and were not visible
until the code was run.

## Findings

### 1 · 🟡 MEDIUM — an instance that loses its link is cut down to five accounts

**File:** [app/proprietary/src/main/java/stirling/software/proprietary/accountlink/EntitlementCache.java](app/proprietary/src/main/java/stirling/software/proprietary/accountlink/EntitlementCache.java) ·
**Evidence:** focused traces
`UserLimitFromLinkedTeamDbTest#theSeatCountSurvivesTheSaasBecomingUnreachable` and
`#aLinkedTeamThatNamesNoSeatCountLeavesTheOldLimitAlone`

**Background.** The instance asks the hosted service what its link is entitled to, and keeps the
answer in a cache for five minutes. When the hosted service answers "this link is revoked", the
cache stores a fixed revoked entitlement whose job is to stop billable work. That same object is
now also the source of the user limit.

```
admin page / create user / invite
      |
      v
calculateMaxAllowedUsers
      |
      +-- instance has a paid licence -> the licence's number          [tested]
      |
      v  no licence: ask the cache
          |
          +-- hosted service says 25 seats -> 25 accounts allowed      [tested]
          +-- hosted service unreachable, answer already cached
          |        -> last known 25 kept                               [tested]
          +-- link revoked, or never reached at all
                   -> revoked entitlement carries no seat count
                   -> limit falls back to 5                            [the finding]
```

**What is right.** Once an answer has been cached, a hosted service that starts failing leaves
the last known seat count in place, and the recording confirms it. A licence also wins outright:
the head recording of that test is identical to the base one, with no cache lookup, no credential
read and no outbound call, which is a stronger statement than the assertion alone.

**What is off.** The revoked entitlement is built with a five argument constructor that leaves
the seat count empty, so a revoked link does not only block billable work, which is its
documented job. It also drops the user limit back to five on a new install. An instance that had
been running on a team's 25 seats is then below its own limit: no new accounts can be created,
and the admin page reports a limit smaller than the number of accounts already in use. The same
happens the first time the instance asks and the hosted service cannot be reached, because
nothing has been cached to fall back on.

**Fix.** Treat "I do not know" differently from "zero": keep the last known seat count, or floor
the limit at the number the instance had. Later work on main does the second of these with
`Math.max(grandfatheredLimit, fromSaas)` and by storing the seat count in the instance's own
settings row.

### 🟢 Low

- **2** · Working out the user limit now does a database read and an outbound call on request
  paths —
  [UserLicenseSettingsService.java](app/proprietary/src/main/java/stirling/software/proprietary/security/service/UserLicenseSettingsService.java)
  `calculateMaxAllowedUsers` — the recordings show a new sequence inside it: a transaction that
  reads the device credential, then an HTTP call to the hosted service with a ten second timeout.
  That method is called when a user is created or listed, when an invite link is generated or
  accepted, when the admin page is rendered, and once more before a user is saved. The
  five minute cache keeps the frequency low, but whichever request arrives after it expires pays
  for the refresh, so a hosted service that is slow rather than down adds up to ten seconds to an
  admin page load. Refreshing on a schedule instead would keep it off the request path. The
  ordering is at least right: the credential's transaction is committed before the call starts,
  so no database connection is held across the network.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behaviour compared | ⚠️ 4 changed, 0 new, 0 removed of 91 | all four are the stage 5 traces. Both baselines, 49 self-hosted and 38 hosted, are identical on the two revisions |
| Behaviour changed in code the pull request did not touch | ✅ none | the added calls are all inside the limit calculation and the cache it now uses |
| Places that should have the check but do not | 🟡 → #1 | nothing decides what an unknown entitlement should mean for the limit, so it silently means five |
| Tests and recordings for the new behaviour | ✅ after stage 5 · ❌ before it | the pull request's own tests mock the cache, so they cannot show the credential read or the outbound call |
| Database queries | ⚠️ 1 new read | the device credential read inside the refresh, in its own committed transaction. No existing query changed on either subproject |
| HTTP responses | ⚠️ 1 new outbound call | the entitlement fetch, see #2. The hosted service's own responses gain the seat count field and nothing else |
| Intended changes confirmed by a recording | ✅ | an instance with no licence linked to a team that paid for 25 seats allows five accounts on base and 25 on head, with the licence row and the credential read from PostgreSQL, the entitlement fetched over HTTP and held in the production cache |
| Existing defect on the base revision | ✅ none found | the base behaviour on this path is simply the old fixed limit |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature list

1. **Report the team's seat count** from the hosted service's entitlement endpoint, read from the
   team's own extensions row.
2. **Parse the seat count** into the instance's entitlement object.
3. **Use it as the user limit** when the instance has no paid licence.
4. **Keep a licence's number ahead of it** when the instance does have one.

### Coverage matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| The team's seats become the limit | `UserLimitFromLinkedTeamDbTest#theSeatsTheLinkedTeamPaidForBecomeTheUserLimit` | ✅ added at stage 5, fails on base, and it is the drift |
| A licence outranks the team's seats | `UserLimitFromLinkedTeamDbTest#aLicenceOutranksTheSeatsTheLinkedTeamPaidFor` | ✅ added at stage 5, passes on both, and the recording shows the remote service is never asked |
| A team naming no seat count leaves the limit alone | `UserLimitFromLinkedTeamDbTest#aLinkedTeamThatNamesNoSeatCountLeavesTheOldLimitAlone` | ✅ added at stage 5 |
| A hosted service that fails after an answer was cached | `UserLimitFromLinkedTeamDbTest#theSeatCountSurvivesTheSaasBecomingUnreachable` | ✅ added at stage 5, fails on base |
| **A revoked link, or one never reached at all** | **no test, on either revision** | ❌ **uncovered** → #1 |
| The cost of the refresh on request paths | the same four recordings | ⚠️ visible only in the recordings, see #2 |
| **The hosted service's response shape against what the instance parses** | **no contract check anywhere in the build** | ❌ **uncovered** — both sides live in this tree so a mismatch would be caught by reading, and a recorded provider contract is the general fix. Project level, not a defect in this change |

### Suggested labels

- **`io.http`** — [AccountLinkClient.java](app/proprietary/src/main/java/stirling/software/proprietary/accountlink/AccountLinkClient.java) `fetchEntitlement` — the whole of #2 is this call appearing on a request path, and it is invisible in a comparison unless outbound calls are labelled.
- **`security.authorization`** — [UserLicenseSettingsService.java](app/proprietary/src/main/java/stirling/software/proprietary/security/service/UserLicenseSettingsService.java) `calculateMaxAllowedUsers` — this decides whether an account may be created, and #1 is that decision changing because of an unrelated failure.

### Behavioural drift

The intended drift is in the four stage 5 recordings, where the limit calculation gains the cache
lookup, the credential read and the outbound call. Everything else held still: across both
baselines there is no new or removed SQL on any existing path, no change to any authorization
filter or method security check, no transaction boundary change beyond the read-only one above,
no new repository call apart from the credential read, and no change to retry, scheduling or
asynchronous behaviour. Neither subproject's API broke.

Today's main has moved on from the reviewed merge in two ways relevant to #1: the seat count is
stored in the instance's own licence settings row and read back when the hosted service has
nothing to say, and the limit is floored at the grandfathered value, so a revoked or unreachable
link no longer drops the instance below the limit it had. The synchronous credential read and
outbound call on request paths remain, and main adds a write to the settings row whenever the
seat count has changed, on the same paths.

</details>

## Setup notes

Recording is the AppMap Java agent attached to the Gradle test task in each subproject, in an
ordinary clone rather than a linked worktree, because the agent collects no git metadata inside
one. Because the change spans two subprojects there are two baselines and two manifests. The four
added tests run against PostgreSQL 16 in a container through Testcontainers, which works with
Podman as well as Docker, and stub the hosted service with a local HTTP server answering in the
shape the application's own client parses, so the client, the cache and the database are all
real.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
