#!/usr/bin/env python3
"""Check the signed archive carries the entitlements the app needs.

Build 102 went out with no entitlements at all (XcodeGen had written an empty
file), and nothing failed until Sign in with Apple did on a phone. The export
keeps these keys (it only swaps aps-environment for production), so checking
the archive catches it before anything is uploaded.

Run by Release iOS (dhuelin/app-ci ios-testflight.yml) with ARCHIVE set:

    ARCHIVE=/path/WatchGuru.xcarchive python3 tools/check-ios-entitlements.py
"""
import os
import plistlib
import subprocess
import sys

APP = "Products/Applications/WatchGuru.app"
GROUP = ["group.dev.huelin.watchguru"]
KEYCHAIN = ["P46W22T3X8.dev.huelin.watchguru"]
NEED = {
    APP: {"com.apple.developer.applesignin": ["Default"],
          "aps-environment": None,
          "com.apple.security.application-groups": GROUP,
          "keychain-access-groups": KEYCHAIN,
          # Shared-list links open the app (#256).
          "com.apple.developer.associated-domains": ["applinks:watchguru.moonwiselabs.com"]},
    APP + "/PlugIns/WatchGuruWidgets.appex": {"com.apple.security.application-groups": GROUP,
                                             "keychain-access-groups": KEYCHAIN},
}


def entitlements(path):
    out = subprocess.run(["codesign", "-d", "--entitlements", "-", "--xml", path],
                         capture_output=True, check=True).stdout
    # plistlib, not plutil: plutil reads the dots in these keys as a path.
    return plistlib.loads(out) if out.strip() else {}


def main():
    archive = os.environ["ARCHIVE"]
    missing = []
    for bundle, keys in NEED.items():
        found = entitlements(os.path.join(archive, bundle))
        for key, want in keys.items():
            if key not in found or (want is not None and found[key] != want):
                missing.append(f"{os.path.basename(bundle)}:{key}={found.get(key)!r}")
    if missing:
        print("::error::Wrong or missing entitlements in the signed archive: " + ", ".join(missing)
              + ". Check the entitlements: blocks in ios/project.yml.")
        sys.exit(1)
    print("Entitlements present in the app and the widget.")


if __name__ == "__main__":
    main()
