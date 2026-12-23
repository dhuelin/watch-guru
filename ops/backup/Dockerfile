# Nightly encrypted Postgres backup for Watch Guru (#325).
# Runs as a scheduled Fly Machine in its own app; see README.md.
# pg_dump must be at least the server's major version: keep this in step with
# the production database (watch-guru-db runs Postgres 18).
FROM postgres:18-alpine

RUN apk add --no-cache age rclone curl ca-certificates

COPY backup.sh restore.sh /usr/local/bin/
RUN chmod +x /usr/local/bin/backup.sh /usr/local/bin/restore.sh

# The postgres image's entrypoint would start a server; this image only runs
# the client tools.
ENTRYPOINT []
CMD ["/usr/local/bin/backup.sh"]
