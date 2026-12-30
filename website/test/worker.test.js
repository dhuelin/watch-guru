import { test, beforeEach } from "node:test";
import assert from "node:assert/strict";
import worker from "../src/worker.js";

const assets = {
  async fetch(request) {
    const path = new URL(request.url ?? request).pathname;
    // Like the real binding: "/x.html" redirects to "/x".
    if (path.endsWith(".html")) return new Response("", { status: 307, headers: { Location: path.slice(0, -5) } });
    return new Response(`asset ${path}`, { status: 200 });
  },
};
const env = { API_BASE: "https://api.test", WEB_KEY: "k".repeat(40), PLAY_URL: "https://play.test", ASSETS: assets };
const body = { handle: "fan", name: "Fan", stats: { hoursLast12Months: 0, episodes: 0, films: 0, currentStreakDays: 0 }, favourites: [], recent: [] };

let calls;
function api(status, json, headers = {}) {
  globalThis.fetch = async (url, init) => {
    calls.push({ url, init });
    return new Response(json ? JSON.stringify(json) : "", { status, headers });
  };
}
function get(path, headers = {}) {
  return new Request(`https://watchguru.moonwiselabs.com${path}`, { headers });
}

beforeEach(() => { calls = []; delete globalThis.caches; });

test("renders a profile, vouching for the visitor with the key", async () => {
  api(200, body);
  const res = await worker.fetch(get("/u/Fan", { "CF-Connecting-IP": "198.51.100.7" }), env);
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("Cache-Control"), "private, max-age=60");
  assert.match(res.headers.get("Content-Security-Policy"), /default-src 'none'/);
  assert.match(await res.text(), /Fan \(@fan\)/);
  assert.equal(calls[0].url, "https://api.test/api/v1/public/profiles/Fan");
  assert.equal(calls[0].init.headers["X-Watch-Guru-Web-Key"], env.WEB_KEY);
  assert.equal(calls[0].init.headers["X-Watch-Guru-Web-Client"], "198.51.100.7");
  assert.equal(calls[0].init.cache, "no-store");
});

test("a page that is off or unknown is the 404 page, never cached", async () => {
  api(404);
  const res = await worker.fetch(get("/u/nobody"), env);
  assert.equal(res.status, 404);
  assert.equal(res.headers.get("Cache-Control"), "no-store");
  assert.equal(await res.text(), "asset /404");
});

test("rate limits and backend failures get their own pages", async () => {
  api(429, null, { "Retry-After": "12" });
  let res = await worker.fetch(get("/u/fan"), env);
  assert.equal(res.status, 429);
  assert.equal(res.headers.get("Retry-After"), "12");

  api(503);
  res = await worker.fetch(get("/u/fan"), env);
  assert.equal(res.status, 502);

  globalThis.fetch = async () => { throw new Error("down"); };
  res = await worker.fetch(get("/u/fan"), env);
  assert.equal(res.status, 502);
});

test("invalid handles and other paths never reach the API", async () => {
  api(200, body);
  for (const path of ["/u/a", "/u/../admin", "/u/fan%3Cx", "/privacy"]) {
    await worker.fetch(get(path), env);
  }
  assert.equal(calls.length, 0);
});

test("the edge keeps a page 4 minutes, keyed by the lower-case handle", async () => {
  const store = new Map();
  globalThis.caches = { default: {
    async match(req) { return store.get(req.url)?.clone(); },
    async put(req, res) { store.set(req.url, res); },
  } };
  api(200, body);
  await worker.fetch(get("/u/FAN"), env);
  const stored = store.get("https://watchguru.moonwiselabs.com/u/fan");
  assert.equal(stored.headers.get("Cache-Control"), "public, max-age=240");
  const hit = await worker.fetch(get("/u/fan"), env);
  assert.equal(calls.length, 1);
  assert.equal(hit.headers.get("Cache-Control"), "private, max-age=60");
});

test("a shared list link hands over to the app without calling the API", async () => {
  api(200, body);
  const res = await worker.fetch(get("/l/AbC-def_123456789012"), env);
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("X-Robots-Tag"), "noindex");
  const html = await res.text();
  assert.ok(html.includes('href="watchguru://lists/shared/AbC-def_123456789012"'));
  assert.equal(calls.length, 0);
  const bad = await worker.fetch(get("/l/short"), env);
  assert.equal(bad.status, 404);
});

test("the landing page moves to the studio site", async () => {
  for (const path of ["/", "/index.html"]) {
    const res = await worker.fetch(get(path), env, {});
    assert.equal(res.status, 301);
    assert.equal(res.headers.get("Location"), "https://moonwiselabs.com/watch-guru");
  }
});

test("the old host moves every link to the new one, keeping path and query", async () => {
  const res = await worker.fetch(new Request("https://watchguru.huelin.dev/u/fan?x=1"), env);
  assert.equal(res.status, 301);
  assert.equal(res.headers.get("Location"), "https://watchguru.moonwiselabs.com/u/fan?x=1");
  assert.equal(calls.length, 0);
});

test("app links: iOS for shared lists and titles only, Android only once a key is set (#256)", async () => {
  const ios = await worker.fetch(get("/.well-known/apple-app-site-association"), env);
  assert.equal(ios.status, 200);
  assert.equal(ios.headers.get("Content-Type"), "application/json");
  const aasa = await ios.json();
  assert.deepEqual(aasa.applinks.details[0].appIDs, ["P46W22T3X8.dev.huelin.watchguru"]);
  assert.deepEqual(aasa.applinks.details[0].components.map((c) => c["/"]), ["/l/*", "/t/movie/*", "/t/tv/*"]);

  const none = await worker.fetch(get("/.well-known/assetlinks.json"), env);
  assert.equal(none.status, 404);
  const set = await worker.fetch(get("/.well-known/assetlinks.json"), { ...env, ANDROID_CERT_SHA256: "aa:bb, CC:DD" });
  assert.equal(set.status, 200);
  const links = await set.json();
  assert.equal(links[0].target.package_name, "dev.huelin.watchguru");
  assert.deepEqual(links[0].target.sha256_cert_fingerprints, ["AA:BB", "CC:DD"]);
  const other = await worker.fetch(get("/.well-known/security.txt"), env);
  assert.equal(await other.text(), "asset /.well-known/security.txt");
  assert.equal(calls.length, 0);
});

test("a shared title is rendered from the catalogue, for everybody the same (#466)", async () => {
  api(200, { titleId: 7, titleType: "TV_SERIES", title: "Severance", year: 2022, posterUrl: "https://image.tmdb.org/t/p/w342/s.jpg" });
  const res = await worker.fetch(get("/t/tv/95396"), env);
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("X-Robots-Tag"), "noindex");
  assert.equal(calls[0].url, "https://api.test/api/v1/public/titles/tv/95396");
  assert.match(await res.text(), /<h1>Severance<\/h1>/);
});

test("a title that is not in the catalogue, or no title at all, is the 404 page", async () => {
  api(404);
  assert.equal((await worker.fetch(get("/t/movie/1"), env)).status, 404);
  assert.equal(calls.length, 1);
  for (const path of ["/t/person/1", "/t/tv/0", "/t/tv/1e3", "/t/tv/", "/t/tv/1/x"]) {
    assert.equal((await worker.fetch(get(path), env)).status, 404, path);
  }
  assert.equal(calls.length, 1);
});

test("the edge keeps a title apart from the film or series with the same number", async () => {
  const store = new Map();
  globalThis.caches = { default: {
    async match(req) { return store.get(req.url)?.clone(); },
    async put(req, res) { store.set(req.url, res); },
  } };
  api(200, { titleId: 7, titleType: "TV_SERIES", title: "Severance" });
  await worker.fetch(get("/t/tv/5"), env);
  const hit = await worker.fetch(get("/t/tv/5/?x=1"), env);
  assert.equal(calls.length, 1);
  assert.equal(hit.headers.get("X-Robots-Tag"), "noindex");
  await worker.fetch(get("/t/movie/5"), env);
  assert.equal(calls.length, 2);
  assert.deepEqual([...store.keys()].map((url) => new URL(url).pathname), ["/t/tv/5", "/t/movie/5"]);
});
