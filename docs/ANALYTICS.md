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
`friends/people`, `friends/edit`, `friends/recommendations`, `history`,
`stats`, `server`, `trakt`, `plex-account`, `import`, `notifications`,
`my-services`. Never an id, a handle or a title.

**Events**, with no parameters other than the ones named:

| Event | When |
|---|---|
| `login` (Google's standard event, `method` = `google` or `apple`) | A sign-in that reached the backend |
| `title_added` | A title added to the library, sent or queued offline |
| `episode_watched` | One episode marked: Up Next, a title screen, a swipe; on Android also the home-screen widget (on iOS the widget writes without the app, so its marks are not counted) |
| `episodes_caught_up` | "Mark everything up to here" |
| `film_watched` | A film logged |
| `quiz_completed` / `quiz_published` | A quiz answered / written |
| `recommendation_sent` | A title recommended to followers |
| `user_followed` | A follow (or follow request) sent |
| `taste_setup_started` / `taste_setup_finished` / `taste_setup_skipped` | The swipe taste setup opened / closed from its summary / skipped from its welcome screen. No titles or verdicts are sent |
| `share_card` (`card_type` = `stats`, `favourites` or `log`) | A share card handed to the target picked in the share sheet (#257); a cancelled sheet is not counted, a target that loads the image twice may count twice. Never which title or whose favourites |

The offline writes are counted where they happen (`OfflineRepository`,
`OfflineClient`), so a mark from Up Next, a title screen and a swipe all count,
and a replay of a queued write is not counted twice. The social ones are
counted in `SocialRepository` / `WatchGuruClient` after the server accepted
them.

Firebase adds its own automatic events (`first_open`, `session_start`,
`app_update` and so on). Its automatic screen reporting is off on both
(`google_analytics_automatic_screen_reporting_enabled`,
`FirebaseAutomaticScreenReportingEnabled`), so each screen is counted once,
under the names above.

On iPad, Up Next shows the first series beside the list without being asked,
so iPad reports a `title` view that phones and Android only report on a tap.

**Never sent:** a user id, the account, an email, search terms, which title or
episode, a handle. No `setUserId` call exists, and the app-instance id is reset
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
after sign-in: a new user's first sign-in is not counted, only later ones. Read the reports
with that in mind.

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
  request or response body is attached.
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
