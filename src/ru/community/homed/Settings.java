package ru.community.homed;

import android.content.Context;
import android.content.SharedPreferences;

/** Настройки подключения к HOMEd Web (локальное хранение). */
public class Settings {
    private final SharedPreferences p;

    public Settings(Context ctx) {
        p = ctx.getSharedPreferences("homed", Context.MODE_PRIVATE);
    }

    public String host() { return p.getString("host", ""); }
    public int port() { return p.getInt("port", 8080); }
    public boolean tls() { return p.getBoolean("tls", false); }
    public String user() { return p.getString("user", ""); }
    public String password() { return p.getString("password", ""); }
    public String cookie() { return p.getString("cookie", ""); }
    public String path() { return p.getString("path", "/"); }

    // код 2FA (TOTP) — одноразовый, храним только в памяти на время сеанса подключения
    private volatile String twoFaCode = "";
    public String twoFaCode() { return twoFaCode; }
    public void setTwoFaCode(String c) { twoFaCode = c == null ? "" : c.trim(); }

    public void saveServer(String host, int port, boolean tls, String user, String password) {
        saveServer(host, port, tls, user, password, "/");
    }

    public void saveServer(String host, int port, boolean tls, String user, String password, String path) {
        String pt = (path == null ? "" : path.trim());
        if (pt.isEmpty()) pt = "/";
        if (!pt.startsWith("/")) pt = "/" + pt;
        p.edit()
            .putString("host", host)
            .putInt("port", port)
            .putBoolean("tls", tls)
            .putString("user", user)
            .putString("password", password)
            .putString("path", pt)
            .apply();
    }

    public void saveCookie(String cookie) {
        p.edit().putString("cookie", cookie == null ? "" : cookie).apply();
    }

    // ---- push-уведомления (FCM) ----

    /** FCM-токен устройства (пусто, пока не получен от Play Services). */
    public String fcmToken() { return p.getString("fcm_token", ""); }

    public void saveFcmToken(String token) {
        p.edit().putString("fcm_token", token == null ? "" : token).apply();
    }

    /** Постоянный id устройства для серверного реестра push-токенов. */
    public String deviceId() {
        String id = p.getString("device_id", "");
        if (id == null || id.isEmpty()) {
            id = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            p.edit().putString("device_id", id).apply();
        }
        return id;
    }

    public boolean pushAsked() { return p.getBoolean("push_asked", false); }
    public void setPushAsked() { p.edit().putBoolean("push_asked", true).apply(); }

    public String gridConfig(String serviceKey) {
        return p.getString("grid_" + serviceKey, null);
    }

    /** Версия сохранённой раскладки (для разовых миграций высоты/вида плиток). */
    public int gridVersion(String serviceKey) { return p.getInt("gridver_" + serviceKey, 0); }

    public void saveGridVersion(String serviceKey, int v) { p.edit().putInt("gridver_" + serviceKey, v).apply(); }

    public String autoDraft() {
        return p.getString("auto_draft", null);
    }

    public void saveAutoDraft(String json) {
        if (json == null) p.edit().remove("auto_draft").apply();
        else p.edit().putString("auto_draft", json).apply();
    }

    public void clearAutoDraft() {
        p.edit().remove("auto_draft").apply();
    }

    public void saveGridConfig(String serviceKey, String json) {
        if (json == null) p.edit().remove("grid_" + serviceKey).apply();
        else p.edit().putString("grid_" + serviceKey, json).apply();
    }
}
