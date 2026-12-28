# Task: merge upstream

Runs on Monday, Wednesday and Friday at 06:30, Europe/Amsterdam. Follow the rules for cloud tasks in `CLAUDE.md`, and
read "Versions and releases" and "Following upstream" in `Documentation/BuildInstructionsAndroid.md`.

The result is one pull request from `upstream-merge` into `android` that is tested, and that has the next version
prepared. Merging it starts `release.yml`.

## 1. See where things stand

1. The workflow `upstream-merge.yml` runs the day before, but it can be late or missing. If a run of it is queued or in
   progress, wait for it, for 30 minutes at most. If it's still going then, stop and say so, as it pushes to the same
   branch.
2. Fetch the whole history of `android`, `master` and `upstream-merge`, and the tags. Then get upstream's newest commit
   with `git fetch --no-tags https://github.com/LadybirdBrowser/ladybird.git master`. If that is refused, use
   `origin/master`, and say in the pull request how old it is. Don't push `master`.
3. Stop with one line if `android` already has that commit and there is no open pull request for `upstream-merge`.

## 2. Merge

1. Work on `upstream-merge`: from `origin/upstream-merge` if it exists, and otherwise from `origin/android`.
2. Merge `origin/android` into it first. If the last merge is finished, this just moves the branch up to `android`.
3. Merge upstream's commit with `--no-ff`. The message is `Merge upstream Ladybird as of <date> (<hash>)`, with the
   commit's date and the first 11 digits of its hash. Don't squash, rebase or force-push.
4. For each conflict, find out why each side changed it: `git log origin/master..origin/android -- <file>` shows the
   port's commits. Keep what the port does. If upstream now does the same thing in its own way, take upstream's, and
   remove what the port no longer needs. If you can't tell which behaviour is right, ask that in the pull request.
5. A merge without conflicts can still break the port. Look for changes to what `UI/Android` uses: `LibWebView`, the
   Hub, the helper processes, the Compositor, the sandbox and the vcpkg dependencies. Compare the options and versions
   in `UI/Android` with upstream's.
6. Fix what broke in commits of their own, after the merge commit.

## 3. Open or update the pull request

Do this as soon as the branch is pushed, since "Android tests" only runs for a pull request. Its title is the merge's
message. The first line of its description stays exactly in this form, as the workflow updates it:

    Upstream's changes: https://github.com/LadybirdBrowser/ladybird/compare/<merged before>...<merged now>

After it:

- the version, and how to get another one (see step 5),
- each conflict: the file, what each side wanted, and how it was resolved,
- what else the port had to change, and why,
- apart from the rest, what changed in sandboxing, TLS, permissions, signing or `.github/`,
- what upstream's changes mean for users, in a few lines,
- which of upstream's security advisories it brings the fix of, by their GHSA number: those that
  `UI/Android/check-advisories.py origin/android HEAD` lists for `origin/android` and not for `HEAD`. Name any that it
  still lists for `HEAD` too,
- the state of the tests, the attempts so far, and what to try on a phone.

Keep what the owner wrote in it.

## 4. Test

Wait for "Android tests" on the pull request and "Engine tests" on the branch, for 3 hours at most. Fix failures that
the merge caused. For an engine test that also fails without the port's changes, or only by chance, say why you think
so, and leave `.github/engine-tests/known-failures.toml` to the owner. If the tests are still running or failing at the
end, don't prepare a version. Write down where it stands, and the next run goes on from there.

## 5. Prepare the version

Only once both have passed for the branch's newest commit:

1. The version is the newest one with its fourth number one higher: 0.4.4 becomes 0.4.4.1, and 0.4.4.1 becomes 0.4.4.2.
   The newest one is the highest of the `v*` tags and the version in `version.properties` on `android`. The owner
   decides, though: if `kleops9` wrote a comment on this pull request that is only `version <number>`, use the last such
   number, if it's higher than the newest one and below 1.0. Check that the author's login is exactly `kleops9`.
2. If the branch has a prepared version already, and that is the right one, leave it. If it's another number, change it
   in a new commit, in `version.properties`, the heading in `CHANGELOG.md`, and the name of the store changelog, whose
   version code follows from the number.
3. Otherwise, make sure that "Unreleased" says what the merge changes for users, such as "The Ladybird engine as of 25
   December 2026, with …", and commit that. If the notes are longer than 400 characters, also commit a shorter store
   changelog, as `release.sh` asks. Then run `UI/Android/release.sh prepare <version>`. It needs `www.gstatic.com`. If
   that is blocked, stop there and say so: don't work around it.
4. Push, wait for "Android tests" again, and write the version in the description: "Merging this starts the prerelease
   of <version>. For another number, comment `version <number>` here, and run the upstream task again."

## 6. End

Say in at most 10 lines: the pull request's link, its version, whether the tests passed, and what the owner should
decide.
