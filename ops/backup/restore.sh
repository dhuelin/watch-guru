#!/bin/sh
# Restore an encrypted backup into a database.
#
#   restore.sh <backup file or remote path> <age identity file> <target url>
#
# The target must be an EMPTY database (a scratch one for a drill, or a fresh
# production database after a loss). The script refuses a target that already
# has tables, so it can never overwrite live data by mistake. The restore runs
# in one transaction: if it fails, the target stays empty and can be retried.
#
# The backup can be a local file, or a path in the bucket such as
# r2:<bucket>/watch-guru/2026-12/watch-guru-....dump.age (needs R2_ACCOUNT_ID,
# R2_ACCESS_KEY_ID and R2_SECRET_ACCESS_KEY, as for backup.sh).
set -eu
export RCLONE_CONFIG="${RCLONE_CONFIG:-/dev/null}"

[ $# -eq 3 ] || { sed -n '2,14p' "$0"; exit 2; }
src="$1"; identity="$2"; target="$3"

# The decrypted dump is every account's data: remove it on any exit.
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
trap 'exit 1' INT TERM HUP

if [ -f "$src" ]; then
  cp "$src" "$work/backup.age"
else
  case "$src" in
    r2:*)
      for var in R2_ACCOUNT_ID R2_ACCESS_KEY_ID R2_SECRET_ACCESS_KEY; do
        eval "[ -n \"\${$var:-}\" ]" || { echo "$var is not set" >&2; exit 2; }
      done
      export RCLONE_CONFIG_R2_TYPE=s3 RCLONE_CONFIG_R2_PROVIDER=Cloudflare
      export RCLONE_CONFIG_R2_ACCESS_KEY_ID="$R2_ACCESS_KEY_ID"
      export RCLONE_CONFIG_R2_SECRET_ACCESS_KEY="$R2_SECRET_ACCESS_KEY"
      export RCLONE_CONFIG_R2_ENDPOINT="https://$R2_ACCOUNT_ID.r2.cloudflarestorage.com"
      export RCLONE_CONFIG_R2_NO_CHECK_BUCKET=true
      ;;
  esac
  rclone copyto "$src" "$work/backup.age"
fi

age --decrypt --identity "$identity" --output "$work/db.dump" "$work/backup.age"

existing="$(psql "$target" -Atc "select count(*) from information_schema.tables where table_schema = 'public'")"
if [ "$existing" != "0" ]; then
  echo "target already has $existing tables in public; refusing to restore over it" >&2
  exit 1
fi

pg_restore --no-owner --no-acl --exit-on-error --single-transaction \
  --dbname="$target" "$work/db.dump"

echo "restored. compare with production:"
psql "$target" -At -F "$(printf '\t')" -c "
  select 'accounts', count(*) from app_user
  union all select 'latest migration', (select version::bigint from flyway_schema_history
                                        where success order by installed_rank desc limit 1)
"
