package ru.community.homed;

import android.app.Application;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Диагностическая обвязка (0.27-diag): перехват необработанных исключений.
 * Ставится в attachBaseContext — до инициализации ContentProvider-ов (в т.ч. FirebaseInitProvider).
 * Текст краша пишется в files/crash-last.txt (+ внешний каталог) и отправляется на push.bond-ma.ru/v1/crash.
 */
public class HomedApp extends Application {
    private static final String CRASH_URL = "https://push.bond-ma.ru/v1/crash";
    private static final String FILE_NAME = "crash-last.txt";
    private static final String SHOWN_NAME = "crash-shown.txt";
    private static final int MAX_STACK_CHARS = 28000;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        try {
            final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                @Override
                public void uncaughtException(Thread t, Throwable e) {
                    try {
                        handleCrash(base, t, e);
                    } catch (Throwable ignored) {
                        // ошибка в самом обработчике не должна мешать системному падению
                    }
                    if (prev != null) {
                        prev.uncaughtException(t, e);
                    } else {
                        Log.e("HOMEdCrash", "unhandled exception", e);
                        android.os.Process.killProcess(android.os.Process.myPid());
                        System.exit(10);
                    }
                }
            });
        } catch (Throwable ignored) { }
    }

    private static String versionName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName + " (" + pi.versionCode + ")";
        } catch (Throwable ex) {
            return "?";
        }
    }

    private static void handleCrash(Context ctx, Thread t, Throwable e) {
        String version = versionName(ctx);
        String device = Build.MANUFACTURER + " " + Build.MODEL;
        String android = "Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")";
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
        String threadName = t != null ? t.getName() : "?";

        StringBuilder sb = new StringBuilder();
        sb.append("version: ").append(version).append('\n');
        sb.append("device: ").append(device).append('\n');
        sb.append("android: ").append(android).append('\n');
        sb.append("time: ").append(when).append('\n');
        sb.append("thread: ").append(threadName).append('\n');
        sb.append("stack:\n");
        try {
            sb.append(Log.getStackTraceString(e));
        } catch (Throwable ex) {
            sb.append(String.valueOf(e));
        }
        Throwable cause = e != null ? e.getCause() : null;
        int depth = 0;
        while (cause != null && depth < 5) {
            sb.append("Caused by: ");
            try {
                sb.append(Log.getStackTraceString(cause));
            } catch (Throwable ex) {
                sb.append(String.valueOf(cause));
            }
            cause = cause.getCause();
            depth++;
        }
        String text = sb.toString();
        if (text.length() > MAX_STACK_CHARS) text = text.substring(0, MAX_STACK_CHARS) + "\n... (truncated)";

        writeFile(new File(ctx.getFilesDir(), FILE_NAME), text);
        try {
            File ext = ctx.getExternalFilesDir(null);
            if (ext != null) writeFile(new File(ext, FILE_NAME), text);
        } catch (Throwable ignored) { }

        try {
            final String fv = version, fd = device, fa = android, ft = threadName, fs = text;
            Thread th = new Thread(() -> sendCrash(fv, fd, fa, ft, fs), "homed-crash-send");
            th.start();
            th.join(6000);
        } catch (Throwable ignored) { }
    }

    private static void writeFile(File f, String text) {
        OutputStream os = null;
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            os = new FileOutputStream(f, false);
            os.write(text.getBytes(StandardCharsets.UTF_8));
            os.flush();
        } catch (Throwable ignored) {
        } finally {
            if (os != null) try { os.close(); } catch (Throwable ignored) { }
        }
    }

    /** Диагностика (не крэш): отправить текст на /v1/crash через фоновый поток. */
    public static void sendDiag(Context ctx, String tag, String text) {
        try {
            final String t = "diag:" + versionName(ctx) + ":" + tag;
            final String dev = Build.MANUFACTURER + " " + Build.MODEL;
            final String and = "Android " + Build.VERSION.RELEASE;
            final String th = Thread.currentThread().getName();
            final String tx = text;
            Thread w = new Thread(() -> sendCrash(t, dev, and, th, tx), "homed-diag");
            w.setDaemon(true);
            w.start();
            // без join: sendDiag зовётся из главного потока (тап по уведомлению) — ожидание 6 с давало ANR
        } catch (Throwable ignored) { }
    }

    private static void sendCrash(String version, String device, String android, String threadName, String stack) {
        HttpURLConnection conn = null;
        try {
            JSONObject obj = new JSONObject();
            obj.put("version", version);
            obj.put("device", device);
            obj.put("android", android);
            obj.put("thread", threadName);
            obj.put("ts", System.currentTimeMillis() / 1000L);
            obj.put("stack", stack);
            byte[] body = obj.toString().getBytes(StandardCharsets.UTF_8);
            if (body.length > 32000) body = new byte[0]; // не отправляем, если не влезло
            conn = (HttpURLConnection) new URL(CRASH_URL).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(8000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setFixedLengthStreamingMode(body.length);
            OutputStream os = conn.getOutputStream();
            os.write(body);
            os.flush();
            os.close();
            conn.getResponseCode();
        } catch (Throwable ignored) {
            // сети нет — остаётся файл crash-last.txt
        } finally {
            if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) { }
        }
    }

    /** Забрать текст краша прошлого запуска и пометить показанным. null, если краша не было. */
    static String takePendingCrash(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), FILE_NAME);
            if (!f.exists()) return null;
            String text = null;
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) > 0) buf.write(b, 0, n);
                text = buf.toString("UTF-8");
            } finally {
                in.close();
            }
            File shown = new File(ctx.getFilesDir(), SHOWN_NAME);
            if (shown.exists()) shown.delete();
            if (!f.renameTo(shown)) f.delete();
            return text != null && text.trim().isEmpty() ? null : text;
        } catch (Throwable ex) {
            return null;
        }
    }
}
