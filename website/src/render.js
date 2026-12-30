// Renders the public profile page (#258) from GET /api/v1/public/profiles/{handle}.
// Pure functions, no Worker APIs, so `node --test` covers them.

const POSTER_PREFIX = "https://image.tmdb.org/t/p/";
const plural = new Intl.PluralRules("en");
const numbers = new Intl.NumberFormat("en");
const graphemes = new Intl.Segmenter("en", { granularity: "grapheme" });
const dates = new Intl.DateTimeFormat("en-GB", { day: "numeric", month: "short", year: "numeric", timeZone: "UTC" });

/** Escapes text for HTML element content and double-quoted attributes. */
export function escape(value) {
  return String(value ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

/** Only TMDB posters over https; anything else is dropped, never echoed. */
export function poster(url) {
  return typeof url === "string" && url.startsWith(POSTER_PREFIX) && !/["'<>\s]/.test(url) ? url : null;
}

/** "1 film", "2 films": English plural rules, never a hand-written ternary. */
export function count(n, one, other) {
  const value = Number.isFinite(n) ? n : 0;
  return `${numbers.format(value)} ${plural.select(value) === "one" ? one : other}`;
}

/** A LocalDate (YYYY-MM-DD) as "12 Dec 2026"; anything else as given. */
export function day(localDate) {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(localDate ?? "");
  if (!match) return String(localDate ?? "");
  return dates.format(Date.UTC(+match[1], +match[2] - 1, +match[3]));
}

/** The first character as a person sees it (emoji and flags stay whole). */
export function initial(text) {
  const first = graphemes.segment(String(text ?? "")).containing(0);
  return first ? first.segment.toUpperCase() : "";
}

function posterImg(url, width, height) {
  const src = poster(url);
  // Decorative: the title is written right next to it.
  if (!src) return `<div class="poster blank" aria-hidden="true"></div>`;
  return `<img class="poster" src="${escape(src)}" alt="" width="${width}" height="${height}" loading="lazy" decoding="async">`;
}

function viewingLine(v) {
  if (v.titleType === "SERIES" || v.episodeCount > 0) {
    if (v.episodeCount > 1) return count(v.episodeCount, "episode", "episodes");
    const code = v.episodeCode ? escape(v.episodeCode) : "";
    const name = v.episodeName ? escape(v.episodeName) : "";
    return [code, name].filter(Boolean).join(" · ") || "Episode";
  }
  return "Film";
}

/** The one way to the app, whatever the visitor holds: /get picks the store (get.js). */
export function getButton(env, src, lang = "en") {
  const { get, see } = WORDS[lang];
  return `<a class="button" href="/get?src=${src}">${isPublic(env) ? get : see}</a>`;
}

/** Everything but the landing pages is English (README.md, "Language"). */
const WORDS = {
  en: {
    get: "Get Watch Guru",
    see: "See Watch Guru",
    soon: "Coming to iPhone and Android.",
    both: "Free for iPhone and Android.",
    ios: "Free for iPhone, coming to Android.",
    android: "Free for Android, coming to iPhone.",
  },
  de: {
    get: "Watch Guru laden",
    see: "Watch Guru ansehen",
    soon: "Kommt für iPhone und Android.",
    both: "Kostenlos für iPhone und Android.",
    ios: "Kostenlos für iPhone, kommt für Android.",
    android: "Kostenlos für Android, kommt für iPhone.",
  },
  "pt-BR": {
    get: "Baixar o Watch Guru",
    see: "Conhecer o Watch Guru",
    soon: "Em breve para iPhone e Android.",
    both: "Grátis para iPhone e Android.",
    ios: "Grátis para iPhone, em breve para Android.",
    android: "Grátis para Android, em breve para iPhone.",
  },
};

/** Whether any store listing can be opened by everybody; until then no page offers an install. */
function isPublic(env) {
  return Boolean(env.APP_STORE_URL || env.PLAY_URL);
}

/** The phones the app can be installed on today. */
export function availability(env, lang = "en") {
  const words = WORDS[lang];
  if (!isPublic(env)) return words.soon;
  if (env.APP_STORE_URL && env.PLAY_URL) return words.both;
  return env.APP_STORE_URL ? words.ios : words.android;
}

/**
 * Safari's own banner on top of the page, once the App Store listing is live:
 * it opens the app for somebody who has it, at `link` if there is one.
 */
export function smartBanner(env, link) {
  const id = /\/id(\d+)/.exec(env.APP_STORE_URL ?? "")?.[1];
  return id ? `\n<meta name="apple-itunes-app" content="app-id=${id}${link ? `, app-argument=${escape(link)}` : ""}">` : "";
}

/**
 * Says to search engines that this is a person's profile. Data, not a script:
 * the Content-Security-Policy does not concern it. "<" is written as an escape
 * so that no name can end the element.
 */
function structuredData(profile, url) {
  const data = {
    "@context": "https://schema.org",
    "@type": "ProfilePage",
    url,
    mainEntity: { "@type": "Person", name: profile.name || profile.handle, alternateName: `@${profile.handle}` },
  };
  return `<script type="application/ld+json">${JSON.stringify(data).replaceAll("<", "\\u003c")}</script>`;
}

/** Asked for word for word wherever TMDB's data is shown (developer.themoviedb.org/docs/faq). */
const TMDB_NOTICE = "This product uses the TMDB API but is not endorsed or certified by TMDB.";

/** The whole page. `origin` is the site's own origin, for canonical and OG URLs. */
export function renderProfile(profile, env, origin) {
  const handle = escape(profile.handle);
  const name = escape(profile.name || profile.handle);
  const stats = profile.stats ?? {};
  const favourites = (profile.favourites ?? []).slice(0, 4);
  const recent = profile.recent ?? [];
  const withPosters = [...favourites, ...recent].some((title) => poster(title.posterUrl));
  const url = `${origin}/u/${encodeURIComponent(profile.handle)}`;
  const deepLink = `watchguru://profiles/${encodeURIComponent(profile.handle)}`;

  const summary = [
    count(stats.films, "film", "films"),
    count(stats.episodes, "episode", "episodes"),
  ].join(", ");
  const favouriteNames = favourites.map((f) => f.title).join(", ");
  const description = favouriteNames ? `${summary}. Favourites: ${favouriteNames}.` : `${summary}.`;

  const statTiles = [
    [count(stats.hoursLast12Months, "hour", "hours"), "watched in the last 12 months"],
    [count(stats.films, "film", "films"), "watched"],
    [count(stats.episodes, "episode", "episodes"), "watched"],
    [numbers.format(stats.currentStreakDays ?? 0), "Day streak"],
  ].map(([value, label]) => `<li><strong>${escape(value)}</strong><span>${escape(label)}</span></li>`).join("");

  const favouriteSection = favourites.length === 0 ? "" : `
    <section aria-labelledby="favourites">
      <h2 id="favourites">Favourite four</h2>
      <ol class="favourites">${favourites.map((f) => `
        <li>${posterImg(f.posterUrl, 185, 278)}
          <span class="title">${escape(f.title)}</span>${f.year ? `<span class="meta">${escape(f.year)}</span>` : ""}</li>`).join("")}
      </ol>
    </section>`;

  const recentSection = recent.length === 0 ? "" : `
    <section aria-labelledby="recent">
      <h2 id="recent">Recently watched</h2>
      <ul class="recent">${recent.map((v) => `
        <li>${posterImg(v.posterUrl, 56, 84)}
          <div><span class="title">${escape(v.title)}</span>
          <span class="meta">${viewingLine(v)}</span>
          <time datetime="${escape(v.watchedOn)}">${escape(day(v.watchedOn))}</time></div></li>`).join("")}
      </ul>
    </section>`;

  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="dark light">
<title>${name} (@${handle}) on Watch Guru</title>
<meta name="description" content="${escape(description)}">
<link rel="canonical" href="${escape(url)}">${smartBanner(env, deepLink)}
<link rel="icon" href="/icon.png">
<link rel="stylesheet" href="/styles.css">
<meta property="og:type" content="profile">
<meta property="og:site_name" content="Watch Guru">
<meta property="og:title" content="${name} (@${handle}) on Watch Guru">
<meta property="og:description" content="${escape(description)}">
<meta property="og:url" content="${escape(url)}">
<meta property="og:image" content="${escape(origin)}/og.jpg">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta property="og:image:alt" content="Watch Guru">
<meta property="profile:username" content="${handle}">
<meta name="twitter:card" content="summary_large_image">
${structuredData(profile, url)}
</head>
<body>
<main>
  <header class="profile">
    <div class="avatar" aria-hidden="true">${escape(initial(profile.name || profile.handle))}</div>
    <h1>${name}</h1>
    <p class="handle">@${handle}</p>
  </header>
  <aside class="cta" aria-labelledby="follow">
    <h2 id="follow">Follow ${name} on Watch Guru</h2>
    <p>Always know which episode you’re on. ${availability(env)}</p>
    <div class="stores">${getButton(env, "profile")}</div>
    <p class="phone-only">Already have the app? <a href="${escape(deepLink)}">Open this profile</a></p>
  </aside>
  <ul class="stats" aria-label="Stats">${statTiles}</ul>
  ${favouriteSection}
  ${recentSection}
</main>
<footer>${favourites.length + recent.length === 0 ? "" : `
  <p>Titles${withPosters ? " and posters" : ""} from <a href="https://www.themoviedb.org/">TMDB</a>. ${TMDB_NOTICE}</p>
  `}<a href="https://moonwiselabs.com/watch-guru">Watch Guru</a> · <a href="https://moonwiselabs.com">Moonwise Labs</a></footer>
</body>
</html>`;
}

/**
 * The page a shared title's link opens (#466): what it is, and the way into
 * the app. The same for everybody, and nothing about who shared it.
 */
export function renderTitle(title, kind, id, env, origin) {
  const series = title.titleType === "TV_SERIES";
  const url = `${origin}/t/${kind}/${id}`;
  const deepLink = `watchguru://titles/${encodeURIComponent(title.titleId)}`;
  const name = escape(title.title);
  const heading = title.year ? `${name} (${escape(title.year)})` : name;
  const description = series
    ? "Always know which episode you’re on, with Watch Guru."
    : "Keep track of the films you watch, with Watch Guru.";
  const art = poster(title.posterUrl);
  const picture = art
    ? `<meta property="og:image" content="${escape(art)}">
<meta property="og:image:alt" content="Poster of ${name}">
<meta name="twitter:card" content="summary">`
    : `<meta property="og:image" content="${escape(origin)}/og.jpg">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta property="og:image:alt" content="Watch Guru">
<meta name="twitter:card" content="summary_large_image">`;
  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="dark light">
<meta name="robots" content="noindex">
<title>${heading} on Watch Guru</title>
<meta name="description" content="${escape(description)}">${smartBanner(env, deepLink)}
<link rel="icon" href="/icon.png">
<link rel="stylesheet" href="/styles.css">
<meta property="og:type" content="${series ? "video.tv_show" : "video.movie"}">
<meta property="og:site_name" content="Watch Guru">
<meta property="og:title" content="${heading}">
<meta property="og:description" content="${escape(description)}">
<meta property="og:url" content="${escape(url)}">
${picture}
</head>
<body>
<main class="shared-title">
  ${art
    ? `<img class="poster" src="${escape(art)}" alt="" width="185" height="278" decoding="async">`
    : `<div class="poster blank" aria-hidden="true">${escape(initial(title.title))}</div>`}
  <h1>${name}</h1>
  <p class="handle">${[series ? "Series" : "Film", title.year ? escape(title.year) : ""].filter(Boolean).join(" · ")}</p>
  ${title.overview ? `<p class="overview">${escape(title.overview)}</p>` : ""}
  <aside class="cta" aria-labelledby="track">
    <h2 id="track">Track it in Watch Guru</h2>
    <p>${series ? "Always know which episode you’re on. " : ""}${availability(env)}</p>
    <div class="stores phone-only"><a class="button primary" href="${escape(deepLink)}">Open in Watch Guru</a></div>
    <p class="phone-only">Don’t have the app yet?</p>
    <div class="stores secondary">${getButton(env, "title")}</div>
  </aside>
</main>
<footer>
  <p>Title information${art ? " and poster" : ""} from <a href="https://www.themoviedb.org/${kind}/${id}">TMDB</a>. ${TMDB_NOTICE}</p>
  <a href="https://moonwiselabs.com/watch-guru">Watch Guru</a> · <a href="https://moonwiselabs.com">Moonwise Labs</a>
</footer>
</body>
</html>`;
}

/**
 * The page a shared list's link opens (#295). Reading a list needs sign-in,
 * so the page only hands over to the app (or the store); it shows nothing of
 * the list itself. The button into the app is for phones, where the app can
 * be: on a computer it would do nothing.
 */
export function renderListInvite(token, env, origin) {
  const deepLink = `watchguru://lists/shared/${encodeURIComponent(token)}`;
  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="dark light">
<meta name="robots" content="noindex">
<title>A list on Watch Guru</title>
<meta name="description" content="Open this list in Watch Guru.">${smartBanner(env, deepLink)}
<link rel="icon" href="/icon.png">
<link rel="stylesheet" href="/styles.css">
<meta property="og:type" content="website">
<meta property="og:site_name" content="Watch Guru">
<meta property="og:title" content="A list on Watch Guru">
<meta property="og:description" content="Open this list in Watch Guru.">
<meta property="og:image" content="${escape(origin)}/og.jpg">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta name="twitter:card" content="summary_large_image">
</head>
<body>
<main class="notice">
  <img src="/icon.png" alt="" width="96" height="96">
  <h1>Someone shared a list with you</h1>
  <p class="phone-only">Open it in Watch Guru. You need to be signed in to see it.</p>
  <div class="stores phone-only"><a class="button primary" href="${escape(deepLink)}">Open in Watch Guru</a></div>
  <p class="phone-only">Don’t have the app yet?</p>
  <p class="computer-only">Open this link on your phone to see it in Watch Guru.</p>
  <div class="stores secondary">${getButton(env, "list")}</div>
</main>
</body>
</html>`;
}
