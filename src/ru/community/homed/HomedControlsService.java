package ru.community.homed;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.controls.Control;
import android.service.controls.ControlsProviderService;
import android.service.controls.DeviceTypes;
import android.service.controls.actions.ControlAction;
import android.service.controls.templates.ControlButton;
import android.service.controls.templates.ToggleTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.function.Consumer;

/**
 * Стандартный Android-пульт устройств (Device Controls, Android 11+).
 * Те же 8 ячеек, что и «Плашка в шторке» (QsTiles.PANEL_BASE + слот), отдаются системе
 * как ControlsProviderService: панель «Управление устройствами» (Device controls) в
 * системной шторке/центре управления, работает на всех Android 11+ (Pixel, Samsung,
 * OnePlus, Xiaomi HyperOS и др., если в настройках системы включён «Управление устройствами»).
 */
public class HomedControlsService extends ControlsProviderService implements QsTiles.Watcher {
    private static final String TAG = "HOMEdControls";
    private static final String PREFIX = "panel:";

    /**
     * Простой Flow.Publisher с «повтором»: SystemUI подписывается уже после возврата
     * createPublisherFor*(), поэтому стартовые контролы отдаём в subscribe(), а дальше
     * шлём обновления подписчикам. (SubmissionPublisher так не умеет — теряет элементы
     * без подписчиков.)
     */
    private static final class ReplayPublisher implements Flow.Publisher<Control> {
        private final Object lock = new Object();
        private final List<Control> initial = new ArrayList<>();
        private final List<Flow.Subscriber<? super Control>> subscribers = new ArrayList<>();
        private boolean completed = false;
        final List<String> ids;   // null = все привязанные ячейки

        ReplayPublisher(List<String> ids) { this.ids = ids; }

        void add(Control c) { synchronized (lock) { initial.add(c); } }

        void complete() { synchronized (lock) { completed = true; } }

        void publish(Control c) {
            List<Flow.Subscriber<? super Control>> copy;
            synchronized (lock) {
                if (subscribers.isEmpty()) return;
                copy = new ArrayList<>(subscribers);
            }
            for (Flow.Subscriber<? super Control> s : copy) {
                try { s.onNext(c); } catch (Throwable ignored) { }
            }
        }

        boolean hasSubscribers() {
            synchronized (lock) { return !subscribers.isEmpty(); }
        }

        @Override
        public void subscribe(final Flow.Subscriber<? super Control> s) {
            List<Control> init;
            boolean done;
            synchronized (lock) {
                init = new ArrayList<>(initial);
                done = completed;
                if (!done) subscribers.add(s);
            }
            try {
                s.onSubscribe(new Flow.Subscription() {
                    @Override public void request(long n) { }
                    @Override public void cancel() {
                        synchronized (lock) { subscribers.remove(s); }
                    }
                });
                for (Control c : init) s.onNext(c);
                if (done) s.onComplete();
            } catch (Throwable t) {
                android.util.Log.e(TAG, "subscribe err", t);
            }
        }
    }

    private final List<ReplayPublisher> publishers = new CopyOnWriteArrayList<>();

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            QsTiles.addWatcher(this);
            QsTiles.refresh(this);
            android.util.Log.d(TAG, "onCreate boundSlots=" + boundSlots(this));
        } catch (Throwable t) {
            android.util.Log.e(TAG, "onCreate err", t);
        }
    }

    @Override
    public void onDestroy() {
        QsTiles.removeWatcher(this);
        publishers.clear();
        super.onDestroy();
    }

    // ---------- построение Control ----------

    private static String controlId(int slot) { return PREFIX + slot; }

    private static int slotOfId(String id) {
        if (id == null || !id.startsWith(PREFIX)) return -1;
        try { return Integer.parseInt(id.substring(PREFIX.length())); } catch (Exception e) { return -1; }
    }

    private static int deviceType(String icon) {
        if (icon == null) return DeviceTypes.TYPE_SWITCH;
        switch (icon) {
            case "light": return DeviceTypes.TYPE_LIGHT;
            case "power": return DeviceTypes.TYPE_OUTLET;
            case "heat": return DeviceTypes.TYPE_HEATER;
            case "tv": return DeviceTypes.TYPE_TV;
            case "camera": return DeviceTypes.TYPE_CAMERA;
            case "lock": return DeviceTypes.TYPE_LOCK;
            case "water": return DeviceTypes.TYPE_WATER_HEATER;
            default: return DeviceTypes.TYPE_SWITCH;
        }
    }

    private static PendingIntent openAppPi(Context ctx, int slot) {
        Intent it = new Intent(ctx, MainActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        it.putExtra(MainActivity.EXTRA_OPEN_QS, true);
        return PendingIntent.getActivity(ctx, 3000 + slot, it,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static String titleFor(Context ctx, int slot) {
        String t = QsTiles.titleOfCh(ctx, QsTiles.PANEL_BASE + slot);
        return t == null || t.isEmpty() ? "HAMSTERd" : t;
    }

    private static Control statelessControl(Context ctx, int slot) {
        String icon = QsTiles.iconOfCh(ctx, QsTiles.PANEL_BASE + slot);
        return new Control.StatelessBuilder(controlId(slot), openAppPi(ctx, slot))
                .setTitle(titleFor(ctx, slot))
                .setSubtitle("HAMSTERd")
                .setDeviceType(deviceType(icon))
                .setCustomIcon(Icon.createWithBitmap(ShadePanel.iconBitmapFor(ctx, icon, true)))
                .build();
    }

    private static Control statefulControl(Context ctx, int slot) {
        int ch = QsTiles.PANEL_BASE + slot;
        String icon = QsTiles.iconOfCh(ctx, ch);
        boolean on = QsTiles.onOfCh(ctx, ch);
        boolean busy = QsTiles.isBusy(ch);
        String id = controlId(slot);
        return new Control.StatefulBuilder(id, openAppPi(ctx, slot))
                .setTitle(titleFor(ctx, slot))
                .setSubtitle(busy ? "…" : (on ? "Вкл" : "Выкл"))
                .setStatusText(busy ? "…" : (on ? "Вкл" : "Выкл"))
                .setDeviceType(deviceType(icon))
                .setStatus(Control.STATUS_OK)
                .setCustomIcon(Icon.createWithBitmap(ShadePanel.iconBitmapFor(ctx, icon, on)))
                .setControlTemplate(new ToggleTemplate(id, new ControlButton(on, on ? "Выключить" : "Включить")))
                .build();
    }

    private static List<Integer> boundSlots(Context ctx) {
        List<Integer> out = new ArrayList<>();
        for (int slot = 1; slot <= QsTiles.PANEL_SLOTS; slot++) {
            if (QsTiles.hasBindingCh(ctx, QsTiles.PANEL_BASE + slot)) out.add(slot);
        }
        return out;
    }

    // ---------- Flow.Publisher для системы ----------

    @Override
    public Flow.Publisher<Control> createPublisherForAllAvailable() {
        ReplayPublisher p = new ReplayPublisher(null);
        try {
            List<Integer> slots = boundSlots(this);
            android.util.Log.d(TAG, "createPublisherForAllAvailable slots=" + slots);
            for (int slot : slots) {
                try {
                    p.add(statelessControl(this, slot));
                } catch (Throwable t) {
                    android.util.Log.e(TAG, "stateless control slot " + slot + " err", t);
                }
            }
        } catch (Throwable t) {
            android.util.Log.e(TAG, "createPublisherForAllAvailable err", t);
        }
        p.complete();
        try { QsTiles.refresh(this); } catch (Throwable ignored) { }
        return p;
    }

    @Override
    public Flow.Publisher<Control> createPublisherFor(List<String> controlIds) {
        List<String> ids = controlIds == null ? Collections.<String>emptyList() : new ArrayList<>(controlIds);
        android.util.Log.d(TAG, "createPublisherFor ids=" + ids);
        ReplayPublisher p = new ReplayPublisher(ids);
        try {
            for (String id : ids) {
                int slot = slotOfId(id);
                if (slot < 1 || slot > QsTiles.PANEL_SLOTS) continue;
                if (!QsTiles.hasBindingCh(this, QsTiles.PANEL_BASE + slot)) continue;
                try {
                    p.add(statefulControl(this, slot));
                } catch (Throwable t) {
                    android.util.Log.e(TAG, "stateful control slot " + slot + " err", t);
                }
            }
        } catch (Throwable t) {
            android.util.Log.e(TAG, "createPublisherFor err", t);
        }
        publishers.add(p);
        try { QsTiles.refresh(this); } catch (Throwable ignored) { }
        return p;
    }

    @Override
    public void onQsTileUpdated() {
        for (ReplayPublisher p : publishers) {
            try {
                if (!p.hasSubscribers()) continue;
                if (p.ids == null) {
                    for (int slot : boundSlots(this)) p.publish(statefulControl(this, slot));
                } else {
                    for (String id : new ArrayList<>(p.ids)) {
                        int slot = slotOfId(id);
                        if (slot < 1 || slot > QsTiles.PANEL_SLOTS) continue;
                        if (!QsTiles.hasBindingCh(this, QsTiles.PANEL_BASE + slot)) continue;
                        p.publish(statefulControl(this, slot));
                    }
                }
            } catch (Throwable t) {
                android.util.Log.e(TAG, "onQsTileUpdated err", t);
            }
        }
    }

    @Override
    public void performControlAction(String controlId, ControlAction action, Consumer<Integer> consumer) {
        android.util.Log.d(TAG, "performControlAction id=" + controlId + " action=" + action);
        try {
            int slot = slotOfId(controlId);
            if (slot < 1 || slot > QsTiles.PANEL_SLOTS
                    || !QsTiles.hasBindingCh(this, QsTiles.PANEL_BASE + slot)) {
                consumer.accept(ControlAction.RESPONSE_FAIL);
                return;
            }
            QsTiles.togglePanelSlot(this, slot);
            consumer.accept(ControlAction.RESPONSE_OK);
            onQsTileUpdated();
        } catch (Throwable t) {
            android.util.Log.e(TAG, "performControlAction err", t);
            consumer.accept(ControlAction.RESPONSE_FAIL);
        }
    }

    /**
     * Предложить системе добавить ячейку в пульт устройств (Android 14+, системный запрос
     * «Добавить HAMSTERd?»). На Android 11–13 пользователь выбирает HAMSTERd в самом пульте.
     */
    public static void suggestControl(Context ctx, int slot) {
        if (Build.VERSION.SDK_INT < 34) return;
        try {
            Control c = statelessControl(ctx.getApplicationContext(), slot);
            ControlsProviderService.requestAddControl(ctx.getApplicationContext(),
                    new ComponentName(ctx.getApplicationContext(), HomedControlsService.class), c);
        } catch (Throwable t) {
            android.util.Log.d("HOMEd", "requestAddControl: " + t);
        }
    }
}
