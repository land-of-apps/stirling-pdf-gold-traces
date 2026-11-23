# AppMap Behavioral Review: the SMTP timeouts are bounded

**Revisions:** `appmap-head` (23727f6520) vs `appmap-base` (1b0941c4f4) · **Date:** 2026-09-17 ·
**Commit:** `23727f6520` Bound the SMTP connect, read and write timeouts (PR 7879, merged, and the settings are on main at `9c70b33f`)

> ⚠️ **How this review works.** Fifty-three of the project's JUnit tests were recorded on both
> revisions with the AppMap Java agent. A recording is the tree of calls a test made, the settings
> the Spring context built, and the SQL it ran. Forty-nine come from the project's own suite and
> make up the baseline. Four were added at stage 5 of the protocol, after the first comparison
> showed that no baseline recording touches the mail configuration or the mail service at all.
> Timing and data values are excluded from the comparison, so every difference below is a real
> difference in what ran, with one deliberate exception noted in finding #1, where the elapsed
> time of a send is the behaviour under test. One caveat, stated once. The four added tests talk
> to a socket in the test process that accepts a connection and then stays silent, which is what a
> wedged mail relay looks like to a client.

## What the change does

The application sends mail for invitations and backup notices. JavaMail leaves its three socket
timeouts infinite unless something sets them, and nothing did, so a send to a relay that accepts
the connection and then stops answering waits forever. The change sets a ten second connect
timeout and thirty second read and write timeouts in `application.properties`, and makes
`MailConfig` bind `spring.mail` and copy everything under `spring.mail.properties` onto the sender
it builds, before it applies the application's own authentication, STARTTLS, SSL and trust
settings.

## Summary

| Severity | Findings | Action required |
| --- | --- | --- |
| 🔴 High | 0 | none |
| 🟡 Medium | 1 · with STARTTLS on and no trust host configured, which is the default, the client accepts any certificate from anything answering on the mail port (#1) | fix separately, it is on main today and this change does not touch it |
| 🟢 Low | 2 · the reason given for the change is not how this application sends mail (#2), and any JavaMail setting can now be set from the environment (#3) | none before merge |

Not merge blocking. The change does what it claims and fixes a real unbounded wait. The medium
finding is a separate defect on the same code, found because these were the first recordings of
the mail configuration.

## Findings

### 1 · 🟡 MEDIUM — the mail client will trust any server answering on the mail port

**File:** [app/core/src/main/java/stirling/software/SPDF/config/MailConfig.java](app/core/src/main/java/stirling/software/SPDF/config/MailConfig.java) ·
**Evidence:** focused trace
`MailConfigSmtpTimeoutTest#theApplicationsOwnSmtpSettingsStillWinOverTheEnvironment`, the same on both
revisions

**Background.** The mail sender is built by `MailConfig` from the deployment's settings. Two of
those settings decide who the server will talk to: a trust host, which says which mail servers'
certificates to accept, and a server identity check, which says whether the certificate has to
match the name that was dialled. STARTTLS is on by default, which upgrades the connection to an
encrypted one and is where those two settings are used.

```
MailConfig builds the sender
      |
      +-- trust host configured ---------> trust that host only        [safe]
      |
      +-- trust host not configured -----> mail.smtp.ssl.trust = *
                 |                          and no identity check set
                 v
          STARTTLS accepts any certificate from whatever answers
                 |
                 v
          the mail password and the message go to whoever intercepted   [the finding]
```

**What is right.** A deployment that names a trust host is unaffected, and the change under
review does not make any of this worse: the recording shows the same two settings on both
revisions.

**What is off.** In the default shape, no trust host configured, the recorded properties are
`mail.smtp.ssl.trust=*` with no `mail.smtp.ssl.checkserveridentity`. Anyone able to sit between
the application and its mail relay can present any certificate, and the application will hand over
the mail account password and the contents of the message. This is on main today. It is not
introduced by this change, and the review only found it because these focused tests were the
first recordings of this configuration.

**Fix.** Default the trust host to the configured mail host rather than to `*`, and set
`mail.smtp.ssl.checkserveridentity=true` unless a deployment has deliberately turned it off. The
regression test is a variant of the one added here, asserting the built properties:

```java
assertThat(props.getProperty("mail.smtp.ssl.trust")).isEqualTo("smtp.example.invalid");
assertThat(props.getProperty("mail.smtp.ssl.checkserveridentity")).isEqualTo("true");
```

### 🟢 Low

- **2** · The stated reason for the change is not what the application does —
  [EmailService.java](app/core/src/main/java/stirling/software/SPDF/service/EmailService.java) —
  the description says mail is sent from request threads with nothing asynchronous behind it, so a
  wedged relay holds the caller. On both revisions every send method is `@Async`, `AsyncConfig` is
  `@EnableAsync` and virtual threads are on, and the recording of
  `aNotificationSendLeavesTheCallingThreadImmediately` shows the caller returning in 0.07 seconds
  on the base revision with the relay still silent. What the missing timeouts actually cost is a
  parked virtual thread and an open socket per notification, and a notification that is never sent
  and whose failure is never logged because nothing ever throws. The fix is still right, and a
  reviewer reading the description alone would look for the risk in the wrong place.
- **3** · Copying `spring.mail.properties` onto the sender means any JavaMail setting the
  application does not explicitly overwrite can now be set from the environment, for example
  through `SPRING_MAIL_PROPERTIES_MAIL_SMTP_*` —
  [MailConfig.java](app/core/src/main/java/stirling/software/SPDF/config/MailConfig.java) — the
  settings the application owns still win, which the focused test confirms by setting
  `mail.smtp.auth` and `mail.smtp.ssl.trust` from the environment and recording `auth=false` and
  `trust=*` on the built sender, so the widening is bounded but it is new.

## Checks performed

| Check | Result | Note |
| --- | --- | --- |
| Recorded behaviour compared | ⚠️ 4 changed, 0 new, 0 removed of 53 | all four are the stage 5 traces. The 49 baseline traces are identical on the two revisions, with no new SQL and no API difference |
| Behaviour changed in code the pull request did not touch | ✅ none | the only differences are the three timeout settings and what they cause |
| Places that should have the check but do not | 🟡 → #1 | the certificate trust settings on this same path have no negative test on either revision |
| Tests and recordings for the new behaviour | ✅ after stage 5 · ❌ before it | the pull request ships no test, and no project test builds the mail sender or sends a message |
| Database queries | ✅ clean | nothing on this path touches the database on either revision |
| HTTP responses | ✅ not applicable | no recorded request reaches the invite or backup notification pages over HTTP on either revision |
| Intended changes confirmed by a recording | ✅ | on head the sender carries `connectiontimeout=10000`, `timeout=30000` and `writetimeout=30000`, and a send to the silent relay returns in 2.1 seconds with a `SocketTimeoutException`. On base none of the three settings is present and the send never returns, which the trace shows as a call event with no matching return |
| Existing defect on the base revision | reported, scored as #1 | the unbounded send is the defect this change fixes and is not counted against it. The certificate trust default is separate and untouched |

<details>
<summary><b>Review detail</b>: features, coverage, labels, drift</summary>

### Feature list

1. **Set three SMTP timeouts** in `application.properties`, connect ten seconds, read and write
   thirty.
2. **Bind `spring.mail`** in `MailConfig` so Spring's own mail settings are honoured.
3. **Copy `spring.mail.properties` onto the sender** before the application's own settings are
   applied, so the application still wins.

### Coverage matrix

| Feature | Covered by | Status |
| --- | --- | --- |
| The timeouts reach the sender | `MailConfigSmtpTimeoutTest#theSmtpTimeoutsInTheEnvironmentReachTheSender` | ✅ added at stage 5 |
| A silent relay no longer holds the sender | `MailConfigSmtpTimeoutTest#aRelayThatAcceptsAndThenGoesSilentDoesNotHoldTheSendingThread` | ✅ added at stage 5, and it is the drift |
| The application's own settings still win | `MailConfigSmtpTimeoutTest#theApplicationsOwnSmtpSettingsStillWinOverTheEnvironment` | ✅ added at stage 5 |
| Sends do not hold the caller | `MailConfigSmtpTimeoutTest#aNotificationSendLeavesTheCallingThreadImmediately` | ✅ added at stage 5, and it is what contradicts the description, see #2 |
| **Certificate trust and server identity** | **no test, on either revision** | ❌ **uncovered** → #1 |
| An invitation or backup notice end to end over HTTP | nothing, on either revision | — it needs the full application context and a licence |

### Suggested labels

- **`io.http`** — [MailConfig.java](app/core/src/main/java/stirling/software/SPDF/config/MailConfig.java) `mailSender` — this is the one outbound network client the application configures by hand, and its settings are exactly where both findings live.

### Behavioural drift

The intended drift is entirely in the four stage 5 recordings, and it is unusual in shape: the
same four application calls appear on both revisions, and the difference is that on head one of
them raises and returns where on base it never returns at all. The subsystems around it held
still. No SQL, HTTP, authorization, transaction, repository, cache, retry or scheduler difference
appears anywhere in the 49 baseline recordings between the two revisions.

</details>

## Setup notes

Recording is the AppMap Java agent attached to the Gradle test task, in an ordinary clone rather
than a linked worktree, because the agent collects no git metadata inside one. The four added
tests need no container: the relay is a plain server socket in the test process that accepts and
then stays silent, and each test builds the real Spring mail sender from properties. Because one
of them is about a send that never returns, the test carries its own twenty second limit so the
suite still finishes on the base revision.

Copyright 2026 Elizabeth Lawler. CC BY 4.0.
