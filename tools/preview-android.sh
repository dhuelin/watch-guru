#!/usr/bin/env bash
# Preview the Android app from dev, a pull request or a branch in the emulator.
#
#   tools/preview-android.sh            # the latest dev from GitHub
#   tools/preview-android.sh 181        # pull request #181
#   tools/preview-android.sh feature/x  # a branch
#   tools/preview-android.sh .          # what is checked out here, uncommitted work too
#
# Write a PR as a bare number: an unquoted #181 is a shell comment.
#
# The Android twin of tools/preview-ios.sh. Needs the Android SDK (command-line
# tools are enough: brew install --cask android-commandlinetools) and JDK 17+.
# A PR or branch is checked out into a separate worktree under
# ~/Library/Caches (~/.cache on Linux), so your own checkout, its branch and
# any uncommitted work are never touched.
#
# It builds the debug variant (dev.huelin.watchguru.debug, signed with your
# ~/.android/debug.keystore) pointed at the live backend
# (watch-guru-api.fly.dev), so you sign in with your real Google account: an
# unmerged change can change your real data. --local points it at a backend on
# your Mac instead (cd backend && ./mvnw spring-boot:run).
#
# Sign in with Google needs two things this script cannot make for you:
#   1. The OAuth *web* client id, the same one the release build uses (the
#      GOOGLE_WEB_CLIENT_ID secret). Put it in ~/.gradle/gradle.properties as
#        watchguru.googleWebClientId=<id>.apps.googleusercontent.com
#      or export WATCHGURU_GOOGLE_WEB_CLIENT_ID. Without it the sign-in button
#      reports a configuration error.
#   2. An Android OAuth client in the same Google Cloud project for package
#      dev.huelin.watchguru.debug and your debug key's SHA-1, which this
#      script prints. Without it Credential Manager returns no credential.
# The emulator needs Google Play services and a Google account signed in;
# the AVD this script creates uses a Google Play image, which has both.
#
# Options:
#   --avd NAME     use this emulator (default: WatchGuru_Pixel, created if missing)
#   --local        talk to http://10.0.2.2:8080 (the Mac's localhost)
#   --fresh        uninstall first, starting with no data and signed out
#   -h, --help     show this
set -euo pipefail

usage() { sed -n '2,/^set -euo/{/^set -euo/d;s/^# \{0,1\}//;p;}' "$0"; }

avd=WatchGuru_Pixel
api_url=https://watch-guru-api.fly.dev/
fresh=no
target=dev
target_set=no

while [[ $# -gt 0 ]]; do
  case "$1" in
    --avd)
      [[ $# -ge 2 && "$2" != -* ]] || { echo "--avd needs an emulator name" >&2; exit 2; }
      avd="$2"; shift ;;
    --local) api_url=http://10.0.2.2:8080/ ;;
    --fresh) fresh=yes ;;
    -h|--help) usage; exit 0 ;;
    -*) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    *)
      [[ "$target_set" == no ]] || { echo "Give one PR number or branch, not two." >&2; exit 2; }
      target="$1"; target_set=yes ;;
  esac
  shift
done

die() { echo "error: $*" >&2; exit 1; }
step() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }

repo="$(git -C "$(dirname "$0")/.." rev-parse --show-toplevel)"
if [[ "$(uname -s)" == Darwin ]]; then
  cache="$HOME/Library/Caches/watch-guru-preview-android"
else
  cache="${XDG_CACHE_HOME:-$HOME/.cache}/watch-guru-preview-android"
fi
mkdir -p "$cache"

# --- SDK --------------------------------------------------------------------
# The first of: ANDROID_HOME, ANDROID_SDK_ROOT, the checkout's
# android/local.properties, Android Studio's default, Homebrew's cask.
sdk=
for candidate in \
    "${ANDROID_HOME:-}" \
    "${ANDROID_SDK_ROOT:-}" \
    "$(sed -n 's/^sdk\.dir=//p' "$repo/android/local.properties" 2>/dev/null)" \
    "$HOME/Library/Android/sdk" \
    "$HOME/Android/Sdk" \
    /opt/homebrew/share/android-commandlinetools \
    /usr/local/share/android-commandlinetools; do
  if [[ -n "$candidate" && -d "$candidate/platform-tools" ]]; then sdk="$candidate"; break; fi
done
[[ -n "$sdk" ]] || die "no Android SDK found. brew install --cask android-commandlinetools, then:
  sdkmanager \"platform-tools\" \"emulator\" \"system-images;android-36;google_apis_playstore;arm64-v8a\""
export ANDROID_HOME="$sdk"
adb="$sdk/platform-tools/adb"
emulator="$sdk/emulator/emulator"
[[ -x "$emulator" ]] || die "the emulator is not installed: sdkmanager --sdk_root=\"$sdk\" emulator"
avdmanager="$(command -v avdmanager || true)"
[[ -n "$avdmanager" ]] || avdmanager="$sdk/cmdline-tools/latest/bin/avdmanager"
sdkmanager="$(command -v sdkmanager || true)"
[[ -n "$sdkmanager" ]] || sdkmanager="$sdk/cmdline-tools/latest/bin/sdkmanager"

# Gradle and the Kotlin compiler lag new JDKs by months: the newest one
# installed is often too new to run the build. Prefer a 21 or 17, as CI uses.
if [[ -z "${JAVA_HOME:-}" && -x /usr/libexec/java_home ]]; then
  for v in 21 17; do
    if home="$(/usr/libexec/java_home -v "$v" 2>/dev/null)" && [[ "$("$home/bin/java" -version 2>&1 | head -1)" =~ \"$v[.\"] ]]; then
      export JAVA_HOME="$home"; break
    fi
  done
fi

client_id="${WATCHGURU_GOOGLE_WEB_CLIENT_ID:-}"
if [[ -z "$client_id" ]]; then
  client_id="$(sed -n 's/^watchguru\.googleWebClientId=//p' "$HOME/.gradle/gradle.properties" 2>/dev/null | tail -1 || true)"
fi

# --- Source -----------------------------------------------------------------
if [[ "$target" == . ]]; then
  src="$repo"
  here="$(git -C "$repo" symbolic-ref --quiet --short HEAD || git -C "$repo" rev-parse --short HEAD)"
  step "Building what is checked out in $repo ($here)"
else
  if [[ "$target" =~ ^#?[0-9]+$ ]]; then
    number="${target#\#}"
    ref="pull/$number/head"
    label="PR #$number"
  else
    ref="refs/heads/$target"
    label="branch $target"
  fi
  step "Fetching $label"
  if git -C "$repo" fetch --quiet origin "$ref"; then
    commit="$(git -C "$repo" rev-parse FETCH_HEAD)"
  elif commit="$(git -C "$repo" rev-parse --verify --quiet "$target^{commit}")"; then
    echo "Not on origin; using the local $target."
  else
    die "could not find $label on origin or locally."
  fi

  # One worktree reused for every preview, so Gradle's caches stay warm. Reuse
  # only a worktree of THIS clone, since the checkout below forces and cleans.
  src="$cache/worktree"
  common="$(cd "$repo" && cd "$(git rev-parse --git-common-dir)" && pwd -P)"
  if [[ ! -f "$src/.git" \
        || "$(git -C "$src" rev-parse --show-toplevel 2>/dev/null)" != "$(cd "$src" && pwd -P)" \
        || "$(cd "$src" && cd "$(git rev-parse --git-common-dir)" 2>/dev/null && pwd -P)" != "$common" ]]; then
    rm -rf "$src"
    git -C "$repo" worktree prune
    git -C "$repo" worktree add --quiet --detach "$src" "$commit"
  else
    git -C "$src" checkout --quiet --force --detach "$commit"
    # -x for Gradle's build output too, but keep local.properties (the SDK path).
    git -C "$src" clean --quiet -fdx -e android/local.properties -e android/.gradle
  fi
  echo "$label at $(git -C "$src" log -1 --format='%h %s')"
fi
[[ -f "$src/android/local.properties" ]] || echo "sdk.dir=$sdk" > "$src/android/local.properties"

# --- Emulator ---------------------------------------------------------------
step "Starting the emulator"
"$adb" start-server >/dev/null 2>&1

# Captured first: grep -q can exit before the listing ends, and under
# pipefail the writer's SIGPIPE would count as "no such AVD".
avds="$("$emulator" -list-avds 2>/dev/null || true)"
if ! grep -qx "$avd" <<<"$avds"; then
  [[ "$avd" == WatchGuru_Pixel ]] || die "no emulator called $avd. See: $emulator -list-avds"
  case "$(uname -m)" in arm64|aarch64) abi=arm64-v8a ;; *) abi=x86_64 ;; esac
  image="system-images;android-36;google_apis_playstore;$abi"
  if [[ ! -d "$sdk/system-images/android-36/google_apis_playstore/$abi" ]]; then
    echo "Downloading the Android 16 Google Play image (about 2 GB, once)."
    # yes dies of SIGPIPE when sdkmanager exits, which pipefail would treat
    # as a failure; whether the image arrived is checked instead.
    yes | "$sdkmanager" --sdk_root="$sdk" "$image" >/dev/null || true
    [[ -d "$sdk/system-images/android-36/google_apis_playstore/$abi" ]] \
      || die "the Google Play image did not download; run: $sdkmanager \"$image\""
  fi
  echo "Creating $avd (Pixel 9, Android 16, Google Play)."
  # avdmanager complains about a devices.xml that images no longer ship; harmless.
  echo no | "$avdmanager" --silent create avd --name "$avd" --package "$image" --device pixel_9 \
    2>"$cache/avdmanager.log" || { cat "$cache/avdmanager.log" >&2; die "could not create $avd"; }
fi

# A running emulator of this AVD wins, so repeated previews land in the window
# you are looking at.
serial=
for s in $("$adb" devices | awk '/^emulator-[0-9]+\tdevice$/ {print $1}'); do
  if [[ "$("$adb" -s "$s" emu avd name 2>/dev/null | head -1 | tr -d '\r')" == "$avd" ]]; then
    serial="$s"; break
  fi
done
if [[ -z "$serial" ]]; then
  before="$("$adb" devices | awk '/^emulator-/ {print $1}')"
  nohup "$emulator" -avd "$avd" -netdelay none -netspeed full >"$cache/emulator.log" 2>&1 &
  for _ in $(seq 1 60); do
    sleep 2
    serial="$(comm -13 <(echo "$before" | sort) <("$adb" devices | awk '/^emulator-/ {print $1}' | sort) | head -1)"
    [[ -n "$serial" ]] && break
  done
  [[ -n "$serial" ]] || die "the emulator did not start; see $cache/emulator.log"
fi
echo "Waiting for $avd ($serial) to finish booting"
"$adb" -s "$serial" wait-for-device
booted=
for _ in $(seq 1 150); do
  [[ "$("$adb" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] && { booted=1; break; }
  sleep 2
done
[[ -n "$booted" ]] || die "$avd did not finish booting in 5 minutes; see $cache/emulator.log"

# --- Build ------------------------------------------------------------------
step "Building the debug app against $api_url (the first build takes a few minutes)"
args=(:app:assembleDebug "-Pwatchguru.debugApiBaseUrl=$api_url" --quiet)
[[ -n "$client_id" ]] && args+=("-Pwatchguru.googleWebClientId=$client_id")
log="$cache/build.log"
(cd "$src/android" && ./gradlew "${args[@]}") >"$log" 2>&1 || {
  grep -E '^e: |error:|FAILURE|What went wrong' -A2 "$log" | tail -30 >&2 || true
  die "build failed; full log: $log"
}
apk="$src/android/app/build/outputs/apk/debug/app-debug.apk"
[[ -f "$apk" ]] || die "build finished but $apk is missing."

# --- Run --------------------------------------------------------------------
step "Installing and launching"
package=dev.huelin.watchguru.debug
if [[ "$fresh" == yes ]]; then
  "$adb" -s "$serial" uninstall "$package" >/dev/null 2>&1 || true
fi
"$adb" -s "$serial" install -r -t "$apk" >/dev/null
activity="$("$adb" -s "$serial" shell cmd package resolve-activity --brief \
            -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "$package" | tail -1 | tr -d '\r')"
"$adb" -s "$serial" shell am start -W -n "$activity" >/dev/null
echo "Watch Guru is running in $avd. Run this again with another PR or branch to switch."

if [[ -z "$client_id" ]]; then
  echo
  echo "note: no Google web client id, so Sign in with Google will report a configuration"
  echo "error. Add watchguru.googleWebClientId=... to ~/.gradle/gradle.properties."
fi
sha1="$(keytool -list -v -keystore "$HOME/.android/debug.keystore" -storepass android 2>/dev/null \
        | sed -n 's/^[[:space:]]*SHA1: //p' | head -1 || true)"
if [[ -n "$sha1" ]]; then
  echo
  echo "Google sign-in in this build needs an Android OAuth client for package"
  echo "$package with SHA-1 $sha1 (once, in the same Google Cloud project as the web client)."
fi
