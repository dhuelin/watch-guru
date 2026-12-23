# Database backups

Every night a small Fly Machine in its own app (`watch-guru-backup`) dumps the
production database, checks that the dump can be read, encrypts it with
[age](https://age-encryption.org) and uploads it to a Cloudflare R2 bucket.
Then it pings a heartbeat URL, so a backup that **didn't** happen raises an
alert (#324). Issue: #325.

Why this shape:

- **Off Fly, and locked.** The database is unmanaged Fly Postgres on one
  volume. Fly's volume snapshots live next to it, in the same account; a copy
  in R2 survives losing the volume, the app or the Fly account. The job's R2
  token can write, so an R2 **bucket lock** stops anyone, including someone
  who steals that token, from deleting or overwriting a backup for 14 days.
- **Encrypted with a key that isn't in the cloud.** The bucket and the backup
  machine only ever hold the *public* key. Whoever gets the R2 token gets
  unreadable files. The private key lives in the owner's password manager.
- **No GitHub Actions minutes.** The job runs on Fly's private network, so it
  reaches `watch-guru-db.internal` without a proxy or an exposed port.
- **Read-only database role.** The job logs in as `backup`, which can read
  everything and change nothing.
- **Retention in R2**, by lifecycle rules, not by the script: daily copies for
  30 days, and the first good backup of each month (under `monthly/`) for
  a year, for damage that is only noticed weeks later.

| File | What |
|---|---|
| `Dockerfile` | `postgres:18-alpine` client tools + `age` 1.4 (built from source, for post-quantum keys) + `rclone` |
| `backup.sh` | dump → `pg_restore --list` check → encrypt → upload → heartbeat; any failure pings `/fail` |
| `restore.sh` | download/decrypt → restore into an **empty** database in one transaction → row counts |

Files land at `watch-guru/<YYYY-MM>/watch-guru-<UTC timestamp>.dump.age`, plus
`watch-guru/monthly/…` for the first one of each month.

## Setup, once (owner, on the Mac)

Needs `flyctl` (signed in) and `brew install age`.

**1. Make the key pair.**

```bash
age-keygen -o ~/watch-guru-backup.key
```

It prints the public key. Recent `age` makes a post-quantum key (`age1pq1…`,
about 2,000 characters); `age-keygen -y ~/watch-guru-backup.key` shows it
again. Save the **whole file** in the password manager
as "Watch Guru backup key", and keep a **second copy** somewhere else (a
printout in a drawer, or a second vault). Then delete it from the disk. Lose
both copies and every backup is unreadable; anyone who has it and the bucket
can read every account.

**2. R2 bucket and token** (Cloudflare dashboard → R2).

- Create bucket `watch-guru-backups`, location hint *Western Europe*.
- Bucket → Settings → **Object lifecycle rules**, two rules:
  - prefix `watch-guru/monthly/`: delete objects 365 days after upload;
  - prefix `watch-guru/20`: delete objects 30 days after upload. Not just
    `watch-guru/`, which would also delete the monthly copies after 30 days;
    `watch-guru/20` matches the daily folders like `watch-guru/2026-12/` only.
- Bucket → Settings → **Bucket lock rules** → add rule `keep-14d`, whole
  bucket, retention 14 days. Locked objects can't be deleted or overwritten,
  not even with a valid token; the lock wins over the lifecycle rules.
- R2 → Manage API tokens → Create *Account API token*: permission **Object
  Read & Write**, apply to **watch-guru-backups only**. Note the Access Key
  ID, Secret Access Key and the Account ID.

**3. A read-only database role.**

```bash
openssl rand -hex 32                           # the role's password (hex: safe in a URL)
fly postgres db list -a watch-guru-db          # the app's database name
fly postgres connect -a watch-guru-db
```

```sql
SHOW server_version;   -- must be 18 or lower, else raise FROM in the Dockerfile
CREATE ROLE backup LOGIN PASSWORD '<the hex password>';
GRANT pg_read_all_data TO backup;
```

**4. Heartbeat.** The job POSTs to `HEARTBEAT_URL` after a good backup and to
`HEARTBEAT_URL/fail` (with the reason) after a failed one, with
`Authorization: Bearer $HEARTBEAT_TOKEN`. The endpoint lives in
`dhuelin/huelin-ops` (#324):

- `HEARTBEAT_URL=https://ops.huelin.dev/hooks/heartbeat/watch-guru-db-backup`
- the token is already in the Mac's Keychain; step 5 copies it to Fly without
  showing it;
- a failure alerts at once; no ping for 27 hours alerts once, and the next good
  ping sends an all-clear;
- watching starts with the **first** ping, so check that the first run in
  step 5 ends with `backup ok`: a job that never ran raises no alert.

**5. The backup app.**

Put these lines together in a password-manager note (never at the shell
prompt, where they would land in `~/.zsh_history`):

```
DATABASE_URL=postgres://backup:<hex password>@watch-guru-db.internal:5432/<db name>
BACKUP_AGE_RECIPIENT=age1…
R2_ACCOUNT_ID=…
R2_ACCESS_KEY_ID=…
R2_SECRET_ACCESS_KEY=…
R2_BUCKET=watch-guru-backups
HEARTBEAT_URL=https://ops.huelin.dev/hooks/heartbeat/watch-guru-db-backup
```

Copy the note, then:

```bash
fly apps create watch-guru-backup
pbpaste | fly secrets import --stage -a watch-guru-backup
fly secrets set --stage -a watch-guru-backup \
  HEARTBEAT_TOKEN="$(security find-generic-password -a watch-guru-backup -s huelin-ops-heartbeat-token -w)"
cd ops/backup
fly machine run . -a watch-guru-backup --region fra --name nightly \
  --schedule daily --vm-memory 512
```

That builds the image, starts one run straight away and then runs daily.
Check the first run:

```bash
fly machine list -a watch-guru-backup            # the "nightly" machine and its state
fly logs -a watch-guru-backup --no-tail          # ends with "backup ok: … (N tables, … bytes)"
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
brew install postgresql@18 age                   # same major version as production
export PATH="$(brew --prefix postgresql@18)/bin:$PATH"
# A scratch server (Docker or OrbStack; without them: initdb + pg_ctl from the
# same brew package)
docker run -d --name wg-drill -e POSTGRES_PASSWORD=drill -p 5544:5432 postgres:18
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

1. Stop the API so nothing writes meanwhile:
   `fly scale count 0 -a watch-guru-api`. This destroys the API machines
   (they come back from the latest release, with current secrets, in step 5);
   note the count from `fly scale show -a watch-guru-api` first.
2. Create a fresh Postgres with the **same major version** as the backup
   (`SHOW server_version` from the drill table, or 18):
   `fly postgres create --name watch-guru-db2 --region fra --vm-size shared-cpu-1x --volume-size 10 --initial-cluster-size 1 --image-ref flyio/postgres-flex:18`.
   It prints the `postgres` password once: keep it.
3. Detach the old database and attach the new one; attach creates the empty
   database and the app's user:
   ```bash
   fly secrets unset DATABASE_URL -a watch-guru-api --stage
   fly postgres attach watch-guru-db2 -a watch-guru-api --database-name watch_guru_api
   ```
   If the API reads `SPRING_DATASOURCE_*` instead (see
   [DEPLOYMENT.md](../../docs/DEPLOYMENT.md), Required configuration), set
   those to the new URL too.
4. In one terminal `fly proxy 15432:5432 -a watch-guru-db2`; in another,
   with the key from the password manager on the clipboard:
   ```bash
   sh ops/backup/restore.sh ~/Downloads/watch-guru-….dump.age <(pbpaste) \
     'postgres://postgres:<password from step 2>@localhost:15432/watch_guru_api'
   ```
   `restore.sh` refuses a database that already has tables, and runs in one
   transaction, so a failed attempt leaves it empty for another try.
5. `fly scale count <count from step 1> -a watch-guru-api`, then check
   sign-in and a library.
6. Create the `backup` role on the new database (step 3 of the setup) and
   point `DATABASE_URL` of `watch-guru-backup` at `watch-guru-db2.internal`.

Anything written after the last backup (at most a day) is lost. Plex and Trakt
syncs fill most of that back in on their next run.
