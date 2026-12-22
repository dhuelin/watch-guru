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
#   HEARTBEAT_URL           pinged after a good backup (dead man's switch);
#                           "$HEARTBEAT_URL/fail" is pinged when one fails
#   RCLONE_REMOTE           override the upload target (tests use a local path)
set -eu
export RCLONE_CONFIG="${RCLONE_CONFIG:-/dev/null}"

fail() {
  echo "backup FAILED: $*" >&2
  if [ -n "${HEARTBEAT_URL:-}" ]; then
    curl -fsS -m 10 --retry 3 "$HEARTBEAT_URL/fail" >/dev/null || true
  fi
  exit 1
}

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
trap 'rm -rf "$work"' EXIT

echo "dumping database"
pg_dump --format=custom --compress=9 --no-owner --no-acl \
  --file="$work/db.dump" "$DATABASE_URL" || fail "pg_dump"

# A dump that pg_restore cannot read is worse than none: it looks like a backup.
entries="$(pg_restore --list "$work/db.dump" | grep -c ' TABLE DATA ')" \
  || fail "dump is unreadable"
[ "$entries" -gt 0 ] || fail "dump has no table data"

age --encrypt --recipient "$BACKUP_AGE_RECIPIENT" \
  --output "$work/$name" "$work/db.dump" || fail "encrypt"
rm -f "$work/db.dump"

size="$(wc -c < "$work/$name" | tr -d ' ')"
target="$RCLONE_REMOTE/$prefix/$month/$name"
echo "uploading $size bytes to $prefix/$month/$name"
rclone copyto "$work/$name" "$target" || fail "upload"

remote_size="$(rclone size --json "$target" | sed -n 's/.*"bytes":\([0-9]*\).*/\1/p')"
[ "$remote_size" = "$size" ] || fail "uploaded size $remote_size != $size"

echo "backup ok: $name ($entries tables, $size bytes)"
if [ -n "${HEARTBEAT_URL:-}" ]; then
  curl -fsS -m 10 --retry 3 "$HEARTBEAT_URL" >/dev/null \
    || echo "warning: heartbeat ping failed" >&2
fi
