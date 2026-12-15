# Relay Chat for Android

> ## ⚠️ AI USE DISCLAIMER — READ THIS FIRST
>
> **This application was generated almost entirely by an AI coding agent**
> (SubQ Savant running in the OpenCode agent harness), working from short
> natural-language instructions. A human did not write, line-by-line review,
> or formally test most of this code.
>
> **Consequences you must assume:**
>
> - The code **may contain bugs, security holes, crashes, data loss**, or
>   behaviour that differs from what the comments and this README claim.
> - The APK is **not** production software. It is a hobby/local-network tool.
> - It has **not** been reviewed by a security professional. The chat server it
>   talks to deliberately has **no authentication** and transfers files over
>   plain HTTP; anyone on your network can read or post to it. Do not expose it
>   to the internet as-is.
> - The app requests the ability to install updates (`REQUEST_INSTALL_PACKAGES`)
>   and downloads APKs from GitHub releases. Only install updates you trust.
> - No warranty of any kind is provided. Use at your own risk. You are
>   responsible for reviewing the code, testing it, and deciding whether it is
>   fit for your purpose.
>
> **If you would not trust an unreviewed AI-generated app with your data, do
> not install this one.** The source is small and public precisely so you can
> read it before you run it.

Android client for the Relay web chat server in the parent directory (`../`).
It is a native WebView
shell around the chat UI with Android integrations: file picker for uploads,
DownloadManager for downloads, back-button and on-screen navigation, and a configurable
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

1. Start the server on your computer: `cd .. && npm start`.
2. Make sure the phone is on the same Wi-Fi network.
3. Open the app. It starts at the portal (`https://www.blazejowski.co.uk`).
4. Log in once with the access token from `data/token`.
5. Tapping a tile opens that subservice inside the same app view. Links
   within the portal domain stay in the app; external links open the
   browser. There are no per-service tabs or separate logins.
6. Use the bottom bar for navigation: **Back**, **Forward**, **Portal**
   (returns to the start page) and **Reload**. The web UI's own
   URL-opening navigation buttons are hidden inside the app; they remain
   on the server/browser version.
7. On first connection to a self-signed host the app asks you to trust the
   certificate - compare the SHA-256 fingerprint with the one printed by the
   server. **Forget server certificate** in the ⋮ menu resets that decision.
8. If the address changed, use the ⋮ menu → **Change server**.

The menu also has **Reload**. Everything in the web UI works: chats, files,
markdown, presence, editing, etc. File attachments use the Android document
picker; downloaded files land in your Downloads folder.

### Notifications

New messages from other devices trigger an Android notification while the app
is in the background. Android 13 asks for notification permission on first
launch - if it was denied, use the ⋮ menu → **Notification settings** to enable
it. No push service is used: notifications only arrive while the app process is
alive and connected to the server on the same network.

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
