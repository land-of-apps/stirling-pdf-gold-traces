# AppMap Behavioral Review: the session graph is loaded for participant-facing signing endpoints

**Revisions:** `appmap-head` (47d3a95220) vs `appmap-base` (02b7b17f9f) · **Date:** 2026-09-17 ·
**Commit:** `47d3a95220` Load the session with the participant for the participant endpoints (PR 7867, open at the time of review, reviewed against main at `9c70b33f`)

> ⚠️ **How this review works.** Fifty-one of the project's JUnit tests were recorded on both
> revisions with the AppMap Java agent. A recording is the tree of calls a test made, the security
> filters and gates it passed through, and the SQL it ran. Forty-nine come from the project's own
> suite and make up the baseline. Two were added at stage 5 of the protocol, after the first
> comparison showed that no baseline recording issues a single query against the participant
> table. Timing and data values are excluded from the comparison, so every difference below is a
> real difference in what ran. One caveat, stated once. The two added tests run against
> PostgreSQL 16 in a container and assert the head revision's behaviour, so both fail on the base
> revision by design and their base recordings are the old behaviour.

## What the change does

A person invited to sign a document holds a share token, a long random string in the link they
were sent. Four pages on `WorkflowParticipantController` accept that token, look up the invitation
row, and then read the signing session it belongs to, in order to show who else is signing and who
owns the workflow. The change adds a second lookup to `WorkflowParticipantRepository`,
`findByShareTokenWithSession`, which loads the invitation, its session, the session owner and the
other invitations in one query, and points those four pages at it. It also keeps a reference to the
session across a `save()` call in two of them, because `save()` hands back a fresh object whose
session is not loaded.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 1 · the page that shows a signing session to an invited person fails for every caller on main today, and this change is the fix (#1) | merge this, or fix the same lookup another way |
| 🟡 Medium | 0 | none |
| 🟢 Low | 2 · the owner's password hash and API key are now pulled into memory on a link-only page (#2), and every call now also loads the owner's roles in a second query (#3) | none before merge |

Merge blocking in the sense that the behaviour it fixes is broken on main right now. The change
itself is correct, and the two low findings are consequences of it that the description does not
mention.

## Findings

### 1 · 🔴 HIGH — the page an invited signer opens from their link fails for everyone

**File:** [app/proprietary/src/main/java/stirling/software/proprietary/workflow/controller/WorkflowParticipantController.java](app/proprietary/src/main/java/stirling/software/proprietary/workflow/controller/WorkflowParticipantController.java) ·
**Evidence:** focused traces
`WorkflowParticipantSessionGraphDbTest#aParticipantTokenOnATwoSignerSessionMapsTheSessionOutsideATransaction`
and `#aParticipantTokenOnASingleSignerSessionMapsTheSessionOutsideATransaction`, both failing on base

**Background.** When someone opens their signing link, the server looks up their invitation by the
share token and then turns it into a response that names the workflow and the other signers. The
lookup and the response building happen in two separate steps. The database connection that served
the lookup is closed as soon as it returns, because the application sets
`spring.jpa.open-in-view=false` and the controller is not marked `@Transactional`.

```
GET /workflow/participant/{shareToken}
      |
      v
findByShareToken  -> invitation row loaded, session left as a placeholder
      |
      v  (database connection closed here)
WorkflowMapper.toResponse -> reads participant.getSession()
      |
      +-- base: placeholder has nothing to answer with -> LazyInitializationException -> HTTP 500
      +-- head: session already loaded by the one query -> page renders
```

**What is right.** The new lookup loads exactly what the response needs in one query, and it does
not break the single-result contract: with two signers on one session the recording still shows
one select and one invitation returned, so the fetch join does not duplicate rows.

**What is off.** On the base revision both focused tests fail with

```text
org.hibernate.LazyInitializationException:
Could not initialize proxy [stirling.software.proprietary.workflow.model.WorkflowSession#1] - no session
```

and main at `9c70b33f` still calls the plain `findByShareToken` at all four call sites, so the
invited signer sees an error page rather than the document, every time, not only in an edge case.

**Fix.** This change is the fix. The regression test is the one added in this case: load an
invitation by share token with the finder the pages use, then read the session after the finder
has returned, with no transaction open.

```java
WorkflowParticipant p = repository.findByShareTokenWithSession(token).orElseThrow();
assertThat(p.getSession().getOwner().getUsername()).isEqualTo("owner");
```

### 🟢 Low

- **2** · The new query carries the workflow owner's credentials into a page that is reached with a
  link rather than an account —
  [WorkflowParticipantRepository.java](app/proprietary/src/main/java/stirling/software/proprietary/workflow/repository/WorkflowParticipantRepository.java)
  — it selects the owner's whole row, `password`, `api_key` and single sign-on identifiers
  included, plus every other signer's share token, while the response mapper reads only the owner's
  id and username and deliberately strips the peer tokens (advisory GHSA-qgg6-mxw4-xg62). Nothing
  is disclosed today, and a projection of the owner's username, or the existing denormalised
  `owner_email` column, would keep it that way if the mapper is ever changed.
- **3** · Every call now also runs
  `select a1_0.user_id, a1_0.id, a1_0.authority from authorities a1_0 where a1_0.user_id = ?` —
  [User.java](app/proprietary/src/main/java/stirling/software/proprietary/security/model/User.java)
  — because `User.authorities` is mapped `FetchType.EAGER`, so fetching the owner drags the owner's
  roles behind it. It is one extra round trip per call, nothing a caller sees changes, and it is
  the same secondary query found in case 7846 now appearing on a second path.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behaviour compared | ⚠️ 2 changed, 0 new, 0 removed of 51 | both are the stage 5 traces of the changed lookup. The 49 baseline traces are identical on the two revisions |
| Behaviour changed in code the pull request did not touch | ✅ none | every changed node is the new query and the queries it causes |
| Places that should have the check but do not | ✅ not applicable | no security or licence decision is on this path. The share token itself is the credential and it is matched by the query |
| Tests and recordings for the new behaviour | ✅ after stage 5 · ❌ before it | the pull request's own test seeds a single signer, and no project test loads an invitation from a database |
| Database queries | ⚠️ 2 new, 1 removed | the participant lookup becomes a four-table fetch join, see #2, and the authorities query is new, see #3 |
| HTTP responses | ✅ not applicable | no recorded request reaches these pages over HTTP on either revision. The failure is reproduced at the finder and mapper, which is where it lives |
| Intended changes confirmed by a recording | ✅ | the session and the other signers are readable after the finder returns on head, and are not on base |
| Existing defect on the base revision | reported, scored as #1 | the base failure is the defect the change fixes, and it is live on main, so it is reported as the finding rather than counted against the change |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature list

1. **Load the session with the invitation** in `WorkflowParticipantRepository.findByShareTokenWithSession`.
2. **Load the session owner and the other signers** in the same query.
3. **Point four participant pages at the new lookup** instead of the plain one.
4. **Hold the session across `save()`** in the two pages that save, because `save()` returns a
   fresh object whose session is not loaded.

### Coverage matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| Session readable after the lookup returns, two signers | `WorkflowParticipantSessionGraphDbTest#aParticipantTokenOnATwoSignerSessionMapsTheSessionOutsideATransaction` | ✅ added at stage 5, fails on base, and it is the drift |
| Session readable after the lookup returns, one signer | `WorkflowParticipantSessionGraphDbTest#aParticipantTokenOnASingleSignerSessionMapsTheSessionOutsideATransaction` | ✅ added at stage 5, fails on base |
| Two signers do not duplicate the invitation row | the same two recordings, seeded with two signers | ✅ |
| Owner credentials pulled into the page | the same two recordings | ⚠️ visible only in the recordings, see #2 |
| **The four pages end to end over HTTP, including the two that save** | **no test, on either revision** | ❌ **uncovered** — driving the controllers needs the full application context and a signing licence, so the gap is recorded rather than closed |

### Suggested labels

- **`sql`** — [WorkflowParticipantRepository.java](app/proprietary/src/main/java/stirling/software/proprietary/workflow/repository/WorkflowParticipantRepository.java) `findByShareTokenWithSession` — the finding is the shape of this query, and labelling the finders makes a widened select visible in a comparison instead of a wall of columns.

### Behavioural drift

The intended drift is the two stage 5 recordings: one select against `workflow_participants`
becomes a fetch join across the session, the owner and the other invitations, and the mapper that
threw on base completes on head. The subsystems around it held still: the 49 baseline recordings
are identical on the two revisions, with no new or removed SQL and no HTTP difference. Three
baseline recordings do enter `WorkflowParticipantController`, but all three drive
`validateCertificate` with a mocked repository, which is why the baseline was silent.

</details>

## Setup notes

Recording is the AppMap Java agent attached to the Gradle test task, in an ordinary clone rather
than a linked worktree, because the agent collects no git metadata inside one. The two added tests
run against PostgreSQL 16 in a container through Testcontainers, which is the engine the failure
was reported on and which works with Podman as well as Docker, and they skip themselves when no
container runtime is present. The 49 baseline tests are the project's own and run on its default
H2.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
