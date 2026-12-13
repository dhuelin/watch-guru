#!/usr/bin/env bash
# Preview the iOS app from dev, a pull request or a branch in the simulator.
#
#   tools/preview-ios.sh            # the latest dev from GitHub
#   tools/preview-ios.sh 181        # pull request #181
#   tools/preview-ios.sh feature/x  # a branch
#   tools/preview-ios.sh .          # what is checked out here, uncommitted work too
#   tools/preview-ios.sh --ipad 181
#
# Write a PR as a bare number: an unquoted #181 is a shell comment.
#
# Needs macOS with Xcode and XcodeGen (brew install xcodegen). A PR or branch
# is checked out into a separate worktree under ~/Library/Caches, so your own
# checkout, its branch and any uncommitted work are never touched.
#
# By default it builds the Release configuration, the one TestFlight gets, so
# the app talks to the live backend (watch-guru-api.fly.dev) and you sign in
# with your real account: an unmerged change can change your real data.
# Sign in with Apple does not work in the simulator: Apple's server refuses
# it (the app shows AuthorizationError 1000; #206), whatever Apple Account is
# signed in. For a signed-in session use --local with tools/dev-backend.sh
# running, and tap "Sign in as test user" (Debug simulator builds only). A
# change that also needs new backend endpoints only works against the live
# backend after a deploy from main. --local builds Debug, which talks to a
# backend on http://localhost:8080.
#
# Options:
#   --ipad            use an iPad simulator instead of an iPhone
#   --device NAME     use the simulator with this exact name ("iPhone 17 Pro")
#   --local           Debug build against localhost:8080
#   --fresh           uninstall first, starting with no data and signed out
#   --no-sign         skip code signing (no entitlements: Sign in with Apple
#                     fails and the session may not survive a relaunch)
#   -h, --help        show this
set -euo pipefail

usage() { sed -n '2,/^set -euo/{/^set -euo/d;s/^# \{0,1\}//;p;}' "$0"; }

family=iPhone
device_name=
configuration=Release
sign=yes
fresh=no
target=dev
target_set=no

while [[ $# -gt 0 ]]; do
  case "$1" in
    --ipad) family=iPad ;;
    --device)
      [[ $# -ge 2 && "$2" != -* ]] || { echo "--device needs a simulator name" >&2; exit 2; }
      device_name="$2"; shift ;;
    --fresh) fresh=yes ;;
    --local) configuration=Debug ;;
    --no-sign) sign=no ;;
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

[[ "$(uname -s)" == Darwin ]] || die "this needs a Mac with Xcode."
command -v xcodebuild >/dev/null || die "Xcode is not installed (App Store, then: sudo xcode-select -s /Applications/Xcode.app)."
command -v xcodegen >/dev/null || die "XcodeGen is missing: brew install xcodegen"

repo="$(git -C "$(dirname "$0")/.." rev-parse --show-toplevel)"
cache="$HOME/Library/Caches/watch-guru-preview"
mkdir -p "$cache"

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

  # One worktree reused for every preview: the package cache and derived data
  # stay warm, so the second preview builds in a fraction of the first's time.
  src="$cache/worktree"
  # Reuse only a worktree of THIS clone: rev-parse alone would also accept any
  # repository in a parent folder, and the checkout below forces and cleans.
  common="$(cd "$repo" && cd "$(git rev-parse --git-common-dir)" && pwd -P)"
  if [[ ! -f "$src/.git" \
        || "$(git -C "$src" rev-parse --show-toplevel 2>/dev/null)" != "$(cd "$src" && pwd -P)" \
        || "$(cd "$src" && cd "$(git rev-parse --git-common-dir)" 2>/dev/null && pwd -P)" != "$common" ]]; then
    rm -rf "$src"
    git -C "$repo" worktree prune
    git -C "$repo" worktree add --quiet --detach "$src" "$commit"
  else
    # Generated files (the .xcodeproj, Info.plist, entitlements) are
    # gitignored and rewritten below; nothing in here is anyone's work.
    git -C "$src" checkout --quiet --force --detach "$commit"
    git -C "$src" clean --quiet -fd
  fi
  echo "$label at $(git -C "$src" log -1 --format='%h %s')"
fi

# --- Project ----------------------------------------------------------------
step "Generating the Xcode project"
(cd "$src/ios" && xcodegen generate --quiet)

# --- Simulator --------------------------------------------------------------
step "Choosing a simulator"
# Newest runtime first; a simulator that is already booted wins, so repeated
# previews land in the window you are looking at.
udid="$(xcrun simctl list devices available -j | /usr/bin/python3 -c '
import json, re, sys
family, wanted = sys.argv[1], sys.argv[2]
runtimes = json.load(sys.stdin)["devices"]
def version(runtime):
    m = re.search(r"iOS-(\d+)-(\d+)", runtime)
    return (int(m.group(1)), int(m.group(2))) if m else None
candidates = []
for runtime, devices in runtimes.items():
    v = version(runtime)
    if v is None or v < (17, 0):  # the deployment target
        continue
    for d in devices:
        if wanted and d["name"] != wanted:
            continue
        if not wanted and not d["name"].startswith(family):
            continue
        # Prefer: booted, newest iOS, a "Pro" model (the common screen size).
        candidates.append((d["state"] == "Booted", v, "Pro" in d["name"] and "Max" not in d["name"], d["udid"]))
if not candidates:
    sys.exit(1)
print(max(candidates)[3])
' "$family" "$device_name")" || die "no available ${device_name:-$family} simulator. Add one in Xcode > Settings > Components (iOS platform) or Window > Devices and Simulators."

xcrun simctl list devices | grep "$udid" | sed 's/^ *//'
xcrun simctl bootstatus "$udid" -b >/dev/null   # boots if needed, waits until ready
# Prefer the Simulator of the selected Xcode; otherwise let Launch Services
# find it by bundle id. Xcode 27.2 has no Simulator.app at all; see below.
# Without a window the simulator still runs and the app still launches.
sim_app="$(xcode-select -p)/Applications/Simulator.app"
if [[ -d "$sim_app" ]]; then
  open "$sim_app" --args -CurrentDeviceUDID "$udid"
elif open -b com.apple.iphonesimulator --args -CurrentDeviceUDID "$udid" 2>/dev/null; then
  :
# Xcode 27 replaced Simulator.app with DeviceHub.app (com.apple.dt.Devices),
# next to Instruments in Xcode.app/Contents/Applications.
elif [[ -d "$(xcode-select -p)/../Applications/DeviceHub.app" ]]; then
  open "$(xcode-select -p)/../Applications/DeviceHub.app"
elif ! open -b com.apple.dt.Devices 2>/dev/null; then
  echo "note: neither Simulator.app nor DeviceHub.app found, so the simulator runs without a window. See it in Xcode > Window > Devices and Simulators." >&2
fi

# --- Build ------------------------------------------------------------------
step "Building $configuration for the simulator (the first build takes a few minutes)"
derived="$cache/DerivedData"
args=(
  build
  -project "$src/ios/WatchGuru.xcodeproj"
  -scheme WatchGuru
  -configuration "$configuration"
  -destination "id=$udid"
  -derivedDataPath "$derived"
  -skipPackagePluginValidation
  -skipMacroValidation
  # Only the Mac's own architecture: Release would otherwise build arm64 and
  # x86_64 of every package, doubling an already long first build.
  ONLY_ACTIVE_ARCH=YES
  COMPILER_INDEX_STORE_ENABLE=NO
)
[[ "$sign" == yes ]] || args+=(CODE_SIGNING_ALLOWED=NO)

log="$cache/build.log"
if command -v xcbeautify >/dev/null; then
  xcodebuild "${args[@]}" 2>&1 | tee "$log" | xcbeautify --quiet || die "build failed; full log: $log"
else
  xcodebuild "${args[@]}" >"$log" 2>&1 || {
    grep -E 'error:|BUILD FAILED' "$log" | tail -20 >&2 || true
    die "build failed; full log: $log (brew install xcbeautify for readable output)"
  }
fi

app="$derived/Build/Products/$configuration-iphonesimulator/WatchGuru.app"
[[ -d "$app" ]] || die "build finished but $app is missing."

# --- Run --------------------------------------------------------------------
step "Installing and launching"
bundle_id="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$app/Info.plist")"
if [[ "$fresh" == yes ]]; then
  xcrun simctl uninstall "$udid" "$bundle_id" 2>/dev/null || true
fi
xcrun simctl install "$udid" "$app"
xcrun simctl launch "$udid" "$bundle_id" >/dev/null
echo "Watch Guru is running in the simulator. Run this again with another PR or branch to switch."
