package dev.relay.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

/** Foreground-process notifications. No push service: the WebView must be alive. */
final class MessageNotifier {
    static final String CHANNEL_ID = "messages";

    private final Context context;

    MessageNotifier(Context context) {
        this.context = context;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "Chat messages", NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("New messages from Relay Chat");
        manager().createNotificationChannel(channel);
    }

    void post(String title, String body) {
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        String text = body == null ? "" : body;
        Intent open = new Intent(context, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pending = PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title == null || title.isEmpty() ? "Relay Chat" : title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build();
        manager().notify((int) (System.currentTimeMillis() & 0x7fffffff), notification);
    }

    private NotificationManager manager() {
        return (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
    }
}
