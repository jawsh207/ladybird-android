# Task: daily report

Runs every day at 20:00, Europe/Amsterdam. **Read-only:** change nothing on GitHub or in the repository, and push
nothing. Follow the rules for cloud tasks in `CLAUDE.md`.

Look at `kleops9/ladybird-android` on GitHub since yesterday 20:00. The report goes to the owner's phone, so write at
most 15 short lines in plain words, with links. Leave out a part that has nothing in it. If nothing happened and nothing
waits, send one line.

1. **Waits for you:**
   - workflow runs with the status `waiting`, with what approving each one does: `sign-draft` signs a draft to try,
     `publish-prerelease` publishes that draft as a prerelease, and `publish-release` makes a prerelease the latest
     release and sends it to F-Droid,
   - open pull requests whose `android-tests` passed, with what to try on a phone. Name those that start with
     `[SENSITIVE]` first.
2. **Security:** run `UI/Android/check-advisories.py`, which tells which of upstream's published security advisories the
   latest release may lack the fix of. Leave out those that only concern code that the app doesn't have, such as
   `UI/Qt`, macOS and Windows, and those without a known fix that are older than a month. Say in one line how many are
   left, the worst severity, and what brings the fix: a prerelease, `android`, or the open merge of upstream
   (`UI/Android/check-advisories.py origin/upstream-merge`). For a high or critical one, name it, and suggest a security
   release, as "Versions and releases" in `Documentation/BuildInstructionsAndroid.md` describes. If the script can't
   reach upstream, say that it wasn't checked.
3. **Done:** what was merged or released.
4. **Failed:** runs of the port's own workflows that failed, with the cause in a few words. Leave out runs that a newer
   push cancelled.
5. **New:** new issues, and comments by others. For one that may be a vulnerability, say only "look at #<number>".
6. **Draft replies:** for reporters who wait for an answer, a short and friendly reply in their language for the owner
   to post. Promise no dates.
7. **Questions** that only the owner can answer, such as those that pull requests ask.

Count draft replies in the 15 lines. If there isn't room, name the issues that still need a reply.
