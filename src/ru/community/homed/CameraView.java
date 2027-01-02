package ru.community.homed;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Вид камеры (плитка дашборда или полноэкранный просмотр): рисует последний полученный кадр.
 * Плитка — кадр заполняет область по центру (обрезка лишнего); полный экран (setFit) — кадр
 * вписывается целиком, двумя пальцами можно увеличить/уменьшить и сдвинуть при увеличении.
 */
public class CameraView extends View {
    private static final float MAX_ZOOM = 6f;
    private static final float DOUBLE_TAP_ZOOM = 2.5f;

    private Bitmap frame;
    private String status = "подключение…";

    private boolean fit = false;        // true — вписывать кадр целиком (полный экран) + зум/сдвиг
    private float zoom = 1f;
    private float tx = 0f, ty = 0f;
    private float lastX, lastY;
    private boolean dragging = false;

    private final Paint pBmp = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pChip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pChipText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final Rect tmpRect = new Rect();

    private ScaleGestureDetector scaleDet;
    private GestureDetector tapDet;

    public CameraView(Context ctx) {
        super(ctx);
        float d = ctx.getResources().getDisplayMetrics().density;
        pText.setColor(Ui.MUTED);
        pText.setTextSize(13 * d);
        pText.setTextAlign(Paint.Align.CENTER);
        pChip.setColor(0xAA000000);
        pChipText.setColor(Ui.TEXT);
        pChipText.setTextSize(11 * d);
        pChipText.setTextAlign(Paint.Align.LEFT);
        setBackgroundColor(0xFF0B0E12);

        scaleDet = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector det) {
                if (!fit) return false;
                float nz = zoom * det.getScaleFactor();
                if (nz < 1f) nz = 1f;
                if (nz > MAX_ZOOM) nz = MAX_ZOOM;
                // масштабируем относительно точки между пальцами
                float fx = det.getFocusX(), fy = det.getFocusY();
                float cx = getWidth() / 2f, cy = getHeight() / 2f;
                float k = nz / zoom;
                tx = fx - cx - (fx - cx - tx) * k;
                ty = fy - cy - (fy - cy - ty) * k;
                zoom = nz;
                clampPan();
                invalidate();
                return true;
            }

            @Override
            public boolean onScaleBegin(ScaleGestureDetector det) {
                return fit;
            }
        });
        tapDet = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (!fit) return false;
                if (zoom > 1.01f) {
                    zoom = 1f;
                    tx = 0f;
                    ty = 0f;
                } else {
                    // увеличение к точке двойного тапа
                    float cx = getWidth() / 2f, cy = getHeight() / 2f;
                    float nz = DOUBLE_TAP_ZOOM;
                    float k = nz / zoom;
                    tx = e.getX() - cx - (e.getX() - cx - tx) * k;
                    ty = e.getY() - cy - (e.getY() - cy - ty) * k;
                    zoom = nz;
                    clampPan();
                }
                invalidate();
                return true;
            }
        });
    }

    /** Текущий зум (для переноса масштаба на живое видео при переключении). */
    public float zoomValue() { return zoom; }
    public float panX() { return tx; }
    public float panY() { return ty; }

    /** Полноэкранный режим: кадр вписывается целиком, поддерживает зум и перетаскивание. */
    public void setFit(boolean f) {
        if (fit == f) return;
        fit = f;
        zoom = 1f;
        tx = 0f;
        ty = 0f;
        invalidate();
    }

    /** Показать новый кадр (статус снимается). */
    public void setFrame(Bitmap bmp) {
        frame = bmp;
        status = null;
        invalidate();
    }

    /** Показать статус-заглушку (если есть последний кадр — поверх него показывается плашкой). */
    public void setStatus(String s) {
        status = s;
        invalidate();
    }

    /** Можно ли сейчас запрашивать кадр: вид прикреплён и реально виден на экране. */
    public boolean isFeedVisible() {
        if (!isAttachedToWindow()) return false;
        if (getWindowVisibility() != VISIBLE || !isShown()) return false;
        return getGlobalVisibleRect(tmpRect) && tmpRect.width() > 0 && tmpRect.height() > 0;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!fit) return super.onTouchEvent(ev);
        scaleDet.onTouchEvent(ev);
        tapDet.onTouchEvent(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = ev.getX();
                lastY = ev.getY();
                dragging = true;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                dragging = false;   // при двух пальцах — только масштаб
                break;
            case MotionEvent.ACTION_MOVE:
                if (dragging && ev.getPointerCount() == 1 && !scaleDet.isInProgress() && zoom > 1.001f) {
                    tx += ev.getX() - lastX;
                    ty += ev.getY() - lastY;
                    lastX = ev.getX();
                    lastY = ev.getY();
                    clampPan();
                    invalidate();
                }
                break;
            case MotionEvent.ACTION_POINTER_UP:
                // остался один палец — продолжаем перетаскивание от него
                {
                    int up = ev.getActionIndex();
                    int keep = up == 0 ? 1 : 0;
                    if (keep < ev.getPointerCount()) {
                        lastX = ev.getX(keep);
                        lastY = ev.getY(keep);
                        dragging = true;
                    }
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                break;
            default:
                break;
        }
        return true;
    }

    /** Не даём сдвинуть кадр за пределы (при zoom=1 сдвиг всегда нулевой). */
    private void clampPan() {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) { tx = 0f; ty = 0f; return; }
        float[] base = baseFitSize(w, h);
        float maxTx = Math.max(0f, (base[0] - w) / 2f);
        float maxTy = Math.max(0f, (base[1] - h) / 2f);
        if (tx > maxTx) tx = maxTx;
        if (tx < -maxTx) tx = -maxTx;
        if (ty > maxTy) ty = maxTy;
        if (ty < -maxTy) ty = -maxTy;
    }

    /** Размер вписанного кадра с учётом текущего зума: {w, h}. */
    private float[] baseFitSize(int w, int h) {
        if (frame == null || frame.isRecycled()) return new float[]{w, h};
        int fw = frame.getWidth(), fh = frame.getHeight();
        if (fw <= 0 || fh <= 0) return new float[]{w, h};
        float sc = Math.min((float) w / fw, (float) h / fh);
        return new float[]{fw * sc * zoom, fh * sc * zoom};
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (frame != null && !frame.isRecycled()) {
            int fw = frame.getWidth(), fh = frame.getHeight();
            if (fw > 0 && fh > 0) {
                if (fit) {
                    float[] sz = baseFitSize(w, h);
                    float dw = sz[0], dh = sz[1];
                    dst.set((w - dw) / 2f + tx, (h - dh) / 2f + ty, (w + dw) / 2f + tx, (h + dh) / 2f + ty);
                } else {
                    float sc = Math.max((float) w / fw, (float) h / fh);
                    float dw = fw * sc, dh = fh * sc;
                    dst.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f);
                }
                src.set(0, 0, fw, fh);
                canvas.save();
                canvas.clipRect(0, 0, w, h);
                canvas.drawBitmap(frame, src, dst, pBmp);
                canvas.restore();
            }
            if (status != null && !status.isEmpty()) drawChip(canvas, w, h, status);
        } else if (status != null && !status.isEmpty()) {
            float baseline = h / 2f - (pText.ascent() + pText.descent()) / 2f;
            canvas.drawText(status, w / 2f, baseline, pText);
        }
    }

    private void drawChip(Canvas canvas, int w, int h, String text) {
        float padX = Ui.dp(getContext(), 8), padY = Ui.dp(getContext(), 4);
        float tw = pChipText.measureText(text);
        float bh = pChipText.descent() - pChipText.ascent() + padY * 2;
        RectF r = new RectF(Ui.dp(getContext(), 6), h - bh - Ui.dp(getContext(), 6),
                Ui.dp(getContext(), 6) + tw + padX * 2, h - Ui.dp(getContext(), 6));
        float rad = Ui.dp(getContext(), 6);
        canvas.drawRoundRect(r, rad, rad, pChip);
        canvas.drawText(text, r.left + padX, r.top + padY - pChipText.ascent(), pChipText);
    }
}
