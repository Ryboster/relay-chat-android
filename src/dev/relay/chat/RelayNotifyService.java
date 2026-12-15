package dev.relay.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

import javax.net.ssl.HttpsURLConnection;

/**
 * HTTPS background poller. Uses a silent, static foreground notification so
 * Android/Samsung will not kill the process (required for reliable alerts).
 * That notice is not a message alert — real messages use {@link MessageNotifier}.
 */
public class RelayNotifyService extends Service {
    public static final String ACTION_START = "dev.relay.chat.NOTIFY_START";
    public static final String ACTION_STOP = "dev.relay.chat.NOTIFY_STOP";
    public static final String ACTION_TEST = "dev.relay.chat.NOTIFY_TEST";
    public static final String ACTION_RESTART = "dev.relay.chat.NOTIFY_RESTART";

    static final String PREFS = "relay";
    static final String KEY_URL = "server_url";
    static final String KEY_TOKEN = "access_token";
    static final String KEY_POLL_MS = "poll_interval_ms";
    /** Portal top-bar "instant notifications" toggle (default on). */
    static final String KEY_INSTANT = "instant_notifications";
    static final String KEY_SELF_NAME = "self_name";
    static final String KEY_SELF_IP = "self_ip";
    static final long DEFAULT_POLL_MS = 3000L;
    private static final String KEY_SINCE = "notify_since_ts";
    private static final String KEY_SEEN = "notify_seen_ids";
    private static final String DEFAULT_URL = "https://www.blazejowski.co.uk";
    private static final String FG_CHANNEL = "relay_keepalive_v3";
    private static final int FG_ID = 42;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private MessageNotifier notifier;
    private boolean running;
    private PowerManager.WakeLock wakeLock;
    private Thread worker;
    private final Set<String> seenIds = new HashSet<String>();
    private long sinceTs;

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            notifier = new MessageNotifier(this);
        } catch (Throwable t) {
            notifier = null;
        }
        ensureFgChannel();
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        sinceTs = prefs.getLong(KEY_SINCE, 0L);
        if (sinceTs <= 0L) sinceTs = System.currentTimeMillis() - 2000L;
        String seen = prefs.getString(KEY_SEEN, "");
        if (seen != null && !seen.isEmpty()) {
            for (String id : seen.split(",")) {
                if (id != null && !id.isEmpty()) seenIds.add(id);
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Must call startForeground promptly after startForegroundService.
        try {
            promoteForeground();
        } catch (Throwable t) {
            stopSelf();
            return START_NOT_STICKY;
        }

        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopWorking();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_TEST.equals(action)) {
            if (notifier != null) {
                notifier.post("Relay Chat", "Test notification — message alerts work.");
            }
        }
        if (ACTION_RESTART.equals(action)) {
            stopWorking();
        }

        if (!isInstantEnabled(this)) {
            stopWorking();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!canPostNotifications()) {
            return START_STICKY;
        }

        startWorking();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        stopWorking();
        super.onDestroy();
    }

    private long pollIntervalMs() {
        long ms = getSharedPreferences(PREFS, MODE_PRIVATE).getLong(KEY_POLL_MS, DEFAULT_POLL_MS);
        if (ms < 2000L) ms = 2000L;
        if (ms > 600000L) ms = 600000L;
        return ms;
    }

    private void startWorking() {
        running = true;
        acquireWake();
        if (worker != null && worker.isAlive()) return;
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                pollLoop();
            }
        }, "relay-https-poll");
        worker.setDaemon(true);
        worker.start();
    }

    private void stopWorking() {
        running = false;
        if (worker != null) {
            try {
                worker.interrupt();
            } catch (Throwable ignored) {
            }
            worker = null;
        }
        releaseWake();
        persistState();
    }

    private void pollLoop() {
        int failStreak = 0;
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                pollOnce();
                failStreak = 0;
                renewWake();
            } catch (Throwable t) {
                failStreak++;
            }
            try {
                long sleep = pollIntervalMs();
                if (failStreak > 0) {
                    sleep = Math.min(sleep * (1L << Math.min(failStreak, 3)), 60000L);
                }
                Thread.sleep(sleep);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private int pollOnce() throws Exception {
        String token = accessToken();
        if (token == null || token.isEmpty()) {
            throw new RuntimeException("no token");
        }
        HttpsURLConnection conn = openHttps(httpsPollUrl(sinceTs), token);
        int code = conn.getResponseCode();
        InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        String body = readAll(in);
        conn.disconnect();
        if (code == 401 || code == 403) throw new RuntimeException("HTTP " + code);
        if (code < 200 || code >= 300) throw new RuntimeException("HTTP " + code);

        JSONObject json = new JSONObject(body);
        long serverTime = json.optLong("serverTime", System.currentTimeMillis());
        // Server reports the poller's IP — keep it for own-message filtering.
        String reportedSelf = json.optString("selfIp", "");
        if (reportedSelf != null && !reportedSelf.isEmpty()) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_SELF_IP, reportedSelf).apply();
        }
        JSONArray arr = json.optJSONArray("messages");
        if (arr == null || arr.length() == 0) {
            if (serverTime > sinceTs) sinceTs = Math.max(sinceTs, serverTime - 1000L);
            persistState();
            return 0;
        }

        SharedPreferences idPrefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String selfName = idPrefs.getString(KEY_SELF_NAME, "");
        String selfIpLocal = idPrefs.getString(KEY_SELF_IP, "");
        if (selfIpLocal == null || selfIpLocal.isEmpty()) selfIpLocal = reportedSelf;

        int posted = 0;
        long maxTs = sinceTs;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject row = arr.getJSONObject(i);
            JSONObject msg = row.optJSONObject("message");
            if (msg == null) continue;
            String id = msg.optString("id", "");
            long ts = msg.optLong("ts", 0L);
            if (ts > maxTs) maxTs = ts;
            if (id.isEmpty() || seenIds.contains(id)) continue;

            // Never alert on our own messages (name and/or IP).
            String msgName = msg.optString("name", "");
            String msgIp = msg.optString("ip", "");
            if (selfName != null && !selfName.isEmpty() && selfName.equals(msgName)) continue;
            if (selfIpLocal != null && !selfIpLocal.isEmpty() && selfIpLocal.equals(msgIp)) continue;

            seenIds.add(id);
            if (seenIds.size() > 400) {
                seenIds.clear();
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject m2 = arr.getJSONObject(j).optJSONObject("message");
                    if (m2 != null) {
                        String id2 = m2.optString("id", "");
                        if (!id2.isEmpty()) seenIds.add(id2);
                    }
                }
            }

            String name = msg.optString("name", "Someone");
            if (name.isEmpty()) name = msg.optString("ip", "Someone");
            String chatName = row.optString("chatName", "Relay");
            String text;
            if ("file".equals(msg.optString("kind"))) {
                StringBuilder files = new StringBuilder();
                JSONArray fa = msg.optJSONArray("files");
                if (fa != null) {
                    for (int f = 0; f < fa.length(); f++) {
                        if (f > 0) files.append(", ");
                        files.append(fa.getJSONObject(f).optString("name", "file"));
                    }
                }
                String t = msg.optString("text", "");
                text = (t.isEmpty() ? "" : t + " · ") + "📎 "
                        + (files.length() == 0 ? "file" : files.toString());
            } else {
                text = msg.optString("text", "");
            }
            if (text.length() > 160) text = text.substring(0, 160) + "…";
            final String title = chatName + " · " + name;
            final String bodyText = text;
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (notifier != null) notifier.post(title, bodyText);
                }
            });
            posted++;
        }
        if (maxTs > sinceTs) sinceTs = maxTs;
        persistState();
        return posted;
    }

    private String accessToken() {
        try {
            return getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_TOKEN, "");
        } catch (Throwable t) {
            return "";
        }
    }

    private String httpsPollUrl(long since) {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String portal = prefs.getString(KEY_URL, DEFAULT_URL);
        if (portal == null || portal.isEmpty()) portal = DEFAULT_URL;
        portal = portal.trim();
        if (portal.regionMatches(true, 0, "http://", 0, 7)) {
            throw new IllegalStateException("HTTP forbidden");
        }
        if (!portal.regionMatches(true, 0, "https://", 0, 8)) {
            portal = "https://" + portal.replaceFirst("^/+", "");
        }
        Uri u = Uri.parse(portal);
        String host = u.getHost();
        if (host == null || host.isEmpty()) host = "www.blazejowski.co.uk";
        String root = host.toLowerCase().startsWith("www.") ? host.substring(4) : host;
        return "https://chat." + root + "/api/notify-poll?since=" + since;
    }

    private HttpsURLConnection openHttps(String urlStr, String token) throws Exception {
        if (urlStr == null || !urlStr.regionMatches(true, 0, "https://", 0, 8)) {
            throw new IllegalArgumentException("HTTPS required");
        }
        URL url = new URL(urlStr);
        if (!"https".equalsIgnoreCase(url.getProtocol())) {
            throw new IllegalArgumentException("HTTPS required");
        }
        HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(10000);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("User-Agent", "RelayAndroidPoll/2.18");
        conn.setRequestProperty("Authorization", "Bearer " + token);
        return conn;
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        return sb.toString();
    }

    private void persistState() {
        try {
            SharedPreferences.Editor ed = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
            ed.putLong(KEY_SINCE, sinceTs);
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (String id : seenIds) {
                if (n > 0) sb.append(',');
                sb.append(id);
                n++;
                if (n >= 200) break;
            }
            ed.putString(KEY_SEEN, sb.toString());
            ed.apply();
        } catch (Throwable ignored) {
        }
    }

    private boolean canPostNotifications() {
        if (Build.VERSION.SDK_INT < 33) return true;
        return checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                == PackageManager.PERMISSION_GRANTED;
    }

    /** Silent static FGS notice — never updated with debug text. */
    private void promoteForeground() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(
                this, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, FG_CHANNEL)
                .setContentTitle("Relay Chat")
                .setContentText("Message alerts active")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setPriority(Notification.PRIORITY_MIN)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(FG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(FG_ID, n);
        }
    }

    private void ensureFgChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        try {
            nm.deleteNotificationChannel("relay_keepalive");
            nm.deleteNotificationChannel("relay_service_quiet");
        } catch (Throwable ignored) {
        }
        NotificationChannel ch = new NotificationChannel(
                FG_CHANNEL, "Keep-alive (required)", NotificationManager.IMPORTANCE_LOW);
        // LOW (not MIN): some Samsungs drop MIN FGS and then kill the service.
        ch.setDescription("Silent keep-alive so message alerts work in the background. Not a chat message. You can collapse this notification.");
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
        nm.createNotificationChannel(ch);
    }

    private void acquireWake() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) return;
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return;
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "relay:poll");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(15 * 60 * 1000L);
        } catch (Throwable ignored) {
        }
    }

    private void renewWake() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.acquire(15 * 60 * 1000L);
            else acquireWake();
        } catch (Throwable ignored) {
        }
    }

    private void releaseWake() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {
        }
        wakeLock = null;
    }

    public static void saveAccessToken(Context ctx, String token) {
        if (token == null) return;
        token = token.trim();
        if (token.isEmpty()) return;
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE)
                .edit()
                .putString(KEY_TOKEN, token)
                .apply();
    }

    public static void setSelfIdentity(Context ctx, String name, String ip) {
        SharedPreferences.Editor ed = ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit();
        if (name != null && !name.trim().isEmpty()) {
            ed.putString(KEY_SELF_NAME, name.trim());
        }
        if (ip != null && !ip.trim().isEmpty()) {
            ed.putString(KEY_SELF_IP, ip.trim());
        }
        ed.apply();
    }

    public static void setInstantEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_INSTANT, enabled)
                .apply();
        if (enabled) start(ctx);
        else stop(ctx);
    }

    public static boolean isInstantEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean(KEY_INSTANT, true);
    }

    public static void start(Context ctx) {
        try {
            if (!isInstantEnabled(ctx)) return;
            Intent i = new Intent(ctx, RelayNotifyService.class);
            i.setAction(ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    public static void stop(Context ctx) {
        try {
            Intent i = new Intent(ctx, RelayNotifyService.class);
            i.setAction(ACTION_STOP);
            ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    public static void restart(Context ctx) {
        try {
            Intent i = new Intent(ctx, RelayNotifyService.class);
            i.setAction(ACTION_RESTART);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    public static void test(Context ctx) {
        try {
            Intent i = new Intent(ctx, RelayNotifyService.class);
            i.setAction(ACTION_TEST);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable t) {
            try {
                new MessageNotifier(ctx).post("Relay Chat", "Test notification");
            } catch (Throwable ignored) {
            }
        }
    }
}
