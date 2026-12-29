# Roadmap

Three phases. Phase 0 makes the backend something two apps can safely be built
against; Phase 1 is a shippable app; Phase 2 is what makes it worth keeping on
a home screen.

The ordering is not arbitrary. Phase 0 exists because the two most expensive
mistakes available here are (a) building two apps against an API contract that
then changes, and (b) shipping an app whose authentication was retrofitted.

---

## Phase 0 — Foundations ✅ complete

Backend work that had to settle before either app was worth writing. Nothing
here is user-visible; all of it is expensive to change afterwards.

| # | Issue | Why it is in Phase 0 |
|---|---|---|
| [#1](https://github.com/dhuelin/watch-guru/issues/1) | OIDC authentication (Sign in with Apple + Google) | Every endpoint currently trusts a `userId` in the URL. Retrofitting auth after two apps depend on the URL shape means changing both. |
| [#2](https://github.com/dhuelin/watch-guru/issues/2) | OpenAPI spec and generated clients | Two codebases would otherwise hand-transcribe the API twice and drift. |
| [#3](https://github.com/dhuelin/watch-guru/issues/3) | IMDb ratings import from bulk datasets | The columns exist and are empty. Needed before any screen promises IMDb ratings. |
| [#4](https://github.com/dhuelin/watch-guru/issues/4) | Restructure into `backend/`, `ios/`, `android/` | Moving an Xcode project later is far worse than moving a Maven one now. |
| [#5](https://github.com/dhuelin/watch-guru/issues/5) | CI and a pinned JDK toolchain | Nothing currently proves the build works anywhere but one machine. |
| [#6](https://github.com/dhuelin/watch-guru/issues/6) | TMDB rate limiting, retries, failure isolation | Two apps with search boxes will hit TMDB's rate limits on day one. |

**Done.** A signed-in client can be generated from the committed spec, CI runs
build and tests on every PR, and the backend serves stale local data rather
than failing when TMDB is unreachable. **105 tests passing**, including the
full integration suite against a real PostgreSQL: all four migrations apply,
Hibernate's `validate` confirms every entity matches them, and episode
progress, rewatch handling, stats aggregation and the IMDb batch UPDATE are
exercised end to end.

The running service was also driven directly: every `/api/v1` route returns
401 without a token; a token signed by a controlled test issuer provisions an
account and returns it; and tokens that are expired, signed with the wrong
key, or carry a **different application's audience** are all rejected. That
last one is the bug described below, confirmed fixed rather than assumed.

One thing remains unverified:

- **The IMDb download path.** `datasets.imdbws.com` is blocked from the
  environment this was built in. Parsing and batching are covered against
  fixtures, and the batch UPDATE runs against real Postgres, but the HTTP fetch
  and the `If-Modified-Since` handling are written to the documented format and
  want one real run before being trusted. The job is off by default, so this
  costs nothing until somebody turns it on.

Verifying this turned up two bugs worth recording, both of the kind that look
fine in development. The audience validator was silently inert: 
`JwtIssuerAuthenticationManagerResolver.fromTrustedIssuers` builds its own
decoders internally and discards a configured validator, so any token from
Apple or Google would have been accepted, including one minted for an
unrelated application. And: `NimbusJwtDecoder.withIssuerLocation(...).build()`
fetches the provider's discovery document *while building the decoder*, so the
application could not start unless Apple and Google were both reachable. That
looks fine on a laptop and fails in a restricted network or during a provider
outage. Decoder construction is now deferred to the first token that needs
verifying.

---

## Phase 1 — A shippable app

The smallest thing that genuinely answers *what did I watch and where am I*.
Both platforms, feature-equivalent, each looking correct on its own platform.

| # | Issue | Notes |
|---|---|---|
| # | Issue | State |
|---|---|---|
| [#16](https://github.com/dhuelin/watch-guru/issues/16) | Design system | ✅ `docs/DESIGN.md` |
| [#8](https://github.com/dhuelin/watch-guru/issues/8) | Android scaffold (Compose) | ✅ Shell, DI, data layer, screens |
| [#7](https://github.com/dhuelin/watch-guru/issues/7) | iOS scaffold (SwiftUI) | ✅ Shell, client, screens |
| [#9](https://github.com/dhuelin/watch-guru/issues/9) | Search and discovery | ✅ Both platforms, debounced, add from a row |
| [#10](https://github.com/dhuelin/watch-guru/issues/10) | Title detail screen | ✅ Both platforms |
| [#11](https://github.com/dhuelin/watch-guru/issues/11) | Library screen | ✅ Status filter, optimistic removal. No progress bars — see below |
| [#12](https://github.com/dhuelin/watch-guru/issues/12) | **Episode progress tracking** | ✅ Season/episode list, per-episode marking and unmarking, *mark all up to here* |
| [#13](https://github.com/dhuelin/watch-guru/issues/13) | Home: Up Next | ✅ Both platforms, over `GET /me/up-next` |
| [#25](https://github.com/dhuelin/watch-guru/issues/25) | Backend: episodes, progress, up-next | ✅ Closed the gap that blocked #12 and #13 |
| [#15](https://github.com/dhuelin/watch-guru/issues/15) | Sign-in and account management | 🟡 Written on both platforms — Apple on iOS, Google on Android, plus sign-out and account deletion. **Never compiled or run:** it needs an Apple Developer account and a Google OAuth client, neither of which existed here |
| [#26](https://github.com/dhuelin/watch-guru/issues/26) | Session tokens (exchange + refresh) | ✅ Backend and both apps. Rotating refresh tokens with family reuse detection; renewal on the server's 401, serialised so a rotating token is never spent twice. Android's half is unit-tested; iOS's is not compiled |
| [#14](https://github.com/dhuelin/watch-guru/issues/14) | Offline cache and sync | ✅ Snapshot cache for library and Up Next, plus a persisted mutation queue replayed in order. Android's logic is unit-tested; iOS's mirrors it and is not compiled |

**Done when:** a user can sign in, find a series, track it episode by episode,
see where they left off, and do all of that on a train with no signal.

### What the mobile work could not verify

**Superseded, as of PR #27.** Both apps now build and pass their tests in CI,
which the environment they were written in could not do. What follows describes
the constraint they were written under; the remaining gap is that neither app
has been *run* by anyone, and neither sign-in flow has ever executed.



The apps were built in an environment that could reach neither Google's Maven
nor a Swift toolchain, so **no Gradle build and no Xcode build has ever run**.
What was verified, and what was not:

| | Verified |
|---|---|
| Generated Kotlin client | ✅ Compiles — 108 classes |
| Android `data/` layer | ✅ Compiles, 9 unit tests passing on a plain JVM |
| Android `ui/` | ❌ Compose needs the Android SDK |
| Android Gradle setup | ❌ AGP will not resolve |
| Everything iOS | ❌ No macOS, no Xcode, no Swift compiler |

The Android data layer is on firm ground because it deliberately contains no
Android imports. Everything else should be expected to need fixes on first
build, and each app's README says so.

### A backend gap that building the apps exposed — since closed

Writing the screens turned up something bigger than expected: **the API exposed
no seasons or episodes at all.** The tables were populated and
`POST /watch-events/episode` took an `episodeId`, but nothing told a client
which ids existed. The apps could mark "the next episode" only because the
progress endpoint happened to leak one id — so #12, the feature the product is
judged on, was unbuildable.

Five endpoints closed it, all server-side because they are query shape or
product logic rather than presentation:

| Endpoint | Why it belongs on the server |
|---|---|
| `GET /titles/{id}/seasons` | Episodes with watched state, four queries whatever the series length |
| `POST /me/watch-events/episodes/up-to` | "Mark all up to here", idempotent, so a double tap cannot create rewatches |
| `DELETE /me/watch-events/episodes/{id}` | Unmarking, deleting the history too so derived state cannot drift |
| `DELETE /me/watch-events/{id}` | Removing one entry of several rewatches |
| `GET /me/up-next` | "Next" is product logic — implemented twice, the apps would disagree |

Progress also moved into the watchlist response, gathered per page in one
grouped query, which is what let the library progress bars exist at all.

### Start here

[#7](https://github.com/dhuelin/watch-guru/issues/7) and
[#8](https://github.com/dhuelin/watch-guru/issues/8), the two scaffolds, then
[#16](https://github.com/dhuelin/watch-guru/issues/16) early — the design
system constrains every screen after it, and retrofitting it is worse than
starting with it. The API they build against is already published and stable.

### The one screen that has to be perfect

[#12](https://github.com/dhuelin/watch-guru/issues/12), and specifically
**mark all up to here**. Everything else is a list of things; this is the
interaction the product is judged on. If recording an episode takes more than
one tap, or takes a moment to feel confirmed, people stop doing it and the
library rots.

---

## Phase 2 — Worth keeping installed

| # | Issue | Why it matters |
|---|---|---|
| [#18](https://github.com/dhuelin/watch-guru/issues/18) | Where to watch, and deep links | Turns a ledger into a guide. Offers render on both apps, and "My services" now orders them by what the user pays for; the per-service deep link remains the stretch goal, see below |
| [#19](https://github.com/dhuelin/watch-guru/issues/19) | New-episode notifications | The strongest reason to reopen the app. Backend and both apps are built; nothing is delivered until the push credentials in [#37](https://github.com/dhuelin/watch-guru/issues/37) exist, see below |
| [#21](https://github.com/dhuelin/watch-guru/issues/21) | Import from Trakt, CSV, Netflix | Nobody starts from zero; an empty library is why tracking apps get deleted on day one |
| [#20](https://github.com/dhuelin/watch-guru/issues/20) | Home screen widgets | Next episode, markable, without opening the app. Done on both platforms; reworked in [#281](https://github.com/dhuelin/watch-guru/issues/281) with artwork and a Coming up widget, see below |
| [#17](https://github.com/dhuelin/watch-guru/issues/17) | Stats and streaks | Already computed server-side, never rendered |
| [#22](https://github.com/dhuelin/watch-guru/issues/22) | History timeline and editing | Where mistakes get corrected, and backdated entries get logged. Done: filters, search, date range, editing, and logging a film for any past date |
| [#23](https://github.com/dhuelin/watch-guru/issues/23) | Accessibility and localisation | Filed separately because that is the only way it does not get skipped. Both apps ship English and German, checked in CI, and the catalogue's own text (titles, plots, episode names) follows the app's language; see [`LOCALISATION.md`](LOCALISATION.md) |
| [#24](https://github.com/dhuelin/watch-guru/issues/24) | IMDb licensing decision | Cheap to settle now, a compliance problem after launch |
| [#39](https://github.com/dhuelin/watch-guru/issues/39) | Connect Plex, Jellyfin, Emby and Trakt | Watching something should record it without anybody marking anything. Plex, Jellyfin, Emby and Trakt are connected; see [`MEDIA-SERVERS.md`](MEDIA-SERVERS.md) and [`TRAKT.md`](TRAKT.md) |

---

## Notifications are built and cannot yet deliver

Everything about #19 exists except the thing only an account can provide.

The backend scans for new episodes, honours quiet hours in the user's own time
zone, records deliveries, and exposes a global switch and one per series. Both
apps ask for permission, register the device, show the switches, and forget the
device on sign-out — before clearing the token, because that call needs the
session it is ending. On a shared phone that is the difference between the next
user being notified about their own series and about the last user's.

What is missing is a credential on each platform, and they fail differently:

- **iOS** gets a real APNs token the moment the App ID has the Push
  Notifications capability and the profile is reissued (#30). Until then
  `registerForRemoteNotifications` fails every launch, so `PushTokens` keeps the
  system's reason and the settings screen shows it.
- **Android** cannot get a token at all yet. FCM needs a `google-services.json`
  from a Firebase project that does not exist (#37), and the Gradle plugin fails
  the build outright when that file is absent. So `PushTokens` is an interface
  with one implementation that returns null, and `NotificationModule` is the
  single binding to change when the project exists.

Returning null is deliberate rather than lazy. A plausible fake token would be
accepted by the backend, counted as a registered device, and then silently
deliver nothing — so the settings screen would claim notifications were working
while no notification could possibly arrive. Null makes the screen say the true
thing: this device is not registered, and nothing can reach it.

One consequence of the server's storage worth knowing, because it decides where
the per-series switch has to live: a preference row exists only when a series has
been **muted**, and switching one back on deletes the row rather than storing
true. So "no row" and "notify me" are the same state, and the list the settings
screen can show is the muted ones. An un-muted series has no row to list — which
means the settings screen can only ever *un*-mute, and the title screen is the
only place a series can be muted at all. The settings screen says so and names
the default; a client that read a missing row as "off" would show every series
muted and offer to un-mute series nobody had touched.

That is why the screen reports *which* of the three prerequisites is missing
rather than only showing switches. Permission, a token, and the backend knowing
that token fail independently, and a screen that showed switches alone would
leave somebody toggling a setting that could never do anything. The ordering is
tested, because reporting "not registered" to somebody who has not been asked
for permission sends them looking in the wrong place.

---

## "My services" is ordering, and it is on the device

The last unmet criterion on #18 was letting the user say which subscriptions
they hold, so availability on those surfaces first. The ordering comment in
`WatchOffers` had promised it for months: *"it does not know which services the
user already pays for — when it does, a subscription they hold belongs above a
free service they have never heard of, and this order should change with it."*
It now does.

**It orders; it never filters.** Hiding titles the user cannot stream today
would hide the thing they were looking for the week before it arrives on their
service, and the explainer on the screen says so rather than leaving them to
discover it. A group containing a service they hold sorts above one that does
not, ties keep the cheapest-first order, and within a group their own service
comes first. A badge says *why* — reordering with no visible reason reads as
arbitrary.

**The selection lives on the device, not the backend.** That is a limit worth
stating. The region *is* server-side because the server needs it: every
availability query is per country. This is only ever read to arrange a list the
client already holds, so the client owns it — which also means no new endpoint,
no migration, and no regenerated API client, none of which can be produced from
an environment without Maven and the OpenAPI generator. The cost is that the
selection does not follow the user to a second device. #18 asks for it to
*persist*, which it does; moving it server-side later is a migration of a
handful of ids, and `MyServices` on each platform is the seam for it.

It clears on sign-out. Which services somebody subscribes to is a fact about
them, not about the phone — the same reason the cached library and the widget
feed go.

One implementation note that applies to both platforms: the grouping
**partitions** rather than sorts. Swift's `sorted(by:)` makes no stability
promise, so sorting on the held/not-held flag alone would be free to reshuffle
groups that tie. Splitting the list preserves each side's order by
construction, and both platforms do it the same way so they cannot drift. There
is a test for exactly that case on each.

---

## Known constraints, carried forward

**The API refuses to start without `WATCH_GURU_AUTH_AUDIENCES` and
`WATCH_GURU_AUTH_SESSION_SECRET`.** Deliberate: without an audience list, any
token from Apple or Google validates, including one minted for a completely
different application. Both were briefly warn-and-continue, which is the state
this now prevents.

**IMDb datasets are non-commercial.** Fine for a free app, a blocker for a paid
one. The import is behind a flag specifically so this stays a configuration
change. [#24](https://github.com/dhuelin/watch-guru/issues/24)

**TMDB attribution is required in-app** by TMDB's terms of use. It is already in
the OpenAPI description; it still has to appear in both apps.

**The search cache is per-instance.** Behind several replicas the hit rate falls
but nothing breaks. A shared cache can be introduced later without changing any
calling code.

## Phase 3 — Friends

[#90](https://github.com/dhuelin/watch-guru/issues/90): a small social layer
for people who watch a lot. Built one step at a time, each its own PR, and each
live as soon as it merges (decided 2026-12-02).

| Step | What | State |
|---|---|---|
| 1 | Profiles, who can follow you, follow requests, block, report, name filter | Built ([`MODERATION.md`](MODERATION.md), [`COMMUNITY-GUIDELINES.md`](COMMUNITY-GUIDELINES.md)) |
| 2 | What the people you follow watched recently: opt-in sharing, a feed on the Friends tab, recent watching on profiles | Built |
| 3 | Recommending a title to one's own followers, with a filtered note; a list with a badge, dismiss and report | Built (push notification waits for #37) |
| 4 | Quizzes: Watch Guru's own for 46 well-known titles, and multiple-choice ones people write (filtered, no links, reportable); first score kept | Built |

Reports are read by hand until there is an admin screen; somebody must check
them daily (Apple asks for action within 24 hours).

## Explicitly not planned

- **A shared cross-platform UI layer.** The point of two native codebases is
  two native apps; a shared component abstraction would undo that.
- **Scraping streaming services with stored user credentials.** The schema
  supports linked accounts structurally, but holding people's Netflix passwords
  is a liability with no good version. Official APIs and user-initiated exports
  only.
- **Video playback.** Watch Guru tracks and points at; it does not play.

---

## The widgets

[#20](https://github.com/dhuelin/watch-guru/issues/20) shipped Up Next on both
platforms: next episode, series, code and progress, at every size, markable
from the home screen without launching anything, with a prompt rather than an
error while signed out. [#281](https://github.com/dhuelin/watch-guru/issues/281)
reworked it and added a second widget:

- **Up Next** is poster-first like the app: the small size is the episode's
  still with the text over it, the wider sizes put the poster beside each row,
  and progress is a bar. iOS adds the round and one-line lock-screen sizes.
- **Coming up** lists new episodes of the series in the library, by day
  ("Today", "Tomorrow", then weekdays), from the same calendar as Home. iOS
  writes one timeline entry per midnight from a two-week feed; Android asks for
  a redraw just after midnight with an inexact, non-waking alarm. Either way
  "Tomorrow" becomes "Today" without the app being opened. The header opens
  Coming up on Home (`watchguru://coming-up`), a row opens the series.

**Artwork.** Neither framework can draw a URL. On iOS the app downloads each
poster and still once, shrinks it to the pixels a widget draws, and stores a
JPEG in the App Group (`WidgetArtwork`); the widget reads files of a few
kilobytes and draws a placeholder until they arrive. On Android the widget asks
the app's Coil loader for bitmaps at their drawn size, from its disk cache,
before composing, since every bitmap travels to the launcher in one parcel.

**Keeping the Android widget right** ([#417](https://github.com/dhuelin/watch-guru/issues/417)).
Glance runs `provideGlance` once per session and only recomposes for the next
45 seconds, so what a widget shows is held in `HomeScreenWidgets` and collected
in the content; a value read before `provideContent` would stay what it was. It
is read again after every change made on the phone, after a sync, when the app
comes to the front and is more than five minutes behind, when somebody signs in
or out, and every four hours by `WidgetRefreshWorker`, which waits for a
connection and also sends what was marked without one. A failure of any kind
shows the last list there is, and so does a widget whose app Android has ended,
until the answer arrives. When a session ends, both kept lists go with it.

**How each platform gets its data differs, and it is not drift.** On Android a
Glance widget runs inside the app's own process, so it uses the very repository
the screens use. On iOS a widget is a separate process that can read neither the
app's memory nor its container, so the app writes a small feed into a shared App
Group and the widget draws that. Giving iOS the Android design would mean linking
the whole generated API client into an extension to read six fields; giving
Android the iOS design would mean maintaining a feed file for no reason.

**Marking, when the session has expired.** The iOS widget deliberately cannot
refresh a session — that is a second endpoint, a rotating refresh token, and a
Keychain write racing the app. Instead the mark joins the queue the app already
replays. It is safe to send it twice because every mark carries a `clientRef` and
the server treats a repeat as the same event
([#21](https://github.com/dhuelin/watch-guru/issues/21)); without that this
design would turn a flaky connection into rewatches.
