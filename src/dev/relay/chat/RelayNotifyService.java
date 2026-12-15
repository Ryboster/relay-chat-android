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
import android.webkit.CookieManager;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.SSLSocketFactory;

/**
 * Foreground WebSocket notifier. Safe on Android 13 / Samsung: starts
 * foreground immediately, never touches CookieManager until WebView has
 * initialized the cookie store, and degrades gracefully on errors.
 */
public class RelayNotifyService extends Service {
    public static final String ACTION_START = "dev.relay.chat.NOTIFY_START";
    public static final String ACTION_STOP = "dev.relay.chat.NOTIFY_STOP";
    public static final String ACTION_TEST = "dev.relay.chat.NOTIFY_TEST";

    private static final String PREFS = "relay";
    private static final String KEY_URL = "server_url";
    private static final String DEFAULT_URL = "https://www.blazejowski.co.uk";
    private static final String FG_CHANNEL = "relay_keepalive";
    private static final int FG_ID = 42;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebSocketClient client;
    private MessageNotifier notifier;
    private boolean running;
    private int backoffMs = 2000;
    private String selfIp = "";
    private PowerManager.WakeLock wakeLock;

    private final Runnable reconnect = new Runnable() {
        @Override
        public void run() {
            if (running) connectSafe();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            notifier = new MessageNotifier(this);
        } catch (Throwable t) {
            notifier = null;
        }
        ensureFgChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // ALWAYS enter foreground within seconds of startForegroundService.
        try {
            startAsForeground("Relay Chat", "Starting…");
        } catch (Throwable t) {
            // Without a visible FG notification Android will kill us — stop cleanly.
            stopSelf();
            return START_NOT_STICKY;
        }

        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            running = false;
            handler.removeCallbacks(reconnect);
            closeClient();
            releaseWake();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_TEST.equals(action)) {
            if (notifier != null) {
                notifier.post("Relay Chat", "Test notification — alerts work on this device.");
            }
            // Fall through and ensure the listener is running too.
        }

        if (!canPostNotifications()) {
            startAsForeground("Relay Chat", "Enable notifications in settings");
            // Don't spin WS without ability to alert; stay alive so user sees the notice.
            return START_STICKY;
        }

        running = true;
        acquireWake();
        startAsForeground("Relay Chat", "Listening for messages…");
        // Defer connect so onStartCommand returns quickly (Samsung ANR/FGS watchdog).
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (running) connectSafe();
            }
        }, 400);
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacks(reconnect);
        closeClient();
        releaseWake();
        super.onDestroy();
    }

    private boolean canPostNotifications() {
        if (Build.VERSION.SDK_INT < 33) return true;
        return checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                == PackageManager.PERMISSION_GRANTED;
    }

    private void startAsForeground(String title, String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(
                this, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, FG_CHANNEL)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build();

        // API 34+ wants an explicit type; API 33 Samsung is happier with plain startForeground.
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(FG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(FG_ID, n);
        }
    }

    private void ensureFgChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                FG_CHANNEL, "Background connection", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Keeps Relay Chat connected for message alerts");
        ch.setShowBadge(false);
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    private void acquireWake() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) return;
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return;
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "relay:notify");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(60 * 60 * 1000L); // 1h max chunks; reconnect renews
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

    private String chatWsUrl() {
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String portal = prefs.getString(KEY_URL, DEFAULT_URL);
        Uri u = Uri.parse(portal == null ? DEFAULT_URL : portal);
        String host = u.getHost();
        if (host == null || host.isEmpty()) host = "www.blazejowski.co.uk";
        String root = host.toLowerCase().startsWith("www.") ? host.substring(4) : host;
        return "wss://chat." + root + "/ws";
    }

    private String cookieHeader() {
        // CookieManager can crash if the WebView provider was never touched.
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            String portal = prefs.getString(KEY_URL, DEFAULT_URL);
            Uri u = Uri.parse(portal == null ? DEFAULT_URL : portal);
            String host = u.getHost();
            if (host == null) host = "www.blazejowski.co.uk";
            String root = host.startsWith("www.") ? host.substring(4) : host;
            String[] urls = new String[] {
                    portal,
                    "https://chat." + root + "/",
                    "https://" + root + "/",
                    "https://www." + root + "/",
            };
            StringBuilder all = new StringBuilder();
            for (String url : urls) {
                if (url == null) continue;
                String c = cm.getCookie(url);
                if (c != null && !c.isEmpty()) {
                    if (all.length() > 0) all.append("; ");
                    all.append(c);
                }
            }
            return all.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private void connectSafe() {
        try {
            connect();
        } catch (Throwable t) {
            scheduleReconnect();
        }
    }

    private synchronized void connect() {
        if (!running) return;
        closeClient();
        final String url = chatWsUrl();
        final String cookie = cookieHeader();
        Map<String, String> headers = new HashMap<String, String>();
        if (cookie != null && !cookie.isEmpty()) {
            headers.put("Cookie", cookie);
        }
        headers.put("User-Agent", "RelayAndroidNotify/2.13");
        URI uri = URI.create(url);
        client = new WebSocketClient(uri, headers) {
            @Override
            public void onOpen(ServerHandshake handshakedata) {
                backoffMs = 2000;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            startAsForeground("Relay Chat", "Connected · alerts on");
                        } catch (Throwable ignored) {
                        }
                    }
                });
                try {
                    JSONObject hello = new JSONObject();
                    hello.put("type", "hello");
                    JSONObject info = new JSONObject();
                    info.put("ua", "RelayAndroidNotify");
                    info.put("platform", "android-service");
                    hello.put("info", info);
                    send(hello.toString());
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onMessage(String message) {
                handleFrame(message);
            }

            @Override
            public void onClose(int code, String reason, boolean remote) {
                scheduleReconnect();
            }

            @Override
            public void onError(Exception ex) {
                scheduleReconnect();
            }
        };
        try {
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            client.setSocketFactory(factory);
        } catch (Throwable ignored) {
        }
        client.connect();
    }

    private void handleFrame(String raw) {
        try {
            JSONObject data = new JSONObject(raw);
            String type = data.optString("type", "");
            if ("presence".equals(type)) {
                selfIp = data.optString("selfIp", selfIp);
                return;
            }
            if (!"message".equals(type)) return;
            JSONObject msg = data.optJSONObject("message");
            if (msg == null) return;
            String ip = msg.optString("ip", "");
            if (!selfIp.isEmpty() && selfIp.equals(ip)) return;

            String name = msg.optString("name", "");
            if (name.isEmpty()) name = ip.isEmpty() ? "Someone" : ip;
            String body;
            if ("file".equals(msg.optString("kind"))) {
                StringBuilder files = new StringBuilder();
                JSONArray arr = msg.optJSONArray("files");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        if (i > 0) files.append(", ");
                        files.append(arr.getJSONObject(i).optString("name", "file"));
                    }
                }
                String text = msg.optString("text", "");
                body = (text.isEmpty() ? "" : text + " · ") + "📎 "
                        + (files.length() == 0 ? "file" : files.toString());
            } else {
                body = msg.optString("text", "");
            }
            if (body.length() > 160) body = body.substring(0, 160) + "…";
            final String t = name;
            final String b = body;
            handler.post(new Runnable() {
                @Override
                public void run() {
                    if (notifier != null) notifier.post(t, b);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private void scheduleReconnect() {
        if (!running) return;
        handler.removeCallbacks(reconnect);
        handler.postDelayed(reconnect, backoffMs);
        backoffMs = Math.min(backoffMs * 2, 60000);
        handler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    startAsForeground("Relay Chat", "Reconnecting…");
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private synchronized void closeClient() {
        if (client != null) {
            try {
                client.close();
            } catch (Throwable ignored) {
            }
            client = null;
        }
    }

    public static void start(Context ctx) {
        try {
            Intent i = new Intent(ctx, RelayNotifyService.class);
            i.setAction(ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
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

    public static void test(Context ctx) {
        try {
            Intent i = new Intent(ctx, RelayNotifyService.class);
            i.setAction(ACTION_TEST);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable t) {
            // last resort: direct local notification without service
            try {
                new MessageNotifier(ctx).post("Relay Chat", "Test notification");
            } catch (Throwable ignored) {
            }
        }
    }
}
