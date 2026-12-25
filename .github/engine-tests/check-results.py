#!/usr/bin/env python3
"""Tells the known failures of the engine tests from new ones.

check-results.py RESULTS.xml [KNOWN_FAILURES.toml]

RESULTS.xml is what ctest --output-junit wrote, with the whole output of failed tests (--test-output-size-failed).
Writes a summary in Markdown, and exits with 1 if anything failed that known-failures.toml doesn't list. When in doubt,
as when a test crashed or its output doesn't account for every failure, the failure is a new one.
"""

import re
import sys
import tomllib
import xml.etree.ElementTree
from pathlib import Path

def libweb_failures(output: str) -> set[str] | None:
    # The runner ends with the counts, and then a line for each page that didn't pass.
    summary = re.search(r"^Pass: \d+, Fail: (\d+), Skipped: \d+, Timeout: (\d+), Crashed: (\d+)$", output, re.M)
    if not summary or re.search(r"^Halted; ", output, re.M):
        return None
    failures = re.findall(r"^(?:Fail|Timeout|Crashed): (?:\(run \d+/\d+\) )?(\S+)$", output[summary.end() :], re.M)
    return set(failures) if len(failures) == sum(map(int, summary.groups())) else None


def libtest_failures(output: str) -> set[str] | None:
    failures = re.findall(r"^Failed test '(.+)' in \d+ms", output, re.M)
    # Says "didn't finish" instead if a test crashed or was cut short.
    counts = re.findall(r"^Out of \d+ tests, \d+ passed and (\d+) failed\.$", output, re.M)
    # A binary with several suites runs each in a process of its own, and one that crashed counts nothing.
    suites = re.findall(r"^(?:Suite '.+' exited with|Cannot run suite|Out of \d+ tests, .* didn't finish)", output, re.M)
    if len(failures) != sum(map(int, counts)) or len(suites) > len(counts):
        return None
    return set(failures)


def rust_failures(output: str) -> set[str] | None:
    failures = re.findall(r"^test (\S+)(?: - .+)? \.\.\. FAILED$", output, re.M)
    counted = sum(map(int, re.findall(r"^test result: FAILED\. \d+ passed; (\d+) failed", output, re.M)))
    # Without --no-fail-fast, Cargo leaves out the crates after the first that failed. With it, it counts them at the end.
    ran_every_crate = re.search(r"^error: \d+ targets? failed:", output, re.M)
    if len(failures) != counted or not ran_every_crate or re.search(r"\(signal: |could not compile", output):
        return None
    return set(failures)


def failed_cases(output: str) -> set[str] | None:
    """The cases that failed in a test, or None if its output doesn't tell all of them."""
    if re.search(r"^test result: ", output, re.M):
        return rust_failures(output)
    if re.search(r"^Pass: \d+, Fail: ", output, re.M):
        return libweb_failures(output)
    return libtest_failures(output)


def main() -> int:
    known_path = Path(sys.argv[2]) if len(sys.argv) > 2 else Path(__file__).with_name("known-failures.toml")
    known = {}
    for entry in tomllib.loads(known_path.read_text()).get("failure", []):
        for key in ("test", "reason", "link"):
            if not entry.get(key):
                sys.exit(f"{known_path}: an entry has no {key}: {entry}")
        known[entry["test"], entry.get("case")] = entry

    tests = xml.etree.ElementTree.parse(sys.argv[1]).getroot().findall("testcase")
    if not tests:
        sys.exit("No test ran.")

    ran, new, seen, skipped, passed = set(), [], set(), [], 0
    for test in tests:
        name, status = test.get("name"), test.get("status")
        if status == "run":
            ran.add(name)
            passed += 1
            continue
        if status == "disabled":
            skipped.append(name)
            continue
        problem = test.find("failure") if status == "fail" else test.find("skipped")
        message = problem.get("message", "") if problem is not None else status
        if status == "notrun" and message.startswith("SKIP_"):
            skipped.append(name)
            continue
        ran.add(name)
        # A crash, a timeout or a test that couldn't start can hide other failures.
        if status != "fail" or message != "Failed":
            new.append((name, None, message))
            continue
        cases = failed_cases(test.findtext("system-out", ""))
        for case in sorted(cases) if cases else [None]:
            if (name, case) in known or (name, None) in known:
                seen.add((name, case) if (name, case) in known else (name, None))
            else:
                new.append((name, case, "Failed" if case else "Failed, and its output doesn't tell every case"))

    def label(name: str, case: str | None) -> str:
        return f"`{name}`" + (f": `{case}`" if case else "")

    print(f"### {'New failures' if new else 'No new failures'}\n")
    print(f"{passed} of {len(tests)} tests passed" + (f", {len(skipped)} skipped: {', '.join(skipped)}" if skipped else ""))
    if new:
        print("\n| New failure | What happened |\n|-|-|")
        for name, case, message in new:
            print(f"| {label(name, case)} | {message} |")
    if known:
        print("\n| Known failure | This time | Why |\n|-|-|-|")
        for (name, case), entry in known.items():
            if (name, case) in seen:
                result = "failed"
            elif name not in ran:
                result = "**didn't run**"
            elif (name, None) in {(n, c) for n, c, _ in new}:
                result = "can't be told"
            elif entry.get("sometimes"):
                result = "passed, as it does at times"
            else:
                result = "**passes now: remove it from known-failures.toml**"
            print(f"| {label(name, case)} | {result} | {' '.join(entry['reason'].split())} ([link]({entry['link']})) |")
    return 1 if new else 0


if __name__ == "__main__":
    sys.exit(main())
