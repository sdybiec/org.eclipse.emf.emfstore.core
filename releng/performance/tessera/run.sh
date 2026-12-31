#!/bin/bash
# Compiles the prototype and runs one step. Needs Java 21 and a directory with the jars that README.md lists.
# usage: OPTS="-Xmx1g ..." run.sh LIB gen|whole|parts DIR
set -e
here=$(cd "$(dirname "$0")" && pwd); lib=$1; shift
out=$(mktemp -d); trap 'rm -r "${out:?}"' EXIT
javac -nowarn -d "$out" -cp "$lib/*" "$here"/src/proto/*.java
java $OPTS -cp "$out:$lib/*" proto.Main "$@"
