#!/usr/bin/env python3
"""Accessibility checks that can run without a simulator (#23, #163).

1. Contrast: every text colour pair of the theme, on both platforms, in light
   and dark (and iOS Increase Contrast), measured with the WCAG 2 formula.
   Text needs 4.5:1 (AA); on Android the outline, the heart and the icons on
   the coloured tiles need 3:1.
2. iOS: system green, orange, yellow or red, used in any way (foreground,
   tint, UIKit system colour). They measure 2.0
   to 3.2:1 on the light screen, so text in them fails AA. Use Color.positive,
   .caution or .negative. A decorative glyph on artwork or a coloured fill may
   opt out with "a11y: glyph" on the same line. So do the system's secondary
   and fainter styles, 3.3:1 and less there: use Color.textSecondary, or
   .controlOutline (3:1) for the outline of a control.
3. iOS: chevron.left/right and arrow.left/right, which do not mirror in
   right-to-left languages. Use chevron.backward/forward. A physical direction
   (a swipe) may opt out with "a11y: physical".
4. Android: a directional icon that is not Icons.AutoMirrored.
5. iOS: .buttonStyle(.borderedProminent) outside ProminentAction.swift. It
   draws a white label on the accent, about 1.8:1 on the dark-mode accent
   (#223). Use .prominentAction().
6. Android: a colour value (Color(0x...)) outside ui/theme/, where nothing
   above measures it. Use a role. A colour on artwork, the same in either
   theme, may opt out with "a11y: artwork" on the same line.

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
AA_GLYPH = 3.0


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
    # Forms sit on the system grouped backgrounds rather than the app's own.
    system = {
        "systemBackground": {"light": "FFFFFF", "dark": "000000", "light-high": "FFFFFF", "dark-high": "000000"},
        "systemGroupedBackground": {"light": "F2F2F7", "dark": "000000",
                                    "light-high": "EBEBF0", "dark-high": "000000"},
        "secondarySystemGroupedBackground": {"light": "FFFFFF", "dark": "1C1C1E",
                                             "light-high": "FFFFFF", "dark-high": "242426"},
        "tertiarySystemGroupedBackground": {"light": "F2F2F7", "dark": "2C2C2E",
                                            "light-high": "EBEBF0", "dark-high": "363638"},
    }
    backgrounds = {"ScreenBackground": ios_colorset("ScreenBackground"),
                   "CardBackground": ios_colorset("CardBackground"), **system}
    text_colours = ["Positive", "Caution", "Negative", "AccentColor", "TextSecondary"]
    for name in [*text_colours, "ControlOutline"]:
        needed = AA_GLYPH if name == "ControlOutline" else AA_TEXT
        colour = ios_colorset(name)
        for bg_name, background in backgrounds.items():
            for variant, value in colour.items():
                ratio = contrast(value, background[variant])
                if ratio < needed:
                    problems.append(f"iOS {name} on {bg_name} ({variant}): {ratio:.2f}:1, needs {needed}")
    surfaces_swift = (IOS / "WatchGuru" / "Sources" / "Design" / "Surfaces.swift").read_text()
    for fill, r_, g, b in re.findall(
            r"static let (\w+Fill) = Color\(red: 0x(\w\w) / 255, green: 0x(\w\w) / 255, blue: (?:0x)?(\w+)", surfaces_swift):
        value = r_ + g + (b.split()[0].zfill(2) if b != "0" else "00")
        ratio = contrast("FFFFFF", value.upper())
        if ratio < AA_TEXT:
            problems.append(f"iOS white on {fill}: {ratio:.2f}:1, needs {AA_TEXT}")
    accent, on_accent = ios_colorset("AccentColor"), ios_colorset("OnAccent")
    for variant in accent:
        ratio = contrast(on_accent[variant], accent[variant])
        if ratio < AA_TEXT:
            problems.append(f"iOS OnAccent on AccentColor ({variant}): {ratio:.2f}:1, needs {AA_TEXT}")

    # Android: each on-role on its role, and the text roles on every surface.
    surfaces = ["background", "surface", "surfaceContainerLowest", "surfaceContainerLow",
                "surfaceContainer", "surfaceContainerHigh", "surfaceContainerHighest"]
    text_roles = ["onSurface", "onSurfaceVariant", "primary", "secondary", "tertiary", "error", "positive", "caution"]
    pairs = [("onPrimary", "primary"), ("onPrimaryContainer", "primaryContainer"),
             ("onSecondaryContainer", "secondaryContainer"), ("onSurfaceVariant", "surfaceVariant"),
             ("onTertiaryContainer", "tertiaryContainer"), ("onErrorContainer", "errorContainer"),
             ("onSurfaceVariant", "errorContainer")]
    theme = THEME.read_text()
    like = re.search(r"LikeRed = Color\(0xFF([0-9A-Fa-f]{6})\)", theme).group(1).upper()
    tiles = re.search(r"object TileColors \{(.*?)\n\}", theme, re.S).group(1)
    for name, value in re.findall(r"val (\w+) = Color\(0xFF([0-9A-Fa-f]{6})\)", tiles):
        ratio = contrast("FFFFFF", value.upper())
        if ratio < AA_GLYPH:
            problems.append(f"Android white on TileColors.{name}: {ratio:.2f}:1, needs {AA_GLYPH}")
    for mode, roles in android_schemes().items():
        roles["LikeRed"] = like
        checks = [(fg, bg, AA_TEXT) for fg, bg in pairs]
        checks += [(t, s, AA_TEXT) for t in text_roles for s in surfaces]
        checks += [(g, s, AA_GLYPH) for g in ("outline", "LikeRed") for s in surfaces]
        # Material's own value would show, which nobody has measured. The
        # outline variant is decoration: defined, but held to no ratio.
        used = {role for fg, bg, _ in checks for role in (fg, bg)} | {"outlineVariant"}
        for role in sorted(used - roles.keys()):
            problems.append(f"Android {role} ({mode}): not defined in Theme.kt")
        for fg, bg, needed in checks:
            if fg not in roles or bg not in roles:
                continue
            ratio = contrast(roles[fg], roles[bg])
            if ratio < needed:
                problems.append(f"Android {fg} on {bg} ({mode}): {ratio:.2f}:1, needs {needed}")


# Any use, not just foregroundStyle: .tint() colours a bordered button's
# label, and foregroundColor, listItemTint and UIKit's system colours do the
# same job by other names.
SYSTEM_COLOUR = re.compile(
    r"(?<![\w])\.(green|orange|yellow|red)\b"
    r"|Color\.(green|orange|yellow|red)\b"
    r"|\.?system(Green|Orange|Yellow|Red)\b"
)
PLAIN_PROMINENT = re.compile(r"\.buttonStyle\(\s*\.borderedProminent\s*\)")
SYSTEM_SECONDARY = re.compile(
    r"(foregroundStyle|foregroundColor|strokeBorder|stroke|tint)\(.*(?<!\.fill)\.(secondary|tertiary|quaternary)\b"
    # On its own line, or a value of type Color, and a measured colour made
    # fainter than what was measured.
    r"|\bColor\.secondary\b|secondaryLabel\b|tertiaryLabel\b|(\bdefault:|[cC]olor:|\btint:|\bcase [^:]*:|\breturn|AnyShapeStyle\() ?\.(secondary|tertiary)\b|^\s*[?:] \.(secondary|tertiary)\b"
    r"|(textSecondary|controlOutline)\.opacity\(")
NOT_MIRRORED = re.compile(r'"(chevron|arrow)\.(left|right)(\.[\w.]+)?"')
ANDROID_DIRECTIONAL = re.compile(
    r"Icons\.(?:Default|Filled|Outlined|Rounded|Sharp|TwoTone)\."
    r"(ArrowBack|ArrowForward|ArrowBackIos|ArrowForwardIos|KeyboardArrowLeft|KeyboardArrowRight"
    r"|NavigateBefore|NavigateNext|Send|List|Undo|Redo|Logout|Login|OpenInNew|Help|Sort|ReadMore"
    r"|LastPage|FirstPage|TrendingUp|ShowChart|VolumeUp|Comment|Chat|Article|Note|Reply|ReplyAll"
    r"|Forward|CallMade|CallReceived|ExitToApp|LibraryBooks|ManageSearch|StarHalf)\b"
)
# Black, white and transparent are for scrims and artwork, so they pass.
ANDROID_COLOUR = re.compile(
    r"\bColor\(\s*(0x|red\s*=|$)|\bColor\.(Red|Green|Blue|Yellow|Cyan|Magenta|Gray|LightGray|DarkGray|hsl|hsv)\b"
)


def check_sources(problems):
    for path in sorted(IOS.rglob("*.swift")):
        if "Generated" in path.parts or "WatchGuruAPI" in path.parts:
            continue
        for number, line in enumerate(path.read_text().splitlines(), 1):
            where = f"{path.relative_to(ROOT)}:{number}"
            code = line.split("//", 1)[0] if not line.lstrip().startswith("//") else ""
            if SYSTEM_COLOUR.search(code) and "a11y: glyph" not in line:
                problems.append(f"{where}: system green/orange/yellow/red; use Color.positive/.caution/.negative"
                                " (or .cautionFill/.negativeFill under white text)")
            # Widgets sit on the system's own background, for which the system
            # styles are made; a disabled prominent button is the system's too.
            if (SYSTEM_SECONDARY.search(code) and "a11y: glyph" not in line
                    and "WatchGuruWidgets" not in path.parts and path.name != "ProminentAction.swift"):
                problems.append(f"{where}: system secondary or fainter; use Color.textSecondary for words,"
                                " .controlOutline for a control")
            # The widget has no copy of the app's asset catalog, so its accent
            # is the system blue, where a white label reads fine.
            if (PLAIN_PROMINENT.search(code) and path.name != "ProminentAction.swift"
                    and "WatchGuruWidgets" not in path.parts):
                problems.append(f"{where}: plain .borderedProminent has an unreadable label in dark mode;"
                                " use .prominentAction()")
            if NOT_MIRRORED.search(line) and "a11y: physical" not in line:
                problems.append(f"{where}: left/right symbol does not mirror in RTL; use backward/forward")
    for path in sorted(ANDROID.rglob("*.kt")):
        for number, line in enumerate(path.read_text().splitlines(), 1):
            match = ANDROID_DIRECTIONAL.search(line)
            if match:
                problems.append(f"{path.relative_to(ROOT)}:{number}: Icons.{match.group(1)} does not mirror in RTL;"
                                " use Icons.AutoMirrored")
            if (ANDROID_COLOUR.search(line) and not line.lstrip().startswith(("//", "*", "/*"))
                    and "a11y: artwork" not in line
                    and THEME.parent not in path.parents):
                problems.append(f"{path.relative_to(ROOT)}:{number}: a colour value outside ui/theme/;"
                                " use a role, which is measured")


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
