// /get?src=<where the link was>: the one link every surface uses to send
// somebody to the app (#428). It counts the visit and moves it on to the
// store of the phone it came from. Pure, so `node --test` covers it.

/** Where a /get link can stand. Anything else counts as "other". */
export const SOURCES = [
  "card_stats", "card_favourites", "card_log", "card_wrap",
  "profile", "list", "title", "invite", "app_help", "reddit", "landing", "not_found",
  "landing_plex", "landing_jellyfin", "landing_trakt", "landing_de", "landing_pt",
];

/** The `src` of a request, or "other": what is stored is always one of ours. */
export function source(url) {
  const given = url.searchParams.get("src") ?? "";
  return SOURCES.includes(given) ? given : "other";
}

/** An iPad on its default "desktop" setting says it is a Mac, and is counted as one. */
export function platform(userAgent) {
  if (/iPhone|iPad|iPod/i.test(userAgent)) return "ios";
  if (/Android/i.test(userAgent)) return "android";
  return "other";
}

/**
 * Where a visit goes: its phone's store once that listing is live, with the
 * source in the way each store reads it, and the app's page until then and on
 * everything that is not a phone.
 */
export function destination(src, phone, env, landing) {
  if (phone === "android" && env.PLAY_URL) {
    // Firebase Analytics reads this and puts it on `first_open` by itself.
    const url = new URL(env.PLAY_URL);
    url.searchParams.set("referrer", `utm_source=watchguru&utm_medium=${src}`);
    return url.href;
  }
  if (phone === "ios" && env.APP_STORE_URL) {
    const url = new URL(env.APP_STORE_URL);
    // App Store Connect lists a campaign only with the provider token.
    if (env.APP_STORE_PROVIDER) {
      url.searchParams.set("pt", env.APP_STORE_PROVIDER);
      url.searchParams.set("ct", src);
      url.searchParams.set("mt", "8");
    }
    return url.href;
  }
  const url = new URL(landing);
  url.searchParams.set("src", src);
  return url.href;
}

// Link previews and crawlers follow a link nobody tapped. The same rule as
// moonwiselabs.com: browsers start like this, scripts rarely do.
const BOT = /bot[/;)]|\(compatible;|crawl|spider|slurp|preview|monitor|uptime|headless|lighthouse|facebookexternalhit|inspectiontool|googleother|externalagent|embedly/i;

/**
 * Counts one visit: where the link stood, the kind of phone and the country.
 * Never the IP address, the user agent, a cookie or any identifier
 * (docs/PRIVACY.md, "Our website").
 */
export function count(request, env, src, phone) {
  try {
    const agent = request.headers.get("User-Agent") ?? "";
    if (!env.GETS || request.method !== "GET") return;
    if (!/^Mozilla\/5\.0 \(/.test(agent) || BOT.test(agent)) return;
    env.GETS.writeDataPoint({
      indexes: [src],
      blobs: [src, phone, request.cf?.country ?? ""],
      doubles: [1],
    });
  } catch {
    // Counting must never stand between a visitor and the app.
  }
}
