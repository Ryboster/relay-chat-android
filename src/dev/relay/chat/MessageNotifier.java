package dev.relay.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

/**
 * Local notifications for new chat messages. Requires the WebView process to
 * still be alive (no FCM). The Activity keeps WebView timers running in
 * onPause so the JS bridge can fire while backgrounded.
 */
final class MessageNotifier {
    static final String CHANNEL_ID = "messages_v2";

    private final Context context;

    MessageNotifier(Context context) {
        this.context = context.getApplicationContext();
        NotificationManager nm = manager();
        // Delete the old silent/misconfigured channel if present so IMPORTANCE sticks.
        try {
            nm.deleteNotificationChannel("messages");
        } catch (Exception ignored) {
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Chat messages", NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("New messages from Relay Chat");
        channel.enableLights(true);
        channel.setLightColor(Color.parseColor("#2DD4BF"));
        channel.enableVibration(true);
        channel.setVibrationPattern(new long[] { 0, 180, 80, 180 });
        channel.setShowBadge(true);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        int usage = Build.VERSION.SDK_INT >= 33
                ? AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT
                : AudioAttributes.USAGE_NOTIFICATION;
        AudioAttributes audio = new AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        channel.setSound(Settings.System.DEFAULT_NOTIFICATION_URI, audio);
        nm.createNotificationChannel(channel);
    }

    void post(String title, String body) {
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        String text = body == null ? "" : body;
        Intent open = new Intent(context, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pending = PendingIntent.getActivity(
                context,
                0,
                open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title == null || title.isEmpty() ? "Relay Chat" : title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setOnlyAlertOnce(false)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setDefaults(Notification.DEFAULT_ALL)
                .setPriority(Notification.PRIORITY_HIGH);
        if (Build.VERSION.SDK_INT >= 26) {
            builder.setColor(Color.parseColor("#2DD4BF"));
        }
        manager().notify((int) (System.currentTimeMillis() & 0x7fffffff), builder.build());
    }

    private NotificationManager manager() {
        return (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
    }
}
