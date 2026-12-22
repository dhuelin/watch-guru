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
set -euo pipefail
image="$1"

docker run -d --name api --network host \
  -e DATABASE_URL='postgres://watchguru:watchguru@localhost:5432/watchguru?sslmode=disable' \
  -e WATCH_GURU_AUTH_AUDIENCES='smoke-test-client' \
  -e WATCH_GURU_AUTH_SESSION_SECRET="$(openssl rand -base64 48)" \
  -e WATCH_GURU_CREDENTIALS_SECRET="$(openssl rand -base64 32)" \
  "$image" > /dev/null

status=1
for i in $(seq 1 60); do
  if curl -fsS http://localhost:8080/actuator/health 2>/dev/null | grep -q '"UP"'; then
    echo "Healthy after ~$((i * 3))s"
    status=0
    break
  fi
  if [ "$(docker inspect -f '{{.State.Running}}' api)" != "true" ]; then
    echo "::error::The container exited before becoming healthy."
    break
  fi
  sleep 3
done
[ "$status" -eq 0 ] || echo "::error::The image did not report UP on /actuator/health."

# The image starts from an AOT cache built by its own training run (#330). A
# JVM that cannot use it still starts, only minutes slower on Fly, so say so
# here rather than find out from a slow deploy.
if [ "$status" -eq 0 ] && docker logs api 2>&1 | grep -qiE '\[(aot|cds)[^]]*\].*(unable|error|mismatch|disabled)'; then
  echo "::error::The JVM did not use the image's AOT cache; see the log below."
  status=1
fi

echo "::group::Container log"
docker logs api 2>&1 | tail -200
echo "::endgroup::"
docker rm -f api > /dev/null
exit "$status"
