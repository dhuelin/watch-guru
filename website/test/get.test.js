import { test } from "node:test";
import assert from "node:assert/strict";
import worker from "../src/worker.js";
import { SOURCES, destination, platform, source } from "../src/get.js";

const IPHONE = "Mozilla/5.0 (iPhone; CPU iPhone OS 26_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.1 Mobile/15E148 Safari/604.1";
const ANDROID = "Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36";
const MAC = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.1 Safari/605.1.15";
const PLAY = "https://play.google.com/store/apps/details?id=dev.huelin.watchguru";
const APPLE = "https://apps.apple.com/app/id123456789";
const LANDING = "https://moonwiselabs.com/watch-guru";

function visit(path, { agent = IPHONE, method = "GET", vars = {} } = {}) {
  const points = [];
  const env = { PLAY_URL: "", APP_STORE_URL: "", GETS: { writeDataPoint: (p) => points.push(p) }, ...vars };
  const request = new Request(`https://watchguru.moonwiselabs.com${path}`, { method, headers: { "User-Agent": agent } });
  Object.defineProperty(request, "cf", { value: { country: "CH" } });
  return worker.fetch(request, env).then((response) => ({ response, points }));
}

test("only our own sources are kept", () => {
  const of = (query) => source(new URL(`https://x.test/get${query}`));
  for (const src of SOURCES) assert.equal(of(`?src=${src}`), src);
  assert.equal(of(""), "other");
  assert.equal(of("?src=a%26b%3Dc"), "other");
});

test("tells phones from everything else", () => {
  assert.equal(platform(IPHONE), "ios");
  assert.equal(platform(ANDROID), "android");
  assert.equal(platform(MAC), "other");
  assert.equal(platform(""), "other");
});

test("a phone goes to its store, with the source as that store reads it", () => {
  const env = { PLAY_URL: PLAY, APP_STORE_URL: APPLE, APP_STORE_PROVIDER: "118" };
  const play = new URL(destination("card_stats", "android", env, LANDING));
  assert.equal(play.searchParams.get("id"), "dev.huelin.watchguru");
  assert.equal(play.searchParams.get("referrer"), "utm_source=watchguru&utm_medium=card_stats");
  assert.equal(destination("list", "ios", env, LANDING), `${APPLE}?pt=118&ct=list&mt=8`);
  assert.equal(destination("list", "ios", { ...env, APP_STORE_PROVIDER: "" }, LANDING), APPLE);
  assert.equal(destination("list", "other", env, LANDING), `${LANDING}?src=list`);
});

test("until a listing is public, its phones go to the app's page", async () => {
  for (const agent of [IPHONE, ANDROID, MAC]) {
    const { response } = await visit("/get?src=profile", { agent });
    assert.equal(response.status, 302);
    assert.equal(response.headers.get("Location"), `${LANDING}?src=profile`);
    assert.equal(response.headers.get("Cache-Control"), "no-store");
  }
});

test("a visit is counted by source, phone and country, and nothing else", async () => {
  const { points } = await visit("/get?src=profile");
  assert.deepEqual(points, [{ indexes: ["profile"], blobs: ["profile", "ios", "CH"], doubles: [1] }]);
});

test("previews, scripts and HEAD are moved on but not counted", async () => {
  const others = [
    { agent: "WhatsApp/2.23.20.0" },
    { agent: "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)" },
    { agent: "facebookexternalhit/1.1" },
    { agent: "" },
    { method: "HEAD" },
  ];
  for (const options of others) {
    const { response, points } = await visit("/get", options);
    assert.equal(response.status, 302);
    assert.equal(points.length, 0);
  }
});

test("a count that fails does not stop the visitor", async () => {
  const broken = { GETS: { writeDataPoint: () => { throw new Error("down"); } } };
  assert.equal((await visit("/get", { vars: broken })).response.status, 302);
  assert.equal((await visit("/get/", { vars: { GETS: undefined } })).response.status, 302);
});

test("only GET and HEAD", async () => {
  assert.equal((await visit("/get", { method: "POST" })).response.status, 405);
});
