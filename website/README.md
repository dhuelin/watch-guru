# watchguru.moonwiselabs.com

A Cloudflare Worker with static assets (#258, same pattern as Schüssele and #99).

| Path | What |
|---|---|
| `/` | Redirects (301) to the app's page on the studio site, https://moonwiselabs.com/watch-guru, with the query kept |
| `/get?src=<where>` | The measured install link (#428): counts the visit, then the phone's store, or the app's page while that listing is not public (`PLAY_URL`, `APP_STORE_URL` in `wrangler.toml`) and on a computer. The sources are in `src/get.js`; anything else counts as `other` |
| `/u/<handle>` | Public profile, rendered by `src/worker.js` from `GET /api/v1/public/profiles/{handle}`; the 404 page unless its owner turned on "Show my profile on the web" |
| `/l/<token>` | A shared list's link (#295): hands over to the app (`watchguru://lists/shared/<token>`) or the store. Shows nothing of the list, since reading one needs sign-in. `noindex`. |
| `/t/<movie\|tv>/<TMDB number>` | A shared title (#466), rendered from `GET /api/v1/public/titles/{kind}/{id}`: poster, name, year, plot, and the way into the app (`watchguru://titles/<our id>`) or to getting it. The 404 page for a title nobody has opened in the app yet. `noindex`. |
| `/.well-known/apple-app-site-association` | iOS Universal Links (#256): `/l/*`, `/t/movie/*` and `/t/tv/*` (#466) open the app for `P46W22T3X8.dev.huelin.watchguru` |
| `/.well-known/assetlinks.json` | Android App Links (#256) for the fingerprints in `ANDROID_CERT_SHA256` (`wrangler.toml`); the 404 page while that is empty |
| `/privacy`, `/community-guidelines`, `/community-guidelines.de` | The privacy policy and community guidelines (#99), generated from `docs/PRIVACY.md` and `docs/COMMUNITY-GUIDELINES*.md` (see below) |
| `/plex`, `/jellyfin`, `/de/serien-tracker`, `/pt-br/acompanhar-series` | Landing pages (#431), generated from `content/*.md` (see below) |
| everything else | Files in `public/`, `public/404.html` when missing |

## How it behaves

- **Caching.** Turning the page off must show within 5 minutes (docs/PRIVACY.md). The Worker never lets Cloudflare cache the API response, keeps a rendered page for 4 minutes in the edge cache and tells browsers 1 minute (`private`, so no shared proxy adds its own). 404s are not cached. Do not add `stale-while-revalidate` or a longer TTL to profiles. The icon and the share picture may be kept for a day (`public/_headers`); `styles.css` is asked for again each time, or a new page could meet old styles after a deploy.
- **Rate limit.** Every request the Worker makes comes from Cloudflare's addresses, so it sends the secret `WEB_KEY` in `X-Watch-Guru-Web-Key` and the visitor's address in `X-Watch-Guru-Web-Client`. The backend budgets `/api/v1/public/` per visitor (IPv6 by /64) when the key matches its `WATCH_GURU_WEB_KEY` (60 a minute), per address otherwise.
- **Safety.** Every value is HTML-escaped, posters must be `https://image.tmdb.org/t/p/` URLs, and the CSP allows nothing else (no scripts at all; the profile's structured data is a data block, which a browser never runs); `public/_headers` gives the static pages the same headers.
- **Language.** Profiles, lists and titles are in English only for now, so the cached page does not depend on `Accept-Language`.

## Privacy policy and community guidelines (#99)

`docs/` stays the one source. After editing `docs/PRIVACY.md` or `docs/COMMUNITY-GUIDELINES*.md`, run `node tools/build-pages.js` here and commit `public/*.html` and `public/sitemap.xml` with it; the tests fail while they differ. Anchors keep their old ids (`/privacy#deleting-your-account-and-your-data`).

Order: deploy the website from `main` before the backend, so the guidelines link the backend hands out never points at a page that is not there yet. If a Fly secret overrides `watch-guru.social.guidelines-url` (`fly secrets list -a watch-guru-api`), remove it.

The old GitHub Pages URLs (`dhuelin.github.io/watch-guru/PRIVACY.html`, `COMMUNITY-GUIDELINES.html`, `.de.html`) are forwarding pages in `docs/` once this reaches `main`, so earlier builds and store forms keep working. Owner, once the website is deployed from `main`:

1. Play Console: store listing privacy policy, Data safety → account deletion URL `https://watchguru.moonwiselabs.com/privacy#deleting-your-account-and-your-data`.
2. App Store Connect: App Privacy → privacy policy URL.
3. Google Cloud (watchguru-5cc22) → OAuth consent screen → branding: add `moonwiselabs.com` to the authorised domains, then the privacy policy link.
4. AdMob → Privacy & messaging → GDPR message: privacy policy URL.
5. `dhuelin/huelin-ops` `src/checks.ts`: add `watchguru-privacy` (`/privacy`, 200, contains "Privacy Policy") and `watchguru-guidelines` (`/community-guidelines`, 200, contains "Community Guidelines").
6. Once no shipped build or form uses the old URLs: GitHub → Settings → Pages → off.

## Landing pages (#431)

What a search or a post can lead to. The text is Markdown in `content/`, one page and one language a file; `src/landing.js` puts the button, the screenshots and the tags around it. After an edit, or after setting a store link in `wrangler.toml` (the buttons then say "Get Watch Guru"), run `node tools/build-pages.js` and commit `public/` with it; the tests fail while they differ.

- Each page has a `source` of its own for `/get` (`src/get.js`), so what each brings can be told apart.
- They say things about other products, each with a "last checked" date. Check those again before a page is linked anywhere, and at least twice a year: whether Trakt's Plex Scrobbler still needs VIP, whether Emby's webhooks still need Premiere, and the limits of lists here (`Requests.ListLimits`).
- `public/shots/` are the App Store captures of `docs/store/screenshots/raw/iphone-6.9/`, 480 wide. Every title in them is invented.
- `content/trakt-alternative.md` waits: it is published by moving it from `WAITING` to `LANDING` in `src/landing.js`, once Trakt has granted Production access (docs/TRAKT.md) and everybody can connect. The German and Portuguese pages can then name Trakt too.
- There is no page about TV Time yet: its export has not been tried with a real file (#517).

## Run the tests

```sh
cd website && npm test
```

## Going live (owner, once)

1. Cloudflare: create an API token with **Workers Scripts: Edit** (account) and **Workers Routes: Edit** (zones `moonwiselabs.com` and `huelin.dev`). Add the GitHub repository secrets `CLOUDFLARE_ACCOUNT_ID` and `CLOUDFLARE_API_TOKEN` (or on the `website` environment).
2. Deploy the backend from `main` (the public endpoint and the key handling ship with it).
3. Run **Website** from the Actions tab on `main` (or merge a change under `website/` into `main`). `custom_domain = true` creates the DNS record and certificate for `watchguru.moonwiselabs.com` (and the old `watchguru.huelin.dev`, which redirects there so links from earlier builds keep working).
4. Generate the shared key: `openssl rand -base64 36`. Set it on both sides (after the first deploy, so the Worker exists; no redeploy needed):
   - `fly secrets set WATCH_GURU_WEB_KEY='<key>' -a watch-guru-api`
   - `cd website && npx --yes wrangler@4.173.1 secret put WEB_KEY` (paste the same key)
5. Uptime checks in `dhuelin/huelin-ops` `src/checks.ts`: `watchguru-web` asks for `/u/huelin_ops_check` (a reserved handle) and expects the Worker's 404 page, which needs a working API (502 otherwise); `watchguru-old-host` expects the 301 from `watchguru.huelin.dev`. `/` only redirects to moonwiselabs.com, so it proves little.
6. When a store listing is public, change the button in `public/404.html` to "Get Watch Guru" (the tests ask for it) and set `PLAY_URL` or `APP_STORE_URL` in `wrangler.toml` (values are written there), and for the App Store also `APP_STORE_PROVIDER`: App Store Connect → Analytics → Campaigns → create a link, the number after `pt=`. Then run `node tools/build-pages.js`, which carries it into the landing pages.

## What the install link counted

Links to the app go through `/get?src=…`, never straight to a store: the profile, list, title and 404 pages do now, the share cards with #429. Each visit is one row in the Analytics Engine dataset `watchguru_get`, kept by Cloudflare for three months: `blob1` the source, `blob2` the phone (`ios`, `android`, `other`), `blob3` the country. No cookie, address or identifier. Link previews and crawlers are not counted. With an API token that has **Account Analytics: Read**:

```sh
curl "https://api.cloudflare.com/client/v4/accounts/$CLOUDFLARE_ACCOUNT_ID/analytics_engine/sql" \
  -H "Authorization: Bearer $CLOUDFLARE_ANALYTICS_TOKEN" \
  -d "SELECT blob1 AS source, blob2 AS phone, SUM(_sample_interval) AS visits FROM watchguru_get WHERE timestamp > NOW() - INTERVAL '30' DAY GROUP BY source, phone ORDER BY visits DESC"
```

Installs are on the stores' side: Play passes the source to Firebase Analytics (`first_open`, medium), Apple shows it in App Store Connect under Campaigns once a campaign has five.

## Shared list and title links open the app (#256, #466, owner, once)

1. Play Console → Test and release → **App integrity** → App signing: copy the **SHA-256** of the app signing key (and of the upload key). Put them, comma-separated, in `ANDROID_CERT_SHA256` in `wrangler.toml`, then deploy the website from `main`. Check with Google's tester: `https://digitalassetlinks.googleapis.com/v1/statements:list?source.web.site=https://watchguru.moonwiselabs.com&relation=delegate_permission/common.handle_all_urls`.
2. iOS should need nothing by hand: CI's automatic signing turns on Associated Domains for the App ID, as it did for push, and iOS reads the file through Apple's CDN within a day of the first install. If the first Release iOS run fails with a profile or capability error, turn on **Associated Domains** for `dev.huelin.watchguru` in the Developer portal (Identifiers) and run it again.
3. Links open the app only in builds that carry this change. Until then, and on a device that has not verified the site, `/l/` or `/t/` opens the page, which hands over as before.
