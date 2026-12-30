// The privacy policy and community guidelines as pages of this site (#99).
// docs/*.md stays the one source; `node tools/build-pages.js` writes
// public/*.html from it, and test/pages.test.js fails when they differ.
// Only the Markdown those documents and content/ use: headings, paragraphs, "- " and "1. " lists
// (continued by indented lines), **bold**, *italic*, `code`, [links](https://…)
// and HTML comments, which are dropped. Pure, no Worker or Node APIs.

import { escape } from "./render.js";

export const ORIGIN = "https://watchguru.moonwiselabs.com";

/** The documents, the page each becomes, its language, and what a search result says under its title. */
export const PAGES = [
  { source: "PRIVACY.md", page: "privacy.html", lang: "en",
    description: "What Watch Guru stores about you, why, who else sees it, and how to export or delete it." },
  { source: "COMMUNITY-GUIDELINES.md", page: "community-guidelines.html", lang: "en",
    description: "What is welcome in Watch Guru’s Friends area, in names, notes and quizzes, what is not, and how to report it.",
    other: { href: "/community-guidelines.de", label: "Deutsch", lang: "de" } },
  { source: "COMMUNITY-GUIDELINES.de.md", page: "community-guidelines.de.html", lang: "de",
    description: "Was im Bereich „Freunde“ von Watch Guru willkommen ist, in Namen, Notizen und Quiz, was nicht, und wie du etwas meldest.",
    other: { href: "/community-guidelines", label: "English", lang: "en" } },
];

/** An anchor id as GitHub and kramdown make it, so old #links keep working. */
export function slug(text) {
  return text.toLowerCase().trim()
    .replace(/[^\p{L}\p{N}\s-]/gu, "")
    .replace(/\s/g, "-");
}

/** Inline Markdown to HTML; everything else is escaped. */
export function inline(text) {
  const parts = [];
  // Code spans first, so nothing inside them is read as Markdown.
  const pattern = /`([^`]+)`|\[([^\]]+)\]\((https:\/\/[^)\s"'<>]+)\)|\*\*(.+?)\*\*|\*(.+?)\*/g;
  let last = 0;
  for (const match of text.matchAll(pattern)) {
    parts.push(escape(text.slice(last, match.index)));
    const [, code, label, href, bold, italic] = match;
    if (code !== undefined) parts.push(`<code>${escape(code)}</code>`);
    else if (label !== undefined) parts.push(`<a href="${escape(href)}">${inline(label)}</a>`);
    else if (bold !== undefined) parts.push(`<strong>${inline(bold)}</strong>`);
    else parts.push(`<em>${inline(italic)}</em>`);
    last = match.index + match[0].length;
  }
  parts.push(escape(text.slice(last)));
  return parts.join("");
}

/** The values of a document's front matter, by name. */
export function front(source) {
  const [, block = ""] = /^---\n([\s\S]*?)\n---\n/.exec(source.replace(/\r\n/g, "\n")) ?? [];
  return Object.fromEntries([...block.matchAll(/^(\w+):\s*(.+)$/gm)].map(([, name, value]) => [name, value.trim()]));
}

/** The document's title (front matter) and its body as HTML. */
export function markdown(source) {
  let text = source.replace(/\r\n/g, "\n");
  const { title = "Watch Guru" } = front(text);
  text = text.replace(/^---\n[\s\S]*?\n---\n/, "").replace(/<!--[\s\S]*?-->/g, "");

  const html = [];
  let paragraph = [];
  let list = null; // items, each an array of lines
  let tag = "ul";
  const flushParagraph = () => {
    if (paragraph.length) html.push(`<p>${inline(paragraph.join(" "))}</p>`);
    paragraph = [];
  };
  const flushList = () => {
    if (list) html.push(`<${tag}>\n${list.map((item) => `<li>${inline(item.join(" "))}</li>`).join("\n")}\n</${tag}>`);
    list = null;
  };
  for (const raw of text.split("\n")) {
    const line = raw.trimEnd();
    const heading = /^(#{1,4})\s+(.+)$/.exec(line);
    if (heading) {
      flushParagraph(); flushList();
      const level = heading[1].length;
      const content = heading[2].trim();
      html.push(level === 1 ? `<h1>${inline(content)}</h1>` : `<h${level} id="${escape(slug(content))}">${inline(content)}</h${level}>`);
    } else if (/^(- |\d+\. )/.test(line)) {
      flushParagraph();
      const kind = line.startsWith("- ") ? "ul" : "ol";
      if (kind !== tag) flushList();
      tag = kind;
      list ??= [];
      list.push([line.replace(/^(- |\d+\. )/, "").trim()]);
    } else if (list && /^\s{2,}\S/.test(line)) {
      list[list.length - 1].push(line.trim());
    } else if (line.trim() === "") {
      flushParagraph(); flushList();
    } else {
      flushList();
      paragraph.push(line.trim());
    }
  }
  flushParagraph(); flushList();
  return { title, body: html.join("\n") };
}

/** Where a page is reached: the assets binding serves privacy.html as /privacy. */
export function path({ page: file }) {
  return `/${file.replace(/\.html$/, "")}`;
}

/** The pages for search engines. Profiles are not in it: they are their owners' to link. */
export function sitemap(landing = []) {
  const urls = [...landing, ...PAGES].map((entry) => `  <url><loc>${escape(ORIGIN + path(entry))}</loc></url>`);
  return `<?xml version="1.0" encoding="UTF-8"?>
<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
${urls.join("\n")}
</urlset>
`;
}

/** A whole page, in the site's look. */
export function page(source, entry) {
  const { lang, other, description } = entry;
  const url = ORIGIN + path(entry);
  // Each language names both, itself included, or search engines ignore them.
  const languages = other
    ? [[lang, url], [other.lang, ORIGIN + other.href]].sort()
      .map(([code, href]) => `\n<link rel="alternate" hreflang="${escape(code)}" href="${escape(href)}">`).join("")
    : "";
  const { title, body } = markdown(source);
  const switcher = other
    ? `<p class="lang"><a href="${escape(other.href)}" hreflang="${escape(other.lang)}" lang="${escape(other.lang)}">${escape(other.label)}</a></p>\n`
    : "";
  return `<!doctype html>
<html lang="${escape(lang)}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="dark light">
<title>${escape(title)}</title>
<meta name="description" content="${escape(description)}">
<link rel="canonical" href="${escape(url)}">${languages}
<link rel="stylesheet" href="/styles.css">
<link rel="icon" href="/icon.png">
<meta property="og:type" content="website">
<meta property="og:site_name" content="Watch Guru">
<meta property="og:title" content="${escape(title)}">
<meta property="og:description" content="${escape(description)}">
<meta property="og:url" content="${escape(url)}">
<meta property="og:image" content="${ORIGIN}/og.jpg">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta property="og:image:alt" content="Watch Guru">
<meta name="twitter:card" content="summary_large_image">
</head>
<body>
<main class="document">
<!-- Generated from docs/ by website/tools/build-pages.js. Edit the Markdown, not this file. -->
${switcher}${body}
<p class="back"><a href="https://moonwiselabs.com/watch-guru">Watch Guru</a></p>
</main>
</body>
</html>
`;
}
