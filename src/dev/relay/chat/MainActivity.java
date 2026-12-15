package dev.relay.chat;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslCertificate;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;

public class MainActivity extends Activity {
    private static final String PREFS = "relay";
    private static final String KEY_URL = "server_url";
    private static final String KEY_CERT = "cert_sha256";
    private static final String DEFAULT_URL = "https://www.blazejowski.co.uk";
    private static final int FILE_CHOOSER = 1001;
    private static final int NOTIFICATION_PERMISSION = 1002;
    private static final String CHANNEL_ID = "messages";

    // Set to "owner/repo" once the GitHub repository exists.
    private static final String GITHUB_REPO = "Ryboster/relay-chat-android";

    private WebView[] webViews;
    private String[] serviceUrls;
    private boolean[] serviceLoaded;
    private int activeTab = 0;
    private LinearLayout tabBar;
    private ValueCallback<Uri[]> fileCallback;
    private SharedPreferences prefs;
    private boolean updating = false;
    private volatile String currentPageUrl = "";
    private static final String[] SERVICE_LABELS = { "Portal", "Chat", "Agent" };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        createNotificationChannel();

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[] { "android.permission.POST_NOTIFICATIONS" }, NOTIFICATION_PERMISSION);
        }

        serviceUrls = buildServiceUrls(prefs.getString(KEY_URL, DEFAULT_URL));
        buildUi();
        serviceLoaded = new boolean[webViews.length];

        if (savedInstanceState != null) {
            activeTab = savedInstanceState.getInt("activeTab", 0);
            boolean[] loaded = savedInstanceState.getBooleanArray("loaded");
            if (loaded != null && loaded.length == serviceLoaded.length) serviceLoaded = loaded;
            for (int i = 0; i < webViews.length; i++) {
                Bundle state = savedInstanceState.getBundle("web" + i);
                if (state != null && webViews[i].restoreState(state) != null) {
                    serviceLoaded[i] = true;
                    continue;
                }
                serviceLoaded[i] = false;
            }
        } else {
            serviceLoaded[0] = true;
            webViews[0].loadUrl(serviceUrls[0]);
        }
        showTab(Math.max(0, Math.min(activeTab, webViews.length - 1)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0D1014);

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        webViews = new WebView[serviceUrls.length];
        for (int i = 0; i < serviceUrls.length; i++) {
            WebView view = new WebView(this);
            configureWebView(view);
            view.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            content.addView(view, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            webViews[i] = view;
        }

        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackgroundColor(0xFF121714);
        tabBar.setPadding(dp(4), dp(6), dp(4), dp(6));
        for (int i = 0; i < serviceUrls.length; i++) {
            final int index = i;
            TextView button = new TextView(this);
            button.setText(i < SERVICE_LABELS.length ? SERVICE_LABELS[i] : "Service " + (i + 1));
            button.setGravity(Gravity.CENTER);
            button.setTextSize(13);
            button.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
            button.setOnClickListener((v) -> showTab(index));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(46), 1f);
            params.setMargins(dp(3), 0, dp(3), 0);
            tabBar.addView(button, params);
        }
        root.addView(tabBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        setContentView(root);
    }

    private void showTab(int index) {
        activeTab = index;
        if (index > 0 && !serviceLoaded[index]) {
            serviceLoaded[index] = true;
            webViews[index].loadUrl(serviceUrls[index]);
        }
        for (int i = 0; i < webViews.length; i++) {
            webViews[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
        }
        for (int i = 0; i < tabBar.getChildCount(); i++) {
            TextView button = (TextView) tabBar.getChildAt(i);
            boolean active = i == index;
            button.setTextColor(active ? 0xFF0D1014 : 0xFF8B98A5);
            GradientDrawable background = new GradientDrawable();
            background.setCornerRadius(dp(8));
            background.setColor(active ? 0xFFC8F26A : Color.TRANSPARENT);
            button.setBackground(background);
        }
        webViews[index].requestFocus();
    }

    private int serviceIndexForHost(String host) {
        if (host == null) return -1;
        for (int i = 0; i < serviceUrls.length; i++) {
            String serviceHost = Uri.parse(serviceUrls[i]).getHost();
            if (host.equalsIgnoreCase(serviceHost)) return i;
        }
        return -1;
    }

    private static String[] buildServiceUrls(String base) {
        Uri uri = Uri.parse(base);
        String scheme = uri.getScheme() == null ? "https" : uri.getScheme();
        String host = uri.getHost();
        if (host == null || host.matches("[0-9.]+")) {
            return new String[] { base, base, base };
        }
        String root = host.startsWith("www.") ? host.substring(4) : host;
        return new String[] {
                scheme + "://" + host + "/",
                scheme + "://chat." + root + "/",
                scheme + "://agent." + root + "/"
        };
    }

    private String portalHost() {
        return Uri.parse(serviceUrls[0]).getHost();
    }

    private int indexOfWebView(WebView view) {
        for (int i = 0; i < webViews.length; i++) {
            if (webViews[i] == view) return i;
        }
        return -1;
    }

    private boolean isTrustedHost(String host) {
        if (host == null) return false;
        if (serviceIndexForHost(host) >= 0) return true;
        String portal = portalHost();
        if (portal == null) return false;
        String root = portal.startsWith("www.") ? portal.substring(4) : portal;
        return host.equals(root) || host.endsWith("." + root);
    }

    private void configureWebView(WebView view) {
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setUserAgentString(settings.getUserAgentString() + " RelayAndroid/1.0");

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true);

        view.addJavascriptInterface(new NotifyBridge(), "AndroidNotify");

        view.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView wv, String url, android.graphics.Bitmap favicon) {
                currentPageUrl = url == null ? "" : url;
                int index = indexOfWebView(wv);
                String host = url == null ? null : Uri.parse(url).getHost();
                if (index > 0 && host != null && host.equalsIgnoreCase(portalHost())) {
                    // A service bounced us to the portal login: show it in the portal tab.
                    serviceLoaded[index] = false;
                    wv.stopLoading();
                    showTab(0);
                    webViews[0].loadUrl(url);
                }
            }

            @Override
            public void onReceivedSslError(WebView wv, SslErrorHandler handler, SslError error) {
                String fingerprint = certFingerprint(error.getCertificate());
                String pinned = prefs.getString(KEY_CERT, null);
                if (fingerprint == null) {
                    handler.cancel();
                    return;
                }
                if (pinned != null && pinned.equalsIgnoreCase(fingerprint)) {
                    handler.proceed();
                    return;
                }
                if (pinned != null) {
                    handler.cancel();
                    Toast.makeText(MainActivity.this,
                            "Server certificate changed - refusing to connect",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Untrusted certificate")
                        .setMessage("This server uses a self-signed certificate. Trust it only if the fingerprint below matches the one printed by the server.\n\nSHA-256:\n"
                                + formatFingerprint(fingerprint))
                        .setPositiveButton("Trust", (d, w) -> {
                            prefs.edit().putString(KEY_CERT, fingerprint).apply();
                            handler.proceed();
                        })
                        .setNegativeButton("Cancel", (d, w) -> handler.cancel())
                        .setCancelable(false)
                        .show();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView wv, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme();
                String host = uri.getHost();
                boolean web = "http".equals(scheme) || "https".equals(scheme);
                if (web && host != null) {
                    int target = serviceIndexForHost(host);
                    if (target >= 0) {
                        if (target == indexOfWebView(wv)) return false;
                        showTab(target);
                        webViews[target].loadUrl(uri.toString());
                        return true;
                    }
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (Exception ignored) {
                }
                return true;
            }
        });

        view.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView wv, ValueCallback<Uri[]> callback, FileChooserParams params) {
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
        });

        view.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            try {
                String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
                request.setMimeType(mimeType);
                request.addRequestHeader("User-Agent", userAgent);
                request.setTitle(fileName);
                request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                dm.enqueue(request);
                Toast.makeText(this, "Downloading " + fileName, Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "Download failed", Toast.LENGTH_SHORT).show();
            }
        });
    }

    public class NotifyBridge {
        @JavascriptInterface
        public void notify(String title, String body) {
            try {
                String pageHost = Uri.parse(currentPageUrl).getHost();
                if (!isTrustedHost(pageHost)) return;
            } catch (Exception e) {
                return;
            }
            postNotification(title, body);
        }
    }

    private static String certFingerprint(SslCertificate cert) {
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

    private static String formatFingerprint(String fingerprint) {
        return fingerprint.replaceAll("(..)(?!$)", "$1:");
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Chat messages", NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("New messages from Relay Chat");
        nm.createNotificationChannel(channel);
    }

    private void postNotification(String title, String body) {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        String text = body == null ? "" : body;
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pending = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title == null || title.isEmpty() ? "Relay Chat" : title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify((int) (System.currentTimeMillis() & 0x7fffffff), notification);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_CHOOSER) {
            if (fileCallback == null) return;
            Uri[] results = null;
            if (resultCode == RESULT_OK) {
                if (data != null && data.getClipData() != null) {
                    int count = data.getClipData().getItemCount();
                    results = new Uri[count];
                    for (int i = 0; i < count; i++) {
                        results[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data != null && data.getData() != null) {
                    results = new Uri[] { data.getData() };
                }
            }
            fileCallback.onReceiveValue(results);
            fileCallback = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "Change server");
        menu.add(0, 2, 1, "Reload");
        MenuItem update = menu.add(0, 3, 2, "Update app");
        update.setIcon(R.drawable.ic_update);
        update.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(0, 4, 3, "Notification settings");
        menu.add(0, 5, 4, "Forget server certificate");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) {
            showServerDialog();
            return true;
        }
        if (item.getItemId() == 2) {
            if (webViews != null) webViews[activeTab].reload();
            return true;
        }
        if (item.getItemId() == 3) {
            checkForUpdates();
            return true;
        }
        if (item.getItemId() == 4) {
            Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(intent);
            return true;
        }
        if (item.getItemId() == 5) {
            prefs.edit().remove(KEY_CERT).apply();
            Toast.makeText(this, "Saved certificate forgotten", Toast.LENGTH_SHORT).show();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void checkForUpdates() {
        if (updating) return;
        if (GITHUB_REPO.startsWith("OWNER")) {
            Toast.makeText(this, "Update source not configured", Toast.LENGTH_LONG).show();
            return;
        }
        updating = true;
        Toast.makeText(this, "Checking for updates…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                String body = httpGet("https://api.github.com/repos/" + GITHUB_REPO + "/releases/latest");
                JSONObject release = new JSONObject(body);
                String latest = release.optString("tag_name", "").replaceAll("^[vV]", "");
                String current = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;

                JSONArray assets = release.optJSONArray("assets");
                String apkUrl = null;
                for (int i = 0; assets != null && i < assets.length(); i++) {
                    JSONObject asset = assets.getJSONObject(i);
                    if (asset.optString("name", "").endsWith(".apk")) {
                        apkUrl = asset.optString("browser_download_url");
                        break;
                    }
                }
                if (apkUrl == null) throw new Exception("No APK in the latest release");

                if (compareVersions(latest, current) <= 0) {
                    runOnUiThread(() -> {
                        updating = false;
                        Toast.makeText(this, "Already up to date (v" + current + ")", Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                File apk = new File(getCacheDir(), "relay-update.apk");
                httpDownload(apkUrl, apk);
                runOnUiThread(() -> {
                    updating = false;
                    installApk(apk, latest);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    updating = false;
                    Toast.makeText(this, "Update failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }).start();
    }

    private static int compareVersions(String a, String b) {
        String[] pa = (a == null ? "0" : a).split("\\.");
        String[] pb = (b == null ? "0" : b).split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int vb = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (va != vb) return va - vb;
        }
        return 0;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9].*$", ""));
        } catch (Exception e) {
            return 0;
        }
    }

    private static String httpGet(String address) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        conn.setRequestProperty("User-Agent", "RelayChat-Android");
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        try (InputStream in = conn.getInputStream()) {
            return readAll(in);
        } finally {
            conn.disconnect();
        }
    }

    private static void httpDownload(String address, File target) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(address).openConnection();
        conn.setRequestProperty("User-Agent", "RelayChat-Android");
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        try (InputStream in = conn.getInputStream(); OutputStream out = new java.io.FileOutputStream(target)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString("UTF-8");
    }

    private void installApk(File apk, String version) {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, "Allow installs for Relay Chat, then tap Update again", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, "relay-chat-" + version + ".apk");
            values.put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("Could not create download entry");
            try (OutputStream out = getContentResolver().openOutputStream(uri);
                 InputStream in = new FileInputStream(apk)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Install failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showServerDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(prefs.getString(KEY_URL, DEFAULT_URL));
        input.setSelection(input.getText().length());

        new AlertDialog.Builder(this)
            .setTitle("Server address")
            .setMessage("URL of your Relay server")
            .setView(input)
            .setPositiveButton("Connect", (dialog, which) -> {
                String url = input.getText().toString().trim();
                if (url.isEmpty()) return;
                if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://" + url;
                prefs.edit().putString(KEY_URL, url).apply();
                serviceUrls = buildServiceUrls(url);
                serviceLoaded = new boolean[webViews.length];
                for (WebView view : webViews) {
                    view.stopLoading();
                    view.loadUrl("about:blank");
                }
                serviceLoaded[0] = true;
                webViews[0].loadUrl(serviceUrls[0]);
                showTab(0);
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("activeTab", activeTab);
        if (webViews == null) return;
        outState.putBooleanArray("loaded", serviceLoaded);
        for (int i = 0; i < webViews.length; i++) {
            Bundle state = new Bundle();
            webViews[i].saveState(state);
            outState.putBundle("web" + i, state);
        }
    }

    @Override
    protected void onPause() {
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        WebView active = webViews == null ? null : webViews[activeTab];
        if (active != null && active.canGoBack()) {
            active.goBack();
        } else if (activeTab != 0) {
            showTab(0);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (webViews != null) {
            for (WebView view : webViews) {
                if (view != null) view.destroy();
            }
        }
        super.onDestroy();
    }
}
