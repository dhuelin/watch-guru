# Build, test and deployment

The GitHub workflows. The build ones are path-filtered so a change to
one component does not spin up another's toolchain, which matters most for
iOS, since macOS runner minutes cost several times a Linux minute.

| Workflow | Trigger | Does |
|---|---|---|
| `backend.yml` | push to `dev` or PR, touching `backend/**` | Build, full test suite against a Testcontainers Postgres, OpenAPI drift check |
| `android.yml` | push to `dev` or PR, touching `android/**`, the `tools/check-*.py` it runs, or `VERSION` | `assembleDebug` and unit tests |
| `ios.yml` | PR that is not a draft, touching `ios/**`, the `tools/check-*.py` it runs, or `VERSION` (not again on merge; or by hand) | XcodeGen, build and test on a simulator |
| `deploy-backend.yml` | push to `main` touching `backend/**`, a `v*` tag, *Run workflow* on `main` | Test → build image → publish to GHCR → deploy; with a digest, only the deploy ([Going back](#going-back)) |
| `release-android.yml` | push to `main` touching `android/**` or `VERSION`, a `v*` tag, *Run workflow* (by hand or from `android-nightly.yml`) | Signed App Bundle; on a tag or *Run workflow*, uploaded to Play when configured; on a tag, also a GitHub release with the `.aab` attached |
| `android-nightly.yml` | once a day, scheduled for 01:37 UTC; GitHub may start it hours later | Starts *Release Android* on `dev` if the Android app changed since the last `dev` build |
| `release-ios.yml` | *Run workflow* (by hand or from `ios-nightly.yml`), a `v*` tag | Archive, cloud-sign and upload to TestFlight (see below) |
| `ios-nightly.yml` | once a day, scheduled for 01:17 UTC but usually started between 07:00 and 09:00 | Starts *Release iOS* on `dev` if the iOS app changed since the last `dev` build |
| `migrations.yml` | PR touching `backend/src/main/resources/db/migration/**` | One number per migration, above everything on `dev`; re-run it right before merging ([Migrations](#migrations)) |
| `translations.yml` | push to `dev` or PR, touching the texts of either app or `l10n.json` | Every text in every language, placeholders intact |
| `website.yml` | PR touching `website/**` or the policy documents; push to `main` touching them, or by hand | Tests; from `main`, deploys the Worker |
| `branch-name.yml` | every PR | Into `dev`: branch must be `feature/…` or `bugfix/…`; into `main`: only from `dev` (see Branches) |

## Backend image

`backend/Dockerfile` is a multi-stage build:

- **Java 25**, matching what `pom.xml` targets. The base images are named
  by tag, so every image build takes the base of that day.
- **Maven and every dependency are a layer of their own** (stage `deps`,
  #432), about 1,260 files that change only with the wrapper, the POM or the
  base image. In the layer, not in a cache mount: no layer cache carries a
  mount, and a CI runner starts with an empty one. *Backend* keeps the layer
  in the GitHub Actions cache (scope `backend-deps`), written by pushes to
  `dev` only and read by every pull request, so a pull request that leaves
  the three alone builds its image without asking Maven Central for
  anything. A pull request that changes the POM or the wrapper downloads
  everything on each of its runs (pull request runs do not write the
  cache), and so does the first push to `dev` after it, which then keeps
  the new layer. When the image behind the base tag changes, every pull
  request run downloads everything until the next push to `dev` that
  touches the backend has kept the new layer; that was at least three
  times between 24 November and 21 December 2026. GitHub removes a cache
  entry nobody has read for seven days, so after a week without a backend
  build the same holds.
- *Deploy backend* does not ask for that cache. It uses its own (the
  default scope), which only its runs on `main` and on release tags write,
  and which now holds the dependencies too. A run for a release tag cannot
  read what runs on `main` wrote (a tag reads its own caches and the
  default branch's), so a tag build still downloads everything.
- The fat jar is **unpacked into layers** (`-Djarmode=tools ... extract --layers`,
  no `--launcher`: `application.jar` plus `lib/`, a plain class path) so
  dependencies and application classes are separate image layers. Without
  this, changing one class re-pushes the whole ~70MB jar.
- **AOT cache** (#330): a training run at build time builds the Spring context
  without a database and writes `app.aot` (JDK 25, `-XX:AOTCacheOutput`);
  every start maps it with `-XX:AOTCache=app.aot`. Both pin `-XX:+UseSerialGC`
  and must keep matching. The "Image starts" check runs with
  `-XX:AOTMode=on`, so it fails if the cache is unusable; production stays on
  the default `auto` and only starts slower. The cache layer (~140MB) changes
  with every build.
- Runs as an **unprivileged user**; `/app` stays root-owned, so it writes
  nothing outside `/tmp`.
- `MaxRAMPercentage` rather than a fixed heap, so one image behaves sensibly on
  a 512MB and a 4GB allocation. 60%, which leaves about 400MB of Fly's 1GB for
  everything beside the heap; 512MB of swap takes a short peak. Whether the
  machine ever ran out of memory: `flyctl machine status <id>` lists it under
  the events.
- **Stopping** (#451): Fly sends SIGTERM and waits 40 seconds, the app gives
  running requests 30. A job on a schedule or a sync under way is cut off and
  starts again at its next run, Trakt and Plex from the last place they saved.
  A full Plex re-read has to be asked for again. New connections are refused
  from the first second, so a slow request makes the pause of a deploy longer
  for everybody else.

There is deliberately **no `HEALTHCHECK`**: the JRE image carries no curl or
wget, and installing one purely to call a URL the orchestrator can already
reach is not worth it. Point the platform's probe at `/actuator/health`, which
is exposed and unauthenticated.

Images are published to `ghcr.io/<owner>/watch-guru/backend`, tagged by branch,
by full commit SHA, and by semver on a release tag. `latest` moves **only
on a release tag**, never on a push to main — otherwise "which image is running"
becomes unanswerable after the fact. Each push is attested with build
provenance, so an image can be traced to the commit and workflow that made it.

## Deploying

The target is **Fly.io**, configured in [`backend/fly.toml`](../backend/fly.toml).
The `deploy` job rolls out the image by digest — the exact one the tests in the
same run passed against, not a tag that could have moved since.

It runs against a GitHub `production` environment, so the deploy can require a
manual approval and the runtime secrets live on the environment rather than on
the repository. Until `FLY_API_TOKEN` is set there, the job reports what is
missing and succeeds, rather than turning every push to main red.

### What happens in a deploy

1. The tests run, the image is built, and it is started once in CI against an
   empty database.
2. Fly starts the new image beside the running one, in a temporary machine
   (`release_command` in `backend/fly.toml`). It migrates the production
   database, builds the whole application and exits. **If that fails, the
   deploy ends there and the old version keeps serving**: a migration that
   does not fit the rows in production, a missing secret, a bean that cannot
   start. A migration that fails leaves nothing behind, since Postgres takes
   the whole file back; the ones before it in the same deploy stay.
3. The machine is replaced. There is only one, so the API is away while the
   new one starts (about 36 seconds on 24 December 2026). Keep deploys out of
   the evening.

### Migrations

While step 2 migrates, until step 3 is done, and after a rollback, the version
before runs against the newer schema. A missing table or column stops it at
the start if an entity maps it, and at the first query otherwise (more than
half of the tables have no entity, so a clean start proves little). So:

- **A migration only adds.** New tables, new columns that may be null or have
  a default, new indexes.
- **Dropping, renaming or tightening waits one release.** First a release whose
  code no longer uses the old column (or fills the new one); the drop, the
  `NOT NULL` or the new type comes with the release after it has proven itself.
- A new unique index or constraint is tightening too: the version before must
  already respect it. Rows that break it are dealt with in the same file,
  before it.
- The old version is serving meanwhile, and an `ALTER TABLE` that waits for one
  open query makes every later query wait behind it. Start a file that alters
  a busy table with `SET LOCAL lock_timeout = '5s';`: it then fails, the deploy
  ends, and it can be run again. Without that line a wait for a lock ends after
  20 seconds (`connection-init-sql` in `application.yaml`).
- An index on a big table locks it against writes while it is built: use
  `CREATE INDEX CONCURRENTLY` in a migration of its own. It runs outside a
  transaction, and waits for every open transaction, also only 20 seconds: a
  long one, such as a backup, makes it fail. For longer, begin the file with
  `SET lock_timeout = '10min';` and end it with `SET lock_timeout = '20s';`,
  because the connection goes back to the app, and put
  `executeInTransaction=false` in a file beside it named like it plus `.conf`.
  If it fails, drop the half-built index and delete its row
  (`DELETE FROM flyway_schema_history WHERE NOT success;`), or the next deploy
  is refused.
- **Every migration has a version of its own, above everything on dev.** Two
  pull requests that each add the next number are both green on their own and
  break dev together (#553, #560). The *Migrations* workflow checks it with
  dhuelin/app-ci's `tools/check-migrations.py`, and that no migration on dev
  was changed. Right before merging a pull request that adds a migration,
  re-run that workflow, because it fetches the current dev: the check that ran
  when the pull request was pushed knows nothing of what
  merged after it.

### Going back

A deploy that went through and still turned out bad, from a phone or a
computer:

1. Open the bad run of **Deploy backend** and copy **Running before** from its
   summary (`sha256:…`), or the last good run and copy **This deploy**.
2. **Run workflow**, branch `main` (the form offers `dev` first), paste it as
   the digest. It takes only images this workflow built. Tests and build are
   skipped, so it is quick.
3. Put `main` right with a pull request. The next deploy from `main` brings
   back whatever is on it.

One version back is safe. Further back works only if no migration in between
dropped or tightened anything: a rollback skips step 2, so nothing checks
that first. GitHub keeps one waiting run, so a merge into `main` while the
rollback waits for its turn replaces it.

Without GitHub, from a checkout with flyctl signed in: `flyctl deploy --config
backend/fly.toml --image ghcr.io/dhuelin/watch-guru/backend@sha256:…
--skip-release-command --ha=false`.

The database stays as it is. That works because migrations only add; it does
not undo data the newer version wrote. If data has to go back too, that is a
restore from the nightly backup (see [Backups](#backups)).

Deploys from before the summary existed: `flyctl releases -a watch-guru-api
--image` lists their images.

### Why the machine never sleeps

`fly.toml` sets `auto_stop_machines = false` and `min_machines_running = 1`,
which is not the cheap default. Three jobs run on cron inside this process —
the Trakt sync, the new-episode scan and the IMDb ratings import. A suspended
machine runs none of them, and the failure is invisible: the API answers
normally, because a request wakes it, while nothing has synced for days.

### First-time setup

Once, from a machine with [flyctl](https://fly.io/docs/flyctl/install/)
installed and `flyctl auth login` done.

**1. Create the app and its database.**

Fly has two Postgres offerings and they are not close in price. `fly postgres`
is the *unmanaged* one: a Postgres machine Fly provisions and then leaves to
you, at roughly the cost of the machine and its volume, with no support and no
backups you did not arrange. `fly mpg` is the managed one, with automatic
backups, failover and support, starting around ten times that. For a prototype
nobody is relying on yet, unmanaged is the honest choice — but it is a choice,
and the day somebody's viewing history is in there it should be revisited.
That day came in December 2026: see [Backups](#backups) for what replaces the
missing managed backups.

```bash
flyctl apps create watch-guru-api
flyctl postgres create --name watch-guru-db --region fra \
  --vm-size shared-cpu-1x --vm-memory 1024 --volume-size 10 --initial-cluster-size 1
flyctl postgres attach watch-guru-db --app watch-guru-api
```

The memory matters: with Fly's default of 256 MB the database froze for a
minute at a time on 1 January 2027, and the apps said "Offline" (#714).

`attach` sets `DATABASE_URL` on the app in libpq's URL form. Spring does not
read that variable — it wants `spring.datasource.url` in JDBC form with the
credentials separate — so `DatabaseUrlEnvironmentPostProcessor` translates it
at startup. Nothing further is needed, and an explicit `SPRING_DATASOURCE_URL`
still wins if you ever set one.

**2. Generate the two secrets the service will not start without.**

```bash
openssl rand -base64 48   # WATCH_GURU_AUTH_SESSION_SECRET
openssl rand -base64 32   # WATCH_GURU_CREDENTIALS_SECRET
```

Keep both. Losing the first signs everyone out; losing the second makes every
stored third-party token permanently unreadable.

**3. Set the secrets.**

```bash
flyctl secrets set --app watch-guru-api \
  WATCH_GURU_AUTH_SESSION_SECRET='...' \
  WATCH_GURU_CREDENTIALS_SECRET='...' \
  WATCH_GURU_AUTH_AUDIENCES='<google-web-client-id>,<google-ios-client-id>,dev.huelin.watchguru,dev.huelin.watchguru.signin' \
  TMDB_API_TOKEN='...'
```

Of those four, two are needed for the service to start at all —
`WATCH_GURU_AUTH_SESSION_SECRET` and `WATCH_GURU_AUTH_AUDIENCES`, both of
which fail closed rather than defaulting to something permissive.
`TMDB_API_TOKEN` is not: without it the service boots and answers, and every
catalogue lookup comes back empty. So it can be added afterwards, with one
command, whenever the key arrives:

```bash
flyctl secrets set --app watch-guru-api TMDB_API_TOKEN='eyJ...'
```

`WATCH_GURU_AUTH_AUDIENCES` is the one to get right. It lists one entry per
sign-in provider, comma-separated: the Google *web* client id for Android, and
the iOS bundle id `dev.huelin.watchguru` for Sign in with Apple, whose tokens
carry the bundle id as their audience. Leave either out and that platform's
sign-in is rejected while the other works.

The **same** Google *web* client id has to appear in three places or Google
sign-in fails:

| Place | How it gets there |
|---|---|
| This secret | `flyctl secrets set` above |
| The Android build | `GOOGLE_WEB_CLIENT_ID` secret on the `android-release` environment |
| Google Cloud Console | The OAuth client it came from |

A mismatch produces a rejected token, not a helpful message. It is the single
most common way a first deployment fails.

**4. Make the image pullable.**

Fly pulls the image from GHCR itself, and a package is private even when its
repository is public. Open
`https://github.com/users/dhuelin/packages/container/watch-guru%2Fbackend/settings`
and change the visibility to public — once. Otherwise `flyctl deploy` fails on
an unauthorized pull, which reads like a Fly problem and is not one.

**5. Give CI a deploy token.**

```bash
flyctl tokens create deploy --app watch-guru-api --expiry 8760h
```

Put it on the repository's `production` environment as the secret
`FLY_API_TOKEN`. The next push to `main` that touches `backend/` deploys, or
run the workflow by hand with **Run workflow**.

**6. Point the apps at it.**

The Android release build bakes the API URL in, so set
`ANDROID_API_BASE_URL` on the `android-release` environment to
`https://watch-guru-api.fly.dev/` — with the trailing slash. The release
workflow refuses to build without it.

### Backups

The database is backed up every night, encrypted, to Cloudflare R2 by a
scheduled Fly Machine (`watch-guru-backup`), with a heartbeat that alerts when
a night is missed. Setup, the restore drill and the real-restore runbook are in
[ops/backup/README.md](../ops/backup/README.md) (#325).

### Changing the hostname

`WATCH_GURU_PUBLIC_BASE_URL` in `fly.toml` must match wherever the service
actually answers. The Plex webhook URLs users paste into their servers and the
Trakt OAuth redirect are both built from it, and both fail silently when it is
wrong. If a custom domain goes in front, change it there, and change the
redirect URI registered with Trakt to match.

### If you would rather not use Fly

The image is a plain OCI image with no Fly-specific anything in it, and
`DATABASE_URL` is read the same way everywhere, so the alternatives are each
one step in place of the `Roll out` step:

```yaml
# Kubernetes
- run: kubectl set image deployment/watch-guru-api api=$IMAGE
# Cloud Run
- run: gcloud run deploy watch-guru --image $IMAGE
```

One setting is the host's to give: `WATCH_GURU_RATE_LIMIT_CLIENT_HEADER`, the
header in which its proxy reports the client's address (`backend/fly.toml`
sets Fly's). Name one only if the proxy sets it on every request; otherwise
leave it empty.

### Required configuration

| Variable | Why |
|---|---|
| `SPRING_DATASOURCE_URL` / `_USERNAME` / `_PASSWORD` | Postgres. Flyway migrates on startup. |
| `TMDB_API_TOKEN` | Without it, search and title detail return 503. The user's own library still works. |
| `WATCH_GURU_AUTH_AUDIENCES` | **Required.** The OAuth client ids of the apps. Startup fails without it: an empty list would accept any token from Apple or Google, including one minted for a different application. |
| `WATCH_GURU_AUTH_SESSION_SECRET` | **Required.** At least 32 random bytes, the HMAC key for the access tokens this service signs. Startup fails without it. There is no generated fallback on purpose — one would appear to work, then sign every user out on each restart and reject its own tokens across instances behind a load balancer. Rotating it invalidates every live access token, which is the intended emergency lever; refresh tokens survive, so clients recover on their next refresh. The counts of failed sign-ins and sent codes start again with it. |
| `WATCH_GURU_AUTH_SESSION_REFRESH_GRACE` | Optional, default `60s`. How long after a refresh the same refresh token is still answered (up to three more times), for an app that never got the first answer. `0s` turns it off: every repeat then ends the session. At most `5m`; the server does not start with more. See [AUTHENTICATION.md](AUTHENTICATION.md), "A refresh whose answer was lost". |
| `WATCH_GURU_IMDB_ENABLED` | Off by default, for licensing reasons — see the roadmap. |
| `WATCH_GURU_NOTIFICATIONS_ENABLED` | New-episode notifications, on by default. They go to the platforms there is a key for: [Notifications, once](#notifications-once). |
| `WATCH_GURU_APNS_TEAM_ID` / `_KEY_ID` / `_PRIVATE_KEY` | The APNs key for iPhones and iPads, all three or none. A value that cannot be used is an ERROR in the log at start-up and stops nothing else. |
| `WATCH_GURU_FCM_SERVICE_ACCOUNT` | The JSON key of a Firebase service account, for Android phones. The same applies. |
| `WATCH_GURU_TRAKT_CLIENT_ID` / `_SECRET` | A free Trakt application ([My Apps](https://developer.trakt.tv/apps)), whose redirect URI must be `<public base url>/api/v1/streaming/trakt/callback`. The client id is required: without it, connecting Trakt is refused up front rather than after the user has approved — see [`TRAKT.md`](TRAKT.md). The secret is optional (sign-in uses PKCE, #556; Trakt issues new applications no secret) and is sent only when set. The application needs a GitHub account linked to it under My Apps, or Trakt unapproves it. Production access brings a new client id. |
| `WATCH_GURU_TRAKT_AUTHORIZE_URL` / `_AUTH_BASE_URL` / `_BASE_URL` | Optional. Trakt's sign-in page (default `https://auth.trakt.tv/oauth/authorize`), the host of its token calls (default `https://auth.trakt.tv`) and the host of its data calls (default `https://api.trakt.tv`). Set one only when Trakt moves it; see [`TRAKT.md`](TRAKT.md#what-trakt-asks-of-the-application). An empty value counts as not set; anything that is not an http(s) address stops the start-up. The sign-in page has to stay on `trakt.tv` or a host under it: the released apps open nothing else. |
| `WATCH_GURU_APPLE_TEAM_ID` / `_KEY_ID` / `_PRIVATE_KEY` | A Sign in with Apple key, all three or none: with it, deleting an account also ends its Sign in with Apple, which Apple requires. Without it, or with a value that cannot be used (an ERROR in the log at start-up), everything else works. Needs `WATCH_GURU_CREDENTIALS_SECRET` too. Setup in [The Sign in with Apple key, once](#the-sign-in-with-apple-key-once). |
| `WATCH_GURU_CREDENTIALS_SECRET` | Base64 of at least 32 random bytes (`openssl rand -base64 32`): the AES-GCM key that seals third-party access tokens. No generated fallback, for the same reason as the session secret — a key invented at boot would lose every connection on the next restart, and every user would have to reconnect without being told why. Needed for Trakt and for signing in with Plex; without it both are refused up front. To rotate it, see [`TRAKT.md`](TRAKT.md#rotating-the-key). |
| `WATCH_GURU_CREDENTIALS_KEY_ID` / `_RETIRED_KEYS` | Which key the secret above is (default `primary`), and older keys kept only to open rows during a rotation, as `id:base64` pairs separated by commas. A malformed entry stops startup, rather than quietly disconnecting everyone whose token it sealed. |
| `WATCH_GURU_PUBLIC_BASE_URL` | Where this service is reachable from outside, e.g. `https://api.watch-guru.dev`. The media-server webhook URLs and the Trakt OAuth redirect are built from it. Unset, it is derived from the incoming request, which is right in development and wrong behind a proxy that does not forward the original host — and a webhook URL that is wrong in that way fails silently, because Plex reports nothing for a URL that resolves to nothing. |
| `WATCH_GURU_WEB_KEY` | Optional, at least 32 characters (`openssl rand -base64 36`). The same value as the website Worker's `WEB_KEY` secret; with it, public profile pages are rate-limited per visitor instead of all of Cloudflare together. See [`website/README.md`](../website/README.md). |
| `WATCH_GURU_ADS_ENABLED` | Off by default. `true` lets the apps show their ad banner, read from `/api/v1/app-config` with no release; switch it on by hand once `tools/stats.sh` shows 100 accounts active in 30 days. See [`ADS.md`](ADS.md#switched-on-at-100-users-214). |
| `WATCH_GURU_MAIL_RESEND_API_KEY` | Needed for email and password sign-in (#213): the Resend API key that sends the sign-up and reset codes. Unset, the sign-up and reset routes answer 404 and the apps hide the option; nothing is mailed or logged. Setup in [`AUTHENTICATION.md`](AUTHENTICATION.md#email-and-password-213). |
| `WATCH_GURU_MAIL_FROM` | Optional. The sender, default `Watch Guru <no-reply@moonwiselabs.com>`; its domain must be verified in Resend. |
| `WATCH_GURU_MAIL_CODES_PER_HOUR` / `_PER_DAY` | Optional, at least 1. A ceiling on sign-in mails per hour and per day (UTC); the log has an ERROR line when it is reached. Set both on Fly to fit the Resend plan in use, under its daily quota, and write the plan down here when you do. |
| `WATCH_GURU_RATE_LIMIT_CLIENT_HEADER` | The header in which the hosting proxy reports the client's address; request budgets for callers without a token are kept per that address. `backend/fly.toml` sets it to `Fly-Client-IP`. Empty (the default), the connection's address is used. Name a header only where the proxy in front sets it on every request. |
| `WATCH_GURU_RATE_LIMIT_MAIL_PER_HOUR` / `_PER_DAY` | Optional, default 10 and 30: how often one client may ask for a sign-up or reset mail. |
| `WATCH_GURU_ADMIN_STATS_KEY` | Optional, at least 32 characters (`openssl rand -base64 36`). Opens the owner-only usage totals at `/api/v1/admin/stats`, read with `tools/stats.sh`; unset, that endpoint is a 404. See [`ANALYTICS.md`](ANALYTICS.md#reading-the-numbers-322). |

### The Sign in with Apple key, once

Not created yet as of December 2026. Needs the Account Holder or an Admin. Do
it **before** the first app version that sends the code is released (the one
after 1.0.1): whoever signs in while the key is missing has no token until
they sign in with Apple again, which can take months.

1. In the developer portal, [Certificates, Identifiers & Profiles →
   Keys](https://developer.apple.com/account/resources/authkeys/list) → **+**.
   Name it `Watch Guru sign in`, tick **Sign in with Apple**, **Configure**,
   choose the primary App ID `dev.huelin.watchguru`, and go on until the key is
   registered. The Services ID of the
   Android app belongs to that App ID, so one key covers both.
2. **Download** the `.p8` file. Apple offers it once; keep it with the other
   signing keys, not in this repository. Note the ten-character Key ID; the
   Team ID is under Membership details.
3. Set all three together:

   ```bash
   flyctl secrets set --app watch-guru-api \
     WATCH_GURU_APPLE_TEAM_ID='...' \
     WATCH_GURU_APPLE_KEY_ID='...' \
     WATCH_GURU_APPLE_PRIVATE_KEY="$(cat AuthKey_XXXXXXXXXX.p8)"
   ```

4. Check it with a test account, once with the iPhone app and once with the
   Android app, since Apple treats them as two clients: sign in with Apple in a
   version that sends the code, delete the account, and look at **Settings →
   your name → Sign in with Apple** or account.apple.com: Watch Guru is gone.
   `invalid_client` in the log means that the team, the key and its id do not belong together.

An App ID can have two keys at a time, so a new one can be set before the old
one is revoked in the portal.

### Retiring old app versions

Both apps read `GET /api/v1/app-config` at launch and whenever they come back
to the front, at most hourly (#327). Set these on Fly with
`fly secrets set -a watch-guru-api …`; all are optional and blank means "any
version is fine".

| Variable | Effect |
|---|---|
| `WATCH_GURU_IOS_MINIMUM_VERSION` / `WATCH_GURU_ANDROID_MINIMUM_VERSION` | Apps below it show only "Update Watch Guru" with a store button. |
| `WATCH_GURU_IOS_RECOMMENDED_VERSION` / `WATCH_GURU_ANDROID_RECOMMENDED_VERSION` | Apps below it suggest updating once per version ("Not now" is remembered). |
| `WATCH_GURU_IOS_STORE_URL` | The App Store page, e.g. `https://apps.apple.com/app/id<Apple ID>`, once the app is live there. Until then iOS opens an App Store search for "Watch Guru". |
| `WATCH_GURU_ANDROID_STORE_URL` | Defaults in the app to the Play listing of `dev.huelin.watchguru`. |

Raise a **minimum** only when the backend drops something older apps need, or
is about to send a new enum value that they cannot read (README, "A new enum
value"; apps from before #438), and
only after the release that no longer needs it has been live in both stores
for a while (store review and staged rollout take days). Prefer
**recommended** for everything else. Versions are `MAJOR[.MINOR[.PATCH]]`; a
value in any other form is ignored rather than sent, so a typo can never lock
anyone out.

### Webhook URLs are credentials, and they are in the path

None of the media servers sends headers of our choosing or offers a signing secret,
so the token that identifies a connection is in the URL path. Only its SHA-256
hash is stored, and holding one lets its bearer write watch events into exactly
one account and read nothing — but anything that logs full request URLs, a
proxy or CDN included, is logging a credential. Either scrub
`/api/v1/webhooks/` from access logs or treat them as sensitive. A user can
retire theirs at any time from the app, which is also the remedy if one leaks.

### Notifications, once

The new-episode scan finds newly aired episodes of series a user follows,
respects their global switch, their per-series mutes, their time zone and a
daily cap, and records what it has announced so nothing is announced twice. It
sends to each platform there is a key for. Without one, nothing is announced to
that platform and nothing is recorded as announced, and
`GET /api/v1/me/notifications` leaves it out of `reachable`, which is how an
app knows not to offer the bell.

**iPhones and iPads (APNs).** Apple Developer → Certificates, Identifiers &
Profiles → Keys → **+**, tick **Apple Push Notifications service (APNs)**,
environment **Production** (or both), download the `.p8`. It downloads once.
The App ID `dev.huelin.watchguru` needs the Push Notifications capability.

```bash
fly secrets set -a watch-guru-api \
     WATCH_GURU_APNS_TEAM_ID='...' \
     WATCH_GURU_APNS_KEY_ID='...' \
     WATCH_GURU_APNS_PRIVATE_KEY="$(cat AuthKey_XXXXXXXXXX.p8)"
```

Builds from TestFlight and the App Store are reached. One run from Xcode
registers with Apple's sandbox, which this does not send to: Apple answers
`BadDeviceToken` and the device is forgotten until its next launch.

**Android (FCM).** Google Cloud console, project `watchguru-5cc22` → IAM &
Admin → Service accounts → create one for the backend with the role **Firebase
Cloud Messaging API Admin** and nothing else → Keys → Add key → JSON. The
Firebase Admin SDK's own account also works but may do far more than send.

```bash
fly secrets set -a watch-guru-api \
     WATCH_GURU_FCM_SERVICE_ACCOUNT="$(cat service-account.json)"
```

What a phone registers is its Firebase installation id. Google has retired
registration tokens in favour of it, so `POST /me/devices` takes that as the
token, and the app needs `firebase-messaging` 25.1.2 or later,
`firebase_messaging_installation_id_enabled` set to `true` in its manifest, and
`onRegistered` in place of `onNewToken`.

**Check it.** Setting a secret restarts the backend. The log then says nothing
about a missing key, the settings answer names the platform in `reachable`, and
the next scan (five past every hour, 09:00 to 21:00 where the user is) sends
what is due. Delete the downloaded files afterwards.

## Website

`watchguru.moonwiselabs.com` (public profile pages, #258) is a Cloudflare
Worker in [`website/`](../website/README.md), deployed by the **Website**
workflow from `main`. `watchguru.huelin.dev` redirects there (301), so links
from earlier builds keep working. The owner's one-time steps (Cloudflare secrets,
`WATCH_GURU_WEB_KEY` / `WEB_KEY`, uptime check) are in that README.

Done on 2026-12-21:

- Cloudflare API token "watch-guru website deploy (GitHub Actions)": Workers
  Scripts: Edit on the account, Workers Routes: Edit on the zones
  `moonwiselabs.com` and `huelin.dev`. Stored as the repository secrets
  `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID`. To rotate it, create a
  new token with the same permissions, `gh secret set CLOUDFLARE_API_TOKEN`,
  then delete the old one in the dashboard.
- First deploy from `main` created both custom domains with their DNS records
  and certificates.
- Shared key: one `openssl rand -base64 36` value set as `WATCH_GURU_WEB_KEY` on
  Fly (`watch-guru-api`) and as the Worker secret `WEB_KEY`. To rotate it, set
  a new value on both sides; until both match, profile pages fall back to the
  per-address rate limit (one shared budget for Cloudflare's addresses), so
  pages get throttled sooner but nothing breaks.
- Uptime: `watchguru-api`, `watchguru-web` (the 404 page for the reserved
  handle `huelin_ops_check`, which goes through the API) and
  `watchguru-old-host` in `dhuelin/huelin-ops` `src/checks.ts` (dhuelin/huelin-ops#4, PR dhuelin/huelin-ops#5).
- Not yet: `APP_STORE_URL` in `website/wrangler.toml`, empty until the App
  Store listing is live.

### When an uptime alert comes

huelin-ops (ops.huelin.dev) probes every 5 minutes and sends a Telegram push
after 2 failures in a row, and another when the check passes again.

Without a laptop, [fly.io/dashboard](https://fly.io/dashboard) shows both apps,
their machines and their logs.

- **`watchguru-api`** (Fly health). **Look at the database first**, whatever
  the API's own state: `flyctl machine list -a watch-guru-db`. The API cannot
  start without it and gives up after a few tries, so with the database down
  its machine may be stopped too, and starting that one alone does not help.
  While it runs without its database, the health address answers 503, `DOWN`
  or not at all.
  - The database machine is not `started`, or the API's log speaks of a
    refused connection or of Flyway: the next point.
  - Otherwise `flyctl status -a watch-guru-api` and `flyctl logs -a
    watch-guru-api --no-tail`. A machine that stopped: `flyctl machine start
    <id> -a watch-guru-api`. A bad release: see [Going back](#going-back). A
    start takes about half a minute, so wait one more round before acting
    twice.
- **The database, `watch-guru-db`.** It is its own Fly app: from 2 to 8
  December 2026 it was stopped, and the API was down with it (#324). In this
  order:

  ```bash
  flyctl machine list -a watch-guru-db         # is it started? note the id
  flyctl machine start <id> -a watch-guru-db   # when it is not
  flyctl checks list -a watch-guru-db          # its own checks: pg, vm, role
  flyctl logs -a watch-guru-db --no-tail       # when it does not stay up
  flyctl volumes list -a watch-guru-db         # the volume and its size
  ```

  Then <https://watch-guru-api.fly.dev/actuator/health> says `UP` within a
  minute or two. If not, start the API's machine as above.
  - *Fly stopped it, or it stops again at once:* look for a payment or trial
    notice under **Billing** in the dashboard.
  - *The disk is full* (`disk-capacity` in the `pg` row, `checkDisk` in the
    `vm` row): from 90% on Postgres only reads, so the API can say `UP` while
    nothing can be saved. `flyctl volumes extend <volume id> -s <GB> -a
    watch-guru-db`, and do what it says about a restart. A volume cannot be
    made smaller again, and a bigger one costs more.
  - *It runs, but the apps are slow or say "Offline" at times:* it may be
    short of memory. Its `vm` check then fails with "hit resource limits" and a
    line "waiting on memory", often "waiting on io" too ("waiting on cpu" alone
    is not memory), and the API's log says "Connection is not available". The
    uptime check asks every five minutes and can miss it. Read the logs at
    once, they do not reach back far. Then take a snapshot, and wait until the
    list shows it:

    ```bash
    flyctl volumes snapshots create <volume id> -a watch-guru-db
    flyctl volumes snapshots list <volume id> -a watch-guru-db
    flyctl machine update <id> -a watch-guru-db --vm-memory 1024
    ```

    The database restarts, and more memory costs more.
  - *The data is gone:* "Real restore" in
    [ops/backup/README.md](../ops/backup/README.md). Destroy neither the old
    machine nor its volume before the restore is confirmed.
- **`watch-guru-db-backup`** (the nightly backup failed, or no ping for 27
  hours). With the database down it fails too, so that comes first. Otherwise
  the app keeps working, and the copies from the nights before are in R2.
  `flyctl logs -a watch-guru-backup --no-tail` gives the reason. `flyctl
  machine list -a watch-guru-backup` shows the "nightly" machine; between two
  nights it is `stopped`, which is right. `flyctl machine start <id> -a
  watch-guru-backup` runs it again; the log then ends with `backup ok`.
- **`watchguru-web`** alone (API fine): the Worker. `cd website && npx wrangler
  tail` shows its errors; rerun **Website** from `main` to redeploy. A 502 page
  with a healthy API points at the `WEB_KEY` / rate limit or the API URL.
- **`watchguru-old-host`**: the `watchguru.huelin.dev` custom domain on the
  Worker (Cloudflare dashboard → Workers → watch-guru-web → Domains).

## Android signing

`release-android.yml` reads the keystore from an `android-release` GitHub
environment, base64-encoded because secrets are text, and writes it outside the
workspace so no build step or artifact upload can pick it up. An environment
rather than repository secrets means a fork's pull request can never reach the
key.

| Secret | |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | `base64 -w0 release.jks` |
| `ANDROID_KEYSTORE_PASSWORD` | |
| `ANDROID_KEY_ALIAS` | |
| `ANDROID_KEY_PASSWORD` | |

Every build keeps the `.aab` as a workflow artifact. On a release tag it is
also put on the GitHub release for that tag as a plain file, named
`watch-guru-<version>-<versionCode>.aab`. A tag's build and a manual or
nightly one are uploaded to the Play track in `PLAY_TRACK` (default
`internal`) once `PLAY_SERVICE_ACCOUNT_JSON` is set on
`android-release`. The first upload for a package has to go through the Play
Console by hand. While the app is still a draft in Play (before its first
review), Play takes only draft releases: set the variable
`PLAY_RELEASE_STATUS` to `draft` on `android-release` and roll each one out in
the console, then delete the variable once the app is out of draft.

### When testers get an Android build

Play's internal testing track gets a build:

- **nightly**, scheduled for 01:37 UTC (GitHub often starts it hours later):
  `android-nightly.yml` checks whether `dev` changed `android/`, `VERSION`,
  `release-android.yml` or `tools/check-android-release.sh` (tests and the
  README aside) since the last
  `dev` build that ran to the end, and only then starts *Run workflow* on
  `dev`. As on iOS, a failed build is not retried until the next change or a
  manual run, and the schedule runs from the default branch's copy.
- **build now**: Actions → **Release Android** → *Run workflow* on `dev` or
  `main` always builds and uploads.
- on a `v*` tag on `main`: the release build.

A merge to `main` builds the bundle but does not upload it. A `dev` build
talks to the live backend, so a feature that needs a new endpoint works in it
only after the next deploy from `main`. Unlike iOS `dev` builds, nothing marks
one as testing only: promote only a tag's build to a wider track. And
`PLAY_TRACK` applies to every upload, nightly ones included: leave it on
`internal`, or turn the nightly off before changing it.

### The Play service account, once

1. Google Cloud console, in any project (the one holding the OAuth clients is
   fine): enable the **Google Play Android Developer API**.
2. IAM → Service accounts → Create, no roles. Keys → Add key → JSON, and keep
   the file.
3. Play Console → Users and permissions → Invite new users, with the service
   account's e-mail. App permissions: Watch Guru, with **Release apps to
   testing tracks** (and **Release to production** if `PLAY_TRACK` will ever
   be `production`).
4. GitHub → Settings → Environments → `android-release` → add the secret
   `PLAY_SERVICE_ACCOUNT_JSON` with the whole JSON file as its value.

## iOS: TestFlight from GitHub Actions

`release-ios.yml` archives the app on a GitHub macOS runner, signs it with
Xcode's cloud signing and an App Store Connect API key, and uploads it, the
same way the Schuessele app does. Nothing to set up on a Mac, no certificate
or profile stored in the repository, and the repository is public, so the macOS
minutes are free. It runs:

- **once a day**, scheduled for 01:17 UTC; GitHub started it between 07:21 and
  08:26 UTC in the last week of 2026:
  `ios-nightly.yml`, a small Linux job, checks whether `dev` changed
  `ios/`, `VERSION`, `release-ios.yml` or the two `tools/` scripts the
  archive runs since the last `dev`
  build that ran to the end. Only then does it start *Run workflow* on
  `dev`. No change, no macOS runner and no new TestFlight build. A failed
  build is not retried every night: the next iOS change (or a manual run)
  builds again. A merge to `dev` no longer builds on its own (issue #191):
  it meant several builds an evening.
- **build now**: Actions → **Release iOS** → *Run workflow* on `dev` (or
  `main`) always builds. Use it when a fix should reach TestFlight before
  the night.
- a `v*` tag on `main`: the release build, which can go to review.

`dev` builds are uploaded as **internal testing only**, so they can never be
sent to App Review by mistake. One `dev` build runs at a time: a newer one
cancels an older one still running. A tag build is never cancelled.

GitHub runs a schedule only from the **default branch**'s copy of
`ios-nightly.yml` (the job checks out `dev` itself), so the nightly starts,
and a change to it takes effect, once it is on the default branch. Until
then, *Run workflow* on **iOS nightly** runs the same check by hand. GitHub
disables a scheduled workflow after 60 days without activity in a public
repository, and a push does not bring it back: Actions → **iOS nightly** →
*Enable workflow*. Release iOS itself is never affected.

Until the secrets below exist it skips with a notice instead of failing, so
it sends no failure e-mails.

### The API key, once (any browser)

1. App Store Connect → Users and Access → **Integrations** → App Store
   Connect API → **Team Keys** → **+**: name `GitHub release`, access
   **Admin** (Xcode needs it to create the distribution certificate and
   profiles). Download the `.p8` (possible only once) and note the **Key ID**
   and the **Issuer ID** shown above the list. The Schuessele key works too,
   since both apps are on the same team.
2. GitHub → watch-guru → Settings → Secrets and variables → Actions → New
   repository secret, three times: `ASC_KEY_ID`, `ASC_ISSUER_ID`, and
   `ASC_KEY_P8` with the whole `.p8` file, `BEGIN` and `END` lines included.
3. Actions → **Release iOS** → Run workflow on `dev`. About 15 minutes to
   build, up to 30 more for Apple's processing, then the build is under
   TestFlight → Internal Testing.
4. TestFlight → Internal Testing → your group: builds reach the phone on
   their own only if the group has **automatic distribution** on. Otherwise
   add each build under the group's Builds → **+**. Your Apple ID must be a
   tester in the group. Export compliance is already answered
   (`ITSAppUsesNonExemptEncryption` in `ios/project.yml`).

### The signing certificate, once a year

The archive is signed for development first and re-signed for the App Store
in Apple's cloud at export, so the runner needs an Apple Development
identity (Xcode refuses ad-hoc signing for an archive). Without one, Xcode
creates a new certificate with the API key on every run: they piled up
until Apple refused new ones (2026-12-09), and revoking them sends you an
"Your Certificate Has Been Revoked" e-mail each time. So the workflow
imports one stored certificate and creates nothing:

1. On the Mac: Keychain Access → login → My Certificates → **Apple
   Development: Denis Huelin** (the entry with a triangle, i.e. with its
   private key; the newest if there are several) → right-click → Export →
   `.p12`, with a password. Right-click the certificate row itself, not
   the key row under it: a key-only `.p12` fails the build with "must hold
   the certificate and its private key".
2. `base64 -i ~/Desktop/Certificates.p12 | pbcopy`
3. GitHub → Settings → Secrets and variables → Actions: `IOS_DEV_CERT_P12`
   (paste) and `IOS_DEV_CERT_PASSWORD`. Then delete the `.p12` file.

The certificate is valid for a year; the workflow warns 30 days ahead. Then
make a new one in Xcode → Settings → Accounts → Manage Certificates → + →
Apple Development, export it the same way and replace the secret. Letting
the old one expire sends no e-mail. Revoking it (for example from Xcode on a
new Mac) breaks CI until the secret is replaced; a build with an unusable
certificate fails at "Install the signing certificate" rather than quietly
creating new ones.

`IOS_DEV_CERT_P12` is required: without it the run fails at once instead
of letting Xcode create a certificate per run (the shared workflow in
dhuelin/app-ci has no throwaway-certificate fallback). Should "Created via
API" development certificates ever pile up again,
`python3 tools/asc-certificates.py list` (with `ASC_KEY_ID`, `ASC_ISSUER_ID`,
`ASC_KEY_PATH`) shows them and `revoke-stale` clears them.

The workflows themselves live in
[dhuelin/app-ci](https://github.com/dhuelin/app-ci); the files in
`.github/workflows/` only call them with Watch Guru's names, paths and checks.

Re-running a run reuses its
build number, which App Store Connect rejects; start a new run instead.

Xcode Cloud is not used. If App Store Connect shows an Xcode Cloud product
(the old "WatchGuruAPI | Default" workflow that only ever failed), remove it:
App Store Connect → Apps → Watch Guru → Xcode Cloud → Settings → Remove
product, or GitHub → Settings → Applications → Xcode Cloud → remove access
to `watch-guru`. Either stops its failure e-mails. After that,
`ios/ci_scripts/` can be deleted; until then it stays so a leftover Xcode
Cloud workflow does not fail differently.

## Branches

```
feature/<topic> ─┐
bugfix/<topic>  ─┴─▶ dev ──(release PR)──▶ main ──(tag v1.2.0)──▶ stores
                      │
                      ├─▶ TestFlight, nightly if iOS changed (release-ios.yml)
                      └─▶ Play internal testing, nightly if Android changed
                          (release-android.yml)
```

- **dev** is the default branch. All work branches off it and merges back
  into it, named `feature/<topic>` or `bugfix/<topic>`; the *Branch name*
  check (`.github/workflows/branch-name.yml`) fails any other name.
  Squash-merging into `dev` is fine. Merging does not build iOS: TestFlight
  gets the night's `dev` if the app changed, or right away with *Run
  workflow* (see iOS above).
- **main** only takes pull requests from `dev`, merged with a **merge
  commit** (not squash or rebase), so `dev` and `main` keep the same history
  and the next release pull request has no conflicts. A merge to `main`
  ships the backend (`deploy-backend.yml`); a `v*` tag on `main` ships both
  apps as described under Releasing.
- Branches are deleted automatically on merge (Settings → General →
  *Automatically delete head branches*). `dev` and `main` are never deleted
  that way: a ruleset forbids deleting them, and the default branch can never
  be auto-deleted.
- There is no hotfix shortcut to `main`: an urgent fix goes into `dev` as a
  `bugfix/…` branch and reaches `main` with the next release pull request.
- Manual runs ("Run workflow") of *Deploy backend* do nothing unless started
  from `main` or a `v*` tag, because the branch picker starts on `dev`.
  *Release Android* also runs from `dev`, and uploads to Play's internal
  testing track.

### Keeping CI runs down (issue #199)

- **Open pull requests as drafts.** While a PR is a draft the macOS iOS
  build is skipped (the check shows *skipped*); Android, backend and the
  branch name still run on every push. Push the review fixes, then mark the
  PR *Ready for review*: that starts the iOS build, and every later push
  builds again. Merge only once it is green.
- Only the `tools/` scripts a workflow runs trigger it. Changing
  `tools/preview-ios.sh` or the store graphics scripts builds nothing.
- A newer push cancels the running check of the same PR, **except on a
  release PR into `main`**: its Android, backend and iOS builds always run
  to the end, so the release PR shows a finished build for exactly what
  ships. The merge into `main` does not run Android and Backend CI again
  (same tree); *Deploy backend* still tests and builds, and *Release Android* builds a signed bundle
  there.
- **Update pull requests come in one slot**, Saturday 05:00 in Zurich
  (`.github/dependabot.yml`): the actions, the Android app's Gradle
  dependencies and the backend's Maven dependencies. What has to move
  together is one group (on Android everything tied to the Kotlin version),
  so that one pull request can build; a new major version comes on its own.
  A major update that is not wanted yet is better closed with
  `@dependabot ignore this major version` than left open.
- No status check is required besides *Branch name*. A path-filtered
  workflow that does not run never reports, so making one of them required
  would leave PRs that don't touch it waiting forever.

Settings to keep in place (Settings → Rules → Rulesets), one ruleset for
`dev` and `main`: restrict deletions, block force pushes, require the
*Branch name* status check, and allowed merge methods **Merge** for `main`
and **Squash** for `dev` (two rulesets if one cannot hold both).

## Releasing

One version for both apps, in [`VERSION`](../VERSION) at the repository root,
the same way the Schuessele app keeps it in `package.json`.

1. Make sure `VERSION` (e.g. `1.1.0`, usually already bumped by step 4 of
   the last release) and `MARKETING_VERSION` in `ios/project.yml` (both
   targets) name the version you are releasing. XcodeGen cannot read a file, so iOS keeps
   a copy; `tools/check-version.py` fails CI when the two disagree. Merge that
   to `dev`, then open a pull request from `dev` into `main` and merge it
   with a merge commit.
2. Tag that commit and push the tag:

   ```bash
   git checkout main && git pull
   git tag v1.1.0 && git push origin v1.1.0
   ```

   Creating the release on GitHub's website with a new `v1.1.0` tag does the
   same thing, but if the tag then fails the checks below, an empty release
   page is left behind to delete; pushing the tag avoids that. Tag `main`
   only: the release workflows refuse a tag whose commit is not on `main`.
3. The tag runs three workflows. **Release Android** checks the tag matches
   `VERSION`, builds the signed bundle and puts it on the release page as
   `watch-guru-1.1.0-<versionCode>.aab`, ready to upload to Play as it is.
   **Deploy backend** builds the `1.1.0` image, moves `latest`, and deploys it.
   **Release iOS** archives the iOS app and uploads it to TestFlight. With `PLAY_SERVICE_ACCOUNT_JSON` set, the Android bundle goes
   to Play's internal track too, so a tag reaches testers on both stores with
   no clicking. Sending a build to review stays a deliberate step in each
   console.
4. Right away, bump `VERSION` and `MARKETING_VERSION` on `dev` to the next
   version (a `feature/…` pull request). App Store Connect refuses new builds
   for a version once it is approved, so until then nightly `dev` builds stop
   reaching TestFlight.

A fix for iPhone found after the tag, while the version is not yet approved,
can go out under the same version: merge it to `main` by release pull request,
then start **Release iOS** by hand from `main`. Such a build may be sent to
review, like the tag's own. In App Store Connect choose the build that run
made, not simply the newest (that may be a nightly from `dev`); its number is
in the run's summary.

| Number | Comes from |
|---|---|
| Android `versionName`, iOS `MARKETING_VERSION` | `VERSION` (and its copy in `ios/project.yml`) |
| Android `versionCode` | The Release Android run number, which only goes up |
| iOS `CURRENT_PROJECT_VERSION` | The Release iOS run number + 100 (the offset keeps clear of builds uploaded by hand from Xcode); the `1` in `ios/project.yml` is for local builds only |
| Backend image tags | The release tag |

If the `android-release` or `production` environment has deployment branch
rules, they must allow `v*` tags as well as `main`, or a tag's run waits
for a rule it can never meet. `android-release` must allow `dev` too, for the
nightly build.

## What has been verified, and what has not

Verified:

- The backend, Android and iOS workflows run on every pull request and pass.
  Both apps compile and their unit tests run.
- `deploy-backend.yml` builds the image on every merge to `main` that touches
  `backend/` and rolls it out on Fly (last on 29 December 2026).
- Starting once and exiting, as the release command does: tried by hand
  against an empty database, a migrated one, and one whose rows a migration
  does not fit (exit 0, 0 and 1). CI repeats the first for every image, and it
  went through on Fly on 29 December 2026.
- `release-android.yml` builds a bundle signed with the upload key on every
  merge to `main` that touches `android/`, which means the keystore, the API
  URL and the Google web client id are all set on `android-release`.
- Release tags: `v1.0.0` and `v1.0.1` were pushed in December 2026. The bundle
  went on the GitHub release and up to Play. The backend deploy of `v1.0.0`
  failed; that of `v1.0.1` went through.
- `DatabaseUrlEnvironmentPostProcessor` is covered by tests, including the
  escaped-password and `sslmode` cases a real host produces.
- Both apps have run on an emulator and a simulator against a local backend
  ([#56](https://github.com/dhuelin/watch-guru/pull/56)).

Not verified, and worth knowing before trusting any of it:

- **No rollback has been rehearsed** ([Going back](#going-back)). It takes one
  try at a quiet hour: roll back to the image before, check the app, deploy
  `main` again, and write the date here (#545).
- **No backup restore is on record**: the drill's table in
  [ops/backup/README.md](../ops/backup/README.md) is empty.
- **How Fly stops the app** (#451, "Stopping" above) and whether 60% heap is
  enough in production shows after the first deploy that carries them.
