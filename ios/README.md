# Watch Guru for iOS

SwiftUI, iOS 17+, `@Observable`, structured concurrency with typed throws.
Talks to the Watch Guru API through the generated client in `WatchGuruAPI/`.

## Building

The Xcode project is generated rather than committed — a `.pbxproj` is a large
machine-managed file that merges badly and cannot be reviewed. `project.yml`
holds the same information in a form a human can read in a pull request.

```bash
brew install xcodegen
cd ios
xcodegen generate
open WatchGuru.xcodeproj
```

Requires macOS and Xcode 16+ (Swift 6). The debug build points at
`http://localhost:8080`, which is where the simulator reaches a backend started
with `cd backend && ./mvnw spring-boot:run`. A physical device will not resolve
`localhost` — that is the usual first surprise; point it at your machine's LAN
address.

## Run dev or a pull request on your Mac

```bash
tools/preview-ios.sh            # the latest dev, no TestFlight wait
tools/preview-ios.sh 181        # pull request #181
tools/preview-ios.sh feature/x  # a branch
tools/preview-ios.sh .          # whatever is checked out here
tools/preview-ios.sh --ipad     # dev on an iPad simulator
```

It checks the PR or branch out into its own worktree under
`~/Library/Caches/watch-guru-preview` (your checkout is never touched),
generates the project, builds the Release configuration for the newest iPhone
simulator and launches it. Release, like TestFlight, so it talks to the live
backend and you sign in with your real account, so an unmerged change can
change your real data. A change that also needs a backend change works fully
only after a backend deploy. `--local` builds Debug against
`http://localhost:8080` instead, `--fresh` starts signed out with no data. The
first build takes a few minutes, later ones reuse the cache. Needs Xcode and
`brew install xcodegen` (optionally `xcbeautify`). Write a PR as a bare
number: an unquoted `#181` is a shell comment.

**Signing in in the simulator.** Sign in with Apple does not work there: the
sheet opens and takes your password, then Apple's server refuses the simulator
and the app gets `AuthorizationError` 1000 (#206). Debug simulator builds add
**Sign in as test user**, which works against a local backend that trusts a
mock sign-in server and nothing else:

```bash
tools/dev-backend.sh              # mock issuer on :8081, backend on :8080 (needs Docker)
tools/preview-ios.sh --local .    # in another terminal
```

Test users are separate accounts on your local database; no real account can
be reached this way, and neither Release nor a device build contains the
button. Real Sign in with Apple is tested on a phone (TestFlight).

## What has actually been verified

| | State |
|---|---|
| The app | **Builds.** `xcodebuild build` passes in CI — every source compiles, links, and packages into `WatchGuru.app`. |
| `WatchGuru/Tests/` | **Pass.** `xcodebuild test` runs them on a simulator. |
| `project.yml` | **Valid.** XcodeGen generates the project, and the generated Info.plist and entitlements are consumed by the build. |

That is a real green build, and it is not the same as a working app.

**Nobody has run it.** No screen has been looked at. Compiling proves the code
is well-formed; it says nothing about whether a list lays out, whether
navigation lands where it should, or how the offline queue behaves across a
real network transition.

**Sign in with Apple has never executed.** It needs an Apple Developer account
and a device, so the one path that gates every other screen is unproven beyond
compiling.

The first six builds found real defects that reading had missed: a generated
enum named `Status_listWatchlist` rather than `StatusListWatchlist`, an
initialiser whose argument order Swift enforces, `Session` not being
`@MainActor` under strict concurrency, a `Codable` envelope split across
`Encodable`/`Decodable` halves, a non-`Sendable` result crossing an actor
boundary, five closures whose thrown type could not be narrowed, `Tab` being
iOS 18 in an iOS 17 app, a missing `Info.plist`, an inert App Transport
Security key, and a pure function pinned to the main actor.

## Layout

```
WatchGuru/Resources/
├── Assets.xcassets/   App icon and accent colour
├── Localizable.xcstrings   String Catalog: all user-facing copy, every language
└── InfoPlist.xcstrings     The Info.plist prompts, every language
WatchGuru/Sources/
├── Data/         API client wrapper, Keychain token store, failure mapping
├── Design/       Status styles, poster placeholder, shared state views
├── Navigation/   The tab shell
└── Features/
    ├── Search/    Debounced search, swipe to add
    ├── Library/   Status-filtered library, optimistic removal
    ├── Detail/    Title detail and episode progress
    ├── Home/      Up Next — placeholder, see below
    └── Profile/   Profile
```

Each feature is a `@MainActor @Observable` model plus a view. The model holds
the state and does the awaiting; the view renders it. `WatchGuruClient` is an
`actor` because the bearer token is mutable shared state that changes while
requests may be in flight.

## Deliberately not like the Android app

Both apps implement `docs/DESIGN.md`, which shares *meaning* and not pixels.
Where they differ, they differ on purpose:

- `NavigationStack` per tab, so each tab keeps its own back stack.
- Swipe actions for add and remove. Search rows also carry a visible add
  button, because a swipe nothing on screen reveals was the only way to add a
  title; removal asks first, with a `confirmationDialog`.
- `ContentUnavailableView` for empty and error states, so they inherit the
  system's layout and Dynamic Type behaviour.
- Semantic system colours, so dark mode and increased contrast come free,
  plus three brand roles in the asset catalog (accent, screen, card). Lists of
  titles are cards on the tinted screen: see `Design/Surfaces.swift` and the
  Colour and Surfaces sections of `docs/DESIGN.md`.

## Sign-in

Sign in with Apple, via `AuthenticationServices`. There is no registration
step: the backend provisions an account from the first valid identity token,
so the screen has one button.

To run it you need:

1. An Apple Developer account, with the **Sign in with Apple** capability
   enabled on the App ID. `project.yml` declares the entitlement; the
   capability has to exist on the developer portal side too.
2. The app's bundle id in the backend's `WATCH_GURU_AUTH_AUDIENCES` — that is
   what Apple puts in the token's `aud` — and `https://appleid.apple.com` in
   `WATCH_GURU_AUTH_ISSUERS`. The backend refuses to start with either unset,
   by design; see `docs/AUTHENTICATION.md`.

Two Apple-specific details the code depends on:

- The user's **name is returned only once**, in the first authorisation
  response, and never again in any token or later sign-in. `SignInModel` sends
  it to `PATCH /me` at that moment because there is no second chance.
- `email_verified` arrives as the **string** `"true"`, not a boolean.
  `CurrentUserService` on the backend accepts both.

Sign in with Google is not implemented on iOS; Android has it. Adding it means
`ASWebAuthenticationSession` or Google's SDK, and it is deliberately left until
Apple's flow has actually been run once.

### Known limitation

The identity token is used directly as the bearer token and expires in about an
hour. There is no refresh, so a long-lived session eventually returns 401s;
recovering means signing out and back in. The same limitation applies on
Android, and the fix belongs on the backend rather than in each app: #26.

## Working without a signal (#14)

Mirrors the Android design exactly, including the rules that matter: reads fall
back to a snapshot only when the failure was `offline`; writes fall back to a
persisted queue and report success, because queued *is* success; replay is
strictly in order and stops at the first offline failure; a 4xx is dropped as
permanent and a 5xx kept as transient; a later change to the same target
replaces the earlier one; and the watched-at timestamp travels with the
mutation so a replay does not file last night's viewing as this morning's.

Storage is JSON files rather than SwiftData or Core Data. Nothing here queries,
so a model container would buy schema migrations for no benefit. `OfflineStore`
is the seam to swap if that ever changes. Snapshots live in Caches, where the
system may reclaim them; the pending queue does not, because losing it loses
work the user believes is saved.

Those rules are **tested on Android and not here**, for the usual reason. The
Swift is a transliteration of logic that passes, which is evidence about the
design and none at all about this code.

## Not built yet

- **Stats (#17), notifications (#19), widgets (#20).**

## Copy and localisation

Every user-facing string lives in
`WatchGuru/Resources/Localizable.xcstrings`, a String Catalog keyed by its
English text, with every language and plural form in the one file (#270).
SwiftUI localises a literal passed to `Text`, `Button`, `Label` and friends by
treating the literal itself as the key, so extracting the copy changed no call
site and cannot change what renders -- a key with no entry falls back to the
literal.

That fallback is also why the catalogue rots quietly: a new string that never
reaches the file is simply untranslatable, and no build says so. A check runs
locally and in CI before the build:

```bash
python3 tools/check-ios-strings.py
```

It fails when a literal on a screen has no entry, and when the catalogue has
the same key twice. Xcode also adds new literals to the catalogue as it builds
(`SWIFT_EMIT_LOC_STRINGS`), with no translation yet, which the shared
Translations check then reports. Adding a language: docs/LOCALISATION.md.

A sentence a model produces cannot be a literal in a view, so it asks for its
key explicitly with `String(localized:)` -- which the check reads too.

## The home-screen widget

`WatchGuruWidgets` is a WidgetKit extension: a **separate process**, which is the
fact every decision about it follows from.

It cannot see the app's memory, its container or its Keychain items, so three
things are shared deliberately and nothing else is:

| Shared | How | Why |
|---|---|---|
| The feed it draws | App Group `group.dev.huelin.watchguru` | The app writes it on every Up Next fetch |
| The session | Keychain group `$(AppIdentifierPrefix)dev.huelin.watchguru` | So one POST can be authenticated |
| The pending queue | The same App Group | So a mark the widget could not send is not lost |

Both targets' entitlements (the `entitlements:` blocks in `project.yml`, from which XcodeGen writes the files) must agree. A mismatch is **not a build error**: the
container lookup returns nil, the Keychain query finds nothing, and the widget is
simply empty — which reads as a WidgetKit problem and is not one.

The extension deliberately does **not** depend on `WatchGuruAPI`. A widget has a
hard memory budget and is killed rather than warned; linking the generated client
to read six fields is how widgets become blank rectangles. It compiles the few app
files it genuinely needs, listed one by one in `project.yml` so that list stays a
decision rather than an accident.

### Its copy is a second catalogue

`WatchGuruWidgets/Resources/Localizable.xcstrings`, not the app's. A
literal is looked up in the bundle it was compiled into, and an extension is its
own bundle — pointing it at the app's catalogue is not possible.
`tools/check-ios-strings.py` checks both, and reports which bundle a missing key
belongs to.

## Calls to the generated models

Swift requires named arguments in the order the initialiser declares them, and
the generator declares model fields **alphabetically**. So an argument list
that reads naturally is a compile error, one that reads like a filing cabinet
is correct, and nothing but a Swift toolchain will say which you have written.
That is a macOS-only answer, which makes CI the first thing to see the mistake.

```bash
python3 tools/check-generated-call-sites.py
```

It reads each generated model's `public init(...)` and every call to it in
`WatchGuru/Sources`, and fails on an argument the initialiser has no parameter
for, or arguments given out of declaration order. Kotlin needs no equivalent:
named arguments there may appear in any order.

## The app icon

The icon is cut from the artwork in `docs/brand/` rather than drawn by hand,
and shares that source with the Android launcher icon:

```bash
python3 tools/make-app-icon.py            # rewrite both platforms' icons
python3 tools/make-app-icon.py --check    # fail if either has drifted
```

It writes `WatchGuru/Resources/Assets.xcassets/AppIcon.appiconset/icon-1024.png`.
An asset catalogue takes a PNG and nothing else, so the committed image is a
build product; the artwork and that script are the source, and they are the
things to change. The script's own docstring covers why the PNG is not a crop
of the artwork: the two rules an iOS icon must follow are that it is fully
opaque (no alpha channel at all) and that its own corners are square, because
the system applies its superellipse mask and an icon that rounds itself is
visibly cropped twice.

The accent colour beside it is the brand violet, which every
`Color.accentColor` in the app was already asking for and not getting --
without the asset those call sites fell back to the system blue. It is the
wordmark's violet at tone 40 for light and tone 80 for dark, the same two
tones Android's `primary` takes, so the two apps accent the same thing in the
same colour without sharing a value.

## Regenerating the API client

`WatchGuruAPI/Sources` is generated. Do not edit it:

```bash
./tools/generate-clients.sh    # from the repository root
```
