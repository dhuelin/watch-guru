#!/usr/bin/env bash
# Watch Guru's true usage numbers, from the backend database (#322).
#
#   tools/stats.sh            # readable summary
#   tools/stats.sh --json     # the raw JSON
#
# Counts every account, unlike Firebase Analytics, which only sees people who
# agreed to analytics. Totals only, nothing about one person.
#
# The key is the Fly secret WATCH_GURU_ADMIN_STATS_KEY. The script takes it
# from $WATCH_GURU_ADMIN_STATS_KEY, or on a Mac from the Keychain entry
# "watch-guru-admin-stats" (docs/ANALYTICS.md "Reading the numbers").
# Needs curl and python3 (on a Mac, from the Xcode Command Line Tools).
set -euo pipefail

api=${WATCH_GURU_API_URL:-https://watch-guru-api.fly.dev}
key=${WATCH_GURU_ADMIN_STATS_KEY:-}
if [[ -z "$key" ]] && command -v security >/dev/null; then
  key=$(security find-generic-password -s watch-guru-admin-stats -w 2>/dev/null || true)
fi
if [[ -z "$key" ]]; then
  echo "No key: set WATCH_GURU_ADMIN_STATS_KEY or add the Keychain entry watch-guru-admin-stats." >&2
  exit 1
fi

# The key goes in through a header file on stdin, so it never shows in ps.
json=$(printf 'X-Watch-Guru-Admin-Key: %s\n' "$key" |
  curl -fsS --max-time 60 -H @- "$api/api/v1/admin/stats") || {
  echo "The backend did not answer with numbers (wrong key, or not deployed yet: a 404 means either)." >&2
  exit 1
}

if [[ "${1:-}" == "--json" ]]; then
  printf '%s\n' "$json"
  exit 0
fi

STATS_JSON=$json python3 - <<'PY'
import json, os
s = json.loads(os.environ['STATS_JSON'])
a, act, f = s["accounts"], s["active"], s["features"]
def kv(d): return ", ".join(f"{k} {v}" for k, v in d.items()) or "none"
print(f"Watch Guru usage at {s['generatedAt']}")
print(f"Accounts   {a['total']} (new: {a['newLast7Days']} in 7 days, {a['newLast30Days']} in 30); sign-in: {kv(a['bySignIn'])}")
print(f"Active     {act['last1Day']} in 24 hours, {act['last7Days']} in 7 days, {act['last30Days']} in 30 days")
print(f"Features   taste setup done {f['tasteSetupFinished']}, Friends profiles {f['friendsProfiles']}, follows {f['acceptedFollows']}, lists {f['customLists']}")
print(f"Connected  {kv(f['connectionsByService'])}")
print(f"Syncs (7d) {kv(f['syncRunsLast7DaysByStatus'])}")
print()
print(f"{'Week of':<12}{'sign-ups':>9}{'active':>8}{'by hand':>9}  watched (manual / sync / import)")
for w in s["weeks"]:
    o = w["watchedByOrigin"]
    print(f"{w['weekOf']:<12}{w['signUps']:>9}{w['active']:>8}{w.get('loggedByHand', '-'):>9}  {o.get('manual',0)} / {o.get('streaming_sync',0)} / {o.get('file_import',0)}")
print("By hand: people who logged a viewing themselves (no sync, no import, not a title only set to Watched).")
print("Active per week reads low before the last 5 weeks: old sessions are cleared.")

PY
