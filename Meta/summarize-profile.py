#!/usr/bin/env python3
# Turns `perf script` output on stdin into folded stacks, and prints the functions that take the most time.
import collections
import gzip
import re
import sys

folded_path = sys.argv[1]
HEADER = re.compile(r"^(\S.*?)\s+(\d+)\s*$")
FRAME = re.compile(r"^\s+[0-9a-f]+\s+(.*)\s+\((.*)\)$")


def shorten(name):
    name = re.sub(r"\+0x[0-9a-f]+$", "", name)
    return name if len(name) < 170 else name[:167] + "..."


stacks = collections.Counter()
thread = None
frames = []


def flush():
    global frames
    if thread and frames:
        stacks[(thread, tuple(reversed(frames)))] += 1
    frames = []


for line in sys.stdin:
    line = line.rstrip("\n")
    if not line:
        flush()
        thread = None
    elif match := FRAME.match(line):
        module = match.group(2).rsplit("/", 1)[-1]
        name = shorten(match.group(1))
        frames.append(f"{name} [{module}]")
    elif match := HEADER.match(line):
        flush()
        thread = match.group(1).strip()
flush()

with gzip.open(folded_path, "wt") as file:
    for (thread, stack), count in stacks.most_common():
        file.write(";".join([thread, *(frame.replace(";", ":") for frame in stack)]) + f" {count}\n")

threads = collections.Counter()
for (thread, _), count in stacks.items():
    threads[thread] += count
total = sum(threads.values())
print(f"{total} samples")
for thread, count in threads.most_common(25):
    print(f"  {100 * count / total:5.1f}% {thread}")

busiest = threads.most_common(1)[0][0]
own, inclusive, modules = collections.Counter(), collections.Counter(), collections.Counter()
for (thread, stack), count in stacks.items():
    if thread != busiest:
        continue
    own[stack[-1]] += count
    modules[stack[-1].rsplit("[", 1)[-1].rstrip("]")] += count
    for frame in set(stack):
        inclusive[frame] += count
total = threads[busiest]
for title, counter, length in (("Modules", modules, 25), ("Own time", own, 120), ("Time with callees", inclusive, 220)):
    print(f"\n=== {title}, {busiest}")
    for name, count in counter.most_common(length):
        print(f"  {100 * count / total:5.2f}% {name}")
