// The landing pages (#431): what a search or a post can lead to. The text is
// in content/*.md, one page and one language a file; `node tools/build-pages.js`
// writes public/*.html from it, and test/landing.test.js fails when they differ.
// Pure, no Worker or Node APIs.

import { ORIGIN, front, markdown, path } from "./pages.js";
import { availability, escape, getButton, smartBanner } from "./render.js";

/** The pages, and those that say the same in another language. */
export const LANDING = [
  { page: "plex.html" },
  { page: "jellyfin.html" },
  { page: "de/serien-tracker.html", group: "tracker" },
  { page: "pt-br/acompanhar-series.html", group: "tracker" },
];

/**
 * Written, but not to be read yet: moved up into LANDING, it is a page. Only
 * people Trakt has let in by hand can connect until it grants Production
 * access (docs/TRAKT.md), and the page promises the connection to everybody.
 */
export const WAITING = [{ page: "trakt-alternative.html" }];

/** What the frame around the text says, in each language there is a page in. */
const WORDS = {
  en: {
    shots: ["Up Next: the episode you are on, for every series", "A series with its progress and where to watch it", "Episodes ticked season by season"],
    row: "Screenshots",
    privacy: "Privacy policy",
  },
  de: {
    shots: ["Als Nächstes: für jede Serie die Folge, bei der du bist", "Eine Serie mit Fortschritt und wo sie läuft", "Folgen, Staffel für Staffel abgehakt"],
    row: "Bilder aus der App, hier auf Englisch",
    english: true,
    privacy: "Datenschutz (Englisch)",
  },
  "pt-BR": {
    shots: ["A seguir: o episódio em que você está, em cada série", "Uma série com o progresso e onde assistir", "Episódios marcados, temporada por temporada"],
    row: "Imagens do app, aqui em inglês",
    english: true,
    privacy: "Privacidade (em inglês)",
  },
};
const SHOTS = ["up-next", "title", "episodes"];

/** The Markdown file a page is written in. */
export function content({ page: file }) {
  return file.replace(/\.html$/, ".md");
}

/**
 * What a search engine may show about the app. Only while a listing is
 * public: before that there is nothing to install.
 */
function structuredData(env, { description, lang }) {
  const stores = [env.APP_STORE_URL, env.PLAY_URL].filter(Boolean);
  if (!stores.length) return "";
  const data = {
    "@context": "https://schema.org",
    "@type": "MobileApplication",
    name: "Watch Guru",
    description,
    inLanguage: lang,
    applicationCategory: "EntertainmentApplication",
    operatingSystem: [env.APP_STORE_URL && "iOS", env.PLAY_URL && "Android"].filter(Boolean).join(", "),
    installUrl: stores,
    offers: { "@type": "Offer", price: "0", priceCurrency: "USD" },
  };
  return `\n<script type="application/ld+json">${JSON.stringify(data).replaceAll("<", "\\u003c")}</script>`;
}

/**
 * A whole page. `all` holds the languages of the pages in its group, by file,
 * and `env` the store links as in wrangler.toml.
 */
export function landing(source, entry, all, env) {
  const { title, description, lang, source: src } = front(source);
  const words = WORDS[lang];
  const url = ORIGIN + path(entry);
  const group = entry.group ? LANDING.filter((other) => other.group === entry.group) : [];
  const languages = group
    .map((other) => `\n<link rel="alternate" hreflang="${escape(all[other.page])}" href="${escape(ORIGIN + path(other))}">`)
    .join("");
  const { body } = markdown(source);
  // The heading and the first paragraph, then the way to the app and what it looks like.
  const cut = body.indexOf("</p>") + "</p>".length;
  const button = `<div class="stores">${getButton(env, src, lang)}</div>`;
  const shots = SHOTS.map((name, i) =>
    `<li><img src="/shots/${name}.webp" alt="${escape(words.shots[i])}" width="480" height="1043" decoding="async"></li>`).join("\n");
  return `<!doctype html>
<html lang="${escape(lang)}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="dark light">
<title>${escape(title)} · Watch Guru</title>
<meta name="description" content="${escape(description)}">
<link rel="canonical" href="${escape(url)}">${languages}${smartBanner(env)}
<link rel="stylesheet" href="/styles.css">
<link rel="icon" href="/icon.png">
<meta property="og:type" content="website">
<meta property="og:site_name" content="Watch Guru">
<meta property="og:locale" content="${escape({ en: "en_US", de: "de_DE", "pt-BR": "pt_BR" }[lang])}">
<meta property="og:title" content="${escape(title)}">
<meta property="og:description" content="${escape(description)}">
<meta property="og:url" content="${escape(url)}">
<meta property="og:image" content="${ORIGIN}/og.jpg">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta property="og:image:alt" content="Watch Guru">
<meta name="twitter:card" content="summary_large_image">${structuredData(env, { description, lang })}
</head>
<body>
<main class="document landing">
<!-- Generated from website/content/ by website/tools/build-pages.js. Edit the Markdown, not this file. -->
<header>
<img class="icon" src="/icon.png" alt="Watch Guru" width="96" height="96">
${body.slice(0, cut)}
${button}
<p class="available">${escape(availability(env, lang))}</p>
</header>
<ul class="shots" tabindex="0" aria-label="${escape(words.row)}">
${shots}
</ul>${words.english ? `\n<p class="available">${escape(words.row)}.</p>` : ""}
${body.slice(cut).trim()}
${button}
</main>
<footer><a href="https://moonwiselabs.com/watch-guru">Watch Guru</a> · <a href="/privacy">${escape(words.privacy)}</a> · <a href="https://moonwiselabs.com">Moonwise Labs</a></footer>
</body>
</html>
`;
}
