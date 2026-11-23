# AppMap Behavioral Review: which team a person's pages belong to once they have joined another team

**Revisions:** `appmap-head` (815d655bae) vs `appmap-base` (235d8fde37) · **Date:** 2026-09-17 ·
**Commit:** `815d655bae` Resolve a person's team from the team they are billed against (PR 7797, merged 7 Sep 2026 as `1b0941c4f`)

> ⚠️ **How this review works.** Forty-one test runs were recorded on both revisions with the
> AppMap Java agent. A recording is the tree of calls a test made, the security decisions it
> reached, and the SQL it ran. Thirty-eight come from the hosted service's own suite and make up
> the baseline. Three were added at stage 5 of the protocol, after the first comparison showed
> the baseline could see the new resolver being called and nothing about which team it picks.
> Timing and data values are excluded from the comparison, so every difference below is a real
> difference in what ran. Two caveats, stated once. The three added tests build the endpoints
> reflectively so that identical source compiles on both revisions, since the constructors gained
> a collaborator, and one authorization method is missing from every recording for the reason
> given at the end of the drift section.

## What the change does

A person in the hosted service can belong to more than one team. They get their own home team
when they sign up, and accepting an invitation adds a membership in the inviting team while
leaving the home one in place. Accepting also repoints the person's team on their user row, which
is what billing charges against. Before this change the read endpoints worked out "your team" by
taking the oldest of the person's memberships. After it they read the team on the user row and
take the role from the membership for that team, in one new class that the wallet, invoices,
payment method, procurement, legal, usage and account link paths all call.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 1 · the old rule was deciding authorization as well as display, so on the base revision a joined member could bind a self-hosted instance on the strength of leading a different team (#1) | none, this change is the fix, and it is worth saying so in the description |
| 🟢 Low | 1 · the usage endpoint runs one extra query per team member, on both revisions and on main (#2) | fix separately |

Safe to merge, and it repairs a real defect: on the base revision a person who joined another
team was shown their old team's figures while being billed for the new one. The recordings show
it repaired.

## Findings

### 1 · 🟡 MEDIUM — on the base revision a joined member can bind an instance to a team they only belong to

**File:** [app/proprietary/src/main/java/stirling/software/proprietary/saas/accountlink/LeaderTeamResolver.java](app/proprietary/src/main/java/stirling/software/proprietary/saas/accountlink/LeaderTeamResolver.java) ·
**Evidence:** focused trace
`JoinedMemberTeamResolutionDbTest#bindingAnInstanceNeedsLeadershipOfTheTeamThePersonIsBilledAgainst`,
allowed on base and `403 FORBIDDEN` on head

**Background.** Binding a self-hosted instance to a team is the step that issues the instance a
device credential, decides the entitlement it reads, and decides whose usage it reports. The
resolver answers two questions at once: may this caller bind, and to which team.

```
caller: joined another team, leads only their own home team
      |
      v
base: take the OLDEST membership  -> the home team, role LEADER
      |                                 |
      |                                 +-- allowed, and bound to the home team   [the finding]
      v
head: take the team on the user row -> the team they are billed against, role MEMBER
                                        |
                                        +-- 403 FORBIDDEN
```

**What is right.** The head behaviour reads the role for the team the person is actually billed
against, and refuses when they merely belong to it. A person who has only ever had one team
resolves to that team and binds to it identically on both revisions, which the third focused
recording shows.

**What is off.** On the base revision everything the binding grants is attached to a team on the
strength of a role held in a different one. The description presents the change as a billing and
display correction, so a reader would not know an authorization decision moved with it. The
exposure needs an existing hosted account rather than a stranger, which is why this is medium
rather than high.

**Fix.** This change is the fix. The regression test is the one added here: give a person a home
team they lead and a joined team they only belong to, then ask the resolver to bind.

```java
assertThat(resolver.resolve(user, true).status()).isEqualTo(HttpStatus.FORBIDDEN);
```

### 🟢 Low

- **2** · The usage endpoint issues one extra statement per team member —
  [User.java](app/proprietary/src/main/java/stirling/software/proprietary/security/model/User.java)
  — it loads the team's memberships and reads each member's username, and each of those reads
  pulls that member's authority rows in its own statement, because the authorities mapping is
  eager in a file this change does not touch. The base recording of a three person team issues
  two of them, the head recording of a five person team issues four. It is on both revisions and
  on main today, and it grows with team size. The change is not the cause, and it makes the
  ordinary case bigger, because the team now resolved is the shared one rather than somebody's
  personal team. This is the third case in this experiment where the same eager mapping shows up
  as unrequested queries, after 7846 and 7867.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behaviour compared | ⚠️ 8 changed, 0 new, 0 removed of 41 | five baseline traces changed, all in the same shape, and all three stage 5 traces |
| Behaviour changed in code the pull request did not touch | ✅ none | the five changed baseline traces differ only by the resolver appearing where the controller used to do the work inline |
| Places that should have the check but do not | 🟡 → #1 | the base revision's leadership check reads the wrong team, and nothing else guards the binding |
| Tests and recordings for the new behaviour | ✅ after stage 5 · ❌ before it | all five baseline tests that reach this code hand the controller a mocked repository, so the two membership scenario cannot be expressed to them |
| Database queries | ✅ improved | one query text removed and one added. On the usage path the membership lookup disappears entirely, because the team comes from the already loaded user row, so that endpoint issues one fewer statement. On the account link path the count is unchanged. Separately, see #2 |
| HTTP responses | ✅ clean | no interface changed, and no new outbound call |
| Intended changes confirmed by a recording | ✅ | with both membership rows in a real database, the usage endpoint reports the three person home team on base and the five person billed team on head |
| Existing defect on the base revision | reported, scored as #1 and #2 | the base authorization behaviour is what the change fixes, and the N+1 is untouched by it |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature list

1. **One resolver** for "which team is this person's team", reading the team on the user row.
2. **Role read from the membership for that team**, rather than from the oldest membership.
3. **Seven paths repointed at it**: wallet, invoices, payment method, procurement, legal, usage
   and account link.

### Coverage matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| The usage page counts the billed team | `JoinedMemberTeamResolutionDbTest#theUsagePageCountsTheTeamThePersonIsBilledAgainst` | ✅ added at stage 5, fails on base |
| Binding needs leadership of the billed team | `JoinedMemberTeamResolutionDbTest#bindingAnInstanceNeedsLeadershipOfTheTeamThePersonIsBilledAgainst` | ✅ added at stage 5, fails on base → #1 |
| Someone with one team is unaffected | `JoinedMemberTeamResolutionDbTest#someoneWhoHasNeverJoinedAnotherTeamIsUnaffected` | ✅ added at stage 5, identical on both revisions, the control |
| The resolver is called from the seven paths | five existing hosted recordings | ⚠️ they show the call and not the answer, because all five mock the repository |
| **A user row pointing at a team the person has no membership in** | **no test, on either revision** | ❌ **uncovered** — the new code logs a warning and treats them as not a leader, which is the safe direction, and nothing repairs the row |
| **The spending cap authorization expression** | **absent from all 41 recordings** | ❌ **not recorded**, see the drift section |

### Suggested labels

- **`security.authorization`** — [LeaderTeamResolver.java](app/proprietary/src/main/java/stirling/software/proprietary/saas/accountlink/LeaderTeamResolver.java) `resolve` — this is the decision in #1, and it is only in the trace at all on head because the work moved into a method that takes an argument.
- **`sql`** — the usage endpoint's member listing — #2 is invisible without statement level labelling, and it is the third appearance of the same eager mapping.

### Behavioural drift

The intended drift is one query text removed and one added, with the call trees otherwise the
same, and no new outbound call, no new transaction boundary and no change to any filter or licence
gate. The change does not reconcile the two records: it leaves the home membership in place after
an invitation is accepted, so the two row shape that caused the defect is still the normal shape
of the data, and the fix is that only one of the two records is now consulted.

One gap in the recording itself is worth reporting to AppMap. The security expression Spring
Security calls to decide whether a caller may change a team's spending cap appears in none of the
forty-one recordings on either revision, although the class is instrumented and its siblings that
take arguments are all recorded from the same test class. The missing methods are the no argument
ones whose names read like property getters, which is consistent with the Java agent skipping
bean accessors. The consequence for a review like this one is that an authorization decision is
invisible, and a reviewer comparing the base recordings would see the check neither before nor
after and could conclude it does not run.

</details>

## Setup notes

Recording is the AppMap Java agent attached to the Gradle test task, in an ordinary clone rather
than a linked worktree, because the agent collects no git metadata inside one. The three added
tests run against PostgreSQL 16 in a container through Testcontainers, which works with Podman as
well as Docker. They construct the endpoints reflectively so that the identical test source
compiles and runs on both revisions, since the constructors gained a collaborator, and the two
base failures are the base revision's behaviour recorded rather than broken tests.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
