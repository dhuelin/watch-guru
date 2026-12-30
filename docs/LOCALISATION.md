# Localisation

Watch Guru ships in **English, German, Spanish, French and Brazilian
Portuguese** (Spanish, French and Portuguese since #253). It follows the shared
translation policy in
[dhuelin/app-ci POLICIES.md §7](https://github.com/dhuelin/app-ci/blob/main/POLICIES.md#7-translations);
this is the shape of that here, and the decisions inside it that are not
obvious. `l10n.json` lists the languages and catalogues.

## Where the copy lives

| Bundle | Base | Translations |
|---|---|---|
| Android app | `android/app/src/main/res/values/strings.xml` | `values-de`, `values-es`, `values-fr`, `values-pt` |
| iOS app | `ios/WatchGuru/Resources/Localizable.xcstrings` (and `InfoPlist.xcstrings`) | every language in the same String Catalog |
| iOS widget | `ios/WatchGuruWidgets/Resources/Localizable.xcstrings` | the same |
| Server | `backend/src/main/resources/words/words.properties` | `words_de`, `words_es`, `words_fr`, `words_pt` (see "What the server says itself") |

The apps have three catalogues, not two, and the third is not an oversight: a widget
extension is its own bundle, a literal is looked up in the bundle it was
compiled into, and so the widget cannot read the app's catalogue. Translating
it is a separate job every time.

## The checkers

Nothing in either build complains about a missing translation — both platforms
fall back to the base language, silently. On iOS it is worse than silent,
because the key *is* the English sentence: change one character of the key and
the result is indistinguishable from never having translated it.

So scripts stand in for the compiler neither platform provides:

- **`tools/check-ios-strings.py`** — every localisable literal in the Swift
  sources has a catalogue entry, for both iOS bundles. Catches copy added to a
  screen and never added to the catalogue, which is how a string stops being
  translatable with nothing to say so.
- **`tools/check-copy-parity.py`** — the two apps use the same words: same
  English, same translations, and no message worded twice (#459). Run by both
  apps' workflows.
- **`tools/check-french.py`** — French says *vous* and uses its no-break
  spaces, on both platforms.
- **The shared Translations check** (`.github/workflows/translations.yml`,
  dhuelin/app-ci's `check-translations.py`, driven by `l10n.json`) — every base
  key has a non-empty translation, no translation exists for a key that does
  not, every plural has **every CLDR category its language needs** (French,
  Spanish and Portuguese have `many`, for a million and more: "1 000 000
  d'épisodes"; in French and Portuguese `one` also covers 0, so it must keep
  the number),
  `locales_config.xml` lists exactly the shipped languages, and **format
  specifiers match** as (argument, type) pairs. The last is the one that
  crashes rather than merely reading badly: a format with more specifiers than
  arguments reads past the end of the argument list.
- **`tools/check-content-language.py`** — each Android language folder's
  `content_language` is its own code (see "Adding a language").

They run in CI before anything is compiled, because they take under a second
and a full build takes minutes. Locally:
`python3 ../app-ci/tools/check-translations.py` (a checkout of dhuelin/app-ci
next to this one).

Specifiers may be *reordered* — that is what `%1$s` is for, and some languages
need it — but not lost or gained. German happens to want English's order in
every interpolated string here; values with more than one specifier are
numbered anyway (`%1$lld`, `%2$lld`) so a translator can reorder them.

## Decisions worth knowing about

**"Benachrichtigungen", not "Mitteilungen".** Apple's German house term for
notifications is *Mitteilungen*; Android's is *Benachrichtigungen*. This
project's rule is that the copy does not vary by platform — a status called one
thing on one phone and another on the other is the same product contradicting
itself — so one word had to win, and it is the one a reader understands on
either platform. The cost is that the iOS app does not match Apple's own
Settings app. That is the right trade here and would be the wrong one in an
iOS-only product.

**"du", not "Sie".** The English copy is plain and speaks directly — "Know what
you've watched and where you left off". *Sie* turns those same sentences into a
bank's. German software is split on this and both are defensible; this is a
personal media tracker, so *du*.

**Standard German orthography, including ß.** The locale is `de`, not `de-CH`.
If a Swiss variant is ever wanted it is `values-de-rCH` and `de-CH.lproj`, and
the only systematic change is ß to ss.

**Brand names are entries, not omissions.** "Watch Guru", "Trakt", "TMDB",
"IMDb" appear in the German catalogues with their values unchanged. Leaving
them out would work — the fallback would supply them — but then the checker
would need an exemption list, and an exemption list is where a genuinely
missing translation hides.

**The TMDB and JustWatch attributions are translated.** They are notices aimed
at the reader, and a German reader should be able to read them. Worth
confirming against TMDB's current attribution terms before a public release, in
case they require the English wording verbatim.

## One word in English, two in German

`"Series"` was used for two different things, and English hid it:

- the history filter's category, beside "Everything" and "Films" — *Serien*
- a single search result's type, beside "Film" — *Serie*

One key cannot be both. The fix was to give the second one its own English
wording, **"TV series"**, which reads at least as well in context, matches the
API's own `TV_SERIES`, and cannot collide. The alternative — a second strings
table, which is Apple's mechanism for exactly this — would have been two more
files for two words.

The same again with **"Following"**: the heading of a list of people
(*Abonnements*) and the state on the follow button (*Suivi(e)*). The state has
the key `"Following (state)"` on iOS, whose English value is "Following", and
`social_following_state` on Android.

Finding that was the direct result of translating. It is the usual way these
come to light: English collapses a distinction, and the first other language
pulls it apart.

## The bug that was most of the app: copy a model produces

`Text("Save")` localises. `Text(someString)` does not. The two are
indistinguishable in review, and that one asymmetry accounted for **46
unlocalised strings** — the five watch statuses (twice over), all five
where-to-watch labels, the three failure messages every error screen shows,
the stats periods, the media-server explainers, the season headers, the
film-logged confirmations and the accessibility summaries.

None of them were in this file. They could not have been: the first version of
`check-ios-strings.py` looked for literals *already in a localising position*
and asked whether each had an entry. It had no way to notice copy that was
never in such a position to begin with. So the catalogue looked complete at 139
keys while roughly a quarter of the app's copy was not in it.

It is now 176 keys, and the check has a second half that finds this class:
inside any `var x: String` or `-> String` body, a literal that looks like copy
and is not wrapped in `String(localized:)` fails the build. Three refinements
were needed before it could be trusted, each found by running it:

- **Interpolations are not copy.** `"\(code) · \(name)"` is two runtime values
  and a separator. The rule is that only what sits *outside* the interpolations
  can be copy, so a literal with no letters left after stripping them is
  skipped — otherwise the fix would be to invent a key whose every part is an
  argument.
- **Comments had to be stripped.** This project's comments quote the copy they
  are about, and a comment explaining why "TV series" is not "Series" was
  reported twice. They are blanked to spaces rather than deleted, so the line
  numbers still point at real source.
- **The wrapped form can span lines.** A long key forces `String(` and
  `localized:` onto separate lines, and the first pattern only matched them
  adjacent — so it kept reporting a string that was already fixed.

Two notes on what the fix had to change beyond wrapping:

**Sentences split across two literals were joined into one key.** Several were
`"first half " + "second half"` purely to fit the line length. A translator
cannot reorder half a sentence, so each is now a single key even though the
line is now long.

**One string is not in the apps' catalogues.** `ConnectionActivity.describe`
returns the server's own `errorMessage` verbatim where there is one, because a
message like "search for the title and mark only what you watched" is the only
part that tells the user what to do. The server writes it in the language the
app asks in (see "What the server says itself").

## Two more bugs German exposed

Both pre-dated the translation and were fixed with it. Both were a label that
reached the UI as a `String` **variable** rather than a literal, which means
neither platform localises it:

- **The search result's type badge**, on *both* platforms, hardcoded "Film" and
  "Series". It would have stayed English in every language.
- **The iOS history filter**'s three labels were literals returned from
  `HistoryType.label`. Android localised these from the start, so this was also
  the two apps quietly disagreeing.

`Text("Save")` localises. `Text(someString)` does not, and looks identical in
review. On iOS the fix is `String(localized:)` — Foundation's own, not a
project helper — and on Android `stringResource`, hoisted out of `buildString`
because it is a composable and that lambda is not.

## The third pass: any literal that looks like copy

Two December 2026 findings showed the first two passes were still not enough.
A German build had about 65 iOS strings and 15 Android strings in English,
and every checker passed. The copy reached the screen through routes neither
pass looks at:

- **A ternary or a `+` inside `Text(...)`.** `Text(a ? "x" : "y")` and
  `Text("half " + "half")` are String expressions, and `Text(String)` shows a
  String verbatim. The fix is `a ? Text("x") : Text("y")`, and one literal per
  sentence.
- **A String parameter of the project's own views.** `SectionHeading("By
  month")`, `StatTile(label: "Day streak")` and `Breakdown(heading:)` took
  `String`, so the whole Statistics screen's headings were English.
- **A model's message.** `failureMessage = "..."` and `.failed("...")` in
  sign-in, Trakt and notification settings on iOS; `_error.value = "..."`,
  `AuthState.Failed("...")` and `ConnectionActivity` on Android.
- **`.alert`, `.confirmationDialog`, `LabeledContent`, `Link`, `TextField` and
  Charts' `.value` titles**, which take a `LocalizedStringKey` but were not in
  the first pass's list of positions.

`check-ios-strings.py` now has a third pass that is deliberately blunt: any
literal outside a comment that looks like copy must be a catalogue key.
Interpolations are compared as placeholders, so `"Next: \(code)"` matches the
key `"Next: %@"` whatever type `code` has. Being a key is necessary but not
sufficient (a key passed as a `String` is still shown verbatim), so the call
site still needs a look; but a literal that is not a key is untranslatable for
certain. A literal that is not copy, such as a header name or an asset name,
is marked `// not copy` on its line.

On Android the rule is the one Plex's screen already followed: a view model
holds a `@StringRes Int`, not a `String`, and the screen calls
`stringResource`. Logic that runs on a plain JVM (`ConnectionActivity`)
answers with a `Sentence` (a resource id with its arguments, a plural, or the
server's own words verbatim), and the screen resolves it with `.words()`.

## Choosing the app's language

Both apps follow the system's **per-app language** rather than offering a
picker of their own, which is what Instagram and Spotify do on both
platforms: one answer shared with the system, not two that can disagree.

- **iOS** lists the app's languages under Settings, Watch Guru, Language,
  but only when the phone has more than one preferred language set (General,
  Language & Region); the row's footer says so. Profile, Preferences has an
  **App language** row naming the current one in itself ("Deutsch") and
  opening that page. It replaced a row that showed the account's stored
  language, which the screens do not use and which said "English (United
  States)" on a German phone.
- **Android 13 and up** lists the languages in `locales_config.xml` under
  Settings, Apps, Watch Guru, Language. Profile has the same **App language**
  row, opening `ACTION_APP_LOCALE_SETTINGS`. Below 13 there is no such
  setting, the phone's language decides, and the row is not shown.

## Pseudo-localisation

Debug builds on Android enable the platform's pseudolocales. With Developer
options on, add **English (XA)** to see every string accented and about a
third longer (which shows truncation, and any text not coming from a
resource), or **Arabic (XB)** to see the layout mirrored right to left. On iOS
the same check is Xcode's scheme option Run, Options, App Language, *Double-Length
Pseudolanguage* (or *Right-to-Left Pseudolanguage*); it is not set in the
shared scheme because it would apply to every debug run.

## Spanish, French and Portuguese

The terms for each state are in the table in [DESIGN.md](DESIGN.md#copy); a
new string uses them, never a synonym.

- **Address.** Spanish *tú*, Portuguese *você* (both informal, like German
  *du*). French uses *vous*: the informal *tu* reads as a children's app in
  French software.
- **Portuguese is Brazilian.** iOS calls the folder `pt-BR`; Android's
  `values-pt` serves every Portuguese locale, so a Portuguese phone gets the
  Brazilian copy rather than English. The backend asks TMDB for `pt-BR` when
  an app sends `pt` (`TmdbMetadataProvider.language`), because a bare `pt`
  returns whichever Portuguese translation TMDB finds first.
- **French punctuation.** A narrow no-break space goes before `?`, `!` and
  `;`, a no-break space before `:` and inside « », so a line never starts with
  the mark. `tools/check-french.py` fails on a plain space there, and on *tu*.
- **Names inside a sentence.** A tab, list or button named in running text is
  quoted the way the language does it: « À suivre », «A continuación»,
  “A seguir”. Spanish writes the list as a name: *Pendientes*. The names of
  the Watchlist and the Library in Spanish and Portuguese go without quotes
  (*Adicionar a Quero ver*).
- **Spanish is Spain's** (*Ajustes*, *vosotros* never comes up); Latin American
  phones get the same copy.
- **Settings in Portuguese** is *Ajustes* on both platforms, although Android
  itself says *Configurações*: one word per state. Android's own settings are
  named the way the phone names them.
- **Moods describe the title, not the viewer** (*Captivant*, *Adictivo*,
  *Viciante*), so they need no gender.
- **Watchlist in French** is *À voir*, quoted as « À voir » inside a sentence
  ("Ajouter aux « À voir »"). *En cours* is the Watching status, so a sync run
  in progress is *En cours d'exécution*.

## Adding a language

1. Copy `values/strings.xml` to `values-<code>/strings.xml` and translate the
   values, leaving every `name` alone.
2. Add the language to the three String Catalogs (in Xcode: the catalogue's
   "+" button, or a `localizations.<code>` entry for every key) and translate
   every entry and plural form, leaving every key byte-identical.
3. Add the language to `l10n.json` (`languages` and each catalogue's
   `translations`), and to `res/xml/locales_config.xml` so Android offers it
   in the per-app language picker.
4. Set `content_language` in the new `values-<code>/strings.xml` to the
   language's own code. It is the one value there that is not a translation:
   it is what the app asks the backend to translate the catalogue into.
   `tools/check-content-language.py` fails if it is missing or wrong.
5. Add the code to `watch-guru.catalog.content-languages` on the backend
   (`WATCH_GURU_CONTENT_LANGUAGES`, comma-separated), or the server answers
   that language with English.
6. Translate the server's own sentences: copy
   `backend/src/main/resources/words/words.properties` to
   `words_<code>.properties` and add the code to `Words.LANGUAGES` (and to
   `Words.ONE_FROM_ZERO` if none takes the singular there). `WordsTest` fails
   while a sentence or one of its values is missing. A language that needs
   more forms than `one` and `other` needs a rule in `Words` first.
7. Run the shared check (see "The checkers"); the Translations workflow runs
   it on the pull request.
8. Run `xcodegen generate` in `ios/` and commit the regenerated project, so
   `knownRegions` lists the new language.

Plural classes are the one thing that is not mechanical. German uses the same
`one`/`other` pair as English; French, Italian, Spanish and Portuguese add
`many` (counts of a million and more take "de": "1 000 000 de episodios"), and
in French and Portuguese `one` also covers 0. Polish, Russian and Czech need
`few` and `many` too. On Android the shared check names every missing
category. On iOS a counted string is one key in `Localizable.xcstrings` with
plural variations (#270, before that a `.stringsdict`, #244): whole-sentence
forms when the count is its only argument, a substitution (`%#@count@`) when
there are others; code never picks a "1 …" string itself. The shared check
reads the catalogues and names every missing category there too.

## Formatted by the platform

Dates, times and numbers are formatted from the device locale by the platform.

That is now true. It was not: four Android screens used
`DateTimeFormatter.ofPattern("d MMM yyyy")`, which takes its month *name* from
the locale but keeps English field order and punctuation — so a German device
read "12 Okt. 2026" where German writes "12. Okt. 2026". They now use
`ofLocalizedDate(FormatStyle.MEDIUM)`, which asks the locale for the whole
arrangement. iOS had always used `.formatted(date: .abbreviated)` and was
correct, so this was also the two apps rendering the same date differently.

## What the server says itself

Most text on the screen is the apps' own: the server sends a status, the app
has the sentence. What an import found in a file is different. Only the
server knows it, there are more than a hundred such sentences, and a new one
should not need a new release of both apps. So the server writes them in the
app's language (#424): the notes and problems of a preview, why a row found no
title, and the name of a list the file does not name. What a sync says on a
connection is written the same way, with one step more (see below).

- The language is the request's `Accept-Language`, as for the catalogue (see
  below). `ImportController` sets it once around the work with `Words.in`, and
  the code that has something to say calls `Words.say("import.…", values)`.
- The sentences are in `backend/src/main/resources/words/`: `words.properties`
  is English, `words_de.properties` and the others hold the same keys. **A new
  sentence goes into every file**; `WordsTest` compares keys and values. The
  shared translations check does not read these files.
- A sentence that counts something has two keys, `….one` and `….other`; the
  first number given picks between them, by the language's own rule (in French
  and Portuguese none is `one`). Never "(s)". There is no form for a million
  and more: a sentence whose number is always that large (`import.limit.*`)
  has the "de" of Spanish, French and Portuguese in its text.
- Whole numbers are grouped the way the language does it. A line number or an
  id is given as text, so that it is not.
- Without a request, for English and for a language without a file, the
  sentence is English.

Two things follow from writing it on the server. A list's default name is
stored in the language it was imported in and stays that way, like any name.
And the same list imported again in another language gets a second default
name, so it is another list.

What a sync says on a connection (`errorMessage`, `lastSyncError`) is written
by a job, long before anybody reads it and with no request to name a language
(#540). Work inside `Words.kept` therefore says a sentence as its key with its
values, in one text that can be joined and passed on like any other. The
entities store it beside the English sentence (`sync_run.error_note`,
`linked_streaming_account.last_sync_note`), and `ApiMapper` puts it into words
in the language of the app that asks. Two rules follow. A line of the log takes
such a text through `Words.inEnglish`. And the English column stays, since a
version from before the notes reads and writes only that one: a note counts
while it says the same as the sentence beside it.

## The catalogue's own text

**Titles, plot summaries, taglines, season and episode names and genres arrive
in the app's language** where TMDB has them in it, and in English where it
does not.

### How the language travels

Both apps send the standard `Accept-Language` header on every call, with the
language their *own* strings resolved to: Android reads it from a
`content_language` resource that each `values-*` folder sets to its own code,
iOS from `Bundle.preferredLocalizations`. It is deliberately not the device's
first preference. A French phone runs Watch Guru in English, since there is no
French, and French plot summaries inside English screens would be the same
mismatch the other way round.

The server reduces the header to its first language's primary subtag (`de-AT`
→ `de`) and accepts it only if it is in `watch-guru.catalog.content-languages`
(default `de`, the languages the apps ship). Anything else, English in any
spelling, a wildcard or a malformed header means the canonical text; none of
them fails a request. The list is closed on purpose: every language is a set
of rows per title and a round of provider calls, and a client rotating through
every language code must not be able to make the server translate the
catalogue into each. Search, trending and import still take an explicit
`language` parameter, and it wins over the header where it is given, within
the same list.

Keeping only the primary subtag is right for German. A language whose
regional variants TMDB translates separately (Brazilian and European
Portuguese, Simplified and Traditional Chinese) would need the region kept and
the tables keyed on it.

Every API response carries `Vary: Accept-Language`.

No endpoint changed shape, so neither API client had to be regenerated.

### How it is stored

The catalogue is shared: one row per title, season and episode for every user.
Those rows stay in the server's default language (`watch-guru.tmdb.default-language`,
`en-US`). This used to be less true than it looked: importing a title passed
the caller's language to TMDB, so the first German user to add a series would
have renamed it in German for everybody. Imports now always fetch the canonical
text.

Other languages live beside it, in `title_translation`, `season_translation`,
`episode_translation` and `genre_translation` (migration V12), filled in two
steps at the moments they are needed:

- **The title's own text** (name, tagline, overview, genres) when somebody
  opens the title, or adds it from search, in that language. One provider
  call.
- **Season and episode text** when somebody opens its episode list. One call
  per season, so a long series costs nothing until somebody looks at its
  episodes.

Lists then show whatever has been translated, read for the whole page in one
query per kind of row. A title imported from a file or Trakt and never opened
in German shows its English name in a German library until it is opened once;
an Up Next episode shows its English name until the series' episode list has
been opened in German.

Each step is refreshed after the catalogue's detail TTL, and whenever the
canonical row has been refreshed since — that is what picks up a new season's
episodes. A provider failure is recorded as nearly expired, so it is retried
about ten minutes later: not on every request, which would pay the provider's
timeouts again each time, and not a week later.

### Where English stays on purpose

Each field falls back on its own, so a German title with no German tagline
shows its German name over the English tagline. Two answers from TMDB are
treated as "no translation" even though they are not empty:

- **A name only in the original script.** TMDB answers an untranslated name
  with the original one. For a Spanish series that may be the name a German
  reader knows; for a Korean one it is Hangul, where the English name was at
  least legible. The original name is kept only when the title is in the
  requested language anyway.
- **Episode placeholders.** An episode nobody has named in German comes back as
  "Folge 4". It replaces the English name only when that is a placeholder too.
  Only TMDB's placeholder words count, so a real name such as "Teil 2" is kept.

Still English, and why:

- **Push notifications** name the series in English. They are sent by a
  scheduled job that has no request to read a language from. The profile's
  stored `language` is the place for it, but nothing keeps it in step with the
  phone yet, so nothing reads it.
- **Import previews** match and show the canonical names, because matching a
  file is done on them.
- **History search** matches the English and original names, not the
  translated ones, so searching German history for "Haus des Geldes" finds
  nothing while "Money Heist" and "La casa de papel" both work. Matching
  translations too is one more `EXISTS` on `title_translation` in
  `WatchEventRepository`'s search queries.
- **The widget** on iOS shows what the app last wrote to its feed, so it
  follows the app's language from the next refresh.
