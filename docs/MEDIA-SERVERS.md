# Connecting a media server

Watching an episode on your own Plex, Jellyfin or Emby server marks it watched
here, without anybody opening the app. All three work the same way, and this
page covers all three; [Trakt](TRAKT.md) is a different shape and has its own.

## How it works

Your server calls Watch Guru, not the other way round. Watch Guru issues a URL
with a secret in it, you paste that URL into your own server's settings, and
from then on it posts an event every time something plays, pauses or finishes.

That direction is the whole security argument. Watch Guru never holds a
password, a server token, or your server's address, so there is nothing stored
here that could be used to read your library. The connection carries exactly
one capability, and it points inward.

## Setting it up

In the app, open **Profile → Connect Plex / Jellyfin / Emby**. Copy the URL it
shows you — it is shown **once**, because only a hash of it is stored, the way
a password is. Lose it and you reconnect, which issues a new one and retires
the old.

| Server | Where to paste it | Notes |
|---|---|---|
| **Plex** | Settings → Webhooks → Add Webhook | Needs Plex Pass; webhooks are a Plex Pass feature |
| **Jellyfin** | Dashboard → Plugins → Webhook → Add Generic Destination | Install the Webhook plugin first, and tick **Playback Stop** and **Send All Properties**: without the second the plugin sends an empty message |
| **Emby** | Settings → Notifications → Add Notification → Webhooks | Needs Emby Premiere. Choose the playback events; either content type it offers works |

Then watch something. The app's connection screen shows when your server last
called and what came of it — an integration that silently stops is worse than
one that was never offered.

### Plex without Plex Pass: sign in with Plex

Plex only sends webhooks for Plex Pass subscribers. Everybody else can
**sign in with Plex** instead, which is what **Profile → Connect Plex** now
offers first; the webhook is one tap further in, under *Use a webhook instead*.

This is the opposite direction, and the trade is stated plainly in the app:

- You approve Watch Guru on plex.tv in your browser. Watch Guru never sees your
  Plex password; it holds the access token Plex issues, encrypted like the
  Trakt token, and signs it out at plex.tv when you disconnect or delete your
  account.
- When you open the app (at most every 30 minutes), once a night, and when
  you press *Sync now*, Watch Guru asks plex.tv which servers **you own**, and
  reads each one's history since the last run. *Full sync* reads the whole
  history again from the start, to fill in anything missed.
- When the catalogue provider gives no answer about a title, the sync stops
  there, says so on the connection, and carries on with the next sync. After
  24 hours (`watch-guru.plex.catalogue-wait`) the title is reported as not
  matched and the sync reads on, passing over whatever else it gets no answer
  for in that run. A server is read oldest first, so what is newer waits too;
  each server waits by itself.
- A sync only ever adds. It never unwatches an episode or film and never
  takes a title out of Watched; only you do that. What you unwatch here (an
  episode unmarked, a viewing deleted) is remembered, so no sync, not even a
  full one, brings it back; watching it again on Plex afterwards does count. The Undo
  offered right after a tick is not remembered: it only takes the tick back.
  The same for a title you dropped or put on hold: a viewing from before that
  is added to its history and leaves it there, a later one takes it up again.
  A full sync leaves what is already watched as it is instead of counting it
  again as a rewatch. Every other sync records a viewing once, however many
  sources report it: see [One viewing, recorded once](#one-viewing-recorded-once).
  Only your own account's viewing is read: on a server you own you are always
  account 1, and a Plex Home member or a friend you share with is not.
  Servers shared *with* you by friends cannot be read; Plex does not let a
  guest read a server's history.
- The server has to be reachable from the internet, which is Plex's
  **Remote Access** setting. Watch Guru tries the direct address first and
  Plex's relay second, and never a LAN address. It only calls https addresses
  under `plex.direct` that resolve to public IPs, and never follows a redirect,
  so a server's custom connection URLs cannot point this service at its own
  network.
- A viewing gets the same identity (`plex:<item>:<day>`) as the webhook gives
  it, so connecting both records each viewing once.
- History is read oldest first from where the last run stopped, up to 2,000
  viewings per server per run, so a long history arrives over a few runs
  without gaps. Each run may look up at most 25 titles the catalogue has never
  held; the rest are reported and picked up by later runs.
- Plex's sign-in has one weakness every app using it shares: whoever gets you
  to approve *their* plex.tv sign-in page gets your history. Only approve a
  sign-in you started yourself, and check the app shows your own Plex account
  under *Signed in as*.

#### Syncing the Plex Watchlist both ways

**Profile → Connect Plex → Sync Watchlist** keeps the Watchlist here and the
Plex account's own Watchlist (plex.tv's, not a server library) the same, in
both directions (#307). It follows exactly the rules of the Trakt switch, see
[TRAKT.md](TRAKT.md#syncing-the-watchlist-both-ways): off until you turn it
on, first run a union that removes nothing, then additions and removals
travel both ways, nothing watched ever goes back to the Watchlist, and a
mass removal on Plex is held back once. It runs after the history sync (app
open, nightly, *Sync now*), and also for an account that owns no server.

Plex-specific:

- Plex has no documented API for this. Watch Guru uses the one Plex's own
  apps use (`discover.provider.plex.tv`, as Overseerr, Jellyseerr and
  PlexTraktSync do): `library/sections/watchlist/all` to read, `actions/
  addToWatchlist` and `removeFromWatchlist` to write. If Plex changes it, the
  screen says the last sync did not work and nothing is removed.
- Plex names titles by its own id. Each one is looked up once
  (`library/metadata/<id>`, for its `tmdb://` id) and kept for everybody in
  `plex_discover_title`, so later syncs need no lookups. A title Plex knows
  no TMDB id for is reported and left out; it is never read as a removal.
- Adding a title to Plex searches Plex by name and takes the result whose
  metadata carries the same TMDB id (same year first); nothing is added by
  name alone. Up to 25 searches a run; the rest follow with later runs. A
  title Plex has no match for is remembered (`plex_discover_miss`) and not
  searched for again for two weeks.
- The whole list is read before anything is compared, and it must hold as
  many titles as Plex says it has; a list that cannot be read in full skips
  the run. Calls are paced a few a second.
- If Plex stops answering part way through writing, what was done is kept
  and the screen says the sync did not work; the next run carries on.
- *Sync now*, or turning the switch on, during a run queues one more run
  after it, so edits made meanwhile are sent too.
- Signing out of Plex turns the switch off and forgets the snapshot.

### Jellyfin and Emby need your username

Their webhook is configured once for the whole server by whoever administers
it, and it fires for **everybody** on that server, with nothing in the payload
saying whose webhook it is. The username is the only thing separating your
viewing from your housemate's, so connecting either of them asks for it and
refuses without it.

Plex is the exception: it says whose account played something, so it can be
connected without a name — though on a shared server it is still worth giving.

## What gets recorded, and what does not

- **Only a finished viewing.** Plex sends a `media.scrobble` at about 90% of
  the runtime; Jellyfin and Emby send a playback-stop that says it played to
  completion. A stop halfway through is somebody giving up, which is the
  opposite of watched, and a *start* would mark an episode watched for anybody
  who opened it and changed their mind a minute later.
- **Films and episodes only.** Music and photos come through the same webhook
  and are ignored.
- **Only your own viewing**, per the username rules above.
- **A repeat is not a duplicate.** A viewing is identified by the item's id on
  that server and the day you watched it, so a replayed or repeated delivery
  writes nothing the second time. The trade is deliberate: none of these
  servers sends a session id, so watching the same episode twice on one day is
  recorded once.
- **A title the catalogue has never held is fetched.** One metadata lookup per
  delivery, so starting a new series pulls it in rather than reporting it as
  unknown.
- **Anything that cannot be matched is reported, not dropped.** It shows on the
  connection with the reason — most often an episode the catalogue has not
  fetched yet, which opening the series once fixes.

An episode's own year and IMDb id are deliberately ignored, whichever server
sent them. A media server's `year` on an episode is that episode's air year —
Breaking Bad's *Ozymandias* says 2013, and the series began in 2008 — and its
IMDb id is the episode's, where this catalogue holds the series'. Both would
turn a good match into a wrong one.

## One viewing, recorded once

One evening can reach Watch Guru several times: from Plex, from Trakt because
Plex scrobbles there, from a file exported by another tracker, and from you
ticking the episode. Each source names a viewing in its own way, so what a
sync or an import brings is compared with what is already here for that
episode or film (#409).

**A linked service** (a webhook, a sync) reports viewings with a time, and
goes on reporting:

- **The same viewing, reported twice.** A viewing of the same episode or film
  within 12 hours of one already recorded is that viewing, whoever recorded
  it.
- **History about what is already marked.** When another source (you by hand,
  a file, another linked service) marked the episode or film watched here at
  or after the time now reported, the report is history about something
  already marked and adds nothing. People tick an episode after watching it,
  often days later, and a first sync replays years that were marked long ago
  under dates of their own. A viewing reported for a time *after* the mark was
  made is news, and counts as the rewatch it is.

**A file** is history, all of it, so it only fills gaps: a row adds a viewing
where no other source has one, whatever its date. See
[What is already here](IMPORT.md#what-is-already-here).

What you log by hand is recorded, with one exception: an episode you tick
within half a day of a linked service recording it is that viewing, since the
apps offer a tick only while the episode shows as unwatched. And one source's
own history keeps its rewatches: two viewings of an episode a year apart in Trakt are two
viewings here, and so are two entries in a Letterboxd diary.

So history from a second source fills gaps, as *Full sync* does. What that
gives up, and what else to know:

- **A rewatch that only the second source knows, and that is not news.** If a
  file has an episode in 2021 and Trakt has it again in 2024, and both are
  brought in today, the one brought in first stands. The same holds between
  two services: with a viewing recorded from Plex last year, a Trakt play from
  three years ago is left out, while one from last month counts. The two
  cannot be told apart from one viewing noted twice under different dates
  (ticked late, marked "on release day", shifted by a time zone), and doubled
  statistics are the worse mistake. A viewing you miss can be logged by hand.
- **The first source in decides the date.** An episode ticked by hand today
  keeps today's date when Trakt later reports the real evening.
- **A film logged by hand after a service recorded the evening counts twice**,
  because a film is logged with a date of your choosing. The other way round is
  one viewing.
- **Undo after such a tick takes back the service's viewing**, since there is
  no other. The episode is unwatched again, which is what Undo says.
- **Viewings doubled before this rule existed** stay until they are deleted
  (#508).

## Disconnecting

**Disconnect** retires the URL immediately; deliveries from then on are
rejected, including from a URL still pasted into your server. The connection's
history stays, because when it last worked is worth keeping. Reconnecting
issues a new URL and retires the old one, which is also the way out if you
pasted yours somewhere public.

## One caveat worth knowing

The secret is in the URL, because none of these servers sends headers of our
choosing or offers a signing secret of its own. Anything that logs full request
URLs — a proxy, a CDN, an access log — therefore logs a credential that can
write watch events into one account. It cannot read anything, and you can
retire it from the app at any time, but a deployment's logs should be treated
accordingly.

## Why not Netflix, Prime Video or Apple TV

They have no public API for viewing activity. Netflix retired theirs in 2014,
and none of the big subscription services offers a third party any way to ask
what you watched. The only ways in would be storing your password and
scraping, or an accessibility service that reads what other apps display —
both of which would mean this project holds credentials it has no business
holding, and neither survives the service changing its markup.

What those services do offer is an export you request yourself, and Watch Guru
already reads it: see [`IMPORT.md`](IMPORT.md). Re-importing is idempotent, so
doing it every few months costs one file and duplicates nothing. That is the
honest version of "connect Netflix", and it is the one that will still work
next year.

If you scrobble to [Trakt](TRAKT.md) from any of these, connecting Trakt
instead brings all of it in at once.
