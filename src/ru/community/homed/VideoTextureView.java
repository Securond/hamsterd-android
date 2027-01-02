package ru.community.homed;

import android.content.Context;
import android.graphics.Point;
import android.graphics.SurfaceTexture;
import android.util.Log;
import android.view.Gravity;
import android.view.TextureView;

import org.webrtc.EglBase;
import org.webrtc.EglRenderer;
import org.webrtc.GlRectDrawer;
import org.webrtc.RendererCommon;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSink;

/**
 * Рендерер живого видео (WebRTC) через TextureView + EglRenderer libwebrtc.
 * В отличие от SurfaceViewRenderer рисует в обычный слой окна (без отдельной поверхности).
 * EglRenderer растягивает кадр на весь вид, поэтому вписывание делается размером вида:
 * onMeasure берёт размер по соотношению кадра (SCALE_ASPECT_FIT) — как в старом TextureViewRenderer.
 */
public class VideoTextureView extends TextureView implements TextureView.SurfaceTextureListener, VideoSink {
    private static final String TAG = "HOMEdRtc";
    private static int nextId = 1;

    public interface Listener {
        void onFirstFrame();   // первый кадр нарисован (вызывается в главном потоке)
    }

    private final int id = nextId++;
    private final Listener listener;
    private final RendererCommon.VideoLayoutMeasure layoutMeasure = new RendererCommon.VideoLayoutMeasure();
    private EglRenderer eglRenderer;
    private boolean surfaceReady = false;
    private boolean firstFrameSent = false;
    private boolean released = false;
    private int rotatedFrameWidth = 0, rotatedFrameHeight = 0;

    public VideoTextureView(Context ctx, Listener listener) {
        super(ctx);
        this.listener = listener;
        layoutMeasure.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT);
        setSurfaceTextureListener(this);
        setOpaque(true);
    }

    /** Инициализация рендерера (главный поток, до/после attach — порядок не важен). */
    public void init(EglBase.Context eglContext) {
        eglRenderer = new EglRenderer("HOMEdTex" + id);
        eglRenderer.init(eglContext, EglBase.CONFIG_PLAIN, new GlRectDrawer());
        Log.d(TAG, "init w=" + getWidth() + " h=" + getHeight() + " avail=" + isAvailable());
        if (isAvailable()) {
            surfaceReady = true;
            eglRenderer.createEglSurface(getSurfaceTexture());
        }
    }

    /** Размер вида — вписанный по соотношению кадра прямоугольник (черные поля даёт родитель). */
    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        if (rotatedFrameWidth == 0 || rotatedFrameHeight == 0) {
            // до первого кадра размеров кадра ещё нет — обычный размер по спецификации
            setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), widthSpec),
                    getDefaultSize(getSuggestedMinimumHeight(), heightSpec));
            return;
        }
        Point size = layoutMeasure.measure(widthSpec, heightSpec, rotatedFrameWidth, rotatedFrameHeight);
        if (size.x != getMeasuredWidth() || size.y != getMeasuredHeight())
            Log.d(TAG, "measure " + size.x + "x" + size.y);
        setMeasuredDimension(size.x, size.y);
    }

    // ---- TextureView.SurfaceTextureListener (главный поток) ----

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        Log.d(TAG, "onSurfaceTextureAvailable " + width + "x" + height + " renderer=" + (eglRenderer != null));
        if (eglRenderer == null || released) return;
        surfaceReady = true;
        eglRenderer.createEglSurface(surface);
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) { }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
        surfaceReady = false;
        // внимание: колбэк у EglRenderer.releaseEglSurface обязан быть не-null (иначе NPE на EglThread)
        if (eglRenderer != null) eglRenderer.releaseEglSurface(() -> { });
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture surface) { }

    // ---- VideoSink (поток декодера) ----

    @Override
    public void onFrame(VideoFrame frame) {
        if (released || eglRenderer == null) return;
        final int rw = frame.getRotatedWidth(), rh = frame.getRotatedHeight();
        if (rw > 0 && rh > 0 && (rw != rotatedFrameWidth || rh != rotatedFrameHeight)) {
            post(() -> {
                if (released) return;
                rotatedFrameWidth = rw;
                rotatedFrameHeight = rh;
                Log.d(TAG, "frame size " + rw + "x" + rh);
                if (eglRenderer != null) eglRenderer.setLayoutAspectRatio((float) rw / rh);
                requestLayout();
            });
        }
        eglRenderer.onFrame(frame);
        if (!firstFrameSent && surfaceReady) {
            firstFrameSent = true;
            post(() -> {
                if (!released && listener != null) listener.onFirstFrame();
            });
        }
    }

    /** Освободить GL-рендерер (главный поток, после removeSink). */
    public void release() {
        released = true;
        surfaceReady = false;
        if (eglRenderer != null) {
            try { eglRenderer.release(); } catch (Throwable ignored) { }
            eglRenderer = null;
        }
    }
}
