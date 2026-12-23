# Nightly encrypted Postgres backup for Watch Guru (#325).
# Runs as a scheduled Fly Machine in its own app; see README.md.

# age from source: post-quantum recipients (age1pq1…, what recent age-keygen
# makes) need age 1.3 or later, and Alpine's package is still 1.2.
FROM golang:1-alpine AS age
RUN CGO_ENABLED=0 GOBIN=/out go install filippo.io/age/cmd/...@v1.4.0

# pg_dump must be at least the server's major version: keep this in step with
# the database (watch-guru-db runs Postgres 18) and backend/compose.yaml.
FROM postgres:18-alpine

RUN apk add --no-cache rclone curl ca-certificates
COPY --from=age /out/age /out/age-keygen /usr/local/bin/

# Fail the build if this age can't encrypt to a post-quantum key.
RUN d="$(mktemp -d)" && age-keygen -pq -o "$d/k" \
  && echo ok | age -r "$(age-keygen -y "$d/k")" | age -d -i "$d/k" | grep -qx ok \
  && rm -f "$d/k" && rmdir "$d"

COPY backup.sh restore.sh /usr/local/bin/
RUN chmod +x /usr/local/bin/backup.sh /usr/local/bin/restore.sh

# The postgres image's entrypoint would start a server; this image only runs
# the client tools.
ENTRYPOINT []
CMD ["/usr/local/bin/backup.sh"]
