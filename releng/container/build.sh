#!/bin/bash
# Builds the container image of the server.
#
#   releng/container/build.sh SERVER TAG [OPTION...]
#
# SERVER is the server product for Linux (.tar.gz). It is used for every platform, because the image starts Java itself. The
# options go to "docker buildx build", such as --load, or --push --platform linux/amd64,linux/arm64.
set -euo pipefail
[ $# -ge 2 ] || { sed -n '2,7p' "$0"; exit 2; }
server=$(realpath "$1") tag=$2
shift 2
here=$(cd "$(dirname "$0")" && pwd)
context=$(mktemp -d)
trap 'rm -r "$context"' EXIT
cp "$here/Dockerfile" "$here/server.sh" "$here/admin.sh" "$context"
cp "$server" "$context/emfstore-server.tar.gz"
docker buildx build "$@" --tag "$tag" "$context"
