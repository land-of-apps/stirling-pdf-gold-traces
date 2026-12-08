# stirling-pdf gold trace examples

<!-- cover:start -->
## The issues in this repository

Each issue has its own folder with its own README and `reproduce.sh`. Pick one, open its folder, and follow "Reproduce it". The pictures are drawn from the recordings in that folder.

### [Stirling-PDF: Enterprise work is metered in the instance's own ledger](controls/stirling-pdf-enterprise-local-metering/)

Stirling-PDF counts the PDF work a server does in a local usage ledger. On BASE, a server on an Enterprise licence let the work through but recorded none of it, so its usage page showed nothing. PR 7994 records Enterprise work in the server's own ledger, and deliberately keeps it away from the cloud meter, so licensed work never turns into pay-as-you-go charges. **Data integrity, SQL, licensing.** Control case: the defect is on BASE and HEAD fixes it.

[![What goes wrong](controls/stirling-pdf-enterprise-local-metering/diagrams/issue-flow.svg)](controls/stirling-pdf-enterprise-local-metering/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `131489a8df`): each request passes the gate and `afterCompletion` writes nothing. The test fails: the ledger is empty.

![sequence-base](controls/stirling-pdf-enterprise-local-metering/diagrams/sequence-base.png)

**After** (HEAD `1a185c4668`): after each request, `accrue` adds its cost to the server's own ledger (`update account_link_free_tier_usage`).

![sequence-head](controls/stirling-pdf-enterprise-local-metering/diagrams/sequence-head.png)

</details>

Reproduce: [controls/stirling-pdf-enterprise-local-metering/](controls/stirling-pdf-enterprise-local-metering/) (see its README).

### [Stirling-PDF: Instance usage statistics opened to every licence tier](controls/stirling-pdf-fleet-usage-tier-gate/)

The admin portal shows a card of instance usage figures. On BASE, the server endpoint behind it was marked Enterprise-only, so on every other licence tier the card's request was refused with a 403 on every screen. PR 7959 opens the endpoint to admins on every tier and keeps it admin-only. **Access control, web requests.** Control case: the defect is on BASE and HEAD fixes it.

[![What goes wrong](controls/stirling-pdf-fleet-usage-tier-gate/diagrams/issue-flow.svg)](controls/stirling-pdf-fleet-usage-tier-gate/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `adb8a2f9b9`): the Enterprise check runs before the handler and refuses the admin with a 403.

![sequence-base](controls/stirling-pdf-fleet-usage-tier-gate/diagrams/sequence-base.png)

**After** (HEAD `3ae2fbefa7`): there is no Enterprise check; `fleetStats` returns the figures to the admin.

![sequence-head](controls/stirling-pdf-fleet-usage-tier-gate/diagrams/sequence-head.png)

</details>

Reproduce: [controls/stirling-pdf-fleet-usage-tier-gate/](controls/stirling-pdf-fleet-usage-tier-gate/) (see its README).

### [Stirling-PDF: The linked-instance CORS wildcard given only to unknown origins](controls/stirling-pdf-linked-instance-cors-wildcard/)

A browser only lets a web page call another site if that site's CORS rules allow it. Stirling-PDF's hosted service has paths that linked self-hosted servers read, and on BASE those paths answered every origin with an 'any origin, no credentials' rule, including the hosted portal itself, which then lost its sign-in on those paths. PR 7884 chooses the rule by origin: allow-listed origins keep credentials, and only unknown origins get the wildcard. **Web requests, access control.** Control case: the defect is on BASE and HEAD fixes it.

[![What goes wrong](controls/stirling-pdf-linked-instance-cors-wildcard/diagrams/issue-flow.svg)](controls/stirling-pdf-linked-instance-cors-wildcard/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `7337fc22c2`): the filter applies the path's wildcard rule to the portal's own origin, so credentials are not allowed. The test fails.

![sequence-base](controls/stirling-pdf-linked-instance-cors-wildcard/diagrams/sequence-base.png)

**After** (HEAD `91cbd9700f`): the filter first checks the origin (`checkOrigin`), finds it on the allow-list, and applies the allow-list rule with credentials.

![sequence-head](controls/stirling-pdf-linked-instance-cors-wildcard/diagrams/sequence-head.png)

</details>

Reproduce: [controls/stirling-pdf-linked-instance-cors-wildcard/](controls/stirling-pdf-linked-instance-cors-wildcard/) (see its README).

### [Stirling-PDF: a linked team's seat count becomes the instance's user limit](controls/stirling-pdf-linked-team-user-limit/)

A self-hosted Stirling-PDF server can be linked to a team on the hosted service and take its licence from there. On BASE, the seats that team paid for never reached the server: the server's user limit ignored them and stayed at the old grandfathered number. PR 7872 carries the team's seat count through and uses it as the user limit when there is no paid local licence. **Licensing, web requests, access control.** Control case: the defect is on BASE and HEAD fixes it.

[![What goes wrong](controls/stirling-pdf-linked-team-user-limit/diagrams/issue-flow.svg)](controls/stirling-pdf-linked-team-user-limit/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `3ab5f55c1e`): the user limit comes from local settings only; the linked team is never asked. The test fails.

![sequence-base](controls/stirling-pdf-linked-team-user-limit/diagrams/sequence-base.png)

**After** (HEAD `4795ab975`): with no paid local licence, the server fetches the linked team's entitlement and uses its seat count as the limit.

![sequence-head](controls/stirling-pdf-linked-team-user-limit/diagrams/sequence-head.png)

</details>

Reproduce: [controls/stirling-pdf-linked-team-user-limit/](controls/stirling-pdf-linked-team-user-limit/) (see its README).

### [Stirling-PDF: the session graph is fetched for participant-facing signing endpoints](controls/stirling-pdf-participant-session-graph-fetch/)

People asked to sign a document open it through a link with a share token. On BASE, the endpoints behind that link loaded the participant but not its signing session, then tried to read the session after the database session had closed, and failed with a LazyInitializationException. PR 7867 loads the participant, session, owner and other participants in one query. **Resiliency, SQL, web requests.** Control case: the defect is on BASE and HEAD fixes it.

[![What goes wrong](controls/stirling-pdf-participant-session-graph-fetch/diagrams/issue-flow.svg)](controls/stirling-pdf-participant-session-graph-fetch/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `02b7b17f9f`): the participant is loaded without its session; building the response then fails with `LazyInitializationException`.

![sequence-base](controls/stirling-pdf-participant-session-graph-fetch/diagrams/sequence-base.png)

**After** (HEAD `47d3a95220`): `findByShareTokenWithSession` brings the session back in the same query, so the response is built without error.

![sequence-head](controls/stirling-pdf-participant-session-graph-fetch/diagrams/sequence-head.png)

</details>

Reproduce: [controls/stirling-pdf-participant-session-graph-fetch/](controls/stirling-pdf-participant-session-graph-fetch/) (see its README).

### [Stirling-PDF: whose files a processing folder is allowed to read](controls/stirling-pdf-processing-folder-ownership/)

Stirling-PDF can process every file that lands in a storage folder. On BASE, a processing source only had to name a folder that existed, so a user could point their automation at somebody else's folder and the background sweep would read that person's files. PR 8031 scopes every read to the folder's owner. **Security, access control, SQL.** Control case: the defect is on BASE and HEAD fixes it.

[![What goes wrong](controls/stirling-pdf-processing-folder-ownership/diagrams/issue-flow.svg)](controls/stirling-pdf-processing-folder-ownership/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `02337baa9d`): the sweep lists the files by folder id alone and claims somebody else's files. The test fails.

![sequence-base](controls/stirling-pdf-processing-folder-ownership/diagrams/sequence-base.png)

**After** (HEAD `a8c6a902a7`): the folder is looked up by id *and* owner; it is not B's, so the run is refused and no work is picked up.

![sequence-head](controls/stirling-pdf-processing-folder-ownership/diagrams/sequence-head.png)

</details>

Reproduce: [controls/stirling-pdf-processing-folder-ownership/](controls/stirling-pdf-processing-folder-ownership/) (see its README).

### [Stirling-PDF: one meaning for a team's seat number](controls/stirling-pdf-saas-team-extension-defaults/)

On the hosted service, a team's seat number meant two things: seats bought, and a default of one for a team that bought nothing. On BASE, a self-hosted server linked to a one-person cloud account took that default of one as its user limit and locked the server down to a single user. PR 7932 gives the number one meaning, treats 'bought nothing' as the free allowance of five, and lets a linked server keep the larger of its own limit and the hosted answer. **Licensing, data meaning, web requests.** Control case: the defect is on BASE and HEAD fixes it.

[![What goes wrong](controls/stirling-pdf-saas-team-extension-defaults/diagrams/issue-flow.svg)](controls/stirling-pdf-saas-team-extension-defaults/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `e1f94f711d`): the entitlement from the hosted service says one seat, and the server's limit becomes one. The test fails.

![sequence-base](controls/stirling-pdf-saas-team-extension-defaults/diagrams/sequence-base.png)

**After** (HEAD `c6a373ad33`): the same calls, but 'bought nothing' now means the free allowance, and the server keeps the larger of its own limit and the hosted one.

![sequence-head](controls/stirling-pdf-saas-team-extension-defaults/diagrams/sequence-head.png)

</details>

Reproduce: [controls/stirling-pdf-saas-team-extension-defaults/](controls/stirling-pdf-saas-team-extension-defaults/) (see its README).

### [Stirling-PDF: a Server licence stops paying for direct API calls and Automate runs](controls/stirling-pdf-server-licence-entitlement-gate/)

A Stirling-PDF Server licence is meant to cover direct API calls and Automate runs. On BASE, those calls were still metered against the free allowance, and once it was spent they were refused, even with the licence installed. PR 8032 serves them whatever the allowance and writes nothing to either ledger. **Licensing, web requests.** Control case: the defect is on BASE and HEAD fixes it.

[![What goes wrong](controls/stirling-pdf-server-licence-entitlement-gate/diagrams/issue-flow.svg)](controls/stirling-pdf-server-licence-entitlement-gate/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `ffca42e5dd`): the interceptor checks the spent balance and refuses the licensed API call. The test fails.

![sequence-base](controls/stirling-pdf-server-licence-entitlement-gate/diagrams/sequence-base.png)

**After** (HEAD `ba6d6d420a`): the interceptor recognises a direct API tool call under a Server licence (`matches`) and serves it without checking the balance.

![sequence-head](controls/stirling-pdf-server-licence-entitlement-gate/diagrams/sequence-head.png)

</details>

Reproduce: [controls/stirling-pdf-server-licence-entitlement-gate/](controls/stirling-pdf-server-licence-entitlement-gate/) (see its README).

### [Stirling-PDF: the signing session owner is fetched with the session](controls/stirling-pdf-signing-session-owner-fetch/)

When a signing session is finalised, Stirling-PDF loads the session with its participants and then needs the session's owner. On BASE, the query did not load the owner, so reading it after the query returned failed with a LazyInitializationException. PR 7846 adds the owner to the same query. **Resiliency, SQL.** Control case: the defect is on BASE and HEAD fixes it.

[![What goes wrong](controls/stirling-pdf-signing-session-owner-fetch/diagrams/issue-flow.svg)](controls/stirling-pdf-signing-session-owner-fetch/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `bcb2b45022`): one query for the session and participants; reading the owner afterwards raises `LazyInitializationException`.

![sequence-base](controls/stirling-pdf-signing-session-owner-fetch/diagrams/sequence-base.png)

**After** (HEAD `3ab5f55c1e`): the same query now joins the owner (and its authorities come back), so the owner can be read after it returns.

![sequence-head](controls/stirling-pdf-signing-session-owner-fetch/diagrams/sequence-head.png)

</details>

Reproduce: [controls/stirling-pdf-signing-session-owner-fetch/](controls/stirling-pdf-signing-session-owner-fetch/) (see its README).

### [Stirling-PDF: which team a person's pages belong to once they have joined another team](controls/stirling-pdf-team-resolution-after-joining/)

On the hosted service a person can belong to more than one team, and their account records which team they are billed against. On BASE, the pages and checks picked the person's oldest team membership instead, so after joining another team they saw and acted for the wrong team, including the leadership check for linking a server. PR 7797 resolves the team from the account's own team id. **Access control, billing, SQL.** Control case: the defect is on BASE and HEAD fixes it.

[![What goes wrong](controls/stirling-pdf-team-resolution-after-joining/diagrams/issue-flow.svg)](controls/stirling-pdf-team-resolution-after-joining/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `235d8fde37`): the resolver takes the person's oldest membership. The test fails.

![sequence-base](controls/stirling-pdf-team-resolution-after-joining/diagrams/sequence-base.png)

**After** (HEAD `815d655bae`): `UserTeamResolver` reads the account's team id and the membership for that team, and checks leadership there.

![sequence-head](controls/stirling-pdf-team-resolution-after-joining/diagrams/sequence-head.png)

</details>

Reproduce: [controls/stirling-pdf-team-resolution-after-joining/](controls/stirling-pdf-team-resolution-after-joining/) (see its README).

### [Stirling-PDF: the connect page is told who may approve and who may dismiss](stirling-pdf-account-link-dismissal/)

When a self-hosted Stirling-PDF server is linked to a hosted team, people confirm or dismiss the link on a connect page. PR 7960 tells that page who may approve and who may dismiss. For a re-sign-in request that belongs to one team, the page tells a member of a different team they may approve, and the server then refuses them. Nothing is approved that should not be; the page just offers a button that fails instead of offering the account switch. **Access control, web requests.** Novel, low, introduced by HEAD.

[![What goes wrong](stirling-pdf-account-link-dismissal/diagrams/issue-flow.svg)](stirling-pdf-account-link-dismissal/)

<details><summary>Show the before and after traces</summary>

**A member of the pinned team** (HEAD `c7334fa9ed`): the page says they may approve, and the approve endpoint agrees.

![sequence-right-team](stirling-pdf-account-link-dismissal/diagrams/sequence-right-team.png)

**A member of another team** (HEAD `c7334fa9ed`): `lookup` still says they may approve, but the approve endpoint rejects them because the request is pinned to a different team.

![sequence-other-team](stirling-pdf-account-link-dismissal/diagrams/sequence-other-team.png)

</details>

Reproduce: [stirling-pdf-account-link-dismissal/](stirling-pdf-account-link-dismissal/) (see its README).

### [Stirling-PDF: Concurrent signups stopped from exceeding the licensed user limit](stirling-pdf-concurrent-signup-licence-limit/)

A self-hosted Stirling-PDF server admits only as many accounts as its licence allows. On BASE, two signups arriving at the same moment for the last free seat were both admitted. PR 7806 fixes that with a lock on the licence row. The review also found that a failed backup after a signup is now only logged, where before it failed the signup, which the PR does not mention. **Concurrency, SQL, access control.** Control case (fixed by HEAD), plus one medium undeclared change.

[![What goes wrong](stirling-pdf-concurrent-signup-licence-limit/diagrams/issue-flow.svg)](stirling-pdf-concurrent-signup-licence-limit/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `a8c597da95`): both signups count the users and both insert a row. The test fails: two accounts for one seat.

![sequence-base](stirling-pdf-concurrent-signup-licence-limit/diagrams/sequence-base.png)

**After** (HEAD `ec1df15b05`): each signup first locks the licence row. The second waits, counts with the first user present, and is refused with `UserLimitExceededException`.

![sequence-head](stirling-pdf-concurrent-signup-licence-limit/diagrams/sequence-head.png)

</details>

Reproduce: [stirling-pdf-concurrent-signup-licence-limit/](stirling-pdf-concurrent-signup-licence-limit/) (see its README).

### [Stirling-PDF: the SMTP timeouts are bounded](stirling-pdf-smtp-timeout-bound/)

PR 7879 puts a time limit on talking to the mail server, so a mail relay that accepts a connection and then goes silent can no longer hold a server thread forever. The change works. Recording the mail setup for the first time also showed a separate, older problem: in the default setup (no trusted mail host named) the mail client accepts any certificate, so whoever can sit between Stirling-PDF and its mail relay receives the mail password and the messages. **Security, cryptography, other I/O.** Novel, medium, on main before and after the PR.

[![What goes wrong](stirling-pdf-smtp-timeout-bound/diagrams/issue-flow.svg)](stirling-pdf-smtp-timeout-bound/)

<details><summary>Show the before and after traces</summary>

**Before** (BASE `1b0941c4f4`): a relay accepts the connection and goes silent. `send` waits with no time limit and the test gives up on it.

![sequence-base](stirling-pdf-smtp-timeout-bound/diagrams/sequence-base.png)

**After** (HEAD `23727f6520`): the send times out and fails with `MailSendException`, so the thread is freed.

![sequence-head](stirling-pdf-smtp-timeout-bound/diagrams/sequence-head.png)

</details>

Reproduce: [stirling-pdf-smtp-timeout-bound/](stirling-pdf-smtp-timeout-bound/) (see its README).
<!-- cover:end -->

AppMap gold trace review cases for stirling-pdf: each case folder holds the setup files Devin wrote (appmap.yml, the gold trace manifest, focused tests, setup scripts), the recordings, the review, and a `reproduce.sh` that rebuilds it.

How every case is built is in [PROTOCOL.md](PROTOCOL.md). Folder layout is the same as the original `evlawler/goldtrace-examples` repository, so relative paths in the scripts still work.

## Cases

- [`stirling-pdf-account-link-dismissal`](stirling-pdf-account-link-dismissal) — from `main`
- [`stirling-pdf-concurrent-signup-licence-limit`](stirling-pdf-concurrent-signup-licence-limit) — from `main`
- [`controls/stirling-pdf-enterprise-local-metering`](controls/stirling-pdf-enterprise-local-metering) — from `main`
- [`controls/stirling-pdf-fleet-usage-tier-gate`](controls/stirling-pdf-fleet-usage-tier-gate) — from `main`
- [`controls/stirling-pdf-linked-instance-cors-wildcard`](controls/stirling-pdf-linked-instance-cors-wildcard) — from `main`
- [`controls/stirling-pdf-linked-team-user-limit`](controls/stirling-pdf-linked-team-user-limit) — from `main`
- [`controls/stirling-pdf-participant-session-graph-fetch`](controls/stirling-pdf-participant-session-graph-fetch) — from `main`
- [`controls/stirling-pdf-processing-folder-ownership`](controls/stirling-pdf-processing-folder-ownership) — from `main`
- [`controls/stirling-pdf-saas-team-extension-defaults`](controls/stirling-pdf-saas-team-extension-defaults) — from `main`
- [`controls/stirling-pdf-server-licence-entitlement-gate`](controls/stirling-pdf-server-licence-entitlement-gate) — from `main`
- [`controls/stirling-pdf-signing-session-owner-fetch`](controls/stirling-pdf-signing-session-owner-fetch) — from `main`
- [`stirling-pdf-smtp-timeout-bound`](stirling-pdf-smtp-timeout-bound) — from `main`
- [`controls/stirling-pdf-team-resolution-after-joining`](controls/stirling-pdf-team-resolution-after-joining) — from `main`

Copied from `evlawler/goldtrace-examples` on 2026-11-23. That repository is unchanged and still holds the full history and Devin's original branches.
