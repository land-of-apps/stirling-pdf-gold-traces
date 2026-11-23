# AppMap Behavioral Review: the signing session owner is fetched with the session

**Revisions:** `appmap-head` (3ab5f55c1e) vs `appmap-base` (bcb2b45022) · **Date:** 2026-09-17 ·
**Commit:** `3ab5f55c1e` Fetch the session owner when loading a signing session for finalisation (PR 7846)

> ⚠️ **How this review works.** Fifty-one of the project's JUnit tests were recorded on both
> revisions with the AppMap Java agent. A recording is the tree of calls a test made, the security
> filters and gates it passed through, and the SQL it ran. Forty-nine come from the project's own
> suite and make up the baseline. Two were added at stage 5 of the protocol, after the first
> comparison showed that nothing in the baseline runs the code this change touches. Timing and data
> values are excluded from the comparison, so every difference below is a real difference in what
> ran. Two caveats, stated once. The two added tests run against Postgres 16 in a container, which
> is the engine the failure was reported on, and the rest of the baseline runs on H2. The added
> tests assert the head revision's behaviour, so the owner test fails on the base revision by
> design and its recording is the old behaviour.

## What the change does

A signing workflow is finalised by loading the session, applying the wet signatures, and appending
a summary page that names the person who owns the session. The session is loaded by one repository
query. Before this change that query fetched the participants but left the owner lazy, and the
document is built after the loading transaction has ended, with open session in view disabled, so
reading the owner's name threw and finalisation answered HTTP 500 whenever the summary page was
switched on. The change adds the owner to the same query, so the name is already in memory when
the summary page is written. One line of JPQL, no other file in the pull request.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 0 | none |
| 🟢 Low | 1 · loading a session now also loads the owner's authorities in a second query, and pulls the owner's credential columns into memory (#1) | none before merge |

Not merge blocking. The change does what it says, and the recordings confirm it on a real database.
They also show one effect the description does not mention, recorded below as a low finding.

## Findings

### 🟢 Low

- **1** · On the head revision every call to `findBySessionIdWithParticipants` issues a second
  query, `select a1_0.user_id, a1_0.id, a1_0.authority from authorities a1_0 where a1_0.user_id = ?`,
  which does not exist on the base revision. It comes from `User.authorities`, which is
  `FetchType.EAGER` in
  `app/proprietary/src/main/java/stirling/software/proprietary/security/model/User.java`, so joining
  the owner in drags the owner's roles in behind it. The same join also selects the owner's whole
  row, including `password` and `api_key`, into the session object, where only `username` is read
  by `SigningFinalizationService.appendSignatureSummaryPage`. The cost is one extra round trip per
  session load and a credential-bearing row held in memory for the length of finalisation. Neither
  is a defect and neither is large at one session per request, but both are new, and neither is in
  the description. Two narrower fixes exist if that matters: the sessions table already carries a
  denormalised `owner_email` column, and a projection of the owner's username would avoid the
  entity altogether.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behaviour compared | ⚠️ 2 changed, 0 new, 0 removed of 51 | both are the stage 5 traces of the changed query. The 49 baseline traces are unchanged |
| Behaviour changed in code the pull request did not touch | ✅ none | every changed node is the repository query itself and the queries it causes |
| Places that should have the check but do not | ✅ not applicable | no security or licence decision is on this path |
| Tests and recordings for the new behaviour | ✅ after stage 5 · ❌ before it | the pull request ships no test, and the project had none that loads a workflow session from a database |
| Database queries | ⚠️ 2 new, 1 removed | the session query gains `left join users o1_0 on o1_0.user_id = ws1_0.owner_id` and the owner's columns. The authorities query is new, see #1 |
| HTTP responses | ✅ not applicable | no recorded request reaches finalisation over HTTP on either revision |
| Intended changes confirmed by a recording | ✅ | the owner is readable after the query returns on head. On base the same test throws `org.hibernate.LazyInitializationException: Could not initialize proxy [User#1] - no session` |
| Existing defect on the base revision | reported, not scored | the base failure above is the defect the change fixes. It is not counted against the change |

<details>
<summary><b>Review detail</b>: features, coverage, drift</summary>

### Feature list

1. **Fetch the owner with the session** in `WorkflowSessionRepository.findBySessionIdWithParticipants`.
2. **Keep fetching the participants** in the same query, unchanged.
3. **Keep the method's contract**, an `Optional<WorkflowSession>` by session id, unchanged.

### Coverage matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| Owner fetched with the session | `WorkflowSessionFinalisationFetchDbTest#theSessionCanStillNameItsOwnerAfterTheQueryReturns` | ✅ added at stage 5, fails on base, and it is the drift |
| Participants still fetched | `WorkflowSessionFinalisationFetchDbTest#theSessionCanStillListItsParticipantsAfterTheQueryReturns` | ✅ added at stage 5, passes on both, and it is the regression guard |
| Owner's authorities loaded as a side effect | the same two recordings | ⚠️ visible only in the recordings, see finding #1 |
| Finalisation end to end, from the HTTP request to the finished document | nothing, on either revision | ❌ out of reach. Finalisation needs a real PDF, wet signature images and a storage backend |

### Drift, as the recordings show it

The session query on the base revision:

    select ws1_0.id, ..., ws1_0.owner_id, ws1_0.owner_email, p1_0....
      from workflow_sessions ws1_0
      left join workflow_participants p1_0 on ws1_0.id = p1_0.workflow_session_id
      where ws1_0.session_id = ?

and on the head revision:

    select ws1_0.id, ..., ws1_0.owner_id, o1_0.user_id, o1_0.api_key, o1_0.authenticationtype,
           o1_0.created_at, o1_0.email, o1_0.enabled, ..., o1_0.password, o1_0.role_name, ...,
           o1_0.username, ws1_0.owner_email, p1_0....
      from workflow_sessions ws1_0
      left join workflow_participants p1_0 on ws1_0.id = p1_0.workflow_session_id
      left join users o1_0 on o1_0.user_id = ws1_0.owner_id
      where ws1_0.session_id = ?

followed, on the head revision only, by

    select a1_0.user_id, a1_0.id, a1_0.authority from authorities a1_0 where a1_0.user_id = ?

Everything else in both traces is identical: the same test call, the same
`TransactionInterceptor.invoke` boundary, the same repository method, the same insert statements
in the setup.

</details>

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
