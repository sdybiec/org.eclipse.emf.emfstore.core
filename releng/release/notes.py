#!/usr/bin/env python3
"""Prints the section of CHANGELOG.md for a version: notes.py VERSION."""
import pathlib
import re
import sys

if len(sys.argv) != 2:
    sys.exit(__doc__)
text = (pathlib.Path(__file__).resolve().parents[2] / "CHANGELOG.md").read_text(encoding="utf-8")
match = re.search(rf"^## {re.escape(sys.argv[1])}\b[^\n]*\n(.*?)(?=^## |\Z)", text, re.M | re.S)
if not match:
    sys.exit("CHANGELOG.md has no section for " + sys.argv[1])
print(match.group(1).strip())
