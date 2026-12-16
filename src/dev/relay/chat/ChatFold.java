package dev.relay.chat;

import android.app.Activity;
import android.net.Uri;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Swipe-right chat list for services that have chats:
 * Relay Chat (chat.*) and Agent Webchat (agent.*). Not portal/markdown.
 */
final class ChatFold {
    private final Activity activity;
    private final WebView webView;
    private final FrameLayout overlay;
    private final View sheet;
    private final ListView list;
    private final TextView status;
    private final List<Chat> chats = new ArrayList<>();
    private boolean open;
    private boolean enabled;
    private String pendingId;
    private float downX;
    private float downY;
    private boolean tracking;

    ChatFold(Activity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
        overlay = activity.findViewById(R.id.chat_fold);
        sheet = activity.findViewById(R.id.chat_fold_sheet);
        list = activity.findViewById(R.id.chat_fold_list);
        status = activity.findViewById(R.id.chat_fold_status);
        View scrim = activity.findViewById(R.id.chat_fold_scrim);

        scrim.setOnClickListener(v -> setOpen(false));
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < chats.size()) select(chats.get(position));
        });
        watch(webView);
        watch(sheet);
        watch(scrim);
        setEnabled(false);
    }

    boolean consumeBack() {
        if (!open) return false;
        setOpen(false);
        return true;
    }

    void onPageFinished(String url) {
        setEnabled(foldKind(url) != null);
        if (pendingId == null || !enabled) return;
        injectSelect(0);
    }

    private void setEnabled(boolean on) {
        enabled = on;
        if (!on) {
            open = false;
            overlay.setVisibility(View.GONE);
        }
    }

    private void toggle() {
        if (!enabled) return;
        setOpen(!open);
    }

    private void setOpen(boolean next) {
        if (!enabled && next) return;
        open = next;
        if (next) {
            overlay.setVisibility(View.VISIBLE);
            sheet.setTranslationX(-sheetWidth());
            sheet.post(() -> sheet.animate().translationX(0).setDuration(180).start());
            load();
            return;
        }
        sheet.animate().translationX(-sheetWidth()).setDuration(160).withEndAction(() -> {
            overlay.setVisibility(View.GONE);
        }).start();
    }

    private int sheetWidth() {
        int width = sheet.getWidth();
        if (width > 0) return width;
        return Math.round(280 * activity.getResources().getDisplayMetrics().density);
    }

    private void watch(View view) {
        view.setOnTouchListener((v, event) -> {
            if (!enabled) return false;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                downX = event.getX();
                downY = event.getY();
                tracking = true;
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP && tracking) {
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                tracking = false;
                if (Math.abs(dx) > dp(64) && Math.abs(dx) > Math.abs(dy) * 1.3f) {
                    if (dx > 0) {
                        if (open) {
                            setOpen(false);
                            return true;
                        }
                        js("window.__agentCloseSystem&&window.__agentCloseSystem()");
                        toggle();
                        return true;
                    }
                    if (open) {
                        setOpen(false);
                        return true;
                    }
                    if ("agent".equals(foldKind(webView.getUrl()))) {
                        js("window.__agentToggleSystem&&window.__agentToggleSystem()");
                        return true;
                    }
                }
            } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                tracking = false;
            }
            return false;
        });
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private void load() {
        status.setVisibility(View.VISIBLE);
        status.setText("Loading chats…");
        list.setVisibility(View.GONE);
        final String kind = foldKind(webView.getUrl());
        new Thread(() -> {
            try {
                List<Chat> found = fetch(kind);
                activity.runOnUiThread(() -> show(found, found.isEmpty() ? "No chats yet." : null));
            } catch (Exception e) {
                activity.runOnUiThread(() -> show(new ArrayList<>(), "Could not load chats. Sign in on the portal first."));
            }
        }).start();
    }

    private void show(List<Chat> found, String message) {
        if (!open) return;
        chats.clear();
        chats.addAll(found);
        List<String> names = new ArrayList<>();
        for (Chat chat : chats) names.add(chat.name);
        list.setAdapter(new ArrayAdapter<>(activity, R.layout.chat_fold_item, names));
        boolean empty = message != null;
        status.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (message != null) status.setText(message);
        list.setVisibility(chats.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private List<Chat> fetch(String kind) throws Exception {
        if (kind == null) return new ArrayList<>();
        String origin = originFor(kind);
        String api = "agent".equals(kind) ? origin + "/api/sessions" : origin + "/api/chats";
        if (!api.startsWith("https://")) throw new Exception("HTTPS required");
        HttpURLConnection conn = (HttpURLConnection) new URL(api).openConnection();
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("Accept", "application/json");
        String cookie = CookieManager.getInstance().getCookie(api);
        if (cookie != null) conn.setRequestProperty("Cookie", cookie);
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = read(in);
        conn.disconnect();
        if (code == 401 || code == 403) throw new Exception("unauthorized");
        JSONObject json = new JSONObject(body);
        JSONArray array = json.optJSONArray("agent".equals(kind) ? "sessions" : "chats");
        List<Chat> found = new ArrayList<>();
        if (array == null) return found;
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null) continue;
            Chat chat = new Chat();
            chat.id = item.optString("id", "");
            chat.name = item.optString("title", item.optString("name", "Chat"));
            if (chat.name == null || chat.name.isEmpty()) chat.name = "Untitled";
            if (!chat.id.isEmpty()) found.add(chat);
        }
        return found;
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
        return out.toString("UTF-8");
    }

    private void select(Chat chat) {
        pendingId = chat.id;
        setOpen(false);
        String kind = foldKind(webView.getUrl());
        String page = originFor(kind) + "/";
        String host = hostOf(webView.getUrl());
        if (host != null && host.equalsIgnoreCase(hostOf(page))) {
            injectSelect(0);
        } else if (page.startsWith("https://")) {
            webView.loadUrl(page);
        }
    }

    private void js(String code) {
        webView.evaluateJavascript("(function(){" + code + ";return 1})()", null);
    }

    private void injectSelect(int attempt) {
        String id = pendingId;
        if (id == null) return;
        String kind = foldKind(webView.getUrl());
        String hook = "agent".equals(kind) ? "__agentSelectSession" : "__relaySelectChat";
        String js = "(function(){"
                + "var id=" + jsString(id) + ";"
                + "var fn=window." + hook + ";"
                + "if(typeof fn==='function'){fn(id);return 'ok';}"
                + "return 'wait';"
                + "})()";
        webView.evaluateJavascript(js, value -> {
            if (value != null && value.contains("ok")) {
                pendingId = null;
                return;
            }
            if (attempt < 10) webView.postDelayed(() -> injectSelect(attempt + 1), 250);
        });
    }

    private String foldKind(String url) {
        String host = hostOf(url);
        if (host == null) return null;
        String lower = host.toLowerCase();
        String root = domainRoot();
        if (lower.equals("chat." + root) || lower.startsWith("chat.")) return "relay";
        if (lower.equals("agent." + root) || lower.startsWith("agent.")) return "agent";
        return null;
    }

    private String originFor(String kind) {
        String root = domainRoot();
        if ("agent".equals(kind)) return "https://agent." + root;
        return "https://chat." + root;
    }

    private String domainRoot() {
        Uri portal = Uri.parse(prefsUrl());
        String host = portal.getHost();
        if (host == null || host.isEmpty()) return "blazejowski.co.uk";
        String lower = host.toLowerCase();
        if (lower.startsWith("www.")) return host.substring(4);
        if (lower.startsWith("chat.")) return host.substring(5);
        if (lower.startsWith("agent.")) return host.substring(6);
        return host;
    }

    private String prefsUrl() {
        return activity.getSharedPreferences("relay", Activity.MODE_PRIVATE)
                .getString("server_url", "https://www.blazejowski.co.uk");
    }

    private static String hostOf(String url) {
        if (url == null) return null;
        return Uri.parse(url).getHost();
    }

    private static String jsString(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static final class Chat {
        String id;
        String name;
    }
}
