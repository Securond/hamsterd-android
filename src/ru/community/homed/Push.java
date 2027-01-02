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

    /** Штамп времени в уведомлении: «пришло в HH:mm», чтобы было видно, когда пуш пришёл. */
    public static String formatTime(long ms) {
        try {
            java.util.Calendar now = java.util.Calendar.getInstance();
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setTimeInMillis(ms);
            boolean today = now.get(java.util.Calendar.YEAR) == c.get(java.util.Calendar.YEAR)
                    && now.get(java.util.Calendar.DAY_OF_YEAR) == c.get(java.util.Calendar.DAY_OF_YEAR);
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(today ? "HH:mm" : "dd.MM HH:mm", java.util.Locale.getDefault());
            return f.format(new java.util.Date(ms));
        } catch (Throwable t) {
            return "";
        }
    }

    /** Текст уведомления/плашки со штампом времени: «<body> · HH:mm». */
    public static String withTime(String body, long ms) {
        String b = body == null ? "" : body.trim();
        String t = formatTime(ms);
        if (t.isEmpty()) return b;
        return b.isEmpty() ? ("пришло в " + t) : (b + " · " + t);
    }

    /** Показать уведомление (запись не из очереди — тап покажет плашку в приложении). */
    public static void show(Context ctx, String title, String body) {
        show(ctx, title, body, -1L, NOTIFY_ID, null);
    }

    /**
     * Показать уведомление со штампом времени.
     * pushId > 0 — уведомление запомнено в очереди пришедших (тап покажет их списком при открытии приложения);
     * notifyId — id в шторке (у каждого своя, чтобы несколько уведомлений не перекрывали друг друга).
     */
    public static void show(Context ctx, String title, String body, long pushId, int notifyId) {
        show(ctx, title, body, pushId, notifyId, null);
    }

    /** Как выше, но с картинкой (bmp != null → уведомление с фото — BigPictureStyle). */
    public static void show(Context ctx, String title, String body, long pushId, int notifyId, android.graphics.Bitmap bmp) {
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
            long now = System.currentTimeMillis();
            String text = withTime(body, now);
            Intent it = new Intent(ctx, MainActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            // Текст сообщения — в интент, чтобы по тапу показать плашку в приложении.
            it.putExtra(MainActivity.EXTRA_PUSH_TITLE, title);
            it.putExtra(MainActivity.EXTRA_PUSH_BODY, body);
            it.putExtra(MainActivity.EXTRA_PUSH_ID, pushId);
            it.putExtra(MainActivity.EXTRA_NOTIFY_ID, notifyId);
            PendingIntent pi = PendingIntent.getActivity(ctx, notifyId, it,
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CHANNEL_ID) : new Notification.Builder(ctx);
            int icon = ctx.getResources().getIdentifier("ic_stat_homed", "drawable", ctx.getPackageName());
            if (icon == 0) icon = android.R.drawable.ic_dialog_info;
            b.setSmallIcon(icon)
             .setContentTitle(title)
             .setContentText(text)
             .setWhen(now)
             .setShowWhen(true)
             .setAutoCancel(true)
             .setContentIntent(pi)
             .setCategory(Notification.CATEGORY_MESSAGE);
            if (bmp != null) {
                b.setLargeIcon(bmp);
                b.setStyle(new Notification.BigPictureStyle()
                        .bigPicture(bmp)
                        .setBigContentTitle(title)
                        .setSummaryText(text));
                b.setContentText(text);
            } else {
                b.setStyle(new Notification.BigTextStyle().bigText(text));
            }
            if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL);
            nm.notify(notifyId, b.build());
        } catch (Throwable t) {
            Log.w("HOMEdPush", "show error", t);
        }
    }

    /** Скачать картинку к пушу (JPEG по URL с релея). Возвращает null при любой ошибке/таймауте. */
    public static android.graphics.Bitmap downloadImage(String url, int timeoutMs) {
        if (url == null) return null;
        url = url.trim();
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return null;
        java.net.HttpURLConnection c = null;
        try {
            java.net.URL u = new java.net.URL(url);
            c = (java.net.HttpURLConnection) u.openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setInstanceFollowRedirects(true);
            if (c.getResponseCode() != 200) return null;
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 4 * 1024 * 1024) break;
                bos.write(buf, 0, n);
            }
            in.close();
            byte[] data = bos.toByteArray();
            if (data.length < 100) return null;
            return android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length);
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) { try { c.disconnect(); } catch (Throwable ignored) { } }
        }
    }

    // ---- очередь пришедших уведомлений (список при открытии приложения) ----

    private static final String PREFS_QUEUE = "homed_push_queue";
    private static final int QUEUE_MAX = 50;

    public static class Item {
        public long id;
        public long t;
        public String title;
        public String body;
    }

    private static org.json.JSONArray readQueue(Context ctx) {
        try {
            String s = ctx.getApplicationContext().getSharedPreferences(PREFS_QUEUE, Context.MODE_PRIVATE).getString("items", "[]");
            return new org.json.JSONArray(s);
        } catch (Throwable t) {
            return new org.json.JSONArray();
        }
    }

    private static void writeQueue(Context ctx, org.json.JSONArray arr) {
        try {
            ctx.getApplicationContext().getSharedPreferences(PREFS_QUEUE, Context.MODE_PRIVATE)
                    .edit().putString("items", arr.toString()).commit();
        } catch (Throwable ignored) { }
    }

    /** Запомнить уведомление, пришедшее в фоне (показывается списком при открытии приложения). @return id записи. */
    public static synchronized long storeUnseen(Context ctx, String title, String body) {
        org.json.JSONArray arr = readQueue(ctx);
        long id = System.currentTimeMillis();
        try {
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o != null) id = Math.max(id, o.optLong("id", 0) + 1);
            }
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("id", id);
            o.put("t", System.currentTimeMillis());
            o.put("title", title == null ? "" : title);
            o.put("body", body == null ? "" : body);
            arr.put(o);
            while (arr.length() > QUEUE_MAX) arr.remove(0);
            writeQueue(ctx, arr);
        } catch (Throwable ignored) { }
        return id;
    }

    /** Пришедшие, но ещё не показанные уведомления в хронологическом порядке (старые сверху). */
    public static synchronized java.util.List<Item> unseen(Context ctx) {
        java.util.List<Item> out = new java.util.ArrayList<>();
        org.json.JSONArray arr = readQueue(ctx);
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Item it = new Item();
            it.id = o.optLong("id", 0);
            it.t = o.optLong("t", 0);
            it.title = o.optString("title", "");
            it.body = o.optString("body", "");
            out.add(it);
        }
        java.util.Collections.sort(out, (a, b) -> Long.compare(a.t, b.t));
        return out;
    }

    public static synchronized void removeUnseen(Context ctx, long id) {
        org.json.JSONArray arr = readQueue(ctx);
        org.json.JSONArray out = new org.json.JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o != null && o.optLong("id", 0) != id) out.put(o);
        }
        writeQueue(ctx, out);
    }

    public static synchronized void clearUnseen(Context ctx) {
        writeQueue(ctx, new org.json.JSONArray());
    }

    /** Следующий id уведомления в шторке (2001..2999), чтобы несколько уведомлений не перекрывали друг друга. */
    public static synchronized int nextNotifyId(Context ctx) {
        try {
            android.content.SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS_QUEUE, Context.MODE_PRIVATE);
            int n = (p.getInt("notify_seq", 0) + 1) % 999;
            p.edit().putInt("notify_seq", n).apply();
            return 2001 + n;
        } catch (Throwable t) {
            return 2001;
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
