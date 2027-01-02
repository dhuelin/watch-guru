#!/usr/bin/env python3
"""Take the Play screenshots on an emulator.

    python3 tools/store-shots/capture-android.py <debug apk> [language ...]

Needs adb, ONE running emulator with Android 13 or later, and the demo backend
(tools/store-shots/backend.sh) on this machine. The apk is an ordinary debug
build, which talks to 10.0.2.2:8080. Writes
docs/store/screenshots/raw/android-phone/<language>/*.png, and beside each
picture an .xml of what was on screen.

Installs the debug app afresh, so its account on that emulator is gone. The screen size, dark mode and status bar it sets are
put back at the end.
"""
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "docs/store/screenshots/raw/android-phone"
RES = ROOT / "android/app/src/main/res"
APP = "dev.huelin.watchguru.debug"
ACTIVITY = f"{APP}/dev.huelin.watchguru.MainActivity"
WIDTH, HEIGHT = 1080, 1920  # 9:16; a phone's own 20:9 is longer than Play allows
LOCALES = {"en": "en-US", "de": "de-DE", "es": "es-ES", "fr": "fr-FR", "pt-BR": "pt-BR"}
FOLDERS = {"en": "values", "pt-BR": "values-pt"}


def adb(*args, text=True, check=True):
    done = subprocess.run(["adb", *args], capture_output=True, text=text, timeout=180)
    if check and done.returncode:
        raise SystemExit(f"adb {' '.join(args)}: {done.stderr}")
    return done.stdout


def shell(command, **kw):
    return adb("shell", command, **kw)


def words(language):
    tree = ElementTree.parse(RES / FOLDERS.get(language, f"values-{language}") / "strings.xml")
    clean = lambda text: re.sub(r"\\(.)", r"\1", text)
    return {e.get("name"): clean("".join(e.itertext())) for e in tree.getroot().iter("string")}


class Screen:
    def __init__(self, language):
        self.words, self.out = words(language), OUT / language
        self.out.mkdir(parents=True, exist_ok=True)
        for old in self.out.iterdir():
            old.unlink()

    def dump(self):
        for _ in range(5):
            shell("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", check=False)
            xml = shell("cat /sdcard/ui.xml", check=False)
            if xml.startswith("<?xml"):
                return xml
            time.sleep(1)
        raise SystemExit("uiautomator gave no screen")

    def nodes(self):
        for node in ElementTree.fromstring(self.dump()).iter("node"):
            x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds")))
            yield node, ((x1 + x2) // 2, (y1 + y2) // 2, y1)

    def find(self, name, lowest=False, part=False):
        text = self.words.get(name, name)  # a name from the demo account is its own word
        hits = [at for n, at in self.nodes() for said in [(n.get("text"), n.get("content-desc"))]
                if text in said or part and any(text in (s or "") for s in said)]
        return (max(hits, key=lambda at: at[2]) if lowest else hits[0]) if hits else None

    def wait(self, name, seconds=20, **kw):
        end = time.time() + seconds
        while time.time() < end:
            if at := self.find(name, **kw):
                return at
            time.sleep(1)
        return None

    def tap(self, name, **kw):
        at = self.wait(name, **kw)
        if not at:
            self.shoot("failed")
            raise SystemExit(f"no '{self.words.get(name, name)}' on screen; see {self.out}/failed.png")
        shell(f"input tap {at[0]} {at[1]}")
        time.sleep(1)

    def reach(self, name):
        """Scroll until it stands in the upper part of the screen."""
        for _ in range(14):
            at = self.find(name)
            if at and at[2] < HEIGHT * 0.3:
                return
            # Slow, so the list stops with the finger.
            shell(f"input swipe {WIDTH - 60} 1300 {WIDTH - 60} {max(1300 - (at[2] - 380 if at else 600), 500)} 900")
            time.sleep(0.6)

    def nudge(self, pixels):
        """Scroll on a little, so that what comes next is not cut off."""
        shell(f"input swipe {WIDTH - 60} 1400 {WIDTH - 60} {1400 - pixels} 900")
        time.sleep(0.6)

    def fill(self, which, value):
        fields = [at for n, at in self.nodes() if n.get("class") == "android.widget.EditText"]
        shell(f"input tap {fields[which][0]} {fields[which][1]}")
        time.sleep(0.5)
        shell(f"input text {value}")

    def link(self, url):
        shell(f"am start -W -a android.intent.action.VIEW -d '{url}' {APP}")
        time.sleep(1)

    def shoot(self, name):
        time.sleep(2.5)
        (self.out / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", text=False))
        (self.out / f"{name}.xml").write_text(self.dump())


def sign_in(screen):
    screen.tap("action_continue_with_email", seconds=40)
    time.sleep(1)
    screen.fill(0, "robin@example.com")
    screen.fill(1, "local-screenshots")
    shell("input keyevent ENTER")


def take(language, title):
    screen = Screen(language)
    shell(f"cmd locale set-app-locales {APP} --user 0 --locales {LOCALES[language]}")
    shell(f"am force-stop {APP}")
    shell(f"am start -W -n {ACTIVITY}")
    if not screen.wait("tab_library", seconds=12):
        sign_in(screen)
    if not screen.wait("tab_library", seconds=40):
        screen.shoot("failed")
        raise SystemExit(f"not signed in; see {screen.out}/failed.png")
    # Home opens on the page it was left on, the calendar after a run.
    screen.tap("title_up_next")
    # Last month's card covers Up Next in the first week of a month.
    if at := screen.wait("wrap_hide", seconds=4):
        shell(f"input tap {at[0]} {at[1]}")
    screen.shoot("1-up-next")
    screen.link(f"watchguru://titles/{title}")
    screen.shoot("2-title")
    screen.reach("where_to_watch")
    screen.shoot("3-where-to-watch")
    screen.link("watchguru://coming-up")
    screen.tap("coming_up_show_as")
    screen.tap("coming_up_layout_month")
    # The first day with something on it: today may have nothing.
    screen.tap("cd_new_episodes", part=True)
    screen.nudge(180)
    screen.shoot("4-coming-up")
    screen.tap("tab_profile", lowest=True)
    # The strip of figures opens the statistics, and is read as one text.
    screen.tap("profile_strip_streak", part=True)
    screen.shoot("5-statistics")
    screen.tap("tab_library", lowest=True)
    screen.shoot("6-library")
    screen.tap("lists_title")
    screen.tap("Rainy Sundays", part=True)
    screen.shoot("7-lists")
    screen.tap("tab_friends", lowest=True)
    screen.reach("social_feed_title")
    screen.nudge(330)
    screen.shoot("8-friends")
    print(f"{language}: {len(list(screen.out.glob('*.png')))} pictures in {screen.out}")


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    apk, languages = sys.argv[1], sys.argv[2:] or list(LOCALES)
    seed = Path(os.environ.get("TMPDIR", "/tmp")) / "store-shots/seed.json"
    title = json.loads(seed.read_text())["titles"]["101"]
    shell(f"wm size {WIDTH}x{HEIGHT}; wm density 420")
    adb("reverse", "tcp:8090", "tcp:8090")  # the pictures' address is localhost
    shell("cmd uimode night yes")
    shell("settings put global window_animation_scale 0; settings put global transition_animation_scale 0")
    shell("settings put global sysui_demo_allowed 1")
    demo = "am broadcast -a com.android.systemui.demo -e command"
    try:
        adb("uninstall", APP, check=False)
        adb("install", "-g", apk)
        for command in ("enter", "clock -e hhmm 0941", "battery -e level 100 -e plugged false",
                        "network -e wifi show -e level 4 -e fully true",
                        "notifications -e visible false"):
            shell(f"{demo} {command}")
        for language in languages:
            take(language, title)
    finally:
        shell(f"{demo} exit; wm size reset; wm density reset; cmd uimode night no", check=False)
        shell("settings put global window_animation_scale 1; settings put global transition_animation_scale 1", check=False)


if __name__ == "__main__":
    main()
