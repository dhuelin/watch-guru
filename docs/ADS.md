# Ads

Watch Guru is free and shows one small Google AdMob banner. This is how it
works, where the ids go, and what has to be set up outside the code.

## Switched on at 100 users (#214)

Ads are **off** until Watch Guru has **100 monthly active accounts**: accounts
whose session was renewed in the last 30 days, the "30 days" figure on the
`Active` line of `tools/stats.sh` (not sign-ups, so test and abandoned accounts
don't count; Firebase's "Active users" misses people who declined consent).

- **Off (the default):** no banner, no iOS tracking prompt, the ad SDK is
  never started and makes no request. Google's consent form (UMP) still runs,
  because analytics reads its answer (`ANALYTICS.md`).
- **Turning it on**, by hand, once the count is reached:
  `fly secrets set WATCH_GURU_ADS_ENABLED=true -a watch-guru-api`. The apps
  read it from `GET /api/v1/app-config` at launch and on each return to the
  app (at most hourly), so on Android the banner appears without a release.
  `false` (or unsetting it) turns ads off again the same way.
- **iPhone and iPad need a release first** (#402): the build carries no text
  for Apple's tracking prompt, and an app without it shows no ads whatever the
  switch says. See [below](#before-ads-go-on-for-iphone).
- **Offline:** each app keeps the last answer, so a launch without network
  keeps the previous state; before the first answer ads are off.
- **Store forms:** Play keeps declaring ads ("Contains ads", Data safety): the
  SDK ships in the app either way. **App Privacy declares no tracking and no
  ad data** as long as the iOS build cannot show ads.

### Before ads go on for iPhone

App Store Connect ties two things together: a build with
`NSUserTrackingUsageDescription` can only be submitted when App Privacy
declares tracking ([the message](https://developer.apple.com/forums/thread/715644)),
and an app that declares tracking but never asks is
[sent back](https://developer.apple.com/forums/thread/758583). With ads off the
reviewer would see no prompt, so the text left the build for the first store
version. To turn ads on for iOS, in this order:

1. Put the text back in `ios/project.yml` (`info.properties` of the app) and,
   in five languages, in `InfoPlist.xcstrings`. Both are in the pull request
   that removed them (#402), and `tools/check-ios-strings.py` fails when only
   one of the two has it.
2. Attach that build to the new version, then change App Privacy to the
   answers [with ads](APP-STORE-LISTING.md#with-ads-on), and answer
   Advertising in the age rating with Yes.
3. Rewrite the review notes: they say that there are no ads. Say it in the
   descriptions of both stores ([`listing.json`](store/listing.json), the last
   point, five languages), and take "no ads at the moment" out of [PRIVACY.md](PRIVACY.md) in two places.
4. Set the switch, so that the reviewer sees the prompt, and submit.
5. Only then publish the IDFA explainer (step 6 of
   [Setting up AdMob](#setting-up-admob-by-hand-once)).

## What the user sees (once on)

- **Where:** one standard 320×50 banner along the bottom of the signed-in app,
  above the navigation bar (Android; at the bottom edge where the tabs are in a
  rail at the side) or tab bar (iOS), separated from the
  content by a hairline. Nothing on the sign-in screen, nothing full-screen,
  nothing between actions. The size is fixed on purpose: anchored *adaptive*
  banners grow to as much as a fifth of the screen.
- **No empty space:** the banner takes no room until an ad has arrived. Before
  consent has settled, without network, behind an ad blocker or with no fill
  there is no banner, not a grey box. Declining consent does not remove the
  banner: Google then serves limited, non-personalised ads.
- **Consent:** after sign-in, and for a new account after the taste setup
  (#232, #418), Google's consent form (UMP) where the law
  requires it (EEA, UK, Switzerland), then on iOS Apple's tracking prompt if it
  has never been answered. Ads are requested only once that has settled.
- **Changing it later:** **Settings → Ad privacy settings**, shown only where
  UMP says the user must be able to (the same regions, plus the US states
  covered by a published US state regulations message). The privacy policy
  points there.
- **iPhone and iPad:** one banner per tab (each tab is its own view tree), so
  the first visit to a tab loads its own. Android has a single banner outside
  the navigation host. Hoisting iOS to one shared banner is a possible
  follow-up.

## Code

| | Android | iOS |
|---|---|---|
| Consent and SDK start | `ads/AdsConsent.kt` | `Ads/AdsConsent.swift` |
| Banner | `ads/AdBanner.kt`, placed in `ui/WatchGuruApp.kt` | `Ads/AdBanner.swift`, `.adBanner()` on each tab in `RootView.swift` |
| Privacy options row | `ui/profile/` | `Features/Profile/SettingsView.swift` |
| Ids | `android/app/build.gradle.kts` | `ios/project.yml` (`ADMOB_APP_ID`, `ADMOB_BANNER_ID` per configuration) |

Android uses Google's **Next-Gen** Mobile Ads SDK
(`com.google.android.libraries.ads.mobile.sdk:ads-mobile-sdk`), which Google
made the preferred Android SDK in July 2026; `play-services-ads` is in
maintenance (deprecated June 2027, sunset June 2028). iOS uses the Swift
packages `GoogleMobileAds` and `UserMessagingPlatform`.

Order on both: consent update → consent form if required → (iOS) tracking
prompt if not determined → `MobileAds` start → banner. On iOS a build without
the prompt's text stops after the form. A returning user whose
stored consent already allows ads gets the SDK started straight away, while
this launch's consent update runs. Any failure ends in "no ads this launch".

## Ids

**Debug builds always use Google's test ids**, whatever else is set: tapping
real ads on your own phone gets an AdMob account suspended for invalid traffic.
Test ads are labelled "Test Ad". Debug builds also ask for consent as if in
the EEA, so the form can be seen from anywhere (emulators and simulators are
test devices by default; a physical phone needs its hashed id, which the SDK
logs, added in `AdsConsent`).

**Release builds use the real ids** (AdMob account `pub-1722344576753068`,
the same as Schüssele's):

| | App id | Banner unit id |
|---|---|---|
| Android | `ca-app-pub-1722344576753068~3209395800` | `ca-app-pub-1722344576753068/8984466660` |
| iOS | `ca-app-pub-1722344576753068~1896314139` | `ca-app-pub-1722344576753068/2722310649` |

They live in:

- Android, `android/app/build.gradle.kts`: `admobAppId` and `admobBannerId`.
  The release workflow warns if they are ever set back to the test ids.
- iOS, `ios/project.yml`, target `WatchGuru`, `settings.configs.Release`:
  `ADMOB_APP_ID` and `ADMOB_BANNER_ID`. iOS has no release workflow yet, so
  nothing checks this one automatically.

The ids are not secrets: both are inside every installed app.

## Setting up AdMob (by hand, once)

Use the same AdMob account as Schüssele (publisher `pub-1722344576753068`), so
the existing `https://huelin.dev/app-ads.txt` already covers Watch Guru.

1. **Apps → Add app**, Android, "listed on a supported app store?" **No** (it is
   not published yet), name **Watch Guru**. Note the **app id**
   (`ca-app-pub-…~…`).
2. In that app, **Ad units → Add ad unit → Banner**, name
   `Watch Guru banner (Android)`, defaults otherwise. Note the **ad unit id**
   (`ca-app-pub-…/…`).
3. Repeat 1 and 2 for **iOS**.
4. **Privacy & messaging → European regulations (GDPR)**: create a message (or
   add the two Watch Guru apps to an existing one), privacy policy
   `https://watchguru.moonwiselabs.com/privacy` (#99), languages English and German, and **publish** it.
   Without a published message UMP answers "no form(s) configured" and the app
   shows no ads at all in consent regions.
5. **Privacy & messaging → US state regulations**: recommended. Under
   California's and similar laws, ad data used for cross-app advertising
   counts as "sharing", and this message gives those users an opt-out; the
   Settings row then appears for them too.
6. **Privacy & messaging → IDFA explainer** (iOS app): **not while ads are off
   on iOS**. Google's form would then lead to Apple's prompt in a build that has
   no text for it. Once ads go on, create and publish one.
   Optional, but it shows Google's explanation before Apple's prompt, which
   raises the opt-in rate; without it the app asks with Apple's prompt alone.
7. Put the four ids into the files above (done, 3 December 2026).
8. After each store release: **Apps → the app → App settings → Add app store
   details**, so AdMob links the listing and checks `app-ads.txt`. The store
   listing's developer website must be on `huelin.dev` for that check.

## Store forms

- **Before the switch goes on for Android alone**: say in the Play description
  that the app shows a small banner (the last point, five languages).
- **Play Console**: App content → **Ads: Yes**; **Advertising ID: Yes**
  (advertising, analytics, fraud prevention); Data safety per
  [STORE-LISTING.md](STORE-LISTING.md#data-safety--answers-for-the-form).
- **App Store Connect**: App Privacy per
  [APP-STORE-LISTING.md](APP-STORE-LISTING.md#app-privacy--answers-for-the-form)
  (while ads are off on iOS: tracking no, and age rating **Advertising: No**).

## Testing

| What | How |
|---|---|
| Banner and consent form | Any debug build on an emulator or simulator: the EEA form appears after sign-in. The tracking prompt (iOS) and a "Test Ad" banner follow only when the backend the build talks to has `WATCH_GURU_ADS_ENABLED=true` (#214), on iOS also the tracking text in the build ([above](#before-ads-go-on-for-iphone)); Settings → Diagnostics shows "Ads switched on" |
| Again from scratch | Uninstall, or reset the consent: Android clears it with the app's data; iOS by deleting the app |
| No form, no ads, on one network | A DNS ad blocker (Pi-hole, AdGuard) also blocks Google's consent server. Try another network |
