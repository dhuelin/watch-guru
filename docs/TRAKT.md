# Connecting Trakt

Trakt is the integration worth having, and the reason has nothing to do with
Trakt itself: other people already solved the hard part. Anybody scrobbling
from Plex, Kodi, Infuse, a Jellyfin plugin or half a dozen apps already has
their viewing in Trakt, so one connection here picks up every source they use.

## How it works, and how it differs from Plex

[A media server](MEDIA-SERVERS.md) calls us and we hold nothing of theirs. Trakt is the other way
round: you authorise Watch Guru to read your history, and this service then
holds an access token belonging to your Trakt account.

That token is the first credential of somebody else's that this project has
ever stored, so it is stored the way one should be:

- **Sealed with AES-GCM** under a key that lives in the deployment's
  configuration, never in the database. A dump of the database, without the
  key, yields nothing usable.
- **Never sent to either app.** The OAuth exchange happens on the server.
  Sign-in uses PKCE (#556): the server makes a fresh code verifier for each
  authorisation and keeps it with the state, and only its S256 challenge goes
  on the link. The code and the state pass through the browser and the app's
  URL scheme; without the verifier, a code caught there cannot be exchanged.
  No client secret is needed (Trakt issues new applications none); one is
  sent with the token calls only if `WATCH_GURU_TRAKT_CLIENT_SECRET` is set.
- **Kept with which Trakt account it is for**, sealed in the same place, as
  Trakt's own id for the account. It is only compared when you connect again:
  the same account is read on from where it was; another one, or one Trakt did
  not name (as with a connection from before this was kept), has its history
  read from the start and its watchlist left alone until you turn that on
  again (#501).
- **Revoked at Trakt when you disconnect**, before it is deleted here — the
  other order would leave a live token at Trakt that nobody can revoke.
- **Authenticated as well as encrypted**, so a row somebody edited in the
  database fails to open rather than decrypting to something subtly different.
  Each row is also bound to its own reference, so a sealed token copied onto
  another user's row does not open there either.
- **Finished by the app, not the browser.** Trakt redirects to this service,
  which hands the code straight on to the app (`watchguru://trakt/callback`).
  The app completes the connection with its own session, and the server only
  accepts that for the account that started it. Otherwise somebody could start
  a connection on their own account, send the Trakt link to someone else, and
  have that person's history land in the sender's library once they approved.

## Setting it up

1. **Profile → Connect Trakt.** The app opens Trakt's sign-in page
   (auth.trakt.tv) in a browser rather than a web view, so you can see whose
   address bar you are typing a password into.
2. Approve. Trakt sends you straight back to the app, which finishes connecting.
3. History starts arriving within a couple of hours, or immediately if you tap
   **Sync now**.

The first sync brings the whole history, newest first, however long it is.
It is read in rounds rather than as one enormous read: a round reads up to
twenty pages of a hundred and looks up at most 25 titles that the catalogue
has never held, writes down how far it got, pauses a second and goes on, for
up to 200 rounds a run (`watch-guru.trakt.max-pages`, `page-size`,
`round-pause`, `max-rounds`). **Sync now** answers after the first round and
leaves the rest to a run in the background, which the screen shows as
syncing; the library fills from the most recent viewing backwards.

How the history is read, for whoever changes it (#410):

- **Backwards in time, not by page number.** Trakt gives history newest first
  and counts its pages from the newest entry, so "page 7" means something else
  as soon as a viewing is added or removed. The sync asks for the first page
  up to an instant (`end_at`) and moves that instant down. The instant asked
  for is one second past the oldest viewing read, so nothing is missed whether
  Trakt counts its upper limit in or out; what is read twice is recognised by
  its Trakt id.
- **Pages are counted only inside one second**, when more viewings share it
  than fit on a page (a whole series ticked at once), and only within one
  run: no page number is kept, and the next run reads such a second from its
  first page, so a viewing removed in between skips none. A second with more
  viewings in it than one run reads (400,000 as shipped) would never be read
  past.
- **The end is an empty page.** Trakt's own advice: its page counts are
  placeholders on some endpoints, and a page shorter than the limit need not
  be the last. So a sync that found anything, new or not, asks twice more to
  see that nothing is left. A page past the first that only repeats the one
  before counts as empty.
- **Two places are kept**, in `linked_streaming_account.last_sync_cursor`:
  where the next sync asks for what is new (a minute before the newest viewing
  read), and the older stretch that is still to read, if a run stopped
  part-way. A run that is cut off (a deploy, Trakt's rate limit) is carried on
  from there. The cursor is never later than a minute ago, so a viewing dated
  ahead of now cannot take it along. A link from before this (a bare instant
  in that column) reads the older part of its history once more, because
  those links read at most their newest 2,000 viewings; what they had is
  recognised and not written twice.
- **Titles by the provider's own id.** Trakt sends the TMDB id with a film and
  with a series, so one new to the catalogue is fetched outright. An id TMDB
  no longer has gives way to the IMDb id, or to name and year.
- **Out of lookups** a round stops at the first title it could not look up,
  and the next round reads from there. One budget a round, not one a viewing.
- **The catalogue provider down** is not "this title does not exist". The
  sync stops at the first viewing whose title could not be looked up because
  the provider said nothing about it (no connection, a time-out, an answer
  that broke off, a 429, a 5xx, this deployment's token refused), says so on
  the connection, and tries again with the next sync. What is newer has been
  read by then, and new viewings keep arriving; only what is older waits.
  After 24 hours (`watch-guru.trakt.catalogue-wait`) the title is reported as
  not matched and the sync reads on; the last five titles given up are
  remembered, so one of them met again further down is not waited for a
  second time. Each title has its own 24 hours: a provider that is down for
  days costs one title a day. An answer about the title (a 404) is reported
  at once and not waited for.
- **Limits** (Trakt's rate-limiting and pagination pages, read December
  2026): at most 250 entries a page, whatever is asked for, and 500 reads per
  person in five minutes. A round is at most twenty reads. When Trakt answers
  429 the run ends where it is, nothing is said on the connection, and the
  next sync carries on from the place the last round kept.

## What gets recorded

- **Films and episodes.** Trakt's `scrobble`, `checkin` and `watch` actions all
  mean the same thing — it was watched — and differ only in how it was
  recorded.
- **Matched by IMDb id where there is one.** Trakt carries the film's own id
  and, for an episode, the *show's*, which is exactly what this catalogue holds.
  That makes a match exact rather than a guess from a name and a year.
- **What you set aside stays there.** Viewings from before you dropped a title
  or put it on hold are added to its history and leave it there; a later one
  takes it up again.
- **Every viewing, including rewatches.** A viewing is identified by Trakt's own
  history id, which is unique for ever, so re-reading an overlapping window
  writes nothing twice while a genuine second viewing still counts. Two plays
  of one episode or film within 12 hours of each other are one viewing: two
  scrobblers on one Trakt account produce exactly that.
- **Not what is already here.** A viewing that Plex reported the same evening,
  or an episode you ticked by hand or imported before Trakt's history reached
  it, is not written a second time as a rewatch. The rule is in
  [One viewing, recorded once](MEDIA-SERVERS.md#one-viewing-recorded-once).
- **Nothing is guessed at.** A title this catalogue has never held is looked up
  once with the metadata provider, and if it still cannot be placed it is named
  on the connection rather than dropped. If the provider cannot be reached,
  the sync waits for it (see above) instead of calling the title unknown.

## Syncing the Watchlist both ways

**Profile → Connect Trakt → Sync Watchlist** keeps the Watchlist here and the
Trakt watchlist the same, in both directions (#305). It is off until you turn
it on, because it writes to your Trakt account. Turning it on starts the first
sync in the background; the screen shows it running until it is done. After
that it runs with every Trakt sync
(the schedule and *Sync now*), after the history, so anything watched on Trakt
is already Watching or Watched here when the lists are compared.

- **Turning it on adds and never removes.** Whatever is on one list and not the
  other is added to the other side.
- **After that, changes travel both ways.** Each run compares both lists with
  the titles both sides agreed on last time (the snapshot), which is what tells
  an addition on one side from a removal on the other.
- **Add beats remove.** A title removed on one side and added again on the
  other since the last sync stays on both.
- **Never downgrades.** A title you are watching, have watched, put on hold or
  dropped is never put back on the Watchlist. Starting or finishing a title
  takes it off the Trakt watchlist, as Trakt does itself for what it sees
  watched.
- **Mass-removal guard**, judged for films and series apart (Trakt sends them
  separately). When Trakt's list comes back empty (with two or more titles
  agreed), or with most of ten or more agreed titles of a kind gone, nothing is
  removed here that run and the screen says so. If a run at least ten minutes
  later sees the same, the removals go through, so a list cleared on purpose
  is still followed.
- **Titles already watched here stay on Trakt.** A title that is Watching or
  Watched here and sits on the Trakt watchlist was never agreed on, so the sync
  leaves it there; only titles that leave the Watchlist here are taken off
  Trakt.
- **Full Trakt watchlist.** Free Trakt accounts have a capped watchlist. When
  Trakt refuses (HTTP 420), the screen says so and the Watchlist here stays as
  it is. Removals are sent before additions, so they make room first.
- **Trakt's write limit.** Trakt allows one write a second; the sync waits
  between writes, and on a 429 waits as long as Trakt asks and tries once more.
- **One run at a time.** A Trakt sync (history, then Watchlist) never runs
  twice at once for the same connection, whoever asks: the schedule, *Sync
  now* or the switch. Turning the switch on, or tapping *Sync now*, while a
  run is going queues one more run right after it, with a fresh token, so
  edits made after that run read the Watchlist are sent too. *Sync now* then
  answers `running: true` with empty counts, and the apps follow the run
  through the status (switch on or off) until it ends. A run that finds the switch
  turned off (or Trakt disconnected) while it worked writes nothing more to
  Trakt and drops its result. The status says `running` while a run is going,
  which is what the apps' "Syncing" shows. The lock is per process, which is
  enough while the API runs on one machine.
- **Confirming a held-back removal** needs a run at least ten minutes after
  the one that held it back, so a bad read repeated seconds later does not
  count.
- **Re-adds on Trakt within five minutes of a sync** are not told apart from
  titles the sync itself pushed (a margin for Trakt's clock), so removing such
  a title here also removes it there.
- Matched by TMDB id, which Trakt carries; seasons and episodes on a Trakt
  watchlist are left alone. Up to 25 titles new to the catalogue are added per
  run, the rest with the next ones.
- Disconnecting Trakt turns the switch off and forgets the snapshot, so a
  reconnect (possibly to another Trakt account) writes nothing until it is
  turned on again.

## When it stops working

**Profile → Connect Trakt** shows when the last sync ran and what it did.
Trakt's authorisations expire, and a token that can no longer be renewed shows
as *Trakt access has expired* with a Connect button — reconnecting keeps the
cursor, so it resumes rather than re-reading everything.

*There is more history to read; the next sync carries on* means a run used all
its rounds (200) on a very long history. It is not shown after **Sync now**'s
own first round, when the rest is being read in the background at that
moment. *The catalogue could not be reached for …* means the sync is waiting
at that title, as described under Setting it up; nothing needs doing.

Anybody who connected before Trakt moved its sign-in sees this once: Trakt's
guide says "Refresh tokens issued before the recent authentication migration
can no longer be exchanged", so their next renewal is refused (`invalid_grant`,
"session not found") and they connect again.

## What this needs from a deployment

Two settings, both in [`DEPLOYMENT.md`](DEPLOYMENT.md):

- `WATCH_GURU_TRAKT_CLIENT_ID` from a free Trakt application registration
  ([My Apps](https://developer.trakt.tv/apps)), whose redirect URI must be
  `<public base url>/api/v1/streaming/trakt/callback`.
  `WATCH_GURU_TRAKT_CLIENT_SECRET` is optional: sign-in uses PKCE, and Trakt
  gives a secret only when asked for one in the Production access request.
- `WATCH_GURU_CREDENTIALS_SECRET`, the key that seals the tokens.

### What Trakt asks of the application

From Trakt's announcement of 19 October 2026
([trakt-api discussion 1031](https://github.com/trakt/trakt-api/discussions/1031))
and its [OAuth guide](https://developer.trakt.tv/docs/authentication-oauth),
read on 26 December 2026:

- **A linked GitHub account, by 1 January 2027.** The owner of the Trakt
  application links one under My Apps. Without it the application becomes
  unapproved: its users are logged out of Trakt here and cannot connect again
  until it is linked.
- **Sign-in through `auth.trakt.tv`, by 1 February 2027.** Every OAuth route
  (the page the user approves on, `/oauth/token` for the exchange and the
  renewal, `/oauth/revoke`) is on `https://auth.trakt.tv`; the data calls stay
  on `https://api.trakt.tv`. The server uses both since #489. All three
  addresses are settings (`WATCH_GURU_TRAKT_AUTHORIZE_URL`,
  `WATCH_GURU_TRAKT_AUTH_BASE_URL`, `WATCH_GURU_TRAKT_BASE_URL`), so a later
  move needs no release.
- **PKCE** is Trakt's way to sign users in ([PKCE guide](https://developer.trakt.tv/docs/pkce),
  read 29 December 2026): "Apps get no Client Secret by default", and a secret
  is only issued when asked for in the Production access request, after a
  person at Trakt reviews it. Since #556 the server signs in with PKCE (S256)
  and needs no secret: the verifier is made and kept on the server, the
  challenge goes on the authorisation link, the verifier with the exchange.
  Renewal and revoke send the client id (and the secret only if one is set).
  **Checked against Trakt on 29 December 2026** with the owner's account and
  Watch Guru's own (secret-less, Development) application, from a page on
  auth.trakt.tv: the PKCE exchange answered 200 with a 7-day access token and
  a refresh token (scope `public offline_access`); renewing with only the
  client id answered 200 with a new pair; revoking with only the client id
  answered 200, and the revoked token then got 401 from `api.trakt.tv`. The
  access token from before the renewal still answered 200 afterwards, so a
  renewal does not end the old token at once (it runs out on its own).
  Trakt's PKCE step says "Do not send a client_secret" with the exchange. If a
  secret is ever set, check the first connection after that; should Trakt
  refuse it, leave the secret off an exchange that carries a verifier.
- **Development or Production.** From Trakt's page on creating an app: "Every
  app starts as a Development app: you and up to 16 people you invite can sign
  in". Anybody else can connect only once the application has Production
  access, which the owner requests under My Apps. Production has a Client ID
  of its own, so `WATCH_GURU_TRAKT_CLIENT_ID` and `_SECRET` change when it is
  granted. "Production apps don't accept localhost or custom app schemes" as
  redirect URIs; the one used here is an https address on the API.
- **A `User-Agent` that names the application.** The server sends
  `WatchGuru-Server/<n>` with the web page's address.
- Trakt limits how many community apps one account can connect. What somebody
  at that limit sees is not documented.

State of Watch Guru's application, checked 29 December 2026: owned by the
project owner's Trakt account, GitHub account linked and verified, a
Development application (no Production access yet), no client secret, redirect
URI `https://watch-guru-api.fly.dev/api/v1/streaming/trakt/callback`. The
public notice Trakt asks for before Production ("uses Trakt but is not
endorsed or certified by Trakt") is in the privacy policy, under "Who else
sees it".

### Renewal

An access token is "valid for 7 days" and each renewal issues a new refresh
token, spending the old one. The server renews from six hours before the end,
which leaves several syncs to get it done, and writes the new pair down before
using it (three attempts, since no other copy exists).

What a failed renewal shows as depends on what Trakt said:

| Trakt's answer | Shown on the link | What happens next |
|---|---|---|
| `invalid_grant`, or a 401 that names no error | *Trakt access has expired* | The user connects again. |
| No answer, 408, 429, a 5xx, or an answer that cannot be read | *Trakt could not be reached*, and only once the token in hand has ended; until then the sync runs with it | The next sync asks again. |
| Any other refusal (`invalid_client`, `invalid_request`, 403) | As the row above | Logged at ERROR with what to check: the client id (and secret, if set), the registered redirect URI, whether the application is still approved. Reconnecting would not help, so nobody is asked to. |

### Rotating the key

Every row records which key sealed it, and a key can be retired without
anybody having to reconnect:

1. Generate a new key and give it a new id: set `WATCH_GURU_CREDENTIALS_SECRET`
   to it and `WATCH_GURU_CREDENTIALS_KEY_ID` to, say, `2026-11`.
2. Move the old pair into `WATCH_GURU_CREDENTIALS_RETIRED_KEYS` as
   `<old id>:<old base64>` (comma-separate several). Deploy.
3. At startup, and daily after that, every row still under a retired key is
   resealed under the new one. The log says how many were moved, and how many
   could not be opened with any configured key.
4. Once a startup logs nothing to move, drop the retired key.

The same startup pass moved rows written before October 2026 onto the current
format, which binds each sealed token to its row.

Without the first pair, connecting Trakt is refused up front with a message
saying so — rather than after the user has already approved, which is the worst
possible place to discover a server is not configured. Without the key, it is
refused for the same reason: a token that cannot be stored safely is not stored
at all.
