#!/usr/bin/env python3
# Copyright (c) 2026 Contributors to this EMFStore fork.
# All rights reserved. This program and the accompanying materials
# are made available under the terms of the Eclipse Public License v1.0
# which accompanies this distribution, and is available at
# http://www.eclipse.org/legal/epl-v10.html
#
# Contributors: see the git history
"""Prints the results of run.py as Markdown tables.

Usage: report.py RESULTS.json [RESULTS.json ...]

Times are the median, lowest and highest of all measured rounds. Where the two ranges overlap, the run
shows no clear difference, and the row says so.
"""
import json
import sys
from statistics import median


def number(value):
    return "{:,.0f}".format(value) if value >= 100 else "%.1f" % value


def times(values):
    return "%s (%s–%s)" % tuple(number(v) for v in (median(values), min(values), max(values)))


def report(path):
    with open(path) as f:
        data = json.load(f)
    s, m = data["settings"], data["machine"]
    day = "A regatta day with %d batches, " % s["batches"] if s.get("day") else ""
    print("## {}{:,} elements, {} profile\n".format(day, s["elements"], s["profile"]))
    print("%d JVMs of each version, %d measured rounds each; %d cores (%s), %d GB, %s heap; 1.9.0 harness %s, fork %s\n" % (
        s["runs"], s["repetitions"], m["cores"], m["cpu"], m["memoryGiB"], s["heap"],
        data["commits"]["baseline"][:7], data["commits"]["fork"][:7]))
    values = {}
    for run in data["runs"]:
        for scenario, measured in run["result"]["scenarios"].items():
            entry = values.setdefault(scenario, {}).setdefault(run["version"], {})
            for key, value in measured.items():
                entry.setdefault(key, []).extend(value if isinstance(value, list) else [value])
    print("| Scenario | 1.9.0, ms | Fork, ms | Fork / 1.9.0 | Round trips | KB sent and received | MB allocated, whole JVM |")
    print("|---|---:|---:|---:|---:|---:|---:|")
    for scenario, by in values.items():
        b, f = by.get("baseline"), by.get("fork")
        if not b or not f:
            continue
        overlap = min(b["millis"]) <= max(f["millis"]) and min(f["millis"]) <= max(b["millis"])
        size = lambda v: median(x + y for x, y in zip(v["bytesUp"], v["bytesDown"])) / 1e3
        print("| %s | %s | %s | %.2f%s | %d → %d | %s → %s | %s → %s |" % (
            scenario, times(b["millis"]), times(f["millis"]), median(f["millis"]) / median(b["millis"]),
            ", ranges overlap" if overlap else "", median(b["roundTrips"]), median(f["roundTrips"]),
            number(size(b)), number(size(f)),
            number(median(b["allocatedBytesJvm"]) / 1e6), number(median(f["allocatedBytesJvm"]) / 1e6)))
    if s.get("day"):
        sizes = [median(r["result"]["serverBytes"] for r in data["runs"] if r["version"] == v) / 1e6
                 for v in ("baseline", "fork")]
        print("\nThe project's files on the server: %s MB on 1.9.0, %s MB on the fork.\n" % tuple(number(n) for n in sizes))
        return
    kept = [median(values["checkout"][v]["retainedBytes"]) / 1e6 for v in ("baseline", "fork")]
    print("\nMemory kept after a checkout: %s MB on 1.9.0, %s MB on the fork.\n" % tuple(number(k) for k in kept))


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    for argument in sys.argv[1:]:
        report(argument)
