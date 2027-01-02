package ru.community.homed;

import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Клиент HOMEd Web: HTTP-логин (cookie), WebSocket-подключение, подписки на MQTT-топики через API,
 * публикация команд, автопереподключение.
 */
public class HomedClient implements WsClient.Callback, Model.Delegate {
    public interface Listener {
        void onConnectionState(int state, String info);
        void onModelUpdate();
        void onServerEvent(String topic, JSONObject msg);
    }

    public interface RecorderListener {
        void onRecorderData(JSONObject message);
    }

    private volatile RecorderListener recorderListener;

    public void setRecorderListener(RecorderListener l) { recorderListener = l; }

    /** Ответы сервиса camera (топик camera: кадры getFrame — base64 JPEG по id запроса, SDP-ответы getStream). */
    public interface CameraListener {
        void onCameraMessage(JSONObject message);
    }

    private final java.util.List<CameraListener> cameraListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Назначить основной обработчик сообщений camera (заменяет прежние). */
    public void setCameraListener(CameraListener l) {
        cameraListeners.clear();
        if (l != null) cameraListeners.add(l);
    }

    /** Добавить ещё один обработчик сообщений camera (несколько живых потоков/кадров одновременно). */
    public void addCameraListener(CameraListener l) {
        if (l != null && !cameraListeners.contains(l)) cameraListeners.add(l);
    }

    public void removeCameraListener(CameraListener l) {
        if (l != null) cameraListeners.remove(l);
    }

    /** Запрос кадра камеры: command/camera {action:getFrame, id, device}; ответ придёт в топик camera. */
    public void requestCameraFrame(String reqId, String deviceId, boolean subStream) {
        try {
            JSONObject m = new JSONObject();
            m.put("action", "getFrame");
            m.put("id", reqId);
            m.put("device", deviceId);
            if (subStream) m.put("subStream", true);
            publish("command/camera", m);
        } catch (Exception ignored) { }
    }

    /** Запрос WebRTC-потока камеры: command/camera {action:getStream, id, device, sdp}; ответ — в топик camera. */
    public void cameraGetStream(String reqId, String deviceId, boolean subStream, String sdpOffer) {
        try {
            JSONObject m = new JSONObject();
            m.put("action", "getStream");
            m.put("id", reqId);
            m.put("device", deviceId);
            m.put("sdp", sdpOffer);
            if (subStream) m.put("subStream", true);
            publish("command/camera", m);
        } catch (Exception ignored) { }
    }

    /** Запрос данных рекордера для графика (время в миллисекундах). */
    public void requestRecorderData(String id, String endpoint, String property, long startMs, long endMs, boolean change) {
        try {
            Log.d("HOMEd", "recorder request id=" + id + " " + endpoint + " " + property);
            JSONObject m = new JSONObject();
            m.put("action", "getData");
            m.put("id", id);
            m.put("endpoint", endpoint);
            m.put("property", property);
            m.put("start", startMs);
            m.put("end", endMs);
            m.put("change", change);
            publish("command/recorder", m);
        } catch (Exception ignored) { }
    }

    public static final int ST_DISCONNECTED = 0;
    public static final int ST_CONNECTING = 1;
    public static final int ST_CONNECTED = 2;
    public static final int ST_AUTH_FAILED = 3;

    private static class AuthException extends Exception {
        AuthException(String m) { super(m); }
    }

    /** Активный (текущий) клиент — для отправки FCM-токена из сервиса/инициализации push. */
    public static volatile HomedClient active;

    /** Не регистрировать push-токен и не пинговать агента (короткие служебные подключения, напр. плитки шторки). */
    public volatile boolean quietPush = false;

    // состояние push-агента на homed (retained-топики homed/push/agent и homed/push/last_register)
    public volatile boolean pushAgentOnline = false;
    public volatile boolean pushAgentSeen = false;
    public volatile long pushRegisteredAt = 0;   // unix-время (сек) последней успешной регистрации токена
    public volatile String pushRegisteredDevice = "";

    private final Settings settings;
    public final Model model = new Model();
    private final Listener listener;

    private final String host;
    private final int port;
    private final boolean tls;
    private final String user;
    private final String password;
    private final String path;
    private final String code2fa;
    private String cookie;

    private final Set<String> wanted = new LinkedHashSet<>();
    private volatile ExecutorService outbox = Executors.newSingleThreadExecutor();
    private volatile WsClient ws;
    private volatile WsClient connecting;
    private volatile boolean running;
    private volatile boolean everStopped;
    private boolean loginTransient;
    private final android.os.Handler mainH = new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile Thread worker;
    private volatile Thread pinger;
    private volatile int state = ST_DISCONNECTED;

    public HomedClient(Settings settings, Listener listener) {
        this.settings = settings;
        this.listener = listener;
        this.host = settings.host().trim();
        this.port = settings.port();
        this.tls = settings.tls();
        this.user = settings.user();
        this.password = settings.password();
        this.path = settings.path();
        this.code2fa = settings.twoFaCode();
        this.cookie = settings.cookie();
        this.model.delegate = this;
    }

    public int state() { return state; }
    public String host() { return host; }
    public int port() { return port; }
    public boolean tls() { return tls; }
    public String user() { return user; }
    public String path() { return path; }

    /** Отправить FCM-токен на сервер (топик homed/push/register, его слушает агент homed-push). */
    public void sendPushToken(String token) {
        if (token == null || token.isEmpty()) return;
        try {
            JSONObject j = new JSONObject();
            j.put("token", token);
            j.put("device", (android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL).trim());
            publish("push/register", j);
        } catch (Exception e) {
            Log.d("HOMEd", "sendPushToken error: " + e);
        }
    }

    public void start() {
        if (running || everStopped) return;
        running = true;
        active = this;
        if (outbox.isShutdown()) outbox = Executors.newSingleThreadExecutor();
        wanted.clear();
        wanted.add("service/#");
        wanted.add("status/web");
        wanted.add("recorder");
        wanted.add("push/#");
        wanted.add("push/agent");
        wanted.add("push/last_register");
        worker = new Thread(this::loop, "homed-client");
        worker.start();
    }

    public void stop() {
        running = false;
        if (active == this) active = null;
        everStopped = true;
        WsClient c = connecting;
        if (c != null) c.close();
        WsClient w = ws;
        if (w != null) w.close();
        // клиент одноразовый (на переподключение создаётся новый) — поток outbox больше не нужен
        outbox.shutdownNow();
    }

    private void setState(int st, String info) {
        state = st;
        listener.onConnectionState(st, info);
    }

    private void loop() {
        long backoff = 1000;
        while (running) {
            long connectedAt = 0;
            try {
                setState(ST_CONNECTING, "подключение…");
                connectWs();
                connectedAt = System.currentTimeMillis();
                mainH.post(model::resetForConnect);
                if (!running) break;
                setState(ST_CONNECTED, null);
                resubscribeAll();
                if (!quietPush) {
                    sendPushToken(settings.fcmToken());
                    publish("push/ping", new JSONObject());
                }
                startPinger();
                ws.readLoop(); // блокирует до закрытия
            } catch (AuthException ae) {
                setState(ST_AUTH_FAILED, ae.getMessage());
                running = false;
                break;
            } catch (Exception e) {
                setState(ST_CONNECTING, "нет связи: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            } finally {
                stopPinger();
                WsClient w = ws;
                ws = null;
                if (w != null) w.close();
            }
            if (!running) break;
            // держим задержку, если соединение прожило меньше 30 с (иначе при «connect-close»-цикле 1 с)
            if (connectedAt > 0 && System.currentTimeMillis() - connectedAt > 30000) backoff = 1000;
            try { Thread.sleep(backoff); } catch (InterruptedException ignored) { }
            backoff = Math.min(backoff * 2, 15000);
        }
        setState(ST_DISCONNECTED, null);
    }

    private void connectWs() throws IOException, AuthException {
        if (host.isEmpty()) throw new AuthException("Не указан адрес сервера");
        for (int attempt = 0; attempt < 2; attempt++) {
            WsClient w = new WsClient(host, port, tls, cookie, this, path);
            connecting = w;
            try {
                w.connect();
                connecting = null;
                if (!running) { w.close(); throw new IOException("остановлено"); }
                ws = w;
                return;
            } catch (WsClient.HandshakeException he) {
                connecting = null;
                w.close();
                int st = he.status;
                boolean authLike = st == 0 || st == 101 || st == 200 || st == 301 || st == 302 || st == 303
                        || st == 307 || st == 308 || st == 401 || st == 403;
                if (!authLike) throw new IOException("HTTP " + st + " (сервер временно недоступен)");
                if (attempt == 0 && user != null && !user.isEmpty()) {
                    loginTransient = false;
                    String lerr = login();
                    if (lerr != null) {
                        if (loginTransient) throw new IOException(lerr);
                        throw new AuthException(lerr);
                    }
                    continue;
                }
                if (user == null || user.isEmpty()) throw new AuthException("Требуется вход (логин/пароль)");
                throw new AuthException(handshakeMessage(he));
            } catch (IOException ioe) {
                connecting = null;
                w.close();
                throw ioe;
            }
        }
        throw new AuthException("Не удалось авторизоваться");
    }

    private static String handshakeMessage(WsClient.HandshakeException he) {
        int st = he.status;
        if (st == 301 || st == 302 || st == 303 || st == 307 || st == 308)
            return "Сервер перенаправляет (HTTP " + st + "). Включите HTTPS/WSS или проверьте порт";
        if (st == 404) return "WebSocket не найден по этому адресу (HTTP 404). Проверьте порт и путь";
        if (st == 401 || st == 403) return "Доступ запрещён (HTTP " + st + "). Проверьте логин/пароль";
        if (st == 0) return "Неверный ответ сервера (не WebSocket). Проверьте адрес, порт, HTTPS/WSS и путь";
        return "Неверный логин или пароль (HTTP " + st + ")";
    }

    /** POST-логин в homed-web; сохраняет cookie сессии. @return текст ошибки или null при успехе. */
    private String login() {
        HttpURLConnection c = null;
        try {
            String lp = path == null || path.isEmpty() ? "/" : (path.endsWith("/") ? path : path + "/");
            URL url = new URL((tls ? "https" : "http") + "://" + host + ":" + port + lp);
            c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            c.setRequestProperty("User-Agent", "HAMSTERd/0.36");
            String body = "username=" + URLEncoder.encode(user, "UTF-8")
                    + "&password=" + URLEncoder.encode(password, "UTF-8");
            if (code2fa != null && !code2fa.isEmpty()) body += "&code=" + URLEncoder.encode(code2fa, "UTF-8");
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.close();
            int http = c.getResponseCode();
            String sc = c.getHeaderField("Set-Cookie");
            String page = readBody(c);
            if ((http == 301 || http == 302 || http == 303) && sc != null && !sc.isEmpty()) {
                int semi = sc.indexOf(';');
                cookie = semi > 0 ? sc.substring(0, semi) : sc;
                settings.saveCookie(cookie);
                return null;
            }
            // homed-web при неудаче отдаёт HTTP 200: retry.html («login failed, try again...») или login.html
            if (page.contains("try again in") || page.contains("retry")) {
                return "HOMEd: слишком много неудачных попыток входа. Подождите несколько секунд и попробуйте снова";
            }
            if (page.contains("name=\"password\"") || page.contains("type=\"password\"")) {
                boolean hasCode = code2fa != null && !code2fa.isEmpty();
                if (!hasCode) {
                    return "Неверный логин или пароль. Если в HOMEd включена двухфакторная аутентификация (TOTP) — введите 6-значный код из приложения-аутентификатора";
                }
                return "Логин, пароль или код 2FA не подошли (код действует 30 секунд — возьмите свежий)";
            }
            return "Не удалось войти в HOMEd (HTTP " + http + ")";
        } catch (Exception e) {
            loginTransient = true;
            return "Ошибка сети при входе: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String readBody(HttpURLConnection c) {
        try {
            InputStream is = c.getErrorStream();
            if (is == null) is = c.getInputStream();
            if (is == null) return "";
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = is.read(buf)) >= 0) bo.write(buf, 0, n);
            is.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static void drain(HttpURLConnection c) {
        try {
            InputStream is = c.getErrorStream();
            if (is == null) is = c.getInputStream();
            if (is == null) return;
            byte[] buf = new byte[1024];
            while (is.read(buf) >= 0) { /* skip */ }
            is.close();
        } catch (Exception ignored) { }
    }

    private void resubscribeAll() {
        for (String t : wanted) sendSubscribe(t);
    }

    /** Поставить задачу в outbox безопасно: после stop() исполнитель остановлен, execute() дал бы RejectedExecutionException. */
    private boolean enqueue(Runnable task) {
        ExecutorService ex = outbox;
        if (!running || ex.isShutdown()) return false;
        try {
            ex.execute(task);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return false;
        }
    }

    private void sendSubscribe(final String topic) {
        final WsClient w = ws;
        if (w == null) return;
        enqueue(() -> {
            try {
                Log.d("HOMEd", "subscribe " + topic);
                JSONObject j = new JSONObject();
                j.put("action", "subscribe");
                j.put("topic", topic);
                w.sendText(j.toString());
            } catch (Exception ignored) { }
        });
    }

    private void startPinger() {
        stopPinger();
        pinger = new Thread(() -> {
            while (running && ws != null) {
                try { Thread.sleep(25000); } catch (InterruptedException e) { return; }
                WsClient w = ws;
                if (w == null) return;
                if (System.currentTimeMillis() - w.lastIncoming > 80000) {
                    w.close();
                    return;
                }
                try { w.ping(); } catch (IOException e) { w.close(); return; }
            }
        }, "homed-ping");
        pinger.setDaemon(true);
        pinger.start();
    }

    private void stopPinger() {
        Thread p = pinger;
        pinger = null;
        if (p != null) p.interrupt();
    }

    // ---------- WsClient.Callback ----------

    @Override
    public void onText(String message) {
        try {
            JSONObject j = new JSONObject(message);
            String topic = j.optString("topic", "");
            if (!(topic.startsWith("fd/") || topic.startsWith("status/") || topic.startsWith("expose/") || topic.startsWith("service/")
                    || "camera".equals(topic)))
                Log.d("HOMEd", "ws msg topic=" + topic + " len=" + message.length() + " head=" + message.substring(0, Math.min(120, message.length())));
            Object msg = j.opt("message");
            if ("logout".equals(topic)) {
                WsClient w = ws;
                if (w != null) w.close();
                return;
            }
            if (topic.startsWith("event/")) {
                if (msg instanceof JSONObject) listener.onServerEvent(topic, (JSONObject) msg);
                return;
            }
            if ("push/agent".equals(topic)) {
                if (msg instanceof JSONObject) {
                    pushAgentOnline = ((JSONObject) msg).optBoolean("online", false);
                    pushAgentSeen = true;
                    listener.onModelUpdate();
                }
                return;
            }
            if ("push/last_register".equals(topic)) {
                if (msg instanceof JSONObject) {
                    pushRegisteredAt = ((JSONObject) msg).optLong("ts", 0);
                    pushRegisteredDevice = ((JSONObject) msg).optString("device", "");
                    listener.onModelUpdate();
                }
                return;
            }
            if ("recorder".equals(topic)) {
                Log.d("HOMEd", "recorder resp id=" + (msg instanceof JSONObject ? ((JSONObject) msg).optString("id") : "?"));
                RecorderListener rl = recorderListener;
                if (rl != null && msg instanceof JSONObject) rl.onRecorderData((JSONObject) msg);
                return;
            }
            if ("camera".equals(topic)) {
                if (msg instanceof JSONObject) {
                    for (CameraListener cl : cameraListeners) {
                        try { cl.onCameraMessage((JSONObject) msg); } catch (Throwable t) { Log.d("HOMEd", "camera listener error: " + t); }
                    }
                }
                return;
            }
            final String tt = topic;
            final Object mm = msg;
            mainH.post(() -> {
                try { model.apply(tt, mm); } catch (Throwable t) { Log.d("HOMEd", "model.apply error: " + t); }
                listener.onModelUpdate();
            });
        } catch (JSONException e) {
            Log.d("HOMEd", "ws json error: " + e.getMessage() + " head=" + message.substring(0, Math.min(120, message.length())));
        }
    }

    @Override
    public void onClosed(String reason) {
        // цикл сам переподключится
    }

    // ---------- Model.Delegate ----------

    @Override
    public void subscribe(String topic) {
        if (topic == null || topic.isEmpty()) return;
        boolean fresh = wanted.add(topic);
        if (fresh && ws != null) sendSubscribe(topic);
    }

    /** Публикация произвольного JSON-значения (строка/число) в MQTT-топик через homed-web WS. */
    public void publishAny(final String topic, final Object message) {
        final WsClient w = ws;
        if (w == null) return;
        enqueue(() -> {
            try {
                JSONObject j = new JSONObject();
                j.put("action", "publish");
                j.put("topic", topic);
                j.put("message", message);
                w.sendText(j.toString());
            } catch (Exception e) {
                Log.d("HOMEd", "publishAny error: " + e);
            }
        });
    }

    @Override
    public void publish(final String topic, final JSONObject message) {
        final WsClient w = ws;
        if (w == null) { Log.d("HOMEd", "publish: no ws"); return; }
        enqueue(() -> {
            try {
                JSONObject j = new JSONObject();
                j.put("action", "publish");
                j.put("topic", topic);
                j.put("message", message);
                w.sendText(j.toString());
            } catch (Exception e) {
                Log.d("HOMEd", "publish error: " + e);
            }
        });
    }

    @Override
    public void requestUi() {
        listener.onModelUpdate();
    }

    /** Публикация команды устройству: td/<serviceKey>/<seg>[/<endpoint>]. */
    public void deviceCommand(Model.Device dev, String endpointId, JSONObject payload) {
        if (dev == null || payload == null) return;
        Log.d("HOMEd", "deviceCommand ep=" + endpointId + " payload=" + payload);
        Model.Service s = model.serviceOf(dev);
        if (s == null) return;
        String seg = dev.topicSegment != null ? dev.topicSegment : (s.namesFlag ? dev.name : dev.id);
        String topic = "td/" + s.key + "/" + seg + (endpointId != null && !"common".equals(endpointId) ? "/" + endpointId : "");
        publish(topic, payload);
    }
}
