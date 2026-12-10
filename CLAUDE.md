# Watch Guru

TV and movie progress tracker: iOS (SwiftUI, XcodeGen in `ios/`), Android
(Kotlin, Compose in `android/`) and a Spring Boot backend on Fly
(`backend/`). Docs in `docs/`.

## Policies

Watch Guru follows the shared policies in
[dhuelin/app-ci POLICIES.md](https://github.com/dhuelin/app-ci/blob/main/POLICIES.md):
issue first, `feature/` or `bugfix/` branches into `dev`, draft PRs, a
reviewer agent per PR, one word per state ([docs/DESIGN.md](docs/DESIGN.md)
"Copy"), lean CI. CI workflows are thin callers of `dhuelin/app-ci`; change
shared behaviour there, Watch Guru's names, paths and checks here.

## Watch Guru specifics

- iOS PRs give the preview command `tools/preview-ios.sh <PR>`.
- Server-side syncs (Plex, imports) never downgrade a watched item; only an
  explicit user action unwatches.
- "Not interested" never hides a title for good (it returns after about six
  months) and never hides it in Search.
- Backend changes reach production only with a deploy from `main`.
- Branches, TestFlight and release flow: [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md).
