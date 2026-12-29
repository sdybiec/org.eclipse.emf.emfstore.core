#!/bin/bash
# Takes EMFStore's installed bundles from one Maven repository to another, so that the tests run on bundles built elsewhere.
#
#   releng/ci/bundles.sh save FILE      writes them to FILE, without the p2 repository and the products
#   releng/ci/bundles.sh restore FILE   replaces the installed bundles by those in FILE
#   releng/ci/bundles.sh remove         removes them
#
# Tycho finds installed bundles through two lists in the folder .meta, one of which also names the bundles of others. The
# repository is ~/.m2/repository, or MAVEN_REPOSITORY.
set -euo pipefail
usage() { sed -n '2,10p' "$0"; exit 2; }
repository=${MAVEN_REPOSITORY:-$HOME/.m2/repository}
bundles=org/eclipse/emf/emfstore
own=.meta/p2-local-metadata.properties
all=.meta/p2-artifacts.properties

remove() {
	rm -rf "${repository:?}/$bundles" "${repository:?}/$own"
	[ ! -e "$repository/$all" ] || sed -i '/^org\.eclipse\.emf\.emfstore:/d' "$repository/$all"
}

case "${1:-} $#" in
"remove 1")
	remove
	;;
"save 2")
	list=$(mktemp -d)
	mkdir "$list/.meta"
	grep '^org\.eclipse\.emf\.emfstore:' "$repository/$all" > "$list/$all"
	tar -cf "$2" -C "$repository" --exclude=org.eclipse.emf.emfstore.p2repository \
		--exclude=org.eclipse.emf.emfstore.products "$bundles" "$own" -C "$list" "$all"
	rm -r "$list"
	;;
"restore 2")
	remove
	mkdir -p "$repository/.meta"
	tar -xf "$2" -C "$repository" "$bundles" "$own"
	tar -xOf "$2" "$all" >> "$repository/$all"
	;;
*)
	usage
	;;
esac
