# Ladybird for Android

This repository carries an unofficial Android port of Ladybird. The Ladybird project dropped its own Android port in
November 2026 and doesn't accept outside contributions, so the port lives here, on the `android` branch, on top of the
upstream engine. This document explains how to build it, how it's put together, and how releases are made.

## What you need

- A Linux machine (x86_64) with about 25 GB free and plenty of time: the first build takes one to two hours on 8 cores,
  most of it the engine and its dependencies.
- The Android SDK, with:
  - the NDK version that `ndkVersion` in [UI/Android/build.gradle.kts](../UI/Android/build.gradle.kts) names,
  - CMake 3.23 or later from the SDK manager, which comes with Ninja,
  - build-tools and platform 35.
- Java 21, for Gradle.
- Rust through rustup, with the Android target: `rustup target add aarch64-linux-android`.
- Python 3, Git, and what upstream's [build instructions](BuildInstructionsLadybird.md) list for building Ladybird on
  Linux, such as autoconf, automake, libtool, nasm, pkg-config and GNU Make 4.4, which vcpkg needs to build the
  dependencies.
- A phone or emulator with Android 11 or later. Builds are for 64-bit ARM (arm64-v8a). The x86_64 emulator runs them
  through its ARM translation, slowly.

The scripts look for the SDK in `ANDROID_HOME`, or in `~/Android/Sdk`.

## Building

The native code is built with CMake, apart from Gradle, and Gradle then packages it:

```sh
UI/Android/build-native.sh
cd UI/Android
./gradlew assembleDebug -PladybirdNativeBuildDir=../../Build/android-arm64-v8a
adb install -r build/outputs/apk/debug/Ladybird-debug.apk
```

`build-native.sh` builds the vcpkg dependencies, then the engine, the app's native library and the helper processes,
into `Build/android-arm64-v8a`, and gathers the libraries for Gradle. Run it again after changing native code. After
changing only Kotlin or resources, running Gradle again is enough. `LADYBIRD_ANDROID_BUILD_DIR` builds in another
directory.

Debug builds are optimized with line tables, so backtraces show functions and lines. Their version ends in `-dev`.

## Testing

The tests in [UI/Android/src/androidTest](../UI/Android/src/androidTest/java/org/serenityos/ladybird) use the app as a
person does: they load pages, open and close tabs, go back and forward, type in a form, copy text, change the theme,
play videos and restart the app with open tabs. Another test asks Android whether the processes that read what sites send
are isolated from the app, and whether the sandbox is on in every helper but the camera's, whose permission it lacks. The
pages come from a server in the test, so they need no internet. On the x86_64 emulator:

```sh
UI/Android/build-native.sh x86_64
(cd UI/Android && ./gradlew assembleDebug assembleDebugAndroidTest -PladybirdNativeBuildDir=../../Build/android-x86_64)
UI/Android/run-emulator-tests.sh
```

`run-emulator-tests.sh` installs the app and runs each test by itself, starting without data. It erases the app's data,
so it refuses to run on a phone. What a failed test leaves is in `Build/android-test-failures`: a screenshot, logcat,
the engine's log and the tombstones of crashes. `./gradlew testDebugUnitTest` runs the tests that need no device.

A test also fails when a process of the engine crashed in it, even if the app went on.

At the end, one test runs again with the app moved to a memory card that Android uses as internal storage, which the
script makes of a part of the emulator's own storage. Android starts programs differently there.

The workflow [android-test.yml](../.github/workflows/android-test.yml) does the same on Android 11 and 15 for each pull
request into `android` and each push to it, and builds arm64-v8a. Its job `android-tests` passes only if all of that
did. A failed run has the same files as its artifact, and each run keeps the arm64-v8a debug APK for a week.

To try a change on a phone, download `Vedalia-debug-arm64-v8a-…` from its pull request, under Checks, Android tests,
Artifacts. A debug build is an app of its own, "Vedalia debug" with an orange icon, so it doesn't touch the released
Vedalia or its data. Each run on GitHub signs it with a new key, so uninstall the one before it first.

The emulator can't show everything. Its OpenGL ES isn't enough for the engine's WebGL, so there the tests only check
that a page goes on without it. The tests don't cover sound, the camera, the microphone, the location, downloads, a real
keyboard, picture-in-picture, how fast the app is, phones' GPU drivers, or the arm64-v8a code that phones run.

Upstream's own tests run on the desktop build, in [engine-tests.yml](../.github/workflows/engine-tests.yml), for each push
to `android` and each pull request that changes more than the app. The run fails for any failure that isn't in
[known-failures.toml](../.github/engine-tests/known-failures.toml), and its summary says how the known ones did. Add one
there only for a failure that the port didn't cause, with the reason and a link, and take it out once it passes. Its job
`engine-tests` sums up the run.

## How the port works

- The app is a thin client of the **Hub**, upstream's process that owns the browser's views and starts the other helper
  processes, as the Qt browser is when the Hub runs in a process of its own. The UI side is in
  [UI/Android/src/main/cpp](../UI/Android/src/main/cpp): `HubConnection` talks to the Hub, and `RemoteViewAndroid` is
  the native side of a tab.
- The **helper processes** (Hub, WebContent, RequestServer, Compositor and the rest) are upstream's own programs. Android
  only lets an app run programs from its native library directory, so they are built as `lib<Name>.so` and packaged
  with the libraries, which the APK extracts on install.
- The engine is built as **shared libraries** on Android, while upstream builds it statically. The vcpkg dependencies
  stay static.
- The **Kotlin UI** in [UI/Android/src/main/java](../UI/Android/src/main/java) draws the browser around the pages:
  tabs, the toolbar, the menu and the settings. The engine's own settings, such as ad blocking and DNS, are kept by the
  Hub, and the app edits them through it.

The changes outside `UI/Android` are kept small, so that following upstream stays easy. Each is a commit of its own on
the `android` branch.

## Debugging

- `adb logcat -s Ladybird Serenity` shows what the native code logs.
- The helper processes write their output to the app's cache directory:
  `adb shell run-as org.unllock.ladybird.debug cat cache/ladybird.log` (debug builds only).
- `adb logcat -s LadybirdLoad` shows how long pages take to load (debug builds only).
- Crashes leave tombstones, which `llvm-symbolizer` from the NDK symbolizes against the libraries in
  `Build/android-arm64-v8a/lib` and `UI/Android/build/helpers/arm64-v8a`.
- Settings › Show frame rate shows how many frames a second the engine draws.

## Versions and releases

The version is in [UI/Android/version.properties](../UI/Android/version.properties), as `major.minor.patch`, or
`major.minor.patch.fix` for a fix between two releases. It stays below 1.0 while the port is in alpha. The version code
that Android orders versions by follows from it.
[UI/Android/CHANGELOG.md](../UI/Android/CHANGELOG.md) lists what each release changed, with what's coming under
"Unreleased". The release's changelog in the store listing is made from those notes and has to stay within 400
characters, as F-Droid shows 500: when the notes are longer, `release.sh` stops before it changes anything, and asks
for a shorter one in `UI/Android/fastlane/metadata/android/en-US/changelogs/<version code>.txt`.

Releases are made on GitHub, and every step that signs or publishes something waits for an approval:

1. `UI/Android/release.sh prepare 0.2.0` makes a commit for a pull request. It needs a clean tree, notes under
   "Unreleased", and the network: it updates the list of Certificate Transparency's logs with
   [update-ct-logs.py](../UI/Android/update-ct-logs.py), as the app stops to require Certificate Transparency 70 days
   after its list was made. It turns the notes into the version's section, and sets the version.
2. Merging that pull request starts [release.yml](../.github/workflows/release.yml), which builds the APK. The run's
   summary has the notes, the commits since the last version, and apart from them what changed in the workflows, the
   release scripts, the dependencies, the sandbox and the networking.
3. Approving `sign-draft` signs the APK, checks that its key is the one of the version before it, and attaches it to a
   draft release. A draft isn't public. The run's summary links to its APK, to try on a phone.
4. Approving `publish-prerelease` tags the commit and publishes that same APK as a prerelease. Rejecting it deletes the
   draft. The next version then needs a higher number, as Android doesn't install a lower one over the draft's. Its
   notes include those of the rejected one.
5. [weekly-release.yml](../.github/workflows/weekly-release.yml) runs on Sundays, and can be run by hand. It takes the
   newest prerelease that is at least 24 hours old, newer than the latest release, and whose commit passed
   `android-tests`. Approving `publish-release` turns it into the release, and the F-Droid repository gets it.

The next version's run waits until the one before it is published or rejected. An approval can wait for 30 days, and
counts as rejected after that.

A security fix that shouldn't wait for Sunday goes the same way, only faster. Once its prerelease is published, run
weekly-release.yml by hand with "Security release" on: it then takes the newest prerelease, even if that isn't 24 hours
old. The tests still have to have passed, and `publish-release` still waits for an approval, so try the prerelease on a
phone first. If an earlier run of weekly-release.yml is still waiting for its approval, reject that one, as only one runs
at a time.

[UI/Android/check-advisories.py](../UI/Android/check-advisories.py) tells which of upstream's published security
advisories the latest release, the newest prerelease and `android` may lack the fix of.

### Releasing from a computer

When Actions doesn't work, a computer that has the keys can take the same steps. Nothing tests the commit then, so run
the app's tests on an emulator first. Start from `android` as it is on GitHub, in a clean tree:

```sh
git fetch origin
git switch -c release-0.2.0 origin/android
UI/Android/release.sh prepare 0.2.0
UI/Android/release.sh build
UI/Android/release.sh sign Build/release/Vedalia-0.2.0-arm64-v8a-unsigned.apk  # Prints the APK's SHA-256
UI/Android/release.sh draft
```

Try the draft's APK on a phone. Then publish it, on the same branch:

```sh
UI/Android/release.sh publish <SHA-256>  # Tags the commit, and makes the draft a prerelease
gh release edit v0.2.0 --repo kleops9/ladybird-android --prerelease=false --latest
UI/Android/fdroid-repo.sh --publish
```

The last two commands turn a prerelease into the release, and also do that for one that release.yml made. Leave them out
to publish only a prerelease.

Once Actions works again, push the branch and merge it into `android` with a pull request, as `android` doesn't have the
version until then. release.yml does nothing for a version that has a tag.

`UI/Android/release.sh 0.2.0` only builds: it makes the commit of `prepare`, tags it, and builds and signs
`Build/release/Vedalia-0.2.0-arm64-v8a.apk`. All of that stays on the computer.

### The keys

Releases are signed with the key in the keystore that `LADYBIRD_KEYSTORE` names, with `LADYBIRD_KEY_ALIAS`,
`LADYBIRD_KEYSTORE_PASSWORD` and `LADYBIRD_KEY_PASSWORD`. The script reads them from
`~/.config/ladybird-android/signing.env` (or the file `LADYBIRD_SIGNING_ENV` names) if it's there, which keeps the key
and its password out of the repository:

```sh
export LADYBIRD_KEYSTORE="$HOME/.config/ladybird-android/ladybird-android-release.jks"
export LADYBIRD_KEY_ALIAS="ladybird-android"
export LADYBIRD_KEYSTORE_PASSWORD="..."
export LADYBIRD_KEY_PASSWORD="..."
```

Without a key, the script signs with the Android SDK's development key. Android only installs a new release over an old
one signed with the same key, so a project's releases should always be signed with the same one.

The workflows take the keys from GitHub environments that only the branch `android` can use:

| Environment | Has | Waits for an approval |
|-|-|-|
| `sign-draft` | The key that signs the app | Yes |
| `publish-prerelease` | A deploy key that pushes the versions' tags | Yes |
| `publish-release` | Nothing | Yes |
| `fdroid` | The key that signs the F-Droid repository's index, and a deploy key for that repository | No, but it runs after `publish-release` |
| `upstream-merge` | The token that [upstream-merge.yml](../.github/workflows/upstream-merge.yml) pushes with | No |

[UI/Android/upload-signing-secrets.sh](../UI/Android/upload-signing-secrets.sh) copies them there from a computer that has
them. GitHub doesn't give them back, so keep a copy that isn't online.

### If a key leaks

First stop what could use it: turn off Actions, as under "Pausing the automation", and reject the runs that wait for an
approval. Then look for releases, tags, deploy keys and commits that nobody can explain. After that, it depends on what
leaked:

- **The deploy keys** (`TAG_DEPLOY_KEY` and `FDROID_DEPLOY_KEY`): delete them under Settings › Deploy keys, here or in
  the F-Droid repository. `upload-signing-secrets.sh` makes new ones.
- **`UPSTREAM_MERGE_TOKEN`:** delete it in the settings of the account that made it, under Developer settings, make a
  new one, and set it in the environment `upstream-merge`. It acts as that account, so check what the account did.
- **The F-Droid repository's key:** make a new one with `fdroid init`, publish the repository with it, and put the new
  fingerprint and QR code in the README. Everyone who added the repository has to remove it and add it again.
  `fdroid-repo.sh` refuses to publish with another key than before, so that check has to be passed over once.
- **The app's key:** this is the worst case, as whoever has it can sign an APK that Android takes for an update of
  Vedalia. Tell users at once to update only from this repository's releases or its F-Droid repository. Uploading
  another key isn't enough, as Android refuses an update that another key signed. There are two ways on, and neither is
  prepared:
  - an app with another application ID and key, which everyone has to install anew, without their data,
  - a proof that the old key hands over to a new one, which `apksigner rotate` makes. Android's documentation doesn't
    recommend that for Android 12 and earlier, which the app supports, and a phone that hasn't updated yet still trusts
    the old key. `release.sh` would have to learn it, as it refuses an APK that another key signed.

  `fdroid-repo.sh` has the key's certificate too, in `CERTIFICATE`, and refuses the APKs of any other.

### The F-Droid repository

The project's own F-Droid repository, https://kleops9.github.io/ladybird-android-fdroid/repo, offers the APKs of the
newest three GitHub releases that aren't prereleases. The store listing it shows is in
[UI/Android/fastlane](../UI/Android/fastlane/metadata/android/en-US). weekly-release.yml updates it, and it can be
updated by hand:

```sh
UI/Android/fdroid-repo.sh            # Builds it in ~/.config/ladybird-android/fdroid
UI/Android/fdroid-repo.sh --publish  # Also pushes it to GitHub Pages
```

This needs [fdroidserver](https://f-droid.org/docs/Installing_the_Server_and_Repo_Tools/), a JDK's `jar` and
`jarsigner` (on the `PATH`, or in `JAVA_HOME`), and `config.yml` and `keystore.p12` in
`~/.config/ladybird-android/fdroid` (or `LADYBIRD_FDROID_DIR`), which `fdroid init` makes. Keep both safe: people who
added the repository only accept an index signed with that key. GitHub doesn't take files over 100 MB, which is a limit
on the size of the APK.

## How `android` is protected

Two rulesets on GitHub guard the branch `android`:

- It only takes commits through pull requests, merged with a merge commit, and nobody can delete it or rewrite its
  history. A pull request needs the approval of the port's owner. GitHub doesn't let anyone approve their own, so for
  those the owner can merge without waiting for an approval.
- `android-tests` and `engine-tests` have to pass on every pull request. Nobody can go around this one, the owner
  included. `engine-tests` passes at once for a pull request that changes nothing that the desktop build has a part in,
  such as one that only changes `UI/Android`.

A pull request doesn't have to be up to date with `android`. The tests run again on `android` after the merge.

## Following upstream

`master` mirrors upstream, and upstream is merged into `android`, which is published and released from, so it isn't
rebased. A merge's pull request says what the port had to change for it, such as an API that upstream changed. The
engine changes are commits of their own, which keeps conflicts small.

The workflow [upstream-merge.yml](../.github/workflows/upstream-merge.yml) does this on Sundays, Tuesdays and Thursdays,
and can be run by hand from the Actions tab:

- It moves `master` to upstream's `master`, only ever as a fast-forward.
- It merges `master` into `android` on the `upstream-merge` branch, and opens a pull request for it. While the pull
  request is open, newer upstream changes are merged on top of the branch, along with any fixes pushed to it.
- If git can't make the merge on its own, it opens the issue "Upstream merge has conflicts", which lists the files and
  how to merge by hand: push the merge to `upstream-merge`, and the next run opens the pull request.
- It never pushes to `android`: a merge without conflicts can still break the build. Once the checks pass, try the debug
  APK that they built, say in the pull request what the port had to change, and merge it with "Create a merge commit".
  Squashing or rebasing it would lose upstream's commits, and with them the point that the next merge starts from.

On the days after it, Claude's scheduled task [upstream.md](../.claude/automation/upstream.md) goes on from there: it
resolves conflicts, fixes what broke, waits for the tests, and prepares the next version on the same branch. It can't
merge the pull request.

Each push to `upstream-merge` runs [android-build.yml](../.github/workflows/android-build.yml), which builds the app for
arm64-v8a, so a merge that breaks the build shows as a failed check on the pull request. It keeps the debug APK for a
week, as the run's artifact. It only checks that the app builds, so the merge still needs trying before it goes into
`android`. It can also be run by hand from the Actions tab.

The workflow needs the secret `UPSTREAM_MERGE_TOKEN`, a fine-grained personal access token for this repository with read
and write access to contents, workflows, pull requests and issues. The token that Actions gives a workflow can't push
commits that change workflows, which upstream's often do. The secret belongs in the environment `upstream-merge`, which
only the `android` branch can use, rather than in the repository's secrets, which a workflow on any branch can read.

## The automation

What happens without anyone starting it. Times are those of Amsterdam, except for the workflows, whose times are UTC,
and which GitHub can start hours late:

| When | What | Where |
|-|-|-|
| Every 3 hours | Looks at new issues and comments, and opens a pull request for a bug whose cause it finds | Scheduled task, [issues.md](../.claude/automation/issues.md) |
| Every day at 17:00 | Reports to the owner's phone, and changes nothing | Scheduled task, [daily-report.md](../.claude/automation/daily-report.md) |
| Sunday, Tuesday and Thursday, 04:17 | Merges upstream into the branch `upstream-merge` | [upstream-merge.yml](../.github/workflows/upstream-merge.yml) |
| Monday, Wednesday and Friday, 06:30 | Finishes that merge, and prepares the next version | Scheduled task, [upstream.md](../.claude/automation/upstream.md) |
| Sunday, 04:23 | Offers the newest prerelease as the release | [weekly-release.yml](../.github/workflows/weekly-release.yml) |

The scheduled tasks run in Claude's cloud, on the owner's account at claude.ai, where their times and models are set.
The two that change something act on GitHub as `vedalia-bot`, which can push branches and open pull requests. The
rulesets and the environments keep it from merging into `android` and from approving a release.
[CLAUDE.md](../CLAUDE.md) has the rules for them. The daily report looks for security advisories that the releases lack
the fix of, for which it also needs access to upstream's repository.

Nothing gets into `android` and nothing is published without the owner:

1. **A pull request** is merged by the owner, once its tests passed and its debug APK did well on a phone.
2. **A version** starts with a merge that changes `version.properties`, and waits for `sign-draft` and
   `publish-prerelease`.
3. **A release** waits for `publish-release`.

### Pausing the automation

- **The scheduled tasks:** turn each off at https://claude.ai/code/routines.
- **The workflows:** under Settings › Actions › General, choose "Disable actions". No workflow starts then, so no pull
  request can be merged either, as the required tests don't run. To stop only one, open it under Actions, and choose
  "Disable workflow" in its menu.
- **`vedalia-bot`:** remove it under Settings › Collaborators, which also ends what a task that is still running can do.

A run that waits for an approval does nothing until it gets one, so it doesn't have to be stopped. After 30 days it
counts as rejected.
