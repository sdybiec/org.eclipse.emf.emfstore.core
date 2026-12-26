#!/bin/bash
# Checks the container image the way operators use it: settings and secrets from the environment, the command line, an
# encrypted backup, a stop that ends in order, and a second container on the same volume.
#
#   releng/container/check.sh IMAGE
set -euo pipefail
[ $# = 1 ] || { sed -n '2,5p' "$0"; exit 2; }
image=$1
name=emfstore-check-$$
secrets=$(mktemp -d)
chmod 755 "$secrets"
echo "a password for the check" > "$secrets/backup"
echo "the super password" > "$secrets/super"
finish() {
	if [ $? != 0 ]; then
		docker logs "$name" 2>&1 | tail -40 || true
		echo "The check failed" >&2
	fi
	docker rm -f "$name" > /dev/null 2>&1 || true
	docker volume rm "$name" > /dev/null 2>&1 || true
	rm -r "$secrets"
}
trap finish EXIT
start() {
	docker run -d --name "$name" -v "$name:/data" -v "$secrets:/run/secrets:ro" \
		-e EMFSTORE_ACCESSCONTROL_AUTHENTICATION_SUPERUSER_PASSWORD_FILE=/run/secrets/super \
		-e EMFSTORE_ADMIN_BACKUP_PASSWORD_FILE=/run/secrets/backup \
		-e EMFSTORE_ADMIN_BACKUP_TIME=02:15 "$image" > /dev/null
	for _ in $(seq 60); do
		if docker exec "$name" emfstore-admin ready > /dev/null 2>&1; then
			return
		fi
		sleep 1
	done
	echo "The server doesn't get ready" >&2
	exit 1
}
admin() { docker exec "$name" emfstore-admin "$@"; }

start
admin status | grep "^nextBackup: 20"
docker exec -e EMFSTORE_NEW_PASSWORD="her password" "$name" emfstore-admin user-create alice
backup=$(admin backup | sed -n 's/^backup: //p')
docker exec -e EMFSTORE_ADMIN_BACKUP_PASSWORD="$(cat "$secrets/backup")" "$name" emfstore-admin verify "$backup" | grep "not damaged"
admin diagnose - > "$secrets/diagnosis.zip"
unzip -p "$secrets/diagnosis.zip" settings.txt | grep "emfstore.admin.backup.password = (not shown)"
# neither the file nor the log may have a password
if docker exec "$name" grep -r -F -e "a password for the check" -e "the super password" /data/profiles ||
	docker logs "$name" 2>&1 | grep -F -e "a password for the check" -e "the super password"; then
	echo "A password was written down" >&2
	exit 1
fi

docker stop --time 60 "$name" > /dev/null
docker logs "$name" 2>&1 | grep -i "server was stopped\|server stopped"
docker rm "$name" > /dev/null
start
admin users | grep alice
echo "The image works"
