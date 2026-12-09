#!/usr/bin/env python3
"""Accessibility checks that can run without a simulator (#23, #163).

1. Contrast: every text colour pair of the theme, on both platforms, in light
   and dark (and iOS Increase Contrast), measured with the WCAG 2 formula.
   Text needs 4.5:1 (AA).
2. iOS: system green, orange, yellow or red as a foreground. They measure 2.0
   to 3.2:1 on the light screen, so text in them fails AA. Use Color.positive,
   .caution or .negative. A decorative glyph on artwork or a coloured fill may
   opt out with "a11y: glyph" on the same line.
3. iOS: chevron.left/right and arrow.left/right, which do not mirror in
   right-to-left languages. Use chevron.backward/forward. A physical direction
   (a swipe) may opt out with "a11y: physical".
4. Android: a directional icon that is not Icons.AutoMirrored.

Exits 1 and lists every problem.
"""
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
IOS = ROOT / "ios"
ASSETS = IOS / "WatchGuru" / "Resources" / "Assets.xcassets"
ANDROID = ROOT / "android" / "app" / "src" / "main" / "kotlin"
THEME = ANDROID / "dev" / "huelin" / "watchguru" / "ui" / "theme" / "Theme.kt"

AA_TEXT = 4.5


def luminance(hex_rgb):
    channels = [int(hex_rgb[i:i + 2], 16) / 255 for i in (0, 2, 4)]
    linear = [c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4 for c in channels]
    return 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2]


def contrast(a, b):
    high, low = sorted((luminance(a), luminance(b)), reverse=True)
    return (high + 0.05) / (low + 0.05)


def ios_colorset(name):
    """{variant: RRGGBB}, variant one of light, dark, light-high, dark-high."""
    data = json.loads((ASSETS / f"{name}.colorset" / "Contents.json").read_text())
    out = {}
    for entry in data["colors"]:
        values = {a["value"] for a in entry.get("appearances", [])}
        variant = ("dark" if "dark" in values else "light") + ("-high" if "high" in values else "")
        c = entry["color"]["components"]
        out[variant] = "".join(c[k][2:].upper() for k in ("red", "green", "blue"))
    # A colour without a high-contrast variant uses its normal one.
    for mode in ("light", "dark"):
        out.setdefault(f"{mode}-high", out[mode])
    return out


def android_schemes():
    text = THEME.read_text()
    schemes = {}
    for name, mode in (("LightScheme", "light"), ("DarkScheme", "dark")):
        body = re.search(name + r" = \w+ColorScheme\((.*?)\n\)", text, re.S).group(1)
        roles = {}
        for role, value in re.findall(r"(\w+) = Color(?:\(0xFF([0-9A-Fa-f]{6})\)|\.White)", body):
            roles[role] = value.upper() if value else "FFFFFF"
        roles.setdefault("onPrimary", "FFFFFF")
        schemes[mode] = roles
    for role, mode in (("Positive", "light"), ("Positive", "dark"), ("Caution", "light"), ("Caution", "dark")):
        value = re.search(rf"{role}{mode.capitalize()} = Color\(0xFF([0-9A-Fa-f]{{6}})\)", text).group(1)
        schemes[mode][role[0].lower() + role[1:]] = value.upper()
    return schemes


def check_contrast(problems):
    # iOS: text colours on the screen and on cards, and on the accent fill.
    backgrounds = [ios_colorset("ScreenBackground"), ios_colorset("CardBackground")]
    text_colours = ["Positive", "Caution", "Negative", "AccentColor"]
    for name in text_colours:
        colour = ios_colorset(name)
        for background, bg_name in zip(backgrounds, ("ScreenBackground", "CardBackground")):
            for variant, value in colour.items():
                ratio = contrast(value, background[variant])
                if ratio < AA_TEXT:
                    problems.append(f"iOS {name} on {bg_name} ({variant}): {ratio:.2f}:1, needs {AA_TEXT}")
    accent, on_accent = ios_colorset("AccentColor"), ios_colorset("OnAccent")
    for variant in accent:
        ratio = contrast(on_accent[variant], accent[variant])
        if ratio < AA_TEXT:
            problems.append(f"iOS OnAccent on AccentColor ({variant}): {ratio:.2f}:1, needs {AA_TEXT}")

    # Android: each on-role on its role, and the text roles on every surface.
    surfaces = ["background", "surface", "surfaceContainerLowest", "surfaceContainerLow",
                "surfaceContainer", "surfaceContainerHigh", "surfaceContainerHighest"]
    text_roles = ["onSurface", "onSurfaceVariant", "primary", "tertiary", "error", "positive", "caution"]
    pairs = [("onPrimary", "primary"), ("onPrimaryContainer", "primaryContainer"),
             ("onSecondaryContainer", "secondaryContainer"), ("onSurfaceVariant", "surfaceVariant")]
    for mode, roles in android_schemes().items():
        checks = list(pairs) + [(t, s) for t in text_roles for s in surfaces]
        for fg, bg in checks:
            if fg not in roles or bg not in roles:
                continue
            ratio = contrast(roles[fg], roles[bg])
            if ratio < AA_TEXT:
                problems.append(f"Android {fg} on {bg} ({mode}): {ratio:.2f}:1, needs {AA_TEXT}")


SYSTEM_COLOUR = re.compile(
    r"foregroundStyle\([^)]*?(?<![\w.])\.(green|orange|yellow|red)\b"
    r"|Color\.(green|orange|yellow|red)\b"
)
NOT_MIRRORED = re.compile(r'"(chevron|arrow)\.(left|right)(\.[\w.]+)?"')
ANDROID_DIRECTIONAL = re.compile(
    r"Icons\.(?:Default|Filled|Outlined|Rounded|Sharp|TwoTone)\."
    r"(ArrowBack|ArrowForward|ArrowBackIos|ArrowForwardIos|KeyboardArrowLeft|KeyboardArrowRight"
    r"|NavigateBefore|NavigateNext|Send|List|Undo|Redo|Logout|Login|OpenInNew|Help|Sort|ReadMore"
    r"|LastPage|FirstPage|TrendingUp|ShowChart|VolumeUp|Comment|Chat|Article|Note|Reply|ReplyAll"
    r"|Forward|CallMade|CallReceived|ExitToApp|LibraryBooks|ManageSearch|StarHalf)\b"
)


def check_sources(problems):
    for path in sorted(IOS.rglob("*.swift")):
        if "Generated" in path.parts or "WatchGuruAPI" in path.parts:
            continue
        for number, line in enumerate(path.read_text().splitlines(), 1):
            where = f"{path.relative_to(ROOT)}:{number}"
            if SYSTEM_COLOUR.search(line) and "a11y: glyph" not in line:
                problems.append(f"{where}: system colour as foreground; use Color.positive/.caution/.negative")
            if NOT_MIRRORED.search(line) and "a11y: physical" not in line:
                problems.append(f"{where}: left/right symbol does not mirror in RTL; use backward/forward")
    for path in sorted(ANDROID.rglob("*.kt")):
        for number, line in enumerate(path.read_text().splitlines(), 1):
            match = ANDROID_DIRECTIONAL.search(line)
            if match:
                problems.append(f"{path.relative_to(ROOT)}:{number}: Icons.{match.group(1)} does not mirror in RTL;"
                                " use Icons.AutoMirrored")


def main():
    problems = []
    check_contrast(problems)
    check_sources(problems)
    for problem in problems:
        print(problem)
    if problems:
        print(f"\n{len(problems)} accessibility problem(s). See tools/check-accessibility.py.")
        return 1
    print("Accessibility checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
