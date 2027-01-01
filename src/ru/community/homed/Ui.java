package ru.community.homed;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/** Вспомогательные вещи для программного UI и форматирования значений. */
public class Ui {
    public static final int BG = 0xFF0F1216;
    public static final int CARD = 0xFF1A2029;
    public static final int CARD2 = 0xFF232B36;
    public static final int TEXT = 0xFFE7EBF1;
    public static final int MUTED = 0xFF8A94A6;
    public static final int ACCENT = 0xFF35B8A6;
    public static final int GREEN = 0xFF4CAF50;
    public static final int RED = 0xFFE05555;
    public static final int YELLOW = 0xFFE0A030;
    public static final int FIELD = 0xFF222A34;

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    /** Декодирует HTML-сущности (&#9925;, &#x1F6CB;, &amp; и т.п.) — HOMEd хранит эмодзи в названиях так. */
    public static String decodeHtml(String s) {
        if (s == null || s.indexOf('&') < 0) return s;
        try {
            String out = s;
            // десятичные и hex
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("&#(x?[0-9a-fA-F]+);").matcher(out);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                String g = m.group(1);
                int cp;
                try {
                    cp = g.startsWith("x") || g.startsWith("X") ? Integer.parseInt(g.substring(1), 16) : Integer.parseInt(g);
                } catch (Exception e) { cp = -1; }
                if (cp > 0 && Character.isValidCodePoint(cp)) m.appendReplacement(sb, new String(Character.toChars(cp)));
                else m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(m.group(0)));
            }
            m.appendTail(sb);
            out = sb.toString();
            out = out.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                    .replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'");
            return out;
        } catch (Exception e) {
            return s;
        }
    }

    public static TextView tv(Context c, String text, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(decodeHtml(text));
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setIncludeFontPadding(false);
        return t;
    }

    public static GradientDrawable bg(int color, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable bgStroke(int color, int strokeColor, float radiusDp, int strokeDp, Context c) {
        GradientDrawable g = bg(color, radiusDp, c);
        g.setStroke(dp(c, strokeDp), strokeColor);
        return g;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static LinearLayout.LayoutParams lpMargins(int w, int h, float weight, int l, int t, int r, int b, Context c) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        return p;
    }

    public static View spacer(Context c, int hDp) {
        View v = new View(c);
        v.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, hDp)));
        return v;
    }

    public static View vline(Context c, int hDp, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        v.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, hDp)));
        return v;
    }

    /** Форматирование значения свойства. */
    public static String formatValue(Object v, JSONObject option, boolean onOff) {
        if (v == null || v == JSONObject.NULL) return "—";
        if (v instanceof Boolean) {
            boolean b = (Boolean) v;
            if (onOff) return b ? "вкл" : "выкл";
            return b ? "да" : "нет";
        }
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            int round = -1;
            if (option != null && option.has("round")) {
                try { round = option.optInt("round", -1); } catch (Exception ignored) { }
            }
            String s;
            if (round >= 0 && round <= 4) {
                s = String.format(Locale.US, "%." + round + "f", d);
            } else if (d == Math.rint(d) && Math.abs(d) < 1e12) {
                s = String.valueOf((long) d);
            } else {
                s = String.format(Locale.US, "%.2f", d);
            }
            String unit = option != null ? option.optString("unit", "") : "";
            return unit.isEmpty() ? s : s + " " + unit;
        }
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            if (a.length() == 3) {
                return String.format(Locale.US, "#%02X%02X%02X",
                        a.optInt(0), a.optInt(1), a.optInt(2));
            }
            return a.toString();
        }
        return String.valueOf(v);
    }

    private static final String[][] KNOWN = {
            {"temperature", "Температура"}, {"humidity", "Влажность"}, {"battery", "Батарея"},
            {"linkQuality", "Качество связи"}, {"status", "Состояние"}, {"level", "Яркость"},
            {"colorTemperature", "Температура цвета"}, {"color", "Цвет"}, {"colorMode", "Режим цвета"},
            {"power", "Мощность"}, {"voltage", "Напряжение"}, {"current", "Ток"}, {"energy", "Энергия"},
            {"action", "Действие"}, {"position", "Положение"}, {"cover", "Штора"},
            {"targetTemperature", "Целевая темп."}, {"systemMode", "Режим"}, {"operationMode", "Режим работы"},
            {"fanMode", "Вентилятор"}, {"swingMode", "Обдув"}, {"heatMode", "Нагрев"}, {"running", "Работа"},
            {"temperatureOffset", "Смещение темп."}, {"humidityOffset", "Смещение влажн."},
            {"readInterval", "Интервал чтения"}, {"enableDisplay", "Дисплей"}, {"showSmiley", "Смайлик"},
            {"powerOnStatus", "Вкл. после питания"}, {"indicatorMode", "Индикатор"}, {"childLock", "Блокировка"},
            {"voltageLow", "Низкое напряжение"}, {"voltageHigh", "Высокое напряжение"},
            {"voltageProtectionLow", "Защита U низ"}, {"voltageProtectionHigh", "Защита U верх"},
            {"currentThreshold", "Порог тока"}, {"currentProtection", "Защита тока"},
            {"switchType", "Тип выключателя"}, {"sensitivity", "Чувствительность"}, {"mute", "Без звука"},
            {"volume", "Громкость"}, {"input", "Вход"}, {"cover_1", "Штора"}, {"nightMode", "Ночной режим"},
    };

    /** Значок для свойства устройства (плитка-устройство). */
    public static String glyph(String property) {
        String mn = Model.metaName(property);
        switch (mn) {
            case "temperature": return "🌡";
            case "humidity": return "💧";
            case "battery": return "🔋";
            case "power": case "energy": return "⚡";
            case "voltage": return "≋";
            case "current": return "🔌";
            case "linkQuality": return "📶";
            case "action": return "👆";
            case "level": return "🔆";
            case "colorTemperature": case "color": return "🎨";
            case "position": return "📏";
            case "cover": return "🪟";
            case "childLock": return "🔒";
            case "indicatorMode": return "💡";
            case "powerOnStatus": return "🔌";
            case "voltageLow": case "voltageHigh": return "≋";
            case "voltageProtectionLow": case "voltageProtectionHigh": return "🛡";
            case "currentThreshold": case "currentProtection": return "🔌";
            case "powerThreshold": case "powerProtection": return "⚡";
            case "temperatureThreshold": case "temperatureProtection": return "🌡";
            case "enableDisplay": return "🖥";
            case "showSmiley": return "🙂";
            case "readInterval": return "⏱";
            case "switchType": return "⏻";
            default: return "";
        }
    }

    /** Короткое имя свойства для компактных строк плитки-устройства. */
    public static String shortName(String property) {
        String mn = Model.metaName(property);
        switch (mn) {
            case "voltageLow": return "Нижний U";
            case "voltageHigh": return "Верхний U";
            case "voltageProtectionLow": return "Защита U↓";
            case "voltageProtectionHigh": return "Защита U↑";
            case "currentThreshold": return "Порог I";
            case "currentProtection": return "Защита I";
            case "powerThreshold": return "Порог P";
            case "powerProtection": return "Защита P";
            case "temperatureThreshold": return "Порог T";
            case "temperatureProtection": return "Защита T";
            case "powerOnStatus": return "Питание";
            case "indicatorMode": return "Индикатор";
            case "childLock": return "Блокировка";
            case "switchType": return "Тип";
            case "linkQuality": return "Связь";
            case "temperatureOffset": return "Смещение T";
            case "humidityOffset": return "Смещение H";
            case "readInterval": return "Интервал";
            case "enableDisplay": return "Экран";
            case "showSmiley": return "Смайлик";
            default: return prettyName(property);
        }
    }

    /** Человекочитаемое имя свойства. */
    public static String prettyName(String property) {
        String mn = Model.metaName(property);
        String mid = Model.metaId(property);
        for (String[] k : KNOWN) {
            if (k[0].equals(mn)) {
                return mid != null ? k[1] + " " + mid : k[1];
            }
        }
        String[] parts = mn.replaceAll("([A-Z])", " $1").toLowerCase(Locale.US).split(" ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].isEmpty()) continue;
            if (i > 0) sb.append(' ');
            sb.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));
        }
        String s = sb.length() > 0 ? sb.toString() : property;
        return mid != null ? s + " " + mid : s;
    }

    public static String statusText(int state) {
        switch (state) {
            case HomedClient.ST_CONNECTED: return "подключено";
            case HomedClient.ST_CONNECTING: return "подключение…";
            case HomedClient.ST_AUTH_FAILED: return "ошибка входа";
            default: return "отключено";
        }
    }

    public static int statusColor(int state) {
        switch (state) {
            case HomedClient.ST_CONNECTED: return GREEN;
            case HomedClient.ST_CONNECTING: return YELLOW;
            case HomedClient.ST_AUTH_FAILED: return RED;
            default: return MUTED;
        }
    }
}
