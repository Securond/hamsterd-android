package ru.community.homed;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Переключатели HOMEd в системной шторке Android:
 *  - плитки Quick Settings (слоты 1..SLOTS, канал = 1..4);
 *  - плашка-уведомление с несколькими ячейками (слоты 1..PANEL_SLOTS, канал = 100+слот).
 *
 * Хранит привязки (какой переключатель + иконка), последнее известное состояние и при
 * необходимости поднимает короткоживущее соединение с HOMEd (мост), если приложение не
 * запущено. Пользователь сам выбирает переключатель для каждого слота в настройках.
 */
public final class QsTiles {
    public static final int SLOTS = 4;
    public static final int PANEL_SLOTS = 8;
    public static final int PANEL_BASE = 100;
    private static final String PREFS = "qs_tiles";

    public interface Watcher { void onQsTileUpdated(); }

    private static final List<Watcher> watchers = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Context appCtx;

    private static HomedClient bridge;
    private static Runnable bridgeStop;
    private static long lastBridgeAt = 0;
    private static final Set<Integer> pendingToggle = new HashSet<>();

    private QsTiles() { }

    // ---------- привязки слотов (канал: 1..4 — плитки шторки, 100+1..6 — ячейки плашки) ----------

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String pfx(int ch) {
        return ch >= PANEL_BASE ? "panel" + (ch - PANEL_BASE) : "slot" + ch;
    }

    public static String keyOfCh(Context c, int ch) { return prefs(c).getString(pfx(ch) + "_key", ""); }
    public static String titleOfCh(Context c, int ch) { return prefs(c).getString(pfx(ch) + "_title", ""); }
    public static boolean onOfCh(Context c, int ch) { return prefs(c).getBoolean(pfx(ch) + "_on", false); }
    public static String iconOfCh(Context c, int ch) { return prefs(c).getString(pfx(ch) + "_icon", "default"); }
    public static boolean hasBindingCh(Context c, int ch) {
        String k = keyOfCh(c, ch);
        return k != null && !k.isEmpty();
    }

    public static void bindCh(Context c, int ch, String key, String title, boolean on, String icon) {
        SharedPreferences.Editor e = prefs(c).edit()
                .putString(pfx(ch) + "_key", key == null ? "" : key)
                .putString(pfx(ch) + "_title", title == null ? "" : title)
                .putBoolean(pfx(ch) + "_on", on)
                .putLong(pfx(ch) + "_ts", System.currentTimeMillis());
        if (icon != null) e.putString(pfx(ch) + "_icon", icon);
        e.apply();
        notifyWatchers();
    }

    public static void saveStateCh(Context c, int ch, boolean on) {
        prefs(c).edit()
                .putBoolean(pfx(ch) + "_on", on)
                .putLong(pfx(ch) + "_ts", System.currentTimeMillis())
                .apply();
    }

    public static void saveTitleCh(Context c, int ch, String title) {
        prefs(c).edit().putString(pfx(ch) + "_title", title == null ? "" : title).apply();
    }

    public static void unbindCh(Context c, int ch) {
        prefs(c).edit()
                .remove(pfx(ch) + "_key")
                .remove(pfx(ch) + "_title")
                .remove(pfx(ch) + "_on")
                .remove(pfx(ch) + "_ts")
                .apply();
        pendingToggle.remove(ch);
        notifyWatchers();
    }

    public static int slotOfKey(Context c, String key) {
        if (key == null || key.isEmpty()) return -1;
        for (int i = 1; i <= SLOTS; i++) if (key.equals(keyOfCh(c, i))) return i;
        return -1;
    }

    public static int slotOfKeyCh(Context c, String key, int fromCh, int count) {
        if (key == null || key.isEmpty()) return -1;
        for (int i = 1; i <= count; i++) {
            if (key.equals(keyOfCh(c, fromCh + i))) return fromCh + i;
        }
        return -1;
    }

    public static int firstFreePanelSlot(Context c) {
        for (int i = 1; i <= PANEL_SLOTS; i++) if (!hasBindingCh(c, PANEL_BASE + i)) return i;
        return -1;
    }

    public static boolean isBusy(int ch) {
        return pendingToggle.contains(ch);
    }

    // ---------- удобные обёртки для плиток шторки (канал = слот) ----------

    public static String keyOf(Context c, int slot) { return keyOfCh(c, slot); }
    public static String titleOf(Context c, int slot) { return titleOfCh(c, slot); }
    public static boolean onOf(Context c, int slot) { return onOfCh(c, slot); }
    public static boolean hasBinding(Context c, int slot) { return hasBindingCh(c, slot); }
    public static void bind(Context c, int slot, String key, String title, boolean on) {
        bindCh(c, slot, key, title, on, null);
    }
    public static void unbind(Context c, int slot) { unbindCh(c, slot); }

    // ---------- наблюдатели (активные плитки/плашка) ----------

    public static void addWatcher(Watcher w) {
        if (w != null && !watchers.contains(w)) watchers.add(w);
    }
    public static void removeWatcher(Watcher w) {
        watchers.remove(w);
    }
    public static void notifyChanged() { notifyWatchers(); }
    private static void notifyWatchers() {
        MAIN.post(() -> {
            for (Watcher w : new ArrayList<>(watchers)) {
                try { w.onQsTileUpdated(); } catch (Throwable ignored) { }
            }
        });
    }

    // ---------- клиент/мост к HOMEd ----------

    /** Живой клиент приложения (если приложение открыто) — без нового подключения. */
    private static HomedClient liveClient() {
        HomedClient c = HomedClient.active;
        if (c != null && c.state() == HomedClient.ST_CONNECTED) return c;
        return null;
    }

    private static void scheduleBridgeStop(long delayMs) {
        if (bridgeStop != null) MAIN.removeCallbacks(bridgeStop);
        bridgeStop = () -> stopBridge();
        MAIN.postDelayed(bridgeStop, delayMs);
    }

    private static void stopBridge() {
        bridgeStop = null;
        HomedClient b = bridge;
        bridge = null;
        pendingToggle.clear();
        if (b != null) {
            try { b.stop(); } catch (Throwable ignored) { }
        }
        notifyWatchers();
    }

    private static void ensureBridge(Context ctx) {
        if (ctx == null) return;
        appCtx = ctx.getApplicationContext();
        if (bridge == null) {
            Settings s = new Settings(appCtx);
            if (s.host() == null || s.host().isEmpty()) return;
            HomedClient b = new HomedClient(s, new HomedClient.Listener() {
                @Override public void onConnectionState(int state, String info) {
                    MAIN.post(() -> {
                        if (state == HomedClient.ST_AUTH_FAILED) {
                            pendingToggle.clear();
                            stopBridge();
                        }
                    });
                }
                @Override public void onModelUpdate() {
                    MAIN.post(QsTiles::onBridgeModel);
                }
                @Override public void onServerEvent(String topic, JSONObject msg) { }
            });
            b.quietPush = true;
            bridge = b;
        }
        if (bridge.state() == HomedClient.ST_DISCONNECTED) {
            lastBridgeAt = System.currentTimeMillis();
            bridge.start();
        }
        scheduleBridgeStop(10000);
    }

    private static void onBridgeModel() {
        HomedClient c = bridge;
        if (c == null || appCtx == null) return;
        applyStateFromClient(appCtx, c);
        List<Integer> pend = new ArrayList<>(pendingToggle);
        for (int ch : pend) {
            if (tryToggleOn(appCtx, c, ch)) pendingToggle.remove(ch);
        }
        if (pendingToggle.isEmpty()) scheduleBridgeStop(1500);
        else scheduleBridgeStop(9000);
        notifyWatchers();
    }

    /** Обновить последние известные состояния всех привязанных слотов (плитки + плашка). */
    private static void applyStateFromClient(Context app, HomedClient c) {
        if (app == null || c == null) return;
        boolean changed = false;
        List<Integer> channels = new ArrayList<>();
        for (int i = 1; i <= SLOTS; i++) channels.add(i);
        for (int i = 1; i <= PANEL_SLOTS; i++) channels.add(PANEL_BASE + i);
        for (int ch : channels) {
            String key = keyOfCh(app, ch);
            if (key == null || key.isEmpty()) continue;
            Tile.Card card = Tile.resolve(c.model, key);
            if (card == null || card.ep == null || !card.valid() || !Tile.isToggle(card)) continue;
            if (card.ep.value(card.property) == null) continue;   // состояние ещё не пришло
            boolean on = Tile.isOn(card);
            String title = Tile.title(card, c.model);
            if (title != null && !title.isEmpty() && !title.equals(titleOfCh(app, ch))) {
                saveTitleCh(app, ch, title);
                changed = true;
            }
            if (on != onOfCh(app, ch)) {
                saveStateCh(app, ch, on);
                changed = true;
            }
        }
        if (changed) notifyWatchers();
    }

    /** Переключить сущность канала через модель клиента. true — команда отправлена. */
    private static boolean tryToggleOn(Context app, HomedClient c, int ch) {
        if (app == null || c == null) return false;
        String key = keyOfCh(app, ch);
        if (key == null || key.isEmpty()) return false;
        Tile.Card card = Tile.resolve(c.model, key);
        if (card == null || card.ep == null || !card.valid() || !Tile.isToggle(card)) return false;
        if (card.ep.value(card.property) == null) return false;
        boolean cur = Tile.isOn(card);
        Tile.sendToggle(c, card);
        saveStateCh(app, ch, !cur);
        notifyWatchers();
        return true;
    }

    /** Тап по плитке шторки: переключить её сущность (канал = слот плитки). */
    public static void toggleSlot(Context ctx, int slot) {
        toggleChannel(ctx, slot);
    }

    /** Тап по ячейке плашки: переключить её сущность (канал = PANEL_BASE + слот). */
    public static void togglePanelSlot(Context ctx, int slot) {
        toggleChannel(ctx, PANEL_BASE + slot);
    }

    private static void toggleChannel(Context ctx, int ch) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        appCtx = app;
        if (!hasBindingCh(app, ch)) return;
        pendingToggle.add(ch);
        notifyWatchers();
        HomedClient live = liveClient();
        if (live != null && tryToggleOn(app, live, ch)) {
            pendingToggle.remove(ch);
            notifyWatchers();
            return;
        }
        if (live != null) {
            // приложение открыто, но модель ещё не догрузилась — подождём немного
            pollLive(live, ch, 15);
            return;
        }
        ensureBridge(app);
    }

    private static void pollLive(final HomedClient live, final int ch, final int left) {
        MAIN.postDelayed(() -> {
            if (!pendingToggle.contains(ch)) return;
            Context app = appCtx;
            if (app != null && tryToggleOn(app, live, ch)) {
                pendingToggle.remove(ch);
                notifyWatchers();
                return;
            }
            if (left <= 0) {
                pendingToggle.remove(ch);
                notifyWatchers();
                return;
            }
            pollLive(live, ch, left - 1);
        }, 200);
    }

    /** Обновить состояние плиток/плашки (вызывается при открытии шторки/старте прослушивания). */
    public static void refresh(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        appCtx = app;
        HomedClient live = liveClient();
        if (live != null) {
            applyStateFromClient(app, live);
            return;
        }
        if (bridge != null && bridge.state() == HomedClient.ST_CONNECTED) {
            applyStateFromClient(app, bridge);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBridgeAt < 4000) return;
        lastBridgeAt = now;
        ensureBridge(app);
    }
}
