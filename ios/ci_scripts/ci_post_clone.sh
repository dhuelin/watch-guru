#!/bin/sh
# Xcode Cloud runs this right after cloning, before it looks for the project.
# It has to live in ios/ci_scripts/, next to where WatchGuru.xcodeproj will be.
#
# The project is generated, not committed (see project.yml), so Xcode Cloud
# would otherwise find only the WatchGuruAPI package and build that instead,
# for every Apple platform, and fail. This script gives it the real project.
#
# The workflow itself is set up once in Xcode; docs/DEPLOYMENT.md#ios-xcode-cloud.
set -eu

cd "$CI_PRIMARY_REPOSITORY_PATH"

# A release tag must name the version the code carries, the same check the
# Android release runs, so the TestFlight build and the Play bundle of one tag
# always have the same version.
if [ -n "${CI_TAG:-}" ]; then
  python3 tools/check-version.py --tag "$CI_TAG"
else
  python3 tools/check-version.py
fi

cd ios

# The build number. App Store Connect refuses a build number it has already
# seen for a version, and Xcode Cloud's own number only ever goes up. It is
# written into project.yml before generating, because the plists read
# CURRENT_PROJECT_VERSION from the build settings (app and widget must agree).
if [ -n "${CI_BUILD_NUMBER:-}" ]; then
  sed -i '' -E "s/^([[:space:]]*CURRENT_PROJECT_VERSION:).*/\1 \"$CI_BUILD_NUMBER\"/" project.yml
  echo "Build number $CI_BUILD_NUMBER"
fi

# Homebrew is on Xcode Cloud's image; XcodeGen is not.
export HOMEBREW_NO_AUTO_UPDATE=1
export HOMEBREW_NO_INSTALL_CLEANUP=1
brew install xcodegen
xcodegen generate

# Xcode Cloud builds with automatic package resolution turned off and expects
# a committed Package.resolved. A generated project has none, so resolve here,
# which writes one next to the project before Xcode Cloud's own build starts.
xcodebuild -resolvePackageDependencies -project WatchGuru.xcodeproj -scheme WatchGuru
