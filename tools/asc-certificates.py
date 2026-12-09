#!/usr/bin/env python3
"""List or revoke Apple Development certificates through the App Store Connect API.

Why: Release iOS archives on a fresh GitHub macOS runner with automatic
signing. Xcode finds no signing identity there, so it creates a new
"Apple Development" certificate with the API key on every run. The private
key dies with the runner, the certificate stays on the account, and after about
a dozen runs Apple refuses new ones ("Your account has reached the maximum
number of certificates"), so every archive fails.

    asc-certificates.py list
    asc-certificates.py revoke-serial SERIAL      # the one this run created
    asc-certificates.py revoke-stale [--hours N]  # leftovers of earlier runs

Only DEVELOPMENT certificates whose name is "Created via API" are touched:
those are the ones Xcode makes with an API key. Certificates made in Xcode
with an Apple ID, and every distribution certificate, are never revoked.
A revoked development certificate only invalidates development profiles;
TestFlight and App Store builds are signed for distribution by Apple's
cloud signing at export, so they are not affected.

Reads ASC_KEY_ID, ASC_ISSUER_ID and ASC_KEY_PATH (the .p8 file) from the
environment. Needs PyJWT and cryptography.
"""
import argparse
import datetime as dt
import json
import os
import sys
import time
import urllib.error
import urllib.request

import jwt

API = "https://api.appstoreconnect.apple.com/v1"
CI_NAME = "Created via API"


def token():
    with open(os.environ["ASC_KEY_PATH"]) as f:
        key = f.read()
    now = int(time.time())
    return jwt.encode(
        {"iss": os.environ["ASC_ISSUER_ID"], "iat": now, "exp": now + 600,
         "aud": "appstoreconnect-v1"},
        key, algorithm="ES256",
        headers={"kid": os.environ["ASC_KEY_ID"], "typ": "JWT"})


def call(method, url):
    req = urllib.request.Request(url, method=method,
                                 headers={"Authorization": f"Bearer {token()}"})
    try:
        with urllib.request.urlopen(req) as resp:
            body = resp.read()
    except urllib.error.HTTPError as e:
        sys.exit(f"{method} {url} -> HTTP {e.code}: {e.read().decode(errors='replace')[:500]}")
    return json.loads(body) if body else None


def certificates():
    url = (f"{API}/certificates?limit=200"
           "&fields[certificates]=name,displayName,certificateType,serialNumber,expirationDate")
    out = []
    while url:
        page = call("GET", url)
        out += page["data"]
        url = page.get("links", {}).get("next")
    return out


def is_ci(cert):
    a = cert["attributes"]
    return a["certificateType"] in ("DEVELOPMENT", "IOS_DEVELOPMENT") and CI_NAME in (
        (a.get("name") or "") + " " + (a.get("displayName") or ""))


def created(cert):
    # Development certificates are valid for one year from creation.
    exp = dt.datetime.fromisoformat(cert["attributes"]["expirationDate"].replace("Z", "+00:00"))
    return exp - dt.timedelta(days=365)


def revoke(cert):
    a = cert["attributes"]
    call("DELETE", f"{API}/certificates/{cert['id']}")
    print(f"Revoked {a['certificateType']} {a.get('displayName') or a.get('name')} "
          f"serial {a['serialNumber']} (created about {created(cert):%Y-%m-%d %H:%M} UTC)")


def main():
    p = argparse.ArgumentParser()
    sub = p.add_subparsers(dest="cmd", required=True)
    sub.add_parser("list")
    s = sub.add_parser("revoke-serial")
    s.add_argument("serial")
    s = sub.add_parser("revoke-stale")
    s.add_argument("--hours", type=float, default=2,
                   help="leave certificates younger than this (a build may be using them)")
    args = p.parse_args()

    certs = certificates()
    if args.cmd == "list":
        for c in sorted(certs, key=created):
            a = c["attributes"]
            print(f"{a['certificateType']:<22} {(a.get('displayName') or a.get('name') or '')[:40]:<40} "
                  f"created~{created(c):%Y-%m-%d %H:%M} ci={is_ci(c)}")
        print(f"{len(certs)} certificates, {sum(map(is_ci, certs))} made by CI")
    elif args.cmd == "revoke-serial":
        want = args.serial.upper().lstrip("0")
        match = [c for c in certs if is_ci(c)
                 and c["attributes"]["serialNumber"].upper().lstrip("0") == want]
        if not match:
            print(f"No CI development certificate with serial {args.serial}; nothing revoked.")
        for c in match:
            revoke(c)
    else:
        cutoff = dt.datetime.now(dt.timezone.utc) - dt.timedelta(hours=args.hours)
        stale = [c for c in certs if is_ci(c) and created(c) < cutoff]
        for c in stale:
            revoke(c)
        print(f"{len(stale)} stale CI development certificates revoked.")


if __name__ == "__main__":
    sys.exit(main())
