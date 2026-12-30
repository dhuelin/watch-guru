#!/usr/bin/env python3
"""The French copy keeps to one voice and to French spacing.

Two things that crept in with a batch of new strings, one screen at a time
(#464): "tu" on the Trakt and Plex screens of an app that says "vous", and
plain spaces where a line must not break. docs/LOCALISATION.md has the rules.
A "tu" imperative ("Réessaie") passes: "Garde votre liste" is spelt the same
and is right.

    python3 tools/check-french.py
"""

from __future__ import annotations

import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ANDROID = ROOT / "android/app/src/main/res/values-fr/strings.xml"
RULES = [
    (re.compile(r"\b(tu|toi|ta|ton|tes|te)\b|\bt['’]", re.IGNORECASE), 'says "tu"; the French copy says "vous"'),
    (re.compile(r" [?!;:]| »|« "), "a plain space where the line must not break (U+202F before ? ! ;, U+00A0 before : and inside « »)"),
]


def values(node: object):
    """Every string value under a String Catalog localisation."""
    if isinstance(node, dict):
        if "stringUnit" in node:
            yield node["stringUnit"]["value"]
        for child in node.values():
            yield from values(child)


def french():
    for entry in ET.parse(ANDROID).getroot():
        for element in [entry, *entry]:
            if element.text and element.text.strip():
                yield ANDROID, entry.get("name"), "".join(element.itertext()).replace("\\'", "'")
    for catalogue in sorted((ROOT / "ios").glob("*/Resources/*.xcstrings")):
        for key, entry in json.loads(catalogue.read_text(encoding="utf-8"))["strings"].items():
            for value in values(entry.get("localizations", {}).get("fr", {})):
                yield catalogue, key, value


def main() -> int:
    checked = 0
    problems = []
    for path, key, value in french():
        checked += 1
        problems += [f"{path.relative_to(ROOT)}: {key!r}: {what}: {value}" for rule, what in RULES if rule.search(value)]
    for problem in problems:
        print(problem, file=sys.stderr)
    if problems:
        return 1
    print(f"{checked} French texts say vous and break nowhere they must not")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
