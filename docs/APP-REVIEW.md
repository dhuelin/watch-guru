# App Review

What goes to Apple with a submission: the notes, the answers, the recording,
and what App Review said so far. Paste the texts from here, and check them
against the build that is being sent.

No sign-in details in this file: the repository is public. The demo account's
address and password go only into App Store Connect.

## History

| Date | Version | Result |
|---|---|---|
| 2 December 2026 | 1.0.0 | Rejected, guideline 2.1 (information needed): a recording on a real device and written answers ([#402](https://github.com/dhuelin/watch-guru/issues/402)) |

Add a line per submission, with the date, the build and the answer.

## Before submitting

In this order. The first three are needed once.

1. **Sign in with Apple key** set on Fly ([#547](https://github.com/dhuelin/watch-guru/issues/547),
   steps in [DEPLOYMENT.md](DEPLOYMENT.md#the-sign-in-with-apple-key-once)).
2. **Demo account** on the live server, made with *Continue with email*. Put
   about five series and five films in its library, with two series half
   watched so that Up Next is not empty, and create a Friends profile.
3. **Second account** with a Friends profile that anyone can follow and that
   shares what it watches. Mark something watched there, write one quiz, let
   the demo account follow it, and recommend one title to the demo account (for
   that it has to be followed first). It is what the reviewer reports and
   blocks, and what the recording shows.
4. **The release**: `dev` into `main`, which also publishes the privacy policy
   the notes rely on, then the version tag. The build comes from the tag, or
   from a later run of **Release iOS** on `main` (1.0.2: not build 158, its
   lists do not open, #717); builds from `dev` are for internal testing only
   and cannot be submitted.
5. In App Store Connect, open the rejected version and change its number to the
   one of the build (1.0.0 to 1.0.2). **Choose the new build first**.
   Then change **App Privacy** ([answers](APP-STORE-LISTING.md#app-privacy--answers-for-the-form)):
   the "no tracking" answers are refused while a build that has the tracking
   text is attached.
6. In AdMob, **Privacy & messaging → IDFA explainer** must not be published for
   the iOS app ([ADS.md](ADS.md#setting-up-admob-by-hand-once)).
7. **App Review Information**: tick *Sign-in required*, enter the demo account,
   the contact, and the [notes](#notes-for-the-reviewer). Attach the recording.
8. Send the [reply](#reply-to-guideline-21) in the thread of the rejection, then
   submit.

## Recording

Apple asks for a recording on a physical device that starts with the launch of
the app. About four minutes, one take, no sound needed.

**Prepare**

- The build that will be submitted, installed through TestFlight, on an iPhone
  with a current iOS. The recording is also the test on a real phone: stop if
  something looks wrong.
- Delete the app and install it again, so that nobody is signed in.
- A third email address that has no account yet. Its account is deleted at the
  end. The app mails a six-digit code to it: have the mail open on another
  device.
- Turn on a Focus, so that no private message shows up. The iPhone's language
  is English.
- Control Centre → Screen Recording. It is saved to Photos.

**Shots**

| # | Show | Tap |
|---|---|---|
| 1 | The launch | Start the recording on the Home Screen, then open Watch Guru |
| 2 | Making an account | *Continue with email* → *New here? Create an account* → address and a password you type yourself (a password iOS suggests stands there readable) → the code from the mail |
| 3 | Taste setup | *Get started*, choose *Both*, *Start swiping*, about five cards with the buttons, *Done*, *Go to Up Next* |
| 4 | Google's consent form | Appears by itself in Switzerland, the EEA and the UK. Answer it either way. No tracking prompt follows |
| 5 | Search and add | *Search* → a series that was not among the cards → open it → *Add to Watchlist* |
| 6 | Where to watch | Scroll a little: the streaming services on the same page |
| 7 | Progress | Further down, in the list of episodes, tap the circles of the first two |
| 8 | Up Next | *Home* → the series is there with its next episode → tick it. If the app offers notifications, answer *Not now* |
| 9 | Joining Friends | *Friends* → *Create your profile* → handle and name → *Read the guidelines*, back → switch on *I agree to the community guidelines* → *Create your profile* |
| 10 | Another person | In Friends search for the second account's @handle → open the profile → *Follow* |
| 11 | Reporting | On that profile **•••** → *Report* → choose a reason → *Send report* |
| 12 | Blocking | The app offers *Block* right after the report: tap it. (Also under **•••** → *Block*) |
| 13 | Quiz and its flag | Cancel the search → *Quizzes* → open one → **•••** → *Flag quiz* → *Cancel*. The ••• is there even while a spoiler warning shows |
| 14 | Deleting the account | *Profile* → the gear → scroll down → *Delete account* → confirm. The sign-in screen comes back |
| 15 | Signing in | *Continue with email* → the demo account → its library appears. Stop the recording |

**Afterwards**

- Cut the start and the end in Photos, and look for private things: the
  password must not be readable, no notifications, no other people's names.
- Close the report on the second account as in [MODERATION.md](MODERATION.md),
  so that the daily check stays empty.
- Sign in with the demo account once more to be sure that it still works.

## Notes for the reviewer

Under **App Review Information → Notes** (4000 characters at most). The demo
account goes into the two fields above the notes; `<HANDLE>` is the second
account's.

```
Watch Guru tracks the films and TV episodes you watch and shows which episode is next.

SIGN IN
Please use the demo account entered above: "Continue with email" on the first screen. Its library is filled. Sign in with Apple, Sign in with Google and "New here? Create an account" work too and create an account on first use.

WHAT TO TRY
- Home > Up Next: the next episode of every series you are watching. Tick it to mark it watched.
- Search: find any film or series, open it, "Add to Watchlist", mark episodes watched, see where it streams in your country.
- Profile > Statistics, and the whole history.
A screen recording on an iPhone is attached.

ADS AND TRACKING
This version shows no ads and does not track. It contains the Google Mobile Ads SDK for a later version, but the SDK is never started, and the App Tracking Transparency request is not reachable in this build, so you will not see the prompt. In the EEA, the UK and Switzerland, Google's consent form appears after the first sign-in: the app uses the answer for its usage statistics (Google Analytics for Firebase). It can be changed in Profile > Settings (gear) > Ad privacy settings.

ACCOUNT DELETION
Profile > Settings (gear) > Delete account, at the bottom. It deletes the account with its library and history at once. Please create a new account to try this, so that the demo account stays available.

FRIENDS (user-generated content)
Friends is optional. It starts in the Friends tab with "Create your profile" and needs agreement to the community guidelines:
https://watchguru.moonwiselabs.com/community-guidelines
To try it, search in Friends for @<HANDLE>, our second test account. The demo account follows it and has a recommendation from it.
People can follow each other, recommend a title to their followers with a short note, like what somebody watched, write multiple-choice quizzes, and share a list of titles or a profile page by link. There is no chat.
- Filter: names, handles, notes and quizzes are checked for offensive words when saved, and the texts of a shared list before others see them. Notes and quizzes cannot contain links.
- Report: the ... menu of a profile, of a recommendation, of a shared list, and of a quiz ("Flag quiz").
- Block: the ... menu of a profile, or of a quiz another user wrote.
- Reports are reviewed within 24 hours. Profiles that break the rules are hidden or removed from Friends.

OPTIONAL CONNECTIONS
Plex, Jellyfin, Emby and Trakt (Profile > Settings > Connections) need your own server or account. Nothing else depends on them.

Contact: support@moonwiselabs.com
```

## Reply to guideline 2.1

In the thread of the rejection. Put the recording in the attachment, and the
model and iOS version into the first answer.

```
Hello,

Thank you for the review. Here is the information you asked for. It refers to the new build of version 1.0.2.

1. Screen recording
Attached. It was made on a physical device (iPhone <MODEL>, iOS <VERSION>) and starts with the launch of the app. It shows creating an account with email, searching and adding a series, marking episodes watched, Up Next, agreeing to the community guidelines and creating a Friends profile, following, reporting and blocking another user, the flag for a quiz, deleting the account, and signing in with the demo account.

2. Purpose and audience
Watch Guru remembers which films and TV episodes you have watched and tells you which episode is next and where it streams in your country. It is for people who follow several series on several streaming services and lose track of where they are. The app does not play or sell video.

3. How to use the main features
The demo account is in App Review Information. Choose "Continue with email" on the first screen. The notes there list what to try: Up Next, Search, the title pages, Friends, and account deletion in Profile > Settings.

4. External services
- Our own server, hosted on Fly.io: accounts, libraries, Friends.
- TMDB (The Movie Database): titles, descriptions, pictures, and the streaming availability, which TMDB gets from JustWatch.
- Sign in with Apple and Sign in with Google, or email and password. Resend delivers the emails with the sign-up codes.
- Cloudflare: our website, with the privacy policy, the community guidelines and shared pages.
- Google Analytics for Firebase (usage statistics) and Firebase Crashlytics (crash reports).
- Google User Messaging Platform: the consent form. The Google Mobile Ads SDK is included but never started in this version: no ads and no tracking.
- Apple Push Notification service, if the user turns notifications on.
- Only if the user connects them: Trakt, Plex, Jellyfin, Emby.
The app uses no payment service, no AI service, and has no purchases.

5. Regional differences
The features are the same everywhere. The streaming services shown depend on the country chosen in Settings. Google's consent form appears only where the law requires it (for example the EEA, the UK and Switzerland). The app is available in English, German, Spanish, French and Brazilian Portuguese.

6. Regulated industry and third-party material
The app is not in a regulated industry. Titles, descriptions and pictures come from TMDB through its API; the app shows the TMDB notice on the sign-in screen and in Settings. It contains no films or episodes.

Contact: support@moonwiselabs.com

Kind regards
```
