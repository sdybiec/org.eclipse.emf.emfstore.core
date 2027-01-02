#!/bin/bash
# Copyright (c) 2026 Contributors to this EMFStore fork.
# All rights reserved. This program and the accompanying materials
# are made available under the terms of the Eclipse Public License v1.0
# which accompanies this distribution, and is available at
# http://www.eclipse.org/legal/epl-v10.html
#
# Contributors: see the git history
#
# Builds the scenario harness of two commits in a new directory, for run.py.
#
# usage: prepare.sh OUTPUT_DIR [BASELINE] [FORK]
#   BASELINE  the commit with the harness on EMFStore 1.9.0 (default origin/baseline-1.9.0)
#   FORK      the commit to compare with it (default HEAD)
set -euo pipefail
root=$(cd "$(dirname "$0")/../../.." && pwd)
mkdir "$1"
out=$(cd "$1" && pwd)

build() { # NAME COMMIT
	mkdir "$out/$1"
	git -C "$root" rev-parse "$2^{commit}" > "$out/$1.commit"
	git -C "$root" archive "$2" | tar -x -C "$out/$1"
	# localArtifacts=ignore: each side must use the bundles it builds, not installed ones of the other.
	# One round on a small project shows that the harness runs and leaves its runtime for run.py.
	(cd "$out/$1" && xvfb-run -a ./mvnw -B -f releng/emfstore-parent/pom.xml verify -Dtycho.localArtifacts=ignore \
		-DskipTests -Dmaven.javadoc.skip -Dcheckstyle.skip -Djacoco.skip=true -Dskip-scenarios-ted=true \
		-Dskip-regatta-day=true \
		"-Demfstore.perf.args=-Demfstore.perf.elements=100 -Demfstore.perf.largeChanges=100") > "$out/$1.log" 2>&1 ||
		{ grep -m 20 ERROR "$out/$1.log"; return 1; }
	echo "$1: $(cat "$out/$1.commit")"
}
# one after the other: both harnesses start their server on port 8080
build baseline "${2:-origin/baseline-1.9.0}"
build fork "${3:-HEAD}"
echo "ready: $out"
