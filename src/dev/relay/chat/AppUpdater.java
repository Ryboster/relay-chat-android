package dev.relay.chat;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Checks the public GitHub release and hands a newer APK to the package installer. */
final class AppUpdater {
    private static final String REPO = "Ryboster/relay-chat-android";

    private final Activity activity;
    private boolean running;

    AppUpdater(Activity activity) {
        this.activity = activity;
    }

    void check() {
        if (running) return;
        running = true;
        toast("Checking for updates…");
        new Thread(() -> {
            try {
                JSONObject release = new JSONObject(httpGet(
                        "https://api.github.com/repos/" + REPO + "/releases/latest"));
                String latest = release.optString("tag_name", "").replaceAll("^[vV]", "");
                String current = activity.getPackageManager()
                        .getPackageInfo(activity.getPackageName(), 0).versionName;
                if (compare(latest, current) <= 0) {
                    activity.runOnUiThread(() -> {
                        running = false;
                        toast("Already up to date (v" + current + ")");
                    });
                    return;
                }
                String apkUrl = apkUrl(release.optJSONArray("assets"));
                if (apkUrl == null) throw new Exception("No APK in the latest release");
                File apk = new File(activity.getCacheDir(), "relay-update.apk");
                httpDownload(apkUrl, apk);
                activity.runOnUiThread(() -> {
                    running = false;
                    install(apk, latest);
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    running = false;
                    toast("Update failed: " + e.getMessage());
                });
            }
        }).start();
    }

    private void install(File apk, String version) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            toast("Allow installs for Relay Chat, then tap Update again");
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())));
            return;
        }
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, "relay-chat-" + version + ".apk");
            values.put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri uri = activity.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("Could not create download entry");
            try (OutputStream out = activity.getContentResolver().openOutputStream(uri);
                 InputStream in = new FileInputStream(apk)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Exception e) {
            toast("Install failed: " + e.getMessage());
        }
    }

    private String apkUrl(JSONArray assets) throws Exception {
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (asset.optString("name", "").endsWith(".apk")) {
                return asset.optString("browser_download_url");
            }
        }
        return null;
    }

    private void toast(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }

    private static int compare(String a, String b) {
        String[] pa = (a == null ? "0" : a).split("\\.");
        String[] pb = (b == null ? "0" : b).split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? digits(pa[i]) : 0;
            int vb = i < pb.length ? digits(pb[i]) : 0;
            if (va != vb) return va - vb;
        }
        return 0;
    }

    private static int digits(String s) {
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
        conn.setReadTimeout(60000);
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
}
