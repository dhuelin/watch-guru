#!/usr/bin/env python3
"""The two apps say the same thing in the same words (#459).

docs/DESIGN.md wants identical wording on both platforms. Three things are
compared between the iOS catalogue and Android's strings:

1. The same English has the same translations.
2. No two English texts are nearly the same: that is one message written twice.
   What must differ (Android says "touch & hold", iOS "touch and hold") is in
   DIFFERENT_ON_PURPOSE, with the reason.
3. Words the terminology table retired do not come back.

A text only one app has is fine: the apps are built differently.

    python3 tools/check-copy-parity.py
"""

from __future__ import annotations

import difflib
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
IOS = ROOT / "ios/WatchGuru/Resources/Localizable.xcstrings"
ANDROID = ROOT / "android/app/src/main/res"
LANGUAGES = {"de": "values-de", "es": "values-es", "fr": "values-fr", "pt-BR": "values-pt"}

# How alike two texts must be to count as one message, and how long: short
# labels ("Remove", "Remove list") are alike without being the same.
ALIKE = 0.86
SHORTEST = 18

RETIRED = [
    (re.compile(r"(?<![\w-])movies?\b", re.IGNORECASE), '"film"'),
    (re.compile(r"\bnot for me\b", re.IGNORECASE), '"Not interested"'),
    (re.compile(r"\bdiary\b", re.IGNORECASE), '"History"'),
    (re.compile(r"\byour watchlist\b"), '"Watchlist", with its capital'),
]
# Other products' own names for things.
NAMES = re.compile(r"tvtime-movies|TodoMovies|Trakt watchlist")

# iOS text -> why Android's differs.
DIFFERENT_ON_PURPOSE: dict[str, str] = {
    "Swipe an episode to mark it watched, or touch and hold it to mark all up to here.":
        'Android\'s own name for the gesture is "touch & hold"',
    "The username is only needed if other people watch things on the same server. "
    "Without it, only viewing your server marks as yours is recorded.":
        "under the username field on Android, under the whole section on iOS",
    "Export my data: a ZIP file with your history, library, lists and ratings, which Watch Guru and other apps can import.":
        "a footer for two rows on iOS, a line in its own row on Android",
}
# English text -> why its translations differ.
TRANSLATED_ON_PURPOSE: dict[str, str] = {}

PLACEHOLDER = re.compile(r"%(?:\d+\$)?(?:arg|@|lld|ld|d|s|(?:\.\d+)?f)")


def plain(text: str) -> str:
    """Without what only the platform decides: placeholders, escapes, an end mark."""
    text = PLACEHOLDER.sub("%", text).replace("%%", "%")
    text = text.replace("’", "'").replace("“", '"').replace("”", '"')
    return re.sub(r"\s+", " ", text).strip()


def label(text: str) -> str:
    return plain(text).rstrip(".…:")


def ios() -> dict[str, dict[str, str]]:
    """English -> language -> text. Texts with a plural are left to check-translations."""
    found = {}
    for key, entry in json.loads(IOS.read_text(encoding="utf-8"))["strings"].items():
        texts = {
            language: value["stringUnit"]["value"]
            for language, value in entry.get("localizations", {}).items()
            if "stringUnit" in value
        }
        if texts:
            found[texts.pop("en", key)] = texts
    return found


def android_file(directory: str) -> dict[str, str]:
    def text(element: ET.Element) -> str:
        raw = "".join(element.itertext())
        raw = re.sub(r"\\u([0-9a-fA-F]{4})", lambda m: chr(int(m[1], 16)), raw)
        return re.sub(r"\\(.)", lambda m: "\n" if m[1] == "n" else m[1], raw)

    root = ET.parse(ANDROID / directory / "strings.xml").getroot()
    return {e.get("name"): text(e) for e in root if e.tag == "string" and e.get("translatable") != "false"}


def main() -> int:
    problems = []
    apple = ios()
    english = android_file("values")
    translated = {language: android_file(directory) for language, directory in LANGUAGES.items()}

    by_text: dict[str, list[str]] = {}
    for name, text in english.items():
        by_text.setdefault(plain(text), []).append(name)

    compared = 0
    for text, translations in apple.items():
        names = by_text.get(plain(text), [])
        if not names or text in TRANSLATED_ON_PURPOSE:
            continue
        for language, value in translations.items():
            others = {plain(translated[language][name]) for name in names if name in translated[language]}
            compared += 1
            # One English word can need two translations ("Series"): one of
            # Android's has to be the one iOS uses.
            if others and plain(value) not in others:
                problems.append(f"{text!r} in {language}: iOS {value!r}, Android {sorted(others)} ({', '.join(names)})")

    shared = set(by_text) & {plain(text) for text in apple}
    only_android = {text: names for text, names in by_text.items() if text not in shared and len(text) >= SHORTEST}
    for text in apple:
        mine = plain(text)
        if mine in shared or len(mine) < SHORTEST or text in DIFFERENT_ON_PURPOSE:
            continue
        for other, names in only_android.items():
            # iOS has a heading ("No likes yet") and a sentence where Android
            # has both in one text, and only one of them ends a line in a stop.
            if label(other) == label(mine) or label(other).endswith(". " + label(mine)):
                continue
            matcher = difflib.SequenceMatcher(None, label(mine), label(other))
            if matcher.real_quick_ratio() >= ALIKE and matcher.quick_ratio() >= ALIKE and matcher.ratio() >= ALIKE:
                problems.append(f"one message, two wordings: iOS {text!r}, Android {other!r} ({', '.join(names)})")

    texts = [("iOS", text, text) for text in apple] + [("Android", name, text) for name, text in english.items()]
    for app, where, text in texts:
        for pattern, instead in RETIRED:
            if pattern.search(NAMES.sub("", text)):
                problems.append(f"{app} {where!r} uses a word the copy table retired; it is {instead}: {text!r}")

    for stale in [text for text in (*DIFFERENT_ON_PURPOSE, *TRANSLATED_ON_PURPOSE) if text not in apple]:
        problems.append(f"{stale!r} is excused in this script but no longer in the iOS catalogue")

    for problem in problems:
        print(problem, file=sys.stderr)
    if problems:
        return 1
    print(f"{len(shared)} texts are the same in both apps, and so are their {compared} translations")
    return 0


if __name__ == "__main__":
    sys.exit(main())
