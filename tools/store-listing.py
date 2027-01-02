#!/usr/bin/env python3
"""Check the store texts and write the page they are pasted from.

    python3 tools/store-listing.py          # check, and rewrite listing.md
    python3 tools/store-listing.py --check  # check, and fail if listing.md is stale

docs/store/listing.json is the only source of the texts on both store pages.
docs/store/listing.md shows the same texts, one block per console field.

Checked: every locale has every field, no field is empty or over the store's
limit, both stores have the same locales, App Store keywords have no spaces
and repeat no word of the locale's name or subtitle (Apple searches the three
together, so a repeat is wasted), no other product is named outside the
descriptions (guideline 2.3.7, Play's metadata policy), and no App Store text
speaks of Android (2.3.10). Keywords are counted in bytes, as Apple's
reference says, and are longer than two characters.
"""
import argparse
import json
import re
import sys
import unicodedata
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "docs/store/listing.json"
PAGE = ROOT / "docs/store/listing.md"

STORES = {"googlePlay": "Google Play", "appStore": "App Store"}
LOCALES = {
    "en-US": "English (US)",
    "de-DE": "German",
    "es-ES": "Spanish (Spain)",
    "fr-FR": "French (France)",
    "pt-BR": "Portuguese (Brazil)",
}
FIELDS = {
    "title": "App name",
    "shortDescription": "Short description",
    "fullDescription": "Full description",
    "name": "Name",
    "subtitle": "Subtitle",
    "promotionalText": "Promotional text",
    "keywords": "Keywords",
    "description": "Description",
}
DESCRIPTIONS = {"fullDescription", "description"}
OTHER_PLATFORM = ("android", "google play", "material 3")
OTHER_PRODUCTS = ("trakt", "plex", "jellyfin", "emby", "letterboxd", "imdb", "netflix",
                  "tv time", "tmdb", "justwatch", "android", "google")


def size(field, text):
    """How much of the store's limit a text uses."""
    return len(text.encode("utf-8")) if field == "keywords" else len(text)


def words(text):
    return set(re.findall(r"\w+", text.lower()))


def problems(listing):
    found = []
    for store in STORES:
        limits = listing["_limits"][store]
        if set(listing[store]) != set(LOCALES):
            found.append(f"{store}: locales are {sorted(listing[store])}, expected {sorted(LOCALES)}")
        for locale, texts in listing[store].items():
            if set(texts) != set(limits):
                found.append(f"{store} {locale}: fields are {sorted(texts)}, expected {sorted(limits)}")
            for field, text in texts.items():
                where = f"{store} {locale} {field}"
                if not text.strip():
                    found.append(f"{where}: empty")
                if text != text.strip() or text != unicodedata.normalize("NFC", text):
                    found.append(f"{where}: space at an end, or accents as separate characters")
                if field not in DESCRIPTIONS and "\n" in text:
                    found.append(f"{where}: a line break in a one-line field")
                if field in limits and size(field, text) > limits[field]:
                    found.append(f"{where}: {size(field, text)}, the limit is {limits[field]}")
                if store == "appStore":
                    foreign = [p for p in OTHER_PLATFORM if p in text.lower()]
                    if foreign:
                        found.append(f"{where}: speaks of Android ({', '.join(foreign)})")
                if field not in DESCRIPTIONS:
                    named = [p for p in OTHER_PRODUCTS if re.search(rf"\b{p}\b", text.lower())]
                    if named:
                        found.append(f"{where}: names another product ({', '.join(named)})")
            keywords = texts.get("keywords")
            if keywords is not None:
                where = f"{store} {locale} keywords"
                if re.search(r"\s", keywords):
                    found.append(f"{where}: contains a space; each one costs a character")
                terms = keywords.lower().split(",")
                if "" in terms or len(terms) != len(set(terms)):
                    found.append(f"{where}: an empty or doubled keyword")
                short = [term for term in terms if len(term) < 3]
                if short:
                    found.append(f"{where}: under three characters: {', '.join(short)}")
                repeated = set(terms) & words(texts.get("name", "") + " " + texts.get("subtitle", ""))
                if repeated:
                    found.append(f"{where}: already in the name or subtitle: {', '.join(sorted(repeated))}")
    return found


def page(listing):
    out = [
        "# Store texts, ready to paste",
        "",
        "Written by `python3 tools/store-listing.py` from [`listing.json`](listing.json).",
        "Change that file, not this one. In brackets: characters used (keywords: bytes)",
        "and the store's limit.",
    ]
    for store, store_name in STORES.items():
        for locale, language in LOCALES.items():
            out += ["", f"## {store_name}: {language}"]
            for field, limit in listing["_limits"][store].items():
                text = listing[store][locale][field]
                out += ["", f"**{FIELDS[field]}** ({size(field, text)} of {limit})", "", "```", text, "```"]
    return "\n".join(out) + "\n"


def main():
    parser = argparse.ArgumentParser(description="Check the store texts and write listing.md.")
    parser.add_argument("--check", action="store_true", help="fail if listing.md is stale, write nothing")
    check = parser.parse_args().check
    listing = json.loads(SOURCE.read_text(encoding="utf-8"))
    found = problems(listing)
    if found:
        sys.exit("\n".join(found))
    text = page(listing)
    if check:
        if not PAGE.exists() or PAGE.read_text(encoding="utf-8") != text:
            sys.exit(f"{PAGE.relative_to(ROOT)} is stale; run python3 tools/store-listing.py")
        print("Store texts are within their limits, and listing.md is current.")
    else:
        PAGE.write_text(text, encoding="utf-8")
        print(f"Wrote {PAGE.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
