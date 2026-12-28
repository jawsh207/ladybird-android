#!/usr/bin/env python3
#
# Copyright (c) 2026, the Ladybird developers.
#
# SPDX-License-Identifier: BSD-2-Clause
#
# Tells which of upstream's published security advisories have a fix that the port lacks:
#
#   UI/Android/check-advisories.py [<version, branch or commit>...]
#
# Looks at the latest release, the newest prerelease and origin/android, or at what it's given. Needs gh, the network,
# and a clone with its whole history. It changes no branch or tag.
#
# An advisory names the commits that fix it, or only the release that has the fix. Upstream's releases come from
# branches of their own, with commits picked from the master that the port merges. So a release's fix counts as missing
# until the port has every commit of that release: this can report an advisory whose own fix is there already, but
# doesn't pass over one. To help tell, it lists the missing commits that change the files that the advisory names.

import base64
import functools
import re
import subprocess
import sys

REPOSITORY = "kleops9/ladybird-android"
UPSTREAM = "LadybirdBrowser/ladybird"
UPSTREAM_URL = f"https://github.com/{UPSTREAM}.git"
SEVERITIES = ["critical", "high", "medium", "low"]
MAXIMUM_LISTED = 8


def run(*command):
    return subprocess.run(command, check=True, capture_output=True, text=True).stdout


def git(*arguments):
    return run("git", *arguments)


def api(path, query):
    return run("gh", "api", "--paginate", path, "--jq", query).splitlines()


def version_key(version):
    return [int(part) for part in version.lstrip("v").split(".")]


def parse_fix(text):
    """The commits that an advisory's "patched versions" names or, without any, the release."""
    release = re.search(r"\b\d{4}\.\d+\.\d+\b", text)
    # A hash of digits alone would be a pull request's number or a date.
    commits = [word for word in re.findall(r"\b[0-9a-f]{7,40}\b", text) if re.search("[a-f]", word)]
    return commits, release and release[0]


def picked_from(message):
    return re.findall(r"\(cherry picked from commit ([0-9a-f]{40})\)", message)


def missing_commits(commits, has_commit, has_subject):
    """Those of a release's commits, as (hash, subject, message), that the port has neither merged nor picked."""
    # A picked commit mostly says which one it was, but some don't, or name one that changed again before it got into
    # master. Then the subject tells.
    return [
        (commit, subject)
        for commit, subject, message in commits
        if not any(map(has_commit, [commit, *picked_from(message)])) and not has_subject(subject)
    ]


class Port:
    """What a version of the port has."""

    def __init__(self, name, revision):
        self.name = name
        self.revision = revision
        self.commits = set(git("rev-list", revision).split())
        # Upstream's older commits are in every version, so their subjects needn't be read.
        log = git("log", "--since=1 year ago", "--format=%s%x00%b%x01", revision).split("\x01")
        self.subjects = {entry.split("\0")[0].strip() for entry in log}
        self.commits.update(origin for entry in log for origin in picked_from(entry))

    def has_commit(self, commit):
        if len(commit) == 40:
            return commit in self.commits
        return any(known.startswith(commit) for known in self.commits)

    @functools.cache
    def missing_from_release(self, tag_commit):
        log = git("log", "--no-merges", "--format=%H%x00%s%x00%b%x01", tag_commit, "--not", self.revision).split("\x01")
        commits = [entry.strip("\n").split("\0") for entry in log if entry.strip("\n")]
        return missing_commits(commits, self.has_commit, self.subjects.__contains__)

    def missing(self, commits, tag_commit):
        if commits:
            return [(commit, "") for commit in commits if not self.has_commit(commit)]
        return self.missing_from_release(tag_commit)


def upstream_releases():
    """The commit of each of upstream's tags. A tag's own object comes first, and then the commit that it names."""
    lines = git("ls-remote", "--tags", UPSTREAM_URL).splitlines()
    return {ref.removeprefix("refs/tags/").removesuffix("^{}"): commit for commit, ref in map(str.split, lines)}


@functools.cache
def changed_files(commit):
    return set(git("show", "--no-renames", "--format=", "--name-only", commit).split("\n")) - {""}


def related(missing, description):
    return [
        f"{commit[:11]} {subject}"
        for commit, subject in missing
        if any(file in description for file in changed_files(commit))
    ]


def ports_to_check(names):
    if names:
        return [(name, f"v{name}" if re.fullmatch(r"\d+(\.\d+){2,3}", name) else name) for name in names]
    query = ".[] | select(.draft | not) | [.tag_name, .prerelease] | @tsv"
    releases = [line.split() for line in api(f"repos/{REPOSITORY}/releases?per_page=100", query)]
    releases = [(tag, state == "true") for tag, state in releases if re.fullmatch(r"v\d+(\.\d+){2,3}", tag)]
    stable = max((tag for tag, prerelease in releases if not prerelease), key=version_key)
    newest = max((tag for tag, _ in releases), key=version_key)
    ports = [(f"{stable[1:]} (latest release)", stable)]
    if newest != stable:
        ports.append((f"{newest[1:]} (prerelease)", newest))
    return ports + [("android", "origin/android")]


def main():
    if git("rev-parse", "--is-shallow-repository").strip() == "true":
        sys.exit("The clone lacks history. Run: git fetch --unshallow origin")
    names = ports_to_check(sys.argv[1:])
    git("fetch", "--quiet", "--tags", "origin")
    ports = [Port(name, git("rev-parse", "--verify", f"{revision}^{{commit}}").strip()) for name, revision in names]

    query = '.[] | [.ghsa_id, .severity, .published_at[:10], (.summary | gsub("\\\\s+"; " ")), ([.vulnerabilities[].patched_versions] | join(" ")), (.description | @base64)] | join("\\u0001")'
    path = f"repos/{UPSTREAM}/security-advisories?state=published&per_page=100"
    advisories = [line.split("\x01") for line in api(path, query)]
    advisories.sort(key=lambda advisory: (SEVERITIES.index(advisory[1]) if advisory[1] in SEVERITIES else -1, advisory[2]))
    tags = upstream_releases()
    fixes = {advisory[0]: parse_fix(advisory[4]) for advisory in advisories}
    needed = {tags[release] for commits, release in fixes.values() if not commits and release in tags}
    git("fetch", "--quiet", "--no-tags", "--no-write-fetch-head", UPSTREAM_URL, *sorted(needed))

    open_count = 0
    unclear = []
    for identifier, severity, published, summary, _, description in advisories:
        commits, release = fixes[identifier]
        if not commits and release not in tags:
            unclear.append(f"{identifier} ({severity}, {published}): {summary}")
            continue
        missing = [port.missing(commits, tags.get(release)) for port in ports]
        if not any(missing):
            continue
        open_count += 1
        print(f"{identifier} ({severity}, {published}): {summary}")
        print(f"  Fixed upstream in {', '.join(commits) or release}.")
        for port, lacks in zip(ports, missing):
            if not lacks:
                print(f"  {port.name}: has the fix.")
            elif commits:
                print(f"  {port.name}: LACKS the fix.")
            else:
                print(f"  {port.name}: MAY LACK the fix, as it lacks {len(lacks)} of the release's commits.")
                lines = related(lacks, base64.b64decode(description).decode())
                for line in lines[:MAXIMUM_LISTED]:
                    print(f"    {line}")
                if len(lines) > MAXIMUM_LISTED:
                    print(f"    and {len(lines) - MAXIMUM_LISTED} more")
                if not lines:
                    print("    None of them changes a file that the advisory names.")
        print()
    print(f"{len(advisories)} advisories, {open_count} with a fix that may be missing.")
    if unclear:
        print("These don't say which commit or release has the fix:")
        for line in unclear:
            print(f"  {line}")


if __name__ == "__main__":
    main()
