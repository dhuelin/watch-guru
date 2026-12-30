# Importing an existing viewing history

Nobody starts from zero, and an empty library is the most common reason a
tracking app gets deleted on day one. Watch Guru reads six kinds of file.

Every import happens in two steps: a **preview** that adds nothing to your
library, and a **commit** that writes only the rows you accepted. An import
that silently marked four hundred titles watched — some of them wrongly —
would be worse than no import at all, and undoing it by hand is the worst
first hour an app can offer.

The preview does write one thing, and it is not yours: a title the metadata
provider knows and this server does not is added to the shared catalogue, so
the row can be shown to you with a real name and poster. That is a cache
everybody draws on and nobody owns. Your library, your history and your
ratings are untouched until you commit.

## What it reads

The format is worked out from the header row. You do not pick it, because
everybody knows which site they downloaded a file from and nobody knows which
of four radio buttons matches its columns.

| Source | Where to get it | What comes across |
|---|---|---|
| **Watch Guru** | Documented below | Everything, including episodes by number |
| **IMDb** | Your Ratings, Watchlist or a list → Export (in the ••• menu) | Ratings: IMDb id, title, year, your rating, and the date you *rated* it. `WATCHLIST.csv` (told apart by its name): Watchlist entries. Any other list goes to a list named after the file, without marking anything watched (#256); check-ins (`CHECKINS.csv`) are read as watched |
| **Letterboxd** | Settings → "Export your data" (under Data or Import & Export). Pick the ZIP as it is, or one CSV from it | ZIP: diary viewings, watched films without a diary entry (dated when logged), ratings joined in by name and year, watchlist to your Watchlist. `watchlist.csv` alone goes to your Watchlist (told apart from `watched.csv` by its name). Lists (the ZIP's `lists/` folder, or one list's own export) go to lists of the same names, in their order, without marking anything watched (#256) |
| **Netflix** | Account → Profiles → your profile → Viewing activity → Download all, at the bottom | Titles and dates; episodes by name |
| **TV Time** | The data export TV Time itself gave out, a ZIP of CSV files: pick the ZIP as it is (or `tracking-prod-records-v2.csv` or `tracking-prod-records.csv` out of it; a ZIP that asks for a password has to be unpacked first, see below). Or the `tvtime-movies-….json` and `tvtime-series-….json` files that [TV Time Out](https://refract.tv) wrote from a TV Time account; import each of those on its own | Watched movies and episodes with dates; unwatched movies and unstarted series go to your Watchlist |
| **TodoMovies** | The backup file `TodoMovies_<version>_DB.todomovieslist` (#396) | Watched movies, your score, unwatched movies to your Watchlist, your lists to lists of the same names |

### Where each source is less than it looks

These are told to you in the preview too, because they are the places where a
file does not mean quite what it appears to.

- **IMDb exports have no watch date.** They carry the date you rated something,
  which is the closest thing available, and that is what gets imported.
- **Netflix does not number episodes.** Its export says
  `Breaking Bad: Season 5: Ozymandias`, so the episode is matched by name.
  Anything that cannot be found is listed for you rather than guessed at.
  Series whose own names contain a colon — `Star Trek: Strange New Worlds` —
  are read correctly: the season segment is searched for rather than assumed
  to be the second one.
- **Letterboxd rates out of five**, in halves. Ratings are doubled onto this
  app's ten-point scale.
- **TV Time identifies series by TheTVDB id**, which TMDB translates
  exactly, so a series is not matched by name where its id is known (the
  older list of seen episodes in TV Time's own export has names only). Films
  carry an IMDb id in TV Time Out's file and no id at all in TV Time's own
  export, where they are matched by name and year. Specials are left out:
  TheTVDB and TMDB number them differently. Rewatches are imported once.
  Favourites, ratings, comments, lists and TV Time's show status (stopped, up
  to date) are not brought across. A season ticked in one tap has the time of
  that tap on every episode; from ten episodes of one series on a day the
  preview says so. Dates are UTC, so a late-evening viewing can land on the
  next day.
- **TodoMovies does not record when you watched a movie.** The date you added
  it to TodoMovies (in UTC) is the closest date the file has, and that is what
  gets imported. Movies are often added in bulk, so the preview says how many
  days the viewings fall on. Every movie carries its TMDB id, so nothing is
  matched by name, even when the titles are in German. A movie in the file
  twice is imported once, as watched if either copy is. Its score is read as
  out of ten, like this app's (checked on one rated movie only), and lists are
  read from each list's `name`, which no real backup has shown yet.
- **Letterboxd is films only**, which is what keeps *Fargo* the film from
  matching *Fargo* the series.

## TV Time's own export

TV Time closed in July 2026. Until then an account could download its data
from TV Time's privacy page, as a ZIP of CSV files, and that ZIP is what most
people who left still have (#421). Three files in it are read:

| File | What is read from it |
|---|---|
| `tracking-prod-records-v2.csv` | One table written out whole; the `key` column says what a row is. `user-series-…`: a series on the account (`series_name`, `s_id` = TheTVDB id, `is_followed`, `is_for_later`, `is_archived`). `watch-episode-…`: a watched episode (`series_name`, `s_id`, `season_number` or `s_no`, `episode_number` or `ep_no`, `ep_id` or `episode_id`, `is_special`, `created_at`, `updated_at`). `rewatch-episode-…`: the same, watched again |
| `tracking-prod-records.csv` | Films, one row for each thing done with one (`type` = `follow`, `towatch`, `watch`, `rewatch`), joined by `uuid`: `movie_name`, `release_date`, `rewatch_count` and the row's times |
| A file whose name starts `seen_episode` (`seen_episode_source.csv` in the one real export somebody described) | Watched episodes once more, by series name only (`tv_show_name`, `episode_season_number`, `episode_number`; an `episode_id` and the row's times where the list has them). Whether the first file always lists every one of them is not known, so every such list is read too |

- A watched episode is a viewing, dated by the earlier of the row's two times.
  A watched film is a viewing on the date of its `watch` row.
- An episode watched again is still one viewing, on the earliest day any of
  its rows gives, also where only one of its rows carries the episode's id. A
  film likewise.
- An episode the first file and an older list both have is taken once. One
  that only a list has comes in too, with the TheTVDB id of its series where
  the first file names that series, and by name where it does not. The
  preview counts those, and counts apart the list's rows that carry the id of
  another episode of the first file (those are left out): the first real
  export then shows by itself whether the two fit together.
- What the first file calls a special is left out of a list too, which has no
  column for it.
- An older list picked on its own, or in a ZIP without the first file, is
  read, with a warning: episodes already imported from the first file may be
  recorded a second time.
- A series with no watched episode goes to the Watchlist, unless it was put
  aside (`is_archived`) or taken off the list (`is_followed` is false) and not
  marked for later. A film that was never watched goes to the Watchlist.
- An episode has the same reference as in TV Time Out's file (TheTVDB's id of
  the episode), so somebody who imports both gets each viewing once.
- The ZIP holds far more than a viewing history. Only the files an import
  reads by name (the three above, and any named like the files of Letterboxd's
  export) are unpacked into memory; the others are read past. The ZIP itself
  is held for the length of the request, and nothing of it is stored.
- Numbers may be written as `7.428568e+06` and times as text
  (`2026-07-11 10:33:28`) or as a count since 1970; all of those are read. A
  date in any other shape is said in the preview, with what the file wrote,
  and the viewing comes without a date.
- Rows of a kind this reader does not know are counted in the preview by what
  they call themselves (the start of their `key`, or their `type`), and a file
  that is not in the expected shape is listed with the columns it has. Ratings,
  comments and lists made in TV Time are not read.

**A ZIP with a password.** The ZIP that TV Time's support sent by email was
protected by a password, which came in a second email. This import cannot open
such a ZIP and says so. Unpack it with the password, then either zip its files
again without a password and pick that, or pick `tracking-prod-records-v2.csv`
and `tracking-prod-records.csv` one after the other.

**What is assumed.** Nobody outside TV Time has said these, and the reader
takes them as the likeliest reading: that the times are UTC; that the later of
a row's two times is when the row was last touched, so the earlier one is the
viewing (for films too); that `is_archived` means a series was put aside; and
that an older list's `episode_id`, where it has one, is TheTVDB's id of the
episode as in the first file.

**A long history.** Pick the ZIP rather than the CSV out of it: a file picked
on its own may have 10 million characters, which a history of tens of
thousands of episodes can pass, while the same file inside the ZIP is a
fraction of that. A ZIP may be about 7 MB (it travels as base64 in a request
of 10 million characters), and the files read from it may unpack to 30 MB.

TV Time never documented this export. The reader follows what people who built
importers for it, or took their own export apart, have published:
[TVmaze's importer](https://www.tvmaze.com/blogs/63/the-tv-time-importer-is-now-available)
(2 Jul 2026) and [its thread](https://www.tvmaze.com/threads/6896/tv-time-account-import),
[TvTimeToTrakt](https://github.com/lukearran/TvTimeToTrakt),
[TVTime2Ryot](https://github.com/Kwbmm/TVTime2Ryot),
[Achriom's guide](https://www.achriom.com/blog/export-tv-time-data/)
(30 Oct 2026),
[a walk through the three files](https://dev.to/banghua_yang_072225408f02/decoding-tv-times-quirky-gdpr-export-csvs-in-zero-dependency-javascript-45d)
(5 Dec 2026) and
[Simkl's import guide](https://docs.simkl.org/how-to-use-simkl/advanced-usage/import-export-data/importing-to-simkl/supported-platforms/tv-time)
for the password. No code of theirs is used, and the tests use files made up
in that shape. **It has not been run against a real export yet.** A file in a
shape it does not expect is not guessed at: the preview lists what could not
be read.

## The Watch Guru format

A UTF-8 CSV with a header row. Only `title` is required.

```csv
title,year,type,imdb_id,season,episode,watched_at,rating
Fargo,1996,movie,tt0116282,,,2024-01-15,8
Breaking Bad,2008,series,tt0903747,5,14,2024-05-01,9.5
```

| Column | Meaning |
|---|---|
| `title` | **Required.** What it is called |
| `year` | Release year. The single most useful way to tell a remake from what it remade |
| `type` | `movie` or `series` |
| `imdb_id` | `tt…`. Worth more than title and year together, because it is exact |
| `season`, `episode` | Both, to record one episode |
| `watched_at` | `YYYY-MM-DD`. Missing means today, where you are. A date that cannot be read is reported rather than treated as missing — a typo must not become a viewing that never happened. So is a date before 1895 or one still to come, here and in the CSV files of IMDb, Letterboxd and Netflix |
| `rating` | 0–10, decimals allowed. Applied to the library entry, but never over a rating you gave in this app — that one was typed deliberately |

**Settings → Export my data** writes `history.csv` in this format (plus
`tmdb_id`, the full UTC time, rewatch, mood, note and source), so an export
can be imported again.

Quoted fields, commas inside titles, doubled quotes and embedded newlines are
all handled — they occur in real exports constantly.

## Matching

In order of how much the evidence is worth:

1. **An IMDb id**, which is exact.
2. **An exact name in your catalogue**, narrowed by type and then by year.
3. **A search against TMDB**, for rows the first two did not settle. Only an
   exact name match counts: the provider searches loosely and orders by
   popularity, so taking its first answer would file *Heat* under whatever is
   popular this month. Several exact matches are left for you rather than
   decided for you.

A year in the file has to agree with a year in the catalogue, even when there
is only one candidate — matching a row for the 2019 *Fargo* to the 1996 one
because it is the only one on the shelf is how a remake ends up in somebody's
history. A candidate whose year is unknown still matches: an unknown year is
not a contradiction.

The third step is budgeted — 50 rows per file by default, see
`watch-guru.imports.provider-lookups-per-import`. A decade of Netflix history
is thousands of rows, and firing thousands of searches upstream on one button
press is how an API key gets suspended. Rows past the budget come back saying
they were **not looked up**, which you can act on by importing the file again,
rather than **not found**, which would be a claim the import had not earned.

A name that matches more than one title **in your catalogue** comes back as
ambiguous with the candidates, for you to choose between. Nothing ambiguous is
imported by default. A name that is ambiguous only at TMDB is reported rather
than offered with candidates: picking between them would mean importing all of
them into the catalogue first, and an import that adds four films to answer a
question about one is not a preview.

## Where it is in the app

**Profile → Import a watch history**, on both platforms, below the
media-server and Trakt connections. That ordering is deliberate: a live
connection is the better answer for anybody who has one, and a file is what is
left for everybody else.

The screen is the two steps, in order. Choose a file; it is read and shown back
as a list; what is still selected when the button is pressed is what gets
written. Rows are grouped by what they need from the reader rather than left in
file order:

| Group | What it needs | Starts |
|---|---|---|
| **Ready to import** | A glance | Selected |
| **Needs a choice** | One of the candidates picked | Unselected, until picked |
| **Not found** | Nothing — it cannot be imported | Not selectable |

Matched rows start selected because agreeing with four hundred correct rows one
at a time is not a review, it is a chore. Ambiguous ones start unselected
because the app choosing on somebody's behalf, and them not noticing, is
exactly how a library ends up with the wrong *Fargo* in it.

The parser's own complaints — unreadable rows, and the caveats above about what
each source is less than it looks — are shown rather than swallowed.

## Running the same file twice

Nothing is duplicated. Every row carries a reference derived from its contents
— the IMDb id, the Letterboxd URI, or a hash of the fields — and the database
holds a unique index on `(user, origin, origin_ref)`. The second run reports
the rows as already imported and writes nothing.

One exception: a list whose file gives it no name gets a default one in the
app's language ("IMDb list", "IMDb-Liste"). Imported again in another language,
or after an import from before the names were translated (#424), it becomes a
second list.

That reference is deliberately **not** the line number. Line numbers look
stable inside one file and are not stable between two, so a second export would
collide with the first and rows would vanish silently.

Nor is it the title alone. Two Letterboxd diary entries for two viewings of the
same film share a URI, so the watch date is part of the reference — otherwise a
rewatch would look like a duplicate of the original and disappear.

Dates are recorded at midday **in your own time zone**, which the app sends when
it registers for notifications. Midnight would land on the previous evening for
anyone west of Greenwich; midday UTC lands on the next day for anyone at
UTC+13.

## What is already here

A file only fills gaps. A row adds a viewing where no other source has one for
that episode or film: not you by hand, not a linked service, not the file of
another tracker. Its date does not come into it, because a file's date is often
not the time of a viewing: the day a film was rated, the day an episode was
ticked in the other tracker, a day in UTC, or no date at all. The row's rating
still counts for a title that is in your library, a title that is not in it is
not put there, and the import reports the row as already there.

Rows of one tracker are left to themselves: each is a viewing, so the rewatches
in a Letterboxd diary or in Watch Guru's own export come back, and the same row
twice is caught by its reference. The other side of that: a row whose date
changed between two exports of the same tracker (a Letterboxd film that was
only marked watched and got a diary entry later) comes in as a second viewing.
And a CSV in the Watch Guru format counts as one tracker, whoever made it, so
two hand-made files that hold one viewing under different dates are two
viewings.

So the order matters.

- **Connect Trakt or Plex first, let its first sync finish, and import a file
  afterwards.** The service's times and rewatches stay, and the file fills in
  what the service never saw. The other way round, the file's days stand, and
  the service adds only what the file lacks and what you watch from then on. A
  first Trakt sync reads a long history in the background; a file imported
  while it is still reading is first for everything it has not reached.
- **Of two files, import first the one whose dates you trust**: a diary before
  a ratings export. With IMDb ratings first, a film has one viewing on the day
  it was rated, and the diary's own dates for it are left out.

The whole rule, and what it gives up, is in
[One viewing, recorded once](MEDIA-SERVERS.md#one-viewing-recorded-once).

What you unwatched stays unwatched: a viewing you removed, or an episode you
unticked, is not brought back by a row from before that, nor by one without a
date; the import counts such a row as already there. Once you set the series or
film to Watched again, a row with a date counts and gives it its day. A title you dropped
or put on hold gets its viewings and stays where you put it.

## What is not here yet

**Trakt.** It is the highest-value source, and it needs OAuth credentials and
an app registration with Trakt — see #21. The file formats above cover the
common cases without asking anybody to authorise anything.

**Undo.** A committed import can be unpicked title by title, which is tedious
for four hundred rows. Preview is what stands in for it: look before you agree.

**All-or-nothing.** Each accepted row is written in its own transaction, so a
row that fails fails alone and the summary reports it. #21 asks instead that a
failed import leave the library in its prior state; the two readings differ
only when some rows succeed and others do not, and this is the deliberate
choice of the two — losing three hundred good rows to one bad one is the worse
failure. Worth confirming before the issue is closed.

## Big files

A TV Time history is hundreds of titles and thousands of episodes, more than
one request should look up. The app sends `stepwise: true`, and when the
lookup budget (`watch-guru.imports.provider-lookups-per-import`) or the time
limit (`lookup-time-per-request`, 15 s) runs out, the answer carries
`pendingRows`, `totalRows` and a `continuation` instead of rows. The app then
calls `POST /api/v1/me/imports/preview/{continuation}` until nothing is
pending, showing "Matching titles… X of Y", and gets the preview with the last
batch. A batch stops at the first row that waits for a lookup and leaves
the rest to the next one; only when nothing before that row could be settled
does it go through the others, for what needs no lookup, until the batch's
time is up or for five seconds, whichever is later. The file is uploaded once:
the server keeps it in memory, one per user, for 30 minutes after the last
request, and never writes it anywhere. A restart loses it, and the app gets a
404 and asks for the file again.

Reading a file and matching a batch are the heavy part, so two of them run at
a time, for all accounts together. A new file that finds both taken is
answered 429 with `Retry-After: 15`. A next batch waits up to ten seconds for
its turn, and whoever waits comes before a new file; past that it gets the
same 429. An account may start 5 files and ask for 20 next batches a minute;
one more is answered 429 too, with the seconds until the next minute. For a
next batch the apps wait that long, if it is no more than a minute, and ask
again, up to eight times in all, and keep showing how far the matching is. Only
then, or when the server answers something else, do they say that matching
stopped and ask for the file again.

A finished preview of a long history is several megabytes. The app sends
`paged: true` beside `stepwise`, and the last batch then carries the first
2,000 rows only, with everything else a preview has. While the app has fewer
than `totalRows` it asks `GET /api/v1/me/imports/preview/{continuation}/rows`
with `from` set to how many it has. Rows are matched already, so a page takes
no turn, and an app that got no answer asks for it again, twice at most. After
the last page the file stays five minutes for that. If it is gone before (a
restart, or its place needed), the app says that matching stopped and asks for
the file again. A client that does not send `paged` gets all rows at once.

The commit is sent in slices of 250 rows. Every row is written on its own and
a repeat writes nothing, so an import interrupted half-way is finished by
importing the same file again.

### How much an import may hold

A file picked on its own may have 10 million characters, and a ZIP about 7 MB
that unpacks to 30 MB of the files that are read (see "A long history"). What
is read from them has an end too (`ImportLimits`, #518):

| What | At most |
|---|---|
| Rows of the files of one import together | 300,000 |
| Rows the import comes to, a line that is there twice counted once | 150,000 |
| Cells of one file | 5 million, 2 million of them filled |
| A JSON file | 2 million names, values and brackets |
| What the rows of one import carry in titles, episode names and ids | 30 million characters |
| A title or an episode name in a row | 512 characters; a longer one is cut |
| An IMDb id | 16 characters; a longer one is none, and the row is matched without it |
| A row's id | 255 characters, or 1,461 for a row of a list, which carries the list's name; a row under a longer one is left out and counted in the preview |
| An entry's `uuid` in a TV Time Out file | 64 characters; an entry under a longer one is a line of what could not be read |
| Lines of what could not be read | 50, each of 600 characters, and a last one that says how many more there are |
| Notes above the rows | 20, each of 600 characters |

Past either number of rows the message names 150,000: files with more lines
than are read have more than that too, and the import has one limit to tell.

The longest history anybody has described is a TV Time export of about 12 MB
with roughly 50,000 lines of 28 columns: six times its lines are read (an
export says a thing in more than one file), its cells if every one of them
were filled, and an import may come to three times its lines. A file past
these numbers is not read in part. The preview says so in one line, in the
words the apps use for a file too large to send: "That file is too large to
import: it has more than 150,000 rows." For a ZIP whose files have too much
together the line ends with what to do next: "If it holds more than one
export, import each on its own." Where one file of it has too many cells, the
line says "one of its files has" and stops there.

What an ordinary file notices of this: of the lines of what could not be read
it gets the first 50 and a count of the rest ("And 1,204 more like these."),
and a note that names a title quotes its first 80 characters. A title longer
than 512 characters is cut and an IMDb id longer than 16 is dropped, without a
line. In an import that runs in steps, the lines of what could not be
read come once, with the rows.
