# Watch Guru

<img src="docs/brand/wordmark.png" alt="Watch Guru" width="420" />

A guide to what you have watched and where you left off, for films and TV series.

Watch Guru answers three questions the streaming apps themselves answer badly:
**what have I already seen**, **what episode am I on**, and **what should I
watch next**. Progress lives with the user, not with whichever service happened
to be playing the episode.

## Status

| Component | State |
|---|---|
| Backend (Spring Boot) | Catalog and trending, watchlist and ratings, episode progress, history with filters and editing, stats and streaks, streaming availability, CSV import, new-episode notifications, Plex/Jellyfin/Emby/Trakt sync, OIDC authentication, published API contract. Ratings come from TMDB; a job for IMDb's is built but switched off (see [Content sources](#content-sources)). |
| iOS app (SwiftUI) | Every screen built: sign-in, trending and search, library, title detail with progress and rating, history, stats, importing a history from a file, media-server and Trakt connections, and a "My services" list that orders where-to-watch by what you already pay for. A home-screen and lock-screen widget that marks an episode watched without opening the app. New-episode notification settings, global and per series. Works offline with a replayed mutation queue. |
| Android app (Jetpack Compose) | The same, screen for screen. |

Both apps ship in **English, German, Spanish, French and Brazilian
Portuguese**. Titles and plot overviews arrive in the app's language where TMDB
has them, and in English where it does not. See
[`docs/LOCALISATION.md`](docs/LOCALISATION.md).

Notifications are the one feature that is built end to end and still cannot
deliver: that needs an APNs key and a Firebase project, neither of which is code.
The apps say so on the settings screen rather than showing switches that do
nothing — see [`docs/ROADMAP.md`](docs/ROADMAP.md).

Both apps are in testing (TestFlight and Google Play's closed test) and not yet
in either store.

See [`docs/ROADMAP.md`](docs/ROADMAP.md) for the phased plan and the GitHub
issues tracking each piece.

For shipping: [`docs/store/listing.md`](docs/store/listing.md) holds the texts of both
store pages. [`docs/STORE-LISTING.md`](docs/STORE-LISTING.md) has the graphics for
Play, the Data safety answers derived from what the
backend actually stores, and the list of things that must be set before a
first upload. [`docs/APP-STORE-LISTING.md`](docs/APP-STORE-LISTING.md) is the
same for App Store Connect, and the screenshots for both stores are in
[`docs/store/screenshots/`](docs/store/screenshots/README.md).
[`docs/PRIVACY.md`](docs/PRIVACY.md) is the privacy policy; the
website shows it at `/privacy`.
What App Review gets (notes, reply, recording) is in
[`docs/APP-REVIEW.md`](docs/APP-REVIEW.md). The banner ad and its consent form are in [`docs/ADS.md`](docs/ADS.md), and
usage statistics (Google Analytics for Firebase, behind the same consent) in
[`docs/ANALYTICS.md`](docs/ANALYTICS.md).

## Artwork

The mascot, the wordmark and the app icon were drawn for the project and live
in [`docs/brand/`](docs/brand). The icon is the one place they ship rather than
merely being documented: both platforms' launcher icons are cut from the single
source in that directory by
[`tools/make-app-icon.py`](tools/make-app-icon.py), which also has a `--check`
mode that fails if what is committed has drifted from it.

That makes these the repository's first binary assets. The Android icon avoided
them on purpose until now — a vector foreground is one file instead of five and
reads in a diff — and the trade was made deliberately, because a vector cannot
carry modelled shading. The themed (monochrome) layer stays a vector, since the
system tints it to a flat silhouette anyway.

<img src="docs/brand/promo.jpg" alt="Concept render: the mascot beside a phone showing a grid of posters" width="420" />

That image is a **concept render, not a screenshot** — the real ones are in
[`docs/store/screenshots/`](docs/store/screenshots/README.md). The layout in it
is not the layout either app has, and its
posters are generated likenesses rather than licensed artwork — so it belongs on
this page and not in a store listing. The wordmark sets the name as
`watch-guru`; the apps and this document call it Watch Guru.

## Architecture

```
                       ┌──────────────┐   ┌──────────────────┐
                       │  iOS app     │   │  Android app     │
                       │  SwiftUI     │   │  Compose / M3    │
                       └──────┬───────┘   └────────┬─────────┘
                              │  HTTPS + session   │
                              └─────────┬──────────┘
                                        │
                              ┌─────────▼──────────┐
                              │  Watch Guru API    │
                              │  Spring Boot       │
                              │  Postgres + Flyway │
                              └─────────┬──────────┘
                                        │
                        ┌───────────────┼────────────────┐
                        │               │                │
                   ┌────▼─────┐   ┌─────▼──────┐   ┌─────▼──────┐
                   │  TMDB    │   │ IMDb       │   │ TMDB watch │
                   │  API     │   │ datasets   │   │ providers  │
                   │ metadata │   │ (off)      │   │ streaming  │
                   └──────────┘   └────────────┘   └────────────┘
```

The backend is the single source of truth. Both apps are thin over it: they own
presentation, navigation and an offline cache, but no business rules. Anything
that decides *what counts as watched* lives server-side so the two platforms
cannot drift.

### Why two native codebases

"Native style and design" is taken literally. iOS gets SwiftUI with real
navigation stacks, context menus, swipe actions, share sheets and WidgetKit;
Android gets Jetpack Compose with Material 3, predictive back, and Glance
widgets. The apps are expected to *look different from each other*, because
each looks correct on its own platform. The cost — every screen written twice —
is accepted deliberately; the backend absorbs the logic that would otherwise be
duplicated.

### Content sources

TMDB is the spine. It has the thing this app depends on most and IMDb does not
expose over any free API: **structured season and episode data**, plus
per-region streaming availability via watch providers.

The apps show TMDB's ratings. IMDb's are not used: the job below exists and is
switched off. There is no free public IMDb REST API — the official
route is IMDb Essential Metadata on AWS Data Exchange (paid, enterprise
pricing), and the "IMDb APIs" on RapidAPI are unofficial scrapers. Instead,
`imdb_rating` and `imdb_vote_count` can be filled from IMDb's published bulk
datasets on a scheduled job, joined on the `imdb_id` TMDB already returns.

> **Licensing caveat.** IMDb's public datasets are licensed for personal and
> non-commercial use. That is fine for a personal project, and it is a blocker
> for a paid or ad-supported release — commercialising Watch Guru means either
> licensing IMDb Essential Metadata or dropping the IMDb ratings column and
> showing TMDB ratings only. Decide this before the first paid release, not
> after. Tracked in the roadmap.

TMDB attribution ("This product uses the TMDB API but is not endorsed or
certified by TMDB") is required in-app by their terms.

## Repository layout

```
backend/    Spring Boot API — the source of truth
ios/        SwiftUI app
android/    Jetpack Compose app
docs/       Roadmap, design notes, deployment, privacy policy, store listing
docs/brand/ The artwork, and the store graphics cut from it
tools/      Checkers and generators the CI workflows and the icons use
```

## Backend layout

```
backend/src/main/java/com/dhuelin/dev/watchguru/
├── catalog/     Title, Season, Episode, Genre — metadata mirrored from TMDB
│                with TTL-based refresh (details 7d, availability 1d)
├── tracking/    AppUser, WatchlistItem, EpisodeWatch, WatchEvent, stats
├── streaming/   Streaming services, per-region availability, linked accounts
├── provider/    MetadataProvider abstraction, TMDB implementation, and the
│                retry / circuit-breaker layer every provider call runs through
├── imdb/        Ratings enrichment from IMDb's published bulk datasets
├── security/    sign-in, sessions, token-to-user resolution
├── api/         REST controllers and DTOs
└── config/      Typed configuration properties
```

Three concerns kept apart because they change at different rates: catalog data
is a cache of somebody else's database, tracking data is the user's and must
never be lost, and streaming availability goes stale within a day.

### Data model notes

- `watch_event` is **append-only**. It is what answers "how much have I
  watched, when, on which service, was it a rewatch". `watchlist_item` and
  `episode_watch` hold only current state and can be rebuilt from it.
- `episode_watch` is one row per user/episode; a rewatch bumps `watch_count`
  rather than inserting a duplicate.
- `origin` / `origin_ref` on both watchlist items and watch events record where
  a record came from, and a partial unique index makes re-running an import
  idempotent.
- Linked streaming accounts store a `credential_ref` pointing at a secret
  manager entry — never the credentials themselves, so tokens stay out of the
  application database and its backups.

### API surface

All endpoints require the access token of a session. `/api/v1/me/*` acts on the user the
token identifies; there is no way to name a different one.

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/api/v1/titles/search` | Combined film and series search |
| `GET` | `/api/v1/titles/trending` | What people are watching this week |
| `GET` | `/api/v1/titles/{titleId}` | Title detail, including the caller's own library entry |
| `POST` | `/api/v1/titles/import` | Import a provider title into the catalog |
| `GET` | `/api/v1/me` | Own profile |
| `PATCH` | `/api/v1/me` | Display name, region, language, time zone |
| `DELETE` | `/api/v1/me` | Delete the account and everything in it |
| `GET` | `/api/v1/me/watchlist` | Library, filterable by status |
| `POST` | `/api/v1/me/watchlist` | Add a title |
| `PATCH` | `/api/v1/me/watchlist/{itemId}` | Status, rating, notes, favourite |
| `DELETE` | `/api/v1/me/watchlist/{itemId}` | Remove |
| `GET` | `/api/v1/me/watchlist/titles/{titleId}/progress` | Per-title progress |
| `POST` | `/api/v1/me/watch-events/movie` | Mark a film watched |
| `POST` | `/api/v1/me/watch-events/episode` | Mark an episode watched |
| `PATCH` | `/api/v1/me/watch-events/{eventId}` | Correct when or where something was watched |
| `DELETE` | `/api/v1/me/watch-events/{eventId}` | Delete one history entry |
| `GET` | `/api/v1/me/history` | Viewing history, filtered by date, type, service or text |
| `GET` | `/api/v1/me/stats` | Totals and streaks |
| `GET` | `/api/v1/me/up-next` | The next episode of everything in progress |
| `POST` | `/api/v1/me/imports/preview` | Parse a CSV export and match it against the catalogue |
| `GET` | `/api/v1/me/streaming-accounts` | Linked accounts |
| `POST` | `/api/v1/me/streaming-accounts/servers/{service}` | Connect Plex, Jellyfin or Emby |
| `GET` | `/api/v1/me/streaming-accounts/trakt` | Trakt connection and last sync |
| `POST` | `/api/v1/webhooks/{service}` | Where a media server reports a viewing |
| `GET` | `/api/v1/streaming-services` | Known services |

There is no endpoint for creating a user. An account comes into existence the
first time a valid token arrives, so there is nothing for a client to call.

The contract is OpenAPI, served at `/v3/api-docs` only when
`WATCH_GURU_API_DOCS_ENABLED=true` (off in production) and committed to
`backend/src/main/resources/openapi/openapi.json`. **Both mobile clients are
generated from that file**, so it is the real interface between three
codebases. A test fails the build when it drifts from the code. After an
intentional API change, regenerate it:

```bash
cd backend && ./mvnw test -Dtest=OpenApiSpecTest -Dopenapi.write=true
```

Then regenerate both clients with `tools/generate-clients.sh`.

**A new enum value reaches installed versions that do not know it.** From
#438 on they read it as `unknown_default_open_api` instead of failing the
whole answer: a row says less, a search hit of an unknown kind is left out,
an unknown notice is not shown. Versions from before still fail the whole
list. So add a value only once those are below
`WATCH_GURU_IOS_MINIMUM_VERSION` and `WATCH_GURU_ANDROID_MINIMUM_VERSION`
(they then ask to be updated), and say in both apps what the new value means
before the server sends it.

### Authentication

Sign in with Apple, Google or email, exchanged for a session of our own. Four
things worth knowing before changing any of it:

- **Subjects are namespaced** as `<issuer>|<sub>`. Provider subjects are only
  unique within the issuer that minted them, and a collision means one user
  reading another's history.
- **Audience is validated.** Apple and Google issue tokens to any registered
  client, so a valid signature says nothing about who a token was *for*. Set
  `WATCH_GURU_AUTH_AUDIENCES` before exposing the API; without it, a token
  obtained by an unrelated app whose users also sign in with Google validates
  here perfectly.
- **Cross-provider account linking** requires a verified email *and* an issuer
  configured as trusted to assert verification (`trust-email-verification`,
  which defaults to false). Linking on email is an account-takeover primitive
  if a provider hands out addresses it never checked.
- **There is no bypass profile.** An empty issuer list fails startup rather
  than quietly serving unauthenticated traffic.

Full detail, including the two Apple quirks that will otherwise cost an
afternoon, is in [`docs/AUTHENTICATION.md`](docs/AUTHENTICATION.md).

Connecting a media server — Plex, Jellyfin or Emby — so watching something
there records it here without anybody marking anything, and why Netflix, Prime
Video and Apple TV cannot work the same way, is in
[`docs/MEDIA-SERVERS.md`](docs/MEDIA-SERVERS.md). Connecting Trakt, which
brings in everything already scrobbled from anywhere else, is in
[`docs/TRAKT.md`](docs/TRAKT.md).

One trap worth knowing about, because the obvious spelling is wrong in a way
that only shows up in production: `NimbusJwtDecoder.withIssuerLocation(...)
.build()` and `JwtDecoders.fromIssuerLocation` both fetch the provider's
discovery document *while building the decoder*. Used directly, the service
cannot start unless Apple and Google are reachable. `LazyJwtDecoder` defers
that to the first token needing verification; don't remove it.

## Local development

Requirements: **JDK 25**, Docker, and a TMDB API read access token.

> Java 25 is the current LTS. The project previously targeted Java 26, a
> non-LTS release whose update window closes as 27 ships — which also meant it
> would not compile on any runner carrying an older JDK.

```bash
cd backend
export TMDB_API_TOKEN=<your TMDB v4 read access token>
./mvnw spring-boot:run
```

Authentication needs at least one reachable OIDC issuer. The defaults point at
Apple and Google; for local work against neither, point
`watch-guru.auth.issuers[0].uri` at a mock OIDC issuer.

Spring Boot's Docker Compose support starts Postgres from `compose.yaml` and
wires the datasource to its mapped port — no fixed host port, nothing to
configure. Flyway migrates on startup; Hibernate is `ddl-auto: validate`, so
the schema is owned by the migrations in
`src/main/resources/db/migration` and mapping drift fails fast at boot.

```bash
cd backend && ./mvnw test   # unit tests + Testcontainers integration tests (needs Docker)
```

Without Docker, point the integration tests at an existing throwaway database
instead — the suite migrates and writes to it:

```bash
export WATCH_GURU_TEST_USE_TESTCONTAINERS=false
export SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/watchguru
export SPRING_DATASOURCE_USERNAME=watchguru
export SPRING_DATASOURCE_PASSWORD=watchguru
export SPRING_DOCKER_COMPOSE_ENABLED=false
cd backend && ./mvnw test
```

Only the actuator's health and info endpoints are exposed under `/actuator`,
and health shows no details. The service has no admin role, so anything else
there would be open to every signed-in user. Locally, set
`WATCH_GURU_ACTUATOR_ENDPOINTS=health,info,metrics,flyway,caches` to get the
rest back: provider health is under `watchguru.provider.call`, tagged by
operation and outcome, and the search cache hit ratio is under
`/actuator/caches`. Set `WATCH_GURU_LOG_LEVEL=DEBUG` for the application's
debug logging, which is off by default because it logs account identifiers.

### Upstream resilience

Every TMDB call runs through one retry policy and one circuit breaker, so an
endpoint added later inherits both. Retries cover rate limiting, 5xx and
transport failures only — a 404 or a bad token is a real answer, and retrying
it spends the rate-limit budget arriving at the same place. `Retry-After` is
honoured but clamped, since TMDB can legitimately ask for ten minutes and
obeying that would pin a request thread for ten minutes.

Search results are cached in-memory for 60 seconds and queries shorter than two
characters never leave the building. Both exist because search-as-you-type from
two apps is what generates 429s. Title reads fall back to stale local metadata
when the provider is unreachable: the user's watchlist, progress and history are
local and entirely unaffected by TMDB being down.

### IMDb ratings

Disabled by default (`WATCH_GURU_IMDB_ENABLED`). When on, a nightly job streams
IMDb's published `title.ratings.tsv.gz` and fills `imdb_rating` /
`imdb_vote_count` for titles already in the catalog, joined on the `imdb_id`
TMDB provides. It is enrichment, never insertion.

## Contributing

Work is tracked in GitHub issues, grouped by `phase-0` / `phase-1` / `phase-2`
and by component (`backend`, `ios`, `android`). Start with the phase-0
foundations — the API contract and authentication need to settle before either
app is worth building against.
