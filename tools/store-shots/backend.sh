#!/usr/bin/env bash
# Start the backend the store screenshots are taken from, and fill it.
#
#   tools/store-shots/backend.sh <backend jar>
#
# Needs JDK 25, Python 3, psql and an EMPTY Postgres database in DATABASE_URL
# (postgres://user:password@host:port/name). Leaves the backend (:8080) and the
# stand-in TMDB (:8090) running in the background; their logs and process ids
# are in $TMPDIR/store-shots. An Android emulator reaches both with "adb reverse".
set -euo pipefail

jar="$1"
here="$(cd "$(dirname "$0")" && pwd)"
work="${TMPDIR:-/tmp}/store-shots"
mkdir -p "$work"
: "${DATABASE_URL:?an empty Postgres database, as postgres://user:password@host:port/name}"

python3 "$here/stand-in.py" 8090 >"$work/stand-in.log" 2>&1 &
echo $! >"$work/stand-in.pid"

# Nothing here is a secret: the values only work on this machine, against this
# database. No outside service is configured, so none is reached.
export WATCH_GURU_AUTH_AUDIENCES=dev.huelin.watchguru
export WATCH_GURU_AUTH_SESSION_SECRET=local-development-only-not-a-secret-0123456789
export WATCH_GURU_MAIL_LOG_CODES=true
export TMDB_API_TOKEN=stand-in
java -jar "$jar" \
  --spring.docker.compose.enabled=false \
  --watch-guru.auth.require-https=false \
  --watch-guru.tmdb.base-url=http://localhost:8090/3 \
  --watch-guru.tmdb.image-base-url=http://localhost:8090/t/p \
  >"$work/backend.log" 2>&1 &
echo $! >"$work/backend.pid"

for _ in $(seq 1 90); do
  curl -fsS http://localhost:8080/actuator/health >/dev/null 2>&1 && break
  kill -0 "$(cat "$work/backend.pid")" 2>/dev/null || { tail -40 "$work/backend.log" >&2; exit 1; }
  sleep 1
done
curl -fsS http://localhost:8080/actuator/health >/dev/null || { tail -40 "$work/backend.log" >&2; exit 1; }
python3 "$here/seed.py" "$work/backend.log" | tee "$work/seed.json"
