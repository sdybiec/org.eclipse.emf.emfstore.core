#!/bin/bash
# Copyright (c) 2026 Contributors to this EMFStore fork.
# All rights reserved. This program and the accompanying materials
# are made available under the terms of the Eclipse Public License v1.0
# which accompanies this distribution, and is available at
# http://www.eclipse.org/legal/epl-v10.html
#
# Contributors: see the git history
#
# Builds what run.py needs, in a new directory; Bindery's checkout is only read.
#
# usage: prepare.sh BINDERY_CHECKOUT OUTPUT_DIR FORK_P2_REPOSITORY [BINDERY_WITH_1.9.0]
#   FORK_P2_REPOSITORY  this fork's releng/org.eclipse.emf.emfstore.p2repository/target/repository
#   BINDERY_WITH_1.9.0  the last commit of Bindery whose engine uses EMFStore 1.9.0 (default f7bed40);
#                       the checkout's HEAD must use the fork
#   JOBS                how many of the two Bindery builds to run at once (default 2)
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
bindery=$(cd "$1" && pwd)
mkdir "$2"
out=$(cd "$2" && pwd)
p2=$(cd "$3" && pwd)
old_bindery=${4:-f7bed40}
bundle=com.humanfactor.emf.bindery.benchmark.tests

mkdir "$out/vellum"
cp "$here/vellum-server.pom.xml" "$out/vellum/pom.xml"
(cd "$out/vellum" && mvn -B -q dependency:copy-dependencies -DincludeScope=runtime -DoutputDirectory=lib)
mkdir "$out/proxy"
javac -d "$out/proxy" "$here/proxy/ProxyMain.java" \
	"$root/tests/org.eclipse.emf.emfstore.performance.test/src/org/eclipse/emf/emfstore/performance/test/scenario/LatencyProxy.java"
cp -r "$p2" "$out/p2"

build() { # NAME BINDERY_COMMIT
	local copy=$out/$1 library=com/humanfactor/emf/bindery/examples/library
	mkdir "$copy"
	(cd "$bindery" && git archive "$2") | tar -x -C "$copy"
	cp -r "$here/bundle" "$copy/$bundle"
	mkdir -p "$copy/$bundle/src-gen/$library"
	(cd "$copy/examples/com.humanfactor.emf.bindery.examples.library/src-gen/$library" &&
		cp -r ./*.java impl util "$copy/$bundle/src-gen/$library")
	sed -i "0,/<module>/s//<module>$bundle<\/module>\n    <module>/" "$copy/pom.xml"
	if [ "$1" = fork ]; then
		# Bindery's target takes the fork from its published site; it must take the build to measure
		local target=$copy/releng/bindery.target
		sed -i "s#https://[^\"]*/org.eclipse.emf.emfstore.core/releases/[^\"]*#file:$out/p2/#" "$target"
		grep -q "\"file:$out/p2/\"" "$target" || { echo "Bindery's target doesn't name the fork's p2 site" >&2; return 1; }
	fi
	# localArtifacts=ignore: a locally installed EMFStore must not replace the one the target names
	(cd "$copy" && mvn -B -pl $bundle -am -Dtycho.localArtifacts=ignore \
		-Dtest=ModelTest -Dsurefire.failIfNoSpecifiedTests=false verify) > "$out/$1.log" 2>&1 ||
		{ grep -m 20 "ERROR" "$out/$1.log"; return 1; }
	# Keep our own copy of locally built bundles, which a later build of the fork would overwrite.
	mkdir "$copy/bundles"
	local config=$copy/$bundle/target/work/configuration/config.ini jar
	{ grep -o '/[^,\\]*-SNAPSHOT[^,/\\]*\.jar' "$config" | grep -v "^$out/" || true; } | sort -u | while read -r jar; do
		cp "$jar" "$copy/bundles/"
		sed -i "s#$jar#$copy/bundles/$(basename "$jar")#" "$config"
	done
	tr ',' '\n' < "$copy/$bundle/target/work/configuration/config.ini" |
		grep -o "org.eclipse.emf.emfstore.server[-_/][0-9][^/]*" | grep -v -m 1 -e "-sources"
}
if [ "${JOBS:-2}" -gt 1 ]; then
	build 1.9.0 "$old_bindery" & first=$!
	build fork HEAD
	wait $first
else
	build 1.9.0 "$old_bindery"
	build fork HEAD
fi
echo "ready: $out"
