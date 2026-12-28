#!/usr/bin/env python3
#
# Copyright (c) 2026, the Ladybird developers.
#
# SPDX-License-Identifier: BSD-2-Clause
#
# Prints the version of the newest prerelease on GitHub that weekly-release.yml may turn into the release: it was
# published at least 24 hours ago, is newer than the latest release, and its commit passed android-tests. Prints nothing
# if there is none. What it says about each prerelease goes to the standard error.
#
# With --security-release, it doesn't have to be 24 hours old: for a fix that is riskier to hold back than to release.

import argparse
import datetime
import json
import re
import subprocess
import sys

REPOSITORY = "kleops9/ladybird-android"
MINIMUM_AGE = datetime.timedelta(hours=24)
# GitHub Actions' own, which no other app can take.
GITHUB_ACTIONS_APP_ID = 15368


def api(path):
    return json.loads(subprocess.run(["gh", "api", f"repos/{REPOSITORY}/{path}"], check=True, capture_output=True).stdout)


def version_key(release):
    parts = [int(part) for part in release["tag_name"][1:].split(".")]
    return parts + [0] * (4 - len(parts))


def passed_tests(tag):
    # The commit that an annotated tag names, and not the tag itself.
    commit = api(f"commits/{tag}")["sha"]
    runs = api(f"commits/{commit}/check-runs?check_name=android-tests&filter=latest")["check_runs"]
    results = [run["conclusion"] for run in runs if run["app"]["id"] == GITHUB_ACTIONS_APP_ID]
    return bool(results) and all(result == "success" for result in results)


def choose(releases, now, passed_tests, minimum_age=MINIMUM_AGE):
    releases = [
        release for release in releases if not release["draft"] and re.fullmatch(r"v\d+(\.\d+){2,3}", release["tag_name"])
    ]
    latest = max((version_key(release) for release in releases if not release["prerelease"]), default=[0, 0, 0, 0])
    for release in sorted(releases, key=version_key, reverse=True):
        version = release["tag_name"][1:]
        if version_key(release) <= latest:
            break
        age = now - datetime.datetime.fromisoformat(release["published_at"].replace("Z", "+00:00"))
        if age < minimum_age:
            print(f"- {version} was published only {age.total_seconds() / 3600:.0f} hours ago.", file=sys.stderr)
        elif not passed_tests(release["tag_name"]):
            print(f"- {version}: its commit didn't pass `android-tests`.", file=sys.stderr)
        else:
            return version
    return None


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--security-release", action="store_true", help="take a prerelease of any age")
    minimum_age = datetime.timedelta(0) if parser.parse_args().security_release else MINIMUM_AGE
    now = datetime.datetime.now(datetime.timezone.utc)
    version = choose(api("releases?per_page=100"), now, passed_tests, minimum_age)
    if version:
        print(version)
    else:
        print("- No other prerelease is newer than the latest release.", file=sys.stderr)


if __name__ == "__main__":
    main()
