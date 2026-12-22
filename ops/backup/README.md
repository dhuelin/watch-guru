# Database backups

Every night a small Fly Machine in its own app (`watch-guru-backup`) dumps the
production database, checks that the dump can be read, encrypts it with
[age](https://age-encryption.org) and uploads it to a Cloudflare R2 bucket.
Then it pings a heartbeat URL, so a backup that **didn't** happen raises an
alert (#324). Issue: #325.

Why this shape:

- **Off Fly.** The database is unmanaged Fly Postgres on one volume. Fly's
  volume snapshots live next to it, in the same account; a copy in R2
  survives losing the volume, the app or the Fly account.
- **Encrypted with a key that isn't in the cloud.** The bucket and the backup
  machine only ever hold the *public* key. Whoever gets the R2 token gets
  unreadable files. The private key lives in the owner's password manager.
- **No GitHub Actions minutes.** The job runs on Fly's private network, so it
  reaches `watch-guru-db.internal` without a proxy or an exposed port.
- **Read-only database role.** The job logs in as `backup`, which can read
  everything and change nothing.
- **Retention in R2**, by a lifecycle rule, not by the script: the job's token
  never needs to delete anything.

| File | What |
|---|---|
| `Dockerfile` | `postgres:17-alpine` client tools + `age` + `rclone` |
| `backup.sh` | dump → `pg_restore --list` check → encrypt → upload → size check → heartbeat |
| `restore.sh` | download/decrypt → restore into an **empty** database → row counts |

Files land at `watch-guru/<YYYY-MM>/watch-guru-<UTC timestamp>.dump.age`.

## Setup, once (owner, on the Mac)

Needs `flyctl` (signed in) and `brew install age`.

**1. Make the key pair.**

```bash
age-keygen -o ~/watch-guru-backup.key
```

It prints `Public key: age1…`. Save the **whole file** in the password manager
as "Watch Guru backup key", then delete it from the disk. Without it no backup
can be restored; with it, anyone with the bucket can read every account.

**2. R2 bucket and token** (Cloudflare dashboard → R2).

- Create bucket `watch-guru-backups`, location hint *Western Europe*.
- Bucket → Settings → Object lifecycle rules → *Delete objects 30 days after
  upload* (whole bucket).
- R2 → Manage API tokens → Create *Account API token*: permission **Object
  Read & Write**, apply to **watch-guru-backups only**. Note the Access Key
  ID, Secret Access Key and the Account ID.

**3. A read-only database role.**

```bash
fly postgres db list -a watch-guru-db          # the app's database name
fly postgres connect -a watch-guru-db
```

```sql
CREATE ROLE backup LOGIN PASSWORD '<long random password>';
GRANT pg_read_all_data TO backup;
```

**4. Heartbeat.** In the monitoring service chosen for #324 (or
[healthchecks.io](https://healthchecks.io), free), add a check with period
1 day and grace 3 hours. Copy its ping URL. The job calls the URL after a
good backup and `<url>/fail` after a failed one.

**5. The backup app.**

```bash
fly apps create watch-guru-backup
fly secrets set --stage -a watch-guru-backup \
  DATABASE_URL='postgres://backup:<password>@watch-guru-db.internal:5432/<db name>' \
  BACKUP_AGE_RECIPIENT='age1…' \
  R2_ACCOUNT_ID='…' R2_ACCESS_KEY_ID='…' R2_SECRET_ACCESS_KEY='…' \
  R2_BUCKET='watch-guru-backups' \
  HEARTBEAT_URL='https://hc-ping.com/…'
cd ops/backup
fly machine run . -a watch-guru-backup --region fra --name nightly \
  --schedule daily --vm-memory 512
```

That builds the image, starts one run straight away and then runs daily.
Check the first run:

```bash
fly logs -a watch-guru-backup     # ends with "backup ok: … (N tables, … bytes)"
```

**6. Fly snapshots as a second line.** Keep Fly's own daily volume snapshots
on and longer than the default:

```bash
fly volumes list -a watch-guru-db
fly volumes update <volume id> -a watch-guru-db --snapshot-retention 14
```

After changing this folder, update the machine with
`fly machine update <id> -a watch-guru-backup --dockerfile Dockerfile` from
here (`fly machine list -a watch-guru-backup` shows the id).

If the database is ever upgraded to a newer Postgres major version, raise the
`FROM` line too: `pg_dump` must be at least the server's version.

## Restore drill (every three months, and after setup)

A backup nobody has restored is a hope, not a backup. The drill restores the
newest file into a throwaway local database and prints row counts to compare
with the app.

```bash
brew install postgresql@17 age
export PATH="$(brew --prefix postgresql@17)/bin:$PATH"
# A scratch server (Docker or OrbStack; without them: initdb + pg_ctl from the
# same brew package)
docker run -d --name wg-drill -e POSTGRES_PASSWORD=drill -p 5544:5432 postgres:17
# Download the newest file from the R2 dashboard, then:
sh ops/backup/restore.sh ~/Downloads/watch-guru-….dump.age \
  <(pbpaste) 'postgres://postgres:drill@localhost:5544/postgres'
docker rm -f wg-drill
```

(Copy the key from the password manager before running; `<(pbpaste)` reads it
from the clipboard so it never touches the disk.) The script prints the number
of accounts and the latest migration; both should match production. Write the
date of the drill in the table below.

| Date | Backup restored | Accounts | Migration | By |
|---|---|---|---|---|
| | | | | |

## Real restore

If the production database is lost:

1. Create a fresh Postgres (`fly postgres create …`, see
   [DEPLOYMENT.md](../../docs/DEPLOYMENT.md)) and an empty database for the app.
2. Stop the API so nothing writes meanwhile:
   `fly scale count 0 -a watch-guru-api`.
3. Restore the newest backup into the **empty** database with `restore.sh`
   (from the Mac through `fly proxy 15432:5432 -a <new db app>`).
   `restore.sh` refuses a database that already has tables.
4. Point the API at it (`fly postgres attach` or the `SPRING_DATASOURCE_*`
   secrets), scale back to 1, and check sign-in and a library.
5. Point `DATABASE_URL` of `watch-guru-backup` at the new database, and
   recreate the `backup` role there.

Anything written after the last backup (at most a day) is lost. Plex and Trakt
syncs fill most of that back in on their next run.
