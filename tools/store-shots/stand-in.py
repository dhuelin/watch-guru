#!/usr/bin/env python3
"""A stand-in for TMDB that only knows the invented titles of catalogue.json.

    python3 tools/store-shots/stand-in.py [port]

Serves the TMDB endpoints the backend uses (TmdbMetadataProvider.java) and the
pictures in images/. Air dates count from today, so Up Next and Coming Up look
the same whenever the screenshots are taken. Python's standard library only.
"""
import datetime
import json
import re
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, unquote, urlparse

HERE = Path(__file__).resolve().parent
CATALOGUE = json.loads((HERE / "catalogue.json").read_text(encoding="utf-8"))
TITLES = {(t["type"], t["id"]): t for t in CATALOGUE["titles"]}
TODAY = datetime.date.today()
GENRES = {int(k): v for k, v in CATALOGUE["genres"].items()}
COUNTRIES = ("US", "GB", "DE", "CH", "AT", "ES", "MX", "FR", "CA", "BR")

# How many days from today the last season's last episode airs. The others of
# that season follow weekly before it; older seasons are a year apart.
LAST_EPISODE_IN = {101: 17, 102: 9, 103: -40, 104: 23, 105: 12, 106: -300, 107: 31, 108: -500, 109: -90}


def season_dates(title):
    """First to last air date of every season, as lists of dates."""
    seasons = title["seasons"]
    end = TODAY + datetime.timedelta(days=LAST_EPISODE_IN[title["id"]])
    dates = []
    for back, episodes in enumerate(reversed(seasons)):
        last = end - datetime.timedelta(days=364 * back)
        dates.insert(0, [last - datetime.timedelta(days=7 * (len(episodes) - 1 - i)) for i in range(len(episodes))])
    return dates


def released(title):
    if title["type"] == "tv":
        return season_dates(title)[0][0].isoformat()
    return f"{title['year']}-{title['id'] % 9 + 1:02d}-14" if title["year"] < TODAY.year else f"{title['year']}-01-01"


def summary(title):
    tv = title["type"] == "tv"
    return {
        "id": title["id"], "media_type": title["type"], "overview": title["overview"],
        ("name" if tv else "title"): title["name"],
        ("original_name" if tv else "original_title"): title["name"],
        ("first_air_date" if tv else "release_date"): released(title),
        "poster_path": f"/{title['slug']}-poster.jpg", "backdrop_path": f"/{title['slug']}-backdrop.jpg",
        "original_language": "en", "vote_average": title["vote"], "vote_count": 4200,
        "popularity": title["vote"] * 10, "adult": False, "genre_ids": title["genres"],
    }


def detail(title):
    body = summary(title) | {
        "tagline": title.get("tagline"), "status": "Released",
        "genres": [{"id": g, "name": GENRES[g]} for g in title["genres"]], "external_ids": {},
    }
    if title["type"] == "movie":
        return body | {"runtime": title["runtime"]}
    dates = season_dates(title)
    return body | {
        "status": "Returning Series" if dates[-1][-1] >= TODAY else "Ended",
        "last_air_date": dates[-1][-1].isoformat(), "episode_run_time": [title["runtime"]],
        "number_of_seasons": len(dates), "number_of_episodes": sum(map(len, dates)),
        "seasons": [{
            "id": title["id"] * 100 + n, "season_number": n, "name": f"Season {n}",
            "air_date": dates[n - 1][0].isoformat(), "episode_count": len(dates[n - 1]),
            "poster_path": f"/{title['slug']}-poster.jpg",
        } for n in range(1, len(dates) + 1)],
    }


def season(title, number):
    dates, names = season_dates(title)[number - 1], title["seasons"][number - 1]
    return {
        "id": title["id"] * 100 + number, "season_number": number, "name": f"Season {number}",
        "air_date": dates[0].isoformat(), "poster_path": f"/{title['slug']}-poster.jpg",
        "episodes": [{
            "id": title["id"] * 10000 + number * 100 + i, "season_number": number, "episode_number": i,
            "name": name, "overview": title["overview"], "air_date": dates[i - 1].isoformat(),
            "runtime": title["runtime"] + (i * 7) % 5 - 2, "vote_average": title["vote"],
            "still_path": f"/{title['slug']}-still-{(i + number) % 4 + 1}.jpg",
            "episode_type": "finale" if i == len(names) else "standard",
        } for i, name in enumerate(names, 1)],
    }


def service(entry, place):
    return {"provider_id": entry["id"], "provider_name": entry["name"],
            "logo_path": f"/service-{entry['id']}.jpg", "display_priority": place,
            "display_priorities": {c: place for c in COUNTRIES}}


def offers(title):
    s = [service(e, i) for i, e in enumerate(CATALOGUE["services"])]
    n = title["id"] % 3
    region = {"link": "https://example.com", "flatrate": [s[n], s[(n + 1) % 4]], "rent": [s[3]], "buy": [s[3], s[1]]}
    return {"id": title["id"], "results": {c: region for c in COUNTRIES}}


def page(titles):
    return {"page": 1, "total_pages": 1, "total_results": len(titles), "results": [summary(t) for t in titles]}


def answer(path, query):
    """The body for one TMDB path, or None for a 404."""
    titles = list(TITLES.values())
    if path == "/search/multi":
        words = query.get("query", [""])[0].lower().split()
        return page([t for t in titles if all(w in t["name"].lower() for w in words)])
    if path.startswith("/trending/"):
        return page(sorted(titles, key=lambda t: -t["vote"]))
    if m := re.fullmatch(r"/genre/(movie|tv)/list", path):
        return {"genres": [{"id": k, "name": v} for k, v in GENRES.items()]}
    if re.fullmatch(r"/watch/providers/(movie|tv)", path):
        return {"results": [service(e, i) for i, e in enumerate(CATALOGUE["services"])]}
    if m := re.fullmatch(r"/discover/(movie|tv)", path):
        return page([] if "with_original_language" in query else [t for t in titles if t["type"] == m[1]])
    if path.startswith("/find/"):
        return {"movie_results": [], "tv_results": []}
    if m := re.fullmatch(r"/(movie|tv)/(\d+)(/.*)?", path):
        title = TITLES.get((m[1], int(m[2])))
        rest = m[3] or ""
        if title is None:
            return None
        if not rest:
            return detail(title)
        if s := re.fullmatch(r"/season/(\d+)", rest):
            return season(title, int(s[1])) if 1 <= int(s[1]) <= len(title.get("seasons", [])) else None
        if rest == "/watch/providers":
            return offers(title)
        if rest == "/recommendations":
            return page([t for t in titles if t is not title and set(t["genres"]) & set(title["genres"])][:8])
        if rest in ("/credits", "/aggregate_credits"):
            return {"cast": [{"id": title["id"] * 10 + i, "name": n, "character": c, "order": i,
                              "roles": [{"character": c, "episode_count": 8}]}
                             for i, (n, c) in enumerate(title.get("cast", []))]}
    return None


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        url = urlparse(self.path)
        path = unquote(url.path)
        if path.startswith("/t/p/"):
            # /t/p/<size>/<file>; one size serves them all. The name alone is
            # used, so a request cannot leave the folder.
            file = HERE / "images" / Path(path).name
            return self.send(200, file.read_bytes(), "image/jpeg") if file.is_file() else self.send(404, b"", "text/plain")
        body = answer(path.removeprefix("/3"), parse_qs(url.query))
        if body is None:
            print("not served:", self.path, file=sys.stderr)
        self.send(404 if body is None else 200, json.dumps(body or {}).encode(), "application/json")

    def send(self, status, body, kind):
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8090
    print(f"Stand-in TMDB on localhost:{port}")
    ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()
