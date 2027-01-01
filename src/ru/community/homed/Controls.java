package ru.community.homed;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Строка свойства устройства: заголовок + значение + элемент управления.
 * Универсально строится по expose/options (как в штатном веб-интерфейсе HOMEd).
 */
public class Controls {
    /** Пока пользователь двигает ползунок, не перестраиваем вкладку (см. MainView). */
    public static volatile long interactingUntil = 0;

    public static View row(Context ctx, HomedClient client, Model.Device dev, String epId,
                           String expose, String property, String titleOverride) {
        return row(ctx, client, dev, epId, expose, property, titleOverride, 15f);
    }

    public static View row(Context ctx, HomedClient client, Model.Device dev, String epId,
                           String expose, String property, String titleOverride, float titleSp) {
        Model.DeviceEndpoint ep = dev.find(epId);
        if (ep == null) return null;
        Model.Service svc = client.model.serviceOf(dev);
        boolean enabled = svc != null && svc.online && dev.active;

        JSONObject option = Model.optionFor(ep, property);
        if (expose == null) expose = Model.exposeFor(ep, property);
        String metaName = Model.metaName(property);
        Object value = ep.value(property);
        String title = titleOverride != null && !titleOverride.isEmpty()
                ? titleOverride : resolveTitle(client.model, dev, ep, epId, expose, property, option);

        String kind;
        switch (metaName) {
            case "status": kind = "status"; break;
            case "level": kind = "level"; break;
            case "position": kind = "position"; break;
            case "colorTemperature": kind = "ct"; break;
            case "color": kind = "color"; break;
            case "cover": kind = "cover"; break;
            default: {
                String otype = option != null ? option.optString("type", "") : "";
                switch (otype) {
                    case "toggle": kind = "toggle"; break;
                    case "number": kind = "number"; break;
                    case "select": kind = "select"; break;
                    case "button": kind = "button"; break;
                    case "binary": kind = "binary"; break;
                    case "sensor": kind = "sensor"; break;
                    default: kind = "value"; break;
                }
            }
        }

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(ctx, 12);
        box.setPadding(pad, Ui.dp(ctx, 10), pad, Ui.dp(ctx, 10));

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(top, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView titleView = Ui.tv(ctx, title, titleSp, Ui.TEXT, false);
        titleView.setMaxLines(2);
        top.addView(titleView, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView valueView = Ui.tv(ctx, "", 15, Ui.TEXT, true);
        valueView.setGravity(Gravity.END);

        switch (kind) {
            case "status": {
                Switch sw = new Switch(ctx);
                sw.setChecked(boolOf(value));
                sw.setEnabled(enabled);
                sw.setOnCheckedChangeListener((b, checked) -> send(client, dev, epId, property, checked ? "on" : "off"));
                top.addView(sw);
                break;
            }
            case "toggle": {
                Switch sw = new Switch(ctx);
                sw.setChecked(boolOf(value));
                sw.setEnabled(enabled);
                sw.setOnCheckedChangeListener((b, checked) -> send(client, dev, epId, property, checked));
                top.addView(sw);
                break;
            }
            case "binary": {
                boolean b = boolOf(value);
                valueView.setText(value == null ? "—" : (b ? "да" : "нет"));
                valueView.setTextColor(value == null ? Ui.MUTED : (b ? Ui.ACCENT : Ui.MUTED));
                top.addView(valueView);
                break;
            }
            case "sensor":
            case "value": {
                valueView.setText(Ui.formatValue(value, option, false));
                if (value == null) valueView.setTextColor(Ui.MUTED);
                top.addView(valueView);
                break;
            }
            case "color": {
                valueView.setText(Ui.formatValue(value, option, false));
                top.addView(valueView);
                break;
            }
            case "cover": {
                top.addView(valueView);
                box.addView(coverButtons(ctx, client, dev, epId, property, enabled));
                break;
            }
            case "button": {
                valueView.setText(value == null ? "" : Ui.formatValue(value, option, false));
                top.addView(valueView);
                box.addView(buttonView(ctx, "Выполнить", enabled, () -> send(client, dev, epId, property, true)));
                break;
            }
            case "select": {
                top.addView(valueView);
                List<String> items = enumItems(option);
                String cur = value == null ? "" : String.valueOf(value);
                TextView btn = buttonView(ctx, cur.isEmpty() ? "выбрать ▾" : cur + " ▾", enabled, null);
                if (enabled && !items.isEmpty()) {
                    btn.setOnClickListener(v -> {
                        String[] arr = items.toArray(new String[0]);
                        new AlertDialog.Builder(ctx)
                                .setTitle(title)
                                .setItems(arr, (d, which) -> send(client, dev, epId, property, arr[which]))
                                .show();
                    });
                }
                LinearLayout.LayoutParams bp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                bp.topMargin = Ui.dp(ctx, 8);
                box.addView(btn, bp);
                break;
            }
            case "level": {
                double raw = numOf(value);
                int pct = value == null ? 0 : (int) Math.round(raw / 2.55);
                if (pct < 0) pct = 0;
                if (pct > 100) pct = 100;
                valueView.setText(value == null ? "—" : pct + " %");
                top.addView(valueView);
                SeekBar sb = seekBar(ctx, 100, pct, enabled);
                sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                        valueView.setText(p + " %");
                    }
                    @Override public void onStartTrackingTouch(SeekBar s) {
                        interactingUntil = System.currentTimeMillis() + 4000;
                    }
                    @Override public void onStopTrackingTouch(SeekBar s) {
                        interactingUntil = System.currentTimeMillis() + 600;
                        send(client, dev, epId, property, Math.round(s.getProgress() * 2.55));
                    }
                });
                addControl(box, sb, ctx);
                break;
            }
            case "position": {
                double raw = numOf(value);
                int pct = value == null ? 0 : (int) Math.round(raw);
                valueView.setText(value == null ? "—" : pct + " %");
                top.addView(valueView);
                SeekBar sb = seekBar(ctx, 100, pct, enabled);
                sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                        valueView.setText(p + " %");
                    }
                    @Override public void onStartTrackingTouch(SeekBar s) {
                        interactingUntil = System.currentTimeMillis() + 4000;
                    }
                    @Override public void onStopTrackingTouch(SeekBar s) {
                        interactingUntil = System.currentTimeMillis() + 600;
                        send(client, dev, epId, property, s.getProgress());
                    }
                });
                addControl(box, sb, ctx);
                break;
            }
            case "ct": {
                int min = option != null ? option.optInt("min", 153) : 153;
                int max = option != null ? option.optInt("max", 500) : 500;
                if (max <= min) max = min + 1;
                int cur = value == null ? min : (int) Math.round(numOf(value));
                valueView.setText(value == null ? "—" : String.valueOf(cur));
                top.addView(valueView);
                final int fmin = min;
                SeekBar sb = seekBar(ctx, max - min, Math.max(0, Math.min(max - min, cur - min)), enabled);
                sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                        valueView.setText(String.valueOf(fmin + p));
                    }
                    @Override public void onStartTrackingTouch(SeekBar s) {
                        interactingUntil = System.currentTimeMillis() + 4000;
                    }
                    @Override public void onStopTrackingTouch(SeekBar s) {
                        interactingUntil = System.currentTimeMillis() + 600;
                        send(client, dev, epId, property, fmin + s.getProgress());
                    }
                });
                addControl(box, sb, ctx);
                break;
            }
            case "number": {
                double min = option != null ? option.optDouble("min", 0) : 0;
                double max = option != null ? option.optDouble("max", 100) : 100;
                double step = option != null ? option.optDouble("step", 1) : 1;
                if (step <= 0) step = 1;
                if (max <= min) max = min + step;
                double cur = value == null ? min : numOf(value);
                valueView.setText(Ui.formatValue(value, option, false));
                top.addView(valueView);
                int steps = (int) Math.floor((max - min) / step + 1e-9);
                if (steps > 0 && steps <= 1000) {
                    int prog = (int) Math.round((cur - min) / step);
                    prog = Math.max(0, Math.min(steps, prog));
                    final double fmin = min, fstep = step;
                    final JSONObject fopt = option;
                    SeekBar sb = seekBar(ctx, steps, prog, enabled);
                    sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                        @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                            double v = fmin + p * fstep;
                            valueView.setText(formatStep(v, fopt));
                        }
                        @Override public void onStartTrackingTouch(SeekBar s) {
                            interactingUntil = System.currentTimeMillis() + 4000;
                        }
                        @Override public void onStopTrackingTouch(SeekBar s) {
                            interactingUntil = System.currentTimeMillis() + 600;
                            double v = fmin + s.getProgress() * fstep;
                            if (fstep == Math.rint(fstep)) send(client, dev, epId, property, (long) Math.round(v));
                            else send(client, dev, epId, property, v);
                        }
                    });
                    addControl(box, sb, ctx);
                }
                break;
            }
            default:
                break;
        }

        // приглушаем выключенные устройства
        if (!enabled) box.setAlpha(0.55f);
        return box;
    }

    private static String formatStep(double v, JSONObject option) {
        if (Math.abs(v - Math.rint(v)) < 1e-9) return String.valueOf((long) Math.round(v));
        return String.format(Locale.US, "%.2f", v);
    }

    private static void addControl(LinearLayout box, View control, Context ctx) {
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(ctx, 6);
        box.addView(control, p);
    }

    private static SeekBar seekBar(Context ctx, int max, int progress, boolean enabled) {
        SeekBar sb = new SeekBar(ctx);
        sb.setMax(Math.max(1, max));
        sb.setProgress(Math.max(0, Math.min(max, progress)));
        sb.setEnabled(enabled);
        return sb;
    }

    private static TextView buttonView(Context ctx, String text, boolean enabled, Runnable onClick) {
        TextView b = Ui.tv(ctx, text, 14, Ui.ACCENT, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 9), Ui.dp(ctx, 12), Ui.dp(ctx, 9));
        b.setBackground(Ui.bgStroke(Ui.CARD2, Ui.ACCENT, 10, 1, ctx));
        b.setEnabled(enabled);
        if (onClick != null) b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private static View coverButtons(Context ctx, HomedClient client, Model.Device dev, String epId,
                                     String property, boolean enabled) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        String[] labels = {"Открыть", "Стоп", "Закрыть"};
        String[] cmds = {"open", "stop", "close"};
        LinearLayout.LayoutParams p = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.topMargin = Ui.dp(ctx, 8);
        for (int i = 0; i < 3; i++) {
            final String cmd = cmds[i];
            TextView b = buttonView(ctx, labels[i], enabled, () -> send(client, dev, epId, property, cmd));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(p);
            if (i > 0) lp.leftMargin = Ui.dp(ctx, 8);
            row.addView(b, lp);
        }
        return row;
    }

    private static List<String> enumItems(JSONObject option) {
        List<String> list = new ArrayList<>();
        if (option == null) return list;
        Object e = option.opt("enum");
        if (e instanceof JSONArray) {
            JSONArray a = (JSONArray) e;
            for (int i = 0; i < a.length(); i++) {
                Object o = a.opt(i);
                if (o instanceof String) list.add((String) o);
            }
        } else if (e instanceof JSONObject) {
            JSONObject o = (JSONObject) e;
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = o.optString(k, k);
                list.add(v);
            }
        }
        return list;
    }

    private static void send(HomedClient client, Model.Device dev, String epId, String property, Object value) {
        try {
            JSONObject o = new JSONObject();
            o.put(property, value);
            client.deviceCommand(dev, epId, o);
        } catch (Exception ignored) { }
    }

    public static boolean boolOf(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).doubleValue() != 0;
        if (v instanceof String) {
            String s = ((String) v).toLowerCase(Locale.US);
            return s.equals("true") || s.equals("on") || s.equals("1") || s.equals("yes");
        }
        return false;
    }

    public static double numOf(Object v) {
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof Boolean) return ((Boolean) v) ? 1 : 0;
        if (v instanceof String) {
            try { return Double.parseDouble(((String) v).trim()); } catch (Exception ignored) { }
        }
        return 0;
    }

    public static String resolveTitle(Model model, Model.Device dev, Model.DeviceEndpoint ep,
                                      String epId, String expose, String property, JSONObject option) {
        Model.Service s = model.serviceOf(dev);
        String base = s != null ? s.name : (dev.serviceKey.contains("/") ? dev.serviceKey.substring(0, dev.serviceKey.indexOf('/')) : dev.serviceKey);
        String tail = (!"common".equals(epId) ? "/" + epId : "") + "/" + property;
        String n = model.names.get(base + "/" + dev.id + tail);
        if (TextUtils.isEmpty(n)) n = model.names.get(base + "/" + dev.name + tail);
        if (!TextUtils.isEmpty(n)) return n;
        if (option != null && option.has("title")) {
            String t = option.optString("title", "");
            if (!t.isEmpty()) return t;
        }
        String mn = Model.metaName(property);
        if ("status".equals(mn) && expose != null) {
            switch (Model.metaName(expose)) {
                case "light": return "Свет";
                case "switch": return "Выключатель";
                case "lock": return "Замок";
                case "media": return "Медиа";
                default: break;
            }
        }
        return Ui.prettyName(property);
    }
}
