#!/usr/bin/env python3
"""Checks the iOS string catalogue against the code that uses it.

SwiftUI localises a literal passed to `Text`, `Button`, `Label` and friends by
treating the literal itself as the key. That makes the catalogue additive and
safe -- a missing key falls back to the literal, so nothing breaks visibly --
which is exactly why it rots silently. A string added to a screen and never
added here simply stops being translatable, and nobody finds out until an app
ships half in English.

So this checks the two directions that matter:

- Every localisable literal in the sources has an entry. Otherwise that copy is
  untranslatable and no build will say so.
- The String Catalog parses, with no duplicate keys. A key written twice is
  ambiguous, and the copy of it that loses is invisible.

Entries with no literal are reported too, but only as a note: a string may
legitimately be looked up at runtime by a key the source does not spell out.

It also checks that the texts iOS shows before handing the app something
private (`USAGE_TEXTS`) are in `ios/project.yml` and in `InfoPlist.xcstrings`.
Their languages are checked with every other catalogue, by app-ci's
`check-translations.py`.

    python3 tools/check-ios-strings.py
"""

from __future__ import annotations

import json
import re
import sys
from collections import Counter
from pathlib import Path
from typing import NamedTuple

ROOT = Path(__file__).resolve().parent.parent


class Bundle(NamedTuple):
    """One thing that ships with its own catalogue.

    There are two, and there have to be: a literal is looked up in the bundle it
    was compiled into, so the widget extension cannot read the app's catalogue.
    Checking only the app would leave every string on the home screen
    untranslatable with nothing to say so -- which is the exact failure this
    script exists to prevent, one bundle over.
    """

    name: str
    sources: Path
    catalogue: Path


BUNDLES = (
    Bundle(
        name="app",
        sources=ROOT / "ios/WatchGuru/Sources",
        catalogue=ROOT / "ios/WatchGuru/Resources/Localizable.xcstrings",
    ),
    Bundle(
        name="widget",
        sources=ROOT / "ios/WatchGuruWidgets",
        catalogue=ROOT / "ios/WatchGuruWidgets/Resources/Localizable.xcstrings",
    ),
)

# The initialisers that take a LocalizedStringKey, so their literal is a key.
# A literal carrying interpolation is deliberately not matched: it is not a
# constant key, and each such case needs its own decision rather than a guess.
LITERAL_PATTERNS = [
    r'\bText\("([^"\\]+)"\)',
    r'\bnavigationTitle\("([^"\\]+)"\)',
    r'\bButton\("([^"\\]+)"',
    r'\bLabel\("([^"\\]+)"',
    r'\bToggle\("([^"\\]+)"',
    r'\bPicker\("([^"\\]+)"',
    r'\bDatePicker\(\s*"([^"\\]+)"',
    r'\bSection\("([^"\\]+)"\)',
    r'\bContentUnavailableView\(\s*\n?\s*"([^"\\]+)"',
    r'\baccessibilityLabel\("([^"\\]+)"\)',
    r'\bTextField\("([^"\\]+)"',
    r'prompt: "([^"\\]+)"',
    r'description: Text\("([^"\\]+)"\)',
    # A NavigationLink's title is a LocalizedStringKey like any other, and the
    # Profile screen is almost entirely made of them -- this pattern's absence
    # is how "Viewing history" sat outside the catalogue unnoticed.
    r'\bNavigationLink\("([^"\\]+)"',
    # The one lookup that is explicit rather than implicit: a sentence a model
    # produces cannot be a literal in a view, so it asks for its own key.
    r'\bString\(localized: "([^"\\]+)"\)',
    # The widget's own. A widget's copy appears in three places the app's never
    # does -- the widget gallery, the Shortcuts app, and a Siri phrase -- and all
    # three take a LocalizedStringResource built from a literal.
    r'\bconfigurationDisplayName\("([^"\\]+)"\)',
    r'\.description\("([^"\\]+)"\)',
    r'\bIntentDescription\("([^"\\]+)"\)',
    r'\bLocalizedStringResource = "([^"\\]+)"',
    r'@Parameter\(title: "([^"\\]+)"\)',
    # This project's own wrapper around the empty and signed-out states. It takes
    # a LocalizedStringKey, so its argument is a key like any other.
    r'\bMessage\("([^"\\]+)"\)',
    # The Profile screen's rows with an icon tile, which take a key too.
    r'\bSettingsLabel\("([^"\\]+)"',
    r'\bShelfTitle\("([^"\\]+)"\)',
]



def literals_in(bundle: Bundle) -> set[str]:
    found: set[str] = set()
    for path in swift_files(bundle):
        text = path.read_text()
        for pattern in LITERAL_PATTERNS:
            found.update(re.findall(pattern, text, re.S))
    return found


def swift_files(bundle: Bundle) -> list[Path]:
    """This bundle's own sources.

    Not the app files the widget target also compiles: those carry no user-facing
    copy, and the app's scan already covers them. If one ever grows a literal,
    the app's catalogue is where it belongs -- the widget compiles them for their
    logic, not their words.
    """
    return sorted(bundle.sources.rglob("*.swift"))


def entries_in(catalogue: Path) -> tuple[Counter[str], list[str]]:
    """Declared keys with their counts, and anything that does not parse.

    The catalogue is a String Catalog (#270): JSON, so a key declared twice
    would silently keep the last copy; the pairs hook counts every one.
    Entries are "manual", so Xcode never marks one stale when its literal
    goes; the "no literal uses it" note below is what finds those.
    """
    keys: Counter[str] = Counter()
    problems: list[str] = []

    try:
        # Every object as its list of pairs, so duplicates survive the parse.
        document = json.loads(catalogue.read_text(encoding="utf-8"), object_pairs_hook=lambda items: items)
    except json.JSONDecodeError as error:
        return keys, [f"{catalogue}: not valid JSON: {error}"]
    if not any(name == "strings" for name, _ in document):
        problems.append(f"{catalogue}: no \"strings\"")
    for name, value in document:
        if name == "strings":
            for key, entry in value:
                state = dict(entry).get("extractionState")
                if state != "stale":
                    keys[key] += 1
    return keys, problems


def check(bundle: Bundle) -> tuple[list[str], list[str], int, int]:
    """Problems, notes, key count and file count for one bundle."""
    if not bundle.catalogue.exists():
        return [f"No catalogue at {bundle.catalogue}"], [], 0, 0

    keys, problems = entries_in(bundle.catalogue)
    problems += [
        f"{bundle.catalogue}: {key!r} is declared {n} times"
        for key, n in keys.items()
        if n > 1
    ]

    literals = literals_in(bundle)
    problems += [
        f"[{bundle.name}] {key!r} is shown in the app but has no entry in "
        f"{bundle.catalogue.parent.parent.name}/{bundle.catalogue.name}"
        for key in sorted(literals - set(keys))
    ]

    notes = [
        f"note: [{bundle.name}] {key!r} is in the catalogue but no literal uses it"
        for key in sorted(set(keys) - literals)
    ]
    return problems, notes, len(keys), len(swift_files(bundle))



# A computed property or function that produces a String, which is where the
# copy that never localises hides. `Text("Save")` localises; `Text(someString)`
# does not, and the two are indistinguishable in review -- so a literal
# returned from one of these reaches a view as a variable and stays English in
# every language. This has happened three times in this app: HistoryType.label,
# SearchView.subtitle and DateRange.label, each found only by translating.
#
# The fix at the call site is always the same: String(localized:), which is
# Foundation's own lookup. So this flags a literal that looks like copy inside
# a String-producing body and is not wrapped in it.
STRING_PRODUCER = re.compile(r"(?:var\s+\w+\s*:\s*String|->\s*String)\s*\{")

# Parameter labels whose argument is never user-facing copy.
NOT_COPY = re.compile(
    r"(?:systemImage|forKey|key|named|table|identifier|withIdentifier|path|"
    r"scheme|host|bundle|comment|rawValue|value)\s*:\s*$"
)

LITERAL = re.compile(r'"((?:[^"\\]|\\.)*)"')



def without_comments(source: str) -> str:
    """Blanks out comments, keeping every byte offset intact.

    Needed because this project's comments quote the copy they are about -- a
    comment explaining why "TV series" is not "Series" was itself reported
    twice. Offsets are preserved by replacing with spaces rather than deleting,
    so line numbers computed afterwards still point at the real source.
    """
    out = list(source)
    index = 0
    length = len(source)
    while index < length:
        char = source[index]
        if char == '"':                       # skip the whole literal
            index += 1
            while index < length:
                if source[index] == "\\":
                    index += 2
                    continue
                if source[index] == '"':
                    index += 1
                    break
                index += 1
            continue
        if source.startswith("//", index):
            while index < length and source[index] != "\n":
                out[index] = " "
                index += 1
            continue
        if source.startswith("/*", index):
            while index < length and not source.startswith("*/", index):
                if source[index] != "\n":
                    out[index] = " "
                index += 1
            continue
        index += 1
    return "".join(out)

def string_producing_bodies(text: str) -> list[tuple[int, str]]:
    """Each String-producing body, as (line number of its start, source)."""
    bodies: list[tuple[int, str]] = []
    for match in STRING_PRODUCER.finditer(text):
        start = match.end() - 1          # the opening brace
        depth = 0
        for index in range(start, len(text)):
            if text[index] == "{":
                depth += 1
            elif text[index] == "}":
                depth -= 1
                if depth == 0:
                    bodies.append((text.count("\n", 0, start) + 1, text[start:index]))
                    break
    return bodies


# A model's message, `failureMessage = "That did not work."`: the view shows the
# String as it is. The third pass is content if the key happens to exist, which
# is how two of Trakt's stayed English while Plex had the same texts (#481).
STRING_VARIABLE = re.compile(r"\bvar\s+(\w+)\s*:\s*String\b")


def unlocalised_messages(bundle: Bundle) -> list[str]:
    found: list[str] = []
    for path in swift_files(bundle):
        real = path.read_text()
        lines = real.splitlines()
        text = without_comments(real)
        for name in sorted(set(STRING_VARIABLE.findall(text))):
            for match in re.finditer(rf'\b{name}\s*=\s*"((?:[^"\\]|\\.)*)"', text):
                line = text.count("\n", 0, match.start()) + 1
                if NOT_COPY_MARKER in lines[line - 1] or not looks_like_copy(match.group(1)):
                    continue
                found.append(
                    f"{path.relative_to(ROOT)}:{line}: {match.group(1)!r} is assigned to a "
                    f"String, so no view will localise it — wrap it in String(localized:)"
                )
    return found


def unlocalised_copy(bundle: Bundle) -> list[str]:
    found: list[str] = []
    for path in swift_files(bundle):
        real = path.read_text()
        text = without_comments(real)
        # Where String(localized:) already wraps a literal, so those are fine.
        localised = {
            m.start(1) for m in re.finditer(r'String\(\s*localized:\s*(")', text)
        }
        for line_number, body in string_producing_bodies(text):
            offset = text.index(body)
            for literal in LITERAL.finditer(body):
                absolute = offset + literal.start()
                if absolute in localised:
                    continue
                value = literal.group(1)
                # Only what is OUTSIDE the interpolations can be copy. A
                # literal like "\(code) · \(name)" is two values and a
                # separator -- there is nothing in it to translate, and
                # wrapping it would invent a key whose every part is a runtime
                # argument.
                outside = re.sub(r"\\\([^)]*\)", "", value)
                if not re.search(r"[A-Za-z]", outside):
                    continue
                # Copy starts with a capital or contains a space; a bare
                # lowercase word is an identifier or a symbol name.
                if not (value[0].isupper() or " " in value):
                    continue
                before = body[: literal.start()].rstrip()
                if NOT_COPY.search(before + ":") or NOT_COPY.search(before):
                    continue
                line = text.count("\n", 0, absolute) + 1
                found.append(
                    f"{path.relative_to(ROOT)}:{line}: {value!r} is returned as a "
                    f"String, so no view will localise it — wrap it in "
                    f"String(localized:)"
                )
    return found


# The third pass, and the widest. The two above only see a literal in a
# position they already know to be localising, or returned from a
# String-producing body. Copy also reaches a screen through a ternary
# (`Text(a ? "x" : "y")`), a `+` that splits a sentence for line length, a
# String-typed parameter of the project's own views, a model's failure
# message, or an `.alert` title -- and every one of those was found in a German
# build, still in English, by reading screens rather than by a check.
#
# So this one is deliberately blunt: any literal that looks like copy must be a
# catalogue key. Interpolations are compared as placeholders, because the key
# SwiftUI builds from "Next: \(code)" is "Next: %@" and which specifier it
# picks depends on a type this script cannot see. Being a key is necessary,
# not sufficient -- Text(String) still shows a String verbatim -- but a literal
# that is not a key is untranslatable for certain, and that is the half a
# script can decide.
#
# A literal that is not copy (a header name, an asset name, a plist key) is
# marked on its line with `// not copy`, which says so to the next reader too.
NOT_COPY_MARKER = "// not copy"

# Calls whose literal is never shown to a user.
NEVER_SHOWN = re.compile(
    r"\b(?:Logger|logger|precondition|preconditionFailure|fatalError|assert|"
    r"assertionFailure|print|os_log|Image|Color|systemImage|UserDefaults|"
    r"AppStorage|SceneStorage|Notification\.Name|accessibilityIdentifier|"
    r"forHTTPHeaderField|URL)\b"
)

TRIPLE_QUOTED = re.compile(r'"""(.*?)"""', re.S)


def as_placeholders(literal: str) -> str:
    """Interpolations and format specifiers both become a bare `%`."""
    out: list[str] = []
    index = 0
    while index < len(literal):
        if literal.startswith("\\(", index):
            depth = 0
            end = index + 1
            while end < len(literal):
                if literal[end] == "(":
                    depth += 1
                elif literal[end] == ")":
                    depth -= 1
                    if depth == 0:
                        break
                end += 1
            out.append("%")
            index = end + 1
        else:
            out.append(literal[index])
            index += 1
    return re.sub(r"%(?:\d\$)?(?:lld|ld|d|@|lf|f|\.\d+f)", "%", "".join(out))


def looks_like_copy(literal: str) -> bool:
    shape = as_placeholders(literal)
    words = shape.replace("%", "")
    if not re.search(r"[A-Za-z]{2,}", words):
        return False
    if not (shape[:1].isupper() or " " in shape):
        return False
    # Identifiers, paths, reverse-DNS names and URLs.
    if re.fullmatch(r"[A-Za-z0-9_.\-/:]+", shape) and " " not in shape:
        return not re.fullmatch(r"[A-Za-z0-9_\-.]*[._\-/:][A-Za-z0-9_\-./:]*", shape) \
            and not re.fullmatch(r"[A-Z][a-z]+(?:[A-Z][a-z0-9]*)+", shape)
    return "://" not in shape


def copy_without_entry(bundle: Bundle, keys: set[str]) -> list[str]:
    shapes = {as_placeholders(key) for key in keys}
    found: list[str] = []
    for path in swift_files(bundle):
        real = path.read_text()
        raw_lines = real.splitlines()
        text = without_comments(real)
        # A multi-line literal is one key that no single-line pattern sees
        # whole; the first pass matches those where they are keys.
        text = TRIPLE_QUOTED.sub(lambda m: re.sub(r"[^\n]", " ", m.group(0)), text)
        for number, line in enumerate(text.splitlines(), start=1):
            if NOT_COPY_MARKER in raw_lines[number - 1] or NEVER_SHOWN.search(line):
                continue
            for literal in LITERAL.finditer(line):
                value = literal.group(1)
                if not looks_like_copy(value):
                    continue
                if value in keys or as_placeholders(value) in shapes:
                    continue
                found.append(
                    f"{path.relative_to(ROOT)}:{number}: {value!r} looks like copy "
                    f"but is not in {bundle.name}'s catalogue — add it (and check "
                    f"the call site localises it), or mark the line {NOT_COPY_MARKER!r}"
                )
    return found


# Texts iOS shows before it hands the app something private. Without the key
# in Info.plist the system ends the app at that moment rather than asking, and
# no build says so: "Save Image" on a share card crashed for this reason (#420).
USAGE_TEXTS = {
    "NSPhotoLibraryAddUsageDescription": "Save Image in the share sheet of a share card",
}
# Left out on purpose while ads are off (docs/ADS.md, #402). Half of one, in
# only one of the two files, is always a mistake.
OPTIONAL_USAGE_TEXTS = ("NSUserTrackingUsageDescription",)
PROJECT = ROOT / "ios" / "project.yml"
INFO_PLIST_CATALOGUE = ROOT / "ios" / "WatchGuru" / "Resources" / "InfoPlist.xcstrings"


def missing_usage_texts() -> list[str]:
    """Usage texts the app needs that the project or its catalogue lacks."""
    project = PROJECT.read_text(encoding="utf-8")
    translated = json.loads(INFO_PLIST_CATALOGUE.read_text(encoding="utf-8"))["strings"]
    problems = []
    for key, why in USAGE_TEXTS.items():
        if not re.search(rf"^\s+{key}:\s*\S", project, re.M):
            problems.append(f"ios/project.yml: no {key} under info.properties ({why}); iOS ends the app without it")
        if key not in translated:
            problems.append(f"{INFO_PLIST_CATALOGUE.relative_to(ROOT)}: no entry for {key} ({why})")
    for key in OPTIONAL_USAGE_TEXTS:
        in_project = bool(re.search(rf"^\s+{key}:\s*\S", project, re.M))
        if in_project != (key in translated):
            problems.append(f"{key} is in only one of ios/project.yml and {INFO_PLIST_CATALOGUE.relative_to(ROOT)}")
    return problems


def main() -> int:
    problems: list[str] = missing_usage_texts()
    notes: list[str] = []
    summary: list[str] = []

    for bundle in BUNDLES:
        found, said, keys, files = check(bundle)
        problems += found
        problems += unlocalised_copy(bundle)
        problems += unlocalised_messages(bundle)
        if bundle.catalogue.exists():
            problems += copy_without_entry(bundle, set(entries_in(bundle.catalogue)[0]))
        notes += said
        summary.append(f"{bundle.name}: {keys} keys over {files} source files")

    for problem in problems:
        print(problem, file=sys.stderr)
    if problems:
        return 1

    for note in notes:
        print(note)
    print("every literal accounted for — " + "; ".join(summary))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
