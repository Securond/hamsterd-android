package ru.community.homed;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

/**
 * Push-уведомления HOMEd (FCM): канал уведомлений, разрешения Android 13+, показ уведомлений,
 * получение FCM-токена и передача его на сервер.
 */
public final class Push {
    public static final String CHANNEL_ID = "homed";
    public static final String CHANNEL_NAME = "HAMSTERd";
    public static final int REQ_POST_NOTIFICATIONS = 4201;
    public static final int NOTIFY_ID = 1001;

    private Push() { }

    /** Создать канал уведомлений (Android 8+). Идемпотентно. */
    public static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Уведомления HAMSTERd (события умного дома)");
            ch.enableVibration(true);
            ch.enableLights(true);
            nm.createNotificationChannel(ch);
        } catch (Throwable t) {
            Log.w("HOMEdPush", "channel error", t);
        }
    }

    /** Можно ли сейчас показывать уведомления (разрешение + включённые уведомления приложения/канала). */
    public static boolean canPost(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return false;
            if (Build.VERSION.SDK_INT >= 24 && !nm.areNotificationsEnabled()) return false;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = nm.getNotificationChannel(CHANNEL_ID);
                if (ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Кнопка «Включить уведомления»: запрашивает разрешение Android 13+ или открывает
     * системные настройки уведомлений приложения. @return true, если запрос/переход выполнен.
     */
    public static boolean requestEnable(Context ctx) {
        ensureChannel(ctx);
        if (canPost(ctx)) return false;
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
                    && ctx instanceof Activity) {
                ((Activity) ctx).requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_POST_NOTIFICATIONS);
                return true;
            }
            Intent it;
            if (Build.VERSION.SDK_INT >= 26) {
                it = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                it.putExtra(Settings.EXTRA_APP_PACKAGE, ctx.getPackageName());
            } else {
                it = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                it.setData(Uri.parse("package:" + ctx.getPackageName()));
            }
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(it);
            return true;
        } catch (Throwable t) {
            Log.w("HOMEdPush", "requestEnable error", t);
            return false;
        }
    }

    /** Показать уведомление из data-сообщения (приложение на переднем плане или data-only пуш). */
    public static void show(Context ctx, String title, String body) {
        if (!canPost(ctx)) {
            Log.d("HOMEdPush", "notification skipped (no permission)");
            return;
        }
        ensureChannel(ctx);
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (title == null || title.trim().isEmpty()) title = "HAMSTERd";
            if (body == null) body = "";
            Intent it = new Intent(ctx, MainActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            // Текст сообщения — в интент, чтобы по тапу показать плашку в приложении.
            it.putExtra(MainActivity.EXTRA_PUSH_TITLE, title);
            it.putExtra(MainActivity.EXTRA_PUSH_BODY, body);
            PendingIntent pi = PendingIntent.getActivity(ctx, 0, it,
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CHANNEL_ID) : new Notification.Builder(ctx);
            int icon = ctx.getResources().getIdentifier("ic_stat_homed", "drawable", ctx.getPackageName());
            if (icon == 0) icon = android.R.drawable.ic_dialog_info;
            b.setSmallIcon(icon)
             .setContentTitle(title)
             .setContentText(body)
             .setStyle(new Notification.BigTextStyle().bigText(body))
             .setAutoCancel(true)
             .setContentIntent(pi)
             .setCategory(Notification.CATEGORY_MESSAGE)
             .setShowWhen(true);
            if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL);
            nm.notify(NOTIFY_ID, b.build());
        } catch (Throwable t) {
            Log.w("HOMEdPush", "show error", t);
        }
    }

    /** Получить FCM-токен (Firebase Messaging SDK), сохранить и отправить на сервер HOMEd. */
    public static void initFcm(Context ctx) {
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                com.google.firebase.FirebaseApp.initializeApp(app);
                com.google.firebase.messaging.FirebaseMessaging.getInstance().getToken()
                        .addOnSuccessListener(token -> {
                            try {
                                if (token == null || token.isEmpty()) return;
                                new ru.community.homed.Settings(app).saveFcmToken(token);
                                HomedClient c = HomedClient.active;
                                if (c != null) c.sendPushToken(token);
                            } catch (Throwable t) {
                                Log.w("HOMEdPush", "token save error", t);
                            }
                        })
                        .addOnFailureListener(e -> Log.w("HOMEdPush", "getToken failed: " + e));
            } catch (Throwable t) {
                Log.w("HOMEdPush", "FCM недоступен (нет Play Services или ресурсов Firebase): " + t);
            }
        }, "homed-fcm").start();
    }
}
