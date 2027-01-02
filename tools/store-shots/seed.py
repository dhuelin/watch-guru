#!/usr/bin/env python3
"""Fill a local backend with the account the store screenshots show.

    python3 tools/store-shots/seed.py <backend log file> [backend url]

Signs up through the API with email and password (the local backend writes the
codes to its log, WATCH_GURU_MAIL_LOG_CODES), then watches, rates, lists and
befriends the way the apps would; only the day sharing began is set in the
database (DATABASE_URL, with psql). Every name is invented. It refuses any host
but this machine.
"""
import base64
import datetime
import hashlib
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

LOG = Path(sys.argv[1])
DATABASE = os.environ["DATABASE_URL"]
BASE = sys.argv[2] if len(sys.argv) > 2 else "http://localhost:8080"
if urllib.parse.urlparse(BASE).hostname not in ("localhost", "127.0.0.1"):
    sys.exit("Only a backend on this machine is seeded.")

# For this local backend only; capture.py types the same two.
EMAIL, PASSWORD = "robin@example.com", "local-screenshots"
TV, MOVIE = "TV_SERIES", "MOVIE"
NOW = datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0)


class Account:
    def __init__(self, email, name, region="US"):
        self.token = None
        verifier = "v" * 50
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
        self.post("/api/v1/auth/password/sign-up", email=email, password=PASSWORD, challenge=challenge)
        self.token = self.post("/api/v1/auth/password/verify", email=email, password=PASSWORD,
                               code=mailed_code(email), verifier=verifier)["accessToken"]
        self.call("PATCH", "/api/v1/me", dict(displayName=name, region=region, timeZone="UTC"))

    def call(self, method, path, body=None):
        request = urllib.request.Request(BASE + path, method=method,
                                         data=None if body is None else json.dumps(body).encode())
        request.add_header("Content-Type", "application/json")
        request.add_header("Accept-Language", "en")
        if self.token:
            request.add_header("Authorization", f"Bearer {self.token}")
        for _ in range(8):
            try:
                with urllib.request.urlopen(request) as response:
                    text = response.read()
                    return json.loads(text) if text else None
            except urllib.error.HTTPError as error:
                if error.code == 429:  # the backend's own rate limit
                    time.sleep(min(int(error.headers.get("Retry-After") or 10), 60) + 1)
                    continue
                if error.code in (502, 503, 504):  # just started, and still slow to reach the stand-in
                    time.sleep(5)
                    continue
                sys.exit(f"{method} {path}: {error.code} {error.read().decode()[:400]}")
        sys.exit(f"{method} {path}: still refused")

    def get(self, path):
        return self.call("GET", path)

    def post(self, path, **body):
        return self.call("POST", path, body)

    def add(self, kind, provider_id, status="WATCHLIST"):
        return self.post("/api/v1/me/watchlist", titleType=kind, providerId=provider_id, status=status)

    def episodes(self, title_id):
        seasons = self.get(f"/api/v1/titles/{title_id}/seasons")["seasons"]
        return {(s["seasonNumber"], e["episodeNumber"]): e["id"] for s in seasons for e in s["episodes"]}


def mailed_code(email):
    for _ in range(40):
        mails = re.findall(rf"Mail not sent \(no Resend key\) to {re.escape(email)}: .*?(\b\d{{6}}\b)",
                           LOG.read_text(encoding="utf-8", errors="replace"), re.S)
        if mails:
            return mails[-1]
        time.sleep(0.25)
    sys.exit(f"No code for {email} in {LOG}")


def evening(days_ago, minute=0):
    """An evening that many days ago, never in the future."""
    at = (NOW - datetime.timedelta(days=days_ago)).replace(hour=19, minute=0, second=0) + datetime.timedelta(minutes=minute)
    return min(at, NOW - datetime.timedelta(minutes=30)).isoformat().replace("+00:00", "Z")


def main():
    me = Account(EMAIL, "Robin Vale")
    me.call("PUT", "/api/v1/me/taste/preferences", dict(kinds="BOTH", genres=["DRAMA", "MYSTERY", "SCIFI"]))
    me.call("POST", "/api/v1/me/taste/finish")

    status = {101: "WATCHING", 102: "WATCHING", 103: "WATCHING", 104: "WATCHING", 105: "WATCHING", 106: "WATCHING",
              107: "WATCHING", 108: "WATCHING", 109: "WATCHING"}
    films = {n: "WATCHLIST" for n in range(201, 213)}
    item = {}
    for provider_id, state in films.items():
        item[provider_id] = me.add(MOVIE, provider_id, state)
    for provider_id, state in status.items():
        item[provider_id] = me.add(TV, provider_id, state)
    title = {provider_id: entry["title"]["id"] for provider_id, entry in item.items()}
    episode = {(p, s, e): i for p in status for (s, e), i in me.episodes(title[p]).items()}

    def see(provider_id, season, number, days_ago, minute=0):
        me.post("/api/v1/me/watch-events/episode", episodeId=episode[provider_id, season, number],
                watchedAt=evening(days_ago, minute))

    def film(provider_id, days_ago):
        me.post("/api/v1/me/watch-events/movie", titleId=title[provider_id], watchedAt=evening(days_ago, 30))

    # The year before: whole seasons, two episodes an evening.
    earlier = [(101, 1, 8, 335), (102, 1, 8, 300), (102, 2, 8, 262), (105, 1, 8, 205), (108, 1, 6, 170), (106, 1, 4, 96)]
    for provider_id, season, count, start in earlier:
        for number in range(1, count + 1):
            see(provider_id, season, number, start - (number - 1) // 2 * 3, (number - 1) % 2 * 60)
    for provider_id, days_ago in ((204, 240), (212, 190), (205, 140), (208, 118), (201, 75)):
        film(provider_id, days_ago)

    # The last 38 evenings, one each, no gap: the streak. Nothing is seen
    # before it aired (LAST_EPISODE_IN in stand-in.py).
    streak = [(108, 2, n) for n in range(1, 7)] + [(103, 1, n) for n in range(1, 7)] + [(103, 2, n) for n in range(1, 4)]
    streak += [(109, 1, 1), (109, 1, 2), 203, 210]
    recent = {37 - i: s for i, s in enumerate(streak)}
    later = [(105, 2, 1), (102, 3, 1), (101, 2, 1), (107, 1, 1), (102, 3, 2), (105, 2, 2), (101, 2, 2), (104, 1, 1),
             (102, 3, 3), (107, 1, 2), (101, 2, 3), (101, 2, 4)]
    for i, what in enumerate(later):
        recent[11 - i] = what
    fill = [d for d in range(38) if d not in recent]
    for days_ago, what in recent.items():
        film(what, days_ago) if isinstance(what, int) else see(*what, days_ago)
    # Evenings left over are second viewings of an old favourite.
    for i, days_ago in enumerate(fill):
        see(106, 1, i % 4 + 1, days_ago)

    me.call("PATCH", f"/api/v1/me/watchlist/{item[109]['id']}", dict(status="ON_HOLD"))
    for provider_id, rating in ((102, 9), (101, 9), (106, 10), (108, 8), (103, 8), (203, 9), (210, 9), (204, 8), (201, 8), (212, 7)):
        me.call("PATCH", f"/api/v1/me/watchlist/{item[provider_id]['id']}", dict(rating=rating))
    me.call("PUT", "/api/v1/me/favourites", dict(titleIds=[title[n] for n in (102, 106, 203, 210)]))

    for name, about, members in (
            ("Rainy Sundays", "Slow, warm and a little sad", (204, 201, 106, 209, 203)),
            ("With Mia", "No watching ahead!", (104, 101, 211, 205)),
            ("Space, mostly", None, (102, 105, 202, 207, 210))):
        made = me.post("/api/v1/me/lists", name=name, **({"description": about} if about else {}))
        for n in members:
            me.post(f"/api/v1/me/lists/{made['id']}/items", titleId=title[n])

    guidelines = me.get("/api/v1/social/me")["guidelinesVersion"]

    def shared_for_long(handle):
        # The feed shows only what was watched while sharing was on, and no
        # request can say that it was on earlier.
        subprocess.run(["psql", "-qv", "ON_ERROR_STOP=1", DATABASE, "-c",
                        "UPDATE social_profile SET share_watching_since = now() - interval '90 days', "
                        f"created_at = now() - interval '90 days' WHERE handle = '{handle}'"], check=True)

    def join(account, handle, name):
        account.call("PUT", "/api/v1/social/me", dict(handle=handle, name=name, visibility="EVERYONE",
                                                      acceptedGuidelinesVersion=guidelines, shareWatching=True))
        account.handle = handle
        shared_for_long(handle)

    join(me, "robinvale", "Robin Vale")
    friends = []
    # What each saw lately: (series, season, episodes) or a film, and how many hours ago.
    for handle, name, seen in (
            ("miahart", "Mia Hartmann", [((104, 1, (1, 2)), 3), (211, 27)]),
            ("leotanner", "Leo Tanner", [((102, 3, (4,)), 5), (203, 50)]),
            ("samokoye", "Sam Okoye", [(202, 20), ((107, 1, (2, 3)), 44)]),
            ("ninawells", "Nina Wells", [((103, 2, (6,)), 23), ((101, 2, (5,)), 70)])):
        friend = Account(f"{handle}@example.com", name)
        join(friend, handle, name)
        for what, hours in reversed(seen):
            at = NOW - datetime.timedelta(hours=hours)
            if isinstance(what, int):
                friend.add(MOVIE, what)
                friend.post("/api/v1/me/watch-events/movie", titleId=title[what], watchedAt=at.isoformat().replace("+00:00", "Z"))
            else:
                provider_id, season, numbers = what
                friend.add(TV, provider_id, "WATCHING")
                for i, number in enumerate(numbers):
                    friend.post("/api/v1/me/watch-events/episode", episodeId=episode[provider_id, season, number],
                                watchedAt=(at + datetime.timedelta(minutes=50 * i)).isoformat().replace("+00:00", "Z"))
        me.call("PUT", f"/api/v1/social/users/{handle}/follow")
        friend.call("PUT", "/api/v1/social/users/robinvale/follow")
        for other in friends:  # a like needs a follow
            friend.call("PUT", f"/api/v1/social/users/{other.handle}/follow")
            other.call("PUT", f"/api/v1/social/users/{handle}/follow")
        friends.append(friend)
    feed = me.get("/api/v1/social/feed")["items"]
    for i, entry in enumerate(feed):
        if i % 2 == 0:
            me.call("PUT", f"/api/v1/social/viewings/{entry['id']}/like")
        for friend in friends[: (i * 2 + 1) % 4]:
            if friend.handle != entry["handle"]:
                friend.call("PUT", f"/api/v1/social/viewings/{entry['id']}/like")
    friends[0].post("/api/v1/social/recommendations", to=["robinvale"], titleId=title[209], note="This one is so you. Probably.")

    stats = me.get("/api/v1/me/stats")
    up_next = me.get("/api/v1/me/up-next")
    coming = me.get("/api/v1/me/coming-up")
    print(json.dumps(dict(titles=title, stats={k: v for k, v in stats.items() if not isinstance(v, (list, dict))},
                          up_next=len(up_next), coming_up=len(coming), feed=len(feed)), indent=1))


if __name__ == "__main__":
    main()
