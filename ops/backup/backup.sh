#!/bin/sh
# Dump the database, check the dump, encrypt it and upload it to R2.
#
# Required environment (Fly secrets on the backup app):
#   DATABASE_URL            postgres://backup:...@watch-guru-db.internal:5432/<db>
#   BACKUP_AGE_RECIPIENT    age public key (age1...); the private key never
#                           leaves the owner's password manager
#   R2_ACCOUNT_ID, R2_ACCESS_KEY_ID, R2_SECRET_ACCESS_KEY, R2_BUCKET
# Optional:
#   BACKUP_PREFIX           folder in the bucket (default: watch-guru)
#   HEARTBEAT_URL           POSTed after a good backup (dead man's switch);
#                           "$HEARTBEAT_URL/fail" is POSTed, with the reason as
#                           the body, when one fails. Skipped when unset.
#   HEARTBEAT_TOKEN         sent as "Authorization: Bearer <token>" if set
#   RCLONE_REMOTE           override the upload target (tests use a local path)
set -eu
export RCLONE_CONFIG="${RCLONE_CONFIG:-/dev/null}"
# Never hang on an unreachable database or behind a migration's lock.
export PGCONNECT_TIMEOUT="${PGCONNECT_TIMEOUT:-30}"

HEARTBEAT_URL="${HEARTBEAT_URL%/}"
reason="unexpected error"
work=""

ping() { # ping <path suffix> <body>
  [ -n "${HEARTBEAT_URL:-}" ] || return 0
  if [ -n "${HEARTBEAT_TOKEN:-}" ]; then
    curl -fsS -m 10 --retry 3 -H "Authorization: Bearer $HEARTBEAT_TOKEN" \
      --data-raw "$2" "$HEARTBEAT_URL$1" >/dev/null
  else
    curl -fsS -m 10 --retry 3 --data-raw "$2" "$HEARTBEAT_URL$1" >/dev/null
  fi
}

# One exit path: every failure, including ones outside fail(), pings /fail.
on_exit() {
  rc=$?
  [ -z "$work" ] || rm -rf "$work"
  if [ "$rc" -ne 0 ]; then
    echo "backup FAILED: $reason" >&2
    ping /fail "$reason" || echo "warning: failure ping failed" >&2
  fi
}
trap on_exit EXIT
# Rarely fires on Fly (the shell waits for pg_dump before running it, and the
# machine is killed soon after); a missed heartbeat covers that case.
trap 'reason="interrupted"; exit 1' INT TERM HUP

fail() { reason="$*"; exit 1; }

for var in DATABASE_URL BACKUP_AGE_RECIPIENT; do
  eval "[ -n \"\${$var:-}\" ]" || fail "$var is not set"
done

if [ -z "${RCLONE_REMOTE:-}" ]; then
  for var in R2_ACCOUNT_ID R2_ACCESS_KEY_ID R2_SECRET_ACCESS_KEY R2_BUCKET; do
    eval "[ -n \"\${$var:-}\" ]" || fail "$var is not set"
  done
  # rclone remote "r2" from environment only: no config file with keys on disk.
  export RCLONE_CONFIG_R2_TYPE=s3
  export RCLONE_CONFIG_R2_PROVIDER=Cloudflare
  export RCLONE_CONFIG_R2_ACCESS_KEY_ID="$R2_ACCESS_KEY_ID"
  export RCLONE_CONFIG_R2_SECRET_ACCESS_KEY="$R2_SECRET_ACCESS_KEY"
  export RCLONE_CONFIG_R2_ENDPOINT="https://$R2_ACCOUNT_ID.r2.cloudflarestorage.com"
  # The token is scoped to one bucket and cannot list or create buckets.
  export RCLONE_CONFIG_R2_NO_CHECK_BUCKET=true
  RCLONE_REMOTE="r2:$R2_BUCKET"
fi

prefix="${BACKUP_PREFIX:-watch-guru}"
stamp="$(date -u +%Y-%m-%dT%H%M%SZ)"
month="$(date -u +%Y-%m)"
name="watch-guru-$stamp.dump.age"
work="$(mktemp -d)"

echo "dumping database"
timeout 3600 pg_dump --format=custom --compress=9 --no-owner --no-acl \
  --lock-wait-timeout=60s --file="$work/db.dump" "$DATABASE_URL" \
  || fail "pg_dump failed or timed out"

# A dump that pg_restore cannot read is worse than none: it looks like a backup.
pg_restore --list "$work/db.dump" > "$work/toc" || fail "dump is unreadable"
entries="$(grep -c ' TABLE DATA ' "$work/toc" || true)"
[ "$entries" -gt 0 ] || fail "dump has no table data"

age --encrypt --recipient "$BACKUP_AGE_RECIPIENT" \
  --output "$work/$name" "$work/db.dump" || fail "encryption failed"
rm -f "$work/db.dump"

size="$(wc -c < "$work/$name" | tr -d ' ')"
target="$RCLONE_REMOTE/$prefix/$month/$name"
echo "uploading $size bytes to $prefix/$month/$name"
# rclone checks size and MD5 of the upload itself.
rclone copyto "$work/$name" "$target" || fail "upload failed"

# The first good backup of each month is also kept under monthly/ (a longer
# lifecycle rule applies there), for damage that is only noticed weeks later.
if ! rclone lsf "$RCLONE_REMOTE/$prefix/monthly/" 2>/dev/null | grep -q "^watch-guru-$month-"; then
  rclone copyto "$work/$name" "$RCLONE_REMOTE/$prefix/monthly/$name" \
    || fail "monthly copy failed"
fi

msg="backup ok: $name ($entries tables, $size bytes)"
echo "$msg"
ping "" "$msg" || echo "warning: heartbeat ping failed" >&2
