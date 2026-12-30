import { test } from "node:test";
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { SOURCES } from "../src/get.js";
import { LANDING, WAITING, content, landing } from "../src/landing.js";
import { front } from "../src/pages.js";

const read = (path) => readFileSync(new URL(path, import.meta.url), "utf8");
const text = (entry) => read(`../content/${content(entry)}`);
const every = [...LANDING, ...WAITING];
const languages = Object.fromEntries(every.map((entry) => [entry.page, front(text(entry)).lang]));
const render = (entry, env = {}) => landing(text(entry), entry, languages, env);
const plex = LANDING[0];

test("every page says what it is, in what a search result has room for", () => {
  for (const entry of every) {
    const { title, description, source } = front(text(entry));
    assert.ok(`${title} · Watch Guru`.length <= 60, `${entry.page}: title ${title.length}`);
    assert.ok(description.length >= 70 && description.length <= 160, `${entry.page}: description ${description.length}`);
    assert.ok(SOURCES.includes(source), `${entry.page}: ${source}`);
    const html = render(entry);
    assert.equal(html.match(/<h1>/g).length, 1, entry.page);
    assert.ok(html.includes(`<html lang="${languages[entry.page]}">`));
    for (const [, shot] of html.matchAll(/src="(\/shots\/[^"]+)"/g)) {
      assert.ok(existsSync(new URL(`../public${shot}`, import.meta.url)), shot);
    }
  }
});

test("each page counts its own visits", () => {
  const sources = every.map((entry) => front(text(entry)).source);
  assert.equal(new Set(sources).size, every.length);
  assert.equal(render(plex).match(/href="\/get\?src=landing_plex"/g).length, 2);
});

test("pages of one text in two languages name each other and themselves", () => {
  for (const entry of LANDING.filter((other) => other.group)) {
    const html = render(entry);
    assert.ok(html.includes('hreflang="de" href="https://watchguru.moonwiselabs.com/de/serien-tracker"'), entry.page);
    assert.ok(html.includes('hreflang="pt-BR" href="https://watchguru.moonwiselabs.com/pt-br/acompanhar-series"'), entry.page);
  }
  assert.ok(!render(plex).includes("hreflang"));
});

test("an install is only offered once a store listing is public", () => {
  const german = LANDING.find((entry) => entry.page.startsWith("de/"));
  const before = render(german);
  assert.ok(before.includes("Watch Guru ansehen") && before.includes("Kommt für iPhone und Android."));
  assert.ok(!before.includes("ld+json") && !before.includes("apple-itunes-app"));

  const after = render(german, { APP_STORE_URL: "https://apps.apple.com/app/id123456789" });
  assert.ok(after.includes("Watch Guru laden") && after.includes("Kostenlos für iPhone, kommt für Android."));
  assert.ok(after.includes('<meta name="apple-itunes-app" content="app-id=123456789">'));
  const data = JSON.parse(/<script type="application\/ld\+json">(.*?)<\/script>/.exec(after)[1]);
  assert.equal(data["@type"], "MobileApplication");
  assert.equal(data.operatingSystem, "iOS");
});

test("a page that waits is neither published nor linked", () => {
  for (const entry of WAITING) {
    assert.ok(!existsSync(new URL(`../public/${entry.page}`, import.meta.url)), entry.page);
    assert.ok(!read("../public/sitemap.xml").includes(entry.page.replace(".html", "")), entry.page);
  }
});
