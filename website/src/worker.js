// watchguru.moonwiselabs.com: static pages from public/, and /u/<handle> rendered
// from the backend's public profile endpoint (#258). See website/README.md.
import { count, destination, platform, source } from "./get.js";
import { renderListInvite, renderProfile, renderTitle } from "./render.js";

const PROFILE = /^\/u\/([A-Za-z0-9_]{3,30})\/?$/;
// Share tokens are 128 random bits in URL-safe Base64 (22 characters).
const SHARED_LIST = /^\/l\/([A-Za-z0-9_-]{16,64})\/?$/;
// A title by TMDB's kind and number, as TMDB's own addresses have it (#466).
const TITLE = /^\/t\/(movie|tv)\/([1-9]\d{0,11})\/?$/;
// The app's page lives on the studio site; this host keeps profiles and lists.
const GET_APP = /^\/get\/?$/;
const HOST = "watchguru.moonwiselabs.com";
const OLD_HOST = "watchguru.huelin.dev";
const STUDIO_PAGE = "https://moonwiselabs.com/watch-guru";
// The apps that may open /l/ links straight away (#256), checked by iOS and
// Android against these two files before they take a link from the browser.
const IOS_APP_ID = "P46W22T3X8.dev.huelin.watchguru";
const ANDROID_PACKAGE = "dev.huelin.watchguru";

/** iOS's Universal Links: only shared lists, never profiles. */
export function appleAppSiteAssociation() {
  return {
    applinks: {
      details: [{ appIDs: [IOS_APP_ID], components: [
        { "/": "/l/*", comment: "A shared list" },
        { "/": "/t/movie/*", comment: "A shared film" },
        { "/": "/t/tv/*", comment: "A shared series" },
      ] }],
    },
  };
}

/**
 * Android's App Links, for the signing keys in ANDROID_CERT_SHA256 (comma-
 * separated SHA-256 fingerprints, Play's app signing key first). Null while
 * that is empty: no file is better than one that names no key.
 */
export function assetLinks(env) {
  const prints = (env.ANDROID_CERT_SHA256 ?? "").split(",").map((p) => p.trim().toUpperCase()).filter(Boolean);
  if (!prints.length) return null;
  return [{
    relation: ["delegate_permission/common.handle_all_urls"],
    target: { namespace: "android_app", package_name: ANDROID_PACKAGE, sha256_cert_fingerprints: prints },
  }];
}

function json(value) {
  return new Response(JSON.stringify(value), {
    status: 200,
    headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=3600" },
  });
}

// Switching the page off must show within 5 minutes (docs/PRIVACY.md): the
// edge keeps a page 4 minutes and a browser 1 more (private, so no shared
// proxy adds its own minute). The API response itself is never cached.
const EDGE_SECONDS = 240;
const BROWSER_SECONDS = 60;

const SECURITY_HEADERS = {
  "Content-Security-Policy":
    "default-src 'none'; img-src 'self' https://image.tmdb.org; style-src 'self'; " +
    "base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
  "X-Content-Type-Options": "nosniff",
  "Referrer-Policy": "strict-origin-when-cross-origin",
  "Strict-Transport-Security": "max-age=31536000",
};

function html(body, status, extra = {}) {
  return new Response(body, {
    status,
    headers: { "Content-Type": "text/html; charset=utf-8", ...SECURITY_HEADERS, ...extra },
  });
}

// Asset paths without ".html": the assets binding redirects "/404.html" to
// "/404" (html_handling auto-trailing-slash).
const FALLBACK = '<!DOCTYPE html><html lang="en"><meta charset="utf-8"><title>Watch Guru</title><p>Watch Guru</p></html>';

async function page(env, origin, path, status, extra = {}) {
  const asset = await env.ASSETS.fetch(new Request(`${origin}${path}`));
  return html(asset.ok ? asset.body : FALLBACK, status, { "Cache-Control": "no-store", ...extra });
}

export function profile(request, env, handle, cache, ctx) {
  return rendered(request, env, {
    path: `/u/${handle.toLowerCase()}`,
    api: `/api/v1/public/profiles/${encodeURIComponent(handle)}`,
    render: (profile, origin) => renderProfile(profile, env, origin),
  }, cache, ctx);
}

function title(request, env, kind, id, cache, ctx) {
  return rendered(request, env, {
    path: `/t/${kind}/${id}`,
    api: `/api/v1/public/titles/${kind}/${id}`,
    render: (title, origin) => renderTitle(title, kind, id, env, origin),
    headers: { "X-Robots-Tag": "noindex" },
  }, cache, ctx);
}

/** A page made from one answer of the public API, kept at the edge for a few minutes. */
async function rendered(request, env, { path, api: route, render, headers = {} }, cache, ctx) {
  const origin = new URL(request.url).origin;
  const key = new Request(`${origin}${path}`);
  const hit = cache ? await cache.match(key) : undefined;
  if (hit) {
    // The stored copy says 4 minutes for the edge; a browser gets 1.
    const response = new Response(hit.body, hit);
    response.headers.set("Cache-Control", `private, max-age=${BROWSER_SECONDS}`);
    return response;
  }

  let api;
  try {
    api = await fetch(`${env.API_BASE}${route}`, {
      headers: {
        Accept: "application/json",
        ...(env.WEB_KEY ? { "X-Watch-Guru-Web-Key": env.WEB_KEY } : {}),
        "X-Watch-Guru-Web-Client": request.headers.get("CF-Connecting-IP") ?? "",
      },
      cache: "no-store",
    });
  } catch {
    return page(env, origin, "/unavailable", 502);
  }

  if (api.status === 404) return page(env, origin, "/404", 404);
  if (api.status === 429) {
    return page(env, origin, "/busy", 429, { "Retry-After": api.headers.get("Retry-After") ?? "60" });
  }
  if (!api.ok) return page(env, origin, "/unavailable", 502);

  let body;
  try {
    body = render(await api.json(), origin);
  } catch {
    return page(env, origin, "/unavailable", 502);
  }
  const response = html(body, 200, { ...headers, "Cache-Control": `private, max-age=${BROWSER_SECONDS}` });
  if (cache) {
    const stored = html(body, 200, { ...headers, "Cache-Control": `public, max-age=${EDGE_SECONDS}` });
    const put = cache.put(key, stored);
    if (ctx?.waitUntil) ctx.waitUntil(put);
    else await put;
  }
  return response;
}

/** The measured install link (#428). Never cached, or the next tap would not be counted. */
function getApp(request, env, url) {
  if (request.method !== "GET" && request.method !== "HEAD") {
    return new Response(null, { status: 405, headers: { Allow: "GET, HEAD" } });
  }
  const src = source(url);
  const phone = platform(request.headers.get("User-Agent") ?? "");
  count(request, env, src, phone);
  return new Response(null, {
    status: 302,
    headers: {
      ...SECURITY_HEADERS,
      Location: destination(src, phone, env, STUDIO_PAGE),
      "Cache-Control": "no-store",
      "X-Robots-Tag": "noindex",
    },
  });
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    // The old host answers for links from earlier builds, but only moves them on,
    // so each page has one address for search engines and the edge cache.
    if (url.hostname === OLD_HOST) {
      return Response.redirect(`https://${HOST}${url.pathname}${url.search}`, 301);
    }
    if (url.pathname === "/" || url.pathname === "/index.html") {
      return Response.redirect(`${STUDIO_PAGE}${url.search}`, 301);
    }
    if (GET_APP.test(url.pathname)) return getApp(request, env, url);
    if (url.pathname === "/.well-known/apple-app-site-association") return json(appleAppSiteAssociation());
    if (url.pathname === "/.well-known/assetlinks.json") {
      const links = assetLinks(env);
      return links ? json(links) : page(env, url.origin, "/404", 404);
    }
    const match = PROFILE.exec(url.pathname);
    const list = match ? null : SHARED_LIST.exec(url.pathname);
    const shared = TITLE.exec(url.pathname);
    if (!match && !list && !shared) {
      // /l/ or /t/ with something malformed: the 404 page rather than the Worker's nothing.
      if (/^\/[lt]\//.test(url.pathname)) return page(env, url.origin, "/404", 404);
      return env.ASSETS.fetch(request);
    }
    if (request.method !== "GET" && request.method !== "HEAD") {
      return new Response(null, { status: 405, headers: { Allow: "GET, HEAD" } });
    }
    if (list) {
      // The same for every token; nothing of the list is on it.
      return html(renderListInvite(list[1], env, url.origin), 200, {
        "Cache-Control": "public, max-age=3600",
        "X-Robots-Tag": "noindex",
      });
    }
    if (shared) return title(request, env, shared[1], shared[2], globalThis.caches?.default, ctx);
    return profile(request, env, match[1], globalThis.caches?.default, ctx);
  },
};
