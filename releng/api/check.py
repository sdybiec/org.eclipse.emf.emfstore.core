#!/usr/bin/env python3
"""Compares the public API with the last release: check.py [MAVEN ARGUMENT...]

Fails if a change to a public package breaks code or extensions that work with the release, or if something new lacks its
@since tag. The release is `emfstore-api-baseline` in releng/emfstore-parent/pom.xml.

The Maven plugin only warns, or says nothing, when it can't compare a bundle. This script therefore checks afterwards that it
compared every bundle with a public package. A bundle can opt out with the property `tycho.apitools.verify.skip` in its
POM, for example because it isn't in the last release."""
import pathlib
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
PARENT = ROOT / "releng/emfstore-parent/pom.xml"
BUNDLES = ROOT / "releng/org.eclipse.emf.emfstore.releng.bundles/pom.xml"
# not needed to compare anything, and slow
SKIPPED = "!:org.eclipse.emf.emfstore.p2repository,!:org.eclipse.emf.emfstore.products"
# the scenarios and the variants have switches of their own
NO_TESTS = ["-DskipTests", "-Dskip-scenarios=true", "-Demfstore.tests.variants.skip=true"]
NAMESPACE = "{http://maven.apache.org/POM/4.0.0}"


def modules():
    for module in ET.parse(BUNDLES).iter(NAMESPACE + "module"):
        yield (BUNDLES.parent / module.text).resolve()


def public_packages(bundle):
    manifest = re.sub(r"\r?\n ", "", (bundle / "META-INF/MANIFEST.MF").read_bytes().decode("utf-8"))
    exports = re.search(r"^Export-Package: *(.*?)\r?$", manifest, re.MULTILINE)
    if not exports:
        return []
    # commas and semicolons also occur in quoted lists of packages
    entries = re.sub(r'"[^"]*"', "", exports.group(1)).split(",")
    names = [entry.split(";")[0].strip() for entry in entries]
    return [name for name in names if ".internal" not in name]


def opted_out(bundle):
    skip = ET.parse(bundle / "pom.xml").find(f"{NAMESPACE}properties/{NAMESPACE}tycho.apitools.verify.skip")
    return skip is not None and skip.text.strip() == "true"


def report(bundle):
    return bundle / "target/apianalysis/report.xml"


def problem(bundle):
    """Says why a bundle wasn't compared, or returns None."""
    if not report(bundle).exists():
        project = bundle / ".project"
        if not project.exists() or "apiAnalysisNature" not in project.read_text(encoding="utf-8"):
            return "its .project lacks org.eclipse.pde.api.tools.apiAnalysisNature"
        return "there is no report"
    types = [issue.findtext("type") for issue in ET.parse(report(bundle)).iter("issue")]
    return "the release's bundle wasn't found or downloaded" if "API_NOT_BASELINE" in types else None


def main():
    if sys.argv[1:2] in (["-h"], ["--help"]):
        sys.exit(__doc__)
    bundles = [bundle for bundle in modules() if public_packages(bundle) and not opted_out(bundle)]
    for bundle in bundles:
        report(bundle).unlink(missing_ok=True)
    selection = [] if any(arg.startswith(("-pl", "--projects")) for arg in sys.argv[1:]) else ["-pl", SKIPPED]
    # Bundles from an earlier `install` would hide that one is missing here
    maven = subprocess.run([ROOT / "mvnw", "-B", "-fae", "-f", PARENT, "verify", "-Papi-check", "-Dmaven.javadoc.skip",
                            "-Dcheckstyle.skip", *NO_TESTS, "-Dtycho.localArtifacts=ignore", *selection,
                            *sys.argv[1:]], cwd=ROOT, check=False)
    problems = [f"{bundle.name}: {why}" for bundle in bundles if (why := problem(bundle))]
    if problems:
        print("\nNot compared with the last release:\n  " + "\n  ".join(problems), flush=True)
    if maven.returncode:
        print("\nThe API check failed. Look for 'API ERROR' above.", flush=True)
    if problems or maven.returncode:
        sys.exit(1)
    print(f"\nCompared {len(bundles)} bundles with a public API: compatible with the last release.")


if __name__ == "__main__":
    main()
