#!/usr/bin/env python3
# Copyright (c) 2026 Contributors to this EMFStore fork.
# All rights reserved. This program and the accompanying materials
# are made available under the terms of the Eclipse Public License v1.0
# which accompanies this distribution, and is available at
# http://www.eclipse.org/legal/epl-v10.html
#
# Contributors: see the git history
"""Compares scenario results of the 1.9.0 baseline and the fork.

Usage: compare.py BASELINE.json FORK.json [BASELINE.json FORK.json ...]

Each pair is one network profile, as written by ScenarioPerformanceTest.
Prints a Markdown report: times and allocation as a ratio of fork to
baseline, round trips, bytes and connections as plain counts. The ratios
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


def report(base, fork):
    lines = []
    lines.append("### %s profile (%d elements, %d repetitions)" % (
        fork["profile"], fork["elements"], fork["repetitions"]))
    lines.append("")
    lines.append("| Scenario | Time 1.9.0 | Time fork | Ratio | Round trips | Connections | Bytes | Allocated | Ratio |")
    lines.append("|---|---|---|---|---|---|---|---|---|")
    for name, f in fork["scenarios"].items():
        b = base["scenarios"].get(name)
        if b is None:
            lines.append("| %s | – | %.0f ms | – | %d | %d | %s | %s | – |" % (
                name, f["medianMillis"], f["roundTrips"], f["connections"],
                kilobytes(f["bytesUp"] + f["bytesDown"]), megabytes(f["allocatedBytes"])))
            continue
        lines.append("| %s | %.0f ms | %.0f ms | %s | %d → %d | %d → %d | %s → %s | %s → %s | %s |" % (
            name, b["medianMillis"], f["medianMillis"], ratio(f["medianMillis"], b["medianMillis"]),
            b["roundTrips"], f["roundTrips"], b["connections"], f["connections"],
            kilobytes(b["bytesUp"] + b["bytesDown"]), kilobytes(f["bytesUp"] + f["bytesDown"]),
            megabytes(b["allocatedBytes"]), megabytes(f["allocatedBytes"]),
            ratio(f["allocatedBytes"], b["allocatedBytes"])))
    b = base["scenarios"].get("checkout", {}).get("retainedBytes")
    f = fork["scenarios"].get("checkout", {}).get("retainedBytes")
    if b is not None and f is not None:
        lines.append("")
        lines.append("Memory kept after a checkout: %s on 1.9.0, %s on the fork (%s)." % (
            kilobytes(b), kilobytes(f), ratio(f, b)))
    lines.append("")
    return "\n".join(lines)


def main(args):
    if not args or len(args) % 2:
        sys.exit(__doc__)
    out = ["## Fork against 1.9.0", "",
           "Medians of the measured rounds; counts are the maximum over the rounds. "
           "A ratio below 1 means the fork is faster or allocates less.", ""]
    for i in range(0, len(args), 2):
        out.append(report(load(args[i]), load(args[i + 1])))
    print("\n".join(out))


if __name__ == "__main__":
    main(sys.argv[1:])
