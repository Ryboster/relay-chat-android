package dev.relay.chat;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.net.http.SslCertificate;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.ArrayList;

/**
 * WebView shell for the portal. The phone back button is owned here, not by
 * the WebView: a subservice returns to the portal, and the portal backgrounds
 * the app instead of destroying the session.
 */
public class MainActivity extends Activity {
    private static final String PREFS = "relay";
    private static final String KEY_URL = "server_url";
    private static final String KEY_CERT = "cert_sha256";
    private static final String KEY_CACHE_CLEARED = "cache_cleared_for";
    private static final String DEFAULT_URL = "https://www.blazejowski.co.uk";
    private static final int FILE_CHOOSER = 1001;
    private static final int MENU_SERVER = 1;
    private static final int MENU_RELOAD = 2;
    private static final int MENU_UPDATE = 3;
    private static final int MENU_NOTIFICATIONS = 4;
    private static final int MENU_FORGET_CERT = 5;
    private static final int MENU_TEST_NOTIFY = 6;
    private static final int MENU_NOTIFY_SERVICE = 7;
    private static final int MENU_SETTINGS = 8;

    private static final String MARK_IN_APP =
            "document.documentElement.classList.add('in-app');";
    private static final String JS_BG_TRUE =
            "window.__relayAndroidBg=true;try{document.dispatchEvent(new Event('visibilitychange'));}catch(e){}";
    private static final String JS_BG_FALSE =
            "window.__relayAndroidBg=false;try{document.dispatchEvent(new Event('visibilitychange'));}catch(e){}";

    private WebView webView;
    private ProgressBar progress;
    private ChatFold chatFold;
    private ValueCallback<Uri[]> fileCallback;
    private SharedPreferences prefs;
    private MessageNotifier notifier;
    private AppUpdater updater;
    private boolean certPromptOpen;
    private boolean returningToPortal;
    private volatile String currentUrl = "";
    private volatile boolean appInBackground;
    private volatile String lastInternalHost = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        notifier = new MessageNotifier(this);
        updater = new AppUpdater(this);
        setContentView(R.layout.activity_main);

        webView = findViewById(R.id.web);
        progress = findViewById(R.id.progress);
        configureWebView(webView);
        // Touch CookieManager only after WebView exists (Samsung crash otherwise).
        try {
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
        } catch (Exception ignored) {
        }
        chatFold = new ChatFold(this, webView);
        clearCacheAfterUpgrade();

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState);
        } else {
            webView.loadUrl(portalUrl());
        }

        // Request notification permission first; start FGS after grant / or immediately on older APIs.
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[] { "android.permission.POST_NOTIFICATIONS" }, 1002);
            } else {
                scheduleNotifyService();
            }
        } else {
            scheduleNotifyService();
        }
    }

    private void scheduleNotifyService() {
        // Defer so Activity is fully resumed (Android 13 FGS-from-bg rules / Samsung).
        webView.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    RelayNotifyService.start(MainActivity.this);
                } catch (Exception ignored) {
                }
            }
        }, 800);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 1002) {
            scheduleNotifyService();
        }
    }

    private void configureWebView(WebView view) {
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        String version = "1";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        settings.setUserAgentString(settings.getUserAgentString() + " RelayAndroid/" + version);

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(view, true);

        view.addJavascriptInterface(new Bridge(), "AndroidNotify");
        view.setWebViewClient(new ShellClient());
        view.setWebChromeClient(new ShellChrome());
        view.setDownloadListener(this::download);
    }

    /** Stale WebView caches were serving a login script that no longer exists. */
    private void clearCacheAfterUpgrade() {
        int code = 0;
        try {
            code = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Exception ignored) {
        }
        if (prefs.getInt(KEY_CACHE_CLEARED, 0) == code) return;
        webView.clearCache(true);
        prefs.edit().putInt(KEY_CACHE_CLEARED, code).apply();
    }

    private String portalUrl() {
        String url = prefs.getString(KEY_URL, DEFAULT_URL);
        if (url == null || url.isEmpty()) url = DEFAULT_URL;
        if (url.regionMatches(true, 0, "http://", 0, 7)) url = "https://" + url.substring(7);
        if (!url.regionMatches(true, 0, "https://", 0, 8)) url = "https://" + url;
        return url;
    }

    private String portalHost() {
        return Uri.parse(portalUrl()).getHost();
    }

    private boolean isPortalPage(String url) {
        String host = Uri.parse(url == null ? "" : url).getHost();
        String portal = portalHost();
        return host != null && portal != null && host.equalsIgnoreCase(portal);
    }

    private boolean isInternalHost(String host) {
        if (host == null) return false;
        String portal = portalHost();
        if (portal == null) return false;
        String root = portal.startsWith("www.") ? portal.substring(4) : portal;
        return host.equalsIgnoreCase(root)
                || host.toLowerCase().endsWith("." + root.toLowerCase())
                || host.equalsIgnoreCase(portal);
    }

    /**
     * Back is navigation, not "exit". A subservice returns to the portal in
     * one press. On the portal the activity is backgrounded so the session
     * survives.
     */
    private boolean handleBack() {
        if (webView == null) return false;
        if (chatFold != null && chatFold.consumeBack()) return true;
        if (!isPortalPage(currentUrl)) {
            returningToPortal = true;
            webView.loadUrl(portalUrl());
            return true;
        }
        moveTaskToBack(true);
        return true;
    }

    @Override
    public void onBackPressed() {
        if (!handleBack()) super.onBackPressed();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
            handleBack();
            return true;
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) return true;
        return super.dispatchKeyEvent(event);
    }

    private void download(String url, String userAgent, String disposition, String mime, long length) {
        try {
            String name = URLUtil.guessFileName(url, disposition, mime);
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setMimeType(mime);
            request.addRequestHeader("User-Agent", userAgent);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) request.addRequestHeader("Cookie", cookie);
            request.setTitle(name);
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(request);
            Toast.makeText(this, "Downloading " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Download failed", Toast.LENGTH_SHORT).show();
        }
    }

    private final class ShellClient extends WebViewClient {
        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            currentUrl = url == null ? "" : url;
            progress.setVisibility(ProgressBar.VISIBLE);
            if (chatFold != null) chatFold.onPageFinished(url);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            currentUrl = url == null ? "" : url;
            progress.setVisibility(ProgressBar.GONE);
            String host = Uri.parse(currentUrl).getHost();
            if (isInternalHost(host)) lastInternalHost = host;
            view.evaluateJavascript(MARK_IN_APP, null);
            // Re-apply background flag after navigation (page load resets JS globals
            // only on full document loads; still safe to set every finish).
            view.evaluateJavascript(appInBackground ? JS_BG_TRUE : JS_BG_FALSE, null);
            if (chatFold != null) chatFold.onPageFinished(url);
            if (returningToPortal && isPortalPage(url)) {
                returningToPortal = false;
                view.clearHistory();
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) {
                Toast.makeText(MainActivity.this, "Cannot reach the server", Toast.LENGTH_LONG).show();
            }
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            String scheme = uri.getScheme();
            if ("http".equals(scheme)) {
                Uri httpsUri = uri.buildUpon().scheme("https").build();
                view.loadUrl(httpsUri.toString());
                return true;
            }
            boolean web = "https".equals(scheme);
            if (web && isInternalHost(uri.getHost())) return false;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (Exception ignored) {
            }
            return true;
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            String fingerprint = fingerprint(error.getCertificate());
            if (fingerprint == null) {
                handler.cancel();
                return;
            }
            String pinned = prefs.getString(KEY_CERT, null);
            if (fingerprint.equalsIgnoreCase(pinned)) {
                handler.proceed();
                return;
            }
            if (pinned != null) {
                handler.cancel();
                Toast.makeText(MainActivity.this, "Server certificate changed", Toast.LENGTH_LONG).show();
                return;
            }
            if (certPromptOpen) {
                handler.cancel();
                return;
            }
            certPromptOpen = true;
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Untrusted certificate")
                    .setMessage("Trust this server only if the fingerprint matches the one it prints.\n\nSHA-256:\n"
                            + fingerprint.replaceAll("(..)(?!$)", "$1:"))
                    .setPositiveButton("Trust", (d, w) -> {
                        prefs.edit().putString(KEY_CERT, fingerprint).apply();
                        handler.proceed();
                    })
                    .setNegativeButton("Cancel", (d, w) -> handler.cancel())
                    .setOnDismissListener(d -> certPromptOpen = false)
                    .setCancelable(false)
                    .show();
        }
    }

    private final class ShellChrome extends WebChromeClient {
        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            progress.setProgress(newProgress);
            progress.setVisibility(newProgress >= 100 ? ProgressBar.GONE : ProgressBar.VISIBLE);
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            try {
                startActivityForResult(Intent.createChooser(intent, "Select files"), FILE_CHOOSER);
                return true;
            } catch (Exception e) {
                fileCallback = null;
                return false;
            }
        }
    }

    public final class Bridge {
        @JavascriptInterface
        public void notify(String title, String body) {
            String host = Uri.parse(currentUrl == null ? "" : currentUrl).getHost();
            if (!isInternalHost(host) && !isInternalHost(lastInternalHost)) return;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    notifier.post(title, body);
                }
            });
        }

        /**
         * Called by the portal login page after a successful password/token login.
         * Stored only in app private prefs; poller sends it as Bearer over HTTPS.
         */
        @JavascriptInterface
        public void saveAccessToken(String token) {
            if (token == null || token.trim().isEmpty()) return;
            RelayNotifyService.saveAccessToken(getApplicationContext(), token.trim());
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    scheduleNotifyService();
                }
            });
        }

        /** Portal top-bar toggle (Android app only). */
        @JavascriptInterface
        public void setInstantNotifications(boolean enabled) {
            RelayNotifyService.setInstantEnabled(getApplicationContext(), enabled);
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (enabled) scheduleNotifyService();
                    else {
                        try {
                            RelayNotifyService.stop(MainActivity.this);
                        } catch (Exception ignored) {
                        }
                    }
                    Toast.makeText(MainActivity.this,
                            enabled ? "Instant alerts on" : "Instant alerts off",
                            Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public boolean isInstantNotifications() {
            return RelayNotifyService.isInstantEnabled(getApplicationContext());
        }

        @JavascriptInterface
        public boolean isBackground() {
            return appInBackground;
        }
    }

    private static String fingerprint(SslCertificate cert) {
        try {
            X509Certificate x509 = cert.getX509Certificate();
            if (x509 == null) return null;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(x509.getEncoded());
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02X", b));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != FILE_CHOOSER) {
            super.onActivityResult(requestCode, resultCode, data);
            return;
        }
        if (fileCallback == null) return;
        final ValueCallback<Uri[]> callback = fileCallback;
        fileCallback = null;
        if (resultCode != RESULT_OK || data == null) {
            callback.onReceiveValue(null);
            return;
        }
        final ArrayList<Uri> picked = new ArrayList<>();
        if (data.getClipData() != null) {
            int count = data.getClipData().getItemCount();
            for (int i = 0; i < count; i++) picked.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            picked.add(data.getData());
        }
        if (picked.isEmpty()) {
            callback.onReceiveValue(null);
            return;
        }
        Toast.makeText(this, "Preparing file...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            Uri[] results = new Uri[picked.size()];
            for (int i = 0; i < picked.size(); i++) {
                Uri src = picked.get(i);
                Uri copied = copyToCache(src);
                results[i] = copied != null ? copied : src;
            }
            runOnUiThread(() -> callback.onReceiveValue(results));
        }).start();
    }

    /** Gallery/recorder content:// URIs often stall mid-upload in WebView. Copy first. */
    private String pickedFileName(Uri src) {
        String name = null;
        try (Cursor c = getContentResolver().query(src, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Exception ignored) {
        }
        if (name == null || name.isEmpty()) name = src.getLastPathSegment();
        if (name == null || name.isEmpty()) name = "file";
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (name.isEmpty()) name = "file";
        if (name.indexOf('.') < 0) {
            String mime = null;
            try { mime = getContentResolver().getType(src); } catch (Exception ignored) {}
            String ext = extForMime(mime);
            if (ext != null) name = name + ext;
        }
        if (name.length() > 80) {
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 ? name.substring(dot) : "";
            String stem = dot > 0 ? name.substring(0, dot) : name;
            int keep = Math.max(1, 80 - ext.length());
            if (stem.length() > keep) stem = stem.substring(stem.length() - keep);
            name = stem + ext;
        }
        return name;
    }

    private static String extForMime(String mime) {
        if (mime == null) return null;
        mime = mime.toLowerCase();
        if (mime.equals("video/mp4")) return ".mp4";
        if (mime.equals("video/quicktime")) return ".mov";
        if (mime.equals("video/webm")) return ".webm";
        if (mime.equals("audio/mpeg")) return ".mp3";
        if (mime.equals("audio/mp4") || mime.equals("audio/aac")) return ".m4a";
        if (mime.equals("image/jpeg")) return ".jpg";
        if (mime.equals("image/png")) return ".png";
        if (mime.equals("image/webp")) return ".webp";
        if (mime.equals("application/pdf")) return ".pdf";
        if (mime.startsWith("video/")) return ".mp4";
        if (mime.startsWith("audio/")) return ".m4a";
        if (mime.startsWith("image/")) return ".jpg";
        return null;
    }

    private Uri copyToCache(Uri src) {
        if (src == null) return null;
        String last = pickedFileName(src);
        File out = new File(getCacheDir(), "up-" + System.currentTimeMillis() + "-" + last);
        try (InputStream in = getContentResolver().openInputStream(src)) {
            if (in == null) return null;
            try (FileOutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[256 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) os.write(buf, 0, n);
                os.flush();
            }
            return Uri.fromFile(out);
        } catch (Exception e) {
            if (out.exists()) out.delete();
            return null;
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, MENU_SERVER, 0, "Change server");
        menu.add(0, MENU_RELOAD, 1, "Reload");
        MenuItem update = menu.add(0, MENU_UPDATE, 2, "Update app");
        update.setIcon(R.drawable.ic_update);
        update.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0, MENU_SETTINGS, 3, "Settings");
        menu.add(0, MENU_NOTIFICATIONS, 4, "System notification settings");
        menu.add(0, MENU_TEST_NOTIFY, 5, "Test notification");
        menu.add(0, MENU_NOTIFY_SERVICE, 6, "Restart alert service");
        menu.add(0, MENU_FORGET_CERT, 7, "Forget server certificate");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case MENU_SERVER:
                showServerDialog();
                return true;
            case MENU_RELOAD:
                webView.reload();
                return true;
            case MENU_UPDATE:
                updater.check();
                return true;
            case MENU_SETTINGS:
                startActivity(new Intent(this, SettingsActivity.class));
                return true;
            case MENU_NOTIFICATIONS:
                Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                intent.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                startActivity(intent);
                return true;
            case MENU_TEST_NOTIFY:
                try {
                    RelayNotifyService.test(this);
                    Toast.makeText(this, "Test notification sent", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    notifier.post("Relay Chat", "Test notification");
                    Toast.makeText(this, "Posted local test", Toast.LENGTH_SHORT).show();
                }
                return true;
            case MENU_NOTIFY_SERVICE:
                try {
                    RelayNotifyService.stop(this);
                    RelayNotifyService.start(this);
                    Toast.makeText(this, "Alert service restarted", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, "Could not restart service", Toast.LENGTH_SHORT).show();
                }
                return true;
            case MENU_FORGET_CERT:
                prefs.edit().remove(KEY_CERT).apply();
                Toast.makeText(this, "Saved certificate forgotten", Toast.LENGTH_SHORT).show();
                return true;
            default:
                return super.onOptionsItemSelected(item);
        }
    }

    private void showServerDialog() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(portalUrl());
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("Server address")
                .setView(input)
                .setPositiveButton("Connect", (d, w) -> {
                    String url = input.getText().toString().trim();
                    if (url.isEmpty()) return;
                    if (url.regionMatches(true, 0, "http://", 0, 7)) {
                        url = "https://" + url.substring(7);
                    }
                    if (!url.regionMatches(true, 0, "https://", 0, 8)) url = "https://" + url;
                    prefs.edit().putString(KEY_URL, url).apply();
                    returningToPortal = true;
                    webView.loadUrl(url);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (webView != null) webView.saveState(outState);
    }

    @Override
    protected void onPause() {
        appInBackground = true;
        CookieManager.getInstance().flush();
        // Keep WebView timers/network alive so the chat WebSocket can still
        // deliver messages and call AndroidNotify while the app is backgrounded.
        if (webView != null) {
            webView.resumeTimers();
            webView.evaluateJavascript(JS_BG_TRUE, null);
        }
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        appInBackground = false;
        if (webView != null) {
            webView.resumeTimers();
            webView.onResume();
            webView.evaluateJavascript(JS_BG_FALSE, null);
        }
        scheduleNotifyService();
    }

    @Override
    protected void onStop() {
        appInBackground = true;
        if (webView != null) webView.evaluateJavascript(JS_BG_TRUE, null);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (fileCallback != null) {
            fileCallback.onReceiveValue(null);
            fileCallback = null;
        }
        if (webView != null) webView.destroy();
        super.onDestroy();
    }
}
