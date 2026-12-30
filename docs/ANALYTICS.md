# Analytics

Both apps report usage to **Google Analytics for Firebase**: which screens are
opened and how often a few actions happen. It answers "what do people use, and
where do they stop", nothing more. The privacy policy describes it under
**Usage statistics** ([PRIVACY.md](PRIVACY.md)).

## What is sent

**Screens.** A `screen_view` each time a screen opens, named the same on both
platforms: Android derives them from its route patterns (`ScreenNames.kt`),
iOS lists them in `ScreenName` (`UsageAnalytics.swift`), and both apps' unit
tests check them against this list: `home`, `search`, `library`, `friends`,
`profile`, `title`, `quizzes`, `quiz`, `quiz/new`, `friends/user`,
`friends/people`, `friends/edit`, `friends/recommendations`, `friends/likes`,
`friends/likers`, `history`,
`stats`, `server`, `trakt`, `plex-account`, `import`, `notifications`,
`my-services`. Never an id, a handle or a title.

**Events.** The same names and parameters on both apps (`UsageEvent.kt`,
`UsageAnalytics.Event`); both apps' unit tests check the names against the
list below. A parameter is only ever a fixed word, a count bucket or a
rating: never a title, an id, a search term or a handle. Buckets: results
`0` / `1-5` / `6+`; counts `0` / `1-10` / `11-50` / `51-200` / `200+`.

| Event | When | Parameters |
|---|---|---|
| `sign_up` (Google's standard) | The sign-in that created the account (the server says so in `newAccount`) | `method` = `google` / `apple` / `email` |
| `login` (Google's standard) | Any other sign-in that reached the backend | `method` |
| `title_added` | A title added to the library, sent or queued offline | `media_type` = `tv` / `movie` |
| `watchlist_added` | A title put on the Watchlist: a plain add, a quick "Watchlist", or a status change to it | `media_type`, `source` = `search` / `details` / `library` / `recommendation` / `friend` |
| `watchlist_removed` / `title_removed` | A title taken out of the library, from the Watchlist / from any other status | `media_type` |
| `episode_watched` | One episode marked | `source` = `up_next` (a button), `swipe` (a swipe on an Up Next row), `details` (a title screen), `widget` (Android's widget; on iOS the widget writes without the app, so its marks are not counted) |
| `episodes_caught_up` | "Mark everything up to here" | – |
| `season_watched` | "Mark season" | – |
| `film_watched` | A film logged | – |
| `episode_unwatched` / `film_unwatched` | An explicit unwatch: an episode unticked on a title screen, or a viewing deleted from History. An undo is not counted | – |
| `title_rated` | A rating set | `rating` = `1`…`10` |
| `search` (Google's standard, **without** `search_term`) | A search answered (debounced as the person types) | `results` bucket |
| `search_result_opened` | A search result opened, once per result per search; not a trending title | `media_type`, `position` = `1`…`9`, `10+` |
| `where_to_watch_opened` | "See all watch options" tapped | `provider` = `justwatch` (TMDB has one page per title, not a link per service) |
| `import_started` / `import_finished` / `import_failed` | A file matched / written / refused part-way | `source` = `tv_time` / `todo_movies` / `letterboxd` / `imdb` / `netflix` / `csv`; `item_count` bucket on finish (not Google's reserved `items`) |
| `service_connected` / `service_disconnected` | Plex, Plex account, Jellyfin, Emby or Trakt | `service` = `plex` / `plex_account` / `jellyfin` / `emby` / `trakt` |
| `sync_run` | A sync the person started ("Sync now", "Full sync") finished. Scheduled syncs run on the server and are not counted | `service`, `kind` = `now` / `full`, `added` bucket or `background` |
| `taste_setup_started` / `taste_setup_finished` / `taste_setup_skipped` | The swipe taste setup opened / closed from its summary / skipped from its welcome screen | – |
| `taste_swipe` | Each swipe in the taste setup ("Still watching?" is not a second one) | `verdict` = `seen` / `want` / `no` / `skip` |
| `quiz_completed` / `quiz_published` | A quiz answered / written | – |
| `recommendation_sent` | A title recommended to followers | – |
| `recommendation_opened` | A recommendation from someone opened | `source` = `friend` (`app` is kept for suggestions the app makes itself, none yet) |
| `user_followed` | A follow (or follow request) sent | – |
| `share` (Google's standard, without an item id) | A link handed to the target picked in the share sheet | `content_type` = `title` / `profile` / `list` (`title` is iOS only for now: Android has no title share yet) |
| `share_card` | A share card handed to the target picked in the share sheet (#257) | `card_type` = `stats` / `favourites` / `log` / `monthly_wrap` |
| `notification_opened` | The app opened from a push | `type` = `new_episode` / `other` |
| `settings_changed` | Region, streaming services, notifications changed. The app language is the system's setting, so it is a user property instead | `setting` = `region` / `streaming_services` / `notifications` |
| `error_shown` | An error the person saw, counted each time it shows (a screen that fails twice counts twice) | `area` = `sign_in`, `sync`, `import`, `network` (a screen that could not load) |
| `tip_shown` / `tip_closed` | A one-time tip for a hidden gesture (#336) on screen for the first time / gone for good, closed or because its gesture was used while it showed. A gesture found before its tip showed counts nothing | `tip` = `episodes` / `library`; on `tip_closed` also `reason` = `closed` / `used` |

`source` is used by several events with different words; in a GA4
custom dimension it is one dimension, so read it filtered by event name.

A cancelled share sheet is not a share; a target that loads the item twice
may count twice.

**Not sent: `logout` and `account_deleted`.** Signing out resets the
analytics id (below), and Firebase's reset deletes events still waiting on
the device, so an event logged a moment before would almost never arrive.
Account deletions can be read from the backend instead.

**User properties**, set whenever the app learns them; Firebase sends the
last value with every later event:

| Property | Value | Set from |
|---|---|---|
| `library_size` | count bucket | the all-time Stats totals, on both |
| `connected_services` | `none`, the one service, or `several` | every connection status the app reads, kept on the device (cleared on sign-out) so one screen's answer does not overwrite another's |
| `onboarded` | `yes` / `no` | the taste profile |
| `friends` | count bucket of the people the user follows | the Friends status |
| `app_language` | the language the screens are in (`en`, `de`, …) | each launch |

Firebase forgets user properties when its data is reset (consent withdrawn,
sign-out), so both apps keep this launch's values and set them again once
consent allows collection; after sign-out only `app_language` is kept.

**Sign-ins wait for consent.** On a fresh install the consent step runs only
after sign-in, so a `sign_up` or `login` logged at once would land while
collection is still off. Both apps hold it (and a sign-in error) until this
launch's consent step answers, then send it if the answer allows analytics
and drop it if not. The same for the taste setup's opening and its end: the
consent form comes after a new account's setup (#232, #418), and
`taste_setup_finished` is a step of the funnel below. The swipes in between
are not held; where consent is required, a new account's are not counted.

The offline writes are counted where they happen (`OfflineRepository`,
`OfflineClient`), so a mark from Up Next, a title screen and a swipe all count,
and a replay of a queued write is not counted twice. The social ones are
counted in `SocialRepository` / `WatchGuruClient` after the server accepted
them; connections, syncs and settings in `WatchGuruRepository` /
`WatchGuruClient`.

Firebase adds its own automatic events (`first_open`, `session_start`,
`app_update` and so on). Its automatic screen reporting is off on both
(`google_analytics_automatic_screen_reporting_enabled`,
`FirebaseAutomaticScreenReportingEnabled`), so each screen is counted once,
under the names above.

On iPad, Up Next shows the first series beside the list without being asked,
so iPad reports a `title` view that phones and Android only report on a tap.

**Never sent:** a user id, the account, an email, search terms, which title or
episode, a handle, an exact count. No `setUserId` call exists, and the app-instance id is reset
on sign-out and when a session expires (`resetAnalyticsData`), so on a shared
device one person's use is not counted as another's.

## Consent

Collection is **off on a fresh install** (`firebase_analytics_collection_enabled`
in `AndroidManifest.xml`, `FIREBASE_ANALYTICS_COLLECTION_ENABLED` in
`ios/project.yml`). Firebase remembers the last setting across launches, so
the app sets it again **as the process starts** (`WatchGuruApplication`,
`UsageAnalytics.configure`) from the answer Google's consent tool (UMP, the
same form as the ads, [ADS.md](ADS.md)) stored last time, and **again** once
this launch's consent step has settled. Signed-out launches never reach the
consent step, so the start-up check is theirs; if their stored answer has
expired under TCF, UMP only finds out at the next signed-in launch, until
which the last answer stands. The rule:

- UMP says consent is **not required** (outside the EEA, UK, Switzerland):
  analytics on.
- Consent **obtained** under GDPR: on only if the person agreed to TCF
  **Purpose 1**, "Store and/or access information on a device", which is what
  the app-instance id is. Read from `IABTCF_PurposeConsents`.
- Obtained under another law (US states): on; those regulate selling and
  sharing, and analytics with every ad signal denied does neither.
- **Required** (not answered yet) or **unknown**: off.

The rule is `AnalyticsConsent` on both platforms, with the same unit tests.
It runs after every consent update, including a change from **Profile → Ad
privacy settings**, so withdrawing stops collection immediately. Whenever it
says no, `resetAnalyticsData` also deletes the identifier Firebase kept.

**Why Purpose 1, deliberately.** UMP's GDPR message is an IAB TCF form about
ads; it does not name usage statistics. Purpose 1 ("Store and/or access
information on a device") is the closest signal it gives and the one that
covers the app-instance id, and the privacy policy says that this answer also
decides statistics. The stricter alternative is to switch on publisher
purposes in the AdMob GDPR message, if AdMob offers it for the message, and
read `IABTCF_PublisherConsent` instead (Purpose 1, plus 8 or 9 for
measurement). Revisit this if a regulator's guidance or a complaint asks for
a separate analytics choice.

Consent mode: `ad_storage`, `ad_user_data` and `ad_personalization` are denied
for everyone, always. Analytics here is never used for advertising. Android
also turns off the advertising ID and the Android ID
(`google_analytics_adid_collection_enabled`,
`google_analytics_ssaid_collection_enabled`); iOS turns off the vendor id
(`GOOGLE_ANALYTICS_IDFV_COLLECTION_ENABLED`). The ads SDK links AdSupport on
iOS, but with `ad_storage` denied Analytics does not use the IDFA. What is left
is Firebase's app-instance id, which the reset above and sign-out delete.

Because of this, people in the EEA who decline are not in the numbers at all,
and on a fresh install nothing is counted before the consent step, which runs
after sign-in. The sign-in itself is held until then (above), so a new user's
`sign_up` and taste setup are still counted when they agree. Read the reports with that in mind.

## Debug builds send nothing

- **Android:** the config is `android/app/src/release/google-services.json`,
  so only release builds have a Firebase app. The google-services plugin is
  set to `WARN` when the file is missing, and `Analytics` checks
  `FirebaseApp.getApps()` before every call, so debug builds (and any build
  before the file exists) build and run normally.
- **iOS:** `UsageAnalytics.configure()` does nothing in Debug, and in Release
  only if `GoogleService-Info.plist` is in the bundle
  (`ios/WatchGuru/Resources/`).

Neither file is a secret: both ship inside every installed app. They are
committed (the .gitignore files make an exception for exactly these paths) so
that tag releases (Release Android, Release iOS) pick them up. The Firebase
project is `watchguru-5cc22`.

The console writes `IS_ANALYTICS_ENABLED = false` into the iOS plist. That key
is legacy and does not control Analytics; collection is decided by
`FIREBASE_ANALYTICS_COLLECTION_ENABLED` and the consent code above, so leave
the file as downloaded.

## Setting it up (once)

1. [Firebase console](https://console.firebase.google.com) → **Create a
   project** "Watch Guru", Google Analytics **on**.
2. **Add app → Android**, package `dev.huelin.watchguru` (not the `.debug`
   one). Download `google-services.json` to
   `android/app/src/release/google-services.json`.
3. **Add app → Apple**, bundle id `dev.huelin.watchguru`. Download
   `GoogleService-Info.plist` to `ios/WatchGuru/Resources/`.
4. In Google Analytics (Admin, for the property Firebase created):
   - **Data retention**: leave event data at **2 months**; the privacy policy
     says so.
   - **Data collection → Google signals**: leave **off**.
   - **Account → Data sharing settings**: switch everything off except
     "Technical support" if you like; leave Google Ads and other products
     unlinked.
   - **Account → Data processing terms**: accept them (needed for Google to act
     as a processor under GDPR).
5. Release. Nothing appears until a release build has run on a device whose
   consent allows it.

To check events arrive, use **DebugView**: on Android, install a release build
(internal testing) and run
`adb shell setprop debug.firebase.analytics.app dev.huelin.watchguru`; on iOS,
in Xcode set the Run scheme's build configuration to **Release** (with the
real `GoogleService-Info.plist` in place) and add `-FIRDebugEnabled` to its
launch arguments. A TestFlight build cannot take launch arguments; the
**Realtime** report shows its events within a minute.

The same Firebase project is the one #37 (Android push through FCM) needs.

## Reading the numbers (#322)

Three sources, each answering something the others can't:

| Source | Counts | Where |
|---|---|---|
| Backend database | **Every** account: sign-ups, active accounts, what gets tracked. The true totals. | `tools/stats.sh` |
| Firebase / GA4 | Only people who allowed analytics (many EEA users decline), but shows *how* the app is used: screens, funnels, retention, the events above. | [Looker Studio report](#the-looker-studio-report-once) or the [GA4 console](https://analytics.google.com) |
| Stores | Installs, uninstalls, ratings, crashes and ANRs. | [Play Console](https://play.google.com/console) → Statistics and Android vitals; [App Store Connect](https://appstoreconnect.apple.com) → Analytics |

### Key metrics, weekly

- **Sign-ups** (backend): is anyone arriving? Compare with store installs to
  see how many install but never sign in.
- **Active accounts, 7 and 30 days** (backend): the real audience. 7 ÷ 30 is
  how sticky the app is; under about 20 % means people try it and leave.
- **People who logged by hand, per week** (backend, `loggedByHand`): the main
  number on the owner's dashboard (ops.huelin.dev). People with at least one
  manual watch event saved that week and still in their history. Not counted:
  syncs, imports, watchlist adds, "seen it" swipes in the taste setup, and
  setting a title to Watched ("Mark watched"), which writes no viewing (#168).
  So it reads a little low.
- **Episodes and films marked watched per week, by how** (backend): manual marks are the
  core habit; imports and syncs show which switcher paths work.
- **New-user funnel** (GA4: `sign_up` → `taste_setup_finished` →
  `episode_watched` or `film_watched`): where new people drop out.
- **Retention D1 / D7 / D30** (GA4 cohort): whether changes make people stay.
- **Crash-free users** (Crashlytics, vitals): should stay above 99.5 %.

### Backend totals: `tools/stats.sh`

`GET /api/v1/admin/stats` returns totals and an eight-week table, never a row
about one person. No app account can read it: it needs the key in the
`X-Watch-Guru-Admin-Key` header, and without it (or with no key configured)
it is a 404. "Active" means the app renewed its session, which it does at
every launch.

Once:

1. `openssl rand -base64 36` and set it on Fly:
   `fly secrets set WATCH_GURU_ADMIN_STATS_KEY='<key>' -a watch-guru-api`
   (it reaches production with the next deploy from `main`).
2. On the Mac, keep it in the Keychain:
   `security add-generic-password -s watch-guru-admin-stats -a "$USER" -w '<key>'`

Then `tools/stats.sh` prints the summary, `tools/stats.sh --json` the JSON.

The owner's dashboard (dhuelin/huelin-ops) reads the same endpoint with the same
key every few hours and keeps three weekly counts: `loggedByHand`, `signUps` and
`active`. Keep those names, or change them there too. To change the key: first on Fly, then
in the Keychain (`security add-generic-password -U …`), then there.

### The Looker Studio report (once)

GA4's own reports work, but one page with the key charts is quicker to read:

1. [Looker Studio](https://lookerstudio.google.com) → **Create → Report** →
   **Google Analytics** connector → the Watch Guru property.
2. Add: a scorecard row (Active users, New users, Engagement rate, Event
   count), a time series of Active users by day, a table of **Event name ×
   Event count** filtered to the events above, a bar chart of **Screen
   class** by views, and a funnel (Explore in GA4 if Looker's free funnel
   chart is missing) of `sign_up` → `taste_setup_finished` → `episode_watched`.
3. Set the date range to "Last 28 days" with comparison to the previous period
   and share it with nobody else.

GA4 keeps event data for 2 months (see "Setting it up"), so the report shows at
most that far back; BigQuery export (free sandbox) would keep more if that ever
matters.

## Store forms

No answer changes, only the reasons, which are in
[STORE-LISTING.md](STORE-LISTING.md) (Play Data safety) and
[APP-STORE-LISTING.md](APP-STORE-LISTING.md) (App Privacy): app interactions,
the app-instance id (Device or other IDs / Device ID) and approximate location
were already declared for Analytics because of the ads SDK. Firebase processes
on Watch Guru's behalf, so on Play it is "collected", not "shared"; on Apple it
is not linked to the user and not tracking.

## Crash reports

Firebase Crashlytics in both apps (#326), same Firebase project, release builds
only (debug builds have no Firebase config, as above).

- **On by default, with a way out** (decided 2026-12, #326). A report holds
  the stack trace, app version, device model, OS and the Firebase installation
  id, never an account, title or anything typed, so it does not wait for the ad
  consent form. Legal basis: legitimate interest (GDPR Art. 6(1)(f)). Known
  residual risk: a strict reading of ePrivacy Art. 5(3) / §25 TDDDG may not
  count the installation id as strictly necessary; revisit if an authority or
  a user objects. When Analytics consent is given, Crashlytics also attaches
  Analytics breadcrumbs (screen and event names, which here carry no titles). Settings → **Share crash reports** turns it off and deletes unsent
  reports (`CrashReporting` on both platforms; the switch is stored on the
  device). Collection starts off in the Info.plist / manifest and is switched
  on from the stored choice at launch, so a person who said no never sends one.
- **Non-fatal reports** for answers that should never happen: a 5xx from the
  backend other than 502/503 (`api.server`, with the status) and a response the
  app could not decode (`api.decoding`, status 0 on both platforms). Custom
  keys `api_kind` and `api_status`; one issue per kind. Nothing from the
  request or response body is attached. Also `sync.lost`, when changes that
  waited offline were given up (#412): it carries how many (Android in
  `api_status`, iOS as `count` beside the report) and nothing about which.
  Android also reports `signout.unfinished`, with nothing beside it, when a
  sign-out that was cut off could not be finished at a start (#582),
  and `artwork.uncleared` when the kept posters could not be deleted.
- **No heap dumps.** On Android 17 and later Crashlytics can also upload a copy
  of the app's memory after a crash. It is off unless somebody sets it up in
  the Firebase console or CLI, and it has to stay off: such a copy can hold the
  session, the email address and titles, which the privacy policy says a report
  never does.
- **Readable stack traces.** Android: the Crashlytics Gradle plugin uploads the
  R8 mapping file of every release build. iOS: `tools/upload-ios-dsyms.sh`
  uploads the archive's dSYMs after the archive (Release iOS workflow,
  `verify-archive`); it never fails a build.
- **Where to look:** Firebase console → Crashlytics. Turn on the e-mail alerts
  for new issues and regressions (Project settings → Integrations, or the
  bell in Crashlytics) once, by hand.
- **Store forms:** Play Data safety adds *Crash logs* (collected, not shared,
  optional); App Privacy adds *App Functionality* to Crash Data. See
  [STORE-LISTING.md](STORE-LISTING.md) and [APP-STORE-LISTING.md](APP-STORE-LISTING.md).
