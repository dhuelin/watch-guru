# Build, test and deployment

Six GitHub workflows, plus Xcode Cloud for iOS builds (below). The build
ones are path-filtered so a change to one component does not spin up
another's toolchain — which matters most for iOS, since macOS runner
minutes cost several times a Linux minute.

| Workflow | Trigger | Does |
|---|---|---|
| `backend.yml` | push to `main`/`dev` or PR, touching `backend/**` | Build, full test suite against a Testcontainers Postgres, OpenAPI drift check |
| `android.yml` | push to `main`/`dev` or PR, touching `android/**`, `tools/**` or `VERSION` | `assembleDebug` and unit tests |
| `ios.yml` | push to `main`/`dev` or PR, touching `ios/**`, `tools/**` or `VERSION` | XcodeGen, build and test on a simulator |
| `deploy-backend.yml` | push to `main` touching `backend/**`, a `v*` tag | Test → build image → publish to GHCR → deploy |
| `release-android.yml` | push to `main` touching `android/**` or `VERSION`, a `v*` tag | Signed App Bundle; on a tag, a GitHub release with the `.aab` attached, and uploaded to Play when configured |
| `branch-name.yml` | every PR | Into `dev`: branch must be `feature/…` or `bugfix/…`; into `main`: only from `dev` (see Branches) |

## Backend image

`backend/Dockerfile` is a multi-stage build:

- **Java 25**, matching what `pom.xml` targets.
- Dependencies resolved in a separate layer from sources, so a code-only change
  skips the download entirely.
- The fat jar is **unpacked into layers** (`-Djarmode=tools ... extract --layers --launcher`)
  so dependencies and application classes are separate image layers. Without
  this, changing one class re-pushes the whole ~70MB jar.
- Runs as an **unprivileged user**, writing nothing outside `/tmp`.
- `MaxRAMPercentage` rather than a fixed heap, so one image behaves sensibly on
  a 512MB and a 4GB allocation.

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

```bash
flyctl apps create watch-guru-api
flyctl postgres create --name watch-guru-db --region fra \
  --vm-size shared-cpu-1x --volume-size 10 --initial-cluster-size 1
flyctl postgres attach watch-guru-db --app watch-guru-api
```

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
  WATCH_GURU_AUTH_AUDIENCES='<google-web-client-id>,dev.huelin.watchguru' \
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

### Required configuration

| Variable | Why |
|---|---|
| `SPRING_DATASOURCE_URL` / `_USERNAME` / `_PASSWORD` | Postgres. Flyway migrates on startup. |
| `TMDB_API_TOKEN` | Without it, search and title detail return 503. The user's own library still works. |
| `WATCH_GURU_AUTH_AUDIENCES` | **Required.** The OAuth client ids of the apps. Startup fails without it: an empty list would accept any token from Apple or Google, including one minted for a different application. |
| `WATCH_GURU_AUTH_SESSION_SECRET` | **Required.** At least 32 random bytes, the HMAC key for the access tokens this service signs. Startup fails without it. There is no generated fallback on purpose — one would appear to work, then sign every user out on each restart and reject its own tokens across instances behind a load balancer. Rotating it invalidates every live access token, which is the intended emergency lever; refresh tokens survive, so clients recover on their next refresh. |
| `WATCH_GURU_IMDB_ENABLED` | Off by default, for licensing reasons — see the roadmap. |
| `WATCH_GURU_NOTIFICATIONS_ENABLED` | On by default, but nothing is delivered — see below. |
| `WATCH_GURU_PUSH_PROVIDER` | `log` is the only value that exists today. |
| `WATCH_GURU_TRAKT_CLIENT_ID` / `_SECRET` | A free [Trakt application](https://trakt.tv/oauth/applications), whose redirect URI must be `<public base url>/api/v1/streaming/trakt/callback`. Without both, connecting Trakt is refused up front rather than after the user has approved — see [`TRAKT.md`](TRAKT.md). |
| `WATCH_GURU_CREDENTIALS_SECRET` | Base64 of at least 32 random bytes (`openssl rand -base64 32`): the AES-GCM key that seals third-party access tokens. No generated fallback, for the same reason as the session secret — a key invented at boot would lose every connection on the next restart, and every user would have to reconnect without being told why. Needed for Trakt and for signing in with Plex; without it both are refused up front. To rotate it, see [`TRAKT.md`](TRAKT.md#rotating-the-key). |
| `WATCH_GURU_CREDENTIALS_KEY_ID` / `_RETIRED_KEYS` | Which key the secret above is (default `primary`), and older keys kept only to open rows during a rotation, as `id:base64` pairs separated by commas. A malformed entry stops startup, rather than quietly disconnecting everyone whose token it sealed. |
| `WATCH_GURU_PUBLIC_BASE_URL` | Where this service is reachable from outside, e.g. `https://api.watch-guru.dev`. The media-server webhook URLs and the Trakt OAuth redirect are built from it. Unset, it is derived from the incoming request, which is right in development and wrong behind a proxy that does not forward the original host — and a webhook URL that is wrong in that way fails silently, because Plex reports nothing for a URL that resolves to nothing. |

### Webhook URLs are credentials, and they are in the path

None of the media servers sends headers of our choosing or offers a signing secret,
so the token that identifies a connection is in the URL path. Only its SHA-256
hash is stored, and holding one lets its bearer write watch events into exactly
one account and read nothing — but anything that logs full request URLs, a
proxy or CDN included, is logging a credential. Either scrub
`/api/v1/webhooks/` from access logs or treat them as sensitive. A user can
retire theirs at any time from the app, which is also the remedy if one leaks.

### Notifications deliver nothing yet

The new-episode scan is complete and running: it finds newly aired episodes of
series a user follows, respects their global switch, their per-series mutes,
their time zone and a daily cap, and records what it has announced so nothing
is announced twice. What it does not have is a way to reach a phone. APNs and
FCM both need credentials this project has never had, so the only sender that
ships logs the message and writes **NOT DELIVERED** in the line.

That is deliberate rather than unfinished-and-quiet: an empty implementation
that reported success silently would leave a deployment looking like it was
notifying people. Registering the credentials is tracked as a manual-setup
issue, and until it is done the honest description of this feature is that it
decides correctly and sends nothing.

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
`watch-guru-<version>-<versionCode>.aab`, and uploaded to the Play track in
`PLAY_TRACK` (default `internal`) once `PLAY_SERVICE_ACCOUNT_JSON` is set on
`android-release`. The first upload for a package has to go through the Play
Console by hand. While the app is still a draft in Play (before its first
review), Play takes only draft releases: set the variable
`PLAY_RELEASE_STATUS` to `draft` on `android-release` and roll each one out in
the console, then delete the variable once the app is out of draft.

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

## iOS: Xcode Cloud

iOS releases build in Xcode Cloud rather than GitHub Actions: Apple manages
the signing certificates and profiles there, so there is nothing to keep in
GitHub, and an ephemeral GitHub runner signing automatically creates a new
development certificate on every run until Apple refuses more.

The project is generated, so Xcode Cloud cannot find it on its own; without
help it builds the `WatchGuruAPI` package for every platform and fails, which
is the failing "WatchGuruAPI | Default" check. [`ios/ci_scripts/ci_post_clone.sh`](../ios/ci_scripts/ci_post_clone.sh)
checks the tag against `VERSION`, writes Xcode Cloud's build number into
`CURRENT_PROJECT_VERSION`, generates the project and resolves its packages.

Set the workflow up once, on the Mac:

1. `cd ios && xcodegen generate && open WatchGuru.xcodeproj` (`brew install
   xcodegen` first if needed).
2. Report navigator (⌘9) → Cloud → Manage Workflows. Delete the existing
   **Default** workflow (it is the one building `WatchGuruAPI`).
3. Add a workflow named **Release**:
   - General: the project is `ios/WatchGuru.xcodeproj`. If Xcode Cloud only
     offers the `WatchGuruAPI` package, the Xcode Cloud product was created
     from the package: remove it in App Store Connect (Xcode Cloud → Settings)
     and create it again from this project.
   - Start condition: delete *Branch Changes*, add **Tag Changes** → Custom
     Tags, type `v` and choose **Tags beginning with v** (the field takes a
     prefix, not a pattern: `v*` would mean a tag literally named `v*`).
     Auto-cancel builds off.
   - Environment: latest release Xcode, Clean on.
   - Actions: **Archive**, platform iOS, scheme `WatchGuru`, deployment
     preparation **TestFlight and App Store**.
   - Post-actions: **TestFlight Internal Testing**, with your internal group.
4. Save, and allow Xcode Cloud access to `dhuelin/watch-guru` if asked.

A tag now builds, signs and uploads the iOS app to TestFlight on its own. Xcode
Cloud includes 25 compute hours a month, and one archive takes about 15
minutes.

Add a second workflow named **Dev** (Duplicate the Release workflow, then):

- Start condition: delete *Tag Changes*, add **Branch Changes** → Custom
  Branches → `dev`. Files and Folders → Custom: `ios/`, `tools/`, `VERSION`
  (the paths `ios.yml` watches), so a backend-only merge spends no build
  hours. Auto-cancel builds on, so a quick second merge replaces the first
  build instead of queueing behind it.
- Archive action: deployment preparation **TestFlight (Internal Testing
  Only)**, so a dev build can never be sent to App Review by mistake.
- Post-action: **TestFlight Internal Testing**, with your internal group.

A merge to `dev` that touches the iOS app then lands in TestFlight for the
internal group about 15 minutes later, carrying the version in `VERSION` and
Xcode Cloud's next build number (shared with Release, so the two never
collide). `ci_post_clone.sh` needs no change for it: without a tag it only
checks that `VERSION` and `ios/project.yml` agree. Once a version is approved
in App Store Connect, its build train closes and uploads for it are refused,
so bump the version on `dev` right after each release (step 4 under
Releasing).

## Branches

```
feature/<topic> ─┐
bugfix/<topic>  ─┴─▶ dev ──(release PR)──▶ main ──(tag v1.2.0)──▶ stores
                      │
                      └─▶ TestFlight (Xcode Cloud "Dev" workflow)
```

- **dev** is the default branch (Settings → General → Default branch).
  All work branches off it and merges back
  into it, named `feature/<topic>` or `bugfix/<topic>`; the *Branch name*
  check (`.github/workflows/branch-name.yml`) fails any other name.
  Squash-merging into `dev` is fine.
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
- Manual runs ("Run workflow") of *Deploy backend* and *Release Android* do
  nothing unless started from `main` or a `v*` tag, because the branch picker
  starts on `dev`.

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
   only: both workflows refuse a tag whose commit is not on `main`.
3. The tag runs two workflows. **Release Android** checks the tag matches
   `VERSION`, builds the signed bundle and puts it on the release page as
   `watch-guru-1.1.0-<versionCode>.aab`, ready to upload to Play as it is.
   **Deploy backend** builds the `1.1.0` image, moves `latest`, and deploys it.
   **Xcode Cloud**'s Release workflow archives the iOS app and uploads it to
   TestFlight. With `PLAY_SERVICE_ACCOUNT_JSON` set, the Android bundle goes
   to Play's internal track too, so a tag reaches testers on both stores with
   no clicking. Sending a build to review stays a deliberate step in each
   console.
4. Right away, bump `VERSION` and `MARKETING_VERSION` on `dev` to the next
   version (a `feature/…` pull request). App Store Connect refuses new builds
   for a version once it is approved, so until then Dev builds stop reaching
   TestFlight.

| Number | Comes from |
|---|---|
| Android `versionName`, iOS `MARKETING_VERSION` | `VERSION` (and its copy in `ios/project.yml`) |
| Android `versionCode` | The Release Android run number, which only goes up |
| iOS `CURRENT_PROJECT_VERSION` | Xcode Cloud's build number, which App Store Connect uses for every build Xcode Cloud uploads. `ios/ci_scripts/ci_post_clone.sh` also writes it into the project so the archive's own plists agree; the `1` in `ios/project.yml` is for local builds only |
| Backend image tags | The release tag |

If the `android-release` or `production` environment has deployment branch
rules, they must allow `v*` tags as well as `main`, or a tag's run waits
for a rule it can never meet.

## What has been verified, and what has not

Verified:

- The backend, Android and iOS workflows run on every pull request and pass.
  Both apps compile and their unit tests run.
- `deploy-backend.yml` builds and publishes the image to GHCR on every merge
  to `main` that touches `backend/`; only the Fly roll-out is skipped while
  `FLY_API_TOKEN` is unset.
- `release-android.yml` builds a bundle signed with the upload key on every
  merge to `main` that touches `android/`, which means the keystore, the API
  URL and the Google web client id are all set on `android-release`.
- `DatabaseUrlEnvironmentPostProcessor` is covered by tests, including the
  escaped-password and `sslmode` cases a real host produces.
- Both apps have run on an emulator and a simulator against a local backend
  ([#56](https://github.com/dhuelin/watch-guru/pull/56)).

Not verified, and worth knowing before trusting any of it:

- **Nothing has ever been deployed to Fly.** The flyctl invocation, the digest
  hand-off from the publish job, and the health check's grace period are all
  first-run-untested.
- **No release tag has been pushed**, so the tag-only steps (creating the
  release with its bundle, the Play upload) have never run.
- **Neither app has signed in against real Apple or Google accounts** or a
  deployed backend. The first internal-test and TestFlight builds are where
  that gets proven.
