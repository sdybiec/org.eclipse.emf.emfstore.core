#!/bin/bash
# Checks a release the way its users get it: installs the SDK, the project folders and the Cambium migration from the p2
# site into an empty Eclipse installation, then starts the server product and connects to it with the certificate it made.
#
#   releng/release/check.sh SITE SERVER VERSION
#
# SITE is the URL of the p2 site, SERVER the server product for Linux (.tar.gz). Needs ports 8080 and 18443, and Java 21.
set -euo pipefail
[ $# = 3 ] || { sed -n '2,8p' "$0"; exit 2; }
site=$1 server=$(realpath "$2") version=$3
root=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d)
pid=
# The launcher starts Java as a child, so stop the whole process group.
trap '[ -z "$pid" ] || kill -- "-$pid" 2>/dev/null || true' EXIT

dependencies=$(grep -ho '<repository location="[^"]*"' "$root/releng/_target/emfstore.target" | cut -d'"' -f2 | sort -u | paste -sd,)
"$root/mvnw" -B -q -N -f "$root/releng/emfstore-parent/pom.xml" org.eclipse.tycho:tycho-p2-director-plugin:5.0.4:director \
	-Drepositories="$site,$dependencies" \
	-DinstallIUs=org.eclipse.emf.emfstore.sdk.feature.feature.group,org.eclipse.emf.emfstore.client.directory.feature.feature.group,org.eclipse.emf.emfstore.migration.cambium.feature.feature.group \
	-Ddestination="$work/eclipse" -Dbundlepool="$work/eclipse" -Dprofile=Check
for bundle in client client.ui client.directory migration.cambium server server.admin; do
	ls "$work/eclipse/plugins/org.eclipse.emf.emfstore.${bundle}_$version".* > /dev/null
done
echo "The SDK, the project folders and the Cambium migration install from $site"

mkdir "$work/server"
tar -xzf "$server" -C "$work/server"
EMFSTORE_WEB_PORT=18443 setsid "$work/server/eclipse" -EMFStoreHome="$work/home" -data "$work/data" < /dev/null > "$work/server.log" 2>&1 &
pid=$!
for _ in $(seq 60); do
	certificate=$(find "$work/home" -name emfstoreServer.crt 2>/dev/null || true)
	# Any HTTP status will do: it takes a TLS connection that the certificate vouches for.
	if [ -n "$certificate" ] && status=$(curl -s --noproxy localhost --cacert "$certificate" -o /dev/null -w '%{http_code}' https://localhost:8080/); then
		echo "The server answers with HTTP status $status"
		# The administration interface starts just after this port.
		for _ in $(seq 10); do
			if java -jar "$work"/server/plugins/org.eclipse.emf.emfstore.server.admin_*.jar ready --home "$work/home"; then
				# Browsers need HTTP/2 for more than five projects.
				http=$(curl -s --noproxy localhost --cacert "$certificate" -o /dev/null -w '%{http_version}' https://localhost:18443/web/v1/projects || true)
				[ "$http" = 2 ] && echo "The interface for web clients speaks HTTP/2" && exit 0
				echo "The interface for web clients answers with HTTP version '$http' instead of 2" >&2
				break
			fi
			sleep 1
		done
		break
	fi
	kill -0 "$pid" 2>/dev/null || break
	sleep 2
done
cat "$work/server.log"
echo "The server doesn't answer as it should" >&2
exit 1
