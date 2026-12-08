# Stirling-PDF: the SMTP timeouts are bounded

<!-- cover:start -->
## At a glance

PR 7879 puts a time limit on talking to the mail server, so a mail relay that accepts a connection and then goes silent can no longer hold a server thread forever. The change works. Recording the mail setup for the first time also showed a separate, older problem: in the default setup (no trusted mail host named) the mail client accepts any certificate, so whoever can sit between Stirling-PDF and its mail relay receives the mail password and the messages. **Security, cryptography, other I/O.** Novel, medium, on main before and after the PR.

![What goes wrong](diagrams/issue-flow.svg)

## What the recordings show

Every call, query and exception below is from the AppMap recordings committed in this folder. The boxes quote the source line behind each step. Drawn with the `appmap-diagram` skill from getappmap/skills; the notes behind them are in [`diagrams/`](diagrams/), so they can be drawn again.

**Before** (BASE `1b0941c4f4`): a relay accepts the connection and goes silent. `send` waits with no time limit and the test gives up on it.

![sequence-base](diagrams/sequence-base.png)

**After** (HEAD `23727f6520`): the send times out and fails with `MailSendException`, so the thread is freed.

![sequence-head](diagrams/sequence-head.png)

## Reproduce it

```sh
./reproduce.sh            # rebuild both commits and compare the committed recordings
RECORD=1 ./reproduce.sh   # also re-run the tests and re-record
```

Full requirements and steps: [Reproduce the review](#reproduce-the-review).

---
<!-- cover:end -->

track          novel, latent on BASE and unchanged by HEAD (mail client trusts any certificate); blind review of a feature PR
    upstream       Stirling-Tools/Stirling-PDF
    what it is     PDF toolbox with a web editor, an admin portal, licence tiers, and signing workflows
    stack          Java 25, Spring Boot 4.0, Spring Security 7 with JWT and API keys, JPA with H2 by default
                   (Postgres optional), Gradle 9 multi-project (app/common, app/core, app/proprietary, app/saas)
    BASE           1b0941c4f4   the merge base of the pull request with main
    HEAD           23727f6520   the tip of the pull request branch
    state          merged; the settings are on main at 9c70b33f
    pull request   7879 "fix(mail): bound the SMTP timeouts so a wedged relay cannot park a thread"
    known bug      none reported against the change itself

Provenance: this case was produced in the goldtrace-foresight trials (16 to 20 Sep 2026) and copied
here unchanged. Unlike the fineract and Stirling 7806 cases, it has not been rerun on a clean machine
and has no control run without the AppMap agent attached. The reproduce script is the one that was
used at the time; treat its expected output as recorded, not re-verified.

Three files, 39 lines added, and nothing in the diff that a reader could disagree with. The
interesting part of this case is not whether the change is right, it is that the review found the
reason given for it does not match how the application sends mail, and found a second defect on
the same configuration that the change does not touch. The review is in [REVIEW.md](REVIEW.md).

## What the application does

`MailConfig` builds the `JavaMailSender` from the deployment's own mail settings: host, port,
credentials if any, STARTTLS, SSL and trust. `EmailService` uses that sender for invites, password
notifications and database backup notifications. Every send method on it is annotated `@Async`, and
the application runs with virtual threads enabled.

## What the change does

It sets JavaMail's three socket timeouts in `application.properties` (10 seconds to connect, 30 to
read, 30 to write) and makes `MailConfig` bind Spring's `spring.mail` properties and copy
everything under `spring.mail.properties` onto the sender, before applying the settings the
application owns. Without it all three timeouts are infinite, which is JavaMail's default.

## Stage 1: what was known

The pull request number, its title, the branch tip and the merge base. The diff was read at stage 4.

## Stage 2: the baseline, on BASE

The instrumentation and the manifest built for case
[stirling-pdf-signing-session-owner-fetch](../stirling-pdf-signing-session-owner-fetch/), applied
unchanged: `stirling.software` recorded in full, the project's own request filters, licence aspects
and Spring Security's authorization filter and method interceptor labelled, and narrow boundaries
for the transaction interceptor, the Spring Data repository methods and the outbound HTTP client.
The same 49 existing tests, recorded twice and stable, then blessed. No test written at this stage.

## Stage 3: the change applied

The same instrumentation and the same 49 entries on the branch tip.

## Stage 4: the drift and the coverage, before adding anything

The comparison of the 49 head recordings against the 49 baselines: 0 changed, 0 new, 0 removed, no
SQL added or removed, no API difference.

Then the coverage question, which is what makes that silence readable. No baseline recording runs
`MailConfig`, `EmailService`, `JavaMailSenderImpl` or Spring's `MailProperties`. Not "the change
had no effect": nothing looked.

Behaviours the change touches that no recording covered on either revision:

1. What properties the mail sender actually ends up with.
2. What a send does when the server accepts the connection and then answers nothing.
3. Whether the settings the application owns still win over settings from the environment.
4. Which thread pays for a send that never completes.

## Stage 5: going deep on those behaviours, on both branches

One class, four tests, `MailConfigSmtpTimeoutTest`, building the real Spring configuration with
`ApplicationContextRunner` against a local socket that accepts connections and then stays silent,
which is what a wedged relay looks like from the client side. No container and no network: the
subject is a socket, not a database.

| Test | BASE | HEAD |
| --- | --- | --- |
| the three timeouts reach the sender | fails, none of the three is set | passes |
| a send to a silent relay gives up | fails, still waiting at the test's 20-second limit | passes, gives up after 2.1 seconds with a socket timeout |
| the application's own settings beat the environment | passes | passes |
| a notification send returns to its caller at once | passes, 0.07 seconds | passes |

The last of those exists because of the fourth behaviour above, and it is the one that changed the
conclusion.

## Stage 6: what was found, and by which stage

- **The stage 2 baseline alone flagged nothing**, and the coverage question at stage 4 said why:
  the mail configuration is not in the baseline at all.
- **The stage 5 tests confirmed the defect the change fixes.** On the base revision the recording
  shows the send entered and never returning, with no matching return event in the trace. On the
  head revision it returns with a socket timeout. That is exactly the failure the change describes
  and it is real.
- **They also contradicted the reason given for it.** The description says the send happens on the
  request thread. It does not: sends go through `@Async` methods on virtual threads, and the test
  that calls the real asynchronous path returns to its caller in 0.07 seconds while the relay is
  still silent, on both revisions. The true cost of the missing timeouts is a parked virtual thread
  and an open socket per notification, and a notification that is silently never delivered, not a
  blocked request. The fix is still the right fix. The risk a reviewer would look for is in a
  different place.
- **And a separate defect on the same code, on main now.** When no trust host is configured,
  `MailConfig` sets `mail.smtp.ssl.trust=*` and leaves the server identity check unset, so STARTTLS
  will accept any certificate. The focused recordings show those properties on both revisions. Not
  introduced here, not touched here, and worth its own report. Medium severity, because anyone
  able to intercept the connection reads the mail credentials and the message.
- **What was ruled out.** That copying `spring.mail.properties` could let the environment override
  authentication or certificate trust. It cannot: the explicit assignments run after the copy, and
  the test proves it with a recording.
- **The result.** A finding, low severity, because the unbounded send costs a parked virtual
  thread and an undelivered notification rather than a blocked request. Alongside it a
  pre-existing finding of medium severity on the same configuration.

What upstream should be told: the timeouts are right and the stated cause is not, since sends are asynchronous on virtual threads, and the same configuration defaults the mail trust host to everything with no server identity check, which is worth fixing separately.

## Size, coverage, and what it cost

Same subject as the previous cases: `app/proprietary`, 679 Java source files, about 78,000 lines of
main code, 291 test files, about 64,000 lines, 2,816 test methods.

- **Tests written to build the baseline: none.** The baseline is the project's own tests.
- **Traces in the baseline: 49 coming in**, the same set built once in case 7846 and reused since,
  and none of them touches mail. The two tests kept from case 7867 live on that case's branches and
  are not carried into this checkout, so the counts here are against the original 49.
- **Behavioural coverage, estimated: a quarter to a third of the subproject.** This case is a clean
  example of what falls in the other two thirds: an entire outbound protocol, configured in one
  class, with no existing test that builds it.
- **Tests added for this pull request: four**, in one class. Three would have been enough to
  answer "did the change work". The fourth is the one that checked the claim in the description,
  and it is the one that found the description wrong.
- **Tests worth keeping: all four.** They are ordinary JUnit tests, they need no infrastructure,
  and the whole class runs in about four seconds on the head revision.
- **Traces worth keeping: four**, about 33 KB. The baseline grows from 49 to 53 here, and would be
  55 for the subproject once the two from case 7867 are folded in as well.

## Where the tests live and what they run against

- All four are JUnit tests in the repository and run under the project's own Gradle build on both
  branches.
- They run against a plain `ServerSocket` on localhost, so no container runtime and no network
  access is needed. Two of them fail on the base revision by design: that failure is the behaviour
  under review, recorded.
- No remote service is mocked. The silent socket is not a mock of a mail provider, it is the
  failure mode the timeouts exist for.

## What is in this folder

    REVIEW.md          the AppMap behavioral review, findings first
    files/base/        every file the setup added on top of BASE: the root and subproject build
                       files, appmap.yml, the gold trace manifest, the 53 sanitized baselines,
                       the stage 5 test class, .gitignore, .gitattributes
    files/head/        the same on top of HEAD, with everything re-recorded there
    reproduce.sh       rebuilds both branches in ./repo and runs the comparison

Nothing here is sent to the upstream project.

## Reproduce the review

Needs git, Node, the AppMap CLI at `~/.appmap/bin/appmap` (3.201 or newer) or `appmap` on PATH, and
the skills from getappmap/skills, which the script clones next to this folder if they are absent.

    ./reproduce.sh              rebuild the branches and compare the committed gold traces
    RECORD=1 ./reproduce.sh     also re-record every gold trace on both branches, bless, compare

Re-recording needs a JDK 17 or newer to launch Gradle and network access for the build. No
container runtime is needed: this case's own tests use a local socket. If Maven Central rate limits
the machine, point Gradle at a mirror first.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
