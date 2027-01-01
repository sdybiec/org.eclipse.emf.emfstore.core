#!/usr/bin/env python3
"""Sets the version of every POM, bundle, feature and product, and of the package for browsers:
set-version.py NEW, for example 2.0.1.

Prints the files it changed. If the change log has a dated section for the old version, that is the last release, and
releng/api/check.py compares the public API with it from now on. It replaces the version of the parent POM wherever an EMFStore artifact has it. It fails if
a dependency between EMFStore bundles would then exclude the new version."""
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
# a bundle or package of EMFStore with its attributes and directives
ENTRY = re.compile(r'org\.eclipse\.emf\.emfstore[\w.]*(?:;\s*[\w-]+:?=(?:"[^"]*"|[^;,"\s]+))+')
VERSION = re.compile(r';\s*(?:bundle-)?version="?([^";]*)')


def numbers(version):
    return tuple(int(part) for part in version.split("."))


def set_manifest(text, old, new):
    """Changes exported versions and ranges. A manifest wraps lines anywhere, even inside a number, so the search runs on
    the unwrapped text and the result is put back at the original positions."""
    plain, positions, index = [], [], 0
    while index < len(text):
        wrap = re.compile(r"\r?\n ").match(text, index)
        if wrap:
            index = wrap.end()
            continue
        plain.append(text[index])
        positions.append(index)
        index += 1
    plain = "".join(plain)
    excluded = []
    for entry in reversed(list(ENTRY.finditer(plain))):
        version = VERSION.search(plain, entry.start(), entry.end())
        if not version:
            continue
        value = version.group(1)
        if value == old:
            changed = new
        elif value.startswith("["):
            changed = f"[{new},{numbers(new)[0] + 1}.0.0)" if value.startswith(f"[{old},") else value
            low, high = changed[1:-1].split(",")
            if not numbers(low) <= numbers(new) < numbers(high):
                excluded.append(entry.group(0).split(";")[0] + " " + changed)
        else:
            continue
        if changed != value:
            start, end = positions[version.start(1)], positions[version.end(1) - 1] + 1
            text = text[:start] + changed + text[end:]
    return text, excluded


def main():
    if len(sys.argv) != 2 or not re.fullmatch(r"\d+\.\d+\.\d+", sys.argv[1]):
        sys.exit(__doc__)
    new = sys.argv[1]
    parent = (ROOT / "releng/emfstore-parent/pom.xml").read_text(encoding="utf-8")
    old = re.search(r"<version>(\d+\.\d+\.\d+)-SNAPSHOT</version>", parent).group(1)
    names = subprocess.run(["git", "ls-files", "*pom.xml", "*MANIFEST.MF", "*feature.xml", "*.product",
                            "web/client/package.json", "web/client/package-lock.json"], cwd=ROOT,
                           check=True, capture_output=True, text=True).stdout.split("\n")
    released = re.search(rf"^## {re.escape(old)} \(\d", (ROOT / "CHANGELOG.md").read_text(encoding="utf-8"), re.MULTILINE)
    problems = []
    for name in filter(None, names):
        path = ROOT / name
        text = path.read_bytes().decode("utf-8")
        changed = text.replace(f"{old}-SNAPSHOT", f"{new}-SNAPSHOT").replace(f"{old}.qualifier", f"{new}.qualifier")
        changed = changed.replace(f"<javadoc-title>EMFStore {old} ", f"<javadoc-title>EMFStore {new} ")
        if released and old != new:
            changed = re.sub(r"(<emfstore-api-baseline>)[^<]*", rf"\g<1>{old}", changed)
        if name.startswith("web/client/"):
            changed = re.sub(rf'("name": "emfstore-web-client",\s*"version": "){re.escape(old)}"', rf'\g<1>{new}"', changed)
        if name.endswith("feature.xml"):
            changed = re.sub(rf'(<import (?:plugin|feature)="org\.eclipse\.emf\.emfstore[^"]*" version="){re.escape(old)}"',
                             rf'\g<1>{new}"', changed)
        if name.endswith("MANIFEST.MF"):
            changed, excluded = set_manifest(changed, old, new)
            problems += [f"{name}: {entry}" for entry in excluded]
        if changed != text:
            path.write_bytes(changed.encode("utf-8"))
            print(name)
    if problems:
        sys.exit("These exclude " + new + ":\n" + "\n".join(problems))


if __name__ == "__main__":
    main()
