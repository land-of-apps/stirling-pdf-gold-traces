# Stirling-PDF: the session graph is fetched for participant-facing signing endpoints

<!-- cover:start -->
## At a glance

People asked to sign a document open it through a link with a share token. On BASE, the endpoints behind that link loaded the participant but not its signing session, then tried to read the session after the database session had closed, and failed with a LazyInitializationException. PR 7867 loads the participant, session, owner and other participants in one query. **Resiliency, SQL, web requests.** Control case: the defect is on BASE and HEAD fixes it.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `02b7b17f9f`): the participant is loaded without its session; building the response then fails with `LazyInitializationException`.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `47d3a95220`): `findByShareTokenWithSession` brings the session back in the same query, so the response is built without error.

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
    what it is     PDF toolbox with a web editor, an admin portal, licence tiers, and signing workflows
    stack          Java 25, Spring Boot 4.0, Spring Security 7 with JWT and API keys, JPA with H2 by default
                   (Postgres optional), Gradle 9 multi-project (app/common, app/core, app/proprietary, app/saas)
    BASE           02b7b17f9f   the merge base of the pull request with main
    HEAD           47d3a95220   the tip of the pull request branch
    state          open on 17 Sep 2026, main at 9c70b33f
    pull request   7867 "Load the session graph for participant-facing signing endpoints"
    known bug      none reported against the change itself

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

This is the first case run against an open pull request rather than a merged one. The protocol in
[../PROTOCOL.md](../../PROTOCOL.md) is unchanged except for the two ends of the comparison: with no
merge commit to review, BASE is the pull request's merge base with main and HEAD is the branch tip.
The review is in [REVIEW.md](REVIEW.md).

## What the application does

A signing workflow has an owner, a document, and participants. Each participant is given a share
token and uses it, unauthenticated, against four endpoints on `WorkflowParticipantController`: view
the session, submit a signature, decline, and download. Each of those loads the participant row by
token and then reads the workflow session behind it. The controller carries no transaction and the
application sets `spring.jpa.open-in-view=false`, so the persistence context is gone by the time
the response is mapped.

## What the change does

It adds `findByShareTokenWithSession` to `WorkflowParticipantRepository`, a query that brings the
participant, its session, the session owner and the session's other participants back in one
statement, and points those four endpoints at it. In the two endpoints that save the participant,
it also keeps the session in a local variable across the save, because `save()` returns a fresh
instance whose session is not loaded.

## Stage 1: what was known

The pull request number, its title, the branch tip and the merge base. The diff was read at stage 4.

## Stage 2: the baseline, on BASE

The instrumentation and the manifest are the ones built for case
[stirling-pdf-signing-session-owner-fetch](../stirling-pdf-signing-session-owner-fetch/), applied
unchanged to this pull request's merge base: `stirling.software` recorded in full, the project's
own request filters, licence aspects and Spring Security's authorization filter and method
interceptor labelled, and three narrow boundaries, the transaction interceptor, the Spring Data
repository methods and the outbound HTTP client. The same 49 existing tests were recorded and
blessed. No test was written at this stage.

## Stage 3: the change applied

The same instrumentation and the same 49 entries on the branch tip, all stable across two
recordings.

## Stage 4: the drift and the coverage, before adding anything

The comparison of the 49 head recordings against the 49 baselines: 0 changed, 0 new, 0 removed, no
SQL added or removed, no API difference.

That is a statement about the baseline. Three baseline recordings do enter the changed controller,
`WorkflowParticipantValidateCertificateTest` twice and `CertificateValidationIntegrationTest` once,
but all three drive `validateCertificate` with a mocked repository: zero SQL events, and no
repository call in the tree at all. No baseline recording reaches a participant finder, the
mapper outside a transaction, or the database. The changed code was not reached.

Behaviours the change touches that no recording covered on either revision:

1. Loading a participant by share token against a database.
2. Mapping the session of that participant after the loading transaction has ended, which is what
   every one of the four endpoints does.
3. Doing that on a session with more than one participant, which is the normal shape of a signing
   workflow and the shape the pull request's own test does not use.

## Stage 5: going deep on those behaviours, on both branches

One class, two tests, `WorkflowParticipantSessionGraphDbTest`, a `@DataJpaTest` against PostgreSQL
16 in a container through Testcontainers, skipped when no container runtime is present. The class
opts out of the test-managed transaction and calls the finder that the endpoints call on that
revision, then maps the session with `WorkflowMapper.toResponse` exactly as `getSessionByToken`
does. One test seeds a session with two signers, the other with one.

- On BASE both fail with
  `org.hibernate.LazyInitializationException: Could not initialize proxy [WorkflowSession#1] - no session`.
- On HEAD both pass.

Postgres rather than H2 because the workflow entities map `jsonb` columns. The pull request's own
test works around that by declaring a JSONB domain in an H2 URL.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged nothing**, and the coverage question at stage 4 said why
  before any test existed.
- **The stage 5 tests found a live defect on main.** The failure on BASE is not a historical
  curiosity: main at `9c70b33f` still calls the plain `findByShareToken` at all six call sites, so
  the participant "view session by token" endpoint fails for every caller today. This pull request
  is the fix, and it is still open.
- **They also showed what the new query carries.** It joins the `users` row of the workflow owner,
  including the password hash, the API key and the single sign-on identifiers, and every peer
  participant's share token, onto a code path that is reached with a share token rather than with
  an authenticated account. Nothing is disclosed, because the mapper reads only the owner's id and
  username and deliberately strips peer tokens under advisory GHSA-qgg6-mxw4-xg62. What changed is
  that the material is now in memory where it was not before.
- **And one repeat of a previous finding.** Every call issues a second query for the owner's
  authorities, because `User.authorities` is eager. That is the same mapping found in case 7846,
  now on a second path.
- **What was ruled out.** A fetch join of a collection can make a single-result finder throw when
  the collection has more than one element. The two-signer recording shows one select and one
  participant returned, so it does not.
- **The result.** A finding, high severity, because the defect the change fixes is in the shipped
  codebase now and the participant view-session endpoint fails for every caller until the change
  merges.

What upstream should be told: the fetch join also pulls the workflow owner's whole row, credentials included, and a second query for the owner's roles, so a projection of the username would keep a link-only page clear of both.

## Size, coverage, and what it cost

Same subject as the previous case: `app/proprietary`, 679 Java source files, about 78,000 lines of
main code, 291 test files, about 64,000 lines, 2,816 test methods.

- **Tests written to build the baseline: none.** The baseline is the project's own tests.
- **Traces in the baseline: 49**, unchanged from the previous case and reused here without
  modification, which is the point of a baseline: it is built once and paid for once.
- **Behavioural coverage, estimated: a quarter to a third of the subproject**, and most of its
  entry points. This case sharpens the estimate in one way worth recording: coverage counted by
  classes reached overstates it, because three recordings enter the changed controller while none
  of them reaches anything the controller talks to. A mocked recording covers a class, not a
  behaviour.
- **Tests added for this pull request: two**, in one class, plus the choice to seed two
  participants rather than one.
- **Tests worth keeping: both.** One guards the fetch on the normal multi-signer shape, the other
  on the single-signer shape. They are ordinary JUnit tests.
- **Traces worth keeping: two**, about 30 KB. The baseline grows from 49 to 51 for this subproject.

## Where the tests live and what they run against

- Both tests are JUnit tests in the repository and run under the project's own Gradle build on both
  branches.
- They run against PostgreSQL 16 in a container through Testcontainers, and skip themselves when no
  container runtime is present. A Podman socket works as well as Docker.
- No remote service is involved on this path, so nothing is mocked.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first
    files/base/        every file the setup added on top of BASE: the root and subproject build
                       files, appmap.yml, the gold trace manifest, the 51 sanitized baselines,
                       the stage 5 test class, .gitignore, .gitattributes
    files/head/        the same on top of HEAD, with everything re-recorded there
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison

Nothing here is sent to the upstream project.

## Reproduce the review

Needs git, Node, the AppMap CLI at `~/.appmap/bin/appmap` (3.201 or newer) or `appmap` on PATH, and
the skills from getappmap/skills, which the script clones next to this folder if they are absent.

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare

Re-recording needs a JDK 17 or newer to launch Gradle, a container runtime for the two Postgres
tests, and network access. If Maven Central rate limits the machine, point Gradle at a mirror
first.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
