package ru.community.homed;

import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.SecureRandom;

import javax.net.ssl.SSLSocketFactory;

/**
 * Минимальный WebSocket-клиент (RFC 6455) поверх Socket/SSLSocket.
 * Только текстовые фреймы, ping/pong, close. Без внешних зависимостей.
 */
public class WsClient {
    public interface Callback {
        void onText(String message);
        void onClosed(String reason);
    }

    /** Сервер ответил не 101 (например, страницей логина) — нужна авторизация. */
    public static class HandshakeException extends IOException {
        public final int status;
        public HandshakeException(int status, String line) {
            super("HTTP " + status + " " + line);
            this.status = status;
        }
    }

    private final String host;
    private final int port;
    private final boolean tls;
    private final String cookie;
    private final Callback cb;
    private final String path;

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private final SecureRandom rnd = new SecureRandom();
    private volatile boolean closed;
    public volatile long lastIncoming;

    public WsClient(String host, int port, boolean tls, String cookie, Callback cb) {
        this(host, port, tls, cookie, cb, "/");
    }

    public WsClient(String host, int port, boolean tls, String cookie, Callback cb, String path) {
        this.host = host;
        this.port = port;
        this.tls = tls;
        this.cookie = cookie;
        this.cb = cb;
        String pt = path == null ? "" : path.trim();
        if (pt.isEmpty()) pt = "/";
        if (!pt.startsWith("/")) pt = "/" + pt;
        this.path = pt;
    }

    public void connect() throws IOException {
        Socket s;
        if (tls) {
            s = SSLSocketFactory.getDefault().createSocket();
        } else {
            s = new Socket();
        }
        s.connect(new InetSocketAddress(host, port), 8000);
        s.setTcpNoDelay(true);
        s.setSoTimeout(8000);
        if (tls) {
            try {
                javax.net.ssl.SSLSocket ssl = (javax.net.ssl.SSLSocket) s;
                // Проверка имени хоста по сертификату (CN/SAN): без этого сертификат на чужой домен
                // проходил проверку цепочки, а пароль/cookie уходили бы не тому серверу.
                try {
                    javax.net.ssl.SSLParameters sp = ssl.getSSLParameters();
                    sp.setEndpointIdentificationAlgorithm("HTTPS");
                    ssl.setSSLParameters(sp);
                } catch (Throwable ignored) { }
                try {
                    // SNI: без него reverse proxy / CDN с несколькими доменами может отдать чужой сертификат или отклонить
                    javax.net.ssl.SSLParameters sp = ssl.getSSLParameters();
                    sp.setServerNames(java.util.Collections.singletonList(new javax.net.ssl.SNIHostName(host)));
                    ssl.setSSLParameters(sp);
                } catch (Throwable ignored) { }
                ssl.startHandshake();
            } catch (IOException he) {
                try { s.close(); } catch (IOException ignored) { }
                String m = he.getMessage();
                if (he instanceof javax.net.ssl.SSLHandshakeException
                        || he instanceof javax.net.ssl.SSLPeerUnverifiedException
                        || (m != null && m.contains("No subject alternative"))) {
                    throw new IOException("TLS: сертификат сервера не доверен или не соответствует адресу " + host
                            + " (проверьте адрес, порт и HTTPS/WSS)");
                }
                throw new IOException("TLS: " + (m == null ? "handshake failed" : m));
            }
        }
        socket = s;
        in = s.getInputStream();
        out = s.getOutputStream();

        boolean defaultPort = (tls && port == 443) || (!tls && port == 80);
        String hostHeader = defaultPort ? host : (host + ":" + port);
        byte[] keyBytes = new byte[16];
        rnd.nextBytes(keyBytes);
        String key = Base64.encodeToString(keyBytes, Base64.NO_WRAP);

        StringBuilder req = new StringBuilder();
        req.append("GET ").append(path).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(hostHeader).append("\r\n");
        req.append("Upgrade: websocket\r\n");
        req.append("Connection: Upgrade\r\n");
        req.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
        req.append("Sec-WebSocket-Version: 13\r\n");
        req.append("User-Agent: HOMEd-Android/0.1\r\n");
        if (cookie != null && !cookie.isEmpty()) {
            req.append("Cookie: ").append(cookie).append("\r\n");
        }
        req.append("\r\n");
        out.write(req.toString().getBytes("UTF-8"));
        out.flush();

        // Читаем ответ до пустой строки
        String statusLine = readLine();
        if (statusLine == null) throw new IOException("empty handshake response");
        int status = 0;
        String[] parts = statusLine.split(" ");
        if (parts.length >= 2) {
            try { status = Integer.parseInt(parts[1]); } catch (NumberFormatException ignored) { }
        }
        if (status != 101) {
            if (status == 200) {
                // Возможно страница логина — дочитываем хотя бы немного заголовков
                String l;
                int guard = 0;
                while ((l = readLine()) != null && !l.isEmpty() && guard++ < 100) { /* skip */ }
            }
            throw new HandshakeException(status, statusLine);
        }
        String accept = null;
        String upgradeHdr = null;
        String connHdr = null;
        String l;
        int guard = 0;
        while ((l = readLine()) != null && !l.isEmpty() && guard++ < 100) {
            int colon = l.indexOf(':');
            if (colon <= 0) continue;
            String hn = l.substring(0, colon).trim();
            String hv = l.substring(colon + 1).trim();
            if (hn.equalsIgnoreCase("Sec-WebSocket-Accept")) accept = hv;
            else if (hn.equalsIgnoreCase("Upgrade")) upgradeHdr = hv;
            else if (hn.equalsIgnoreCase("Connection")) connHdr = hv;
        }
        if (guard >= 100) {
            try { s.close(); } catch (IOException ignored) { }
            throw new IOException("bad handshake: слишком много заголовков");
        }
        boolean upgradeOk = upgradeHdr != null && upgradeHdr.toLowerCase(java.util.Locale.ROOT).contains("websocket");
        boolean connOk = connHdr != null && connHdr.toLowerCase(java.util.Locale.ROOT).contains("upgrade");
        // RFC 6455: сервер обязан вернуть Upgrade/Connection и base64(SHA-1(key + GUID))
        if (!upgradeOk || !connOk || accept == null || !accept.equals(wsAccept(key))) {
            try { s.close(); } catch (IOException ignored) { }
            throw new IOException("bad handshake: неверные заголовки Upgrade/Connection/Sec-WebSocket-Accept (не WebSocket-сервер?)");
        }
        s.setSoTimeout(0);
        lastIncoming = System.currentTimeMillis();
    }

    private static final int MAX_FRAME = 32 * 1024 * 1024;
    private static final int MAX_MESSAGE = 64 * 1024 * 1024;

    private static String wsAccept(String key) throws IOException {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes("UTF-8"));
            return Base64.encodeToString(d, Base64.NO_WRAP);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("SHA-1 недоступен");
        }
    }

    private String readLine() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 8192) throw new IOException("строка заголовка длиннее 8192 байт");
        }
        if (c < 0 && b.size() == 0) return null;
        return b.toString("UTF-8");
    }

    /** Блокирующий цикл чтения фреймов. Возвращается при закрытии/ошибке. */
    public void readLoop() {
        ByteArrayOutputStream frag = new ByteArrayOutputStream();
        int fragOpcode = -1;
        String reason = "closed";
        try {
            while (!closed) {
                int b0 = in.read();
                if (b0 < 0) { reason = "eof"; break; }
                int b1 = in.read();
                if (b1 < 0) { reason = "eof"; break; }
                lastIncoming = System.currentTimeMillis();

                boolean fin = (b0 & 0x80) != 0;
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7F;
                // RSV-биты (расширений не используем) и серверное маскирование запрещены RFC 6455
                if ((b0 & 0x70) != 0) { reason = "rsv bits"; break; }
                if (masked) { reason = "masked frame from server"; break; }
                if (opcode != 0x0 && opcode != 0x1 && opcode != 0x2 && opcode != 0x8 && opcode != 0x9 && opcode != 0xA) {
                    reason = "bad opcode"; break;
                }
                if (len == 126) {
                    int hi = in.read(), lo = in.read();
                    if (hi < 0 || lo < 0) { reason = "eof"; break; }
                    len = ((long) hi << 8) | lo;
                } else if (len == 127) {
                    long l = 0;
                    boolean ok = true;
                    for (int i = 0; i < 8; i++) {
                        int x = in.read();
                        if (x < 0) { ok = false; break; }
                        l = (l << 8) | x;
                    }
                    if (!ok) { reason = "eof"; break; }
                    len = l;
                }
                // старший бит 64-битной длины (len < 0) и слишком большие фреймы — отказ, без NegativeArraySizeException
                if (len < 0 || len > MAX_FRAME) { reason = "frame too large"; break; }
                if (opcode >= 0x8 && (!fin || len > 125)) { reason = "bad control frame"; break; }
                if (opcode == 0x0 && fragOpcode == -1) { reason = "bad continuation"; break; }
                if ((opcode == 0x1 || opcode == 0x2) && fragOpcode != -1) { reason = "data frame inside fragmented message"; break; }
                long total = (opcode == 0x0 ? frag.size() : 0L) + len;
                if ((opcode == 0x0 || opcode == 0x1 || opcode == 0x2) && total > MAX_MESSAGE) {
                    reason = "message too large"; break;
                }
                byte[] mask = null;
                if (masked) {
                    mask = readFully(4);
                    if (mask == null) { reason = "eof"; break; }
                }
                byte[] payload = readFully((int) len);
                if (payload == null) { reason = "eof"; break; }
                if (mask != null) {
                    for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
                }

                switch (opcode) {
                    case 0x1: // text
                    case 0x2: // binary (не ожидаем, но обработаем как текст)
                        frag.reset();
                        fragOpcode = opcode;
                        frag.write(payload);
                        if (fin) {
                            if (fragOpcode == 0x1) cb.onText(frag.toString("UTF-8"));
                            frag.reset();
                            fragOpcode = -1;
                        }
                        break;
                    case 0x0: // continuation
                        frag.write(payload);
                        if (fin) {
                            if (fragOpcode == 0x1) cb.onText(frag.toString("UTF-8"));
                            frag.reset();
                            fragOpcode = -1;
                        }
                        break;
                    case 0x8: // close: отвечаем тем же телом (RFC 6455)
                        try { sendFrame(0x8, payload); } catch (IOException ignored) { }
                        reason = "server close";
                        closed = true;
                        break;
                    case 0x9: // ping
                        try { sendFrame(0xA, payload); } catch (IOException ignored) { }
                        break;
                    case 0xA: // pong
                        break;
                    default:
                        break;
                }
                if (closed) break;
            }
        } catch (IOException e) {
            if (!closed) reason = e.getMessage() == null ? "io error" : e.getMessage();
        } finally {
            closed = true;
            closeQuietly();
            cb.onClosed(reason);
        }
    }

    private byte[] readFully(int n) throws IOException {
        byte[] buf = new byte[n];
        int got = 0;
        while (got < n) {
            int r = in.read(buf, got, n - got);
            if (r < 0) return null;
            got += r;
        }
        return buf;
    }

    public synchronized void sendText(String text) throws IOException {
        sendFrame(0x1, text.getBytes("UTF-8"));
    }

    public synchronized void ping() throws IOException {
        sendFrame(0x9, new byte[0]);
    }

    private synchronized void sendFrame(int opcode, byte[] payload) throws IOException {
        if (out == null || closed) return;
        ByteArrayOutputStream f = new ByteArrayOutputStream();
        f.write(0x80 | (opcode & 0x0F));
        int len = payload.length;
        if (len < 126) {
            f.write(0x80 | len);
        } else if (len < 65536) {
            f.write(0x80 | 126);
            f.write((len >> 8) & 0xFF);
            f.write(len & 0xFF);
        } else {
            f.write(0x80 | 127);
            long l = len;
            for (int i = 7; i >= 0; i--) f.write((int) ((l >> (8 * i)) & 0xFF));
        }
        byte[] mask = new byte[4];
        rnd.nextBytes(mask);
        f.write(mask);
        byte[] data = payload;
        for (int i = 0; i < len; i++) {
            f.write(data[i] ^ mask[i & 3]);
        }
        out.write(f.toByteArray());
        out.flush();
    }

    public void close() {
        closed = true;
        // Android: socket.close() на TLS-сокете делает сетевую операцию (close_notify),
        // из главного потока это NetworkOnMainThreadException — кнопка «Переподключиться»
        // и выход из приложения. Поэтому из UI-потока закрываем в фоне.
        final Socket s = socket;
        if (s == null) return;
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            Thread t = new Thread(() -> closeSocket(s), "ws-close");
            t.setDaemon(true);
            t.start();
        } else {
            closeSocket(s);
        }
    }

    private static void closeSocket(Socket s) {
        try { s.close(); } catch (Throwable ignored) { }
    }

    private void closeQuietly() {
        Socket s = socket;
        if (s != null) closeSocket(s);
    }
}
