package ru.community.homed;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Кадры камер HOMEd (сервис camera): publish command/camera {action:getFrame, id, device}
 * → ответ в топик camera {"data":"<base64 JPEG>","id":...} или {"error":...}.
 * На каждую плитку/экран — один запрос за раз; запросы идут только пока вид на экране.
 */
public class CameraFeed implements HomedClient.CameraListener {
    /** Гейт видимости: плитка камеры качает кадры, только если её страница сейчас на экране. */
    public interface Gate { boolean visible(); }

    private static final String TAG = "HOMEdCam";
    private static final long TICK_MS = 200;
    private static final long RESPONSE_TIMEOUT_MS = 6000;
    private static final long ERROR_PAUSE_MS = 3000;

    private static class Watch {
        CameraView view;
        String deviceId;
        String key;
        boolean subStream;
        int intervalMs;
        int sample;             // inSampleSize для JPEG
        String reqId;           // есть в полёте
        long reqAt;
        long lastReqAt;
        long errorUntil;
        boolean gotFrame;
        Gate gate;              // null — качать всегда (полноэкранный просмотр)
    }

    private final HomedClient client;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "cam-decode");
        t.setDaemon(true);
        return t;
    });
    private final List<Watch> watches = new ArrayList<>();
    private final Map<String, Bitmap> cache = new HashMap<>();   // последний кадр плитки (960x540) для мгновенной отрисовки при пересборке
    private final Map<String, Long> lastFrameAt = new HashMap<>(); // uptime последнего кадра (для троттлинга при пересборке страницы)
    private int seq = 1;
    private boolean ticking = false;
    private boolean subscribed = false;
    private volatile boolean appActive = true;    // приложение на переднем плане
    private volatile boolean overlayActive = false; // открыт полноэкранный просмотр камеры

    public CameraFeed(HomedClient client) {
        this.client = client;
    }

    /** Приложение ушло в фон / вернулось — в фоне кадры не запрашиваем. */
    public void setAppActive(boolean active) {
        appActive = active;
        if (active) schedule();
    }

    /** Открыт полноэкранный просмотр камеры — плитки под ним кадры не запрашивают. */
    public void setOverlayActive(boolean active) {
        overlayActive = active;
        if (!active) schedule();
    }

    /** Привязать вид к камере устройства. Повторный вызов для того же вида заменяет привязку. */
    public void attach(CameraView view, String deviceId, boolean subStream, int intervalMs, int sample) {
        attach(view, deviceId, subStream, intervalMs, sample, null);
    }

    /** То же, но с гейтом: кадры запрашиваются, только пока gate.visible() == true (текущая вкладка/страница). */
    public void attach(CameraView view, String deviceId, boolean subStream, int intervalMs, int sample, Gate gate) {
        if (view == null || deviceId == null || deviceId.isEmpty()) return;
        for (int i = watches.size() - 1; i >= 0; i--) {
            if (watches.get(i).view == view) watches.remove(i);
        }
        Watch w = new Watch();
        w.view = view;
        w.deviceId = deviceId;
        w.subStream = subStream;
        w.intervalMs = Math.max(300, intervalMs);
        w.sample = Math.max(1, Math.min(8, sample));
        w.gate = gate;
        w.key = deviceId + (subStream ? "|sub" : "");
        watches.add(w);
        if (w.sample >= 2) {
            Bitmap b = cache.get(w.key);
            if (b != null && !b.isRecycled()) view.setFrame(b);
            // при пересборке страницы (обновление модели) не дёргаем кадр чаще интервала:
            // отсчёт ведём от времени последнего полученного кадра
            Long lf = lastFrameAt.get(w.key);
            if (lf != null) w.lastReqAt = lf;
        }
        if (!subscribed) {
            subscribed = true;
            client.subscribe("camera");
        }
        schedule();
    }

    public void detach(CameraView view) {
        for (int i = watches.size() - 1; i >= 0; i--) {
            if (watches.get(i).view == view) watches.remove(i);
        }
    }

    private void schedule() {
        if (ticking) return;
        ticking = true;
        h.postDelayed(ticker, TICK_MS);
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            ticking = false;
            long now = SystemClock.uptimeMillis();
            boolean any = false;
            for (int i = watches.size() - 1; i >= 0; i--) {
                Watch w = watches.get(i);
                if (!w.view.isAttachedToWindow()) {
                    watches.remove(i);
                    continue;
                }
                any = true;
                if (!appActive) continue;
                if (overlayActive && w.sample >= 2) continue;   // полноэкранный просмотр: плитка под ним не качает кадры
                if (w.gate != null && !w.gate.visible()) continue; // страница камеры не на экране — не качаем
                if (w.reqId != null) {
                    if (now - w.reqAt > RESPONSE_TIMEOUT_MS) {
                        Log.d(TAG, "timeout " + w.deviceId + " id=" + w.reqId);
                        w.reqId = null;
                        w.errorUntil = now + ERROR_PAUSE_MS;
                        w.view.setStatus("нет кадра");
                    }
                    continue;
                }
                if (now < w.errorUntil) continue;
                if (w.lastReqAt != 0 && now - w.lastReqAt < w.intervalMs) continue;
                if (!w.view.isFeedVisible()) continue;
                w.reqId = "cam" + (seq++);
                w.reqAt = now;
                w.lastReqAt = now;
                client.requestCameraFrame(w.reqId, w.deviceId, w.subStream);
                Log.d(TAG, "getFrame " + w.deviceId + " id=" + w.reqId);
            }
            if (any) schedule();
        }
    };

    /** Ответ сервиса camera (вызывается из потока WebSocket). */
    @Override
    public void onCameraMessage(final JSONObject msg) {
        if (msg == null) return;
        h.post(() -> handleMessage(msg));
    }

    private void handleMessage(JSONObject msg) {
        final String id = msg.optString("id", "");
        if (id.isEmpty()) return;
        Watch w = null;
        for (Watch x : watches) {
            if (id.equals(x.reqId)) { w = x; break; }
        }
        if (w == null) return;   // устаревший ответ от уже пересозданной плитки
        final Watch watch = w;
        final String data = msg.optString("data", "");
        if (data.isEmpty() || msg.has("error")) {
            Log.d(TAG, "error " + watch.deviceId + " id=" + id + " " + msg.optString("error", ""));
            watch.reqId = null;
            watch.errorUntil = SystemClock.uptimeMillis() + ERROR_PAUSE_MS;
            watch.view.setStatus("ошибка кадра");
            return;
        }
        final int sample = watch.sample;
        pool.execute(() -> {
            Bitmap bmp = null;
            try {
                byte[] raw = Base64.decode(data, Base64.DEFAULT);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = sample;
                o.inPreferredConfig = sample >= 2 ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;
                bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            } catch (Throwable t) {
                Log.d(TAG, "decode error: " + t);
            }
            final Bitmap res = bmp;
            h.post(() -> {
                if (!watches.contains(watch) || !id.equals(watch.reqId)) return;
                watch.reqId = null;
                if (res == null) {
                    watch.errorUntil = SystemClock.uptimeMillis() + ERROR_PAUSE_MS;
                    watch.view.setStatus("ошибка кадра");
                    return;
                }
                watch.gotFrame = true;
                if (watch.sample >= 2) {
                    if (cache.size() > 16) cache.clear();
                    cache.put(watch.key, res);
                    lastFrameAt.put(watch.key, SystemClock.uptimeMillis());
                }
                watch.view.setFrame(res);
            });
        });
    }
}
