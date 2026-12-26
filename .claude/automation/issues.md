# Task: fix reported issues

Runs every 3 hours. Follow the rules for cloud tasks in `CLAUDE.md`. If there is nothing to do, stop at once and say so
in one line.

## 1. Your own open pull requests

Look at the open pull requests into `android` from `claude/*` branches by `vedalia-bot`. Leave one alone if its checks
are still running or its last push is less than 2 hours old, as another run may be working on it. Otherwise:

- If its checks failed because of the change, fix that. Count the attempts that its description lists.
- If it conflicts with `android`, merge `origin/android` into its branch. In `CHANGELOG.md`, keep both sides' notes.
- If the owner asked for a change in a review or comment, take that as information about what is wrong with the fix, and
  improve the fix within the rules.

## 2. Find the issues

Take the open issues for which all of this holds:

- It isn't a pull request, and its title isn't "Upstream merge has conflicts".
- Its latest post, the last comment or else the issue itself, is by neither `kleops9` nor `vedalia-bot`.
- No open pull request names it.
- It doesn't have the label `triaged`, or its latest post is newer than when that label was last added (the `labeled`
  events in `issues/<number>/events`).

Handle the oldest latest post first, and make at most 2 fixes in one run.

## 3. Handle each one

1. Read the whole thread. Check the version it's about: a later one may have fixed it already (`CHANGELOG.md`, and the
   history of the code).
2. Decide what it is. Go on only with a bug whose cause you can find in the code. A report that something works, a
   question, a feature request, a report without enough to go on, or a bug that you can't explain gets no pull request.
3. Branch from `origin/android` as `claude/issue-<number>-<few words>`.
4. Write a test that fails without the fix, where that's possible. If only Actions can run it, push the test first, open
   the pull request, and check that it fails for the reason you expect. Then push the fix.
5. Fix the cause and not the symptom, in as few lines as it takes, and add the changelog note.
6. The pull request names the issue as "About #<number>". Don't write "Fixes", "Closes" or "Resolves", which would close
   it. Its description has:
   - what the reporter saw, the cause, and how the change fixes it,
   - whether the test failed without the fix, with a link to that run,
   - the attempts so far, and what each showed,
   - what wasn't tested, and what to try on a phone.
7. Wait for the checks, for 2 hours at most, and fix what the change broke. If they are still running then, stop. The
   next run goes on from there.

When you're done with an issue, with a pull request or without, put the label `triaged` on it. If it has the label
already, remove it and add it again, so that its date is right.

## 4. End

Say in at most 10 lines, for each issue: its number, what you found, and the link to the pull request or why there is
none. For a possible vulnerability, say only that the owner should look at that issue.
