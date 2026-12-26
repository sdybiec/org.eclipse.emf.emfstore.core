#!/bin/sh
# The administration's command line: docker exec CONTAINER emfstore-admin status
exec java -jar /opt/emfstore/plugins/org.eclipse.emf.emfstore.server.admin_*.jar "$@"
