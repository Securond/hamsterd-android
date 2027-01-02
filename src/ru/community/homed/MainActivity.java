package ru.community.homed;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;

/** Корневая Activity: экран подключения или основной экран (дашборды/устройства/настройки). */
public class MainActivity extends Activity implements HomedClient.Listener, MainView.Callback {
    /** Extras интента уведомления (наш Push.show кладёт их в PendingIntent). */
    public static final String EXTRA_PUSH_TITLE = "homed_push_title";
    public static final String EXTRA_PUSH_BODY = "homed_push_body";
    public static final String EXTRA_PUSH_ID = "homed_push_id";
    public static final String EXTRA_NOTIFY_ID = "homed_notify_id";
    public static final String EXTRA_OPEN_QS = "homed_open_qs";

    private boolean unreadDialogShowing = false;

    private static volatile WeakReference<MainActivity> foreground = new WeakReference<>(null);

    private Settings settings;
    private HomedClient client;
    private Handler ui;
    private FrameLayout root;
    private MainView mainView;
    private ConnectView connectView;

    private long lastRefresh = 0;
    private boolean refreshScheduled = false;
    private boolean connectingFromForm = false;
    private boolean pendingOpenQs = false;
    private FrameLayout bannerView;

    private final Runnable doRefresh = () -> {
        refreshScheduled = false;
        lastRefresh = System.currentTimeMillis();
        if (mainView != null) mainView.refreshModel();
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        settings = new Settings(this);
        ui = new Handler(Looper.getMainLooper());
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        setContentView(root);

        showLastCrashIfAny();

        Push.ensureChannel(this);
        Push.initFcm(this);
        askPushPermissionOnce();
        if (ShadePanel.isEnabled(this)) ShadePanel.refresh(this);

        if (settings.host().isEmpty()) showConnect(null);
        else startClient();

        handlePushIntent(getIntent());
        if (handleOpenQsIntent(getIntent())) pendingOpenQs = true;
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handlePushIntent(intent);
        if (handleOpenQsIntent(intent)) {
            if (mainView != null) mainView.openQsSection();
            else pendingOpenQs = true;
        }
    }

    /** Открыть сразу раздел «Плитки в шторке» (переход из плитки Quick Settings). */
    private boolean handleOpenQsIntent(android.content.Intent it) {
        try {
            if (it == null) return false;
            // долгий тап по плитке в шторке: система запускает activity с action QS_TILE_PREFERENCES
            if ("android.service.quicksettings.action.QS_TILE_PREFERENCES".equals(it.getAction())) return true;
            if (it.getBooleanExtra(EXTRA_OPEN_QS, false)) {
                it.removeExtra(EXTRA_OPEN_QS);
                return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = new WeakReference<>(this);
        if (mainView != null) mainView.setAppActive(true);
        ui.postDelayed(this::showUnreadPushes, 500);
    }

    @Override
    protected void onPause() {
        if (foreground.get() == this) foreground = new WeakReference<>(null);
        if (mainView != null) mainView.setAppActive(false);
        super.onPause();
    }

    /** Пуш пришёл, пока приложение открыто: сразу показать плашку (без тапа по уведомлению). @return true, если показана. */
    public static boolean deliverPushToForeground(String title, String body) {
        return deliverPushToForeground(title, body, null);
    }

    /** То же, но с картинкой (может быть null). */
    public static boolean deliverPushToForeground(String title, String body, final android.graphics.Bitmap bmp) {
        final MainActivity a = foreground.get();
        if (a == null || a.isFinishing() || a.isDestroyed()) return false;
        if (body == null || body.trim().isEmpty()) return false;
        final String t = (title == null || title.trim().isEmpty()) ? "HAMSTERd" : title;
        a.ui.post(() -> {
            if (!a.isFinishing() && !a.isDestroyed() && foreground.get() == a) a.showPushBanner(t, body, bmp);
        });
        return true;
    }

    /** Достать текст уведомления из интента (наш Push.show или FCM SDK) и показать плашку. */
    private void handlePushIntent(android.content.Intent it) {
        if (it == null) return;
        try {
            android.os.Bundle dex = it.getExtras();
            boolean hasPush = dex != null && (dex.containsKey(EXTRA_PUSH_TITLE) || dex.containsKey(EXTRA_PUSH_BODY)
                    || dex.containsKey("gcm.n.title") || dex.containsKey("gcm.n.body")
                    || dex.containsKey("google.message_id") || dex.containsKey("title") || dex.containsKey("body"));
            if (hasPush) {
                StringBuilder db = new StringBuilder();
                for (String dk : dex.keySet()) db.append(dk).append('=').append(String.valueOf(dex.get(dk)).length()).append(';');
                HomedApp.sendDiag(this, "tap", "action=" + it.getAction() + " flags=" + it.getFlags() + " extras=" + db);
            }
        } catch (Throwable ignored) { }
        try {
            long pushId = it.getLongExtra(EXTRA_PUSH_ID, -1L);
            int notifyId = it.getIntExtra(EXTRA_NOTIFY_ID, 0);
            String title = strExtra(it, EXTRA_PUSH_TITLE);
            String body = strExtra(it, EXTRA_PUSH_BODY);
            if (body == null || body.trim().isEmpty()) {
                // Путь FCM SDK: notification-сообщение в фоне -> extras gcm.n.* и data-поля
                if (title == null) title = firstNonEmpty(strExtra(it, "gcm.n.title"), strExtra(it, "title"));
                body = firstNonEmpty(strExtra(it, "gcm.n.body"), strExtra(it, "body"), strExtra(it, "message"));
            }
            // Убрать уведомление, чтобы не висело после тапа
            try {
                android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(notifyId > 0 ? notifyId : Push.NOTIFY_ID);
            } catch (Throwable ignored) { }
            // Интент больше не несёт текст (чтобы не показать плашку повторно)
            it.removeExtra(EXTRA_PUSH_TITLE);
            it.removeExtra(EXTRA_PUSH_BODY);
            it.removeExtra(EXTRA_PUSH_ID);
            it.removeExtra(EXTRA_NOTIFY_ID);
            it.removeExtra("gcm.n.title");
            it.removeExtra("gcm.n.body");
            it.removeExtra("title");
            it.removeExtra("body");
            it.removeExtra("message");
            if (pushId > 0) {
                // уведомление запомнено в очереди пришедших — покажем их списком при открытии
                ui.postDelayed(this::showUnreadPushes, 500);
                return;
            }
            if (body == null || body.trim().isEmpty()) return;
            if (title == null || title.trim().isEmpty()) title = "HAMSTERd";
            showPushBanner(title, body);
        } catch (Throwable ignored) { }
    }

    /** Список пришедших, пока приложение было закрыто/в фоне, уведомлений — хронологически, старые сверху. */
    private void showUnreadPushes() {
        if (unreadDialogShowing || isFinishing() || isDestroyed()) return;
        final java.util.List<Push.Item> list = Push.unseen(this);
        if (list.isEmpty()) return;
        unreadDialogShowing = true;
        hidePushBanner();
        try {
            final float d = getResources().getDisplayMetrics().density;
            android.widget.LinearLayout col = new android.widget.LinearLayout(this);
            col.setOrientation(android.widget.LinearLayout.VERTICAL);
            int padH = Math.round(18 * d), padV = Math.round(10 * d);
            col.setPadding(padH, Math.round(4 * d), padH, padV);
            for (int i = 0; i < list.size(); i++) {
                Push.Item it = list.get(i);
                if (i > 0) {
                    android.view.View line = new android.view.View(this);
                    line.setBackgroundColor(0xFF232B36);
                    android.widget.LinearLayout.LayoutParams llp = new android.widget.LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(d)));
                    llp.topMargin = Math.round(10 * d);
                    llp.bottomMargin = Math.round(10 * d);
                    col.addView(line, llp);
                }
                android.widget.TextView time = Ui.tv(this, Push.formatTime(it.t), 12f, Ui.ACCENT, true);
                col.addView(time);
                String t = it.title == null ? "" : it.title.trim();
                if (!t.isEmpty() && !"HAMSTERd".equalsIgnoreCase(t) && !"HOMEd".equalsIgnoreCase(t)) {
                    android.widget.TextView tt = Ui.tv(this, t, 15f, Ui.TEXT, true);
                    android.widget.LinearLayout.LayoutParams tlp = new android.widget.LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    tlp.topMargin = Math.round(4 * d);
                    col.addView(tt, tlp);
                }
                String b = it.body == null ? "" : it.body;
                if (!b.trim().isEmpty() && !b.equals(t)) {
                    android.widget.TextView tb = Ui.tv(this, b, 15f, Ui.TEXT, false);
                    tb.setLineSpacing(Math.round(2 * d), 1f);
                    android.widget.LinearLayout.LayoutParams blp = new android.widget.LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    blp.topMargin = Math.round(3 * d);
                    col.addView(tb, blp);
                }
            }
            android.widget.ScrollView sv = new android.widget.ScrollView(this);
            sv.setVerticalScrollBarEnabled(false);
            sv.addView(col);
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Пришедшие уведомления (" + list.size() + ")")
                    .setView(sv)
                    .setPositiveButton("Прочитано", (dd, w) -> Push.clearUnseen(MainActivity.this))
                    .setOnDismissListener(dd -> {
                        unreadDialogShowing = false;
                        Push.clearUnseen(MainActivity.this);
                    })
                    .show();
        } catch (Throwable t) {
            unreadDialogShowing = false;
            android.util.Log.w("HOMEdPush", "unread list error", t);
        }
    }

    private static String strExtra(android.content.Intent it, String key) {
        try {
            Object v = it.getExtras() == null ? null : it.getExtras().get(key);
            if (v == null) return null;
            String s = String.valueOf(v);
            return s.isEmpty() ? null : s;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) if (v != null && !v.trim().isEmpty()) return v;
        return null;
    }

    public void showPushBanner(String title, String body) {
        showPushBanner(title, body, null);
    }

    /** Плашка-карточка вверху экрана с заголовком/текстом (и картинкой, если есть) и кнопкой «Прочитано». */
    public void showPushBanner(String title, String body, android.graphics.Bitmap bmp) {
        if (root == null) return;
        try {
            if (bannerView != null) root.removeView(bannerView);
            final float d = getResources().getDisplayMetrics().density;

            android.widget.LinearLayout card = new android.widget.LinearLayout(this);
            card.setOrientation(android.widget.LinearLayout.VERTICAL);
            card.setBackground(Ui.bgStroke(Ui.CARD2, Ui.ACCENT, 14f, 2, this));
            card.setElevation(12f * d);
            int pad = Math.round(14 * d);
            card.setPadding(pad, pad, pad, pad);

            android.widget.TextView hdr = Ui.tv(this, "HAMSTERd · " + Push.formatTime(System.currentTimeMillis()), 12f, Ui.ACCENT, true);
            card.addView(hdr);

            if (title != null && !title.trim().isEmpty() && !"HAMSTERd".equalsIgnoreCase(title.trim()) && !"HOMEd".equalsIgnoreCase(title.trim())) {
                android.widget.TextView tvTitle = new android.widget.TextView(this);
                tvTitle.setText(title);
                tvTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f);
                tvTitle.setTextColor(Ui.TEXT);
                tvTitle.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
                tvTitle.setIncludeFontPadding(false);
                android.widget.LinearLayout.LayoutParams tlp = new android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tlp.topMargin = Math.round(6 * d);
                tvTitle.setLayoutParams(tlp);
                card.addView(tvTitle);
            }

            if (bmp != null) {
                android.widget.ImageView iv = new android.widget.ImageView(this);
                iv.setImageBitmap(bmp);
                iv.setAdjustViewBounds(true);
                iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                android.widget.LinearLayout.LayoutParams ilp = new android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.topMargin = Math.round(8 * d);
                ilp.bottomMargin = Math.round(4 * d);
                iv.setLayoutParams(ilp);
                card.addView(iv);
            }

            android.widget.TextView tvBody = new android.widget.TextView(this);
            tvBody.setText(body);
            tvBody.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f);
            tvBody.setTextColor(Ui.TEXT);
            tvBody.setLineSpacing(Math.round(2 * d), 1f);
            tvBody.setIncludeFontPadding(false);

            final int maxH = Math.round(getResources().getDisplayMetrics().heightPixels * 0.42f);
            android.widget.ScrollView sv = new android.widget.ScrollView(this) {
                @Override protected void onMeasure(int wSpec, int hSpec) {
                    super.onMeasure(wSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
                }
            };
            sv.setVerticalScrollBarEnabled(false);
            sv.addView(tvBody, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            android.widget.LinearLayout.LayoutParams blp = new android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = Math.round(8 * d);
            sv.setLayoutParams(blp);
            card.addView(sv);

            android.widget.TextView btn = new android.widget.TextView(this);
            btn.setText("Прочитано");
            btn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f);
            btn.setTextColor(0xFF0F1216);
            btn.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            btn.setGravity(android.view.Gravity.CENTER);
            btn.setBackground(Ui.bg(Ui.ACCENT, 10f, this));
            int bpad = Math.round(11 * d);
            btn.setPadding(bpad, bpad, bpad, bpad);
            android.widget.LinearLayout.LayoutParams btnLp = new android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            btnLp.topMargin = Math.round(12 * d);
            btn.setLayoutParams(btnLp);
            btn.setClickable(true);
            btn.setOnClickListener(v -> hidePushBanner());
            card.addView(btn);

            FrameLayout wrap = new FrameLayout(this);
            wrap.setPadding(Math.round(10 * d), Math.round(10 * d), Math.round(10 * d), 0);
            wrap.addView(card, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            bannerView = wrap;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = android.view.Gravity.CENTER;
            root.addView(bannerView, lp);
            bannerView.requestLayout();
        } catch (Throwable t) {
            android.util.Log.w("HOMEdPush", "banner error", t);
        }
    }

    private void hidePushBanner() {
        try {
            if (bannerView != null && root != null) root.removeView(bannerView);
        } catch (Throwable ignored) { }
        bannerView = null;
    }

    /** После смены экрана вернуть плашку поверх (root.removeAllViews убирает её из дерева). */
    private void reattachBanner() {
        try {
            if (bannerView == null || root == null) return;
            if (bannerView.getParent() != null) return;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = android.view.Gravity.CENTER;
            root.addView(bannerView, lp);
        } catch (Throwable ignored) { }
    }

    /** Диагностика: показать текст прошлого краша (файл остаётся, помечается как показанный). */
    private void showLastCrashIfAny() {
        try {
            String crash = HomedApp.takePendingCrash(this);
            if (crash == null) return;
            String shortText = crash.length() > 800 ? crash.substring(0, 800) + "\n…" : crash;
            android.widget.TextView tv = new android.widget.TextView(this);
            tv.setText(shortText);
            tv.setTypeface(android.graphics.Typeface.MONOSPACE);
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f);
            tv.setTextIsSelectable(true);
            int pad = (int) (12 * getResources().getDisplayMetrics().density);
            tv.setPadding(pad, pad, pad, pad);
            android.widget.ScrollView sv = new android.widget.ScrollView(this);
            sv.addView(tv);
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Отчёт о прошлом сбое")
                    .setView(sv)
                    .setPositiveButton("OK", null)
                    .show();
        } catch (Throwable ignored) { }
    }

    /** Android 13+: один раз при первом запуске объясняем и просим разрешение на уведомления. */
    private void askPushPermissionOnce() {
        try {
            if (android.os.Build.VERSION.SDK_INT < 33) return;
            if (Push.canPost(this) || settings.pushAsked()) return;
            settings.setPushAsked();
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Уведомления HOMEd")
                    .setMessage("Чтобы получать push-уведомления от умного дома (события и автоматизации HOMEd), разрешите приложению показывать уведомления.")
                    .setPositiveButton("Разрешить", (d, w) -> {
                        try { requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, Push.REQ_POST_NOTIFICATIONS); }
                        catch (Throwable ignored) { }
                    })
                    .setNegativeButton("Позже", null)
                    .show();
        } catch (Throwable ignored) { }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == Push.REQ_POST_NOTIFICATIONS) {
            if (ShadePanel.isEnabled(this)) ShadePanel.refresh(this);
            if (mainView != null) mainView.refresh(true);
        }
    }

    @Override
    public void onBackPressed() {
        if (mainView != null && mainView.handleBack()) return;
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (client != null) { client.stop(); client = null; }
        if (ui != null) ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void showConnect(String error) {
        if (client != null) { client.stop(); client = null; }
        mainView = null;
        connectView = new ConnectView(this, settings, new ConnectView.Callback() {
            @Override public void onConnect(String host, int port, boolean tls, String user, String password, String path, String code) {
                settings.setTwoFaCode(code);
                startConnectFromForm(host, port, tls, user, password, path);
            }
            @Override public void onCancel() { cancelConnectFromForm(); }
        });
        root.removeAllViews();
        root.addView(connectView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        reattachBanner();
        if (error != null) connectView.setError(error);
    }

    /** Клиент со своим слушателем: события от уже остановленного старого клиента игнорируются. */
    private HomedClient makeClient() {
        final HomedClient[] h = new HomedClient[1];
        h[0] = new HomedClient(settings, new HomedClient.Listener() {
            @Override public void onConnectionState(int state, String info) {
                MainActivity.this.onClientConnectedState(h[0], state, info);
            }
            @Override public void onModelUpdate() {
                MainActivity.this.onClientModelUpdate(h[0]);
            }
            @Override public void onServerEvent(String topic, org.json.JSONObject msg) {
                MainActivity.this.onClientServerEvent(h[0], topic, msg);
            }
        });
        return h[0];
    }

    /** Подключение с экрана формы: экран остаётся видимым (кнопка «Отмена»), пока не подключимся. */
    private void startConnectFromForm(String host, int port, boolean tls, String user, String password, String path) {
        settings.saveServer(host, port, tls, user, password, path);
        if (user.isEmpty() || password.isEmpty()) settings.saveCookie("");
        if (client != null) { client.stop(); client = null; }
        client = makeClient();
        connectingFromForm = true;
        if (connectView != null) connectView.setConnecting(true, "Подключение…");
        client.start();
    }

    private void cancelConnectFromForm() {
        connectingFromForm = false;
        if (client != null) { client.stop(); client = null; }
        if (connectView != null) connectView.setConnecting(false, null);
    }

    private void promoteToMain() {
        connectingFromForm = false;
        connectView = null;
        mainView = new MainView(this, client, settings, this);
        mainView.setConnectionState(HomedClient.ST_CONNECTED, null);
        root.removeAllViews();
        root.addView(mainView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        reattachBanner();
        mainView.refresh(false);
    }

    private void startClient() {
        if (client != null) client.stop();
        client = makeClient();
        connectView = null;
        mainView = new MainView(this, client, settings, this);
        mainView.setConnectionState(HomedClient.ST_CONNECTING, null);
        root.removeAllViews();
        root.addView(mainView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        reattachBanner();
        client.start();
    }

    // ---------- события клиента: источник проверяем уже внутри ui.post ----------

    private void onClientConnectedState(final HomedClient src, final int state, final String info) {
        ui.post(() -> {
            if (client != src) return;
            handleConnectionState(state, info);
        });
    }

    private void onClientModelUpdate(final HomedClient src) {
        ui.post(() -> {
            if (client != src) return;
            scheduleRefresh();
            if (pendingOpenQs && mainView != null && client.state() == HomedClient.ST_CONNECTED) {
                pendingOpenQs = false;
                mainView.openQsSection();
            }
        });
    }

    private void onClientServerEvent(final HomedClient src, final String topic, final org.json.JSONObject msg) {
        ui.post(() -> {
            if (client != src || mainView == null) return;
            mainView.showServerEvent(msg);
        });
    }

    private void handleConnectionState(int state, String info) {
        {
            if (connectingFromForm) {
                if (state == HomedClient.ST_CONNECTED) { promoteToMain(); return; }
                if (state == HomedClient.ST_AUTH_FAILED) {
                    connectingFromForm = false;
                    if (client != null) { client.stop(); client = null; }
                    if (connectView != null) {
                        connectView.setConnecting(false, null);
                        connectView.setError(info);
                    }
                    return;
                }
                if (state == HomedClient.ST_CONNECTING && connectView != null) {
                    connectView.setStatus(info == null || info.isEmpty() ? "Подключение…" : info);
                }
                return;
            }
            if (state == HomedClient.ST_AUTH_FAILED) {
                showConnect(info);
                return;
            }
            if (mainView != null) {
                mainView.setConnectionState(state, info);
                mainView.refresh(false);
            }
        }
    }

    @Override
    public void onConnectionState(int state, String info) {
        handleConnectionState(state, info);
    }

    @Override
    public void onServerEvent(String topic, org.json.JSONObject msg) {
        if (mainView != null) mainView.showServerEvent(msg);
    }

    @Override
    public void onModelUpdate() {
        scheduleRefresh();
    }

    private void scheduleRefresh() {
        if (mainView == null) return;
        long now = System.currentTimeMillis();
        if (now - lastRefresh >= 300) {
            lastRefresh = now;
            mainView.refreshModel();
        } else if (!refreshScheduled) {
            refreshScheduled = true;
            ui.postDelayed(doRefresh, Math.max(30, 300 - (now - lastRefresh)));
        }
    }

    // ---------- MainView.Callback ----------

    @Override
    public void onEditSettings() {
        showConnect(null);
    }

    @Override
    public void onReconnect() {
        startClient();
    }
}
