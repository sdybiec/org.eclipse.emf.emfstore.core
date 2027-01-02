#!/usr/bin/env python3
# Copyright (c) 2026 Contributors to this EMFStore fork.
# All rights reserved. This program and the accompanying materials
# are made available under the terms of the Eclipse Public License v1.0
# which accompanies this distribution, and is available at
# http://www.eclipse.org/legal/epl-v10.html
#
# Contributors: see the git history
"""Runs the scenario harness of 1.9.0 and the fork in turn and keeps every measured round.

Usage: run.py PREPARED RESULTS.json [options], with the directory prepare.sh made.

Each run is a new JVM with an empty workspace and server. It does one round to warm up, which is
not kept, and then the measured ones. The two versions alternate, and the one that goes first
changes, so that a slow spell of the machine doesn't hit only one of them.
"""
import argparse
import json
import os
import platform
import subprocess
import sys
import tempfile
import time

HARNESS = "tests/org.eclipse.emf.emfstore.performance.test"
VERSIONS = ("baseline", "fork")


def launcher(checkout):
    with open(os.path.join(checkout, HARNESS, "target/work/configuration/config.ini")) as f:
        text = f.read().replace("\\:", ":")
    jars = [e.split("file:")[1].split("@")[0].strip() for e in text.split(",") if "file:" in e]
    return next(j for j in jars if "/org.eclipse.equinox.launcher" in j and "source" not in j
                and "launcher.gtk" not in j)


def test_properties(target, folder, day):
    """The file that names the test to run, which for the regatta day is a changed copy."""
    path = os.path.join(target, "surefire.properties")
    if not day:
        return path
    with open(path) as f:
        text = f.read()
    path = os.path.join(folder, "surefire.properties")
    with open(path, "w") as f:
        f.write(text.replace("ScenarioPerformanceTest", "RegattaDayTest"))
    return path


def run(args, version, number, work):
    checkout = os.path.join(args.prepared, version)
    target = os.path.join(checkout, HARNESS, "target")
    folder = os.path.join(work, "%s-%d" % (version, number))
    for name in ("home", "tmp", "configuration"):
        os.makedirs(os.path.join(folder, name))
    with open(os.path.join(target, "work/configuration/config.ini")) as f:
        config = f.read()
    with open(os.path.join(folder, "configuration/config.ini"), "w") as f:
        f.write(config)
    settings = {"label": version, "profile": args.profile, "elements": args.elements, "output": folder,
                "repetitions": args.repetitions, "largeMergeRepetitions": args.large, "batches": args.batches}
    command = (["xvfb-run", "-a", "java", "-Xms" + args.heap, "-Xmx" + args.heap,
                "-Duser.home=" + os.path.join(folder, "home"), "-Djava.io.tmpdir=" + os.path.join(folder, "tmp")] +
               ["-Demfstore.perf.%s=%s" % s for s in settings.items()] +
               ["-jar", launcher(checkout), "-data", os.path.join(folder, "data"),
                "-dev", "file:" + os.path.join(target, "work/dev.properties"),
                "-install", os.path.join(target, "work"), "-configuration", os.path.join(folder, "configuration"),
                "-application", "org.eclipse.tycho.surefire.osgibooter.uitest",
                "-testproperties", test_properties(target, folder, args.day), "-nouithread"])
    log = os.path.join(folder, "log")
    with open(log, "w") as f:
        code = subprocess.run(command, stdout=f, stderr=subprocess.STDOUT, cwd=os.path.join(checkout, HARNESS)).returncode
    path = os.path.join(folder, "scenarios-%s-%s.json" % (version, args.profile))
    if code or not os.path.exists(path):
        sys.exit("%s ended with %d, see %s" % (version, code, log))
    with open(path) as f:
        return json.load(f)


def machine():
    with open("/proc/cpuinfo") as f:
        cpu = next((l.split(":")[1].strip() for l in f if l.startswith("model name")), "unknown")
    with open("/proc/meminfo") as f:
        memory = int(f.readline().split()[1]) // 1024 // 1024
    java = subprocess.run(["java", "-version"], capture_output=True, text=True).stderr
    return {"cpu": cpu, "cores": os.cpu_count(), "memoryGiB": memory, "kernel": platform.release(),
            "java": next(l for l in java.splitlines() if "version" in l)}


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("prepared", type=os.path.abspath)
    parser.add_argument("results")
    parser.add_argument("--profile", default="lan", help="lan (no delay), wan (50 ms, 1 MB/s) or slow (200 ms, 128 KB/s)")
    parser.add_argument("--elements", type=int, default=1000)
    parser.add_argument("--runs", type=int, default=5, help="JVMs of each version")
    parser.add_argument("--repetitions", type=int, default=3, help="measured rounds of each JVM")
    parser.add_argument("--large", type=int, default=1, help="how many of them include the merges of 1,000 changes")
    parser.add_argument("--day", action="store_true", help="run the regatta day instead of the single scenarios")
    parser.add_argument("--batches", type=int, default=90, help="batches of results on a regatta day")
    parser.add_argument("--heap", default="4g")
    parser.add_argument("--work", help="where to keep workspaces and logs (default: a new temporary folder)")
    args = parser.parse_args()
    work = tempfile.mkdtemp(prefix="scenarios-", dir=args.work)
    commits = {}
    for version in VERSIONS:
        with open(os.path.join(args.prepared, version + ".commit")) as f:
            commits[version] = f.read().strip()
    results = {"settings": {k: v for k, v in vars(args).items() if k not in ("prepared", "results", "work")},
               "commits": commits, "machine": machine(), "runs": []}
    for number in range(args.runs):
        for version in VERSIONS if number % 2 == 0 else VERSIONS[::-1]:
            start = time.time()
            results["runs"].append({"version": version, "run": number, "result": run(args, version, number, work)})
            print("%s run %d: %.0f s" % (version, number, time.time() - start), flush=True)
            with open(args.results, "w") as f:
                json.dump(results, f, indent=1)
    print("files: " + work)


if __name__ == "__main__":
    main()
