---
title: Watch Guru — Privacy Policy
---

# Watch Guru — Privacy Policy

**Last updated: 31 December 2026**

<!--
Published at https://watchguru.moonwiselabs.com/privacy (website/, #99;
regenerate with `cd website && node tools/build-pages.js`), which is the URL
for Google Play, the Play Data safety form, App Store Connect and the OAuth
consent screen. The old https://dhuelin.github.io/watch-guru/PRIVACY.html
forwards there (docs/PRIVACY.html), so earlier builds and forms keep working.
This note is a comment so that it stays out of the published policy.
-->

Watch Guru keeps a record of what you have watched. This policy describes what
that means for your data: what is collected, why, who else sees it, and how to
get rid of it.

The service is operated by **Moonwise Labs**, also known as **Huelin.dev**
(Denis Huelin, Chamerstrasse 4, 6343 Rotkreuz, Switzerland).
Contact: **support@moonwiselabs.com**.

## The short version

- Your viewing history, your account, and nothing else.
- If you join Friends, other users see the name and @handle you choose there,
  and who you follow. They see what you watch only if you turn on sharing,
  and then only the people who follow you.
- The app is free and paid for by one small banner ad from Google AdMob.
  **The iPhone and iPad app shows no ads at the moment and does not track you.**
  Where ads are shown, Google, not Watch Guru, runs them, and it never receives
  your account, your email or what you watch.
- Where the law requires it (the EEA, the UK, Switzerland) you are asked before
  ads are personalised, and you can change your answer at any time in
  **Settings → Ad privacy settings**.
- Usage statistics (which screens are opened, how often an episode
  is marked) through Google Analytics for Firebase, so we can see what to
  improve. Where the law requires it, only if you agree on the same consent
  form as the ads. Never linked to your account or used for advertising.
- Crash reports through Firebase Crashlytics, so crashes can be fixed: what
  went wrong, the app version and the device model, never your account or what
  you watch. You can turn them off in **Settings → Share crash reports**.
- No precise location, no contacts.
- Watch Guru does not sell your data, and what you watch is never used for
  advertising.
- You can delete your account, and everything in it, from inside the app.

## What is collected

**Account details, from your sign-in provider.** When you sign in with Google
or Apple, Watch Guru receives your email address, your display name, and an
identifier for your account with that provider. It never receives your
password for Google or Apple. If you sign in with Apple, the service also
keeps a token Apple issues for that sign-in, encrypted the same way as the
Trakt token described below, and uses it only to end the sign-in at Apple when
you delete your account.

**Your email address and password, if you sign up with them.** Watch Guru
stores your email address and a one-way hash of your password (bcrypt), never
the password itself, so nobody at Watch Guru can read it. To check that the
address is yours, and when you ask to reset your password, the service mails
you a six-digit code; the code is kept only as a hash and is deleted once
used, or within a day. How many codes were sent to an address, and how many
wrong passwords were tried for it, is kept for up to two days with a hash of
that address, and of that address together with the network address that
asked. How many wrong passwords came from one network address is kept for as
long, with a hash of that network address. This is so that guessing can be
stopped. After a password was reset with a
mailed code, the address gets a mail saying so.

**Your settings.** Your country (two letters, used to work out which streaming
services carry a title where you are), your language, and your time zone.

**What you watch.** The films and episodes you mark as watched and when, your
watchlist, your ratings, and the status you give a title — watching, finished,
on hold, dropped. This is the substance of the app; without it there is nothing
to show you.

**Your taste, if you use the taste setup.** When you swipe through titles to
set up your library, the service stores your answer for each title (seen it,
want it, not interested, or don't know), when you gave it, the title's genres, and
how often you have said "not interested" to it, along with whether you prefer
films, series or both and the genres you picked. It uses these only to choose
which titles to show you next and to keep a title you turned down away for a
while (never for good, and never from search). Nobody else sees them.

**A notification token, if you turn notifications on.** An identifier issued by
Apple or Google so that a new-episode notice can reach your device. It identifies the
installation, not you, and it is deleted when you turn notifications off or
sign out. Up to Android 12, Android has notifications on for every app from the
start, so there it is issued when you sign in, until you turn them off.

**Connections you set up yourself.** If you connect a media server (Plex,
Jellyfin, Emby) the service stores the webhook address it calls, which is
secret and should be treated as one. If you connect Trakt, the service stores
an access token for your Trakt account and Trakt's id for that account, both
encrypted with AES-GCM under a key held in the server's configuration and not
in its database. The id tells the service whether you connect the same account
again. If you sign in with Plex, the
service stores the access token Plex issues the same way, and uses it only to
list the Plex servers you own and read your own viewing history on them.

**What you type into search.** It is sent to the service and passed on to TMDB
to find matching titles, without your identity. It is not stored: the service
keeps it in memory for at most a minute, keyed by the words alone, so that
repeated keystrokes do not repeat the request. The app keeps your last eight
searches on your device only, to offer them again; you can clear them, and
signing out deletes them.

**Friends, only if you join it.** A profile you create yourself: a @handle, a
name (which does not have to be your real one, and is never taken from your
sign-in), and who may follow you. The service stores who you follow, who
follows you, follow requests, the people you block, when you agreed to the
community guidelines, the titles you recommend to your followers with any
note you add, and any report you file — the reason you chose, the note you
wrote, the handle and name of the profile as it was when you reported it, and,
when you report a recommendation or a quiz, what it said. If you write a quiz, the
service stores its questions and answers, and it is shown to other people in
Friends with your name and @handle. If a moderator acts on a report about you, the service records that
(hidden or removed from Friends) against your account, so that it still
applies if you delete your profile and make a new one.

**Quizzes.** When you take a quiz — Watch Guru's own, which anybody signed in
can take, or one somebody wrote — the service stores the score of your first
go and when you took it. It is not shown to anyone else as yours: a quiz shows
only how many people took it and their average. If you rate a quiz (stars,
and how hard it felt), your rating is stored and counted in the quiz's average,
never shown as yours. If you flag a quiz or a question, the flag (its reason,
your optional note and when) is stored with your account so that one person
can't flag the same thing twice; the quiz's author sees how many players
flagged what and why, never who. To warn you about spoilers, a quiz is compared
with what you have marked watched of that title; nothing about that leaves your
account.

**Ordinary server logs.** Requests to the API are logged with their time, path
and outcome, for diagnosing faults and detecting abuse.

**Our website.** When somebody follows a link to get the app, the website
counts it: where the link stood (a shared card, a profile page, a title, a
list, an invitation), the kind of phone and the country. It sets no cookie, and
stores no IP address and nothing that could recognise a visitor. Cloudflare, which runs the
website, keeps these counts for three months.

## Advertising

Watch Guru is free, and a small banner from **Google AdMob** along the bottom
of the screen pays for it. **At the moment the iPhone and iPad app shows no
ads:** Google's ads software in it is not started, the app does not ask to
track you, and your advertising identifier is not used. What this section says
about iPhone and iPad applies only once a later version shows ads.

The banner is loaded by Google's software inside the
app, which talks to Google directly. Watch Guru's own server is not involved
and sends Google nothing: not your account, your email, your name, or anything
you watch, search or rate.

What Google's software collects to show and measure ads, according to Google:
your IP address (from which it estimates an approximate location), your
device's advertising identifier (on Android the advertising ID, which you can
reset or delete in Android's settings; on iPhone and iPad only if you allow
tracking), the app set ID, which ads were shown and tapped, and diagnostic
information about how ads load and perform. Google uses this to deliver ads,
measure them, limit how often you see the same one, and prevent fraud, and
where you allow it, to personalise them. Google handles this as an independent
controller under its own policy:
[How Google uses information from sites or apps that use its services](https://policies.google.com/technologies/partner-sites).

**Your choice.** In the EEA, the UK and Switzerland the app asks, with Google's
consent form, before any ad is requested, and you can change your answer at any
time in **Settings → Ad privacy settings**. If you decline, Google may still
show non-personalised or limited ads, which do not use your past activity to
choose the ad. On iPhone and iPad, iOS also asks whether the app may use your
advertising identifier for tracking; if you say no, it is not used, and you see
the same number of ads. You can change that later in iOS Settings → Privacy &
Security → Tracking.

## Usage statistics

To see which parts of the app are used and what to improve, the app counts
how it is used with **Google Analytics for Firebase**: which screens are
opened, and how often things like adding a title, marking an episode watched,
taking a quiz or following someone happen. It records *that* something
happened, never which title, which episode, what you searched or who you
followed. Along with that, Google's software records the device model,
operating system and app version, an approximate location it derives from
your IP address (Google does not store the IP address itself), and a random
identifier for this installation of the app.

It is **not** linked to your Watch Guru account: no account id, email or
name is sent, and the identifier is reset when you sign out. It is not used
for advertising: the advertising identifier is not collected for it, it is
not linked to Google's advertising products, and personalised advertising is
switched off for it.

**Your choice.** In the EEA, the UK and Switzerland, statistics are collected
only if you agree, on Google's consent form that also covers the ads, to
"Store and/or access information on a device"; you can change your answer at
any time in **Settings → Ad privacy settings**, and collection stops at once if
you withdraw it. Elsewhere they are collected without asking. Google processes
this data on our behalf, as described in
[Safeguarding your data](https://support.google.com/analytics/answer/6004245),
and keeps it for 2 months, after which only aggregated reports remain. Google
may process it in the United States, under the EU–US Data Privacy Framework
and the standard contractual clauses in its data processing terms.

**Totals from our own database.** Separately from Google's statistics, and for
every account, the service counts in its own database how many accounts sign
up, open the app and log something themselves each week. Only these totals,
never anything about one person, are copied to our own private dashboard,
which runs at Cloudflare. They stay there after an account is deleted, because
they no longer belong to anyone. We do this on the basis of our legitimate
interest in knowing whether the app is useful.

## Crash reports

When the app crashes, or the server sends an answer the app cannot use, the
app sends a report through **Firebase Crashlytics** so the fault can be found
and fixed. A report holds where in the app's code it went wrong, the app
version, the device model, operating system, free memory and disk, whether the
app was in the foreground, and a random identifier for this installation of
the app; Google receives the IP address the report comes from. If you allowed
usage statistics, it also lists the screens you opened just before the crash.
It does **not** hold your account id, email, name, anything you typed, or
which titles you watch.

Crash reports are on by default because they hold nothing that identifies you
directly and are needed to keep the app working; you can turn them off at any time in
**Settings → Share crash reports**, which also deletes any report not yet sent.
Google processes them on our behalf and keeps them for 90 days, as described
in [Firebase privacy and security](https://firebase.google.com/support/privacy).

## Support mails and diagnostics

**Settings → Help & feedback** opens your own mail app with a message to
support@moonwiselabs.com. Below your text it adds the app version, the
operating system and the device model; you can delete them before sending.
Nothing is sent unless you send the mail yourself.

**Settings → Diagnostics** (in test builds, or after tapping the version seven
times) shows how the app is set up on this device: versions, language and
time zone, whether the server answers, your account number, region and
time zone, which
permissions and privacy choices are on, the state of your connections and the
last 50 requests the app made (method, path and answer, with other people's
names and any secret in a path masked). It stays on your device. Only if you
choose **Send to support** does it go into a mail you send yourself, and we
use it only to answer you. It never holds your sign-in, your email, the titles
you watch or the names of your media servers.

## What is not collected

No location beyond the approximate one Google's software estimates from your
IP address. No contacts, photos, calendar, or files. No microphone or camera.
The only third-party libraries that send anything are Google's ads, consent,
analytics and crash-reporting libraries (the Android build's dependencies are
listed in `android/app/build.gradle.kts`). Nothing you watch is used to target
advertising.

## Who else sees it

**TMDB** supplies the catalogue — titles, artwork, episodes, and which
streaming services carry what. The server asks TMDB about *titles*, including
the words you type into search. It does not send your identity, your account,
or your history, so TMDB cannot see who asked or what you watched.

**Trakt**, only if you connect it, and only your own account there. The
connection reads your Trakt history into Watch Guru. Watch Guru uses Trakt but
is not endorsed or certified by Trakt.

**Plex**, only if you sign in with Plex, and only your own account there. The
service asks plex.tv which servers you own and reads your own viewing history
from them; it does not read anybody else's history on those servers.

**Other Watch Guru users, only if you join Friends**, and only what the
setting you chose allows: your @handle, your name, how many people follow you
and whom you follow, and — to people allowed to see them — those lists
themselves. With "only me" nobody else sees any of it.

**A title you recommend**, and the note you add, is seen only by the followers
you send it to, with your name and @handle. You can only send one to someone
who follows you. Dismissing it takes it out of their list (the service keeps
a note that it was sent, so the same title is not sent to them again); it is
deleted when either of you leaves Friends, one of you blocks the other, or
either account is deleted. If they report it, what it said is kept with the
report, as with a reported profile, even after it is deleted.

**What you watch, only if you turn on "Share what I watch"** (off unless you
switch it on). The people who follow you then see the films and episodes you
watch from that moment on, with when you watched them, for 30 days. If your
profile lets anyone follow you, that means anyone who chooses to; with
"approved followers" only those you accepted. Nothing watched before you
turned it on is shared, even if it reaches the service later (as a first Trakt
sync brings in your past history), nor anything brought in by a file import,
nor adult titles. Turning it off stops it at once. Your library, ratings,
notes and the rest of your history are never shown to other users. Someone you block
sees nothing of you in the app, and a person you report is not told who reported them.

**Your web page, only if you turn on "Show my profile on the web"** (off
unless you switch it on; not possible with "only me"). Anyone with the link,
search engines included, can then see a page with your Friends name and
@handle, your favourite four (never adult titles), and your totals: hours
watched in the past 12 months, films, episodes and your current streak. What
you watched recently appears there too only if "Share what I watch" is on and
your profile lets anyone follow you, under the same rules as above, with the
day but not the time. Your account name, email and the rest of your history
are never on it. Like anyone, people you blocked can open it. Turning it off,
choosing "only me", leaving Friends or a moderator hiding your profile takes
the page down at once; copies a browser or our page server already holds can
stay for up to five minutes, and copies search engines or web archives made
before then are theirs to remove.

**A list you share**, only while you share it: its name, description, titles
and your notes on them, and, if you have a Friends profile, your Friends name
and @handle, are seen by anyone signed in to Watch Guru who has its link.
Lists are private until you share one. Stopping sharing makes the old link
stop working for good; sharing again makes a new one. Someone you block, or
who blocked you, cannot open it.

**Google (AdMob)**, for the ads, as described under Advertising above. It
receives what its ads software collects on your device, never anything from
your Watch Guru account.

**Google (Firebase)**, for the usage statistics and crash reports described above, as a
processor working on our behalf. For these it never receives anything from your
Watch Guru account.

**Apple and Google, to deliver notifications**, only while you have them turned
on: Apple for an iPhone or iPad, Google (Firebase Cloud Messaging) for an
Android phone. Each receives your notification token and what the notification
says: the series and episode, and the address of its picture.

**Resend**, which delivers the sign-up and password-reset mails, as a
processor working on our behalf. It receives your email address and the
mail itself (the code), and nothing else from your account.

**Your hosting and infrastructure providers**, in the ordinary way any online
service's provider handles data passing through it.

That is the complete list. Nothing is sold. Your account and what you watch
are not shared with a data broker, an advertising network, or anyone else's
marketing; the only advertising network involved is Google's, and it sees
only what its own software collects for the banner.

## Where it is kept, and for how long

Data is held in the service's own PostgreSQL database for as long as your
account exists. Delete your account and it goes with it. What Google keeps for
the usage statistics (2 months) and crash reports (90 days) is described in
those sections.

## Deleting your account and your data

In the app: **Settings → Delete account** (Settings is the gear in Profile). This removes your account record,
your watchlist, your entire viewing history, your ratings, your lists, your taste answers and preferences, your notification
tokens, and any connection you had set up. Trakt and Plex tokens are revoked
with the provider before they are deleted here, so disconnecting at Trakt or Plex
does not depend on you remembering to do it separately.

If you signed in with Apple, Watch Guru also asks Apple to end that sign-in, so
that the app leaves the list under **Settings → your name → Sign in with
Apple**. That does not always work: not if you last signed in with an older
version of the app, if you have changed your Apple password since, or if Apple
cannot be reached at that moment. If Watch Guru is still on the list
afterwards, you can remove it there yourself, or without an Apple device at
[account.apple.com](https://account.apple.com).

To stop taking part in Friends without deleting your account: **Friends → ⋯ →
Delete Friends profile**. Your profile, followers and follows are deleted at
once, and so are the recommendations you sent and received and the quizzes you wrote (with everybody's scores on them); your library and history stay, and so do the people you blocked and any
moderator's decision about you, so that leaving and returning is not a way
around either. People who had blocked you keep seeing the handle and name your
profile had when you left, on their own blocked list only, so that they can
still undo the block; it goes when they unblock you or either account is
deleted.

Deleting your account removes the Friends profile with everything else,
including blocks and any moderator's decision, with two exceptions that stop
deleting from being a way around a decision. If a moderator had banned you from
Friends, a SHA-256 hash of the Apple or Google sign-in ID you last used is kept,
with the date of the ban and nothing else, so that signing in again with the
same ID does not lift the ban. It is a pseudonymised identifier: it does not
contain your ID, but it lets us recognise that same sign-in when it comes back.
It counts until the ban is lifted, and at most two years after the ban, and is
deleted soon after that; to
appeal, write to **support@moonwiselabs.com**. Your Friends handle is held for 14 days
(together with the internal number of the deleted account), so nobody else can
take it and pass for you; then it is released and deleted soon after.
Reports are kept without the
account they were linked to: one you filed, because what it points at may
still need dealing with, and one about you, holding only the handle and name
your profile showed when it was reported, because it is the record of what
was reported and decided.

It is immediate and it cannot be undone. There is no grace period and no
archived copy; backups age out on the hosting provider's own schedule.

If you cannot reach the app — you have lost the device, or you cannot sign in —
write to **support@moonwiselabs.com** from the email address on the account and ask for it
to be deleted.

## Children

Watch Guru is not directed at children and does not knowingly collect anything
from a child under 13 (or the equivalent age in your country).

## Your rights

Depending on where you live, you may have the right to see a copy of your data,
correct it, have it deleted, or object to how it is handled. Deletion is built
into the app, and so is a copy: **Settings → Export my data** makes a ZIP file
with your account details, viewing history, episodes, library, lists,
favourites, taste answers, the titles you recommended, the quizzes you wrote
and the handles you follow or that follow you, as
CSV files that Watch Guru and other apps can import. For anything else, write
to **support@moonwiselabs.com**.

If you are in the EU or the UK: the lawful basis for handling your account and
viewing history is performance of the contract between you and the service —
it is the service. For server logs, and for reports, blocks (including the
handle and name kept on a blocked list after you leave Friends), a ban kept after
an account is deleted and a released handle's 14-day hold in Friends, it is
legitimate interest in keeping the service working, safe and unabused, which
you may object to by writing to support. For
personalised ads, and for usage statistics in the EEA, the UK and Switzerland,
it is your consent, which you can withdraw in **Settings → Ad privacy
settings**. (Outside the EEA, the UK and Switzerland, usage statistics rest
on legitimate interest in improving the app.) For crash reports, it is
legitimate interest in keeping the app working, which you can object to by
turning off **Settings → Share crash reports**. You may complain to your national data protection
authority.

## Changes

If this policy changes in a way that affects you, the date at the top changes
and the app says so before the change takes effect.
