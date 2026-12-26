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
| Tracking prompt | `NSUserTrackingUsageDescription` in `project.yml`, translated in `InfoPlist.xcstrings` | Shown once, after Google's consent form ([ADS.md](ADS.md)). Required because the App Privacy answers declare tracking. |
| Photos prompt | `NSPhotoLibraryAddUsageDescription` in `project.yml`, translated in `InfoPlist.xcstrings` | Shown the first time someone chooses Save Image in the share sheet of a share card (#420). Add-only: the app never reads the photo library, so App Privacy needs no "Photos" answer. Without the text iOS ends the app at that moment. |
| App icon | `ios/WatchGuru/Resources/Assets.xcassets/AppIcon.appiconset` | 1024×1024, no alpha. |

## Screenshots

In [`store/screenshots/`](store/screenshots/README.md). Upload the framed ones;
the raw ones are valid too.

| Slot | Files | Size |
|---|---|---|
| iPhone 6.9" display | `framed/iphone-6.9/*.png` (6) | 1320×2868 |
| iPad 13" display | `framed/ipad-13/*.png` (5) | 2064×2752 |

App Store Connect scales the 6.9" set down for every smaller iPhone and the
13" set for every smaller iPad, so these are the only two slots required.

The app runs on iPad too (`TARGETED_DEVICE_FAMILY = "1,2"`), with its own
layout at regular width: a sidebar, poster grids for Library and Search, and Up
Next beside the chosen series. App Store Connect requires an iPad 13" set for
that, and scales it down for smaller iPads.

## Listing — English

**Name** (30 max)

```
Watch Guru
```

**Subtitle** (30 max)

```
Track films and TV episodes
```

**Promotional text** (170 max, can change without a new build)

```
Always know which episode you are on. Mark films and episodes watched in one tap, see where to stream them, and keep your whole viewing history in one place.
```

**Keywords** (100 max, comma-separated, no spaces)

```
tv,tracker,episodes,series,movies,films,watchlist,shows,progress,binge,history,widget,streaming,log
```

Trakt, Plex, Jellyfin and Emby are deliberately absent: other products' names
in the keyword field are a common rejection under guideline 2.3.7, even for an
app that integrates with them. They are fine in the description.

**Description** (4000 max)

The Play description from [`STORE-LISTING.md`](STORE-LISTING.md), with one
change, because the rest describes the iOS app equally well: under **BUILT
PROPERLY**, replace the Material 3 line with
`• Built for iOS, with a home-screen widget and Sign in with Apple.`

## Listing — German

**Subtitle**

```
Filme und Serien im Blick
```

**Promotional text**

```
Immer wissen, bei welcher Folge du bist. Filme und Folgen mit einem Tippen markieren, sehen, wo sie laufen, und den ganzen Verlauf an einem Ort.
```

**Keywords**

```
serien,filme,tracker,folgen,merkliste,staffel,fortschritt,streaming,verlauf,widget,tv,kino
```

**Description:** the German Play description, with the Material 3 line replaced
by `• Für iOS gebaut, mit Widget und „Mit Apple anmelden“.`

## Listing — Spanish

App Store locale `es-ES`.

**Subtitle**

```
Sigue tus películas y series
```

**Promotional text**

```
Sabe siempre en qué episodio vas. Marca películas y episodios como vistos con un toque, mira dónde verlos y guarda todo tu historial en un solo lugar.
```

**Keywords**

```
seguimiento,capítulos,episodios,pendientes,temporadas,pelis,cine,tv,historial,widget,streaming
```

**Description:** the Spanish Play description, with the line starting `Material 3 en toda la app` replaced by `• Hecha para iOS, con widget en la pantalla de inicio e «Iniciar sesión con Apple».`

## Listing — French

App Store locale `fr-FR`.

**Subtitle**

```
Suivez vos films et séries
```

**Promotional text**

```
Sachez toujours à quel épisode vous en êtes. Marquez films et épisodes comme vus d'un geste, voyez où les regarder et gardez tout votre historique au même endroit.
```

**Keywords**

```
suivi,épisodes,saisons,tv,regarder,progression,streaming,historique,widget,cinéma,tracker,liste
```

**Description:** the French Play description, with the line starting `Material 3 partout` replaced by `• Conçue pour iOS, avec un widget sur l'écran d'accueil et « Se connecter avec Apple ».`

## Listing — Portuguese (Brazil)

App Store locale `pt-BR`.

**Subtitle**

```
Acompanhe filmes e séries
```

**Promotional text**

```
Saiba sempre em qual episódio você está. Marque filmes e episódios como assistidos com um toque, veja onde assistir e guarde todo o seu histórico em um só lugar.
```

**Keywords**

```
tracker,episódios,temporadas,assistir,progresso,streaming,histórico,widget,tv,cinema,lista
```

**Description:** the Portuguese (Brazil) Play description, with the line starting `Material 3 em todo o app` replaced by `• Feito para iOS, com widget na tela de início e “Iniciar sessão com a Apple”.`

## App information

| Field | Value |
|---|---|
| Bundle ID | `dev.huelin.watchguru` (widget: `dev.huelin.watchguru.widgets`) |
| SKU | `watchguru-ios` — any string; never shown |
| Primary category | Entertainment |
| Secondary category | Utilities |
| Content rights | Answer **yes**, the app shows third-party content (TMDB catalogue data and artwork), and that you have the rights to use it under TMDB's API terms. |
| Privacy policy URL | `https://watchguru.moonwiselabs.com/privacy` (#99; the old GitHub Pages URL forwards there) |
| Support URL | `https://huelin.dev` — must be a page that shows a way to get in touch; a bare `mailto:` is not accepted |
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
| Identifiers → Device ID | Yes | **Yes** | App Functionality (the push token, linked); Third-Party Advertising, Analytics (Google's ads SDK: the advertising identifier, only after "Allow" in the tracking prompt, and the vendor identifier; Google Analytics for Firebase: its app-instance id) |
| Location → Coarse Location | No | **Yes** | Third-Party Advertising, Analytics (Google's ads SDK and Google Analytics for Firebase, estimated from the IP address) |
| Usage Data → Product Interaction | No | **Yes** | Third-Party Advertising, Analytics (Google's ads SDK: app launches, taps on ads; Google Analytics for Firebase: screens opened and a few counted actions) |
| Usage Data → Advertising Data | No | **Yes** | Third-Party Advertising, Analytics (Google's ads SDK: which ads were seen) |
| Diagnostics → Crash Data | No | No | Third-Party Advertising, Analytics (Google's ads SDK); **App Functionality** (Firebase Crashlytics, #326: crash reports the user can turn off in Settings) |
| Diagnostics → Performance Data | No | No | Third-Party Advertising, Analytics (Google's ads SDK: load times, hang rate, energy use) |

The ad rows follow Google's disclosure for the Mobile Ads SDK
(<https://developers.google.com/admob/ios/privacy/data-disclosure>); compare it
again whenever the SDK is updated. Google Analytics for Firebase
([ANALYTICS.md](ANALYTICS.md)) adds no row: what it collects is already
declared for Analytics, and it is not linked to the account. It is not
tracking: the ads SDK links AdSupport, but with ad_storage denied Analytics
does not use the IDFA, and its vendor-id collection is switched off; Google's
disclosure is <https://support.google.com/analytics/answer/10285841>. "Used for tracking" is Yes because Google
may combine them with data from other companies' apps for advertising, which
is Apple's definition, and it is why the app shows the tracking prompt.
Device ID is one row in Apple's form: tick Linked and Tracking both, since the
push token is linked and the advertising identifier is used for tracking.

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

The resulting label: **Data Used to Track You**: Identifiers, Location, Usage
Data. **Data Linked to You**: Contact Info, User Content, Identifiers. **Data
Not Linked to You**: Diagnostics, Location, Usage Data.

## Age rating

Answer every content question **None**, except the ones about third-party
content the app displays: titles, synopses and posters from TMDB include
mature films. Answering "Infrequent/Mild" for mature or suggestive themes is
the honest answer; the resulting rating, checked on 2026-12-09, is below.
No web browsing, no gambling, no purchases. **Advertising: Yes** (the AdMob
banner); this is its own question in the current questionnaire.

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

> **Sign-in required.** Reviewers get past it with their own Apple ID: Sign in
> with Apple creates an account on first use, so no demo account is needed.
> Say so in the notes, or review stalls asking for credentials.

Notes for the reviewer:

```
Watch Guru tracks the films and TV episodes you watch. Sign in with Apple
creates an account on first use; any Apple ID works and no demo account is
needed. Search for any title, add it to your library, and mark episodes
watched to see Up Next. The app shows a Google AdMob banner above the tab bar,
after Google's consent form (EEA/UK/CH) and Apple's tracking prompt. In those
regions, ad choices can be changed in Profile > Ad privacy settings. Account deletion is in Profile > Delete account.
Connections to Plex, Jellyfin, Emby and Trakt are optional and need the
reviewer's own server or account; nothing else depends on them.

Friends (user profiles and following) is opt-in from the Friends tab, and
needs agreement to our community guidelines first:
https://watchguru.moonwiselabs.com/community-guidelines
Users can recommend a title to their own followers with a short note, and
write multiple-choice quizzes about a title that others in Friends take.
Watch Guru's own quizzes (Friends > Take a quiz) need no profile.
Names, handles, notes and quizzes are filtered when saved and cannot contain
links. Any profile can be reported or blocked from its menu (the ... button),
any recommendation reported or dismissed from its own menu, and any quiz
reported from its menu. Reports are reviewed within 24 hours;
offending profiles are hidden and repeat offenders removed. Contact:
support@moonwiselabs.com.
```

Contact: the account holder's name, phone and `support@moonwiselabs.com`.
