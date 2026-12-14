# Relay Chat for Android

Android client for the Relay web chat (`../web-chat/`). It is a native WebView
shell around the chat UI with Android integrations: file picker for uploads,
DownloadManager for downloads, back-button navigation, and a configurable
server address.

Built and tested against **Android 13 (API 33)**, targeting the Samsung Galaxy
S22 Ultra (arm64). Runs on Android 10+ (minSdk 29). No native libraries, so it
works on any ABI.

## Install

APK: `relay-chat.apk` (in this folder)

```bash
adb install -r relay-chat.apk
```

Or copy the APK to the phone, open it, and allow "install unknown apps" for
whichever app you open it from.

The app is signed with a local debug key (`debug.keystore`), so Play Protect
may show a warning for an unknown developer - choose "Install anyway".

## Use

1. Start the chat server on your computer: `cd ../web-chat && npm start`.
2. Make sure the phone is on the same Wi-Fi network.
3. Open the app. It defaults to `http://192.168.1.166:35555`.
4. If the address changed, use the overflow menu (⋮) → **Change server**.

The menu also has **Reload**. Everything in the web UI works: chats, files,
markdown, presence, editing, etc. File attachments use the Android document
picker; downloaded files land in your Downloads folder.

## Build

Requirements: JDK (with `javac`), Android SDK with `platforms;android-33` and
`build-tools;34.0.0` (no Gradle needed).

```bash
export ANDROID_HOME=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk
./build.sh
```

Output: `build/relay-chat.apk` (also copied to `relay-chat.apk`).

The build uses the classic `aapt2 → javac → d8 → zipalign → apksigner`
pipeline. `debug.keystore` is generated on the first build if missing.

## Updates

The app has an **Update** button in the top bar (download icon). It checks the
latest GitHub release of
[Ryboster/relay-chat-android](https://github.com/Ryboster/relay-chat-android),
compares versions, downloads the new APK and hands it to the Android package
installer. The first time, Android will ask you to allow "install unknown apps"
for Relay Chat.

To publish a new version: bump `versionCode`/`versionName` in
`AndroidManifest.xml`, run `./build.sh`, then create a GitHub release tagged
`vX.Y` with the APK attached.

## Repository

Source is versioned with git and hosted at
https://github.com/Ryboster/relay-chat-android (see `git remote -v`).

## Project layout

- `AndroidManifest.xml` - permissions, activity, cleartext HTTP enabled
- `src/dev/relay/chat/MainActivity.java` - WebView client
- `res/` - strings, dark theme, vector launcher icon
- `build.sh` - APK build script
- `relay-chat.apk` - built, signed APK

## Remove

Uninstall the app ("Relay Chat") from the phone, or `adb uninstall dev.relay.chat`.
