# Stirling-PDF: whose files a processing folder is allowed to read

<!-- cover:start -->
## At a glance

Stirling-PDF can process every file that lands in a storage folder. On BASE, a processing source only had to name a folder that existed, so a user could point their automation at somebody else's folder and the background sweep would read that person's files. PR 8031 scopes every read to the folder's owner. **Security, access control, SQL.** Control case: the defect is on BASE and HEAD fixes it.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `02337baa9d`): the sweep lists the files by folder id alone and claims somebody else's files. The test fails.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `a8c6a902a7`): the folder is looked up by id *and* owner; it is not B's, so the run is refused and no work is picked up.

![sequence-head](diagrams/sequence-head.png)

## Reproduce it

```sh
./reproduce.sh            # rebuild both commits and compare the committed recordings
RECORD=1 ./reproduce.sh   # also re-run the tests and re-record
```

Full requirements and steps: [Reproduce the review](#reproduce-the-review).

---
<!-- cover:end -->

track          control, defect on BASE fixed by HEAD; blind review of a feature PR, the finding is what the PR fixes
    upstream       Stirling-Tools/Stirling-PDF
    what it is     PDF toolbox with a web editor, an admin portal, licence tiers, app storage
                   (folders of uploaded files per account), and "processing folders" that watch a
                   folder and run a pipeline over whatever appears in it
    stack          Java 25, Spring Boot 4.0, Spring Security 7 with JWT and API keys, JPA with H2 by
                   default (Postgres optional), Gradle 9 multi-project (app/common, app/core,
                   app/proprietary, app/saas)
    BASE           02337baa9d   the merge base of the pull request with main
    HEAD           a8c6a902a7   the tip of the pull request branch
    state          merged as 1066f35e3
    pull request   8031 "Tighten processing folder input handling"
    known bug      none reported against the change itself

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

Fourteen files, 736 lines added and 66 removed, all in the self-hosted paid subproject. The review
is in [REVIEW.md](REVIEW.md).

## What the application does

An account can upload files into storage folders that belong to it. A processing folder is a saved
pipeline whose input is one of those storage folders: the server lists what is in the folder, and a
background sweep picks up each file, runs the pipeline over it, and records in a ledger that it has
been done so it is not done twice.

The pipeline is saved as a policy with an owner, and the folder it reads is saved as a source, also
with an owner. The sweep runs later, on a background thread, with nobody signed in.

## What the change does

Before it, the folder named by a source only had to *exist*. Saving the source checked existence,
the file listing read every file in that folder, and the background sweep did the same. After it,
every one of those reads is scoped to an owner: the folder must belong to the person saving the
source, the policy owner must match the source owner when the sweep resolves work, file discovery
is scoped to the owner, and ownership is rechecked before a file's bytes are hashed or read.

The description states the position plainly: "Previously, the input reader validated folder
existence without enforcing ownership."

## Stage 1: what was known

The pull request number, its title, the branch tip and the merge base. The diff was read at
stage 4.

## Stage 2: the baseline, on BASE

The instrumentation and manifest built for the earlier self-hosted cases, applied unchanged. Four
manifest entries named a test class that does not exist on this revision and were removed, leaving
49 recordings of `app/proprietary`, all from the project's own existing tests, recorded, checked,
and blessed. No test was written at this stage.

## Stage 3: the change applied

The same instrumentation and the same manifest on the branch tip.

## Stage 4: the drift and the coverage, before adding anything

The comparison is completely silent: no recording changed, none appeared, none disappeared, no
query appeared or disappeared, no interface changed, no finding.

Silence here does not mean "no behaviour changed". Searching the 49 recordings for the classes the
diff touches (the processing folder controller, the storage folder input source, the policy
runner) finds none of them. Not one baseline recording reaches the changed code, so the baseline
has nothing to say, and saying so is the result of stage 4.

Behaviours the change touches that no recording covered:

1. Whether saving a source that names somebody else's storage folder is accepted.
2. Whose files the processing folder's file listing shows.
3. Whose files the background sweep picks up as work to run the pipeline over.

## Stage 5: going deep on those behaviours, on both branches

One class, four tests, against a real Postgres 16 in a container through Testcontainers rather than
the in-memory database the project defaults to. A real database is the point: the question is
whether the query that runs in production is scoped to the caller, and a mocked repository answers
whatever the test told it to answer, so it cannot be asked that question at all.

The fixture is two accounts in one team, Adam and Bea, each owning a storage folder, with two files
in Bea's folder and one in Adam's. Adam is signed in. Adam's processing folder names Bea's folder.
Three tests ask whether that is refused. The fourth is the control, Adam's own folder, which must
keep working.

The same four tests run on both revisions, unchanged. On BASE three of them fail, which is the
finding. Nothing in the application was modified to make them pass.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged nothing**, and the coverage question at stage 4 said why.
  None of the 49 recordings reaches any of the changed classes. Everything below came from the
  stage 5 tests.
- **The change fixes a real authorization defect, and the recordings show it fixed.** On BASE a
  processing folder pointed at another account's storage folder is accepted when saved, lists
  that account's file names, and has that account's files claimed as work by the background
  sweep. On HEAD each of those calls is refused before any file query runs.
- **The fix is visible as a query replacement**, not as an added check. Each unscoped query
  becomes an owner-scoped one of the same shape, so the refusal paths are cheaper than the base
  paths.
- **What was ruled out.** No new outbound call, no transaction-boundary change, no interface
  change, and no net new query on the successful path. The control, the caller's own folder,
  behaves identically on both revisions.
- **The outcome is `finding`, medium severity.** Medium because reading and processing another
  account's files is serious, while exploiting it needs an account on the instance and knowledge
  of the target folder's UUID, and the fix is already on main.

What upstream should be told: the fix holds at all three steps, and the S3, webhook and network sources were widened to carry an owner without being tightened, which is argued in comments rather than pinned by a test.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first
    files/base/        every file the setup added on top of BASE: the root and subproject build
                       files, the appmap.yml, the gold trace manifest, the 53 sanitized baselines,
                       and the stage 5 test class
    files/head/        the same on top of HEAD, with everything re-recorded there
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison

Nothing here is sent to the upstream project.

## Reproduce the review

Needs git, Node, the AppMap CLI at `~/.appmap/bin/appmap` (3.201 or newer) or `appmap` on PATH, and
the skills from getappmap/skills, which the script clones next to this folder if they are absent.
Stage 5 needs a container runtime for Postgres. Podman works through the same socket as Docker, and
the test class skips itself when neither is present. No credentials are involved.

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare
