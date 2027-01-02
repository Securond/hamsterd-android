package ru.community.homed;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.graphics.Typeface;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Плитка устройства/свойства (как карточка Home Assistant) и построение плиток. */
public class Tile {
    public static final int KIND_TOGGLE_STATUS = 1;
    public static final int KIND_TOGGLE_BOOL = 2;
    public static final int KIND_SENSOR = 3;
    public static final int KIND_CONTROL = 4;
    public static final int KIND_BUTTON = 5;
    public static final int KIND_DEVICE = 6;

    public interface Callbacks {
        void openDetails(Card c);
        void openChart(Card c);
        void removeCard(Card c);
        void resizeCard(Card c);
        void bindMiniChart(Card c, MiniChartView view);
        void bindChartTile(Card c, ChartView view);
        int chartRangeOf(Card c);
        void changeChartRange(Card c, int idx);
        void toggleGroup(Card c);
        void bindCameraTile(Card c, CameraView view);
        void openCamera(Card c);
    }

    /** Диапазоны времени графика (индексы согласованы с RANGES в MainView). */
    private static final String[] CHART_RANGE_LABELS = {"1ч", "2ч", "8ч", "24ч", "7д", "30д", "1г"};

    /** Серия мульти-графика (блок дашборда с chart: combined/overlay). */
    public static class ChartSeries {
        public String endpoint = "";
        public String property = "";
        public String title = "";
        public String unit = "";
        public boolean text;
    }

    public static class Card {
        public String key;          // serviceKey|deviceId|endpointId|property
        public String serviceKey;
        public String deviceId;
        public String endpointId = "common";
        public String property = "";
        public String expose;       // может быть null
        public String titleOverride;
        public boolean chartOnly;
        // плитка-камера (сервис HOMEd camera): device id устройства камеры
        public boolean cameraOnly;
        public String cameraId = "";
        // мульти-график: несколько серий в одном графике (chart: combined/overlay)
        public java.util.List<ChartSeries> chartSeries;
        public boolean chartOverlay;          // overlay: у каждой серии своя ось Y; combined — общая у серий с одной единицей
        public int chartDefaultRange = -1;    // диапазон по умолчанию (index блока из дашборда)
        // плитка-устройство: несколько сущностей одного устройства в одной карточке
        public boolean deviceGroup;
        public java.util.List<String> groupProps;   // включённые сущности: "epId|property" (видны всегда)
        public java.util.List<String> allProps;     // все сущности устройства (для раскрытия по тапу)
        public boolean expanded;                    // раскрыта ли карточка (показать все сущности)
        // разрешённые ссылки
        public Model.Device dev;
        public Model.DeviceEndpoint ep;
        public String endpointStr = "";

        public boolean valid() {
            if (deviceGroup) return dev != null;
            if (cameraOnly) return cameraId != null && !cameraId.isEmpty();
            if (chartOnly) {
                if (chartSeries != null) {
                    for (ChartSeries s : chartSeries) {
                        if (s != null && !TextUtils.isEmpty(s.endpoint) && !TextUtils.isEmpty(s.property)) return true;
                    }
                    return false;
                }
                return endpointStr != null && !endpointStr.isEmpty() && !TextUtils.isEmpty(property);
            }
            return dev != null && ep != null && !property.isEmpty();
        }
    }

    public static String makeKey(String serviceKey, String deviceId, String endpointId, String property) {
        return serviceKey + "|" + deviceId + "|" + (endpointId == null ? "common" : endpointId) + "|" + property;
    }

    public static String makeGroupKey(String serviceKey, String deviceId) {
        return "dev:" + serviceKey + "|" + deviceId;
    }

    /** Плитка-устройство: все сущности устройства одной карточкой. */
    public static Card ofGroup(Model model, Model.Service s, Model.Device d, java.util.List<String> props) {
        Card c = new Card();
        c.deviceGroup = true;
        c.serviceKey = s.key;
        c.deviceId = d.id;
        c.dev = d;
        c.endpointId = "common";
        c.ep = d.endpoint("common");
        c.endpointStr = Model.endpointOf(s, d, c.endpointId);
        c.groupProps = props == null ? new java.util.ArrayList<String>() : new java.util.ArrayList<>(props);
        c.key = makeGroupKey(s.key, d.id);
        return c;
    }

    public static Card resolve(Model model, String key) {
        if (key == null) return null;
        if (key.startsWith("camera:")) {
            String id = key.substring(7);
            if (id.isEmpty()) return null;
            return cameraCard(id, null);
        }
        if (key.startsWith("dev:")) {
            String rest = key.substring(4);
            int bar = rest.indexOf('|');
            if (bar <= 0) return null;
            String svcKey = rest.substring(0, bar), devId = rest.substring(bar + 1);
            Model.Service s = model.services.get(svcKey);
            if (s == null) return null;
            Model.Device d = s.devices.get(devId);
            if (d == null) {
                for (Model.Device x : s.devices.values()) {
                    if (devId.equals(x.name) || devId.equals(x.topicSegment)) { d = x; break; }
                }
            }
            if (d == null) return null;
            Card c = new Card();
            c.deviceGroup = true;
            c.serviceKey = svcKey;
            c.deviceId = d.id;
            c.dev = d;
            c.endpointId = "common";
            c.ep = d.endpoint("common");
            c.endpointStr = Model.endpointOf(s, d, c.endpointId);
            c.groupProps = new java.util.ArrayList<>();
            c.key = makeGroupKey(svcKey, d.id);
            return c;
        }
        if (key.startsWith("chartg:")) {
            String rest = key.substring(7);
            if (rest.length() < 4 || rest.charAt(1) != ':') return null;
            boolean ov = rest.charAt(0) == 'o';
            List<ChartSeries> list = new ArrayList<>();
            for (String part : rest.substring(2).split(";")) {
                int bar = part.lastIndexOf('|');
                if (bar <= 0) continue;
                ChartSeries cs = new ChartSeries();
                cs.endpoint = part.substring(0, bar);
                cs.property = part.substring(bar + 1);
                list.add(cs);
            }
            if (list.isEmpty()) return null;
            return chartGroupCard(model, list, ov, -1, null);
        }
        if (key.startsWith("chart:")) {
            String rest = key.substring(6);
            int bar = rest.lastIndexOf('|');
            if (bar <= 0) return null;
            return chartCard(model, rest.substring(0, bar), rest.substring(bar + 1), null);
        }
        String[] p = key.split("\\|");
        if (p.length < 4) return null;
        Card c = new Card();
        c.serviceKey = p[0];
        c.deviceId = p[1];
        c.endpointId = p[2];
        c.property = p[3];
        Model.Service s = model.services.get(c.serviceKey);
        if (s == null) return null;
        Model.Device d = s.devices.get(c.deviceId);
        if (d == null) {
            for (Model.Device x : s.devices.values()) {
                if (c.deviceId.equals(x.name) || c.deviceId.equals(x.topicSegment)) { d = x; break; }
            }
        }
        if (d == null) return null;
        Model.DeviceEndpoint ep = d.find(c.endpointId);
        if (ep == null) ep = d.endpoint(c.endpointId);
        c.dev = d;
        c.ep = ep;
        c.expose = Model.exposeFor(ep, c.property);
        c.endpointStr = Model.endpointOf(s, d, c.endpointId);
        c.key = makeKey(c.serviceKey, c.deviceId, c.endpointId, c.property);
        return c;
    }

    public static Card of(Model model, Model.Service s, Model.Device d, String endpointId,
                          String expose, String property, String titleOverride) {
        Card c = new Card();
        c.serviceKey = s.key;
        c.deviceId = d.id;
        c.endpointId = endpointId == null ? "common" : endpointId;
        c.expose = expose;
        c.property = property;
        c.titleOverride = titleOverride;
        c.dev = d;
        c.ep = d.endpoint(c.endpointId);
        c.endpointStr = Model.endpointOf(s, d, c.endpointId);
        c.key = makeKey(s.key, d.id, c.endpointId, property);
        return c;
    }

    /** Плитка-камера (сервис HOMEd camera): deviceId — id устройства камеры. */
    public static Card cameraCard(String deviceId, String titleOverride) {
        Card c = new Card();
        c.cameraOnly = true;
        c.cameraId = deviceId;
        c.titleOverride = titleOverride;
        c.serviceKey = "camera";
        c.deviceId = deviceId;
        c.endpointId = "common";
        c.key = "camera:" + deviceId;
        return c;
    }

    /** Плитка-график из сервиса recorder (endpoint вида "zigbee/<id>[/<ep>]"). */
    public static Card chartCard(Model model, String endpoint, String property, String titleOverride) {
        Card c = new Card();
        c.chartOnly = true;
        c.endpointStr = endpoint;
        c.property = property;
        c.titleOverride = titleOverride;
        String[] p = endpoint.split("/");
        c.serviceKey = p.length > 0 ? p[0] : "";
        c.deviceId = p.length > 1 ? p[1] : "";
        c.endpointId = p.length >= 3 ? p[2] : "common";
        c.key = "chart:" + endpoint + "|" + property;
        Model.Device dev = model.findDeviceByEndpoint(endpoint);
        if (dev != null) {
            c.dev = dev;
            Model.Service s = model.serviceOf(dev);
            if (s != null) c.serviceKey = s.key;
            Model.DeviceEndpoint ep = dev.find(c.endpointId);
            if (ep == null) ep = dev.endpoint(c.endpointId);
            c.ep = ep;
            c.expose = Model.exposeFor(ep, property);
        }
        return c;
    }

    /** Ключ мульти-графика (серии + режим) — для сохранения раскладки. */
    public static String chartGroupKey(List<ChartSeries> list, boolean overlay) {
        StringBuilder sb = new StringBuilder("chartg:");
        sb.append(overlay ? 'o' : 'c').append(':');
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(';');
            sb.append(list.get(i).endpoint).append('|').append(list.get(i).property);
        }
        return sb.toString();
    }

    /** Мульти-график (chart: combined/overlay): несколько серий на общей оси времени. */
    public static Card chartGroupCard(Model model, List<ChartSeries> list, boolean overlay, int rangeIdx, String titleOverride) {
        Card c = new Card();
        c.chartOnly = true;
        c.chartOverlay = overlay;
        c.chartDefaultRange = rangeIdx;
        c.chartSeries = new ArrayList<>();
        for (ChartSeries src : list) {
            ChartSeries cs = new ChartSeries();
            cs.endpoint = src.endpoint;
            cs.property = src.property;
            cs.title = src.title == null ? "" : src.title;
            c.chartSeries.add(cs);
        }
        c.key = chartGroupKey(c.chartSeries, overlay);
        ChartSeries first = c.chartSeries.get(0);
        c.endpointStr = first.endpoint;
        c.property = first.property;
        c.titleOverride = titleOverride;
        fillSeriesMeta(model, c);
        if (c.key != null) {
            for (ChartSeries cs : c.chartSeries) {
                if (cs.title == null || cs.title.isEmpty()) {
                    Card tmp = chartCard(model, cs.endpoint, cs.property, null);
                    cs.title = title(tmp, model);
                }
            }
        }
        return c;
    }

    private static void fillSeriesMeta(Model model, Card c) {
        if (c == null || c.chartSeries == null) return;
        for (ChartSeries s : c.chartSeries) {
            s.unit = unitOf(model, s.endpoint, s.property);
            Model.RecorderItem ri = model.recorderItem(s.endpoint, s.property);
            s.text = ri != null && ri.text;
        }
    }

    /** Единица измерения свойства (подпись значения). */
    public static String unitOf(Model model, String endpoint, String property) {
        try {
            Model.Device d = model.findDeviceByEndpoint(endpoint);
            if (d == null) return "";
            String[] parts = endpoint.split("/");
            String epId = parts.length >= 3 ? parts[2] : "common";
            Model.DeviceEndpoint ep = d.find(epId);
            if (ep == null) ep = d.endpoint(epId);
            JSONObject opt = Model.optionFor(ep, property);
            return opt == null ? "" : opt.optString("unit", "");
        } catch (Exception e) { return ""; }
    }

    public static int kind(Card c) {
        if (c != null && c.deviceGroup) return KIND_DEVICE;
        if (c != null && c.chartOnly) return KIND_SENSOR;
        if (c == null || c.ep == null) return KIND_SENSOR;
        JSONObject opt = Model.optionFor(c.ep, c.property);
        String mn = Model.metaName(c.property);
        if ("status".equals(mn)) return KIND_TOGGLE_STATUS;
        String otype = opt != null ? opt.optString("type", "") : "";
        if ("toggle".equals(otype)) return KIND_TOGGLE_BOOL;
        if ("button".equals(otype)) return KIND_BUTTON;
        switch (mn) {
            case "level":
            case "position":
            case "colorTemperature":
            case "color":
            case "cover":
                return KIND_CONTROL;
            default:
                break;
        }
        if ("number".equals(otype) || "select".equals(otype) || "time".equals(otype)) return KIND_CONTROL;
        return KIND_SENSOR;
    }

    public static boolean isToggle(Card c) {
        int k = kind(c);
        return k == KIND_TOGGLE_STATUS || k == KIND_TOGGLE_BOOL;
    }

    public static boolean isOn(Card c) {
        if (c == null || c.ep == null) return false;
        if (kind(c) == KIND_TOGGLE_BOOL) return Controls.boolOf(c.ep.value(c.property));
        return Controls.boolOf(c.ep.value(c.property));
    }

    public static String title(Card c, Model model) {
        if (!TextUtils.isEmpty(c.titleOverride)) return c.titleOverride;
        if (c.cameraOnly) {
            Model.Service cam = model != null ? model.services.get("camera") : null;
            if (cam != null) {
                for (Model.Device d : cam.devices.values()) {
                    if (c.cameraId.equals(d.id) || c.cameraId.equals(d.name)) return d.name;
                }
            }
            return "Камера";
        }
        if (c.deviceGroup) return c.dev != null ? c.dev.name : c.deviceId;
        if (c.chartOnly) {
            if (c.chartSeries != null && !c.chartSeries.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < c.chartSeries.size(); i++) {
                    String t = c.chartSeries.get(i).title;
                    if (i > 0) sb.append(" · ");
                    sb.append(t == null ? "" : t);
                }
                return sb.toString();
            }
            String n = model.names.get(c.endpointStr + "/" + c.property);
            if (!TextUtils.isEmpty(n)) return n;
            String devName = c.dev != null ? c.dev.name : c.deviceId;
            if (!"common".equals(c.endpointId)) devName = devName + " " + c.endpointId;
            return devName + " · " + Ui.prettyName(c.property);
        }
        String base = c.serviceKey.contains("/") ? c.serviceKey.substring(0, c.serviceKey.indexOf('/')) : c.serviceKey;
        String tail = ("common".equals(c.endpointId) ? "" : "/" + c.endpointId) + "/" + c.property;
        String n = model.names.get(base + "/" + c.deviceId + tail);
        if (TextUtils.isEmpty(n) && c.dev != null) n = model.names.get(base + "/" + c.dev.name + tail);
        if (!TextUtils.isEmpty(n)) return n;

        String devName = c.dev != null ? c.dev.name : c.deviceId;
        if (!"common".equals(c.endpointId)) devName = devName + " " + c.endpointId;
        JSONObject opt = c.ep != null ? Model.optionFor(c.ep, c.property) : null;
        if (opt != null && opt.has("title")) {
            String t = opt.optString("title", "");
            if (!t.isEmpty()) {
                // для одиночного статуса выключателя имя устройства важнее
                if (kind(c) == KIND_TOGGLE_STATUS && c.expose != null
                        && Model.metaName(c.expose).equals("switch")) return devName;
                return t;
            }
        }
        String mn = Model.metaName(c.property);
        if ("status".equals(mn)) return devName;
        return devName + " · " + Ui.prettyName(c.property);
    }

    public static String valueText(Card c, Model model) {
        if (c == null || c.ep == null) return "—";
        if (c.dev == null) return "—";
        Object v = c.ep.value(c.property);
        if (isToggle(c)) {
            if (v == null) return "—";
            return Controls.boolOf(v) ? "Вкл" : "Выкл";
        }
        JSONObject opt = Model.optionFor(c.ep, c.property);
        if (valueIsLevel(c)) {
            if (v == null) return "—";
            int pct = (int) Math.round(Controls.numOf(v) / 2.55);
            return pct + " %";
        }
        return Ui.formatValue(v, opt, false);
    }

    private static boolean valueIsLevel(Card c) {
        return "level".equals(Model.metaName(c.property));
    }

    public static boolean chartable(Card c, Model model) {
        if (c != null && (c.chartOnly || c.cameraOnly)) return c.chartOnly;
        if (c == null || c.endpointStr == null) return false;
        return model.hasRecorder(c.endpointStr, c.property);
    }

    public static void sendToggle(HomedClient client, Card c) {
        try {
            boolean cur = Controls.boolOf(c.ep.value(c.property));
            JSONObject o = new JSONObject();
            if (kind(c) == KIND_TOGGLE_STATUS) o.put(c.property, cur ? "off" : "on");
            else o.put(c.property, !cur);
            client.deviceCommand(c.dev, c.endpointId, o);
        } catch (Exception ignored) { }
    }

    // ---------- плитка-устройство ----------

    /** Плитка-устройство: заголовок + интерактивные строки всех выбранных сущностей. */
    public static View buildDeviceGroup(Context ctx, HomedClient client, Card c, boolean editMode, Callbacks cb) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(ctx, 12);
        box.setPadding(pad, Ui.dp(ctx, 11), pad, Ui.dp(ctx, 8));
        box.setMinimumHeight(Ui.dp(ctx, 88));
        boolean enabled = c.dev != null && c.dev.active;
        Model.Service svc = client.model.serviceOf(c.dev);
        if (svc != null && !svc.online) enabled = false;
        box.setBackground(Ui.bg(Ui.CARD, 16, ctx));

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.tv(ctx, title(c, client.model), 15, Ui.ACCENT, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(title, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (editMode) {
            TextView x = Ui.tv(ctx, "✕", 16, Ui.RED, true);
            x.setPadding(Ui.dp(ctx, 8), 0, 0, 0);
            x.setOnClickListener(v -> cb.removeCard(c));
            top.addView(x);
        }
        box.addView(top, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final boolean expanded = c.expanded && c.allProps != null && !c.allProps.isEmpty() && !editMode;
        final java.util.List<String> rowsList = expanded ? c.allProps : c.groupProps;
        int shown = 0;
        if (rowsList != null) {
            for (String gp : rowsList) {
                int bar = gp == null ? -1 : gp.indexOf('|');
                if (bar <= 0) continue;
                String epId = gp.substring(0, bar), prop = gp.substring(bar + 1);
                String tOv = null;
                if (!"status".equals(Model.metaName(prop))) {
                    String g = Ui.glyph(prop);
                    tOv = (g.isEmpty() ? "" : g + " ") + Ui.shortName(prop);
                }
                View r = Controls.row(ctx, client, c.dev, epId, null, prop, tOv, 13f);
                if (r == null) continue;
                // есть данные в recorder → значок графика + тап открывает график
                Model.Service svc2 = client.model.services.get(c.serviceKey);
                Model.DeviceEndpoint epx = c.dev.find(epId);
                if (epx == null) epx = c.dev.endpoint(epId);
                if (svc2 != null && epx != null) {
                    Tile.Card sc = Tile.of(client.model, svc2, c.dev, epId, Model.exposeFor(epx, prop), prop, null);
                    if (chartable(sc, client.model)) {
                        if (r instanceof ViewGroup && ((ViewGroup) r).getChildCount() > 0) {
                            View tr0 = ((ViewGroup) r).getChildAt(0);
                            if (tr0 instanceof ViewGroup) {
                                ViewGroup tr = (ViewGroup) tr0;
                                TextView ic = Ui.tv(ctx, "📈", 11, Ui.ACCENT, false);
                                ic.setPadding(Ui.dp(ctx, 6), 0, Ui.dp(ctx, 4), 0);
                                ic.setOnClickListener(v -> cb.openChart(sc));
                                tr.addView(ic, Math.max(0, tr.getChildCount() - 1));
                            }
                        }
                        r.setOnClickListener(v -> cb.openChart(sc));
                    }
                }
                if (shown == 0) {
                    View div0 = new View(ctx);
                    LinearLayout.LayoutParams dl0 = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 1);
                    dl0.topMargin = Ui.dp(ctx, 6);
                    div0.setBackgroundColor(0xFF232B36);
                    box.addView(div0, dl0);
                } else {
                    View div = new View(ctx);
                    div.setBackgroundColor(0xFF232B36);
                    LinearLayout.LayoutParams dl = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 1);
                    dl.leftMargin = Ui.dp(ctx, 12);
                    dl.rightMargin = Ui.dp(ctx, 12);
                    box.addView(div, dl);
                }
                box.addView(r, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                shown++;
            }
        }
        if (shown == 0) {
            TextView hint = Ui.tv(ctx, "Нет выбранных сущностей", 13, Ui.MUTED, false);
            hint.setPadding(0, Ui.dp(ctx, 10), 0, Ui.dp(ctx, 10));
            box.addView(hint);
        }
        // раскрытие/сворачивание остальных сущностей по тапу
        if (!editMode && c.allProps != null && !c.allProps.isEmpty()) {
            int hidden = Math.max(0, c.allProps.size() - (c.groupProps == null ? 0 : c.groupProps.size()));
            if (expanded || hidden > 0) {
                TextView more = Ui.tv(ctx, expanded ? "Свернуть ▴" : ("Ещё: " + hidden + " ▾"), 12, Ui.ACCENT, true);
                more.setPadding(0, Ui.dp(ctx, 8), 0, Ui.dp(ctx, 2));
                more.setOnClickListener(v -> cb.toggleGroup(c));
                box.addView(more);
            }
        }
        if (!enabled) box.setAlpha(0.55f);

        if (!editMode) {
            box.setOnClickListener(v -> cb.toggleGroup(c));
            box.setOnLongClickListener(v -> { if (c.dev != null) cb.openDetails(c); return true; });
        }

        if (editMode) {
            box.setOnClickListener(v -> { android.util.Log.d("HOMEd", "tile click edit " + c.key); cb.resizeCard(c); });
            box.setOnLongClickListener(v -> {
                ClipData data = ClipData.newPlainText("homed-tile", c.key);
                v.startDragAndDrop(data, new View.DragShadowBuilder(v), c.key, 0);
                return true;
            });
        }
        return box;
    }

    // ---------- плитка-камера ----------

    /** Плитка-камера: заголовок (в правке — с крестиком) и живой кадр; тап — на весь экран. */
    public static View buildCamera(Context ctx, final Card c, final boolean editMode, final Callbacks cb) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(ctx, 6);
        box.setPadding(pad, pad, pad, pad);
        box.setBackground(Ui.bg(0xFF0B0E12, 16, ctx));

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.tv(ctx, title(c, null), 12, 0xFFB9C3D0, false);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(Ui.dp(ctx, 4), 0, 0, 0);
        top.addView(title, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (editMode) {
            TextView x = Ui.tv(ctx, "✕", 16, Ui.RED, true);
            x.setPadding(Ui.dp(ctx, 8), 0, Ui.dp(ctx, 4), 0);
            x.setOnClickListener(v -> cb.removeCard(c));
            top.addView(x);
        }
        LinearLayout.LayoutParams tlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = Ui.dp(ctx, 4);
        box.addView(top, tlp);

        CameraView cv = new CameraView(ctx);
        box.addView(cv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        cb.bindCameraTile(c, cv);

        if (editMode) {
            box.setOnClickListener(v -> { android.util.Log.d("HOMEd", "tile click edit " + c.key); cb.resizeCard(c); });
            box.setOnLongClickListener(v -> {
                ClipData data = ClipData.newPlainText("homed-tile", c.key);
                v.startDragAndDrop(data, new View.DragShadowBuilder(v), c.key, 0);
                return true;
            });
        } else {
            box.setOnClickListener(v -> cb.openCamera(c));
        }
        return box;
    }

    // ---------- построение вида ----------

    /** Чипы периода графика (1ч/2ч/8ч/24ч/7д/30д/1г — диапазоны как у HOMEd + 1ч). */
    private static LinearLayout rangeChips(Context ctx, final Card c, final Callbacks cb) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final int curRange = cb.chartRangeOf(c);
        for (int ri = 0; ri < CHART_RANGE_LABELS.length; ri++) {
            final int ridx = ri;
            boolean sel = ri == curRange;
            TextView chip = Ui.tv(ctx, CHART_RANGE_LABELS[ri], 11, sel ? Ui.ACCENT : Ui.MUTED, true);
            chip.setPadding(Ui.dp(ctx, 6), Ui.dp(ctx, 4), Ui.dp(ctx, 6), Ui.dp(ctx, 4));
            chip.setBackground(sel ? Ui.bgStroke(Ui.CARD2, Ui.ACCENT, 9, 1, ctx) : Ui.bg(Ui.CARD2, 9, ctx));
            LinearLayout.LayoutParams cl = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cl.leftMargin = Ui.dp(ctx, 4);
            chip.setOnClickListener(v -> cb.changeChartRange(c, ridx));
            row.addView(chip, cl);
        }
        return row;
    }

    /** Легенда мульти-графика: цветная точка, имя серии и текущее значение. */
    private static TextView legendView(Context ctx, Model model, Card c) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (int i = 0; i < c.chartSeries.size(); i++) {
            ChartSeries s = c.chartSeries.get(i);
            if (i > 0) sb.append("   ");
            int col = ChartView.PALETTE[i % ChartView.PALETTE.length];
            int st = sb.length();
            sb.append("●");
            sb.setSpan(new ForegroundColorSpan(col), st, sb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.append(" ");
            sb.append(s.title == null ? "" : s.title);
            String val = "";
            try {
                Card tc = chartCard(model, s.endpoint, s.property, null);
                val = valueText(tc, model);
            } catch (Exception ignored) { }
            if (val != null && !val.isEmpty() && !"—".equals(val)) {
                sb.append("  ");
                int vs = sb.length();
                sb.append(val);
                sb.setSpan(new ForegroundColorSpan(Ui.TEXT), vs, sb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        TextView tv = Ui.tv(ctx, "", 11.5f, Ui.MUTED, false);
        tv.setText(sb);
        tv.setMaxLines(2);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setPadding(0, 0, 0, Ui.dp(ctx, 8));
        return tv;
    }

    public static View build(Context ctx, HomedClient client, Card c, boolean editMode, Callbacks cb) {
        if (c.deviceGroup) return buildDeviceGroup(ctx, client, c, editMode, cb);
        if (c.cameraOnly) return buildCamera(ctx, c, editMode, cb);
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(ctx, 12);
        box.setPadding(pad, Ui.dp(ctx, 11), pad, Ui.dp(ctx, 11));
        box.setMinimumHeight(Ui.dp(ctx, 88));

        boolean toggle = isToggle(c);
        boolean on = toggle && isOn(c);
        boolean enabled = c.dev != null && c.dev.active;
        Model.Service s = client.model.serviceOf(c.dev);
        if (s != null && !s.online) enabled = false;
        final boolean canOperate = enabled;
        final int k0 = kind(c);
        boolean control = k0 == KIND_CONTROL || k0 == KIND_BUTTON || toggle;

        if (on) box.setBackground(Ui.bgStroke(0xFF17332F, 0xFF2F6E64, 16, 1, ctx));
        else if (control) box.setBackground(Ui.bgStroke(0xFF1B2430, 0xFF2C3A4A, 16, 1, ctx));
        else box.setBackground(Ui.bg(Ui.CARD, 16, ctx));

        // верхняя строка: название + (в режиме правки) крестик
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.TOP);
        TextView title = Ui.tv(ctx, title(c, client.model), 13, 0xFFB9C3D0, false);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(title, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (editMode) {
            TextView x = Ui.tv(ctx, "✕", 16, Ui.RED, true);
            x.setPadding(Ui.dp(ctx, 8), 0, 0, 0);
            x.setOnClickListener(v -> cb.removeCard(c));
            top.addView(x);
        }
        box.addView(top, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // мульти-график: легенда сразу под заголовком, без большого зазора
        final boolean multiChart = c.chartOnly && c.chartSeries != null && !c.chartSeries.isEmpty();
        View sp = new View(ctx);
        box.addView(sp, Ui.lp(1, Ui.dp(ctx, (multiChart && !editMode) ? 3 : 10)));

        // значение
        if (multiChart && !editMode) {
            // combined/overlay: легенда серий (цвет, имя, текущее значение), период, общий график
            box.addView(legendView(ctx, client.model, c));
            box.addView(rangeChips(ctx, c, cb));
            ChartView cv = new ChartView(ctx);
            cv.setInteractive(true);
            cv.setDrawBackground(false);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            clp.topMargin = Ui.dp(ctx, 4);
            box.addView(cv, clp);
            cb.bindChartTile(c, cv);
        } else {
            String vt = valueText(c, client.model);
            TextView val = Ui.tv(ctx, vt, toggle ? 19 : 22, (toggle && on) ? Ui.ACCENT : Ui.TEXT, true);
            val.setMaxLines(1);
            val.setEllipsize(TextUtils.TruncateAt.END);
            if (c.chartOnly && !editMode) {
                // строка значения + переключатель периода графика
                LinearLayout vrow = new LinearLayout(ctx);
                vrow.setOrientation(LinearLayout.HORIZONTAL);
                vrow.setGravity(Gravity.CENTER_VERTICAL);
                vrow.addView(val, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                vrow.addView(rangeChips(ctx, c, cb), Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                box.addView(vrow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                box.addView(val);
            }

            if (chartable(c, client.model) && !editMode) {
                if (c.chartOnly) {
                    // полноценная плитка-график: ось времени, тап/ведение — значение в точке
                    ChartView cv = new ChartView(ctx);
                    cv.setInteractive(true);
                    cv.setDrawBackground(false);
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
                    clp.topMargin = Ui.dp(ctx, 6);
                    box.addView(cv, clp);
                    cb.bindChartTile(c, cv);
                } else {
                    TextView hint = Ui.tv(ctx, "график ›", 11, Ui.MUTED, false);
                    hint.setPadding(0, Ui.dp(ctx, 3), 0, 0);
                    box.addView(hint);
                }
            }
        }

        if (!enabled && !c.chartOnly) box.setAlpha(0.55f);

        if (editMode) {
            // в правке: тап по плитке — размер, долгое нажатие — перетаскивание, ✕ — удалить
            box.setOnClickListener(v -> { android.util.Log.d("HOMEd", "tile click edit " + c.key); cb.resizeCard(c); });
            box.setOnLongClickListener(v -> {
                ClipData data = ClipData.newPlainText("homed-tile", c.key);
                v.startDragAndDrop(data, new View.DragShadowBuilder(v), c.key, 0);
                return true;
            });
            return box;
        }

        final int k = kind(c);
        if (k == KIND_TOGGLE_STATUS || k == KIND_TOGGLE_BOOL) {
            box.setOnClickListener(v -> { if (canOperate) sendToggle(client, c); });
        } else if (k == KIND_BUTTON) {
            box.setOnClickListener(v -> {
                if (!canOperate) return;
                try {
                    JSONObject o = new JSONObject();
                    o.put(c.property, true);
                    client.deviceCommand(c.dev, c.endpointId, o);
                } catch (Exception ignored) { }
            });
        } else if (k == KIND_SENSOR && chartable(c, client.model)) {
            box.setOnClickListener(v -> cb.openChart(c));
            box.setOnLongClickListener(v -> { if (c.dev != null) cb.openDetails(c); return true; });
            return box;
        } else {
            box.setOnClickListener(v -> { if (c.dev != null) cb.openDetails(c); });
        }
        box.setOnLongClickListener(v -> { if (c.dev != null) cb.openDetails(c); return true; });
        return box;
    }

    /** Диалог со всеми возможностями устройства. */
    public static void showDetails(Context ctx, HomedClient client, Model.Device dev) {
        if (dev == null) return;
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(ctx, 4), Ui.dp(ctx, 4), Ui.dp(ctx, 4), Ui.dp(ctx, 4));
        boolean any = false;
        for (Model.DeviceEndpoint ep : dev.endpoints.values()) {
            for (String expose : ep.exposes) {
                List<String> props = Model.exposeProperties(expose, ep.options);
                if (props.isEmpty()) props.add(expose);
                for (String prop : props) {
                    View r = Controls.row(ctx, client, dev, ep.id, expose, prop, null);
                    if (r == null) continue;
                    if (any) {
                        View line = new View(ctx);
                        line.setBackgroundColor(0xFF232B36);
                        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 1);
                        lp.leftMargin = Ui.dp(ctx, 12);
                        lp.rightMargin = Ui.dp(ctx, 12);
                        box.addView(line, lp);
                    }
                    box.addView(r, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    any = true;
                }
            }
        }
        if (!any) {
            TextView t = Ui.tv(ctx, "Нет доступных возможностей", 14, Ui.MUTED, false);
            t.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 16), Ui.dp(ctx, 12), Ui.dp(ctx, 16));
            box.addView(t);
        }
        ScrollView sv = new ScrollView(ctx);
        sv.addView(box);
        new AlertDialog.Builder(ctx)
                .setTitle(dev.name)
                .setView(sv)
                .setPositiveButton("Закрыть", null)
                .show();
    }
}
