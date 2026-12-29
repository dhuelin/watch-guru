#!/usr/bin/env bash
# Boots a backend image against the Postgres service on localhost:5432 and
# waits for /actuator/health to report UP. Used by backend.yml on every PR and
# by deploy-backend.yml before anything reaches Fly: the 1.0.0 image passed
# every test and still could not start, because the Spring Boot launcher was
# missing from it.
#
# DATABASE_URL is in the libpq form Fly's `postgres attach` sets, so the
# translation the real deployment depends on runs here too. The secrets are
# throwaway values of the right shape: the service refuses to start without
# them.
#
# First it runs the image the way Fly's release command does: once, with the
# options from backend/fly.toml, expecting it to migrate and exit with 0. An
# image that ignored them would start serving and never exit, and every
# deploy would fail on Fly after ten minutes.
set -euo pipefail
image="$1"
fly_toml="$(dirname "$0")/../../backend/fly.toml"

settings=(
  --network host
  -e DATABASE_URL='postgres://watchguru:watchguru@localhost:5432/watchguru?sslmode=disable'
  -e WATCH_GURU_AUTH_AUDIENCES='smoke-test-client'
  -e WATCH_GURU_AUTH_SESSION_SECRET="$(openssl rand -base64 48)"
  -e WATCH_GURU_CREDENTIALS_SECRET="$(openssl rand -base64 32)"
  -e JDK_JAVA_OPTIONS='-XX:AOTMode=on'
)

release_command="$(sed -n 's/^ *release_command *= *"\(.*\)" *$/\1/p' "$fly_toml")"
if [ -z "$release_command" ]; then
  echo "::error::No release_command found in backend/fly.toml."
  exit 1
fi
echo "::group::Release command: $release_command"
released=0
# Unquoted on purpose: Fly splits it into words too.
# shellcheck disable=SC2086
timeout --kill-after=10s 180s docker run --name release "${settings[@]}" "$image" $release_command || released=$?
docker rm -f release > /dev/null 2>&1 || true
echo "::endgroup::"
if [ "$released" -ne 0 ]; then
  echo "::error::The release command ended with $released (124 or 137: it did not exit within three minutes)."
  exit 1
fi
echo "The release command migrated the database and exited."

docker run -d --name api "${settings[@]}" "$image" > /dev/null

status=1
for i in $(seq 1 60); do
  if curl -fsS http://localhost:8080/actuator/health 2>/dev/null | grep -q '"UP"'; then
    echo "Healthy after ~$((i * 3))s"
    status=0
    break
  fi
  if [ "$(docker inspect -f '{{.State.Running}}' api)" != "true" ]; then
    echo "::error::The container exited before becoming healthy (or could not use its AOT cache)."
    break
  fi
  sleep 3
done
[ "$status" -eq 0 ] || echo "::error::The image did not report UP on /actuator/health."

echo "::group::Container log"
docker logs api 2>&1 | tail -200
echo "::endgroup::"
docker rm -f api > /dev/null
exit "$status"
