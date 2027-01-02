# App Store listing

What App Store Connect asks for that can be written down in advance. The Play
equivalent, and the account and backend steps both stores share, are in
[`STORE-LISTING.md`](STORE-LISTING.md). Code signing and TestFlight are
[#34](https://github.com/dhuelin/watch-guru/issues/34) and need the Apple
Developer account, so they are not here.

## Already in the build

These used to be console questions or upload failures, and are now answered by
the project itself:

| What | Where | Effect |
|---|---|---|
| Version and build number | `ios/project.yml`, `MARKETING_VERSION` (kept equal to the root `VERSION` file by CI) / `CURRENT_PROJECT_VERSION` | Now actually reach the Info.plist. Before, every build said 1.0 (1), and App Store Connect refuses a build number it has seen. A release workflow should pass `CURRENT_PROJECT_VERSION=${{ github.run_number }}`, as the Android one does for `versionCode`. |
| Export compliance | `ITSAppUsesNonExemptEncryption = NO` in the Info.plist | The "does your app use encryption" question is not asked per build. HTTPS through the system is exempt. |
| Privacy manifest | `ios/WatchGuru/Resources/PrivacyInfo.xcprivacy` | Declares what the app's own code collects (no tracking). Google's ads and consent packages ship their own manifests, which Xcode merges into the privacy report; the App Privacy form below covers both. |
| No tracking prompt | No `NSUserTrackingUsageDescription` in `project.yml` | The build shows no ads and never asks. With the text in it, App Store Connect takes no "no tracking" answers ([ADS.md](ADS.md#before-ads-go-on-for-iphone)). |
| Photos prompt | `NSPhotoLibraryAddUsageDescription` in `project.yml`, translated in `InfoPlist.xcstrings` | Shown the first time someone chooses Save Image in the share sheet of a share card (#420). Add-only: the app never reads the photo library, so App Privacy needs no "Photos" answer. Without the text iOS ends the app at that moment. |
| App icon | `ios/WatchGuru/Resources/Assets.xcassets/AppIcon.appiconset` | 1024×1024, no alpha. |

## Screenshots

In [`store/screenshots/`](store/screenshots/README.md). Upload the framed
ones of each language.

| Slot | Files | Size |
|---|---|---|
| iPhone 6.9" display | `framed/iphone-6.9/<language>/*.png` (8) | 1320×2868 |
| iPad 13" display | `framed/ipad-13/<language>/*.png` (8) | 2064×2752 |

App Store Connect scales the 6.9" set down for every smaller iPhone and the
13" set for every smaller iPad, so these are the only two slots required.

The app runs on iPad too (`TARGETED_DEVICE_FAMILY = "1,2"`), with its own
layout at regular width: a sidebar, poster grids for Library and Search, and Up
Next beside the chosen series. App Store Connect requires an iPad 13" set for
that, and scales it down for smaller iPads.

## The texts

Name, subtitle, promotional text, keywords and description, in five languages,
are in [`store/listing.md`](store/listing.md), one block per field, ready to
paste; the source and the check are described in
[STORE-LISTING.md](STORE-LISTING.md#the-texts). The locales are `en-US`,
`de-DE`, `es-ES`, `fr-FR` and `pt-BR`.

- The promotional text can change without a new build; every other field needs
  a new version.
- Apple searches name, subtitle and keywords together, so no keyword repeats a
  word of the other two.
- Trakt, Plex, Jellyfin and Emby are deliberately absent from the keywords:
  other products' names there are a common rejection under guideline 2.3.7,
  even for an app that integrates with them. They are fine in the description.
- The description is the Play one with its own line about the platform.

## App information

| Field | Value |
|---|---|
| Bundle ID | `dev.huelin.watchguru` (widget: `dev.huelin.watchguru.widgets`) |
| SKU | `watchguru-ios` — any string; never shown |
| Primary category | Entertainment |
| Secondary category | Utilities |
| Content rights | Answer **yes**, the app shows third-party content (TMDB catalogue data and artwork), and that you have the rights to use it under TMDB's API terms. |
| Privacy policy URL | `https://watchguru.moonwiselabs.com/privacy` (#99; the old GitHub Pages URL forwards there) |
| Support URL | `https://moonwiselabs.com/support` — must be a page that shows a way to get in touch; a bare `mailto:` is not accepted |
| Copyright | `2026 Huelin.dev` |

## App Privacy — answers for the form

The same facts as the Play Data safety table and the privacy manifest, with
the two differences explained below the table.

**Do you or your third-party partners collect data from this app?** Yes.

| Data type | Linked to the user | Used for tracking | Purpose |
|---|---|---|---|
| Contact Info → Email Address | Yes | No | App Functionality |
| Contact Info → Name | Yes | No | App Functionality (the sign-in name, and the Friends name a user chooses) |
| User Content → Other User Content | Yes | No | App Functionality (library and history; Friends handle, follows, blocks and reports; recommendations and their notes; quizzes they write, their first score on each quiz they take, and the ratings and flags they give quizzes; likes on viewings in the feed; the rating, mood and note on their own viewings; favourite titles and taste-setup answers; viewings shared with followers when the user turns that on) |
| Identifiers → User ID | Yes | No | App Functionality |
| Identifiers → Device ID | Yes | No | App Functionality (the push token, linked); Analytics (Google Analytics for Firebase: its app-instance id) |
| Location → Coarse Location | No | No | Analytics (Google Analytics for Firebase, estimated from the IP address) |
| Usage Data → Product Interaction | No | No | Analytics (Google Analytics for Firebase: screens opened and a few counted actions) |
| Diagnostics → Crash Data | No | No | App Functionality (Firebase Crashlytics, #326: crash reports the user can turn off in Settings) |

**No tracking and no ad data while the iOS app shows no ads** (#402): the ads
SDK ships in the app but is never started, and the build has no text for
Apple's tracking prompt. Choose the new build in App Store Connect before
changing these answers; with a build that has the text they are refused.

Google Analytics for Firebase ([ANALYTICS.md](ANALYTICS.md)) is not linked to
the account, and it is not tracking: with ad_storage denied it does not use the
IDFA, and its vendor-id collection is switched off; Google's disclosure is
<https://support.google.com/analytics/answer/10285841>. Device ID is one row in
Apple's form: tick Linked, since the push token is.

### With ads on

Only with a build that can show ads ([ADS.md](ADS.md#before-ads-go-on-for-iphone)).
These rows then replace the ones above, or are added:

| Data type | Linked to the user | Used for tracking | Purpose |
|---|---|---|---|
| Identifiers → Device ID | Yes | **Yes** | App Functionality (the push token, linked); Third-Party Advertising, Analytics (Google's ads SDK: the advertising identifier, only after "Allow" in the tracking prompt, and the vendor identifier; Google Analytics for Firebase: its app-instance id) |
| Location → Coarse Location | No | **Yes** | Third-Party Advertising, Analytics (Google's ads SDK and Google Analytics for Firebase, estimated from the IP address) |
| Usage Data → Product Interaction | No | **Yes** | Third-Party Advertising, Analytics (Google's ads SDK: app launches, taps on ads; Google Analytics for Firebase: screens opened and a few counted actions) |
| Usage Data → Advertising Data | No | **Yes** | Third-Party Advertising, Analytics (Google's ads SDK: which ads were seen) |
| Diagnostics → Crash Data | No | No | Third-Party Advertising, Analytics (Google's ads SDK); **App Functionality** (Firebase Crashlytics, #326: crash reports the user can turn off in Settings) |
| Diagnostics → Performance Data | No | No | Third-Party Advertising, Analytics (Google's ads SDK: load times, hang rate, energy use) |

They follow Google's disclosure for the Mobile Ads SDK
(<https://developers.google.com/admob/ios/privacy/data-disclosure>); compare it
again whenever the SDK is updated. "Used for tracking" is Yes because Google
may combine them with data from other companies' apps for advertising, which
is Apple's definition, and it is why the app then shows the tracking prompt.
The label then also has **Data Used to Track You**: Identifiers, Location, Usage
Data.

### Why these answers

**User ID** is the account: the backend stores the stable subject Apple's or
Google's sign-in hands over and its own account id, and Apple's definition of
User ID ("account ID, assigned user ID … that can be used to identify a
particular user or account") covers both.

**Device ID** is the APNs push token. Apple defines the category as "such as
the device's advertising identifier, or other device-level ID", and the token
is a device-level ID the backend stores linked to the account. It exists only
while notifications are switched on and is deleted when they are switched off
or the user signs out. Unlike Android, where no token is obtained until #37,
the iOS app does register with APNs in v1, so the two stores' answers differ
on purpose.

**Search History is not collected** in Apple's sense: Apple excludes data that
is not retained longer than needed to service the request in real time, and
search terms are only passed on to TMDB and held in a 60-second in-memory
cache. Play asks the question differently ("processed ephemerally" is an
answer it offers), which is why it appears in the Play table.

Everything else, including Precise Location, Browsing and Search History and
Contacts: **not collected**. The region is a setting, not a location reading.

The resulting label: no "Data Used to Track You". **Data Linked to You**: Contact Info, User Content, Identifiers. **Data
Not Linked to You**: Diagnostics, Location, Usage Data.

## Age rating

Answer every content question **None**, except the ones about third-party
content the app displays: titles, synopses and posters from TMDB include
mature films. Answering "Infrequent/Mild" for mature or suggestive themes is
the honest answer; the resulting rating, checked on 2026-12-09, is below.
No web browsing, no gambling, no purchases. **Advertising: No** while the
iOS app shows no ads, Yes once it does; this is its own question in the current
questionnaire.

**User-generated content: Yes**, since Friends (#90): other users see a
person's chosen name and @handle, whom they follow, and, if they turn sharing
on, what they watched lately. A user can recommend a title to their own
followers with a short note, and write a multiple-choice quiz about a title
for everybody in Friends to take. A user can also like a viewing in the feed,
and rate or flag a quiz they took. There is no chat or messaging. Apple's guideline 1.2 then asks for a filter, reporting, blocking
and published terms; where each one is lives in [`MODERATION.md`](MODERATION.md).
**Social Media: Yes.** Friends has a feed of what followed people watched,
with likes, and community quizzes everybody can find, sorted by rating and
plays. That is Apple's "interaction with user-generated content through a
social feed or similar discovery method". **Messaging and Chat: No**,
**Shared Location: No**, **Unrestricted Web Access: No**, **Parental
Controls / Age Assurance: No**.

Checked in App Store Connect on 2026-12-09: with these answers the calculated
rating is **13+** (14+ in Brazil, 12+ in Korea), the same as before Social
Media was answered Yes.

Nothing in App Privacy changed with likes, viewing ratings and notes, quiz
ratings and flags, favourite titles or the taste setup: they all fall under
User Content → Other User Content, linked, App Functionality. The rating, mood
and note on a viewing are private; only their author sees them.

## App Review information

**Sign-in required: yes**, with a demo account (email and password). The notes
for the reviewer, the reply to a 2.1 request and the shot list for the
recording are in [APP-REVIEW.md](APP-REVIEW.md).

Contact: the account holder's name, phone and `support@moonwiselabs.com`.
