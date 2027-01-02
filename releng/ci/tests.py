#!/usr/bin/env python3
"""Splits the tests into jobs that run side by side.

  tests.py list                         names the jobs and what each of them runs
  tests.py matrix                       prints the names as JSON, for the workflow Build
  tests.py run JOB [MAVEN ARGUMENT...]  runs one of them, on installed bundles

The jobs come from the POMs, so a new test bundle or variant is picked up without a change here. The bundles in ALONE take
longest and get a job for each variant; all others share two jobs. `run` fails if one of the expected test runs is missing or
empty, because Maven doesn't. The installed bundles are those of `./mvnw -f releng/emfstore-parent/pom.xml install
-DskipTests -Dskip-scenarios=true`."""
import json
import pathlib
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
PARENT = ROOT / "releng/emfstore-parent/pom.xml"
TESTS = ROOT / "releng/org.eclipse.emf.emfstore.releng.tests/pom.xml"
NAMESPACE = {"m": "http://maven.apache.org/POM/4.0.0"}
ALONE = ["client.test", "server.test", "client.test.ui"]
VARIANTS = ["ted", "inmemory", "filebased"]
SWITCHES = {f"${{emfstore.tests.{variant}.skip}}": variant for variant in ["default", *VARIANTS]}
SWITCHES |= {"${skip-scenarios}": "default", "${skip-regatta-day}": "default", "${skip-scenarios-ted}": "default",
             "${skip-performance}": None}


def variant_of(element, inherited, where):
    """The variant whose switch skips a test run: "default" is the plain run, None one that is only started by hand."""
    for name in ("skip", "skipTests"):
        switch = element.findtext(f"m:configuration/m:{name}", None, NAMESPACE)
        if switch is not None:
            if switch.strip() not in SWITCHES:
                sys.exit(f"{where} has an unknown switch: {switch.strip()}")
            return SWITCHES[switch.strip()]
    return inherited


def may_be_empty(plugin):
    return plugin.findtext("m:configuration/m:failIfNoTests", "true", NAMESPACE).strip() == "false"


def test_runs():
    """Yields each test run as (bundle, variant, id of the execution, whether it may be empty)."""
    for module in ET.parse(TESTS).iterfind("m:modules/m:module", NAMESPACE):
        directory = (TESTS.parent / module.text).resolve()
        pom = ET.parse(directory / "pom.xml").getroot()
        if pom.findtext("m:packaging", None, NAMESPACE) != "eclipse-test-plugin":
            continue
        bundle = directory.name
        plain, empty = "default", False
        for plugin in pom.iterfind("m:build/m:plugins/m:plugin", NAMESPACE):
            if plugin.findtext("m:artifactId", None, NAMESPACE) != "tycho-surefire-plugin":
                continue
            plain, empty = variant_of(plugin, "default", bundle), may_be_empty(plugin)
            for execution in plugin.iterfind("m:executions/m:execution", NAMESPACE):
                name = execution.findtext("m:id", None, NAMESPACE)
                yield bundle, variant_of(execution, plain, f"{name} in {bundle}"), name, empty
        yield bundle, plain, "default-test", empty


def jobs():
    result = {}
    for bundle, variant, execution, empty in test_runs():
        if variant is None:
            continue
        short = bundle.removeprefix("org.eclipse.emf.emfstore.")
        if short in ALONE:
            job = f"{short} {'plain' if variant == 'default' else variant}"
        else:
            job = "others plain" if variant == "default" else "others variants"
        result.setdefault(job, []).append((bundle, variant, execution, empty))
    return result


def missing(expected, output):
    """Says which of the expected test runs didn't run a test, according to the lines of Maven's output."""
    counts = {}
    current = None
    for line in output:
        if start := re.search(r"--- tycho-surefire:\S+:test \((.*)\) @ (\S+) ---", line):
            current = (start.group(2), start.group(1))
        elif re.search(r"--- \S+:\S+:\S+ .*@ \S+ ---", line):
            current = None
        elif current and (summary := re.search(r"Tests run: (\d+), Failures: \d+, Errors: \d+, Skipped: \d+\s*$", line)):
            counts[current] = int(summary.group(1))
    return [f"{execution} in {bundle}" for bundle, _, execution, empty in expected
            if not empty and not counts.get((bundle, execution))]


def run(job, arguments):
    expected = jobs().get(job) or sys.exit(f"There is no job '{job}'. See: tests.py list")
    variants = {variant for _, variant, *_ in expected}
    switches = [f"-Demfstore.tests.{variant}.skip={str(variant not in variants).lower()}"
                for variant in ["default", *VARIANTS]]
    bundles = ",".join(sorted({f":{bundle}" for bundle, *_ in expected}))
    command = [ROOT / "mvnw", "-B", "-e", "-fae", "-f", PARENT, "verify", "-pl", bundles, "-Dmaven.javadoc.skip",
               "-Dcheckstyle.skip", *switches, *arguments]
    output = []
    with subprocess.Popen(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, encoding="utf-8",
                          errors="replace") as maven:
        for line in maven.stdout:
            print(line, end="", flush=True)
            if " @ " in line or "Tests run:" in line:
                output.append(line)
    if maven.returncode:
        sys.exit(maven.returncode)
    if absent := missing(expected, output):
        sys.exit("\nThese runs were expected, but no test ran:\n  " + "\n  ".join(absent))
    print(f"\nEvery test run of '{job}' passed.")


def main():
    command, arguments = sys.argv[1:2], sys.argv[2:]
    if command == ["list"]:
        for job, runs in jobs().items():
            print(job)
            for bundle, variant, execution, _ in runs:
                print(f"  {bundle}: {execution} ({variant})")
    elif command == ["matrix"]:
        print(json.dumps(list(jobs())))
    elif command == ["run"] and arguments:
        run(arguments[0], arguments[1:])
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main()
