#!/bin/sh
# Uploads the dSYMs of an archive to Firebase Crashlytics (#326), so crash
# reports show file and line instead of addresses.
#
#   tools/upload-ios-dsyms.sh [archive]     (default: $ARCHIVE, set by CI)
#
# Run after the archive (Release iOS's verify-archive step). Never fails the
# build: a missing tool or a failed upload is a warning, because the build is
# fine either way and the dSYMs can be uploaded later from the archive.
set -u

archive="${1:-${ARCHIVE:-}}"
plist="ios/WatchGuru/Resources/GoogleService-Info.plist"

if [ -z "$archive" ] || [ ! -d "$archive/dSYMs" ]; then
  echo "::warning::upload-ios-dsyms: no archive with dSYMs ($archive); skipped"
  exit 0
fi

# The tool ships inside the Firebase package that Xcode checked out for the
# build, wherever its DerivedData is. On a Mac with several checkouts, the most
# recently built one is the one this archive used.
tool="$(find "$HOME/Library/Developer/Xcode/DerivedData" "${RUNNER_TEMP:-/nonexistent}" \
  -path '*/SourcePackages/checkouts/firebase-ios-sdk/Crashlytics/upload-symbols' \
  -type f -exec ls -t {} + 2>/dev/null | head -n 1)"
if [ -z "$tool" ]; then
  echo "::warning::upload-ios-dsyms: Crashlytics upload-symbols not found; skipped"
  exit 0
fi

if "$tool" -gsp "$plist" -p ios "$archive/dSYMs"; then
  echo "dSYMs uploaded to Crashlytics"
else
  echo "::warning::upload-ios-dsyms: upload failed; upload $archive/dSYMs by hand"
fi
exit 0
