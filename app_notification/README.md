# WS Notifier

Android app (Java) that keeps a WebSocket connection open in the background and shows
every received message as a notification, like a missed call. While it waits, nothing
is shown in the status bar.

- `release/app-release.apk` - ready-to-install signed APK
- `app/` - source code
- `test_server.py` - small test server: `python test_server.py 8765`, then type messages

## Build without internet (Windows)

Needed on the PC: Android Studio (for Java) and Android SDK platform 36 with
build-tools 36.0.0. Everything else is in this folder:

- `offline-repo/` - all libraries and build plugins
- `gradle/wrapper/gradle-9.1.0-bin.zip.part1` / `.part2` - Gradle itself, split in two
  because GitHub refuses files over 100 MB

Run `build-release.bat`. It joins the two Gradle parts on first use and builds
`app\build\outputs\apk\release\`.

## Signing

The signing key is not in this repository. Without it the build produces
`app-release-unsigned.apk`, which cannot be installed. To get an installable APK either:

- copy `release.keystore` and `keystore.properties` from the original PC into this folder, or
- run `gradlew.bat --offline assembleDebug` for a debug-signed APK.

Android only installs an update over an existing app when both are signed with the same key.

## Message format

Plain text, or JSON: `{"title": "Alert", "body": "Door opened"}`
