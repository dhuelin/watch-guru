# Design system

Two native codebases risk two failures, and they pull in opposite directions.
Left alone, the apps drift into different products. Forced together, they
converge on a lowest-common-denominator UI that looks foreign on both
platforms.

The target is neither. **What is shared is meaning, not pixels.** What a status
badge signifies, how a poster is proportioned, what density a library row uses,
what a button says — those are product decisions and they are identical. How
any of it is drawn is each platform's business.

## The rule that keeps this honest

> Share the semantics. Write the components twice.

There is deliberately **no** cross-platform component spec. The moment a
`WatchGuruButton` contract exists that both platforms must satisfy, both stop
being native — the shared abstraction becomes the lowest common denominator of
UIKit and Android, and neither gets its own affordances.

If you find yourself adding a row to this document that describes a *component*
rather than a *meaning*, it belongs in one of the two codebases instead.

---

## Watch status

Five states, from `WatchStatus`. These are the most-repeated visual element in
the product — they appear on every library row, every search result already in
the library, and every title detail screen.

| Status | Means | Colour role | Icon meaning |
|---|---|---|---|
| `WATCHLIST` | Intends to watch, not started | Neutral / muted | Bookmark |
| `WATCHING` | In progress | **Accent** — the one status that draws the eye | Play |
| `COMPLETED` | Finished everything aired; shown as **Watched** | Success | Check |
| `ON_HOLD` | Paused, intends to resume | Warning | Pause |
| `DROPPED` | Abandoned | Muted, de-emphasised | Stop / cross |

`WATCHING` is the only status with the accent colour. A library where five
statuses compete for attention tells the user nothing; the point of the screen
is *what am I in the middle of*.

**Watched is not the end of a running series (#401).** `COMPLETED` means
everything aired so far, so a weekly series somebody is caught up on is
Watched until its next episode airs. An episode airing does not change the
status: the series stays under Watched, and the episode that aired since it
was finished appears in Up Next, in the Library (tagged "New" in place of the
check, and never "1 left", which would contradict "Watched": #491; there the tag stays until the episode is
watched, in Up Next for a week) and in a
new-episode notification. Watching it leaves the series Watched if
that was all of it, and moves it to Watching if more is out. Only a series
with ticked episodes comes back this way; one added straight as Watched by a
taste swipe stays put. Specials (season 0) never count, for the status as for
progress.

**Never colour alone.** Every status carries an icon or text label too — for
colour-blind users, and because a coloured dot with no legend is a puzzle.

| Status | SF Symbol (iOS) | Material Symbol (Android) |
|---|---|---|
| `WATCHLIST` | `bookmark` | `bookmark` |
| `WATCHING` | `play.circle.fill` | `play_circle` |
| `COMPLETED` | `checkmark.circle.fill` | `check_circle` |
| `ON_HOLD` | `pause.circle` | `pause_circle` |
| `DROPPED` | `xmark.circle` | `cancel` |

**Actions** use the outlined form of their state's icon (the filled form says
the state is on), so "Mark watched" and a watched title share one shape. Each
action keeps its icon everywhere it appears: buttons, swipe actions, long-press
menus and the selection bar (#337).

| Action | SF Symbol (iOS) | Material icon (Android) |
|---|---|---|
| Mark watched | `checkmark.circle` | `Outlined.CheckCircle` |
| Mark all up to here | `checkmark.circle.badge.checkmark` | menu text only |
| Mark unwatched | `circle` | `Outlined.Circle` |
| Add to watchlist | `bookmark` | `Outlined.BookmarkAdd` (`BookmarkBorder` in the selection bar and taste setup) |
| Put on hold | `pause.circle` | `Outlined.PauseCircle` |
| Drop | `xmark.circle` | `Outlined.Cancel` |
| Not interested (taste setup) | `xmark` | `Outlined.Close` |
| Add to list | `text.badge.plus` | `AutoMirrored.Outlined.PlaylistAdd` |
| Recommend | `paperplane` | `AutoMirrored.Outlined.Send` |
| Share | `square.and.arrow.up` | `Outlined.Share` |
| Remove from library / Delete | `trash` | `Outlined.Delete` |
| Remove from list (the title stays in the library) | `minus.circle` | `Outlined.RemoveCircleOutline` |

A tick inside a list or a fixed round button (a ticked episode, a chosen
season, "In your library") is the plain `checkmark` / `Check`, not an action.

Known exceptions, left for now: the iOS selection bar uses the filled
`checkmark.circle.fill` / `bookmark.fill`, as Photos does for its bar, and
Search still adds with a plain `plus` (`Outlined.Add`), since there it adds to
the library before a status is chosen.

**Concepts** have one icon each, wherever they appear: tabs, empty states,
settings rows and section headers. A concept never borrows another's icon, so
the icon alone says which part of the app you are in (#337).

| Concept | SF Symbol (iOS) | Material icon (Android) |
|---|---|---|
| Home | `house` | `Outlined.Home` |
| Search | `magnifyingglass` | `Outlined.Search` |
| Library | `books.vertical` | `Outlined.VideoLibrary` |
| Friends | `person.2` | `Outlined.Groups` |
| Profile | `person` | `Outlined.Person` |
| Up next (what you are in the middle of; WATCHING's shape on purpose) | `play.circle` | `Outlined.PlayCircle` |
| Coming up, the next air date | `calendar.badge.clock` | `Outlined.Event` |
| Lists | `list.bullet.rectangle.portrait` | `AutoMirrored.Outlined.ListAlt` |
| Where to watch, My services | `play.tv` (`.fill` on a settings tile) | `Outlined.LiveTv` |
| Rating | `star` / `star.fill` | `Outlined.StarOutline` / `Filled.Star` |
| Like | `heart` / `heart.fill` | `Outlined.FavoriteBorder` / `Filled.Favorite` |
| Quiz | `questionmark.bubble` | `Outlined.Quiz` |
| Recommendations | `hand.thumbsup` | `Outlined.Recommend` |
| Statistics | `chart.bar` | `Outlined.BarChart` |
| Viewing history, recent searches | `clock.arrow.circlepath` | `Outlined.History` |
| Sync (Trakt) | `arrow.triangle.2.circlepath` | `Outlined.Sync` |
| Media server (Plex, Jellyfin, Emby) | `server.rack` | `Outlined.Dns` |
| Import | `square.and.arrow.down` | `Outlined.FileDownload` |
| Export | `square.and.arrow.up` | `Outlined.FileUpload` |
| App language | `character.bubble` | `Outlined.Translate` |
| Region | `globe.europe.africa` | `Outlined.Public` |
| Website | `safari` | `Outlined.OpenInBrowser` |
| Crash reports | `ladybug` | `Outlined.BugReport` |
| Diagnostics | `stethoscope` | `Outlined.MedicalServices` |
| Notifications (a series' bell: off / on) | `bell` / `bell.fill` (`bell.badge.fill` on a settings tile) | `Outlined.NotificationsNone` / `Filled.Notifications` (`Outlined.Notifications` in Settings) |
| Streak | `flame.fill` | `Filled.LocalFireDepartment` |
| View options (layout and order of the Library, one menu) | `ellipsis.circle` | `Outlined.MoreVert` |

Layout switches are not concepts: `list.bullet` / `AutoMirrored.Outlined.ViewList`
means "show as a list", never Lists (which Android names on a chip above the
titles, so that no two list glyphs stand side by side); `square.grid.2x2` / `Outlined.GridView` a
grid; `calendar` / `Outlined.CalendarMonth` a month or a span of dates, and
`calendar.day.timeline.left` / `Outlined.CalendarViewWeek` a week in Coming up. Filled forms appear on iOS
settings tiles, where a white glyph sits on a coloured square as in Settings
itself, and in the welcome screen's highlights.

Known overlaps, left for now: Export on iOS is the share glyph, because it
opens the share sheet; recent searches use the history icon, as Material does;
`checkmark.circle` also marks a connected service; Android says a shared list
is gone with `LinkOff` where iOS shows the Lists icon.

## Colour

Roles, not values. Each platform resolves them its own way, and both must work
in light and dark.

| Role | Used for |
|---|---|
| `accent` | `WATCHING`, primary actions, progress fill |
| `success` | `COMPLETED`, positive confirmations |
| `warning` | `ON_HOLD`, stale-data notices |
| `danger` | Destructive actions — remove, delete account |
| `muted` | `DROPPED`, unaired episodes, secondary metadata |
| `screen` | The background behind every list: a faint tint of the brand violet |
| `card` | A row drawn as a card on `screen`: white in light, a step lighter than `screen` in dark |
| `onSurface` | Text and icons on `screen` and `card` |

The accent is the brand violet from the app icon (`#8B46F7`), at tone 40 in
light (`#711CD6`) and tone 80 in dark (`#CCB7FF`), and it is the same on every
device. `screen` and `card` are violet-tinted neutrals of the same hue.

**Where the values live.** Exactly one place per platform, and nowhere else:

- **iOS:** the asset catalog. `AccentColor`, `ScreenBackground` and
  `CardBackground` are colour sets with a light and a dark value; code reads
  them through `Color.accentColor`, `Color.screenBackground` and
  `Color.cardBackground` (`Design/Surfaces.swift`). The screen and card sets
  have Increase Contrast variants that separate cards more. The status roles
  are colour sets too: `Positive` (success), `Caution` (warning) and
  `Negative` (danger), read as `Color.positive`, `.caution` and `.negative`.
  System green, orange and red measure 2.0 to 3.2:1 as text on the light
  screen, so they are not used as a foreground; the sets are darker in light
  mode, lighter in dark, and stronger again with Increase Contrast.
  `TextSecondary` (muted words) and `ControlOutline` (the unticked ring, a
  chip's edge, an empty star) replace the system's `.secondary`, which is only
  3.3:1 on the light screen; widgets keep it. Everything else stays a semantic
  system colour (`.primary`, the fills).
- **Android:** `ui/theme/Theme.kt`, as Material 3 roles: `primary`,
  `tertiary` (success), `error` (danger), `onSurfaceVariant` (muted),
  `ColorScheme.positive` and `ColorScheme.caution` (the iOS sets' values,
  for success and warning shown as text),
  `background` (screen) and `ColorScheme.card`, which picks a surface
  container. Dynamic colour is off by default: with it on, Android 12+
  replaced the brand with the wallpaper's colours and almost nobody saw the
  violet. Profile offers it as "Use wallpaper colours", and the widget follows
  the same choice.

No screen may contain a hex value. A new colour is a new role, added in both
places with a light and a dark value, and every pair it makes with existing
roles clears WCAG AA in both themes. The current weakest pair is
`onSurfaceVariant` on `surfaceVariant` in dark, at 5.5:1.

## Surfaces

**Artwork first.** The main screens lead with posters and stills, the way a
streaming app does, and text follows. Rows of text with a thumbnail at the
edge read as a settings page, however nicely they are carded.

| | iOS | Android |
|---|---|---|
| Up Next | "Continue watching": the 5 most recent series as 16:9 cards of the next episode's still (`StillView`, poster as fallback), swiped sideways, then "Your queue" as compact rows in one card; both say how many aired episodes are left, and tag an episode that aired within a week as "New" (`TagLabel`, #482); a full list (50 series) ends by saying that any others are in Library, with a button that opens it | The same: `Still`, a `LazyRow` of hero cards, then queue rows sharing one card |
| Library, trending Search | A poster shelf at every width: 3 columns on a phone (2 at accessibility sizes), adaptive on iPad, a `ProgressStrip` along each poster's bottom edge | `LazyVerticalGrid` with 96dp minimum cells that grow with the text (two across on a phone with larger text), the same strip |
| Filters | `FilterChip` row, always visible; no filter menu behind an icon | Material `FilterChip` row that stays above the list as it scrolls (Library, History) |
| Search in a list of one's own | The system's search field (`.searchable`) | A search button in the top bar that puts the box in the title's place (`BarSearchField`); Back closes it |
| Search results for a query | Rows (`CardRow`): year, type and rating tell two matches apart | `RowCard`s |
| Profile | Initials avatar; rows with a coloured `SettingsLabel` icon tile | `InitialsAvatar`; `IconTile` in each `NavRow` |
| Title screen header | `BackdropView`, 240pt, poster over its faded lower edge | `Backdrop` and `DetailHeader`, 240dp and the status bar: the artwork runs up under a clear bar (`TitleTopBar`) that turns solid on scroll and shows the name once the page's own has gone |
| Title screen episodes | `FilterChip` row of seasons (specials last, a tick on finished ones), the season's count with a direct "Mark season watched" button, then rows with a 16:9 `StillView` thumbnail; the next episode is tinted with an UP NEXT badge | The same: `FilterChip` row, `TextButton`, `Still` thumbnails |
| Log sheet after a mark | On top, a `MilestoneCard` when the episode completed its season or an ended series, or leaves nothing aired to watch: what was completed, what comes next, and for a season or series a card to share (#482) | The same |
| Other screens (forms, settings) | System grouped style | Material defaults on `background` |
| Floating elements (undo banner, sync line, episode panel, add button on a poster) | Liquid Glass on iOS 26+ via `floatingGlass(in:)`, frosted material before; the tab bar shrinks while scrolling down | Material 3 surfaces with tonal elevation |

**Text on artwork only over a scrim.** A hero card's title and episode sit on
a gradient that is about 70% black behind them and reaches 85%, so white
text clears 4.5:1 whatever the still is; the episode code badge, with how
many are left, sits on its own 55% black chip, and "New" beside it is black on
white. From the largest standard text size on iOS, and from 130% font scale on Android, all but
the episode code moves below the still. The small iOS widget has its words on
the still at every size, over a layer that is 55% black or more. In the
Library's grid the same black on white "New" sits on the poster. Nowhere else
does text go on an image.

**Mark watched stays a visible button** on every card and queue row: filled
on artwork, outlined in a list, 44pt / 48dp.

**No menu with a single item.** If an overflow menu would hold one action,
show that action as a labelled button instead; a menu earns its tap only
when it holds a choice. A long-press context menu is different: it is a
confirmation for a bulk action that is never visible as a button, such as
Android's "Mark all up to here" on an episode row.

**All five statuses from the list** (#458): on iOS a long press in the Library
has "Mark watched" and a Status submenu, the current one ticked and named under
"Status". Up Next's long press, and the swipe in the iPad's list, have "Put on
hold" and "Drop"; there a full swipe is always "Mark watched".

## Ratings

Three rating sources appear in the product and they must never be confused.

| Source | Scale | Shown as |
|---|---|---|
| TMDB | 0–10, one decimal | "TMDB 7.8", the decimal sign as the language has it. On the taste cards, "★ 7.8" with the TMDB attribution nearby |
| IMDb | 0–10, one decimal | Number badged as IMDb — only when non-null |
| The user's own | 0–10 | Visually distinct from both; this is *their* opinion. In a row of the history, on Profile too: an accent-coloured star and "8 / 10", then the mood, with the private note under it on two lines at most |

**One way to rate.** `RatingBlock` on both platforms: five stars holding the
ten-point scale, slid or tapped, for a title, an episode after a mark, and a
viewing in the history's editor. Never a menu or a slider beside it.

A null rating is **omitted entirely**, never rendered as `0.0` or `—`. The
`imdbRating` field is optional in the API precisely so the UI can tell "not
rated" from "rated zero"; every title predates its IMDb import, and most titles
in a fresh catalog have no IMDb rating at all.

## Where to watch

The offers on a title screen are grouped by *how* you watch, in one fixed
order: **Stream, Free, Free with ads, Rent, Buy**. Free before paid,
subscription before transactional — the cheapest way to watch something
tonight comes first, and a list that ordered by whatever the provider returned
would bury it.

Three things this section must not do.

**It must not imply a deep link it does not have.** The provider gives one
link per region — a page listing every way to watch the title — not a link
per service. So the service rows are not tappable, and a single link sits
below them. A tappable "Netflix" row that opened a web page for all eleven
services would be a lie told eleven times.

**It must not guess the country.** Offers are for the region on the user's
profile, which the backend takes from their token. A new account starts with
the country of the device it signed up on (the `X-Device-Region` header, read
from the locale, used only at account creation). That region is editable in
Profile, and the section says which country it is showing, because offers for
the wrong country are worse than no offers at all.

**It must not claim "not available" when it means "we do not know".** An empty
offer list means either *on no service in this country* or *we could not reach
the provider*. The response now says which: `availabilityChecked` is true when
the server confirmed the answer. Checked and empty is worth saying — "not on
any streaming service in your region" — and unchecked and empty renders
nothing at all, because it is not evidence of anything.

**It must not present day-old data as live.** Availability is cached, so the
section says when it was last checked, taken from the oldest row it is showing
rather than the newest.

Availability data comes from JustWatch by way of TMDB, and their attribution
line goes with it wherever it is shown.

## Statistics

The stats screen is the one place this app draws anything, and the rules it
follows are narrower than "make a chart".

**The headline is a number, not a plot.** Total time watched is one figure, and
one figure is a hero number — hours past a day's worth, because nobody can feel
"12,480 minutes". Streaks are stat tiles for the same reason. A chart of one
value is a chart pretending to be one.

**One hue for every bar.** The monthly chart colours all its bars the same.
Colouring them darker-where-bigger double-encodes what the bar length already
says and spends the only free channel on information the reader already has.
Months are a sequence, not categories that need telling apart.

**No number above every bar.** A value beside every mark is a wall of digits
that goes unread. The busiest month is named above the chart, the axis carries
the rest, and the whole chart is a single accessibility element whose label
reads every month and value in order — on a phone that sentence *is* the table
view a chart owes its readers.

**Breakdowns are lists, not palettes.** Genre, service and most-watched are
ranked lists with a proportion bar. Giving eight genres eight colours would
spend the categorical palette saying what the order already says, and eight
hues is exactly where colourblind-safe separation starts to fail.

**One filter row, above everything it scopes.** The period selector sits at the
top and every figure below moves with it. A period that scoped the headline but
not the breakdowns would produce a screen whose parts contradict each other —
"4 hours this month" above a genre list of the last decade.

**Nothing watched is an answer.** A period with no viewing says so in a
sentence and still shows the streak tiles. A screen full of zeroes reads as
broken.

## Imagery

| Asset | Aspect | Notes |
|---|---|---|
| Poster | **2:3** | The universal film-poster ratio. Never crop to square. |
| Backdrop | **16:9** | Detail-screen header |
| Episode still | **16:9** | Episode rows |
| Service logo | Square-ish, variable | Never distort; letterbox instead |

Every image needs three states, and the *failed* state is the one that gets
forgotten: loading (a neutral placeholder at the correct aspect ratio, so
nothing reflows when it arrives), loaded, and failed or absent (a placeholder
carrying the title's initials — a large grey rectangle is indistinguishable
from a bug). On iOS every remote image goes through `RemoteImage`, which keeps
pictures on disk for the offline library, decodes them at the size they are
drawn at, and tries a failed one again when the connection or the app comes back; never
`AsyncImage`, which spins for ever when a load fails.

TMDB does not have artwork for everything. A title with no poster is normal,
not exceptional.

## Typography

Roles, mapped to each platform's own scale. Both platforms must honour the
user's text-size setting at every size, including the accessibility sizes.

| Role | Used for | iOS | Android |
|---|---|---|---|
| `screenTitle` | Navigation titles | `.largeTitle` | `headlineMedium` |
| `titlePrimary` | A title's name | `.headline` | `titleMedium` |
| `titleSecondary` | Episode names | `.subheadline` | `titleSmall` |
| `body` | Overviews | `.body` | `bodyMedium` |
| `metadata` | Year, runtime, S01E02 | `.caption` | `labelMedium` |
| `numeric` | Ratings, counts | Monospaced digits | Monospaced digits |

Titles are heavier than the platform defaults: on Android, headlines are Bold
and `titleLarge`/`titleMedium` SemiBold (`ui/theme/Type.kt`); iOS's large
titles and `.headline` already are.

Monospaced digits for anything that updates in place — a progress counter that
shifts sideways as it counts from 9 to 10 looks broken.

## Density

| Context | Layout |
|---|---|
| Library | Poster grid, 3 columns on a phone, adaptive on tablets |
| Search results | Row: poster thumbnail, title, year, type badge |
| Episode row | Still, code and length, name, air date or watch count, watched control |

The episode row is the highest-traffic control in the app. Its watched
affordance must be **at least 44pt (iOS) / 48dp (Android)**, which is larger
than it looks like it needs to be — people tap it repeatedly, often on a sofa,
often one-handed, often slightly drunk after four episodes.

## Copy

Identical wording on both platforms. Users switch devices; a status called
"Watching" on one and "In progress" on the other is the same product
contradicting itself. `tools/check-copy-parity.py` fails on the same English with
different translations, on one message in two close wordings, and on words this table
retired; what differs on purpose is listed in it with the reason (#459).

| Concept | Text | German | Spanish | French | Portuguese (Brazil) |
|---|---|---|---|---|---|
| `WATCHLIST` | Watchlist | Merkliste | Pendientes | À voir | Quero ver |
| `WATCHING` | Watching | Am Schauen | Viendo | En cours | Assistindo |
| `COMPLETED` | Watched | Gesehen | Visto | Vu | Assistido |
| `ON_HOLD` | On hold | Pausiert | En pausa | En pause | Pausado |
| `DROPPED` | Dropped | Abgebrochen | Abandonado | Abandonné | Abandonado |
| Give `ON_HOLD`, from a series' long press or iPad swipe on Up Next (#458, #461) | Put on hold | Pausieren | Poner en pausa | Mettre en pause | Pausar |
| Give `DROPPED`, in the same place. In German never "Abbrechen" alone: that is Cancel | Drop | Serie abbrechen | Abandonar | Abandonner | Abandonar |
| Mark watched | Mark watched | Als gesehen markieren | Marcar como visto | Marquer comme vu | Marcar como assistido |
| The whole series, from its long press on iOS (#415) | Mark all episodes watched | Alle Folgen als gesehen markieren | Marcar todos los episodios como vistos | Marquer tous les épisodes comme vus | Marcar todos os episódios como assistidos |
| Take a finished season back (#415), after a question | Mark season unwatched | Staffel als ungesehen markieren | Marcar temporada como no vista | Marquer la saison comme non vue | Marcar temporada como não assistida |
| A film, also in the import and the taste setup (#459). Never "movie", nor "show" for a series | Film, Films | Film, Filme | Película, Películas | Film, Films | Filme, Filmes |
| Turn a suggestion down (#459). Never "Not for me" | Not interested | Kein Interesse | No me interesa | Pas pour moi | Não tenho interesse |
| What you have watched, by day (#459). Never "diary" | History | Verlauf | Historial | Historique | Histórico |
| Save for later, on a title's screen and in Search too: that is where a plain add goes. "Watchlist" has its capital inside a sentence as well (#459) | Add to Watchlist | Auf die Merkliste | Añadir a Pendientes | Ajouter aux « À voir » | Adicionar a Quero ver |
| Up Next | Up Next | Als Nächstes | A continuación | À suivre | A seguir |
| Place in a series (#289, #347): every screen and widget, read in full by VoiceOver and TalkBack ("season 2, episode 5"); a range in one season is S2 E1–E8 | S2 E5 | S2 F5 | T2 E5 | S2 É5 | T2 E5 |
| Streak | Day streak | Tage in Folge, the longest one Rekord (never "Strähne") | Racha | Jours d'affilée (never "série", which is a TV series) | Sequência |
| Friends | Friends | Freunde | Amigos | Amis | Amigos |
| Custom list (#256) | List | Liste | Lista | Liste | Lista |
| Put on a list | Add to list | Zur Liste hinzufügen | Añadir a una lista | Ajouter à une liste | Adicionar a uma lista |
| Web profile (#258) | Show my profile on the web | Mein Profil im Web zeigen | Mostrar mi perfil en la web | Afficher mon profil sur le web | Mostrar meu perfil na web |
| Share the web profile | Share profile | Profil teilen | Compartir perfil | Partager le profil | Compartilhar perfil |
| Share a list by link (#295) | Share list | Liste teilen | Compartir lista | Partager la liste | Compartilhar lista |
| Send somebody a link to join Friends (#467) | Invite friends | Freunde einladen | Invitar a amigos | Inviter des amis | Convidar amigos |
| Take a list's link back | Stop sharing | Nicht mehr teilen | Dejar de compartir | Ne plus partager | Parar de compartilhar |
| Japanese animation (#263): TMDB Animation genre, Japanese original language (Chinese and Korean animation deliberately not) | Anime | Anime | Anime | Anime | Anime |
| Likes on what you watched (#186) | Likes | „Gefällt mir“-Angaben | Me gusta | J'aime | Curtidas |
| Changes not yet on the server (#14) | 3 changes waiting to sync | 3 Änderungen warten auf Synchronisierung | 3 cambios pendientes de sincronizar | 3 modifications en attente de synchronisation | 3 alterações esperando sincronização |
| Changes that were given up (#412), shown until answered with OK | 2 changes could not be applied | 2 Änderungen konnten nicht übernommen werden | 2 cambios no se pudieron aplicar | 2 modifications n'ont pas pu être appliquées | 2 alterações não puderam ser aplicadas |
| One change the server refused (#414), with Retry | Your change to S1 E3 could not be applied. | Deine Änderung an S1 F3 konnte nicht übernommen werden. | Tu cambio en T1 E3 no se pudo aplicar. | Votre modification concernant S1 É3 n'a pas pu être appliquée. | Sua alteração em T1 E3 não pôde ser aplicada. |
| Mark up to here | Mark all up to here |
| Empty library | Nothing tracked yet. Search for a film or series to get started. |
| Empty search | No results for "{query}". |
| Offline | Offline — changes will sync when you reconnect. |
| Stale data | Availability last checked {relative time} ago. |
| Provider down | Couldn't reach the catalogue. Your library is still up to date. |

That last one is the product's whole posture in one sentence: TMDB being down
is not the user's problem, and their own data is unaffected.

**One word per idea (#167).** A finished title is *Watched* everywhere: the
status, the Library chip, the taste deck's swipe, the selection bar. Never
"Completed", "Seen" or "Finished". A title saved for later is *Watchlist*,
never "Want it" or "Want to watch". The API enum stays `COMPLETED`; only the
words change. A title with no status has no name at all: never "Unknown".

## Empty, loading and error states

Every list has four states, a paged one a fifth, and all are designed. A
spinner over a blank screen is not a loading state; it is the absence of one.

- **Empty** — says why it is empty and offers the action that fills it.
  Where only watching something fills it (Library, Coming Up, History,
  Statistics, a new list), that action is **Find something to watch**, which
  opens Search; on Library, History and Statistics **Bring your history** is
  offered under it (#455). Where a filter left nothing, it is **Show all**, and the
  filters stay on screen. Up Next has the most to offer, as the first screen
  after the taste setup (#416): the series on the Watchlist to start, or
  **Bring your history** when there are none.
- **Loading** — skeleton rows at the real row height, so nothing jumps when
  data lands. What is on screen stays while it is read again.
  Screens that aren't lists get a placeholder of their own shape: the title
  screen, Statistics, and profiles (own, a friend's, Friends). A spinner is
  only for a short action inside a button or a sheet, or for the next page
  of a list (see More).
- **Refresh** — the main lists can be pulled to refresh on both platforms,
  including their empty and error states: Up Next, Coming up, Library,
  Lists, History and the Friends feed, and also list details, shared lists,
  recommendations, likes, quizzes and people lists (Android since #343). The
  indicator shows only for a pull; quiet refreshes (return to the tab, after a
  sync) never show one. A refresh that fails keeps what is on screen.
- **Slow** — Up Next and Library show the list as last seen when a first
  load has taken five seconds, and swap in the answer when it comes (#439).
  Until it has come, the screen asks again on return and after a change.
  A request that hears nothing for 30 seconds counts as offline.
- **Error** — says what failed and what still works. Distinguish "we couldn't
  reach the catalogue" from "you're offline".
- **Populated.**
- **More** — a list that arrives a page at a time (History, the Friends feed,
  and the lists of people, likes, recommendations and quizzes) asks for the
  next page a few rows before its end, so it usually just goes on. While that
  page loads, a spinner row at the foot; when it failed, a row that is one
  button, "Couldn't load more. Try again", and scrolling does not ask again.
  Nothing at the foot once everything is there. One row for all of them:
  `ListEndRow` (iOS), `listEnd` (Android).

### Tips for hidden gestures

Swipes and long presses are never the only way to do something, but nothing
on screen shows them, so each gets one tip (#336): iOS TipKit's `TipView`,
Android an inline card with the same words (`GestureTipCard`). Rules, the same
on both: a tip waits for the third day its screen is used with something to
use it on (a day counts once, however often the screen opens); it stays until closed or until its gesture is used; a gesture found
first means the tip never shows; and a second tip waits a day after the
first. Inline, above what it explains, never over it.

| Tip | Where | Gone when |
|---|---|---|
| Mark episodes faster | Title screen of a series, above the episodes | An episode is swiped or held |
| iOS: Touch and hold for more · Android: Change several at once | Library, under the chips | A long-press action is used (iOS) / a title is held (Android) |

## Changes on the title screen

A tick, a status, a rating, adding and removing show with the tap, not with
the server's answer (#414), and a change that has to wait for a connection
stays on screen (#413). The rules, the same in both apps (`TitlePage` and
`TitleDetailViewModel` on Android, `TitleDetailModel` on iOS):

- **What is on screen** is what the server said last, plus the changes made
  since, plus the changes on their way. An older answer that lands late takes
  no change away.
- **The app guesses what the server will say by the server's own rules**:
  which episodes a change ticks, the counts, and the episode that comes next.
  The server is asked again afterwards, once for a run of quick ticks, and
  its word replaces the guess.
- **A refusal takes back only itself** and is said, with Retry: "Your change
  to S1 E3 could not be applied." Several while one is still shown become one
  message and one Retry. It is not pushed aside by the next Undo or by a note
  ("Couldn't undo that" comes after it), it is shown on an open sheet as well,
  and it is never cut short, at any text size. Once the title screen was left
  it says which title it was: "Your change to Severance · S1 E3 …".
- **Retry makes the change that was refused**, and only if it is still to be
  made: a server that failed half-way may have taken it.
- **A reload that fails changes nothing on screen**, and never puts an error
  page over content. It is made up for when the app or the connection comes
  back.
- **On Up Next** the tick stays until the next episode has taken the card
  over; a card is never live again on an episode just marked.
- **The first episode marked on a series puts it in the library** (#407), and
  the title screen says so (#491): after the message about the mark, or on its
  own on Android where no Undo follows, once the server has it. An undo takes the
  mark back and leaves the series on the Watchlist.

### Many episodes with one tap (#415)

"Watched" on a series ticks every aired episode of it (#168). One tap can so
change hundreds of episodes and lose the place somebody had reached, so:

- **It asks first when more than one episode would be ticked**, and says how
  many: "Mark 62 episodes of Severance watched?" For a selection: "Mark 5
  titles watched?", with the number of episodes. Films, finished series and
  the last episode of a series go without a question. Search does not know how
  far a series is, so it asks for one that is Watching, On hold or Dropped,
  without a number.
- **On the title screen an Undo follows**, for the series, a season and "Mark
  all up to here". It unticks exactly what the tap ticked, and puts the status
  back unless another one was chosen since: a series on hold is on hold again.
  A Watched series with new episodes ends as Watching, since Watched would
  tick them again. In the Library and in Search the
  question is the protection; they do not know which episodes were ticked.
- **It is one change on its way.** All of it goes to the server in one turn,
  so what is tapped while the Undo is running comes after it.
- **Before the episodes have been read** the title screen asks without a
  number, and there is no Undo: it does not know what would be ticked.
- **On Android the offer to mark what came before takes the place of the
  Undo**: one snackbar, one question.
- **"Mark season unwatched" is the way back later**, on a season with nothing
  left to mark. It takes the viewings out of the history with it, so it asks
  and has no Undo.
- **Removing a title asks first** on the title screen, in both apps.
- **A viewing deleted from History can be taken back** while the message is on
  screen (#457). It is deleted on the server only once the message has gone,
  because its rating and note could not be brought back. Leaving History ends
  the chance.
- **Signing out asks first**, and says how many changes that have not synced
  yet would be lost.

## Changes made offline

A change made without a connection is kept on the phone and sent later, and
the screen treats it as done (#14). The rules, the same in both apps (#412;
`OfflineRepository` and `SyncEngine` on Android, `OfflineClient` and
`SyncEngine` on iOS):

- **In the order they were made.** One change is sent at a time, and never
  past one that still waits. While anything waits, a new change joins the
  queue at once, before anything is asked of the network, and the queue is
  sent in order. Only with nothing waiting is a change sent directly, so
  that a refusal shows on the screen it was made on.
- **When.** On every return to the app, when the connection comes back while
  the app is open, when a change joins others that wait, and when Up Next or
  the Library has loaded, which shows that there is a connection. Not the last
  for a change the server has failed on. Never on a timer.
- **Not for ever.** A change waits 15 seconds for the server's answer and is
  queued if none comes. Leaving the screen or the app does not cut a change
  off: it is sent or kept first (on iOS with the time the system grants for
  finishing a task).
- **What a closed log sheet held is a change too.** A rating, a mood or a
  note that was not sent when the sheet closed is kept and sent in its turn
  (#439). Unmarking the episode takes it back with the viewing. While the
  sheet is open a failure is shown on it instead.
- **A mark keeps the time it was made**, a whole season and "mark up to here"
  as well (#696): the evening counts on its own day, however late it is sent.
- **A mark that waits is not offered again.** Up Next leaves out the card
  that offers its episode; for "mark up to here" and a whole season it
  leaves out the series, whatever episode the card offers. The card comes
  back with the next episode once the mark has been sent.
- **The same episode is the same viewing.** Marked again while its mark
  waits, or within two minutes of the server accepting it (a card that was
  still on screen, the widget), it is sent under the first mark's reference
  and time, and the server files one viewing. Unmarking in between makes
  the next mark a new viewing. A list that was asked for before a mark was
  accepted and arrives after it is shown without that episode, and the list
  kept for a tunnel is corrected when a mark is accepted.
- **What an answer means.** Accepted: done. An answer the app cannot read:
  done as well, also for a change sent directly. Not found: dropped; for an
  unmark or a removal that is the state asked for, for a mark or an add the
  person is told. Any other refusal: dropped, and the person is told. No
  connection, no answer at all, 408, 425, 429 or an ended session: the
  queue stops and tries again later, in order, and nothing is counted
  against the change. A change sent directly that meets one of the first
  two joins the queue.
- **A server failure keeps the change**, and those behind it, for at least a
  day and five tries. A 409 counts as one: it means the same change is
  being filed at that moment. After that the ones behind it are tried, and
  once one of them is accepted the change the server kept failing on is
  given up and the person is told. While nothing gets through, nothing is
  given up.
- **Signing out ends it.** What waits is deleted, a change still under way
  is neither sent nor kept afterwards, and a run through the queue sends
  nothing more: none of it may reach the server under the next person's
  name.
- **Said, not hidden.** "3 changes waiting to sync" while changes wait (not
  an error); "2 changes could not be applied" with an OK button when some
  were given up. "Applied", not "saved": a change that waits is called
  "Saved" in the app, so "not saved" would contradict it. The count is kept
  with the queue until OK is pressed, so it is still shown after a run that
  nobody saw the end of. A crash report counts them, without saying which.
- **A rating and a status are one change.** A change to a library entry says
  only what it changes, so a rating that waits is carried into a status
  change made after it.

Known costs of these rules, accepted for now:

- One queue for everything. A change the server keeps failing on holds
  every later change back until it is passed over, a day and five tries
  later, also while the connection is fine and also changes to other
  titles. Holding back only the changes to the same title would be better.
- One accepted change is taken as proof that the server works. It is thin
  proof when the failing change is of another kind.
- An answer the app cannot read removes that change but is not taken as
  proof, so a change passed over before it stays and may be sent after it.
- Offline, Up Next offers one episode per series: the card goes when its
  episode is marked, and only the server can say what comes next.
- The notice says how many changes were given up, not which.
- On iOS the 15 seconds can become a minute when the session has to be
  renewed first and the connection stalls just then. The change is queued
  all the same.
- A catch-up or a season mark hides its series from a list that was asked
  for before the mark was accepted, also when the server made that list
  after it and it already offers the right episode. The reload after every
  accepted mark brings the series back.

While the app is closed: on Android a mark made on the widget goes as soon as
there is a connection, and whatever else waits goes along every few hours while
a widget is on the home screen (#417). Without a widget, and on iOS, it goes the
next time the app is opened.

## Marking on the iOS widget

Once its mark is sent or queued, the row moves on to the next episode of the
same series (#440; `WidgetFeedStore.advance`). Up Next brings up to three
episodes that follow, so that works without a connection too. After those the
row goes, until the app has a new list. A tap on a button whose episode the row
has already left does nothing: it would be a second viewing.

## Marking on the Android widget

The rules of the title screen, on a surface that has neither a snackbar nor a
Retry (#417; `WidgetTicks`, `UpNextRows`):

- **The row answers with the tap**: "Watched" in place of the episode, also
  when Android had ended the app in between, and Undo in the button's place
  once the server has the mark. After about eight seconds, or as long as the
  phone's own setting for the time to take action asks for, the next episode
  takes the row over. Its button does nothing for the first second, since it
  is where Undo was.
- **Rows keep their places** once one has been marked, until the next round or
  the next look at the app. The server puts the series watched last on top;
  under a finger that would be another series' button.
- **A second tap is never a second viewing.** While a row speaks of a mark it
  offers Undo and no check. A list more than five minutes old is read again
  before a mark is made from it, since Plex or another phone may have recorded
  the episode; if so, the row moves on and nothing is sent.
- **Refused, it says so**: "Not applied", and the button is back. An undo that
  did not work says "Still watched" and can be tried again.
- **Undo deletes that one history entry**, as the app's Undo does. A mark that
  waits for a connection has none yet, so it has no Undo.
- **One round button in 48 dp**, a check or an arrow back, on every size with
  room for it, so that the text beside it never moves. It used to be a pill
  that said "Watched", which is the state and not the action.
- **An old list is better than an apology.** Any failure shows the last list
  there is; the message is for a phone that never had one.

## Motion

Motion communicates change; it does not decorate. Marking an episode watched
gets immediate visual feedback and a haptic, because it is the interaction the
product is judged on and it must feel *certain*.

Honour Reduce Motion / animator duration scale. Where an animation conveys
meaning, replace it with a cross-fade rather than removing the feedback.

## Accessibility

Non-negotiable, and covered in full by issue #23.

- Every control has a label saying what it *does*, not what it is. An episode
  checkbox that announces "button" tells a blind user nothing; it should
  announce "Mark season 1 episode 4 watched".
- Contrast meets WCAG AA in both themes. Status colours are the likeliest
  failure, so `tools/check-accessibility.py` measures every text pair of both
  themes in CI (including the system grouped backgrounds forms use), and
  rejects system green, orange, yellow or red in any form on iOS (a
  decorative glyph or a fill opts out with `// a11y: glyph`). Under white
  text, such as a swipe action, use `Color.cautionFill` or `.negativeFill`.
  It rejects the system's secondary and fainter styles in the iOS app too:
  `Color.textSecondary` for words, `.controlOutline` for a control's edge.
  On Android it also fails on a colour value outside `ui/theme/`; a colour on
  artwork opts out with `// a11y: artwork`.
- A banner that goes on its own (Undo, the catch-up offer) stays, with a button
  to close it, for VoiceOver, Switch Control and AssistiveTouch, and at the
  accessibility text sizes.
- Right-to-left works: iOS uses `chevron.backward/forward`, never
  `left/right`, and Android uses `Icons.AutoMirrored`. The same check enforces
  both; a physical swipe direction opts out with `// a11y: physical`.
- Text scales to the largest accessibility size without clipping. Poster grids
  and episode rows break first: on Android an episode's still moves above its
  text from 150% font scale.

## Platform divergence, on purpose

These should differ, and a reviewer should not file bugs about them:

| | iOS | Android |
|---|---|---|
| Navigation | `NavigationStack`, large titles | Bottom bar, or a rail at the side from 600dp of width (tablets, unfolded phones, a phone on its side); predictive back. The top bar of Up Next, Coming Up, Library, History and Friends leaves on the way down a list and is back with the first pull up; it stays with TalkBack, while selecting and while searching (`leavingTopBar`, #463) |
| Row actions | Swipe actions, context menus; a full trailing swipe marks watched (the leading edge belongs to going back) | Swipe from the start edge marks watched; swipe-to-dismiss with undo snackbar deletes |
| Confirmation | `.confirmationDialog` | `ConfirmDialog` (an `AlertDialog`) for what cannot be undone or changes more than can be seen, a snackbar with Undo for the rest |
| Sharing | Share sheet | Android share sheet |
| Widgets | Up Next and Coming up (#281). WidgetKit; small, medium, large, extra large, and the lock screen (rectangular, circular, inline) and StandBy; artwork desaturated on a tinted home screen | Up Next and Coming up (#281). Glance, resizable, dynamic colour; both read again every few hours, Coming up also after midnight (#417) |
| Theming | Semantic system colours plus the brand roles in the asset catalog, each with an Increase Contrast variant | Material 3 roles from the brand palette; wallpaper colours if chosen in Profile |

Someone holding both phones should recognise the same product and, if they
know the platforms, see two apps that each belong where they are.
