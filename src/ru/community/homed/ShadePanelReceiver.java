package ru.community.homed;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Приёмник тапов по ячейкам плашки-уведомления: переключает сущность HOMEd. */
public class ShadePanelReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!ShadePanel.ACTION_TOGGLE.equals(intent.getAction())) return;
        int slot = intent.getIntExtra(ShadePanel.EXTRA_SLOT, 0);
        if (slot < 1 || slot > QsTiles.PANEL_SLOTS) return;
        QsTiles.togglePanelSlot(context, slot);
        ShadePanel.refresh(context);
    }
}
