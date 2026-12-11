#!/usr/bin/env python3
"""Each Android language folder asks the backend for its own catalogue language.

`content_language` in values-<code>/strings.xml is not copy: it is the
language the app asks the backend to translate the TMDB catalogue into. A new
values-<code> folder that forgot it would silently ask for English, and a
translator who "translated" it would ask for nonsense. (Everything else about
translations is checked by dhuelin/app-ci's shared check, see l10n.json and
.github/workflows/translations.yml.)

    python3 tools/check-content-language.py
"""

from __future__ import annotations

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

RES = Path(__file__).resolve().parent.parent / "android/app/src/main/res"
KEY = "content_language"


def main() -> int:
    problems = []
    for folder in sorted(RES.glob("values*")):
        strings = folder / "strings.xml"
        # Language folders only (values, values-de, values-pt-rBR), not values-night etc.
        if not strings.exists() or not re.fullmatch(r"values(-[a-z]{2,3}(-r[A-Z]{2})?)?", folder.name):
            continue
        code = "en" if folder.name == "values" else folder.name.removeprefix("values-").split("-r")[0]
        found = {e.get("name"): "".join(e.itertext()) for e in ET.parse(strings).getroot() if e.tag == "string"}
        if found.get(KEY) != code:
            problems.append(f"{folder.name}/strings.xml: {KEY!r} is {found.get(KEY)!r}; it must be {code!r}")
    for problem in problems:
        print(problem, file=sys.stderr)
    if problems:
        return 1
    print(f"{KEY} matches every Android language folder")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
