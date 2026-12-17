# Log

## 2026-12-17
- v2.28: cache copies of picked files keep the real display name and extension (mp4 was being stored with no suffix, so chat saved it as .bin).
- v2.27: file uploads from the picker were stalling around 3% on recordings. WebView now has content/file access, and picked URIs are copied into app cache before the page uploads them.

## 2026-12-16
- v2.26: stacked panels can be closed. Opposite swipe or a second swipe dismisses the open panel; opening one closes the other.
- v2.25: swipe-left on Agent Webchat opens the System panel.
- v2.24: swipe-right chat fold also on Agent Webchat (`agent.`). Lists `/api/sessions` and opens via `__agentSelectSession`. Still not on portal/markdown. No handle.
- v2.23: swipe-right chat fold only on Relay Chat (`chat.` host). Removed the left visual handle. Portal / agent / markdown do not get the fold.
- v2.22: never send the access token over HTTP. Server URLs are forced to https://; WebView http links rewrite to https; chat origin is always https.

## 2026-12-14
- Created Android client project for the Relay web chat.
- Installed Android SDK command-line tools, platform android-33 and
  build-tools 34.0.0 under /tmp/opencode (build environment only).
- Implemented WebView client (`MainActivity.java`): server URL persisted in
  SharedPreferences (default http://192.168.1.166:35555), overflow menu with
  Change server / Reload, file chooser for uploads, DownloadManager downloads,
  back navigation, state restore, dark theme, cleartext HTTP.
- Wrote Gradle-free build script (aapt2 → javac → d8 → zipalign → apksigner).
- Built and signed `relay-chat.apk` (package dev.relay.chat, minSdk 29,
  targetSdk 33). Verified with aapt2 badging and apksigner.
- Not installed on a physical device (none connected); install with
  `adb install -r relay-chat.apk`.
- Enabled git version control (repo: Ryboster/relay-chat-android) and pushed
  the source to GitHub.
- Added an in-app Update button (toolbar action): checks the latest GitHub
  release, compares versions, downloads the APK and opens the system package
  installer (MediaStore Downloads + ACTION_VIEW, REQUEST_INSTALL_PACKAGES).
- Bumped app to versionCode 2 / versionName 1.1 and published GitHub release
  v1.1 with relay-chat.apk as an asset.
- Added a prominent AI-use disclaimer to the README and pushed it.
- v1.2: added Android notifications for new messages while the app is in the
  background (JS bridge `AndroidNotify`, notification channel, POST_NOTIFICATIONS)
  and a "Notification settings" menu entry. Web client calls the bridge from the
  WebSocket message handler when document.hidden.
- v2.0 security: HTTPS-only (cleartext disabled, mixed content blocked),
  certificate pinning with trust-on-first-use dialog, "Forget server
  certificate" menu item, notification bridge restricted to the configured
  server host, access-token login handled by the web UI (persisted until
  invalidated).

## 2026-12-15
- Moved the project from `~/agent-outputs/android-chat-client` to
  `~/agent-outputs/services/blazejowski/web-chat/android-chat-client`; it is the Android client for
  the web-chat server in the parent directory.
- Updated README server paths for the new location (`cd .. && npm start`).

## 2026-12-15 (public hostname)
- Default server URL changed from `https://192.168.1.166:35555` to
  `https://www.blazejowski.co.uk` (the web-chat server's canonical host).
- README updated; APK rebuilt with the new default.

## 2026-12-15 (v2.1)
- Bumped to versionCode 5 / versionName 2.1 and rebuilt the APK.

## 2026-12-15 (v2.2 multi-service)
- Reworked `MainActivity` from a single WebView into three tabs
  (Portal, Chat, Agent) with a native bottom bar and per-tab saved state.
- Subservices now load directly inside the app; cross-service links
  switch tabs instead of opening the system browser, and a service that
  bounces to the portal login shows it in the Portal tab.
- Notification bridge accepts only trusted portal/service hosts.
- Bumped to versionCode 6 / versionName 2.2 and rebuilt the APK.

## 2026-12-15 (v2.3 auth persistence)
- Service tabs are now lazy-loaded: only the portal loads at startup, and
  Chat/Agent load when first opened (with the portal cookie already set).
- A service that bounces to the portal login is marked unloaded and retried
  next time, instead of leaving the login page stuck in its tab.
- Enabled third-party cookies for the WebViews and flush the cookie jar in
  `onPause`, so the portal session persists across app restarts.
- Bumped to versionCode 7 / versionName 2.3 and rebuilt the APK.

## 2026-12-15 (v2.4 portal-only navigation)
- Removed the bottom tabs. The app is a single WebView that starts at the
  portal; the portal's tiled list is the only access point.
- Portal-domain links (portal and subservices) stay in the app; external
  links open the browser.
- Cookie jar flush and third-party cookies retained for session
  persistence. Bumped to versionCode 8 / versionName 2.4 and rebuilt.

## 2026-12-15
- v2.8: rewrote the shell. Back is handled in the activity (dispatchKeyEvent
  plus onBackPressed), predictive back is disabled, a subservice returns to
  the portal, and the portal backgrounds the app instead of finishing it.
  Downloads send the session cookie. WebView cache clears once per upgrade.
  Updater and notifications are their own classes. Released with the APK.

## 2026-12-15

- v2.9: version bump and release of the current client. versionCode 13.

## 2026-12-15

- v2.10: swipe right opens the Relay chat list, swipe right again closes it.
  A thin handle on the left does the same. Picking a chat opens it.
  versionCode 14.

## 2026-12-15 (v2.11 notifications fix)
- Root cause: `document.hidden` stays false in Android WebView when the app is
  backgrounded, so `maybeNotify` never called the bridge.
- MainActivity sets `window.__relayAndroidBg` from onPause/onStop/onResume and
  keeps WebView timers running while paused.
- MessageNotifier: new channel `messages_v2` with sound/vibration/lights;
  posts on UI thread from the JS bridge.
- public/app.js: background check uses hidden OR `__relayAndroidBg` OR
  visibilityState.
- versionCode 15 / versionName 2.11; pushed main + GitHub release v2.11.

## 2026-12-15 (v2.12 native notify service)
- WebView-based notifications cannot work when Android freezes the WebView in
  background. Added RelayNotifyService: foreground service + Java-WebSocket
  client to chat.blazejowski.co.uk/ws using portal session cookies.
- Menu: Test notification, Restart alert service.
- versionCode 16 / versionName 2.12. libs/Java-WebSocket.jar bundled.

## 2026-12-15 (v2.13 Samsung A13 crash fix)
- Startup crash on Galaxy S22 Ultra (Android 13): FGS started before WebView /
  CookieManager init, and before notification permission.
- Defer service start until after WebView + 800ms; request POST_NOTIFICATIONS
  first; startForeground immediately in onStartCommand; cookie access try/catch;
  drop foregroundServiceType dataSync on API 33.
- versionCode 17 / versionName 2.13.

## 2026-12-15 (v2.15 HTTPS poll + token)
- Background notifier polls GET /api/notify-poll every 3s over HTTPS only.
- Access token stored at login via AndroidNotify.saveAccessToken; sent as
  Authorization: Bearer (never HTTP, never query string).
- Portal accepts Bearer for proxied hosts; web-chat accepts Bearer in portal-only.
- versionCode 19 / versionName 2.15.

## 2026-12-15 (v2.16 settings + quiet FGS)
- Removed constantly updating debug status notification text.
- FGS notice is static/min-importance ("Running in background") — Android still
  requires one for reliable background work; message alerts stay on messages_v2.
- SettingsActivity: poll interval 3s–2m; menu entry Settings.
- versionCode 20 / versionName 2.16.

## 2026-12-15 (v2.17 no static notifications)
- Removed foreground service and all ongoing/status notifications.
- Poller is a plain background service + AlarmManager backup.
- Only Chat messages channel alerts remain.
- versionCode 21 / versionName 2.17.

## 2026-12-15 (v2.18 restore quiet FGS)
- v2.17 removed FGS → Samsung killed the poller → no message alerts.
- Restored silent static foreground keep-alive (IMPORTANCE_LOW, never updated).
- HTTPS poll + Bearer token + Settings interval unchanged.
- versionCode 22 / versionName 2.18.

## 2026-12-15 (v2.19 portal instant-alerts toggle)
- Portal top bar: Alerts on/off button, visible only in Android app (AndroidNotify).
- Bridge setInstantNotifications / isInstantNotifications; prefs KEY_INSTANT.
- versionCode 23 / versionName 2.19.

## 2026-12-15 (v2.20 skip own-message alerts)
- notify-poll omits messages whose ip == requester clientIp.
- Android stores self name/IP via setSelfIdentity; poller skips matches.
- Web maybeNotify uses isOwnMessage(name or ip).
- versionCode 24 / versionName 2.20.

## 2026-12-15 (v2.21 revert own-message filter)
- Reverted v2.20 own-message notification filtering (server + Android + web).
- versionCode 25 / versionName 2.21.
