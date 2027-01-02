#!/usr/bin/env bash
# Take the App Store screenshots in the simulator, on a Mac.
#
#   tools/store-shots/capture-ios.sh [language ...]     # default: all five
#
# Needs Xcode, xcodegen and the demo backend (tools/store-shots/backend.sh) on
# localhost:8080. Writes docs/store/screenshots/raw/<set>/<language>/*.png, and
# beside each picture a .txt of what was on screen. Uses two simulators of its
# own, "Store shots iPhone" and "Store shots iPad", and shuts them down after.
#
# SETS="iphone-6.9" takes only one set.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
derived="${DERIVED:-$HOME/Library/Caches/watch-guru-store-shots}"
seed="${TMPDIR:-/tmp}/store-shots/seed.json"
[[ $# -gt 0 ]] && languages=("$@") || languages=(en de es fr pt-BR)
curl -fsS http://localhost:8080/actuator/health >/dev/null || { echo "Start tools/store-shots/backend.sh first." >&2; exit 1; }
title="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["titles"]["101"])' "$seed")"

locale() {
  case "$1" in en) echo en_US ;; de) echo de_DE ;; es) echo es_ES ;; fr) echo fr_FR ;; pt-BR) echo pt_BR ;;
    *) echo "No such language: $1" >&2; exit 2 ;; esac
}

(cd "$repo/ios" && xcodegen generate --quiet)
failed=0
for set in ${SETS:-iphone-6.9 ipad-13}; do
  # simctl lists the newest model first; the oldest have smaller screens.
  # The type's id ends in the chip on an iPad, which changes every year.
  if [[ "$set" == ipad-13 ]]; then name="Store shots iPad"; want="iPad Pro 13-inch|iPad Air 13-inch"; size="2064x2752"
  else name="Store shots iPhone"; want="iPhone 1[67] Pro Max"; size="1320x2868"; fi
  udid="$(xcrun simctl list devices available | sed -nE "s/^ *$name \(([0-9A-F-]{36})\).*/\1/p" | head -1)"
  if [[ -z "$udid" ]]; then
    type="$(xcrun simctl list devicetypes | grep -E "^($want)" | head -1 | sed -E 's/.*\((com[^)]*)\)$/\1/')"
    udid="$(xcrun simctl create "$name" "$type")"
  fi
  if [[ "$set" == ipad-13 ]]; then
    # Full-screen apps: a window has a handle in its corner.
    xcrun simctl bootstatus "$udid" -b >/dev/null
    for key in SBChamoisWindowingEnabled SBMedusaMultitaskingEnabled; do
      xcrun simctl spawn "$udid" defaults write com.apple.springboard "$key" -bool false
    done
    xcrun simctl shutdown "$udid"
  fi
  xcrun simctl bootstatus "$udid" -b >/dev/null
  xcrun simctl ui "$udid" appearance dark
  xcrun simctl status_bar "$udid" override --time 9:41 --batteryState discharging --batteryLevel 100 \
    --wifiBars 3 --cellularMode active --cellularBars 4 --operatorName ""
  for language in "${languages[@]}"; do
    out="$repo/docs/store/screenshots/raw/$set/$language"
    rm -rf "$out"; mkdir -p "$out"
    echo "==> $set, $language"
    TEST_RUNNER_SHOTS_FOLDER="$out" TEST_RUNNER_SHOTS_LANGUAGE="$language" \
    TEST_RUNNER_SHOTS_LOCALE="$(locale "$language")" TEST_RUNNER_SHOTS_TITLE="$title" \
    TEST_RUNNER_SHOTS_EMAIL=robin@example.com TEST_RUNNER_SHOTS_PASSWORD=local-screenshots \
    xcodebuild test -project "$repo/ios/WatchGuru.xcodeproj" -scheme WatchGuruStoreShots \
      -destination "id=$udid" -derivedDataPath "$derived" -skipPackagePluginValidation \
      -skipMacroValidation ONLY_ACTIVE_ARCH=YES COMPILER_INDEX_STORE_ENABLE=NO \
      >"$out/xcodebuild.log" 2>&1 || { failed=1; grep -E "error:" "$out/xcodebuild.log" | sort -u | head -12 >&2; }
    for picture in "$out"/*.png; do
      got="$(sips -g pixelWidth -g pixelHeight "$picture" | awk '/pixel/{print $2}' | paste -sd x -)"
      [[ "$got" == "$size" ]] || { echo "$picture is $got, the store wants $size" >&2; failed=1; }
    done
    echo "$(ls "$out"/*.png 2>/dev/null | wc -l | tr -d ' ') pictures in $out"
  done
  xcrun simctl shutdown "$udid"
done
exit $failed
