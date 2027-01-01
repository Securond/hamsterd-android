package ru.community.homed;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Плитка HAMSTERd в системной шторке (Quick Settings).
 * Наследники задают слот 1..4; какой переключатель привязан к слоту,
 * пользователь выбирает в приложении (Настройки → «Плитки в шторке»).
 */
public abstract class HomedTileService extends TileService implements QsTiles.Watcher {
    protected abstract int slot();

    @Override
    public void onCreate() {
        super.onCreate();
        QsTiles.addWatcher(this);
    }

    @Override
    public void onDestroy() {
        QsTiles.removeWatcher(this);
        super.onDestroy();
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile();
        QsTiles.refresh(this);
    }

    @Override
    public void onTileAdded() {
        super.onTileAdded();
        updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        final int slot = slot();
        if (!QsTiles.hasBinding(this, slot)) {
            openApp();
            return;
        }
        QsTiles.toggleSlot(this, slot);
        updateTile();
    }

    @Override
    public void onQsTileUpdated() {
        updateTile();
    }

    private void updateTile() {
        Tile t = getQsTile();
        if (t == null) return;
        final int slot = slot();
        if (!QsTiles.hasBinding(this, slot)) {
            t.setState(Tile.STATE_INACTIVE);
            setLabel(t, "HAMSTERd");
            setSubtitle(t, "не выбран");
            setIcon(t, "default");
            t.updateTile();
            return;
        }
        String title = QsTiles.titleOf(this, slot);
        if (title == null || title.isEmpty()) title = "HAMSTERd";
        boolean on = QsTiles.onOf(this, slot);
        boolean busy = QsTiles.isBusy(slot);
        t.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        setLabel(t, title);
        setSubtitle(t, busy ? "переключение…" : (on ? "Вкл" : "Выкл"));
        setIcon(t, QsTiles.iconOfCh(this, slot));
        t.updateTile();
    }

    private void setIcon(Tile t, String key) {
        try {
            t.setIcon(android.graphics.drawable.Icon.createWithResource(this, ShadePanel.iconRes(key)));
        } catch (Throwable ignored) { }
    }

    private static void setLabel(Tile t, String label) {
        if (Build.VERSION.SDK_INT >= 29) {
            try { t.setLabel(label); } catch (Throwable ignored) { }
        }
    }

    private static void setSubtitle(Tile t, String sub) {
        if (Build.VERSION.SDK_INT >= 29) {
            try { t.setSubtitle(sub); } catch (Throwable ignored) { }
        }
    }

    private void openApp() {
        try {
            Intent it = new Intent(this, MainActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            it.putExtra(MainActivity.EXTRA_OPEN_QS, true);
            if (Build.VERSION.SDK_INT >= 34) {
                PendingIntent pi = PendingIntent.getActivity(this, 0, it,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                startActivityAndCollapse(pi);
            } else {
                startActivityAndCollapse(it);
            }
        } catch (Throwable ignored) { }
    }
}
