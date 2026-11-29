package com.tidechat.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 后台生成完成后的系统通知：应用不在前台时，回答生成完 / 生成失败都发一条，
 * 点通知回到对应会话继续看。
 */
final class Notifier {
    private static final String CHANNEL_ID = "generation";
    private static final int NOTIFY_ID = 4101;

    private Notifier() {}

    private static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "回答生成",
                NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription("会话在后台生成完成或失败时提醒");
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);
    }

    /** 生成完成（或失败）时调用；没有通知权限时静默跳过。 */
    static void notifyDone(Context c, Conversation conv, Message assistant, String error) {
        if (conv == null || assistant == null) return;
        if (Build.VERSION.SDK_INT >= 33
                && c.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return;
        }
        ensureChannel(c);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        String title = conv.title == null || conv.title.trim().isEmpty() ? "新对话" : conv.title.trim();
        String text;
        if (error != null && !error.trim().isEmpty()) {
            text = "生成失败：" + error.trim();
        } else {
            String body = assistant.content == null ? "" : assistant.content.trim().replace('\n', ' ');
            if (body.isEmpty()) body = "回答已生成";
            text = body.length() > 80 ? body.substring(0, 80) + "…" : body;
        }
        Intent intent = new Intent(c, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("open_id", conv.id);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(c, 0, intent, flags);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(c, CHANNEL_ID)
                : new Notification.Builder(c);
        b.setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(pi);
        if (error != null && !error.trim().isEmpty()) b.setTicker("回答生成失败");
        try {
            nm.notify(NOTIFY_ID, b.build());
        } catch (Exception ignored) {
            // 个别 ROM 在后台禁止通知，忽略即可
        }
    }

    static void cancel(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(NOTIFY_ID);
    }
}