# Walkthrough: reproduce the Stirling-PDF 7806 findings on a clean machine

Every step is one block of commands followed by the line you should see before moving on.
The output shown is pasted from a run of these exact steps on 2026-09-21 against a clone that
did not exist before the run (`files/evidence/reproduce-clean-2026-09-21.log`), not typed from
memory. `reproduce.sh` in this directory runs steps 3 to 7 unattended.

## The two revisions, with times

| | commit | committed (UTC) | what it is |
| --- | --- | --- | --- |
| base | `a8c597da955045b9082f6af5735e0ee8fdcba427` | 2026-09-09 13:12:47 | Stirling-Tools/Stirling-PDF `main` before PR #7806, the commit the PR was built on |
| head | `ec1df15b0515be6ca0d96eac7d63b6644c332554` | 2026-09-09 13:14:54 | `main` after the PR, its squash commit |

Base is the earlier state, head the later. Two minutes apart because the PR was squashed onto
main as soon as it was approved.

## What the case shows

Three things, all from the same six-test recording made on both sides:

1. On base two signups racing for the last licensed seat are both admitted. On head only one is.
   The fix is a row lock, `select ... from user_license_settings ... for update`, which appears
   in the head recording and nowhere in base.
2. On base a failure after the user row is written leaves the row behind. On head the row is
   rolled back.
3. Not in the PR description: on base a failed database backup after signup fails the signup.
   On head the backup runs in an `afterCommit` hook, so a backup failure is logged and the
   signup stands. The description says "no behaviour change in the uncontended path".

None of the project's own tests reach `saveUserCore` with a real database, which is why the
first baseline compare of this PR said 0 changed and the six tests in `files/*/app/.../
UserAdmissionDbTest.java` had to be written. They assert the invariant (one row per seat,
no row after a failure), not the current output, and three of them fail on base.

## What you need on the machine

Linux x86_64 with git, curl, python3, JDK 25 and about 4 GB free. No Docker: the test uses the
project's H2 configuration. Network access to `github.com`, the Gradle distribution host and
Maven Central or a mirror. Two Gradle test runs take about 8 minutes including the first
dependency download.

## Step 1. AppMap CLI and Java agent

The CLI from the release manifest (not npm, not `/releases/latest`: the appmap-js repository
also tags a scanner package, and the manifest carries a sha256 per asset), the agent jar from
Maven Central:

```sh
mkdir -p ~/.appmap/bin ~/.appmap/lib/java
MANIFEST=https://raw.githubusercontent.com/getappmap/appmap-js/release-manifests/appmap-latest.json
ASSET=appmap-linux-x64
entry=$(curl -fsSL "$MANIFEST" | tr -d ' \n\t' | grep -o "{\"name\":\"$ASSET\"[^}]*}")
url=$(printf '%s' "$entry" | sed -n 's/.*"url":"\([^"]*\)".*/\1/p')
digest=$(printf '%s' "$entry" | sed -n 's/.*"digest":"sha256:\([0-9a-f]*\)".*/\1/p')
curl -fsSL -o ~/.appmap/bin/appmap "$url"
echo "$digest  $HOME/.appmap/bin/appmap" | sha256sum -c -
chmod +x ~/.appmap/bin/appmap
export PATH="$HOME/.appmap/bin:$PATH"
appmap --version
curl -fsSL -o ~/.appmap/lib/java/appmap.jar \
  https://repo1.maven.org/maven2/com/appland/appmap-agent/1.30.1/appmap-agent-1.30.1.jar
unzip -p ~/.appmap/lib/java/appmap.jar META-INF/MANIFEST.MF | grep -i "Premain\|Implementation-Version"
```

Expect `OK` from the checksum, `3.203.0` (or later), and a `Premain-Class` line.

## Step 2. Preflight

```sh
cd goldtrace-examples/stirling-pdf-concurrent-signup-licence-limit
JAVA_HOME=/path/to/jdk-25 bin/preflight.sh --jdk 25 --python
```

Expect every line to start with `preflight ok` and the last to be `preflight passed`:

```
preflight ok    appmap CLI 3.203.0 indexes
preflight ok    JDK 25 at /home/ubuntu/.jdks/jdk-25.0.4.1+1/bin/java
preflight ok    Java agent 1.30.1
preflight ok    Python 3.10.12
preflight ok    81 GB free
preflight passed 2026-09-21T16:28:15Z
```

If a line says `preflight FAIL`, fix the named dependency. Nothing below has run yet, so
nothing below is a finding.

## Step 3. Fresh clone

```sh
CLONE=$HOME/repos/stirling-7806-fresh
git clone -q --filter=blob:none https://github.com/Stirling-Tools/Stirling-PDF "$CLONE"
```

`reproduce.sh` refuses to reuse a directory that already exists.

## Step 4. Base: check out, apply the case files, run the six tests under the agent

```sh
cd "$CLONE"
git checkout -q -B appmap-base a8c597da955045b9082f6af5735e0ee8fdcba427
cp -R ../goldtrace-examples/stirling-pdf-concurrent-signup-licence-limit/files/base/. .
cd app/proprietary
STIRLING_FLAVOR=saas ../../gradlew test -Pappmap -PnoSpotless -PappmapIgnoreTestFailures=true \
  --console=plain --tests stirling.software.proprietary.security.service.UserAdmissionDbTest
```

`files/base` adds the test class, an `appmap.yml`, and a `-Pappmap` hook in
`app/proprietary/build.gradle` that passes `-javaagent:~/.appmap/lib/java/appmap.jar` to the
test JVM. No production file is touched. Expect:

```
== base = a8c597da9 committed 2026-09-09 13:12:47 +0000  feat(licensing): take Team capacity from SaaS, with the licence
6 tests completed, 3 failed
BUILD SUCCESSFUL in 22s
  FAIL  twoSignupsRacingForTheLastSeatAdmitOnlyOne                   org.opentest4j.AssertionFailedError: expected: 1 but was: 2
  pass  anInternalAccountIsAdmittedAtTheLimitWithoutTheCheck
  FAIL  aFailureAfterTheRowIsWrittenLeavesNoAccountBehind            java.lang.AssertionError: Expecting an empty Optional but was containing value: User()
  pass  aSignupAtTheLimitIsRefusedAndNothingIsWritten
  pass  theLastFreeSeatIsGivenToASignup
  FAIL  aFailedBackupDoesNotUndoTheSignup                            java.lang.IllegalStateException: backup failed
```

`expected: 1 but was: 2` is finding 1: two rows for one seat. `containing value: User()` is
finding 2. `backup failed` propagating out of the signup is finding 3.

## Step 5. What the base recording contains

```sh
ls build/appmap/junit/*UserAdmissionDbTest*
```

Six files. The summary line the script prints for each, from the events:

```
  twoSignupsRacingForTheLastSeatAdmitOnlyOne              events=118 sql=15 insert_users=2 for_update=0 wouldExceedLimit
```

`insert_users=2`: two `insert into users` on one remaining seat. `for_update=0`: no row lock
anywhere. `wouldExceedLimit` is the unlocked count-then-compare that both threads passed.

## Step 6. Head: same steps at the later commit

```sh
cd "$CLONE"
git checkout -q -B appmap-head ec1df15b0515be6ca0d96eac7d63b6644c332554
cp -R ../goldtrace-examples/stirling-pdf-concurrent-signup-licence-limit/files/head/. .
cd app/proprietary
STIRLING_FLAVOR=saas ../../gradlew test -Pappmap -PnoSpotless -PappmapIgnoreTestFailures=true \
  --console=plain --tests stirling.software.proprietary.security.service.UserAdmissionDbTest
```

Expect:

```
== head = ec1df15b0 committed 2026-09-09 13:14:54 +0000  fix(licensing): stop concurrent signups exceeding the licensed
BUILD SUCCESSFUL in 25s
  pass  twoSignupsRacingForTheLastSeatAdmitOnlyOne
  pass  anInternalAccountIsAdmittedAtTheLimitWithoutTheCheck
  pass  aFailureAfterTheRowIsWrittenLeavesNoAccountBehind
  pass  aSignupAtTheLimitIsRefusedAndNothingIsWritten
  pass  theLastFreeSeatIsGivenToASignup
  pass  aFailedBackupDoesNotUndoTheSignup
  twoSignupsRacingForTheLastSeatAdmitOnlyOne              events=122 sql=13 insert_users=1 for_update=2 lockForUserAdmission afterCommit
```

`insert_users=1`, `for_update=2` (one lock per racing thread), and `afterCommit` now present.

## Step 7. The one line that differs

The racing test, both sides, methods and SQL of interest counted from the recording:

```
== base
  2 UserService#saveUserCore
  2 UserLicenseSettingsService#wouldExceedLimit
  2 insert into users (...)
== head
  2 UserService#saveUserCore
  2 UserLicenseSettingsService#lockForUserAdmission
  2 UserLicenseSettingsRepository#lockSettings
  2 UserLicenseSettingsRepository#findSettingsForUpdate
  1 UserService$1#afterCommit
  2 select uls1_0.id, ... from user_license_settings uls1_0 where uls1_0.id=? for update
  1 insert into users (...)
```

The lock statement in full, from the head recording:

```
select uls1_0.id,uls1_0.grandfathered_user_count,uls1_0.grandfathered_user_signature,
uls1_0.grandfathering_locked,uls1_0.integrity_salt,uls1_0.license_max_users
from user_license_settings uls1_0 where uls1_0.id=? for update
```

To browse both sides:

```sh
appmap index --appmap-dir traces && appmap query ui --appmap-dir traces
```

The recordings from the 2026-09-21 run are committed under `traces/base` and `traces/head`.

## What the clean run proved

The same numbers as the development-box run: 3 of 6 fail on base, 6 of 6 pass on head, the
lock enters and `wouldExceedLimit` leaves. Nothing on the machine that first found it was
needed. The finding follows from the code at the two commits above.

## Control: the same tests with no agent attached

To rule out the recording itself as the cause, the six tests were run on both commits with the
upstream `build.gradle` untouched, no AppMap plugin, no `appmap.yml`, only the test class added.
Output from 2026-09-21 is in `files/evidence/no-agent-control-2026-09-21.log`: base 6 tests,
3 failed (the same three), head 6 tests, 0 failed, no recordings written on either side. The
race, the leftover row and the failing backup are in the code, not in the tracing.
