#!/usr/bin/env python3
"""Check that the version in VERSION is the one both apps ship as.

VERSION at the repository root is the single place a release bumps. Android
reads it directly (android/app/build.gradle.kts). iOS cannot: XcodeGen reads
MARKETING_VERSION from ios/project.yml, once per target, and the widget
extension is rejected at install time if its version differs from the app's.
So this check holds project.yml to VERSION rather than trusting a person to
remember.

With --tag, also check that a release tag names this version, e.g. v1.2.0
for VERSION 1.2.0: a tag that disagrees would ship a build whose store
version is not the one the release page claims.

    python3 tools/check-version.py
    python3 tools/check-version.py --tag v1.2.0
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def main(argv):
    version = (ROOT / "VERSION").read_text().strip()
    errors = []
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        errors.append(f"VERSION is {version!r}; expected MAJOR.MINOR.PATCH, e.g. 1.2.0")

    found = re.findall(r'^\s*MARKETING_VERSION:\s*"?([^"\s]+)"?\s*$',
                       (ROOT / "ios/project.yml").read_text(), re.M)
    if not found:
        errors.append("ios/project.yml has no MARKETING_VERSION")
    for value in found:
        if value != version:
            errors.append(f"ios/project.yml has MARKETING_VERSION {value}, VERSION says {version}")

    if len(argv) == 2 and argv[0] == "--tag":
        if argv[1] != f"v{version}":
            errors.append(f"tag {argv[1]} does not match VERSION {version}; expected v{version}")
    elif argv:
        sys.exit("usage: check-version.py [--tag vX.Y.Z]")

    if errors:
        for e in errors:
            print(f"error: {e}")
        sys.exit(1)
    print(f"version {version}: VERSION and ios/project.yml ({len(found)} targets) agree"
          + (f", and so does tag {argv[1]}" if argv else ""))


if __name__ == "__main__":
    main(sys.argv[1:])
