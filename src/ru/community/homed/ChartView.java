package ru.community.homed;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Линейный график рекордера (Canvas) в духе веб-интерфейса HOMEd:
 * деления оси Y с подписями и единицей, несколько меток времени по X, сетка,
 * ступенчатая линия без заливки, тап/ведение — вертикальная линия, точка и подсказка.
 */
public class ChartView extends View {
    private long[] xs = new long[0];
    private double[] ys = new double[0];
    private boolean step = true;       // ступенчатый график (дискретные/сырые данные)
    private boolean textData;
    private boolean loading;
    private String emptyText = "Нет данных за выбранный период";
    private String unit = "";
    private boolean interactive = false;
    private boolean drawBackground = true;
    private int selIdx = -1;
    private SelCb selCb;

    /** Уведомление о выбранной точке (чтобы выбор пережил перестройку вьюхи). */
    public interface SelCb { void onSelect(int idx); }

    public void setSelCb(SelCb cb) { selCb = cb; }

    public void setSelection(int idx) {
        selIdx = idx;
        invalidate();
    }

    // геометрия последней отрисовки (для попадания пальцем)
    private float gPadL, gPadT, gPlotW, gPlotH;
    private long gT0, gT1;
    private double gMin, gMax;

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
    }

    public void setData(long[] xs, double[] ys, boolean textData) {
        setData(xs, ys, textData, textData);
    }

    public void setData(long[] xs, double[] ys, boolean textData, boolean stepData) {
        this.xs = xs == null ? new long[0] : xs;
        this.ys = ys == null ? new double[0] : ys;
        this.textData = textData;
        this.loading = false;
        this.step = textData || stepData;
        if (selIdx >= this.xs.length) selIdx = -1;
        invalidate();
    }

    public void setLoading() {
        loading = true;
        invalidate();
    }

    public void setUnit(String unit) {
        this.unit = unit == null ? "" : unit;
    }

    public void setInteractive(boolean on) {
        this.interactive = on;
    }

    public void setDrawBackground(boolean on) {
        this.drawBackground = on;
    }

    public void clearSelection() {
        selIdx = -1;
        if (selCb != null) selCb.onSelect(-1);
        invalidate();
    }

    public void setRange(long fromMs, long toMs) {
        long span = toMs - fromMs;
        longRange = span > 20L * 3600 * 1000;
        if (span > 2L * 86400 * 1000) fmt = new SimpleDateFormat("dd.MM", Locale.getDefault());
        else fmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!interactive || xs.length == 0 || gPlotW <= 0) return false;
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
            pickAt(e.getX());
            return true;
        }
        if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            return true;
        }
        return super.onTouchEvent(e);
    }

    private void pickAt(float x) {
        float fx = (x - gPadL) / gPlotW;
        if (fx < 0) fx = 0;
        if (fx > 1) fx = 1;
        long t = gT0 + (long) ((gT1 - gT0) * (double) fx);
        int lo = 0, hi = xs.length - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (xs[mid] < t) lo = mid + 1; else hi = mid;
        }
        int idx = lo;
        if (idx > 0 && Math.abs(xs[idx - 1] - t) < Math.abs(xs[idx] - t)) idx--;
        if (idx != selIdx) {
            selIdx = idx;
            if (selCb != null) selCb.onSelect(selIdx);
            invalidate();
        }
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

    private String yLabel(double v, double stepY) {
        if (textData) return v >= 0.5 ? "да" : "нет";
        if (stepY >= 1) {
            if (Math.abs(v - Math.rint(v)) < 1e-9) return String.valueOf((long) Math.rint(v));
            return String.format(Locale.US, "%.1f", v);
        }
        int dec = (int) Math.min(3, Math.ceil(-Math.log10(stepY)));
        return String.format(Locale.US, "%." + dec + "f", v);
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (drawBackground) {
            c.drawRoundRect(new RectF(0, 0, w, h), 14 * d, 14 * d, pBg);
        }
        if (loading) {
            pText.setTextAlign(Paint.Align.CENTER);
            c.drawText("загрузка…", w / 2f, h / 2f, pText);
            return;
        }
        if (xs.length == 0) {
            pText.setTextAlign(Paint.Align.CENTER);
            c.drawText(emptyText, w / 2f, h / 2f, pText);
            return;
        }

        double minV = Double.MAX_VALUE, maxV = -Double.MAX_VALUE;
        for (double y : ys) {
            if (y < minV) minV = y;
            if (y > maxV) maxV = y;
        }
        if (textData) { minV = 0; maxV = 1; }
        if (minV == maxV) { minV -= 1; maxV += 1; }

        double stepY = niceStep(maxV - minV, 5);
        double y0 = Math.floor(minV / stepY + 1e-9) * stepY;
        double y1 = Math.ceil(maxV / stepY - 1e-9) * stepY;
        if (y1 <= y0) y1 = y0 + stepY;
        int nY = (int) Math.round((y1 - y0) / stepY) + 1;
        if (nY < 2) { nY = 2; y1 = y0 + stepY; }
        if (nY > 12) nY = 12;

        // подписи Y и ширина поля под них
        String[] labels = new String[nY];
        float maxLblW = 0;
        for (int i = 0; i < nY; i++) {
            double v = y0 + stepY * i;
            String s = yLabel(v, stepY);
            if (i == nY - 1 && !unit.isEmpty() && !textData) s = s + " " + unit;
            labels[i] = s;
            float tw = pText.measureText(s);
            if (tw > maxLblW) maxLblW = tw;
        }

        float padL = Math.max(8 * d, maxLblW + 8 * d);
        float padR = 10 * d, padT = 8 * d, padB = 20 * d;
        float plotW = w - padL - padR;
        float plotH = h - padT - padB;
        if (plotW <= 0 || plotH <= 0) return;

        long t0 = xs[0], t1 = xs[xs.length - 1];
        if (t1 <= t0) t1 = t0 + 1;

        gPadL = padL;
        gPadT = padT;
        gPlotW = plotW;
        gPlotH = plotH;
        gT0 = t0;
        gT1 = t1;
        gMin = y0;
        gMax = y1;

        float baseY = padT + plotH;

        // горизонтальная сетка + подписи Y
        pText.setTextAlign(Paint.Align.RIGHT);
        for (int i = 0; i < nY; i++) {
            double v = y0 + stepY * i;
            float y = padT + plotH * (float) (1 - (v - y0) / (y1 - y0));
            c.drawLine(padL, y, w - padR, y, pGrid);
            c.drawText(labels[i], padL - 5 * d, y + 3.6f * d, pText);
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

        // линия (ступенчатая для сырых данных, без заливки)
        Path path = new Path();
        for (int i = 0; i < xs.length; i++) {
            float x = padL + plotW * (float) ((double) (xs[i] - t0) / (t1 - t0));
            float y = padT + plotH * (1f - (float) ((ys[i] - y0) / (y1 - y0)));
            if (i == 0) {
                path.moveTo(x, y);
            } else if (step) {
                float py = padT + plotH * (1f - (float) ((ys[i - 1] - y0) / (y1 - y0)));
                path.lineTo(x, py);
                path.lineTo(x, y);
            } else {
                path.lineTo(x, y);
            }
        }
        c.drawPath(path, pLine);

        // выбранная точка (тап/палец)
        if (selIdx >= 0 && selIdx < xs.length) {
            int i = selIdx;
            float x = padL + plotW * (float) ((double) (xs[i] - t0) / (t1 - t0));
            float y = padT + plotH * (1f - (float) ((ys[i] - y0) / (y1 - y0)));
            c.drawLine(x, padT, x, baseY, pCross);
            c.drawCircle(x, y, 3.4f * d, pDot);
            c.drawCircle(x, y, 1.6f * d, pBg);

            String val = textData ? (ys[i] > 0.5 ? "да" : "нет") : (fmtNum(ys[i]) + (unit.isEmpty() ? "" : " " + unit));
            String when = (longRange || dateFmt) ? fmtLong.format(new Date(xs[i])) : fmt.format(new Date(xs[i]));
            String label = when + "  ·  " + val;
            float tw = pReadText.measureText(label);
            float bw = tw + 18 * d, bh = 22 * d;
            float bx = (w - bw) / 2f;
            if (bx < padL) bx = padL;
            if (bx + bw > w - padR) bx = w - padR - bw;
            float by = padT + 2 * d;
            c.drawRoundRect(new RectF(bx, by, bx + bw, by + bh), 11 * d, 11 * d, pReadBg);
            c.drawText(label, bx + 9 * d, by + 15.5f * d, pReadText);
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
