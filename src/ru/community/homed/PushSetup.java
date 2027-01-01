package ru.community.homed;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

/**
 * Установка/остановка push-агента на homed из приложения.
 * enroll на VPS (POST /v1/enroll без ключа) -> временная автоматизация HOMEd с shell-действием
 * (отсоединённый sh -c в root-cgroup, чтобы procd не убил потомков) -> опрос лога -> удаление автоматизации.
 * Ключ установки не логируется и не показывается.
 */
public class PushSetup {
    public static final String ENROLL_URL = "https://push.bond-ma.ru/v1/enroll";
    public static final String AGENT_URL = "https://push.bond-ma.ru/agent/push_agent.py";
    public static final String IPK_BASE = "https://push.bond-ma.ru/agent/";
    public static final String IPK_VERSION = "1.0.1";
    /** Архитектуры opkg (OpenWrt), под которые есть пакет homed-service-push (case-шаблон для установщика). */
    public static final String IPK_ARCHS_CASE =
            "aarch64_generic|arm_cortex-a7_neon-vfpv4|arm_cortex-a9_neon|mips_24kc|mipsel_24kc";
    /** Архитектуры Debian/apt, под которые есть пакет homed-service-push (.deb). */
    public static final String DEB_ARCHS_CASE = "amd64|arm64|aarch64|armhf|riscv64";

    public static final String AUTO_NAME = "HOMEd Android: push-агент";
    private static final String SCENE_RUN = "homed-android-push";
    private static final String SCENE_STATUS = "homed-android-push-status";
    private static final String STATE_STATUS = "homed_android_push_status";
    private static final String LOG_PATH = "/tmp/homed-push-install.log";
    private static final int SCRIPT_TIMEOUT = 180;

    private static final int PHASE_IDLE = 0, PHASE_ENROLL = 1, PHASE_SCRIPT = 2,
            PHASE_WAIT_AGENT = 3, PHASE_WAIT_REGISTER = 4;

    public interface Callback {
        void onPushSetupChanged();
    }

    private static final String INIT_SCRIPT =
            "#!/bin/sh /etc/rc.common\n"
            + "# homed-push-agent: MQTT homed -> HTTPS релей push.bond-ma.ru\n"
            + "START=95\n"
            + "USE_PROCD=1\n"
            + "\n"
            + "start_service() {\n"
            + "\tprocd_open_instance\n"
            + "\tprocd_set_param command /usr/bin/python3 /root/homed-push/push_agent.py\n"
            + "\tprocd_set_param respawn 3600 5 5\n"
            + "\tprocd_set_param stdout 1\n"
            + "\tprocd_set_param stderr 1\n"
            + "\tprocd_set_param nice 5\n"
            + "\tprocd_close_instance\n"
            + "}\n";

    private final Context ctx;
    private final HomedClient client;
    private final Settings settings;
    private final Callback cb;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean running = false;
    private boolean stopMode = false;
    private int phase = PHASE_IDLE;
    private String state = "";
    private String log = "";
    private String autoKey = null;
    private long phaseStart = 0;
    private long scriptStart = 0;
    private long prevRegAt = 0;
    private boolean tokenSent = false;
    private String automErr = null;
    private String staleState = null;  // прошлое значение homed_android_push_status (HOMEd хранит его между запусками)

    public PushSetup(Context ctx, HomedClient client, Settings settings, Callback cb) {
        this.ctx = ctx;
        this.client = client;
        this.settings = settings;
        this.cb = cb;
    }

    public boolean isRunning() { return running; }
    public String state() { return state; }
    public String log() { return log; }

    /** Онлайн-сервисы automation, отсортированные по ключу (с host-инстансом). */
    public static java.util.List<Model.Service> automationServices(HomedClient client) {
        java.util.List<Model.Service> out = new java.util.ArrayList<>();
        for (Model.Service s : client.model.serviceList()) {
            if ("automation".equals(s.name) && s.online) out.add(s);
        }
        java.util.Collections.sort(out, (a, b) -> a.key.compareToIgnoreCase(b.key));
        return out;
    }

    private void changed() {
        if (cb != null) cb.onPushSetupChanged();
    }

    private void fail(String msg) {
        running = false;
        phase = PHASE_IDLE;
        state = msg;
        removeAutomation();
        changed();
    }

    /** Отмена по событию HOMEd (incompleteData и т.п.). */
    public void reject(String msg) {
        if (!running) return;
        automErr = msg;
    }

    private Model.Service currentAutoService() {
        return autoKey == null ? null : client.model.services.get(autoKey);
    }

    private String findAutoUuid(Model.Service as) {
        if (as == null || as.automations == null) return "";
        for (int i = 0; i < as.automations.length(); i++) {
            JSONObject a = as.automations.optJSONObject(i);
            if (a != null && AUTO_NAME.equals(a.optString("name", ""))) return a.optString("uuid", "");
        }
        return "";
    }

    private void publishAuto(String action, String field, String value) {
        Model.Service as = currentAutoService();
        if (as == null) return;
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("action", action);
            cmd.put(field, value);
            client.publish("command/" + as.key, cmd);
        } catch (Exception ignored) { }
    }

    private void removeAutomation() {
        String uuid = findAutoUuid(currentAutoService());
        if (!uuid.isEmpty()) publishAuto("removeAutomation", "automation", uuid);
    }

    // ---------------- установка ----------------

    public void startInstall(final Model.Service as, final String name, final String device) {
        if (running || as == null) return;
        running = true;
        stopMode = false;
        phase = PHASE_ENROLL;
        autoKey = as.key;
        state = "получение ключа установки…";
        log = "";
        tokenSent = false;
        automErr = null;
        prevRegAt = 0;
        changed();
        new Thread(() -> {
            String err = null, iid = null, key = null;
            HttpURLConnection c = null;
            try {
                JSONObject req = new JSONObject();
                req.put("name", name);
                req.put("device", device);
                byte[] data = req.toString().getBytes("UTF-8");
                c = (HttpURLConnection) new URL(ENROLL_URL).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                c.setRequestProperty("User-Agent", "HOMEd-Android");
                OutputStream os = c.getOutputStream();
                os.write(data);
                os.close();
                int code = c.getResponseCode();
                String body = readBody(c);
                if (code == 200) {
                    JSONObject j = new JSONObject(body);
                    iid = j.optString("install_id", "");
                    key = j.optString("key", "");
                    if (iid.isEmpty() || key.isEmpty()) err = "сервер вернул неполный ответ";
                } else if (code == 429) {
                    err = "сервер push временно не даёт создать установку (лимит запросов) — попробуйте позже";
                } else {
                    String e = "";
                    try { e = new JSONObject(body).optString("error", ""); } catch (Exception ignored) { }
                    err = "сервер push отказал (HTTP " + code + (e.isEmpty() ? "" : ": " + e) + ")";
                }
            } catch (Exception e) {
                err = "нет связи с сервером push: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            } finally {
                if (c != null) c.disconnect();
            }
            final String ferr = err, fiid = iid, fkey = key;
            handler.post(() -> {
                if (!running) return;
                if (ferr != null) {
                    running = false;
                    phase = PHASE_IDLE;
                    state = ferr;
                    changed();
                    return;
                }
                try {
                    String script = buildInstallScript(fiid, fkey);
                    startScript(script);
                } catch (Exception e) {
                    running = false;
                    phase = PHASE_IDLE;
                    state = "ошибка подготовки скрипта: " + e.getMessage();
                    changed();
                }
            });
        }, "push-enroll").start();
    }

    private static String readBody(HttpURLConnection c) {
        try {
            InputStream is = c.getErrorStream();
            if (is == null) is = c.getInputStream();
            if (is == null) return "";
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String ln;
            while ((ln = br.readLine()) != null) sb.append(ln);
            br.close();
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private String buildInstallScript(String installId, String key) throws Exception {
        JSONObject cfg = new JSONObject();
        cfg.put("install_id", installId);
        cfg.put("key", key);
        cfg.put("api_base", "https://push.bond-ma.ru");
        cfg.put("mqtt_host", "127.0.0.1");
        cfg.put("mqtt_port", 1883);
        cfg.put("topic_register", "homed/push/register");
        cfg.put("topic_notify", "homed/push/notify");
        cfg.put("topic_agent", "homed/push/agent");
        cfg.put("topic_last_register", "homed/push/last_register");
        cfg.put("keepalive", 60);
        String cfgB64 = Base64.encodeToString(cfg.toString().getBytes("UTF-8"), Base64.NO_WRAP);
        String initB64 = Base64.encodeToString(INIT_SCRIPT.getBytes("UTF-8"), Base64.NO_WRAP);
        String conf = "[log]\n"
                + "enabled=false\n"
                + "file=/var/log/homed.log\n\n"
                + "[mqtt]\n"
                + "host=127.0.0.1\n"
                + "port=1883\n"
                + "username=\n"
                + "password=\n"
                + "prefix=homed\n"
                + "instance=\n\n"
                + "[push]\n"
                + "api_base=https://push.bond-ma.ru\n"
                + "install_id=" + installId + "\n"
                + "key=" + key + "\n"
                + "ca_file=/etc/ssl/certs/ca-certificates.crt\n"
                + "topic_register=homed/push/register\n"
                + "topic_notify=homed/push/notify\n"
                + "topic_agent=homed/push/agent\n"
                + "topic_last_register=homed/push/last_register\n";
        String confB64 = Base64.encodeToString(conf.getBytes("UTF-8"), Base64.NO_WRAP);
        return "#!/bin/sh\n"
                + "sh -c '\n"
                + "  echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null\n"
                + "  LOG=" + LOG_PATH + "\n"
                + "  {\n"
                + "    echo \"=== start $(date) ===\"\n"
                + "    TS=$(date +%s)\n"
                + "    if [ -d /root/homed-push ]; then cp -a /root/homed-push /root/homed-push.bkup-$TS 2>/dev/null; fi\n"
                + "    if [ -f /etc/init.d/homed-push-agent ]; then cp -a /etc/init.d/homed-push-agent /etc/init.d/homed-push-agent.bkup-$TS 2>/dev/null; fi\n"
                + "    if [ -f /etc/homed/homed-push.conf ]; then cp -a /etc/homed/homed-push.conf /etc/homed/homed-push.conf.bkup-$TS 2>/dev/null; fi\n"
                + "    [ -x /etc/init.d/homed-push-agent ] && /etc/init.d/homed-push-agent stop 2>/dev/null\n"
                + "    PKG_MGR=\"\"\n"
                + "    ARCH=\"\"\n"
                + "    if command -v opkg >/dev/null 2>&1; then\n"
                + "      for w in $(opkg print-architecture 2>/dev/null); do\n"
                + "        case \"$w\" in\n"
                + "          " + IPK_ARCHS_CASE + ") ARCH=\"$w\"; PKG_MGR=\"opkg\"; break;;\n"
                + "        esac\n"
                + "      done\n"
                + "    fi\n"
                + "    if [ -z \"$ARCH\" ] && command -v apk >/dev/null 2>&1; then\n"
                + "      for w in $(cat /etc/apk/arch 2>/dev/null); do\n"
                + "        case \"$w\" in\n"
                + "          " + IPK_ARCHS_CASE + ") ARCH=\"$w\"; PKG_MGR=\"apk\"; break;;\n"
                + "        esac\n"
                + "      done\n"
                + "    fi\n"
                + "    if [ -z \"$ARCH\" ] && command -v dpkg >/dev/null 2>&1; then\n"
                + "      for w in $(dpkg --print-architecture 2>/dev/null); do\n"
                + "        case \"$w\" in\n"
                + "          " + DEB_ARCHS_CASE + ") ARCH=\"$w\"; PKG_MGR=\"deb\"; break;;\n"
                + "        esac\n"
                + "      done\n"
                + "    fi\n"
                + "    if [ -z \"$ARCH\" ]; then echo \"пакет: подходящей архитектуры нет (или нет opkg/apk/dpkg) — пойдёт python-агент\"; fi\n"
                + "    IPK_OK=0\n"
                + "    if [ \"$PKG_MGR\" = \"opkg\" ]; then\n"
                + "      PKG_URL=\"" + IPK_BASE + "homed-service-push_" + IPK_VERSION + "_${ARCH}.ipk\"\n"
                + "      echo \"пакет: ставлю Qt-сервис homed-service-push ($ARCH, opkg)\"\n"
                + "      rm -f /tmp/homed-push.ipk\n"
                + "      wget -q -T 20 -O /tmp/homed-push.ipk \"$PKG_URL\" 2>/dev/null || \\\n"
                + " curl -fsS --max-time 25 -o /tmp/homed-push.ipk \"$PKG_URL\" 2>/dev/null || \\\n"
                + " /usr/bin/python3 -c \"import urllib.request;open(\\\"/tmp/homed-push.ipk\\\",\\\"wb\\\").write(urllib.request.urlopen(\\\"$PKG_URL\\\",timeout=25).read())\" 2>/dev/null\n"
                + "      if [ -s /tmp/homed-push.ipk ] && [ $(wc -c < /tmp/homed-push.ipk) -gt 5000 ]; then\n"
                + "        mkdir -p /etc/homed\n"
                + "        echo \"" + confB64 + "\" | base64 -d > /etc/homed/homed-push.conf\n"
                + "        chmod 600 /etc/homed/homed-push.conf\n"
                + "        if opkg install --force-reinstall /tmp/homed-push.ipk; then IPK_OK=1; echo \"opkg install: ok\"; else echo \"opkg install: ошибка\"; fi\n"
                + "      else\n"
                + "        echo \"ipk: не удалось скачать\"\n"
                + "      fi\n"
                + "    fi\n"
                + "    if [ \"$PKG_MGR\" = \"apk\" ]; then\n"
                + "      PKG_URL=\"" + IPK_BASE + "homed-service-push_" + IPK_VERSION + "_${ARCH}.apk\"\n"
                + "      echo \"пакет: ставлю Qt-сервис homed-service-push ($ARCH, apk)\"\n"
                + "      rm -f /tmp/homed-push.apk\n"
                + "      wget -q -T 20 -O /tmp/homed-push.apk \"$PKG_URL\" 2>/dev/null || \\\n"
                + " curl -fsS --max-time 25 -o /tmp/homed-push.apk \"$PKG_URL\" 2>/dev/null || \\\n"
                + " /usr/bin/python3 -c \"import urllib.request;open(\\\"/tmp/homed-push.apk\\\",\\\"wb\\\").write(urllib.request.urlopen(\\\"$PKG_URL\\\",timeout=25).read())\" 2>/dev/null\n"
                + "      if [ -s /tmp/homed-push.apk ] && [ $(wc -c < /tmp/homed-push.apk) -gt 5000 ]; then\n"
                + "        APK_ADD=0\n"
                + "        if apk add --allow-untrusted --no-network /tmp/homed-push.apk; then APK_ADD=1; echo \"apk add: ok\"; else\n"
                + "          if apk add --allow-untrusted /tmp/homed-push.apk; then APK_ADD=1; echo \"apk add: ok (с сетью)\"; else echo \"apk add: ошибка\"; fi\n"
                + "        fi\n"
                + "        if [ \"$APK_ADD\" = 1 ]; then\n"
                + "          IPK_OK=1\n"
                + "          mkdir -p /etc/homed\n"
                + "          echo \"" + confB64 + "\" | base64 -d > /etc/homed/homed-push.conf\n"
                + "          chmod 600 /etc/homed/homed-push.conf\n"
                + "          /etc/init.d/homed-push-agent restart 2>/dev/null\n"
                + "        fi\n"
                + "      else\n"
                + "        echo \"apk: не удалось скачать\"\n"
                + "      fi\n"
                + "    fi\n"
                + "    if [ \"$PKG_MGR\" = \"deb\" ]; then\n"
                + "      PKG_URL=\"" + IPK_BASE + "homed-service-push_" + IPK_VERSION + "_${ARCH}.deb\"\n"
                + "      echo \"пакет: ставлю Qt-сервис homed-service-push ($ARCH, deb)\"\n"
                + "      rm -f /tmp/homed-push.deb\n"
                + "      wget -q -T 20 -O /tmp/homed-push.deb \"$PKG_URL\" 2>/dev/null || \\\n"
                + " curl -fsS --max-time 25 -o /tmp/homed-push.deb \"$PKG_URL\" 2>/dev/null || \\\n"
                + " /usr/bin/python3 -c \"import urllib.request;open(\\\"/tmp/homed-push.deb\\\",\\\"wb\\\").write(urllib.request.urlopen(\\\"$PKG_URL\\\",timeout=25).read())\" 2>/dev/null\n"
                + "      if [ -s /tmp/homed-push.deb ] && [ $(wc -c < /tmp/homed-push.deb) -gt 5000 ]; then\n"
                + "        mkdir -p /etc/homed\n"
                + "        echo \"" + confB64 + "\" | base64 -d > /etc/homed/homed-push.conf\n"
                + "        chmod 600 /etc/homed/homed-push.conf\n"
                + "        if dpkg --force-confold -i /tmp/homed-push.deb; then IPK_OK=1; echo \"dpkg: ok\"; else\n"
                + "          if DEBIAN_FRONTEND=noninteractive apt-get install -y -o Dpkg::Options::=--force-confold /tmp/homed-push.deb; then echo \"apt: ok\"; else echo \"apt: ошибка\"; fi\n"
                + "          if [ -x /usr/bin/homed-push ] && dpkg -s homed-service-push 2>/dev/null | grep -q \"install ok installed\"; then IPK_OK=1; fi\n"
                + "        fi\n"
                + "      else\n"
                + "        echo \"deb: не удалось скачать\"\n"
                + "      fi\n"
                + "    fi\n"
                + "    if [ \"$IPK_OK\" = 1 ]; then\n"
                + "      if [ \"$PKG_MGR\" = \"deb\" ]; then\n"
                + "        systemctl daemon-reload 2>/dev/null\n"
                + "        systemctl enable homed-push 2>/dev/null\n"
                + "        systemctl restart homed-push 2>/dev/null\n"
                + "      else\n"
                + "        /etc/init.d/homed-push-agent enable\n"
                + "        /etc/init.d/homed-push-agent start\n"
                + "      fi\n"
                + "      sleep 2\n"
                + "      PID=$(pidof homed-push 2>/dev/null)\n"
                + "      echo \"homed-push pid: ${PID:-нет}\"\n"
                + "      if [ \"$PKG_MGR\" = \"deb\" ]; then\n"
                + "        journalctl -u homed-push -n 4 --no-pager 2>/dev/null\n"
                + "      else\n"
                + "        logread 2>/dev/null | grep -iE \"homed-push|push:|Starting version\" | tail -n 4\n"
                + "      fi\n"
                + "      echo \"=== DONE rc=0 $(date) ===\"\n"
                + "      exit 0\n"
                + "    fi\n"
                + "    echo \"fallback: python-агент\"\n"
                + "    mkdir -p /root/homed-push\n"
                + "    rm -f /root/homed-push/push_agent.py.new\n"
                + "    wget -q -T 20 -O /root/homed-push/push_agent.py.new " + AGENT_URL + " 2>/dev/null || \\\n"
                + " curl -fsS --max-time 25 -o /root/homed-push/push_agent.py.new " + AGENT_URL + " 2>/dev/null || \\\n"
                + " /usr/bin/python3 -c \"import urllib.request;open(\\\"/root/homed-push/push_agent.py.new\\\",\\\"wb\\\").write(urllib.request.urlopen(\\\"" + AGENT_URL + "\\\",timeout=25).read())\" 2>/dev/null\n"
                + "    if [ ! -s /root/homed-push/push_agent.py.new ]; then echo \"ERR: не удалось скачать push_agent.py\"; echo \"=== DONE rc=2 $(date) ===\"; exit 2; fi\n"
                + "    if ! grep -q \"def run()\" /root/homed-push/push_agent.py.new; then echo \"ERR: скачанный файл не похож на агента\"; echo \"=== DONE rc=3 $(date) ===\"; exit 3; fi\n"
                + "    mv /root/homed-push/push_agent.py.new /root/homed-push/push_agent.py\n"
                + "    chmod 755 /root/homed-push/push_agent.py\n"
                + "    echo \"" + cfgB64 + "\" | base64 -d > /root/homed-push/agent.json\n"
                + "    chmod 600 /root/homed-push/agent.json\n"
                + "    echo \"" + initB64 + "\" | base64 -d > /etc/init.d/homed-push-agent\n"
                + "    chmod 755 /etc/init.d/homed-push-agent\n"
                + "    /etc/init.d/homed-push-agent enable\n"
                + "    /etc/init.d/homed-push-agent start\n"
                + "    sleep 2\n"
                + "    tail -n 3 /root/homed-push/agent.log 2>/dev/null\n"
                + "    echo \"=== DONE rc=0 $(date) ===\"\n"
                + "  } > $LOG 2>&1\n"
                + "' >/dev/null 2>&1 &\n"
                + "echo started\n";
    }

    private String buildStopScript() {
        return "#!/bin/sh\n"
                + "sh -c '\n"
                + "  echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null\n"
                + "  LOG=" + LOG_PATH + "\n"
                + "  {\n"
                + "    echo \"=== start $(date) ===\"\n"
                + "    TS=$(date +%s)\n"
                + "    RC=0\n"
                + "    if [ -f /lib/systemd/system/homed-push.service ] || [ -f /etc/systemd/system/homed-push.service ]; then\n"
                + "      systemctl disable --now homed-push 2>/dev/null || RC=1\n"
                + "      rm -f /etc/systemd/system/multi-user.target.wants/homed-push.service 2>/dev/null || RC=1\n"
                + "      systemctl daemon-reload 2>/dev/null || RC=1\n"
                + "    fi\n"
                + "    if [ -x /etc/init.d/homed-push-agent ]; then\n"
                + "      /etc/init.d/homed-push-agent stop 2>/dev/null || RC=1\n"
                + "      /etc/init.d/homed-push-agent disable 2>/dev/null || RC=1\n"
                + "      mv /etc/init.d/homed-push-agent /root/homed-push/homed-push-agent.init.bkup-$TS 2>/dev/null || RC=1\n"
                + "    fi\n"
                + "    if [ -f /root/homed-push/agent.json ]; then mv /root/homed-push/agent.json /root/homed-push/agent.json.bkup-$TS 2>/dev/null || RC=1; fi\n"
                + "    if pidof homed-push >/dev/null 2>&1; then echo \"ERR: сервис homed-push всё ещё работает\"; RC=1; fi\n"
                + "    echo \"=== DONE rc=$RC $(date) ===\"\n"
                + "  } > $LOG 2>&1\n"
                + "' >/dev/null 2>&1 &\n"
                + "echo started\n";
    }

    public void startStop(final Model.Service as) {
        if (running || as == null) return;
        running = true;
        stopMode = true;
        autoKey = as.key;
        state = "остановка агента…";
        log = "";
        automErr = null;
        try {
            startScript(buildStopScript());
        } catch (Exception e) {
            running = false;
            state = "ошибка: " + e.getMessage();
            changed();
        }
    }

    private void startScript(String script) throws Exception {
        JSONObject a = buildAutomation(script);
        Model.Service as = currentAutoService();
        if (as == null) throw new Exception("сервис automation недоступен");
        staleState = as.states == null ? "" : as.states.optString(STATE_STATUS, "");
        JSONObject cmd = new JSONObject();
        cmd.put("action", "updateAutomation");
        cmd.put("automation", findAutoUuid(as));
        cmd.put("data", a);
        client.publish("command/" + as.key, cmd);
        phase = PHASE_SCRIPT;
        scriptStart = System.currentTimeMillis();
        phaseStart = scriptStart;
        state = "выполнение на homed…";
        changed();
        handler.postDelayed(() -> {
            if (!running || phase != PHASE_SCRIPT) return;
            publishAuto("callScene", "scene", SCENE_RUN);
            handler.postDelayed(poller, 2500);
        }, 1500);
    }

    private JSONObject buildAutomation(String script) throws Exception {
        JSONObject a = new JSONObject();
        a.put("name", AUTO_NAME);
        a.put("active", true);
        a.put("log", false);
        a.put("mode", "single");
        JSONArray tr = new JSONArray();
        JSONObject t1 = new JSONObject();
        t1.put("type", "scene"); t1.put("scene", SCENE_RUN); t1.put("name", "run"); t1.put("active", true);
        JSONObject t2 = new JSONObject();
        t2.put("type", "scene"); t2.put("scene", SCENE_STATUS); t2.put("name", "status"); t2.put("active", true);
        tr.put(t1); tr.put(t2);
        JSONArray ac = new JSONArray();
        JSONObject sh = new JSONObject();
        sh.put("type", "shell"); sh.put("command", script); sh.put("timeout", SCRIPT_TIMEOUT);
        sh.put("active", true); sh.put("triggerName", "run");
        ac.put(sh);
        JSONObject st1 = new JSONObject();
        st1.put("type", "state"); st1.put("name", "homed_android_push");
        st1.put("value", "{{ shellOutput }}"); st1.put("active", true); st1.put("triggerName", "run");
        ac.put(st1);
        JSONObject sh2 = new JSONObject();
        sh2.put("type", "shell");
        sh2.put("command", "tail -n 30 " + LOG_PATH + " 2>/dev/null || echo \"лог пока пуст\"");
        sh2.put("timeout", 10); sh2.put("active", true); sh2.put("triggerName", "status");
        ac.put(sh2);
        JSONObject st2 = new JSONObject();
        st2.put("type", "state"); st2.put("name", STATE_STATUS);
        st2.put("value", "{{ shellOutput }}"); st2.put("active", true); st2.put("triggerName", "status");
        ac.put(st2);
        a.put("triggers", tr);
        a.put("actions", ac);
        a.put("conditions", new JSONArray());
        return a;
    }

    private final Runnable poller = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (automErr != null) {
                fail(automErr);
                return;
            }
            Model.Service as = currentAutoService();
            if (as == null) {
                fail("сервис automation недоступен");
                return;
            }
            long now = System.currentTimeMillis();
            if (phase == PHASE_SCRIPT) {
                String st = as.states == null ? "" : as.states.optString(STATE_STATUS, "");
                if (!st.isEmpty() && !st.equals(staleState)) log = st;
                boolean done = log.contains("=== DONE");
                if (done) {
                    int idx = log.lastIndexOf("=== DONE");
                    String tail = log.substring(idx);
                    boolean ok = tail.contains("rc=0");
                    if (!ok) {
                        String errLine = "";
                        for (String ln : log.split("\n")) if (ln.startsWith("ERR:")) errLine = ln.trim();
                        fail(errLine.isEmpty() ? "установка не удалась (см. лог)" : errLine);
                        return;
                    }
                    if (stopMode) {
                        running = false;
                        phase = PHASE_IDLE;
                        state = "агент остановлен (файлы в /root/homed-push оставлены в бэкапе)";
                        removeAutomation();
                        changed();
                        return;
                    }
                    phase = PHASE_WAIT_AGENT;
                    phaseStart = now;
                    state = "ждём выхода агента на связь…";
                    changed();
                    handler.postDelayed(this, 1000);
                    return;
                }
                if (now - scriptStart > 3 * 60 * 1000L) {
                    fail("не дождались завершения установки — см. лог");
                    return;
                }
                state = "выполнение на homed…";
                changed();
                publishAuto("callScene", "scene", SCENE_STATUS);
                handler.postDelayed(this, 2500);
                return;
            }
            if (phase == PHASE_WAIT_AGENT) {
                if (client.pushAgentOnline) {
                    String tok = settings.fcmToken();
                    if (tok == null || tok.isEmpty()) {
                        running = false;
                        phase = PHASE_IDLE;
                        state = "агент установлен и на связи; FCM-токен ещё не получен — отправится автоматически";
                        removeAutomation();
                        changed();
                        return;
                    }
                    if (!tokenSent) {
                        tokenSent = true;
                        prevRegAt = client.pushRegisteredAt;
                        client.sendPushToken(tok);
                    }
                    phase = PHASE_WAIT_REGISTER;
                    phaseStart = now;
                    handler.postDelayed(this, 1000);
                    return;
                }
                if (now - phaseStart > 20000L) {
                    running = false;
                    phase = PHASE_IDLE;
                    state = "агент установлен, но не вышел на связь (проверьте позже)";
                    removeAutomation();
                    changed();
                    return;
                }
                handler.postDelayed(this, 1000);
                return;
            }
            if (phase == PHASE_WAIT_REGISTER) {
                long cur = client.pushRegisteredAt;
                boolean ok = prevRegAt > 0 ? cur > prevRegAt : cur > 0;
                if (ok) {
                    running = false;
                    phase = PHASE_IDLE;
                    state = "готово: агент на homed работает, токен зарегистрирован";
                    removeAutomation();
                    changed();
                    return;
                }
                if (now - phaseStart > 15000L) {
                    running = false;
                    phase = PHASE_IDLE;
                    state = "агент установлен и на связи; подтверждение регистрации токена не пришло (проверьте тестовым пушем)";
                    removeAutomation();
                    changed();
                    return;
                }
                handler.postDelayed(this, 1000);
            }
        }
    };
}
