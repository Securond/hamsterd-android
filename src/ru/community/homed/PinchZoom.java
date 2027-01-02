package ru.community.homed;

import android.content.Context;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * Пинч-зум и перетаскивание для произвольного вида (используется для живого WebRTC-видео):
 * меняет View.setScaleX/scaleY и translationX/Y. Двойной тап — сброс/увеличение к точке.
 */
public class PinchZoom {
    private static final float MAX_ZOOM = 4f;
    private static final float DOUBLE_TAP_ZOOM = 2.0f;

    private final View view;
    private final ScaleGestureDetector scaleDet;
    private final GestureDetector tapDet;
    private float zoom = 1f, tx = 0f, ty = 0f;
    private float lastX, lastY;
    private boolean dragging = false;

    public PinchZoom(Context ctx, View view) {
        this.view = view;
        scaleDet = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector det) {
                float nz = clampZoom(zoom * det.getScaleFactor());
                // центр вида в координатах родителя (слушатель касаний висит на родителе, координаты не масштабируются)
                float fx = det.getFocusX() - (view.getLeft() + view.getWidth() / 2f);
                float fy = det.getFocusY() - (view.getTop() + view.getHeight() / 2f);
                float k = nz / zoom;
                tx = fx - (fx - tx) * k;
                ty = fy - (fy - ty) * k;
                zoom = nz;
                apply();
                return true;
            }
        });
        tapDet = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (zoom > 1.01f) {
                    zoom = 1f; tx = 0f; ty = 0f;
                } else {
                    float fx = e.getX() - (view.getLeft() + view.getWidth() / 2f);
                    float fy = e.getY() - (view.getTop() + view.getHeight() / 2f);
                    float nz = DOUBLE_TAP_ZOOM;
                    float k = nz / zoom;
                    tx = fx - (fx - tx) * k;
                    ty = fy - (fy - ty) * k;
                    zoom = nz;
                }
                apply();
                return true;
            }
        });
    }

    /** Задать зум/сдвиг программно (перенос масштаба со снимков на видео). */
    public void setState(float z, float panX, float panY) {
        zoom = clampZoom(z);
        tx = panX;
        ty = panY;
        apply();
    }

    public boolean onTouchEvent(MotionEvent ev) {
        scaleDet.onTouchEvent(ev);
        tapDet.onTouchEvent(ev);
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = ev.getX(); lastY = ev.getY(); dragging = true;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                dragging = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (dragging && ev.getPointerCount() == 1 && !scaleDet.isInProgress() && zoom > 1.001f) {
                    tx += ev.getX() - lastX; ty += ev.getY() - lastY;
                    lastX = ev.getX(); lastY = ev.getY();
                    apply();
                }
                break;
            case MotionEvent.ACTION_POINTER_UP: {
                int up = ev.getActionIndex(), keep = up == 0 ? 1 : 0;
                if (keep < ev.getPointerCount()) {
                    lastX = ev.getX(keep); lastY = ev.getY(keep); dragging = true;
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                break;
            default:
                break;
        }
        return true;
    }

    private float clampZoom(float z) {
        if (z < 1f) return 1f;
        if (z > MAX_ZOOM) return MAX_ZOOM;
        return z;
    }

    private void apply() {
        int w = view.getWidth(), h = view.getHeight();
        if (w > 0 && h > 0) {
            float maxTx = Math.max(0f, w * (zoom - 1f) / 2f);
            float maxTy = Math.max(0f, h * (zoom - 1f) / 2f);
            if (tx > maxTx) tx = maxTx;
            if (tx < -maxTx) tx = -maxTx;
            if (ty > maxTy) ty = maxTy;
            if (ty < -maxTy) ty = -maxTy;
        }
        view.setPivotX(view.getWidth() / 2f);
        view.setPivotY(view.getHeight() / 2f);
        view.setScaleX(zoom);
        view.setScaleY(zoom);
        view.setTranslationX(tx);
        view.setTranslationY(ty);
        android.util.Log.d("HOMEdRtc", "zoom apply " + zoom + " tx=" + tx + " ty=" + ty + " view=" + view.getWidth() + "x" + view.getHeight() + " left=" + view.getLeft());
    }
}
