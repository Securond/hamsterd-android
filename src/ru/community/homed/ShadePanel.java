package ru.community.homed;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.view.View;
import android.widget.RemoteViews;

/**
 * Плашка HAMSTERd с несколькими переключателями в области уведомлений (шторке).
 * Тёмная карточка 3×2: иконка + название + вкл/выкл; тап по ячейке переключает
 * сущность HOMEd (работает и при закрытом приложении через мост QsTiles).
 * Включается/настраивается в Настройках → «Плашка в шторке».
 */
public final class ShadePanel {
    public static final String CHANNEL_ID = "homed_panel_v2";
    public static final int NOTIFY_ID = 1002;
    public static final String ACTION_TOGGLE = "ru.community.homed.SHADE_PANEL_TOGGLE";
    public static final String EXTRA_SLOT = "slot";
    private static final String PREFS = "qs_tiles";
    private static final String KEY_ENABLED = "panel_enabled";

    private static final int[] CELL_IDS = {
            R.id.cell1, R.id.cell2, R.id.cell3, R.id.cell4, R.id.cell5, R.id.cell6, R.id.cell7, R.id.cell8};
    private static final int[] ICON_IDS = {
            R.id.icon1, R.id.icon2, R.id.icon3, R.id.icon4, R.id.icon5, R.id.icon6, R.id.icon7, R.id.icon8};
    private static final int[] DOT_IDS = {
            R.id.dot1, R.id.dot2, R.id.dot3, R.id.dot4, R.id.dot5, R.id.dot6, R.id.dot7, R.id.dot8};
    private static final int[] LABEL_IDS = {
            R.id.label1, R.id.label2, R.id.label3, R.id.label4, R.id.label5, R.id.label6, R.id.label7, R.id.label8};
    private static final int[] COL_IDS = {
            R.id.col1, R.id.col2, R.id.col3, R.id.col4, R.id.col5, R.id.col6, R.id.col7, R.id.col8};

    /** Кэш отрисованных иконок (иконка + состояние: выкл — приглушённая, вкл — яркая). */
    private static final java.util.Map<String, android.graphics.Bitmap> ICON_CACHE = new java.util.HashMap<>();

    public static android.graphics.Bitmap iconBitmapFor(Context app, String key, boolean on) {
        return iconBitmap(app.getApplicationContext(), key, on);
    }

    private static android.graphics.Bitmap iconBitmap(Context app, String key, boolean on) {
        String ck = key + (on ? "_on" : "_off");
        android.graphics.Bitmap cached = ICON_CACHE.get(ck);
        if (cached != null) return cached;
        int sz = Math.max(24, Math.round(28 * app.getResources().getDisplayMetrics().density));
        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(sz, sz, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bmp);
        android.graphics.drawable.Drawable d = app.getResources().getDrawable(iconRes(key));
        d = d.mutate();
        d.setBounds(0, 0, sz, sz);
        d.setTint(on ? iconOnColor(key) : ICON_OFF_COLOR);
        d.draw(c);
        ICON_CACHE.put(ck, bmp);
        return bmp;
    }

    public static final String[] ICON_KEYS = {
            "default", "light", "power", "switch", "heat", "tv", "camera", "lock", "water"};
    public static final String[] ICON_LABELS = {
            "Стандарт", "Свет", "Питание/розетка", "Выключатель", "Обогрев", "ТВ", "Камера", "Замок", "Вода"};
    private static final int[] ICON_RES = {
            R.drawable.ic_panel_default, R.drawable.ic_panel_light, R.drawable.ic_panel_power,
            R.drawable.ic_panel_switch, R.drawable.ic_panel_heat, R.drawable.ic_panel_tv,
            R.drawable.ic_panel_camera, R.drawable.ic_panel_lock, R.drawable.ic_panel_water};
    /** Цвет иконки во включённом состоянии (подобрано под тип устройства, как у Xiaomi). */
    private static final int[] ICON_ON_COLORS = {
            0xFF35B8A6,   // default — бирюзовый
            0xFFFFD54F,   // light — жёлтый
            0xFF4CD07D,   // power/розетка — зелёный
            0xFF35B8A6,   // switch — бирюзовый
            0xFFFF6B4A,   // heat — красно-оранжевый
            0xFF64B5F6,   // tv — синий
            0xFF64B5F6,   // camera — синий
            0xFFFFB74D,   // lock — оранжевый
            0xFF4FC3F7};  // water — голубой
    private static final int ICON_OFF_COLOR = 0xFF8A94A3;

    /** Цвет иконки для типа (используется и в настройках). */
    public static int iconOnColor(String key) {
        for (int i = 0; i < ICON_KEYS.length; i++) if (ICON_KEYS[i].equals(key)) return ICON_ON_COLORS[i];
        return ICON_ON_COLORS[0];
    }

    private static Context appCtx;
    private static boolean watcherAdded = false;

    private ShadePanel() { }

    public static int iconRes(String key) {
        for (int i = 0; i < ICON_KEYS.length; i++) if (ICON_KEYS[i].equals(key)) return ICON_RES[i];
        return R.drawable.ic_panel_default;
    }

    public static int iconIndex(String key) {
        for (int i = 0; i < ICON_KEYS.length; i++) if (ICON_KEYS[i].equals(key)) return i;
        return 0;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ENABLED, false);
    }

    public static void setEnabled(Context ctx, boolean on) {
        Context app = ctx.getApplicationContext();
        prefs(app).edit().putBoolean(KEY_ENABLED, on).apply();
        if (on) {
            ensureWatcher(app);
            QsTiles.refresh(app);
            refresh(app);
        } else {
            cancel(app);
        }
    }

    public static void cancel(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getApplicationContext()
                    .getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIFY_ID);
        } catch (Throwable ignored) { }
    }

    private static void ensureWatcher(Context app) {
        appCtx = app;
        if (watcherAdded) return;
        watcherAdded = true;
        QsTiles.addWatcher(() -> {
            if (appCtx != null && isEnabled(appCtx)) refresh(appCtx);
        });
    }

    private static void ensureChannel(Context app) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) return;
            // Обычная важность (но без звука/вибрации): тихие LOW-каналы HyperOS сворачивает/прячет
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Плашка переключателей",
                    NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("Плашка HAMSTERd с переключателями в шторке");
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setShowBadge(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        } catch (Throwable ignored) { }
    }

    private static boolean canShow(Context app) {
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && app.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return false;
            if (Build.VERSION.SDK_INT >= 24 && !nm.areNotificationsEnabled()) return false;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static PendingIntent openAppIntent(Context app) {
        Intent it = new Intent(app, MainActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        it.putExtra(MainActivity.EXTRA_OPEN_QS, true);
        return PendingIntent.getActivity(app, 0, it,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Перерисовать и показать плашку (если включена и есть разрешение на уведомления). */
    public static void refresh(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        appCtx = app;
        if (!isEnabled(app)) return;
        ensureWatcher(app);
        if (!canShow(app)) return;
        try {
            ensureChannel(app);
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            RemoteViews rv = buildViews(app);
            PendingIntent openPi = openAppIntent(app);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(app, CHANNEL_ID);
            else b = new Notification.Builder(app);
            b.setSmallIcon(R.drawable.ic_stat_homed)
                    .setContentTitle("HAMSTERd — переключатели")
                    .setContentText("Плашка быстрых переключателей")
                    .setOngoing(true)
                    .setShowWhen(false)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(openPi)
                    .setCustomContentView(rv)
                    .setCustomBigContentView(rv);
            if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_LOW);
            nm.notify(NOTIFY_ID, b.build());
        } catch (Throwable t) {
            android.util.Log.d("HOMEd", "ShadePanel.refresh err " + t);
        }
    }

    private static RemoteViews buildViews(Context app) {
        RemoteViews rv = new RemoteViews(app.getPackageName(), R.layout.shade_panel);
        PendingIntent openPi = openAppIntent(app);
        rv.setOnClickPendingIntent(R.id.panel_title, openPi);
        rv.setOnClickPendingIntent(R.id.panel_settings, openPi);
        int row2Visible = View.GONE;
        for (int i = 0; i < QsTiles.PANEL_SLOTS && i < CELL_IDS.length; i++) {
            int ch = QsTiles.PANEL_BASE + i + 1;
            if (!QsTiles.hasBindingCh(app, ch)) {
                rv.setViewVisibility(COL_IDS[i], View.GONE);
                continue;
            }
            if (i >= 4) row2Visible = View.VISIBLE;
            rv.setViewVisibility(COL_IDS[i], View.VISIBLE);
            boolean on = QsTiles.onOfCh(app, ch);
            String icon = QsTiles.iconOfCh(app, ch);
            // как у Xiaomi: выключено — приглушённая иконка на сером круге; включено —
            // яркая иконка + зелёная точка-индикатор
            rv.setImageViewBitmap(ICON_IDS[i], iconBitmap(app, icon, on));
            rv.setViewVisibility(DOT_IDS[i], on ? View.VISIBLE : View.GONE);
            String title = QsTiles.titleOfCh(app, ch);
            if (title == null || title.isEmpty()) title = "—";
            if (QsTiles.isBusy(ch)) title = "…";
            rv.setTextViewText(LABEL_IDS[i], title);
            rv.setInt(CELL_IDS[i], "setBackgroundResource",
                    on ? R.drawable.shade_cell_on : R.drawable.shade_cell_off);
            Intent it = new Intent(app, ShadePanelReceiver.class)
                    .setAction(ACTION_TOGGLE)
                    .putExtra(EXTRA_SLOT, i + 1);
            PendingIntent pi = PendingIntent.getBroadcast(app, 2000 + i, it,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            rv.setOnClickPendingIntent(CELL_IDS[i], pi);
        }
        rv.setViewVisibility(R.id.row2, row2Visible);
        return rv;
    }
}
