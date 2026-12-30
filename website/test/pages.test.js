import { test } from "node:test";
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { SOURCES } from "../src/get.js";
import { LANDING } from "../src/landing.js";
import { ORIGIN, PAGES, inline, markdown, path, sitemap, slug } from "../src/pages.js";
import { build } from "../tools/build-pages.js";

const read = (path) => readFileSync(new URL(path, import.meta.url), "utf8");

test("the published pages match their sources (run node tools/build-pages.js)", () => {
  for (const [file, text] of build()) assert.equal(read(`../public/${file}`), text, file);
});

test("anchors the stores and the apps link to stay as they were", () => {
  assert.match(read("../public/privacy.html"), /<h2 id="deleting-your-account-and-your-data">/);
  assert.equal(slug("Who else sees it"), "who-else-sees-it");
  assert.equal(slug("Du behältst die Kontrolle"), "du-behältst-die-kontrolle");
});

test("comments in the source stay out of the page", () => {
  const { title, body } = markdown("---\ntitle: T\n---\n\n# T\n\n<!--\nnote\n-->\n\nText.\n");
  assert.equal(title, "T");
  assert.equal(body, "<h1>T</h1>\n<p>Text.</p>");
});

test("lists, continued lines and inline marks", () => {
  const { body } = markdown("- **Bold** item\n  goes on\n- [x](https://example.com) and `a<b`\n");
  assert.equal(body,
    '<ul>\n<li><strong>Bold</strong> item goes on</li>\n<li><a href="https://example.com">x</a> and <code>a&lt;b</code></li>\n</ul>');
});

test("steps are a numbered list, and end where another list begins", () => {
  const { body } = markdown("1. One\n2. Two\n\n- Dot\n");
  assert.equal(body, "<ol>\n<li>One</li>\n<li>Two</li>\n</ol>\n<ul>\n<li>Dot</li>\n</ul>");
});

test("only https links become links, and HTML is escaped", () => {
  assert.equal(inline("[x](javascript:alert(1))"), "[x](javascript:alert(1))");
  assert.equal(inline("<script>"), "&lt;script&gt;");
});

test("each page says to search engines what it is, and in which languages", () => {
  for (const entry of PAGES) {
    const html = read(`../public/${entry.page}`);
    const [, description] = /<meta name="description" content="([^"]+)">/.exec(html);
    assert.ok(description.length >= 50 && description.length <= 160, `${entry.page}: ${description.length}`);
    assert.ok(html.includes(`<link rel="canonical" href="${ORIGIN}${path(entry)}">`), entry.page);
  }
  for (const file of ["community-guidelines.html", "community-guidelines.de.html"]) {
    const html = read(`../public/${file}`);
    assert.ok(html.includes(`<link rel="alternate" hreflang="de" href="${ORIGIN}/community-guidelines.de">`), file);
    assert.ok(html.includes(`<link rel="alternate" hreflang="en" href="${ORIGIN}/community-guidelines">`), file);
  }
});

test("the sitemap has every page, and robots.txt names it", () => {
  const listed = read("../public/sitemap.xml");
  for (const entry of [...PAGES, ...LANDING]) assert.ok(listed.includes(`<loc>${ORIGIN}${path(entry)}</loc>`), entry.page);
  assert.match(sitemap(), /<loc>https:\/\/watchguru\.moonwiselabs\.com\/privacy<\/loc>/);
  assert.match(read("../public/robots.txt"), /^Sitemap: https:\/\/watchguru\.moonwiselabs\.com\/sitemap\.xml$/m);
});

test("the shared picture is small enough for chat apps", () => {
  assert.ok(readFileSync(new URL("../public/og.jpg", import.meta.url)).length < 100_000);
});

test("every picture a page shares is a file of this site", () => {
  const sources = ["../src/render.js", "../src/pages.js", "../src/landing.js"].map(read).join("\n");
  const names = [...sources.matchAll(/property="og:image" content="[^"]*\/([\w.-]+)">/g)].map((m) => m[1]);
  assert.equal(names.length, 4);
  for (const name of names) assert.ok(existsSync(new URL(`../public/${name}`, import.meta.url)), name);
  assert.match(read("../public/_redirects"), /^\/og\.png \/og\.jpg 301$/m);
});

test("pictures may be kept for a day, pages and styles are asked for again", () => {
  const rules = [...read("../public/_headers").matchAll(/^(\/\S+)\n {2}Cache-Control: (.+)$/gm)].map((m) => [m[1], m[2]]);
  assert.deepEqual(rules, [["/icon.png", "public, max-age=86400"], ["/og.jpg", "public, max-age=86400"]]);
});

test("the 404 page leads to the app, and says Get only once a store has it", () => {
  const config = read("../wrangler.toml");
  const isPublic = /^(PLAY_URL|APP_STORE_URL) = "[^"]+"/m.test(config);
  assert.ok(read("../public/404.html")
    .includes(`<a class="button" href="/get?src=not_found">${isPublic ? "Get" : "See"} Watch Guru</a>`));
  assert.ok(SOURCES.includes("not_found"));
});
