#!/usr/bin/env bash
# Run the backend on this machine with a mock sign-in server, for the
# simulator's "Sign in as test user".
#
#   tools/dev-backend.sh            # backend on :8080, mock issuer on :8081
#   tools/preview-ios.sh --local .  # then, in another terminal
#
# Sign in with Apple does not work in the iOS simulator (Apple's server answers
# the simulator with 401, and the app sees AuthorizationError 1000), so Debug
# simulator builds offer a test sign-in instead. This script is the other half:
#
#   - starts ghcr.io/navikt/mock-oauth2-server on localhost:8081 with
#     tools/dev-signin/mock-oidc.json, which mints a token for any test user
#     the app names, carrying the app's nonce;
#   - runs the backend trusting that issuer and NOTHING else: Apple and Google
#     tokens are refused here, so no real account can be reached through it.
#
# Postgres comes from backend/compose.yaml as usual, and its data persists
# between runs. Search and title details need TMDB_API_TOKEN in the
# environment, as for any local backend (see the README).
#
# Needs Docker and JDK 25 or newer (the backend's Java version).
#
# Options:
#   --stop       stop the mock issuer and exit
#   -h, --help   show this
set -euo pipefail

usage() { sed -n '2,/^set -euo/{/^set -euo/d;s/^# \{0,1\}//;p;}' "$0"; }

container=watch-guru-mock-oidc
port=8081

case "${1:-}" in
  --stop) docker rm -f "$container" >/dev/null 2>&1 || true; echo "Mock issuer stopped."; exit 0 ;;
  -h|--help) usage; exit 0 ;;
  "") ;;
  *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
esac

die() { echo "error: $*" >&2; exit 1; }
step() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }

repo="$(git -C "$(dirname "$0")/.." rev-parse --show-toplevel)"
command -v docker >/dev/null || die "Docker is needed for the mock issuer and Postgres."
docker info >/dev/null 2>&1 || die "Docker is installed but not running. Start Docker Desktop."

step "Starting the mock sign-in server on localhost:$port"
docker rm -f "$container" >/dev/null 2>&1 || true
docker run -d --name "$container" -p "127.0.0.1:$port:8080" \
  -e JSON_CONFIG="$(cat "$repo/tools/dev-signin/mock-oidc.json")" \
  ghcr.io/navikt/mock-oauth2-server:8.0.1 >/dev/null
# Straight after the start, so a mock that never comes up is removed too.
trap 'docker rm -f "$container" >/dev/null 2>&1 || true' EXIT
for _ in $(seq 1 30); do
  curl -fsS "http://localhost:$port/dev/.well-known/openid-configuration" >/dev/null 2>&1 && break
  sleep 1
done
curl -fsS "http://localhost:$port/dev/.well-known/openid-configuration" >/dev/null \
  || die "the mock issuer did not come up; see: docker logs $container"

[[ -n "${TMDB_API_TOKEN:-}" ]] || echo "note: TMDB_API_TOKEN is not set, so search and title details will fail."

step "Starting the backend on localhost:8080 (Ctrl-C stops both)"
# Overriding issuers[0] replaces the whole list: Apple and Google are not
# trusted by this backend. The secret is fixed so sessions survive a restart;
# it signs nothing outside this machine.
export WATCH_GURU_AUTH_AUDIENCES=dev.huelin.watchguru
export WATCH_GURU_AUTH_SESSION_SECRET=local-development-only-not-a-secret-0123456789
cd "$repo/backend"
./mvnw -q spring-boot:run -Dspring-boot.run.arguments="\
--watch-guru.auth.issuers[0].name=dev \
--watch-guru.auth.issuers[0].uri=http://localhost:$port/dev \
--watch-guru.auth.issuers[0].trust-email-verification=false \
--watch-guru.auth.require-https=false"
