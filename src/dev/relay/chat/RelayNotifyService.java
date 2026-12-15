package dev.relay.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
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
 * Foreground WebSocket client that delivers message notifications even when
 * the WebView is frozen or the Activity is destroyed. Connects through the
 * public chat host using the portal session cookie.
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
    private int backoffMs = 1500;
    private String selfIp = "";

    private final Runnable reconnect = new Runnable() {
        @Override
        public void run() {
            if (running) connect();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        notifier = new MessageNotifier(this);
        ensureFgChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            running = false;
            closeClient();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_TEST.equals(action)) {
            startAsForeground("Relay Chat", "Notification test");
            notifier.post("Relay Chat", "Test notification — if you see this, alerts work.");
            // keep service if already running
            if (!running) {
                running = true;
                connect();
            }
            return START_STICKY;
        }

        running = true;
        startAsForeground("Relay Chat", "Listening for messages…");
        connect();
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
        super.onDestroy();
    }

    private void startAsForeground(String title, String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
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
        startForeground(FG_ID, n);
    }

    private void ensureFgChannel() {
        NotificationChannel ch = new NotificationChannel(
                FG_CHANNEL, "Background connection", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Keeps Relay Chat connected for message alerts");
        ch.setShowBadge(false);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(ch);
    }

    private String chatWsUrl() {
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String portal = prefs.getString(KEY_URL, DEFAULT_URL);
        Uri u = Uri.parse(portal);
        String host = u.getHost();
        if (host == null || host.isEmpty()) host = "www.blazejowski.co.uk";
        String root = host.toLowerCase().startsWith("www.") ? host.substring(4) : host;
        String chatHost = "chat." + root;
        return "wss://" + chatHost + "/ws";
    }

    private String cookieHeader() {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            String portal = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_URL, DEFAULT_URL);
            Uri u = Uri.parse(portal);
            String host = u.getHost();
            String root = host != null && host.startsWith("www.") ? host.substring(4) : host;
            String[] urls = new String[] {
                    portal,
                    "https://chat." + root + "/",
                    "https://" + root + "/",
                    "https://www." + root + "/",
            };
            StringBuilder all = new StringBuilder();
            for (String url : urls) {
                String c = cm.getCookie(url);
                if (c != null && !c.isEmpty()) {
                    if (all.length() > 0) all.append("; ");
                    all.append(c);
                }
            }
            return all.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private synchronized void connect() {
        if (!running) return;
        closeClient();
        final String url = chatWsUrl();
        final String cookie = cookieHeader();
        try {
            Map<String, String> headers = new HashMap<>();
            if (cookie != null && !cookie.isEmpty()) {
                headers.put("Cookie", cookie);
            }
            headers.put("User-Agent", "RelayAndroidNotify/2.12");
            URI uri = URI.create(url);
            client = new WebSocketClient(uri, headers) {
                @Override
                public void onOpen(ServerHandshake handshakedata) {
                    backoffMs = 1500;
                    handler.post(() -> startAsForeground("Relay Chat", "Connected · alerts on"));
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
            } catch (Exception ignored) {
            }
            client.connect();
        } catch (Exception e) {
            scheduleReconnect();
        }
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
            if (!selfIp.isEmpty() && selfIp.equals(ip)) return; // own message

            String chatId = data.optString("chat", "");
            String name = msg.optString("name", "Someone");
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
                body = (text.isEmpty() ? "" : text + " · ") + "📎 " + (files.length() == 0 ? "file" : files);
            } else {
                body = msg.optString("text", "");
            }
            if (body.length() > 160) body = body.substring(0, 160) + "…";
            String title = "Relay · " + name;
            if (!chatId.isEmpty()) title = name;
            final String t = title;
            final String b = body;
            handler.post(() -> notifier.post(t, b));
        } catch (Exception ignored) {
        }
    }

    private void scheduleReconnect() {
        if (!running) return;
        handler.removeCallbacks(reconnect);
        handler.postDelayed(reconnect, backoffMs);
        backoffMs = Math.min(backoffMs * 2, 60000);
        handler.post(() -> startAsForeground("Relay Chat", "Reconnecting…"));
    }

    private synchronized void closeClient() {
        if (client != null) {
            try {
                client.close();
            } catch (Exception ignored) {
            }
            client = null;
        }
    }

    public static void start(Context ctx) {
        Intent i = new Intent(ctx, RelayNotifyService.class);
        i.setAction(ACTION_START);
        ctx.startForegroundService(i);
    }

    public static void stop(Context ctx) {
        Intent i = new Intent(ctx, RelayNotifyService.class);
        i.setAction(ACTION_STOP);
        ctx.startService(i);
    }

    public static void test(Context ctx) {
        Intent i = new Intent(ctx, RelayNotifyService.class);
        i.setAction(ACTION_TEST);
        ctx.startForegroundService(i);
    }
}
