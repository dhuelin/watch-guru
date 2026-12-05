# Analytics

Both apps report usage to **Google Analytics for Firebase**: which screens are
opened and how often a few actions happen. It answers "what do people use, and
where do they stop", nothing more. The privacy policy describes it under
**Usage statistics** ([PRIVACY.md](PRIVACY.md)).

## What is sent

**Screens.** A `screen_view` each time a screen opens, named the same on both
platforms, from the Android route pattern (`ScreenNames.kt`; iOS passes the
same names to `.screenView(_:)`): `home`, `search`, `library`, `friends`,
`profile`, `title`, `quizzes`, `quiz`, `quiz/new`, `friends/user`,
`friends/people`, `friends/edit`, `friends/recommendations`, `history`,
`stats`, `server`, `trakt`, `import`, `notifications`, `my-services`. Never an
id, a handle or a title.

**Events**, with no parameters:

| Event | When |
|---|---|
| `login` (Google's standard event, `method` = `google` or `apple`) | A sign-in that reached the backend |
| `title_added` | A title added to the library, sent or queued offline |
| `episode_watched` | One episode marked, from anywhere |
| `episodes_caught_up` | "Mark everything up to here" |
| `film_watched` | A film logged |
| `quiz_completed` / `quiz_published` | A quiz answered / written |
| `recommendation_sent` | A title recommended to followers |
| `user_followed` | A follow (or follow request) sent |

The offline writes are counted where they happen (`OfflineRepository`,
`OfflineClient`), so a mark from Up Next, a title screen and a swipe all count,
and a replay of a queued write is not counted twice. The social ones are
counted in `SocialRepository` / `WatchGuruClient` after the server accepted
them.

Firebase adds its own automatic events (`first_open`, `session_start`,
`app_update` and so on).

**Never sent:** a user id, the account, an email, search terms, which title or
episode, a handle. No `setUserId` call exists, and the app-instance id is reset
on sign-out (`resetAnalyticsData`), so on a shared device one person's use is
not counted as another's.

## Consent

Collection is **off at launch** (`firebase_analytics_collection_enabled` in
`AndroidManifest.xml`, `FIREBASE_ANALYTICS_COLLECTION_ENABLED` in
`ios/project.yml`) and is switched on only once Google's consent step (UMP,
the same form as the ads, [ADS.md](ADS.md)) has settled for this launch:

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
privacy settings**, so withdrawing stops collection immediately.

Consent mode: `ad_storage`, `ad_user_data` and `ad_personalization` are denied
for everyone, always. Analytics here is never used for advertising. Android
also sets `google_analytics_adid_collection_enabled=false`; iOS sets
`GOOGLE_ANALYTICS_IDFV_COLLECTION_ENABLED=false` and links only the
`FirebaseAnalytics` product.

Because of this, people in the EEA who decline are not in the numbers at all,
and nothing is counted before the consent step, which runs after sign-in: a
new user's first sign-in is not counted, only later ones. Read the reports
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
committed so that tag releases (Release Android, Xcode Cloud) pick them up.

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

To check events arrive, use **DebugView** with a release build (from internal
testing or TestFlight): on Android
`adb shell setprop debug.firebase.analytics.app dev.huelin.watchguru`; on iOS
add `-FIRDebugEnabled` to the scheme's launch arguments of an archived build
run from Xcode, or look at the **Realtime** report, which shows events within
a minute.

The same Firebase project is the one #37 (Android push through FCM) needs.

## Store forms

No answer changes, only the reasons, which are in
[STORE-LISTING.md](STORE-LISTING.md) (Play Data safety) and
[APP-STORE-LISTING.md](APP-STORE-LISTING.md) (App Privacy): app interactions,
the app-instance id (Device or other IDs / Device ID) and approximate location
were already declared for Analytics because of the ads SDK. Firebase processes
on Watch Guru's behalf, so on Play it is "collected", not "shared"; on Apple it
is not linked to the user and not tracking.
