#!/usr/bin/env python3
"""Builds the p2 site from zipped p2 repositories: site.py OUTPUT ZIP...

Each zip is named emfstore-p2-VERSION.zip. The site is a composite of all versions, each of which is also reachable on
its own below releases/."""
import html
import pathlib
import re
import sys
import time
import zipfile

NAME = re.compile(r"emfstore-p2-(\d+)\.(\d+)\.(\d+)\.zip")
COMPOSITE = """<?xml version="1.0" encoding="UTF-8"?>
<?{kind}Repository version="1.0.0"?>
<repository name="EMFStore" type="org.eclipse.equinox.internal.p2.{type}" version="1.0.0">
  <properties size="1">
    <property name="p2.timestamp" value="{time}"/>
  </properties>
  <children size="{size}">
{children}
  </children>
</repository>
"""


def main():
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    site = pathlib.Path(sys.argv[1])
    versions = []
    for name in sys.argv[2:]:
        match = NAME.fullmatch(pathlib.Path(name).name)
        if not match:
            sys.exit(f"Not named emfstore-p2-VERSION.zip: {name}")
        version = ".".join(match.groups())
        with zipfile.ZipFile(name) as archive:
            entries = archive.namelist()
            if not any(entry.startswith("content.") for entry in entries):
                sys.exit(f"Not a p2 repository: {name}")
            archive.extractall(site / "releases" / version)
        versions.append((tuple(int(part) for part in match.groups()), version))
    versions = [version for _, version in sorted(versions, reverse=True)]
    now = int(time.time() * 1000)
    children = "\n".join(f'    <child location="releases/{version}"/>' for version in versions)
    for file, kind, repository in (("compositeContent.xml", "compositeMetadata",
                                    "metadata.repository.CompositeMetadataRepository"),
                                   ("compositeArtifacts.xml", "compositeArtifact",
                                    "artifact.repository.CompositeArtifactRepository")):
        (site / file).write_text(COMPOSITE.format(kind=kind, type=repository, time=now, size=len(versions),
                                                  children=children), encoding="utf-8")
    (site / "p2.index").write_text("version=1\nmetadata.repository.factory.order=compositeContent.xml,\\!\n"
                                   "artifact.repository.factory.order=compositeArtifacts.xml,\\!\n", encoding="utf-8")
    items = "\n".join(f'<li><a href="releases/{html.escape(version)}/">{html.escape(version)}</a></li>'
                      for version in versions)
    (site / "index.html").write_text(
        '<!DOCTYPE html>\n<html lang="en"><meta charset="utf-8"><title>EMFStore p2 site</title>\n'
        "<h1>EMFStore p2 site</h1>\n<p>Use this page's address in Eclipse under <em>Help &gt; Install New Software</em>"
        ", or the address of one version in a target platform.</p>\n<ul>\n" + items + "\n</ul>\n</html>\n",
        encoding="utf-8")
    for version in versions:
        page = site / "releases" / version / "index.html"
        page.write_text('<!DOCTYPE html>\n<html lang="en"><meta charset="utf-8"><title>EMFStore ' + version +
                        "</title>\n<p>p2 repository of EMFStore " + version + "</p>\n</html>\n", encoding="utf-8")


if __name__ == "__main__":
    main()
