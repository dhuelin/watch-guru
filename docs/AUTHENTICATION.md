# Authentication

Sign in with Apple and Google, validated by the backend as an OIDC resource
server. The apps obtain an ID token from the platform and send it as a bearer
token; the backend verifies it and resolves it to an account.

## The flow

```
  App                          Apple / Google                Watch Guru API
   │                                 │                             │
   │  1. Sign in (platform SDK)      │                             │
   ├────────────────────────────────>│                             │
   │  2. ID token (JWT)              │                             │
   │<────────────────────────────────┤                             │
   │                                 │                             │
   │  3. POST /api/v1/auth/session { providerToken }               │
   ├──────────────────────────────────────────────────────────────>│
   │                                 │   4. Fetch JWKS (first use, │
   │                                 │<─────── then cached) ───────┤
   │  5. { accessToken, refreshToken }                             │
   │<──────────────────────────────────────────────────────────────┤
   │                                 │                             │
   │  6. Every request, Authorization: Bearer <accessToken>        │
   ├──────────────────────────────────────────────────────────────>│
   │                                 │                             │
   │  7. On expiry: POST /api/v1/auth/refresh { refreshToken }     │
   ├──────────────────────────────────────────────────────────────>│
   │     → a new pair; the old refresh token is now dead           │
   │<──────────────────────────────────────────────────────────────┤
```

There is no separate registration call. An account comes into existence the
first time a valid provider token is exchanged.

**Why the exchange exists.** Provider ID tokens expire in about an hour and no
app can renew one without putting a sheet in front of the user. They are also
unrevocable by us — nobody can revoke Google's token but Google. Exchanging one
for a token of our own fixes both.

A provider token presented directly as a bearer token still works. Both apps
shipped that way, and breaking them from the server side is not an upgrade
path; but it inherits the one-hour limit, so clients should exchange.

## What the backend checks

Every one of these must pass, and each exists for a reason worth stating:

| Check | Why |
|---|---|
| Signature, against the issuer's JWKS | The obvious one |
| `iss` is a configured trusted issuer | Otherwise a token could name a JWK set the attacker controls |
| `exp` | |
| **`aud` is one of ours** | Apple and Google issue tokens to *any* registered client. "Signed by Google" says nothing about who the token was for; without this, a token obtained by an unrelated app whose users also sign in with Google validates here perfectly |

The subject is stored as `<issuer>|<sub>`, not the bare `sub`. Provider subjects
are only unique within the issuer that minted them, and a collision would mean
one user reading another's history.

## Configuration you must supply

| Setting | Notes |
|---|---|
| `WATCH_GURU_AUTH_AUDIENCES` | Comma-separated OAuth client ids for the iOS and Android apps. **Startup fails without it** — an empty list means no check on who a token was minted for |
| `WATCH_GURU_AUTH_SESSION_SECRET` | At least 32 random bytes; the HMAC key for the access tokens this service signs. **Startup fails without it** |
| `watch-guru.auth.issuers` | Apple and Google, both trusted to assert email verification. Set in `application.yaml` and **not** overridable by an environment variable — there is no `WATCH_GURU_AUTH_ISSUERS`. Adding an issuer is a code change, which is the point: it is the list of parties allowed to say who a user is. |

There is deliberately no bypass profile. Each of those fails startup rather
than degrading quietly. For local development,
point `watch-guru.auth.issuers[0].uri` at a mock OIDC issuer.

## Account linking, and why it is restrictive

Signing in with a second provider adopts an existing account **only** when both
of these hold:

1. The token asserts `email_verified`, and
2. the issuer is configured with `trust-email-verification: true`.

Linking on an email address is an account-takeover primitive. A provider that
hands out addresses it has not actually checked can be used to walk into any
account registered with that address. Apple and Google both verify, so both are
trusted; anything added later starts untrusted and someone has to decide,
deliberately, to change that.

Where linking is not permitted, the sign-in returns **409** rather than silently
creating a second account — to the user, a duplicate account is
indistinguishable from having lost everything they ever tracked.

## Email and password (#213)

For people without Apple or Google, or who would rather not use them. The
endpoints sit under `/api/v1/auth/password/` and return the same session as
provider sign-in.

| Step | Endpoint | Answer |
|---|---|---|
| Sign up | `POST sign-up {email, password, challenge}` | 202. Mails a six-digit code, or, if the address already has an account, a note saying so to the owner. No account yet. |
| Finish signing up | `POST verify {email, code, password, verifier}` | 201 session. Makes the account. The password is the one the sign-up was started with and the verifier the one its challenge was made from; the code counts only together with both. |
| Sign in | `POST session {email, password}` | 201 session, or 401 `invalid_credentials` for a wrong password and an unknown address alike. |
| Forgot password | `POST reset {email, challenge}` | 202. Mails a code if the address has an account; wrong codes are answered the same if it has none. |
| New password | `POST reset/confirm {email, code, password, verifier}` | 201 session; every other session of the account ends, and the owner of the address gets a mail saying the password was set. Also how an Apple or Google account gets a password. |

Errors are problem details with a `code` the apps map to their own words:
`invalid_email`, `weak_password`, `invalid_code`, `invalid_credentials`,
`too_many_attempts` (this code has had its tries, or the password is paused;
for the password the answer carries `Retry-After`),
`too_many_codes` (the address has been sent its share of codes for now; the
answer carries `Retry-After`),
`account_conflict`, and `not_available` (404: the backend cannot send mail,
so the four code routes are closed; signing in with a password still works).
A request without `challenge` or `verifier` is a plain 400: a build from
before them cannot sign up or reset with email, and has to be updated.

Why it is built this way:

- **Nothing happens until the address is proven.** A password never lands on
  an address its owner has not confirmed, so nobody can plant one on somebody
  else's address and wait for them to arrive with Apple or Google. That also
  keeps the linking rule above sound: every account's address is verified,
  however it was made, so Apple or Google sign-in with the same address joins
  it.
- **An account whose address was never verified is not handed over** (409
  `account_conflict`), the same rule as provider linking.
- **Answers never say whether an address has an account.** Sign-up and reset
  answer the same for every address, an unknown address costs the same bcrypt
  work as a wrong password, and every limit below counts the same with and
  without an account.
- **Signing up never touches an account that exists.** An address that has
  an account, with or without a password, gets the note and no code. A code
  that was asked for before the account came into being (the person signed
  in with Google in between) answers 409 `account_conflict`. An Apple or
  Google account gets a password through "forgot password", which ends its
  other sessions and tells its owner.
- **Passwords**: at least 8 characters, at most 72 bytes (bcrypt reads no
  more, and would cut silently), hashed with bcrypt cost 12, in
  `password_credential`, one per account. No other rules: length matters,
  composition rules do not (NIST SP 800-63B).
- **Codes**: six digits from `SecureRandom`, stored as a salted SHA-256 hash
  in `email_code`, 15 minutes, 3 tries, one use. A code stays valid until
  it expires or one of the address's codes of that kind is used. Spent and
  old codes are deleted nightly.
- **A code belongs to the app that asked for it**, the way PKCE (RFC 7636,
  S256) ties an authorization code to its client. The app makes up a random
  value, the verifier, and keeps it. With the request for a code it sends
  the challenge: the SHA-256 of the verifier, base64url without padding.
  With the code it sends the verifier. A code is compared only for the app
  whose verifier fits its challenge, and only that app's tries are counted
  against it. So a code read over somebody's shoulder is of no use on
  another device, and nobody can use up the tries of a code somebody else
  asked for. An app that asked more than once may bring any of its codes
  that are still good. Both apps keep the verifier for as long as the email
  sheet is open (`DeviceProof` in each app): a code is entered where it was
  asked for, and closing the sheet and starting again asks for a new one. So
  both apps ask before they close the code step. iOS keeps it in memory
  only. Android may end the app while the mail is read, so there the
  verifier, the address, the step, the time and how many codes were asked for
  and wrong also go into the activity's saved state (`PendingEmailCode`),
  until the sheet closes or the code's tries are spent; after 15 minutes they
  are no longer used. The password and the code never do: a sign-up that goes
  on this way asks for its password once more.
- **A sign-up code belongs to its sign-up**, too: it is checked together
  with the password the sign-up was started with.
- **How many codes an address is sent**: 5 an hour and 10 a day, whoever
  asks, and of those a share per client: 3 an hour and 5 a day. Past that
  the answer is 429 `too_many_codes` with `Retry-After`, decided before the
  password is hashed. Sign-up and reset count together. The answers to wrong
  codes are the same for every address: one without an account gets a
  stand-in where its code would be.
- **Failed sign-ins are limited per client and per address.** A reset, like
  a sign-in that works, clears the address's count and the counts of the
  client that made it; another client's pause stays. 10 wrong passwords
  from one client for one address pause that client for 15 minutes, and 30
  in a day pause it until the day is over; other clients are not paused by
  either. 100 wrong passwords for one address in a day, from anywhere, with
  no sign-in that worked in between, pause password sign-in for the address
  until the day is over or the password is reset (the limit NIST SP 800-63B
  asks for). One client that fails 60 times in an hour, whatever the
  addresses, is paused for all of them until the hour is over; neither
  signing in nor a reset clears that count, and tries for several addresses
  at the same moment can pass it by a few. While paused, the right password
  is refused as well, with `Retry-After` (rounded up). The request budgets apply on top, per client: one a minute on `/api/v1/auth/`,
  a smaller one a minute, an hour and a day for the two routes that send a
  mail, and a separate one for renewing or ending a session
  (`RateLimitFilter`).
- **The counts are kept in the database** (`sign_in_counter`), so a deploy
  does not hand out a new allowance. A row is a keyed hash (HMAC, with a key made
  from the session secret) of what is counted for whom (the address, the
  client's network address, or both), a number, and when its window began
  and ends; an hourly cleanup clears rows whose window is over. A new
  session secret starts every count again. The log has a line when a limit is
  reached: INFO for one client's share, WARN for an address's, with
  the start of the counter's key and never the address; the line for one
  client over all addresses names no key.
- **One address, one thing at a time.** Sign-up, verify, sign-in, reset and
  reset/confirm for one address take turns (a Postgres advisory lock on the
  address, taken before anything else), so what is counted for an address is exact. Sign-in
  and sign-up hash outside that turn, holding no database connection
  meanwhile, and a sign-in reads the password again inside it: a password
  that was replaced while the sign-in was on its way no longer signs anybody
  in (#504).
- **The owner is told.** After a password was reset with a mailed code (also
  the first password of an Apple or Google account), the address gets a
  mail saying so, whatever the ceiling on mails says.
- **A ceiling on mails** per hour and per day
  (`WATCH_GURU_MAIL_CODES_PER_HOUR`, `WATCH_GURU_MAIL_CODES_PER_DAY`), with a
  share kept for addresses that have an account. The log has an ERROR line
  when it is reached.
- **Mail** is sent after the code is stored, off the request, so the answer
  is the same 202 at the same speed for every address and whether or not the
  mail provider is up. Only a code that was mailed can be redeemed: where no
  mail goes out, a stand-in is stored, and a code whose mail the provider
  refuses becomes one. A mail the provider has no room for just then, or
  does not answer, is tried twice more, with one idempotency key. Sign-up hashes the password on every path that the
  limits let through, for the same reason.
- **Mail** goes through [Resend](https://resend.com) behind the small
  `Mailer` interface, so changing provider is one class. Texts in the five app
  languages, picked from `Accept-Language`, in `CodeMails`.

The apps show "Continue with email" only once `GET /api/v1/app-config`
says `emailSignIn: true`, which the backend does once it has a Resend key
(or logs codes locally). A backend without the key, or one older than this
feature, keeps the option hidden, so nobody waits for a code that never
comes.

### Setting up the mail, once

1. Create a Resend account, add the domain `moonwiselabs.com`, and add the
   DNS records it shows (SPF, DKIM, and the MX for bounces) in Cloudflare.
2. Create an API key with sending access only, for that domain.
3. `fly secrets set WATCH_GURU_MAIL_RESEND_API_KEY=... -a watch-guru-api`.
4. Sign up in the app with a real address and check that the code arrives,
   also in the spam folder.

For local development, `WATCH_GURU_MAIL_LOG_CODES=true` logs the codes
instead of mailing them.

## Two provider quirks that will bite

**Apple returns the user's name only once.** It appears in the initial
authorisation response and never in the token. Capture it at that moment and
`PATCH /api/v1/me` with it, or the account keeps a placeholder display name
forever. There is no way to ask Apple again.

**Apple's `email_verified` is sometimes the string `"true"`, not the boolean.**
The backend reads both. Reading only the boolean would silently break linking
for every Apple user.

Apple may also issue a private relay address. That is fine — it is stable per
user per app, and is treated like any other verified address.

## Ending Sign in with Apple when an account is deleted (#419)

Apple asks every app that offers both Sign in with Apple and account deletion
to end the authorisation at Apple too
([TN3194](https://developer.apple.com/documentation/technotes/tn3194-handling-account-deletions-and-revoking-tokens-for-sign-in-with-apple)).
That takes a token of Apple's, and Apple gives one out only for the
authorisation code of a sign-in, within five minutes of it:

1. The app sends the code with the identity token (`authorizationCode` in
   `POST /api/v1/auth/session`). On Android it arrives through
   `AppleCallbackController`, like the token.
2. Once the session exists, the backend exchanges the code at Apple, checks
   that the answer names the same Apple account, and keeps the refresh token:
   sealed in `streaming_credential`, found through `apple_authorization`, one
   per account and client (the iOS app and Android's Services ID are two).
3. `DELETE /api/v1/me` takes the tokens out in the transaction that deletes the
   account, and revokes each of them right after it.

None of it can fail a sign-in or a deletion: a refusal, or no answer within a
few seconds, is a WARN in the log. An account whose last Apple sign-in was with
an app from before this, or before the key was set, has no token; its owner
can remove the app in their Apple Account settings, which the privacy policy
says. The same goes for a token Apple has invalidated since, for example when
the person changed their Apple password: Apple answers that revocation with a
200 as well. It needs a key: [DEPLOYMENT.md](DEPLOYMENT.md#the-sign-in-with-apple-key-once).

## Client responsibilities

- Store **both** tokens in the Keychain (iOS) or Keystore-backed encrypted
  preferences (Android). Never `UserDefaults` or plain `SharedPreferences`. The
  refresh token especially: it is good for thirty days, not fifteen minutes.
- Send the access token on every request; read it per request rather than
  capturing once, so a sign-in, sign-out or renewal takes effect immediately.
- On 401, refresh once and retry. Refresh tokens rotate, so **serialise
  renewals** — two concurrent refreshes spend the same token twice, and only
  one of the two answers can go on (see "A refresh whose answer was lost").
- If the refresh is itself refused (**401**), stop. It is not transient, and the
  user has to sign in again.
- **Only a 401 from the refresh ends the session.** No connection, a timeout, a
  5xx, a 429 or an answer that cannot be read say nothing about the token: keep
  both tokens, let the call fail as offline or as an error, and refresh again on
  the next call. Otherwise a deploy or a database blip signs out everyone who
  opens the app in that window (#406).
- **The refresh's answer is not the call's answer.** A call whose session could
  not be renewed fails as offline, or as an error that carries the refresh's
  status only if that is a 5xx. Never its 4xx: the offline queue drops a change
  the server said no to, and it must not drop a mark because the refresh, not
  the mark, was answered 429. The queue also keeps a change whose own answer is
  408, 425 or 429, which mean "not now" rather than "no".
- **Repeat a refresh that got no answer, once and soon.** The refresh has its
  own time limit (15 seconds). If that runs out, or the connection drops after
  the request went out, the same token is sent once more 1.5 seconds later: the
  server answers such a repeat only for a short while (see "A refresh whose
  answer was lost"), so the user's next tap may be too late. No repeat when no
  connection was made, or when any answer came. A renewal therefore sends a
  token at most twice, and the server answers three repeats of one token: that
  is room for two renewals that got no answer, and a third inside the window
  ends the session.
- Calls refused together share one renewal and its outcome, also when it could
  not be made: eight calls of one screen must not send eight refreshes one
  after the other into the same outage.
- Clear the stored session after a refused refresh only if the store still holds
  the token that was presented: the user may have signed out, or in again, while
  the refresh was on its way.
- On sign-out, clear the token **and** the local cache. A shared device must not
  leak the previous user's watch history. Android writes the sign-out down
  before it waits for anything, and finishes at the next start one that the app
  was closed in the middle of (`SessionEnd`).
- A session that ends by itself keeps the local data: changes made without a
  signal are sent once the same person is back. Whose it is, the `sub` of the
  access token, is written beside it (`DataOwner`), and a sign-in to another
  account clears it before the new session is saved.
- Offer account deletion (`DELETE /api/v1/me`) — both app stores require it for
  any app that supports account creation, and it is a real cascading delete.

## Status

The backend half is done and tested: 401 without a token on every route, and
expired, wrong-key and wrong-audience tokens all rejected, verified against a
mock issuer with a controlled signing key.

The client half is **written but never compiled or run**. iOS signs in with
Apple (`SignInWithAppleButton` plus the entitlement in `project.yml`); Android
signs in with Google through Credential Manager. Both gate the whole app on
having a token, and both offer sign-out and account deletion.

It is unverified for a concrete reason rather than a vague one: Sign in with
Apple needs an Apple Developer account and a Mac, and Credential Manager needs
AndroidX, which lives on Google's Maven — none of which was reachable where
this was written.

### What you must set up before it can work

| | |
|---|---|
| Apple | Enable **Sign in with Apple** on the App ID. Put the bundle id (`dev.huelin.watchguru`) in `WATCH_GURU_AUTH_AUDIENCES`. For the Android app, which signs in through Apple's web flow, also create the **Services ID** `dev.huelin.watchguru.signin` with Sign in with Apple configured (primary App ID `dev.huelin.watchguru`, domain `watch-guru-api.fly.dev`, return URL `https://watch-guru-api.fly.dev/api/v1/auth/apple/callback`) and put it in `WATCH_GURU_AUTH_AUDIENCES` too. Apple posts the result to that URL, and `AppleCallbackController` hands it on to `watchguru://apple/callback`. The issuer needs no setting: `https://appleid.apple.com` is already in the built-in list. |
| Google | Create **three** OAuth clients in one project: an Android client (package name + signing SHA-1, never referenced in code but required for Credential Manager to return anything), a **web** client, and an **iOS** client for bundle `dev.huelin.watchguru` (its id and reversed-id URL scheme are `GOOGLE_IOS_CLIENT_ID` / `GOOGLE_IOS_URL_SCHEME` in `ios/project.yml`, and the id goes in `WATCH_GURU_AUTH_AUDIENCES` too, because an iOS token's audience is the iOS client). Build with `-Pwatchguru.googleWebClientId=<web id>`, and put that same web id in `WATCH_GURU_AUTH_AUDIENCES`, The issuer needs no setting: `https://accounts.google.com` is already in the built-in list. |

The backend refuses to start with either variable unset. That is deliberate: an
empty audience list would otherwise accept any token from a trusted issuer,
including one minted for a different application.

### Sessions this service issues

| | |
|---|---|
| Access token | A JWT signed here with HS256, `iss` `https://watch-guru.dev`, `aud` `watch-guru-api`, subject the **internal** user id. 15 minutes. Not stored anywhere: a table of live access tokens is a table worth stealing. |
| Refresh token | 256 bits of CSPRNG output, returned once and stored only as a SHA-256 hash. 30 days. |

HMAC rather than RSA because the only party that verifies these is this
service, so a public key buys nothing and a private key would have to be
managed and rotated. If a second service ever needs to verify them, that is the
moment to switch to RS256 and publish a JWK set — not before.

SHA-256 rather than bcrypt for the stored hash because the input is 256 bits of
random, not a password: there is nothing guessable to slow an attacker down,
and refresh runs on every app launch.

### Rotation, and what happens when a token is stolen

Every refresh burns the presented token and issues a successor in the same
**family** — the set of tokens descended from one sign-in.

Presenting a token that has already been exchanged means two parties hold it.
There is no way to tell which one is legitimate, so the entire family is
revoked and both are signed out. That is the intended outcome: a stolen refresh
token is worth at most one refresh, and using it is what reveals the theft. The
next section has the one exception, and what it costs.

### A refresh whose answer was lost

One repeat is not theft, and on a phone it is common: the refresh arrived at
the server, which rotated the token, but the answer never reached the app (the
connection dropped, or the app was closed before it landed). The app still
holds the spent token and presents it again.

For `watch-guru.auth.session.refresh-grace` (60 seconds, env
`WATCH_GURU_AUTH_SESSION_REFRESH_GRACE`; `0s` turns it off, and the server does
not start with more than `5m`) after a token was first exchanged, presenting it
again is answered with a new pair instead of ending the session, as long as
nothing issued since has been exchanged. At most three repeats are answered;
the next one ends the session. The apps send a token up to twice per renewal,
so three repeats are two renewals that got no answer. This is what Okta calls
the grace period for token rotation (0 to 60 seconds there) and Auth0 the
rotation overlap period.

That leaves more than one unspent token in the family: the one whose answer was
lost and the one just issued. Only one can go on. The first to be exchanged
retires the others (`revoked_reason = 'superseded'`), and a superseded token
presented later is reuse like any other: the family is revoked. A repeat after
the window, or after the session has moved on, ends the session as before.

What the window costs: a copy used inside it is found out when the holder who
did not go on refreshes again, not at once. If that holder never does, the copy
was worth one access token (15 minutes) and nothing ends the session; the
server logs each answered repeat. That is the price of any such window, and the
same at Okta and Auth0; it is why the window is short and the repeats are
counted.

What the window does not cover: a repeat that comes later than it. The apps
repeat within seconds (see "Client responsibilities"), which covers a dropped
connection. An app that was closed before the answer landed and is opened
again minutes later still presents a spent token after the window, and is
signed out.

Refreshes of one family run one after another (a Postgres advisory lock on the
family for the length of the transaction), because these rules read and change
several rows of a family. Sign-out takes the same lock, and so does ending all
of a user's sessions (a password reset), for each of that user's families.

Sign-out revokes the family too, not just the presented token — but families
are per sign-in, so signing out on the phone leaves the tablet alone.

Deleting an account removes its refresh tokens by `ON DELETE CASCADE`. An
access token issued moments earlier still verifies for up to 15 minutes, so
`CurrentUserService` rejects a session token whose user no longer exists rather
than provisioning a replacement for someone who asked to be deleted.

### Access tokens cannot be revoked

Revocation acts on the refresh token. The 15-minute access-token lifetime is
therefore the window in which a stolen access token still works, and shortening
that window is the only lever. Making access tokens revocable would mean a
database lookup on every request, which is the cost this design deliberately
avoids.

### Nonces are still not used

Neither app sets a nonce. With the exchange in place a nonce finally *could* be
meaningful — the backend would issue a challenge, the app would pass it to the
provider, and the backend would reject any token whose `nonce` claim is not the
challenge it issued. That is not built yet; #26 carries the design. Until then,
replay protection is TLS plus the provider token's own short expiry, and the
exchange narrows the window in which a captured provider token is useful,
because the app stops sending it on every request.
