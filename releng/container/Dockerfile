# The EMFStore server. The build context has the server product for Linux as emfstore-server.tar.gz and the scripts in this
# folder; releng/container/build.sh prepares it.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jre AS files
COPY emfstore-server.tar.gz /tmp/
RUN --network=none mkdir -p /opt/emfstore /data && tar -xzf /tmp/emfstore-server.tar.gz -C /opt/emfstore
COPY --chmod=755 server.sh admin.sh /opt/emfstore/

FROM eclipse-temurin:21-jre
# The server writes only to its volume, to /tmp and to its configuration area.
COPY --from=files --chown=10001:10001 /opt/emfstore /opt/emfstore
COPY --from=files --chown=10001:10001 /data /data
ENV EMFSTORE_SERVER_HOME=/data \
    EMFSTORE_ADMIN_PORT=8090
COPY --from=files /opt/emfstore/admin.sh /usr/local/bin/emfstore-admin
USER 10001:10001
WORKDIR /data
VOLUME /data
EXPOSE 8080
# A server in maintenance is healthy, because restarting it wouldn't help.
HEALTHCHECK --interval=60s --timeout=20s --start-period=60s CMD ["emfstore-admin", "status"]
ENTRYPOINT ["/opt/emfstore/server.sh"]
