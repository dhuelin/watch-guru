# Store screenshots

Eight pictures per device and language, in the order the stores show them:
Up Next, a series, where to watch, Coming Up, statistics, library, lists,
Friends.

| Folder | Size | Store slot |
|---|---|---|
| `framed/iphone-6.9/<language>/` | 1320×2868 | App Store, iPhone 6.9" |
| `framed/ipad-13/<language>/` | 2064×2752 | App Store, iPad 13" |
| `framed/android-phone/<language>/` | 1080×1920 | Play, phone (9:16; a phone's own 20:9 is longer than Play's 2:1 limit) |

Upload the framed ones. Only the English set is in the repository; the other
four languages come out of the same commands, as do the unframed captures in
`raw/`.

## Why every title in them is made up

None of the films and series exists, and neither do the streaming services or
the friends. Real posters are studio artwork that TMDB's terms let the app
display, not let us use to advertise it, and other services' names and logos in
a screenshot are a common App Store rejection. The titles are in
`tools/store-shots/catalogue.json` and the pictures in
`tools/store-shots/images/`, drawn by `tools/store-shots/art.mjs`. They stay
English in every language's set; only the app around them is translated.

## Retaking them

Worth doing after a visible change to one of the eight screens. It takes a Mac
with Xcode, xcodegen, JDK 25, an Android emulator, `psql`, Python with Pillow,
and an empty Postgres:

```bash
docker run -d --rm --name store-shots-db -p 127.0.0.1:55432:5432 \
  -e POSTGRES_USER=shots -e POSTGRES_PASSWORD=shots -e POSTGRES_DB=shots postgres:18-alpine
(cd backend && ./mvnw -q package -DskipTests)
DATABASE_URL=postgres://shots:shots@localhost:55432/shots \
  tools/store-shots/backend.sh backend/target/watch-guru-0.0.1-SNAPSHOT.jar

tools/store-shots/capture-ios.sh                        # or: capture-ios.sh en
(cd android && ./gradlew :app:assembleDebug)
python3 tools/store-shots/capture-android.py android/app/build/outputs/apk/debug/app-debug.apk

python3 tools/make-store-screenshots.py                 # raw/ to framed/
kill $(cat "${TMPDIR:-/tmp}"/store-shots/*.pid); docker stop store-shots-db
```

The backend runs on this machine against a stand-in for TMDB, with a demo
account it fills through the API; nothing reaches the real server or a real
account. Dates are relative to today, so Coming Up always has something coming
up. Look at every picture before using it: the scripts find their way by the
buttons' texts, and a dialog in front of a screen is photographed too.

Captions live in `CAPTIONS` in `tools/make-store-screenshots.py`, keyed on the
file name after the number.
