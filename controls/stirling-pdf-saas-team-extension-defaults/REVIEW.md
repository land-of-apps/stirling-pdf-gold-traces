# AppMap Behavioral Review: one meaning for a team's seat number

**Revisions:** `appmap-head` (c6a373ad33) vs `appmap-base` (e1f94f711d) · **Date:** 2026-09-17 ·
**Commit:** `c6a373ad33` Give the team seat count one meaning and fix the readings that were wrong (PR 7932, merged 11 Sep 2026 as `ec9c21ae1`)

> ⚠️ **How this review works.** Ninety-seven test runs were recorded on both revisions with the
> AppMap Java agent. A recording is the tree of calls a test made, the gates it passed through,
> the SQL it ran and the outbound HTTP it made. Fifty-three come from the self-hosted
> subproject's own suite and thirty-eight from the hosted service's, and those ninety-one are the
> baseline. Six were added at stage 5 of the protocol, after both comparisons came back silent
> because neither baseline runs any of the changed classes. Timing and data values are excluded
> from the comparison, so every difference below is a real difference in what ran. Two caveats,
> stated once. The change spans two subprojects, so there are two baselines, and two of the added
> tests are written to the head revision's behaviour, so their base recordings are the old
> behaviour rather than a broken test.

## What the change does

The hosted service keeps a small row per team holding two numbers, the seats the team has and the
seats it is using. Three parts of the product read that number and each took it to mean something
different: how many seats were bought, how many people may join, and what ceiling a linked
self-hosted instance should put on its own user accounts. The change gives the number one
meaning. A linked instance may have its limit raised by the hosted number but never lowered below
what it already carries, "how many seats did this team buy" becomes one method that answers
"none" for the free allowance and for the unlimited sentinel, and a team that has bought nothing
is described by the free allowance of five rather than by one.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 0 | none |
| 🟢 Low | 1 · the same constant that fixes the instance-side limit also raises a personal team's seat ceiling from one to five, which nothing in the change mentions (#1) | none before merge, worth a look from whoever owns hosted capacity |

Safe to merge, and it repairs a real defect that the base revision has. On base, linking a fresh
instance to an ordinary personal cloud account cut the instance's user limit to one, and a
three seat team cut a twelve account instance to three. The recordings show both repaired.

## Findings

### 🟢 Low

- **1** · A personal team now admits five people where it admitted one —
  [SaasTeamExtensions.java](app/proprietary/src/main/java/stirling/software/proprietary/saas/model/SaasTeamExtensions.java)
  — the hosted side admits a member with a conditional update that increments seats used only
  while it is below seats held, and a personal team's row carries the defaults, so raising the
  default raises that ceiling. The recording of one test on the two revisions shows it plainly:
  on base twenty-four events and four statements, one member admitted and the next refused. On
  head forty-eight events and eight statements, five admitted and the sixth refused. Nothing in
  the description mentions a personal team's capacity, and "personal" reads as one person. It is
  latent rather than live, because the first invitation converts a personal team to a standard
  one and sets its seats to the unlimited sentinel, so no path meets the five seat ceiling today.
  It stops being latent the moment someone adds a second way to join.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behaviour compared | ⚠️ 4 changed, 0 new, 0 removed of 97 | the four are stage 5 traces. Two more stage 5 traces are identical on the two revisions and are controls. Both baselines, 53 self-hosted and 38 hosted, are silent |
| Behaviour changed in code the pull request did not touch | ⚠️ the hosted seat guard | the guard is not edited, and its ceiling moves because the default it reads moved, see #1 |
| Places that should have the check but do not | ✅ not applicable | the checks exist on both sides, and the change is about what number they read |
| Tests and recordings for the new behaviour | ✅ after stage 5 · ❌ before it | no project test on either side runs the changed classes |
| Database queries | ✅ clean | no statement added or removed on any path, on either subproject. The seat guard issues the same statement and reaches a different answer |
| HTTP responses | ✅ clean | the instance still makes the same single call to the hosted entitlement endpoint, and no interface changed |
| Intended changes confirmed by a recording | ✅ | a personal cloud account no longer drops a fresh instance to one account, a three seat team no longer drops a twelve account instance to three, and a twenty-five seat team still gives twenty-five, that last recording being identical on the two revisions |
| Existing defect on the base revision | reported, and it is what the change fixes | the base behaviour locked an instance down to the number of seats the hosted side happened to report, including one |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature list

1. **Floor the instance's limit** so the hosted number can raise it but not lower it below what
   the instance already carries.
2. **One method for "seats bought"**, answering none for the free allowance and for the unlimited
   sentinel.
3. **Describe a team that bought nothing by the free allowance**, in the row defaults, in a new
   personal team, and when there is no row at all.

### Coverage matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| A solo cloud account does not lock the instance down | `UserLimitFromASmallLinkedTeamDbTest#aSoloCloudAccountDoesNotLockTheInstanceDownToItself` | ✅ added at stage 5, fails on base |
| A small team cannot evict accounts the instance already has | `UserLimitFromASmallLinkedTeamDbTest#aTeamSmallerThanTheInstanceCannotEvictTheAccountsItAlreadyHas` | ✅ added at stage 5, fails on base |
| A bigger team still sets the limit | `UserLimitFromASmallLinkedTeamDbTest#aTeamBiggerThanTheInstanceStillSetsTheLimit` | ✅ added at stage 5, identical on both revisions, the control |
| A personal team's capacity | `PersonalTeamSeatCeilingDbTest#aPersonalTeamHoldsOnlyTheOnePersonWhoseTeamItIs` | ✅ added at stage 5 → #1 |
| What a team that bought nothing reports | `PersonalTeamSeatCeilingDbTest#theSeatsPageShowsTheFreeAllowanceForATeamThatHasBoughtNothing` | ✅ added at stage 5, the same correction seen from the hosted end |
| A standard team is not held to the default | `PersonalTeamSeatCeilingDbTest#aStandardTeamIsNotHeldToTheSidecarDefault` | ✅ added at stage 5 |
| **The hosted service's response shape against what the instance parses** | **no contract check in the build** | ❌ **uncovered** — the local HTTP server proves what the instance does with an answer of a given shape, not that the hosted service still answers in that shape. A recorded OpenAPI or Pact contract is the usual fix, and it is project level rather than a defect here |

### Suggested labels

- **`security.authorization`** — the hosted seat guard's conditional update — #1 is a capacity decision moving without the decision being edited, which a comparison surfaces only if the guard is labelled.
- **`sql`** — [SaasTeamExtensionService.java](app/proprietary/src/main/java/stirling/software/proprietary/saas/service/SaasTeamExtensionService.java) — the guard's whole behaviour is one statement's where clause, and labelling it is what makes "same statement, different answer" readable.

### Behavioural drift

The fix is a floor rather than a change of source, and the recordings say so: both revisions make
the same single call to the hosted entitlement endpoint and issue the same two statements against
the instance's licence settings table, and the only difference in the call tree is the number the
calculation returns. Nothing else moved. No statement added or removed on any path in either
subproject, no transaction boundary change, no new outbound call, no authorization or licence
check added or removed anywhere in the ninety-one baseline recordings, and no interface change.

Today's main has moved on. The seat guard has since been tightened so the exemption that spared
standard teams is gone, and the guard is now applied to every team. Combined with the default
this change introduced, a team holding a row it never bought seats for stops admitting members at
five on main today, where before this change the same team either stopped at one or never stopped
at all. Teams converted from personal to standard carry the unlimited sentinel and are
unaffected. That is not a finding against this change, which had the exemption in place, and it
is where the constant it introduced now lands.

</details>

## Setup notes

Recording is the AppMap Java agent attached to the Gradle test task in each subproject, in an
ordinary clone rather than a linked worktree, because the agent collects no git metadata inside
one. Because the change spans two subprojects there are two baselines and two manifests. All six
added tests run against PostgreSQL 16 in a container through Testcontainers, which works with
Podman as well as Docker. The instance-side tests use the production account link client,
credential store and entitlement cache with a local HTTP server standing in for the hosted
endpoint. The hosted-side tests use the real repository and the real seat guard statement.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
