package ru.community.homed;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Маленький график-спарклайн внутри плитки (без осей). */
public class MiniChartView extends View {
    private long[] xs = new long[0];
    private double[] ys = new double[0];
    private boolean step;

    private final Paint pLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float d;

    public MiniChartView(Context ctx) {
        super(ctx);
        d = ctx.getResources().getDisplayMetrics().density;
        pLine.setColor(Ui.ACCENT);
        pLine.setStrokeWidth(1.1f * d);
        pLine.setStyle(Paint.Style.STROKE);
        pLine.setStrokeJoin(Paint.Join.ROUND);
        pLine.setStrokeCap(Paint.Cap.ROUND);
        pFill.setColor(0x2235B8A6);
        pFill.setStyle(Paint.Style.FILL);
    }

    public void setData(long[] x, double[] y, boolean step) {
        xs = x == null ? new long[0] : x;
        ys = y == null ? new double[0] : y;
        this.step = step;
        invalidate();
    }

    public boolean hasData() { return xs.length > 0; }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (xs.length == 0 || w <= 2 || h <= 2) return;
        float pad = 2 * d;
        float pw = w - 2 * pad, ph = h - 2 * pad;
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (double y : ys) { if (y < min) min = y; if (y > max) max = y; }
        if (min == max) { min -= 1; max += 1; }
        long t0 = xs[0], t1 = xs[xs.length - 1];
        if (t1 <= t0) t1 = t0 + 1;

        Path path = new Path();
        Path fill = new Path();
        float base = pad + ph;
        for (int i = 0; i < xs.length; i++) {
            float x = pad + pw * (float) ((double) (xs[i] - t0) / (t1 - t0));
            float y = pad + ph * (1f - (float) ((ys[i] - min) / (max - min)));
            if (i == 0) {
                path.moveTo(x, y);
                fill.moveTo(x, base);
                fill.lineTo(x, y);
            } else if (step) {
                float px = pad + pw * (float) ((double) (xs[i - 1] - t0) / (t1 - t0));
                float py = pad + ph * (1f - (float) ((ys[i - 1] - min) / (max - min)));
                path.lineTo(x, py);
                path.lineTo(x, y);
                fill.lineTo(x, py);
                fill.lineTo(x, y);
            } else {
                path.lineTo(x, y);
                fill.lineTo(x, y);
            }
        }
        fill.lineTo(pad + pw, base);
        fill.close();
        c.drawPath(fill, pFill);
        c.drawPath(path, pLine);
    }
}
