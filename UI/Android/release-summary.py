#!/usr/bin/env python3
#
# Copyright (c) 2026, the Ladybird developers.
#
# SPDX-License-Identifier: BSD-2-Clause
#
# Writes what the version in version.properties would release, in Markdown, for whoever approves it in release.yml: its
# notes, the commits since the last version on GitHub, and apart from them the changes to the parts that matter most for
# the safety of the app and its releases. Needs the repository's history and tags.
#
# Exits with 3 if the version was released already, and with 1 if a newer one was.

import html
import pathlib
import re
import subprocess
import sys

GITHUB = "https://github.com/kleops9/ladybird-android"
SCRIPT_DIR = pathlib.Path(__file__).resolve().parent
# GitHub shows no summary over 1 MiB.
MAXIMUM_ROWS = 1500

SENSITIVE = {
    "GitHub's workflows and settings (.github)": [".github"],
    "Release scripts and the app's build": [
        "UI/Android/*.sh",
        "UI/Android/*.py",
        "UI/Android/*.gradle.kts",
        "UI/Android/gradle.properties",
        "UI/Android/proguard-rules.pro",
        "UI/Android/fdroid-config.yml",
    ],
    "Dependencies": [
        ":(glob)**/Cargo.toml",
        ":(glob)**/Cargo.lock",
        ":(glob)**/vcpkg.json",
        "vcpkg-configuration.json",
        "Meta/CMake/vcpkg",
        "Meta/Utils/build_vcpkg.py",
        "rust-toolchain.toml",
        "UI/Android/build.gradle.kts",
        "UI/Android/settings.gradle.kts",
        "UI/Android/gradle",
        "UI/Android/gradlew",
    ],
    "Sandboxing and permissions": [
        "Libraries/LibSandbox",
        ":(glob)Services/**/*Sandbox*",
        ":(glob)Libraries/LibWebView/*Isolated*",
        ":(glob)UI/Android/src/main/**/*Isolated*",
        "UI/Android/src/main/AndroidManifest.xml",
    ],
    "Networking and encryption": [
        "Libraries/LibCrypto",
        "Libraries/LibDNS",
        "Libraries/LibFetch",
        "Libraries/LibHTTP",
        "Libraries/LibRequests",
        "Libraries/LibWebSocket",
        "Services/RequestServer",
        "UI/Android/src/main/res/raw/ct_logs.cnf",
    ],
}


def git(*arguments):
    return subprocess.run(["git", *arguments], cwd=SCRIPT_DIR.parent.parent, check=True, capture_output=True, text=True).stdout


def version_key(version):
    parts = [int(part) for part in version.split(".")]
    return parts + [0] * (4 - len(parts))


def commits(*arguments):
    """The hash and the subject of each commit that git log lists."""
    return [line.split(" ", 1) for line in git("log", "--format=%H %s", *arguments).splitlines()]


def commit_list(rows):
    # As HTML, so that nothing in a commit's subject is taken for Markdown.
    items = [
        f'<li><a href="{GITHUB}/commit/{commit}"><code>{commit[:10]}</code></a> {html.escape(subject)}</li>'
        for commit, subject in rows[:MAXIMUM_ROWS]
    ]
    if len(rows) > MAXIMUM_ROWS:
        items.append(f"<li>and {len(rows) - MAXIMUM_ROWS} more</li>")
    return "<ul>" + "".join(items) + "</ul>"


def details(title, content):
    return f"<details><summary>{html.escape(title)}</summary>{content}</details>\n"


def plural(count, noun):
    return f"{count} {noun}" + ("" if count == 1 else "s")


def main():
    version = re.search(r"^version=(.*)$", (SCRIPT_DIR / "version.properties").read_text(), re.MULTILINE).group(1)
    released = sorted(
        (tag[1:] for tag in git("tag", "--list", "v*").split() if re.fullmatch(r"v\d+(\.\d+){2,3}", tag)), key=version_key
    )
    if version in released:
        print(f"Version {version} was released already, so there's nothing to release.")
        return 3
    previous = released[-1]
    if version_key(version) < version_key(previous):
        print(f"Version {version} is lower than {previous}, which was released. Android wouldn't install it over that.")
        return 1

    head = git("rev-parse", "HEAD").strip()
    span = f"v{previous}..{head}"
    notes = subprocess.run([SCRIPT_DIR / "release.sh", "notes"], check=True, capture_output=True, text=True).stdout.strip()

    # A merge of upstream brings its second parent's commits. The rest are the port's own.
    upstream = set()
    for line in git("log", "--merges", "--format=%H %P %s", "--grep=^Merge upstream Ladybird", span).splitlines():
        merge, first, second = line.split(" ")[:3]
        upstream.update(git("rev-list", f"{first}..{second}").split())
    # Merges too, as one can change more than the commits it brings.
    everything = commits(span)
    own = [row for row in everything if row[0] not in upstream]
    from_upstream = [row for row in everything if row[0] in upstream]

    print(f"# Vedalia {version}\n")
    print(f"Built from [`{head[:10]}`]({GITHUB}/commit/{head}). The last version on GitHub is {previous}. ", end="")
    print(f"[Everything that changed since then]({GITHUB}/compare/v{previous}...{head})\n")
    print("**Nothing is public yet.** The first approval (`sign-draft`) signs the APK and makes a draft release, which")
    print("only people with write access to the repository see. The second one (`publish-prerelease`) makes it a prerelease,")
    print("with the same APK.\n")
    print("## Release notes\n")
    print(notes or "**There are none.**")

    print("\n## Changes to look at\n")
    print("| Part | Files | Commits | Of the port |")
    print("|-|-|-|-|")
    sections = []
    for title, paths in SENSITIVE.items():
        files = git("diff", "--name-status", "--no-renames", f"v{previous}", head, "--", *paths).splitlines()
        rows = commits(span, "--", *paths)
        own_rows = [row for row in rows if row[0] not in upstream]
        print(f"| {title} | {len(files)} | {len(rows)} | {len(own_rows)} |")
        if not files and not rows:
            continue
        file_list = "<pre>" + html.escape("\n".join(files[:MAXIMUM_ROWS])) + "</pre>"
        upstream_rows = [row for row in rows if row[0] in upstream]
        content = file_list
        if own_rows:
            content += "The port's commits:" + commit_list(own_rows)
        if upstream_rows:
            content += "Upstream's commits:" + commit_list(upstream_rows)
        sections.append(details(f"{title}: {plural(len(files), 'file')}, {plural(len(rows), 'commit')}", content))
    print("\n" + "\n".join(sections))

    print("## Commits\n")
    print(details(f"{plural(len(own), 'commit')} of the port", commit_list(own)))
    print(details(f"{plural(len(from_upstream), 'commit')} from upstream", commit_list(from_upstream)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
