#!/usr/bin/env python3
# Copyright (c) 2026 Contributors to this EMFStore fork.
# All rights reserved. This program and the accompanying materials
# are made available under the terms of the Eclipse Public License v1.0
# which accompanies this distribution, and is available at
# http://www.eclipse.org/legal/epl-v10.html
#
# Contributors: see the git history
"""Compares two sets of scenario results, such as the 1.9.0 baseline and the fork.

Usage: compare.py BEFORE.json AFTER.json [BEFORE.json AFTER.json ...]

Each pair is one comparison, as written by ScenarioPerformanceTest, and is
named after the two runs' labels. Prints a Markdown report: times and
allocation as a ratio of after to before, round trips, bytes and
connections as plain counts. Allocation is shown twice: on the calling
thread, and in the whole JVM, which also counts helper threads and the
in-process server (results from before the JVM figure was recorded show
a dash). The ratios
are for tracking, not pass or fail: shared CI machines vary between runs,
which is why both builds run in the same job.
"""
import json
import sys


def load(path):
    with open(path) as f:
        return json.load(f)


def ratio(fork, base):
    if not base:
        return "–"
    value = fork / base
    return ("%.3f×" if value < 0.1 else "%.2f×") % value


def megabytes(n):
    return "%.1f MB" % (n / 1e6)


def kilobytes(n):
    return "%.1f KB" % (n / 1e3)


def jvm(scenario):
    return megabytes(scenario["allocatedBytesJvm"]) if "allocatedBytesJvm" in scenario else "–"


def name_of(result):
    """The run's label, with TED marked, as the harness records it."""
    name = result["label"]
    if result.get("transactional") and not name.endswith("-ted"):
        name += " (TED)"
    return name


def report(base, fork):
    lines = []
    lines.append("### %s against %s, %s profile (%d elements, %d repetitions)" % (
        name_of(fork), name_of(base), fork["profile"], fork["elements"], fork["repetitions"]))
    lines.append("")
    lines.append("| Scenario | Time %s | Time %s | Ratio | Round trips | Connections | Bytes "
                 "| Allocated, calling thread | Ratio | Allocated, whole JVM | Ratio |" % (name_of(base), name_of(fork)))
    lines.append("|---|---|---|---|---|---|---|---|---|---|---|")
    for name, f in fork["scenarios"].items():
        b = base["scenarios"].get(name)
        if b is None:
            lines.append("| %s | – | %.0f ms | – | %d | %d | %s | %s | – | %s | – |" % (
                name, f["medianMillis"], f["roundTrips"], f["connections"],
                kilobytes(f["bytesUp"] + f["bytesDown"]), megabytes(f["allocatedBytes"]),
                jvm(f)))
            continue
        lines.append("| %s | %.0f ms | %.0f ms | %s | %d → %d | %d → %d | %s → %s | %s → %s | %s | %s → %s | %s |" % (
            name, b["medianMillis"], f["medianMillis"], ratio(f["medianMillis"], b["medianMillis"]),
            b["roundTrips"], f["roundTrips"], b["connections"], f["connections"],
            kilobytes(b["bytesUp"] + b["bytesDown"]), kilobytes(f["bytesUp"] + f["bytesDown"]),
            megabytes(b["allocatedBytes"]), megabytes(f["allocatedBytes"]),
            ratio(f["allocatedBytes"], b["allocatedBytes"]),
            jvm(b), jvm(f),
            ratio(f["allocatedBytesJvm"], b["allocatedBytesJvm"])
            if "allocatedBytesJvm" in f and "allocatedBytesJvm" in b else "–"))
    if "serverBytes" in base and "serverBytes" in fork:
        lines.append("")
        lines.append("The project's files on the server: %s on %s, %s on %s." % (
            megabytes(base["serverBytes"]), name_of(base), megabytes(fork["serverBytes"]), name_of(fork)))
    b = base["scenarios"].get("checkout", {}).get("retainedBytes")
    f = fork["scenarios"].get("checkout", {}).get("retainedBytes")
    if b is not None and f is not None:
        lines.append("")
        lines.append("Memory kept after a checkout: %s on %s, %s on %s (%s)." % (
            kilobytes(b), name_of(base), kilobytes(f), name_of(fork), ratio(f, b)))
    lines.append("")
    return "\n".join(lines)


def main(args):
    if not args or len(args) % 2:
        sys.exit(__doc__)
    out = ["## Scenario comparison", "",
           "Medians of the measured rounds; counts are the maximum over the rounds. "
           "A ratio below 1 means the second run is faster or allocates less.", ""]
    for i in range(0, len(args), 2):
        out.append(report(load(args[i]), load(args[i + 1])))
    print("\n".join(out))


if __name__ == "__main__":
    main(sys.argv[1:])
