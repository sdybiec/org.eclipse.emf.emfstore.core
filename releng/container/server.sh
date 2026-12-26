#!/bin/sh
# Starts the server in place of this shell, so that it gets the signal to stop. More options for Java: JAVA_TOOL_OPTIONS.
set -e
if [ ! -w "$EMFSTORE_SERVER_HOME" ]; then
	echo "The user $(id -u) can't write to $EMFSTORE_SERVER_HOME. Give the volume to that user, or set another one." >&2
	exit 1
fi
exec java -XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError -jar /opt/emfstore/plugins/org.eclipse.equinox.launcher_*.jar \
	-consoleLog -nosplash -data /tmp/emfstore-workspace "-EMFStoreHome=$EMFSTORE_SERVER_HOME" "$@"
