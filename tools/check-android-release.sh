#!/usr/bin/env bash
# Checks before a signed Android release build, run by Release Android
# (dhuelin/app-ci android-release.yml). GOOGLE_WEB_CLIENT_ID and
# ANDROID_API_BASE_URL come from the android-release environment; the shared
# workflow has already failed if either is empty.
set -euo pipefail

fail=0
# A stray space or newline pasted with the secret makes a client id Google
# does not know: the account picker opens, then sign-in is silently cancelled.
if ! [[ $GOOGLE_WEB_CLIENT_ID =~ ^[0-9]+-[a-z0-9]+\.apps\.googleusercontent\.com$ ]]; then
  echo "::error::GOOGLE_WEB_CLIENT_ID is not a bare client id (spaces, a newline or quotes around it?)."
  fail=1
else
  # Public anyway (compiled into the app); its project number says which
  # Cloud project's OAuth clients this build signs in against.
  echo "::notice::Google sign-in uses the web client of Cloud project number ${GOOGLE_WEB_CLIENT_ID%%-*}."
fi
# Retrofit refuses a base URL without the trailing slash, so such a build
# would crash at every start; without https it could reach nothing.
case "$ANDROID_API_BASE_URL" in
  https://*/) ;;
  *)
    echo "::error::ANDROID_API_BASE_URL must be an https URL with a trailing slash, e.g. https://api.example.com/ (is '$ANDROID_API_BASE_URL')."
    fail=1
    ;;
esac
# Warnings, not failures: the app works, it just shows test ads or sends no
# analytics (docs/ADS.md, docs/ANALYTICS.md).
if grep -Eq '^val admob(AppId|BannerId) = admobTest' android/app/build.gradle.kts; then
  echo "::warning::This release still uses Google's AdMob test ids. Put the real ones in android/app/build.gradle.kts (docs/ADS.md)."
fi
if [ ! -f android/app/src/release/google-services.json ]; then
  echo "::warning::No android/app/src/release/google-services.json, so this release sends no analytics (docs/ANALYTICS.md)."
fi
exit $fail
