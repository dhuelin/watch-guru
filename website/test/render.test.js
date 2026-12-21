import { test } from "node:test";
import assert from "node:assert/strict";
import { count, day, escape, initial, poster, renderProfile } from "../src/render.js";

const env = { PLAY_URL: "https://play.google.com/store/apps/details?id=dev.huelin.watchguru", APP_STORE_URL: "" };
const origin = "https://watchguru.moonwiselabs.com";

const profile = {
  handle: "film_fan",
  name: "Film <Fan>",
  stats: { hoursLast12Months: 1, episodes: 2, films: 1, currentStreakDays: 0 },
  favourites: [
    { titleId: 1, title: "Heat", titleType: "MOVIE", year: 1995, posterUrl: "https://image.tmdb.org/t/p/w342/heat.jpg" },
    { titleId: 2, title: "<script>alert(1)</script>", titleType: "MOVIE", posterUrl: "javascript:alert(1)" },
  ],
  recent: [
    { title: "Severance", titleType: "SERIES", episodeCount: 3, watchedOn: "2026-12-10" },
    { title: "Severance", titleType: "SERIES", episodeCount: 1, episodeCode: "S02E03", episodeName: "Who Is Alive?", watchedOn: "2026-12-09" },
    { title: "Heat", titleType: "MOVIE", episodeCount: 0, watchedOn: "2026-12-01" },
  ],
};

test("escapes every user-written value", () => {
  assert.equal(escape(`<a href="x">'&`), "&lt;a href=&quot;x&quot;&gt;&#39;&amp;");
  const html = renderProfile(profile, env, origin);
  assert.ok(!html.includes("<script>alert"));
  assert.ok(html.includes("&lt;script&gt;alert(1)&lt;/script&gt;"));
  assert.ok(html.includes("Film &lt;Fan&gt;"));
});

test("only TMDB https posters are used", () => {
  assert.equal(poster("https://image.tmdb.org/t/p/w342/a.jpg"), "https://image.tmdb.org/t/p/w342/a.jpg");
  assert.equal(poster("javascript:alert(1)"), null);
  assert.equal(poster("https://evil.example/a.jpg"), null);
  assert.equal(poster('https://image.tmdb.org/t/p/a.jpg" onerror="x'), null);
  const html = renderProfile(profile, env, origin);
  assert.ok(!html.includes("javascript:"));
});

test("plurals come from the plural rules", () => {
  assert.equal(count(1, "film", "films"), "1 film");
  assert.equal(count(0, "film", "films"), "0 films");
  assert.equal(count(1200, "hour", "hours"), "1,200 hours");
  assert.equal(count(undefined, "day", "days"), "0 days");
});

test("dates are calendar days, not shifted by time zones", () => {
  assert.equal(day("2026-12-01"), "1 Dec 2026");
  assert.equal(day("nonsense"), "nonsense");
});

test("shows stats, favourites, recent viewings, OG tags and store links", () => {
  const html = renderProfile(profile, env, origin);
  assert.match(html, /<title>Film &lt;Fan&gt; \(@film_fan\) on Watch Guru<\/title>/);
  assert.ok(html.includes('<link rel="canonical" href="https://watchguru.moonwiselabs.com/u/film_fan">'));
  assert.ok(html.includes('content="https://watchguru.moonwiselabs.com/og.png"'));
  assert.ok(html.includes("1 film, 2 episodes. Favourites: Heat"));
  assert.ok(html.includes("3 episodes"));
  assert.ok(html.includes("S02E03 · Who Is Alive?"));
  assert.ok(html.includes(">Film<"));
  assert.ok(html.includes("Google Play"));
  assert.ok(!html.includes("App Store"));
});

test("leaves out empty sections", () => {
  const html = renderProfile({ ...profile, favourites: [], recent: [] }, env, origin);
  assert.ok(!html.includes("Favourite four"));
  assert.ok(!html.includes("Recently watched"));
});

test("the avatar letter keeps emoji whole, and posters are decorative", () => {
  assert.equal(initial("dana"), "D");
  assert.equal(initial("🇨🇭 Zurich"), "🇨🇭");
  const html = renderProfile(profile, env, origin);
  assert.ok(html.includes('alt=""'));
  assert.ok(html.includes("Day streak"));
});
