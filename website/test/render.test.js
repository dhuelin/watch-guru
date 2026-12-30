import { test } from "node:test";
import assert from "node:assert/strict";
import { count, day, escape, initial, poster, renderListInvite, renderProfile, renderTitle } from "../src/render.js";

const env = { PLAY_URL: "", APP_STORE_URL: "" };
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

test("shows stats, favourites, recent viewings, OG tags and the way to the app", () => {
  const html = renderProfile(profile, env, origin);
  assert.match(html, /<title>Film &lt;Fan&gt; \(@film_fan\) on Watch Guru<\/title>/);
  assert.ok(html.includes('<link rel="canonical" href="https://watchguru.moonwiselabs.com/u/film_fan">'));
  assert.ok(html.includes('content="https://watchguru.moonwiselabs.com/og.jpg"'));
  assert.ok(html.includes("1 film, 2 episodes. Favourites: Heat"));
  assert.ok(html.includes("3 episodes"));
  assert.ok(html.includes("S02E03 · Who Is Alive?"));
  assert.ok(html.includes(">Film<"));
  assert.ok(html.includes("Follow Film &lt;Fan&gt; on Watch Guru"));
  assert.ok(html.includes('href="/get?src=profile"'));
  assert.ok(html.includes('href="watchguru://profiles/film_fan"'));
});

test("credits TMDB for what comes from it, and only then", () => {
  const notice = "This product uses the TMDB API but is not endorsed or certified by TMDB.";
  const credit = (changes) => renderProfile({ ...profile, ...changes }, env, origin).split("<footer>")[1];
  assert.ok(credit({}).includes('Titles and posters from <a href="https://www.themoviedb.org/">TMDB</a>. ' + notice));
  assert.ok(credit({ favourites: [] }).includes("Titles from <a"));
  assert.ok(!credit({ favourites: [], recent: [] }).includes("TMDB"));
  assert.ok(renderTitle({ titleId: 1, title: "Heat", titleType: "MOVIE" }, "movie", "1", env, origin).includes(notice));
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

test("a shared list's page leads to the app, or to getting it", () => {
  const html = renderListInvite("AbC-def_123456789012", env, origin);
  assert.ok(html.includes('href="watchguru://lists/shared/AbC-def_123456789012"'));
  assert.ok(html.includes('href="/get?src=list"'));
});

test("Safari's app banner comes with the App Store listing", () => {
  assert.ok(!renderProfile(profile, env, origin).includes("apple-itunes-app"));
  const live = { ...env, APP_STORE_URL: "https://apps.apple.com/app/id123456789" };
  assert.ok(renderProfile(profile, live, origin)
    .includes('<meta name="apple-itunes-app" content="app-id=123456789, app-argument=watchguru://profiles/film_fan">'));
  assert.ok(renderListInvite("AbC-def_123456789012", live, origin)
    .includes("app-argument=watchguru://lists/shared/AbC-def_123456789012"));
});

test("an install is only offered once a store listing is public", () => {
  const none = renderProfile(profile, env, origin);
  assert.ok(none.includes("Coming to iPhone and Android."));
  assert.ok(none.includes("See Watch Guru") && !none.includes("Get Watch Guru"));
  const play = renderProfile(profile, { ...env, PLAY_URL: "https://play.test" }, origin);
  assert.ok(play.includes("Free for Android, coming to iPhone.") && play.includes("Get Watch Guru"));
});

test("structured data names the person, and no name can end it", () => {
  const html = renderProfile({ handle: "ann", name: "</script><b>Ann" }, {}, "https://watchguru.moonwiselabs.com");
  const [, data] = /<script type="application\/ld\+json">(.*?)<\/script>/.exec(html);
  const { "@type": type, url, mainEntity } = JSON.parse(data);
  assert.equal(type, "ProfilePage");
  assert.equal(url, "https://watchguru.moonwiselabs.com/u/ann");
  assert.deepEqual(mainEntity, { "@type": "Person", name: "</script><b>Ann", alternateName: "@ann" });
});

test("a title's page: escaped, with its poster in the preview, TMDB named, and the way into the app", () => {
  const html = renderTitle({
    titleId: 12, titleType: "MOVIE", title: "<b>Heat</b>", year: 1995,
    posterUrl: "https://image.tmdb.org/t/p/w342/heat.jpg", overview: "A \"thief\" & a cop.",
  }, "movie", "949", env, origin);
  assert.ok(!html.includes("<b>Heat"));
  assert.ok(html.includes("<title>&lt;b&gt;Heat&lt;/b&gt; (1995) on Watch Guru</title>"));
  assert.ok(html.includes("A &quot;thief&quot; &amp; a cop."));
  assert.ok(html.includes('<meta property="og:image" content="https://image.tmdb.org/t/p/w342/heat.jpg">'));
  assert.ok(html.includes("Film · 1995"));
  assert.ok(html.includes('href="watchguru://titles/12"') && html.includes('href="/get?src=title"'));
  assert.ok(html.includes("not endorsed or certified by TMDB"));
});

test("a title without a year, a plot or a poster still has a page", () => {
  const html = renderTitle({ titleId: 3, titleType: "TV_SERIES", title: "New" }, "tv", "5", env, origin);
  assert.ok(html.includes("<title>New on Watch Guru</title>") && html.includes('<p class="handle">Series</p>'));
  assert.ok(html.includes('<div class="poster blank" aria-hidden="true">N</div>') && !html.includes("and poster"));
  assert.ok(html.includes("/og.jpg") && !html.includes("undefined") && !html.includes("null"));
});
