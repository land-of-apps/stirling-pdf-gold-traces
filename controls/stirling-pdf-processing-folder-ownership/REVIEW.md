# AppMap Behavioral Review: whose files a processing folder is allowed to read

**Revisions:** `appmap-head` (a8c6a902a7) vs `appmap-base` (02337baa9d) · **Date:** 2026-09-17 ·
**Commit:** `a8c6a902a7` Scope processing folder sources to their owner (PR 8031, merged upstream as `1066f35e3`)

> ⚠️ **How this review works.** Fifty-three test runs were recorded on both revisions with the
> AppMap Java agent. A recording is the tree of calls a test made, the authorization decisions it
> reached, and the SQL it ran. Forty-nine come from the project's own suite and make up the
> baseline. Four were added at stage 5 of the protocol, after the first comparison came back
> completely silent because no baseline recording reaches any of the changed classes. Timing and
> data values are excluded from the comparison, so every difference below is a real difference in
> what ran. One caveat, stated once. Three of the four added tests are written to the head
> revision's behaviour, so they fail on base by design, and those base failures are the defect
> recorded rather than broken tests.

## What the change does

A processing folder is a place an account points Stirling at so that files arriving there are
picked up and run through a pipeline. The folder is named by its identifier. The change makes
every step that resolves such a folder check that the folder belongs to the account asking: when
the source is saved, when the folder's contents are listed, and when the background sweep decides
what work to do. It also rechecks ownership deeper in, in the resource that streams a file's
bytes and in the content hash the ledger uses.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 1 · on the base revision one account's processing folder reads and processes another account's files (#1) | none, this change is the fix and it is on main |
| 🟢 Low | 0 | none |

Safe to merge, and it repairs a real defect demonstrated end to end on a real database. Nothing
here argues against the change.

## Findings

### 1 · 🟡 MEDIUM — a processing folder pointed at somebody else's storage folder is accepted, listed and swept

**File:** [app/proprietary/src/main/java/stirling/software/proprietary/pipeline/source/FolderInputSource.java](app/proprietary/src/main/java/stirling/software/proprietary/pipeline/source/FolderInputSource.java) ·
**Evidence:** focused traces
`OtherPeoplesStorageFolderDbTest#savingASourceThatNamesSomebodyElsesFolderIsRefused`,
`#theFileListOfAProcessingFolderShowsNobodyElsesFiles` and
`#aRunOverSomebodyElsesStorageFolderPicksUpNoWork`, all three failing on base

**Background.** Three separate steps resolve a processing folder, and on the base revision each
of them asks only whether the folder exists.

```
Adam saves a source naming Bea's folder id
      |
      v
save        base: select count(*) from folders where folder_id = ?      -> accepted
            head: select ... where folder_id = ? and owner_id = ?       -> refused
      |
      v
list        base: select ... from stored_files where folder_id = ?      -> Bea's two file names
            head: throws before any file query runs
      |
      v
sweep       base: same unscoped query, both of Bea's files claimed as work
            head: ownership checked first, no ledger row touched, no work produced
```

**What is right.** The head revision replaces each unscoped query with an owner scoped one of the
same shape rather than adding a second check after the fact, so there is no net new query on the
successful path and the refusal paths are strictly cheaper than the base paths. Returning the
same error for a folder that does not exist as for one the caller may not see is also right: it
is what stops the endpoint confirming that somebody else's folder identifier exists.

**What is off.** On the base revision nothing refuses at any of the three steps. The exposure
needs an account on the instance and knowledge of the target folder's identifier, which is why
this is medium rather than high, and it is not limited to reading: the sweep claims the other
account's files as work, so a pipeline that writes its output back in place would have modified
them.

**Fix.** This change is the fix. The regression test is the one added here: two accounts, a
folder each, and the three steps asked whose files they will read.

```java
assertThatThrownBy(() -> source.save(adam, beasFolderId))
        .isInstanceOf(IllegalArgumentException.class);
```

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behaviour compared | ⚠️ 4 changed, 0 new, 0 removed of 53 | all four are the stage 5 traces. The 49 baseline traces show zero differences of any kind |
| Behaviour changed in code the pull request did not touch | ✅ none | every difference is inside the three resolution steps |
| Places that should have the check but do not | ⚠️ the other source types | the change adds an owner carrying overload to the source interface, and the S3, webhook and network sources implement it by delegating to their existing resolution, on the stated grounds that they use installation level permissions or shared connections. That reasoning is in comments rather than in a test, and no recording here exercises those sources, so it is inference rather than evidence |
| Tests and recordings for the new behaviour | ✅ after stage 5 · ❌ before it | the pull request's own database test pins the repository queries, and not the controller or the sweep |
| Database queries | ✅ improved | each unscoped query is replaced by an owner scoped one of the same shape, and the refusal paths stop before the file query |
| HTTP responses | ✅ clean | no interface visible to a client changed. The listing refusal is a `ResponseStatusException` and the save and sweep refusals are `IllegalArgumentException`, each correct for its layer |
| Intended changes confirmed by a recording | ✅ | the control recording shows Adam's own folder behaving identically on both revisions apart from the owner column, listing his one file and yielding one unit of work |
| Existing defect on the base revision | reported, scored as #1 | the base behaviour is the defect this change fixes, so it is reported rather than counted against the change |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature list

1. **Scope the save** of a folder source to the saving account.
2. **Scope the listing** of a processing folder's contents.
3. **Scope the background sweep's** resolution of what work exists.
4. **Recheck ownership** in the byte streaming resource and in the ledger's content hash.

### Coverage matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| Saving somebody else's folder is refused | `OtherPeoplesStorageFolderDbTest#savingASourceThatNamesSomebodyElsesFolderIsRefused` | ✅ added at stage 5, fails on base |
| The listing shows nobody else's files | `OtherPeoplesStorageFolderDbTest#theFileListOfAProcessingFolderShowsNobodyElsesFiles` | ✅ added at stage 5, fails on base |
| The sweep picks up no work from somebody else's folder | `OtherPeoplesStorageFolderDbTest#aRunOverSomebodyElsesStorageFolderPicksUpNoWork` | ✅ added at stage 5, fails on base |
| A person's own folder still works | `OtherPeoplesStorageFolderDbTest#aPersonsOwnStorageFolderIsStillReadable` | ✅ added at stage 5, the control |
| **The recheck inside byte streaming and the content hash** | **no recording, on either revision** | ❌ **uncovered** — the four tests prove the file never becomes work in the first place, which is the outer gate, and stop short of the inner ones |
| **The S3, webhook and network sources** | **no recording, on either revision** | ❌ **uncovered**, see the checks table |

### Suggested labels

- **`security.authorization`** — `FolderInputSource#resolve` and the sweep's resolver — the whole finding is one decision that was not being made, and labelling it is what turns "same call tree" into "a gate appeared".
- **`sql`** — the folder and stored file queries — the fix itself is one word added to a where clause, and it is visible in the comparison as a query replacement rather than something to be inferred from the diff.

### Behavioural drift

The intended drift is three unscoped queries becoming owner scoped, in the four stage 5
recordings. Around it: no new outbound call, no change in transaction boundaries, no interface
change visible to a client, and no net new query on the successful path.

The baseline alone was worth nothing here, which is worth stating precisely because it is the
common case. The forty-nine existing recordings showed no changed trace, no new or removed
query, no interface change and no finding, and a reader who stopped there would conclude the
change has no runtime effect. The reason the comparison is silent is that none of the forty-nine
reach any of the changed classes, and asking which recordings touch the changed code is what
separates "nothing changed" from "nothing looked".

### Size and what this cost

The subproject is 679 Java source files, about 78,000 lines of main code, and 291 test files with
2,816 test methods. No tests were written to build the baseline, since it is the project's own
tests, and it arrived at forty-nine traces after four manifest entries naming a class absent on
this revision were removed. Behavioural coverage is a quarter to a third by which classes and
boundaries the recordings reach, and for this change the honest figure is zero. Four tests were
added, three of which produced the evidence and one the control, and all four are worth keeping:
they are the only tests in the repository that put two accounts and two folders in a real
database and ask the processing folder paths whose files they will read. They cost about twenty
seconds together, most of it starting the database, and about 50 KB of traces, taking the
self-hosted baseline from forty-nine to fifty-three.

</details>

## Setup notes

Recording is the AppMap Java agent attached to the Gradle test task, in an ordinary clone rather
than a linked worktree, because the agent collects no git metadata inside one. All four added
tests are ordinary JUnit tests running under the project's own Gradle build from the same source
file on each branch, against PostgreSQL 16 started by Testcontainers, which works with Podman as
well as Docker and skips itself when neither is present. No credentials are involved. Nothing on
these paths calls a remote service, so nothing is mocked out to the network. The collaborators
stood in for, the storage provider that fetches bytes, the ledger, and the policy and source
stores, are not what is under test. The database, the queries and the ownership decision are
real.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
