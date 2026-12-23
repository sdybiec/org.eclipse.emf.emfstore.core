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

Each cell is the median of the trials; times also show the lowest and highest.
Where the ranges of two stores overlap, the run shows no difference.
"""
import json
import sys
from statistics import median


def number(value):
    return "%.0f" % value if value >= 100 else "%.1f" % value


def millis(values):
    return "%s (%s–%s)" % tuple(number(v) for v in (median(values), min(values), max(values)))


def kilobytes(values):
    return "%.1f" % (median(values) / 1e3)


def megabytes(values):
    return "%.1f" % (median(values) / 1e6)


def count(values):
    return "%g" % round(median(values), 1)


TABLES = (("Time in ms: median (range)", "millis", millis), ("95th percentile in ms", "p95", count),
          ("Longest in ms", "max", count), ("Syncs per second", "syncsPerSecond", count),
          ("Retries, all users", "retries", count), ("Round trips", "roundTrips", count),
          ("Sent and received in KB", "bytes", kilobytes), ("Allocated by the client in MB", "allocated", megabytes),
          ("Client CPU in ms", "clientCpuMillis", count), ("Server CPU in ms", "serverCpuMillis", count),
          ("Live heap in MB", "heap", megabytes), ("Server disk growth in KB", "disk", kilobytes))


def report(path):
    with open(path) as f:
        data = json.load(f)
    s = data["settings"]
    print("## %s\n" % path.rsplit("/", 1)[-1].removesuffix(".json"))
    print("%d elements, %d trials, %s%s\n" % (
        s["elements"], s["trials"],
        "%d ms round trip, %d KB/s each way" % (2 * s["delay"], s["bandwidth"] / 1000) if s["delay"] else
        "no network delay", ", %d users, %d ms between a user's syncs" % (s["users"], s["pause"]) if s["users"] else ""))
    stores = [x for x in s["stores"].split(",")]
    values = {}
    for trial in data["trials"]:
        if "failed" in trial:
            print("- **Failed:** %s, trial %d: %s" % (trial["store"], trial["trial"], trial["failed"]))
            continue
        for scenario, measured in trial["measured"].items():
            if "up" in measured:
                measured["bytes"] = measured["up"] + measured["down"]
            for metric, value in measured.items():
                values.setdefault((metric, scenario), {}).setdefault(trial["store"], []).append(value)
    for store in stores:
        order = sorted({o for t in data["trials"] if t["store"] == store for o in t.get("orderDiffers", ())})
        if order:
            print("- %s: clients held a list in a different order after %s" % (store, "; ".join(order)))
    contents = {tuple(v) for m, v in ((m, set(sum(by.values(), []))) for (m, sc), by in values.items()
                                      if sc == "content")}
    if contents:
        print("- content after the same edits: %s\n" % (
            "identical in all stores" if all(len(c) == 1 for c in contents) else "**differs between stores**"))
    for title, metric, show in TABLES:
        rows = [(scenario, by) for (m, scenario), by in values.items() if m == metric]
        if not rows:
            continue
        print("\n**%s**\n\n| Scenario | %s |\n|---|%s" % (title, " | ".join(stores), "---:|" * len(stores)))
        for scenario, by in rows:
            print("| %s | %s |" % (scenario, " | ".join(show(by[x]) if x in by else "–" for x in stores)))
    print()


for name in sys.argv[1:]:
    report(name)
