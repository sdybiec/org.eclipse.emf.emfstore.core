#!/usr/bin/env python3
"""Prints the section of CHANGELOG.md for a version: notes.py VERSION.

Fails if the version's heading has no date yet. In a GitHub workflow, links to files of the repository become links to the
version's tag, because a release page can't resolve relative ones."""
import os
import pathlib
import re
import sys

if len(sys.argv) != 2:
    sys.exit(__doc__)
text = (pathlib.Path(__file__).resolve().parents[2] / "CHANGELOG.md").read_text(encoding="utf-8")
match = re.search(rf"^## {re.escape(sys.argv[1])} \(\d{{4}}-\d\d-\d\d\)\n(.*?)(?=^## |\Z)", text, re.M | re.S)
if not match:
    sys.exit("CHANGELOG.md has no section with a date for " + sys.argv[1])
notes = match.group(1).strip()
if "GITHUB_REPOSITORY" in os.environ:
    base = "{GITHUB_SERVER_URL}/{GITHUB_REPOSITORY}/blob/v".format(**os.environ) + sys.argv[1] + "/"
    notes = re.sub(r"\]\((?!https?:|#)", "](" + base, notes)
print(notes)
