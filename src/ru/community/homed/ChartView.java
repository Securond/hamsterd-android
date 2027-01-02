package ru.community.homed;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * График рекордера (Canvas) в духе веб-интерфейса HOMEd: одна или несколько серий
 * (режимы блока combined/overlay) на общей оси времени, деления Y с подписями и единицей,
 * несколько меток времени по X, сетка, ступенчатая линия без заливки,
 * тап/ведение — вертикальная линия, точки серий и подсказка со значениями всех серий.
 */
public class ChartView extends View {
    /** Палитра серий — как paletteColor() в homed-web. */
    public static final int[] PALETTE = {
            0xFF36A2EB, 0xFFFF6384, 0xFF4BC0C0, 0xFFFF9F40, 0xFF9966FF, 0xFFFFCD56, 0xFFC9CBCF
    };

    /** Описание серии мульти-графика. */
    public static class Def {
        public String key, name = "", unit = "";
        public int color = Ui.ACCENT;
        public boolean text;
    }

    private static class Ser {
        String key = "", name = "", unit = "";
        long[] xs = new long[0];
        double[] ys = new double[0];
        boolean text;
        boolean step = true;
        boolean loaded;
        int color = PALETTE[0];   // одиночный график — тем же голубым, что и первая серия парного
    }

    private final List<Ser> series = new ArrayList<>();
    private boolean overlay = false;    // true: каждая серия на своей шкале; false: общая шкала по единицам
    private boolean loading;
    private String emptyText = "Нет данных за выбранный период";
    private boolean interactive = false;
    private boolean drawBackground = true;
    private long selT = Long.MIN_VALUE;
    private SelCb selCb;
    /** Автоскрытие подсказки: через 5 с после последнего касания графика. */
    private static final long HIDE_SEL_MS = 5000L;
    private final Runnable hideSel = new Runnable() {
        @Override public void run() {
            if (selT == Long.MIN_VALUE) return;
            selT = Long.MIN_VALUE;
            if (selCb != null) selCb.onSelect(Long.MIN_VALUE);
            invalidate();
        }
    };
    private long rangeT0 = Long.MIN_VALUE, rangeT1 = Long.MIN_VALUE;

    /** Уведомление о выбранном времени (чтобы выбор пережил перестройку вьюхи). */
    public interface SelCb { void onSelect(long t); }

    public void setSelCb(SelCb cb) { selCb = cb; }

    public void setSelection(long t) {
        setSelection(t, HIDE_SEL_MS);
    }

    /** Выбрать точку и скрыть подсказку через remainingMs (миллисекунды от «сейчас»). */
    public void setSelection(long t, long remainingMs) {
        removeCallbacks(hideSel);
        selT = t <= 0 ? Long.MIN_VALUE : t;
        if (selT != Long.MIN_VALUE) postDelayed(hideSel, Math.max(0L, remainingMs));
        invalidate();
    }

    // геометрия последней отрисовки (для попадания пальцем)
    private float gPadL, gPadT, gPlotW, gPlotH;
    private long gT0, gT1;

    private final Paint pLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pGrid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pGridV = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pCross = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pReadBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pReadText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pDot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;
    private SimpleDateFormat fmt;
    private SimpleDateFormat fmtLong;
    private boolean longRange;

    public ChartView(Context ctx) {
        super(ctx);
        d = ctx.getResources().getDisplayMetrics().density;
        pLine.setColor(Ui.ACCENT);
        pLine.setStrokeWidth(1.4f * d);
        pLine.setStyle(Paint.Style.STROKE);
        pLine.setStrokeJoin(Paint.Join.ROUND);
        pLine.setStrokeCap(Paint.Cap.ROUND);
        pGrid.setColor(0xFF242C38);
        pGrid.setStrokeWidth(1f * d);
        pGridV.setColor(0xFF1C232D);
        pGridV.setStrokeWidth(1f * d);
        pText.setColor(Ui.MUTED);
        pText.setTextSize(10.5f * d);
        pCross.setColor(0xFF6E7F96);
        pCross.setStrokeWidth(1.2f * d);
        pCross.setStyle(Paint.Style.STROKE);
        pReadBg.setColor(0xE60E141B);
        pReadBg.setStyle(Paint.Style.FILL);
        pReadText.setColor(Ui.TEXT);
        pReadText.setTextSize(12.5f * d);
        pReadText.setAntiAlias(true);
        pDot.setColor(Ui.ACCENT);
        pDot.setStyle(Paint.Style.FILL);
        pBg.setColor(Ui.CARD);
        fmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        fmtLong = new SimpleDateFormat("dd.MM HH:mm", Locale.getDefault());
        series.add(new Ser());
    }

    // ------------------------------------------------------------------ данные

    /** Одна серия (обычный график). */
    public void setData(long[] xs, double[] ys, boolean textData) {
        setData(xs, ys, textData, textData);
    }

    public void setData(long[] xs, double[] ys, boolean textData, boolean stepData) {
        Ser s = series.size() == 1 ? series.get(0) : null;
        if (s == null) {
            series.clear();
            s = new Ser();
            series.add(s);
        }
        s.xs = xs == null ? new long[0] : xs;
        s.ys = ys == null ? new double[0] : ys;
        s.text = textData;
        s.step = textData || stepData;
        s.loaded = true;
        loading = false;
        invalidate();
    }

    /** Настроить несколько серий (combined/overlay). Данные — через putData(). */
    public void configure(List<Def> defs) {
        series.clear();
        if (defs != null) {
            for (Def df : defs) {
                Ser s = new Ser();
                s.key = df.key == null ? "" : df.key;
                s.name = df.name == null ? "" : df.name;
                s.unit = df.unit == null ? "" : df.unit;
                s.color = df.color;
                s.text = df.text;
                series.add(s);
            }
        }
        if (series.isEmpty()) series.add(new Ser());
        selT = Long.MIN_VALUE;
        loading = false;
        invalidate();
    }

    public void putData(String key, long[] xs, double[] ys, boolean textData, boolean stepData) {
        for (Ser s : series) {
            if (s.key.equals(key == null ? "" : key)) {
                s.xs = xs == null ? new long[0] : xs;
                s.ys = ys == null ? new double[0] : ys;
                s.text = textData;
                s.step = textData || stepData;
                s.loaded = true;
                loading = false;
                invalidate();
                return;
            }
        }
    }

    public void setOverlay(boolean on) {
        overlay = on;
        invalidate();
    }

    public void setLoading() {
        loading = true;
        for (Ser s : series) {
            s.loaded = false;
            s.xs = new long[0];
            s.ys = new double[0];
        }
        invalidate();
    }

    /** Ответа нет (таймаут/пусто): показать «нет данных». */
    public void setEmpty() {
        loading = false;
        for (Ser s : series) {
            s.loaded = true;
            s.xs = new long[0];
            s.ys = new double[0];
        }
        invalidate();
    }

    public void setUnit(String unit) {
        series.get(0).unit = unit == null ? "" : unit;
    }

    public void setInteractive(boolean on) {
        this.interactive = on;
    }

    public void setDrawBackground(boolean on) {
        this.drawBackground = on;
    }

    public void clearSelection() {
        removeCallbacks(hideSel);
        selT = Long.MIN_VALUE;
        if (selCb != null) selCb.onSelect(Long.MIN_VALUE);
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(hideSel);
        super.onDetachedFromWindow();
    }

    /** Диапазон времени графика (ось X всегда [fromMs, toMs] — все серии синхронны по времени). */
    public void setRange(long fromMs, long toMs) {
        rangeT0 = fromMs;
        rangeT1 = toMs;
        long span = toMs - fromMs;
        longRange = span > 20L * 3600 * 1000;
        if (span > 2L * 86400 * 1000) fmt = new SimpleDateFormat("dd.MM", Locale.getDefault());
        else fmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
    }

    // ------------------------------------------------------------------ ввод

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!interactive || gPlotW <= 0 || !anyPoints()) return false;
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
            pickAt(e.getX());
            // подсказка живёт 5 с после последнего касания
            removeCallbacks(hideSel);
            postDelayed(hideSel, HIDE_SEL_MS);
            return true;
        }
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            return true;
        }
        return super.onTouchEvent(e);
    }

    private boolean anyPoints() {
        for (Ser s : series) if (s.xs.length > 0) return true;
        return false;
    }

    private void pickAt(float x) {
        float fx = (x - gPadL) / gPlotW;
        if (fx < 0) fx = 0;
        if (fx > 1) fx = 1;
        long t = gT0 + (long) ((gT1 - gT0) * (double) fx);
        // ближайшая по времени точка среди всех серий — выбор синхронный для всех графиков
        long best = Long.MIN_VALUE, bestD = Long.MAX_VALUE;
        for (Ser s : series) {
            if (s.xs.length == 0) continue;
            int i = lowerBound(s.xs, t);
            for (int k = Math.max(0, i - 1); k <= Math.min(s.xs.length - 1, i); k++) {
                long dist = Math.abs(s.xs[k] - t);
                if (dist < bestD) { bestD = dist; best = s.xs[k]; }
            }
        }
        if (best == Long.MIN_VALUE) return;
        if (best != selT) {
            selT = best;
            if (selCb != null) selCb.onSelect(selT);
            invalidate();
        }
    }

    private static int lowerBound(long[] a, long t) {
        int lo = 0, hi = a.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (a[mid] < t) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    /** Индекс значения серии на момент t: последняя точка не позже t (если раньше всех — первая). */
    private static int valueIndexAt(Ser s, long t) {
        if (s.xs.length == 0) return -1;
        int i = lowerBound(s.xs, t + 1) - 1;
        if (i < 0) i = 0;
        return i;
    }

    /** «Красивый» шаг для числовой оси (1/2/2.5/5/10 × 10^n). */
    private static double niceStep(double range, int target) {
        if (range <= 0 || Double.isNaN(range) || Double.isInfinite(range)) return 1;
        double raw = range / Math.max(1, target);
        double mag = Math.pow(10, Math.floor(Math.log10(raw)));
        double norm = raw / mag;
        double step;
        if (norm <= 1) step = 1;
        else if (norm <= 2) step = 2;
        else if (norm <= 2.5) step = 2.5;
        else if (norm <= 5) step = 5;
        else step = 10;
        return step * mag;
    }

    /** «Красивый» шаг для времени (мс), чтобы было ~4-6 меток. */
    private static long niceTimeStep(long spanMs, int target) {
        long[] cand = {
                60_000L, 120_000L, 300_000L, 600_000L, 900_000L, 1_800_000L,
                3_600_000L, 7_200_000L, 10_800_000L, 21_600_000L, 43_200_000L,
                86_400_000L, 172_800_000L, 604_800_000L, 1_209_600_000L, 2_592_000_000L
        };
        for (long s : cand) {
            if (spanMs / s <= target) return s;
        }
        return cand[cand.length - 1];
    }

    private String yLabel(double v, double stepY, boolean text) {
        if (text) return v >= 0.5 ? "да" : "нет";
        if (stepY >= 1) {
            if (Math.abs(v - Math.rint(v)) < 1e-9) return String.valueOf((long) Math.rint(v));
            return String.format(Locale.US, "%.1f", v);
        }
        int dec = (int) Math.min(3, Math.ceil(-Math.log10(stepY)));
        return String.format(Locale.US, "%." + dec + "f", v);
    }

    // ------------------------------------------------------------------ отрисовка

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (drawBackground) {
            c.drawRoundRect(new RectF(0, 0, w, h), 14 * d, 14 * d, pBg);
        }
        if (!anyPoints()) {
            boolean anyLoaded = false;
            for (Ser s : series) if (s.loaded) anyLoaded = true;
            pText.setTextAlign(Paint.Align.CENTER);
            c.drawText((loading && !anyLoaded) ? "загрузка…" : emptyText, w / 2f, h / 2f, pText);
            return;
        }

        int n = series.size();
        // группы осей: overlay — у каждой серии своя; combined — общая у серий с одной единицей
        int[] gid = new int[n];
        Map<String, Integer> gmap = new LinkedHashMap<>();
        int ng = 0;
        for (int i = 0; i < n; i++) {
            Ser s = series.get(i);
            String gk = overlay ? ("#" + i) : ("u:" + s.unit);
            Integer g = gmap.get(gk);
            if (g == null) { g = ng++; gmap.put(gk, g); }
            gid[i] = g;
        }
        double[] gMin = new double[ng], gMax = new double[ng];
        java.util.Arrays.fill(gMin, Double.MAX_VALUE);
        java.util.Arrays.fill(gMax, -Double.MAX_VALUE);
        int[] gColor = new int[ng];
        String[] gUnit = new String[ng];
        boolean[] gText = new boolean[ng];
        java.util.Arrays.fill(gText, true);
        for (int i = 0; i < n; i++) {
            Ser s = series.get(i);
            int g = gid[i];
            if (gColor[g] == 0) { gColor[g] = s.color; gUnit[g] = s.unit; }
            if (!s.text) gText[g] = false;
            for (double y : s.ys) {
                if (y < gMin[g]) gMin[g] = y;
                if (y > gMax[g]) gMax[g] = y;
            }
        }
        double[] gStep = new double[ng], gY0 = new double[ng], gY1 = new double[ng];
        int[] gNy = new int[ng];
        String[][] gLabels = new String[ng][];
        float[] gLabelW = new float[ng];
        for (int g = 0; g < ng; g++) {
            double mn = gMin[g], mx = gMax[g];
            if (mn == Double.MAX_VALUE) { mn = 0; mx = 1; }
            if (gText[g]) { mn = 0; mx = 1; }
            if (mn == mx) { mn -= 1; mx += 1; }
            double st = niceStep(mx - mn, 5);
            double y0 = Math.floor(mn / st + 1e-9) * st;
            double y1 = Math.ceil(mx / st - 1e-9) * st;
            if (y1 <= y0) y1 = y0 + st;
            int ny = (int) Math.round((y1 - y0) / st) + 1;
            if (ny < 2) { ny = 2; y1 = y0 + st; }
            if (ny > 12) ny = 12;
            gStep[g] = st;
            gY0[g] = y0;
            gY1[g] = y1;
            gNy[g] = ny;
            String[] labels = new String[ny];
            float maxW = 0;
            String unit = gUnit[g] == null ? "" : gUnit[g];
            for (int i = 0; i < ny; i++) {
                double v = y0 + st * i;
                String s = yLabel(v, st, gText[g]);
                if (i == ny - 1 && !gText[g] && !unit.isEmpty()) s = s + " " + unit;
                labels[i] = s;
                float tw = pText.measureText(s);
                if (tw > maxW) maxW = tw;
            }
            gLabels[g] = labels;
            gLabelW[g] = maxW;
        }

        float padL = Math.max(8 * d, gLabelW[0] + 8 * d);
        float padR = 10 * d;
        if (ng > 1 && gLabelW[1] > 0) padR = Math.max(10 * d, gLabelW[1] + 8 * d);
        float padT = 8 * d, padB = 20 * d;
        float plotW = w - padL - padR;
        float plotH = h - padT - padB;
        if (plotW <= 0 || plotH <= 0) return;

        long t0, t1;
        if (rangeT0 != Long.MIN_VALUE && rangeT1 > rangeT0) {
            t0 = rangeT0;
            t1 = rangeT1;
        } else {
            t0 = Long.MAX_VALUE;
            t1 = Long.MIN_VALUE;
            for (Ser s : series) {
                if (s.xs.length == 0) continue;
                if (s.xs[0] < t0) t0 = s.xs[0];
                long e = s.xs[s.xs.length - 1];
                if (e > t1) t1 = e;
            }
            if (t1 <= t0) t1 = t0 + 1;
        }

        gPadL = padL;
        gPadT = padT;
        gPlotW = plotW;
        gPlotH = plotH;
        gT0 = t0;
        gT1 = t1;

        float baseY = padT + plotH;

        // горизонтальная сетка + подписи Y (левая ось — группа 0)
        pText.setTextAlign(Paint.Align.RIGHT);
        for (int i = 0; i < gNy[0]; i++) {
            double v = gY0[0] + gStep[0] * i;
            float y = padT + plotH * (float) (1 - (v - gY0[0]) / (gY1[0] - gY0[0]));
            c.drawLine(padL, y, w - padR, y, pGrid);
            c.drawText(gLabels[0][i], padL - 5 * d, y + 3.6f * d, pText);
        }
        // правая ось (группа 1) — своим цветом
        if (ng > 1) {
            pText.setTextAlign(Paint.Align.LEFT);
            pText.setColor(gColor[1]);
            for (int i = 0; i < gNy[1]; i++) {
                double v = gY0[1] + gStep[1] * i;
                float y = padT + plotH * (float) (1 - (v - gY0[1]) / (gY1[1] - gY0[1]));
                c.drawText(gLabels[1][i], w - padR + 5 * d, y + 3.6f * d, pText);
            }
            pText.setColor(Ui.MUTED);
        }

        // вертикальная сетка + подписи X
        long span = t1 - t0;
        long stepX = niceTimeStep(span, 5);
        boolean dateFmt = stepX >= 86_400_000L;
        SimpleDateFormat fX = new SimpleDateFormat(dateFmt ? "dd.MM" : "HH:mm", Locale.getDefault());
        pText.setTextAlign(Paint.Align.CENTER);
        long first = (long) Math.ceil((double) t0 / stepX) * stepX;
        for (long tt = first; tt <= t1; tt += stepX) {
            float x = padL + plotW * (float) ((double) (tt - t0) / (t1 - t0));
            if (x < padL + 14 * d || x > w - padR - 14 * d) continue;
            c.drawLine(x, padT, x, baseY, pGridV);
            c.drawText(fX.format(new Date(tt)), x, h - 5 * d, pText);
        }

        // линии серий (ступенчатые для сырых данных, без заливки) — в пределах поля графика
        c.save();
        c.clipRect(padL, padT, w - padR, baseY);
        for (int i = 0; i < n; i++) {
            Ser s = series.get(i);
            if (s.xs.length == 0) continue;
            int g = gid[i];
            double ys = gY1[g] - gY0[g];
            if (ys <= 0) ys = 1;
            pLine.setColor(s.color);
            // одиночный график — линия тоньше, как у парных (у плотных сырых данных она иначе выглядит толстой)
            pLine.setStrokeWidth((n == 1 ? 1.0f : 1.4f) * d);
            Path path = new Path();
            for (int k = 0; k < s.xs.length; k++) {
                float x = padL + plotW * (float) ((double) (s.xs[k] - t0) / (t1 - t0));
                float y = padT + plotH * (1f - (float) ((s.ys[k] - gY0[g]) / ys));
                if (k == 0) {
                    path.moveTo(x, y);
                } else if (s.step) {
                    float py = padT + plotH * (1f - (float) ((s.ys[k - 1] - gY0[g]) / ys));
                    path.lineTo(x, py);
                    path.lineTo(x, y);
                } else {
                    path.lineTo(x, y);
                }
            }
            c.drawPath(path, pLine);
        }

        // выбранное время (тап/палец): крест и точки всех серий
        if (selT != Long.MIN_VALUE && selT >= t0 && selT <= t1) {
            float x = padL + plotW * (float) ((double) (selT - t0) / (t1 - t0));
            c.drawLine(x, padT, x, baseY, pCross);
            for (int i = 0; i < n; i++) {
                Ser s = series.get(i);
                int k = valueIndexAt(s, selT);
                if (k < 0) continue;
                int g = gid[i];
                double ys = gY1[g] - gY0[g];
                if (ys <= 0) ys = 1;
                float y = padT + plotH * (1f - (float) ((s.ys[k] - gY0[g]) / ys));
                pDot.setColor(s.color);
                c.drawCircle(x, y, 3.4f * d, pDot);
                c.drawCircle(x, y, 1.6f * d, pBg);
            }
        }
        c.restore();

        if (selT != Long.MIN_VALUE && selT >= t0 && selT <= t1) {
            drawTooltip(c, w, padL, padR, padT, dateFmt);
        }
    }

    private void drawTooltip(Canvas c, int w, float padL, float padR, float padT, boolean dateFmt) {
        String when = (longRange || dateFmt) ? fmtLong.format(new Date(selT)) : fmt.format(new Date(selT));
        int n = series.size();
        if (n <= 1) {
            Ser s = series.get(0);
            int i = valueIndexAt(s, selT);
            if (i < 0) return;
            String val = s.text ? (s.ys[i] > 0.5 ? "да" : "нет")
                    : (fmtNum(s.ys[i]) + (s.unit == null || s.unit.isEmpty() ? "" : " " + s.unit));
            String label = when + "  ·  " + val;
            float tw = pReadText.measureText(label);
            float bw = tw + 18 * d, bh = 22 * d;
            float bx = (w - bw) / 2f;
            if (bx < padL) bx = padL;
            if (bx + bw > w - padR) bx = w - padR - bw;
            float by = padT + 2 * d;
            c.drawRoundRect(new RectF(bx, by, bx + bw, by + bh), 11 * d, 11 * d, pReadBg);
            c.drawText(label, bx + 9 * d, by + 15.5f * d, pReadText);
            return;
        }
        // мульти-серия: время + строка на каждую серию (точка цветом серии)
        int lines = 1;
        String[] texts = new String[n];
        int[] cols = new int[n];
        int[] idxs = new int[n];
        for (int i = 0; i < n; i++) {
            Ser s = series.get(i);
            idxs[i] = valueIndexAt(s, selT);
            if (idxs[i] < 0) continue;
            String val = s.text ? (s.ys[idxs[i]] > 0.5 ? "да" : "нет")
                    : (fmtNum(s.ys[idxs[i]]) + (s.unit == null || s.unit.isEmpty() ? "" : " " + s.unit));
            String nm = s.name == null || s.name.isEmpty() ? "" : s.name + ": ";
            texts[i] = nm + val;
            cols[i] = s.color;
            lines++;
        }
        float lineH = 17f * d;
        float maxW = pReadText.measureText(when);
        float dotW = 8 * d, gapW = 5 * d;
        for (int i = 0; i < n; i++) {
            if (texts[i] == null) continue;
            float tw = dotW + gapW + pReadText.measureText(texts[i]);
            if (tw > maxW) maxW = tw;
        }
        float bw = maxW + 20 * d, bh = 9 * d + lines * lineH;
        float bx = (w - bw) / 2f;
        if (bx < padL) bx = padL;
        if (bx + bw > w - padR) bx = w - padR - bw;
        float by = padT + 2 * d;
        c.drawRoundRect(new RectF(bx, by, bx + bw, by + bh), 11 * d, 11 * d, pReadBg);
        float ty = by + 15f * d;
        c.drawText(when, bx + 10 * d, ty, pReadText);
        for (int i = 0; i < n; i++) {
            if (texts[i] == null) continue;
            ty += lineH;
            pDot.setColor(cols[i]);
            c.drawCircle(bx + 13 * d, ty - 4f * d, 3.2f * d, pDot);
            c.drawText(texts[i], bx + 13 * d + dotW + gapW, ty, pReadText);
        }
    }

    private static String fmtNum(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.005) return String.valueOf((long) Math.round(v));
        String s = String.format(Locale.US, "%.2f", v);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }
}
