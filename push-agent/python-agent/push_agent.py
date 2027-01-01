#!/usr/bin/env python3
"""Агент homed-push для HOMEd-хоста (OpenWrt): MQTT -> HTTPS-релей на VPS.

Слушает MQTT-брокер локального homed:
  homed/push/register  {"token": "...", "device": "Xiaomi 13T"}  -> POST /v1/register
  homed/push/notify    {"title": "...", "body": "..."}          -> POST /v1/notify
Постит на VPS (https://push.bond-ma.ru) с ключом своей установки (agent.json).

Только stdlib (свой минимальный MQTT 3.1.1 клиент поверх сокета).
Запуск: python3 /root/homed-push/push_agent.py
"""
import json
import os
import queue
import random
import socket
import ssl
import struct
import sys
import threading
import time
import urllib.error
import urllib.request

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
CFG_PATH = os.environ.get("HOMED_PUSH_AGENT_CFG", os.path.join(BASE_DIR, "agent.json"))
LOG_PATH = os.environ.get("HOMED_PUSH_AGENT_LOG", os.path.join(BASE_DIR, "agent.log"))
MAX_LOG = 512 * 1024

DEFAULTS = {
    "api_base": "https://push.bond-ma.ru",
    "mqtt_host": "127.0.0.1",
    "mqtt_port": 1883,
    "topic_register": "homed/push/register",
    "topic_notify": "homed/push/notify",
    "topic_agent": "homed/push/agent",
    "topic_last_register": "homed/push/last_register",
    "topic_ping": "homed/push/ping",
    "keepalive": 60,
}
VERSION = "1.1"


def log(msg):
    line = "%s %s" % (time.strftime("%Y-%m-%d %H:%M:%S"), msg)
    try:
        try:
            if os.path.exists(LOG_PATH) and os.path.getsize(LOG_PATH) > MAX_LOG:
                os.replace(LOG_PATH, LOG_PATH + ".1")
        except Exception:
            pass
        with open(LOG_PATH, "a", encoding="utf-8") as f:
            f.write(line + "\n")
    except Exception:
        pass
    try:
        sys.stderr.write(line + "\n")
        sys.stderr.flush()
    except Exception:
        pass


def load_cfg():
    with open(CFG_PATH, "r", encoding="utf-8") as f:
        cfg = json.load(f)
    for k, v in DEFAULTS.items():
        cfg.setdefault(k, v)
    if not cfg.get("key"):
        raise SystemExit("agent.json: нет key (ключ установки)")
    return cfg


# ---------------- HTTPS ----------------

_CTX_CACHE = [None]


def _ssl_ctx(cfg):
    if _CTX_CACHE[0] is None:
        ca = cfg.get("ca_file")
        if ca and os.path.exists(ca):
            _CTX_CACHE[0] = ssl.create_default_context(cafile=ca)
        else:
            _CTX_CACHE[0] = ssl.create_default_context()
    return _CTX_CACHE[0]

def http_post(cfg, path, payload, timeout=15):
    """POST JSON на VPS. Возвращает (code, body-text) либо (0, error)."""
    url = cfg["api_base"].rstrip("/") + path
    data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(url, data=data, method="POST", headers={
        "Content-Type": "application/json; charset=utf-8",
        "Authorization": "Bearer " + cfg["key"],
        "User-Agent": "homed-push-agent/1.0",
    })
    last = None
    ctx = _ssl_ctx(cfg)
    for attempt in range(3):
        try:
            try:
                with urllib.request.urlopen(req, timeout=timeout, context=ctx) as r:
                    return r.status, r.read(2048).decode("utf-8", "replace")
            except TypeError:
                # старый urllib без context у urlopen
                with urllib.request.urlopen(req, timeout=timeout) as r:
                    return r.status, r.read(2048).decode("utf-8", "replace")
        except urllib.error.HTTPError as e:
            body = ""
            try:
                body = e.read(512).decode("utf-8", "replace")
            except Exception:
                pass
            if e.code in (429, 500, 502, 503, 504):
                last = "HTTP %d" % e.code
                if attempt < 2:
                    time.sleep(1 + attempt * 2)
                continue
            return e.code, body
        except Exception as e:
            last = str(e)[:160]
            if attempt < 2:
                time.sleep(1 + attempt * 2)
            continue
    return 0, last or "error"


# ---------------- MQTT 3.1.1 (минимум) ----------------

def _enc_len(n):
    out = bytearray()
    while True:
        b = n % 128
        n //= 128
        if n > 0:
            b |= 0x80
        out.append(b)
        if n == 0:
            break
    return bytes(out)


def _enc_str(s):
    b = s.encode("utf-8")
    return struct.pack("!H", len(b)) + b


class Mqtt:
    def __init__(self, host, port, keepalive=60, client_id=None, will_topic=None, will_payload=None):
        self.host, self.port = host, port
        self.keepalive = keepalive
        self.client_id = client_id or ("homed-push-agent-%08x" % random.getrandbits(32))
        self.will_topic = will_topic
        self.will_payload = will_payload
        self.sock = None
        self.buf = b""
        self.last_tx = 0
        self.pending = []

    def connect(self):
        s = socket.create_connection((self.host, self.port), timeout=10)
        s.settimeout(10)
        self.sock = s
        self.buf = b""
        flags = 0x02  # clean session
        if self.will_topic:
            flags |= 0x04 | 0x20  # will flag + will retain
        vh = _enc_str("MQTT") + bytes([4, flags]) + struct.pack("!H", self.keepalive)
        payload = _enc_str(self.client_id)
        if self.will_topic:
            payload += _enc_str(self.will_topic) + _enc_str(self.will_payload or "")
        pkt = bytes([0x10]) + _enc_len(len(vh) + len(payload)) + vh + payload
        s.sendall(pkt)
        typ, data = self._read_packet()
        if typ != 2 or len(data) < 2 or data[1] != 0:
            raise RuntimeError("MQTT CONNACK ошибка: %r" % (data,))
        self.last_tx = time.time()

    def _read_exact(self, n):
        while len(self.buf) < n:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise ConnectionError("MQTT: соединение закрыто")
            self.buf += chunk
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    def _read_packet(self):
        head = self._read_exact(1)[0]   # таймаут ожидания нового пакета — это нормальный idle
        try:
            mult, length = 1, 0
            while True:
                b = self._read_exact(1)[0]
                length += (b & 0x7F) * mult
                if not (b & 0x80):
                    break
                mult *= 128
                if mult > 128 ** 3:
                    raise RuntimeError("MQTT: плохой remaining length")
            data = self._read_exact(length) if length else b""
        except socket.timeout:
            # таймаут посреди пакета: состояние разбора потеряно — только переподключение
            raise ConnectionError("MQTT: таймаут посреди пакета")
        return head >> 4, data

    def subscribe(self, topics, packet_id=1):
        vh = struct.pack("!H", packet_id)
        body = b"".join(_enc_str(t) + b"\x00" for t in topics)  # QoS 0
        payload = vh + body
        self.sock.sendall(bytes([0x82]) + _enc_len(len(payload)) + payload)
        self.last_tx = time.time()
        # ждём SUBACK (тип 9); пришедшие до него PUBLISH складываем в очередь
        while True:
            typ, data = self._read_packet()
            if typ == 9:
                if len(data) < 3 or any(x == 0x80 for x in data[2:]):
                    raise RuntimeError("MQTT: брокер отклонил подписку (SUBACK %r)" % (data,))
                return data
            if typ == 3:
                self.pending.append(self._handle_publish(data))

    def ping(self):
        self.sock.sendall(bytes([0xC0, 0x00]))
        self.last_tx = time.time()

    def publish(self, topic, payload, retain=False):
        """PUBLISH QoS 0 (payload — строка или байты)."""
        body = _enc_str(topic)
        data = payload.encode("utf-8") if isinstance(payload, str) else bytes(payload)
        full = body + data
        self.sock.sendall(bytes([0x30 | (1 if retain else 0)]) + _enc_len(len(full)) + full)
        self.last_tx = time.time()

    def _handle_publish(self, data):
        qos = (data and 0) or 0  # QoS 0 для подписок; тип уже разобран выше
        tlen = struct.unpack("!H", data[:2])[0]
        topic = data[2:2 + tlen].decode("utf-8", "replace")
        off = 2 + tlen
        payload = data[off:]
        return topic, payload

    def poll(self, timeout, on_message):
        """Читать пакеты до timeout секунд; вернуть по одному сообщению или None."""
        if self.pending:
            topic, payload = self.pending.pop(0)
            on_message(topic, payload)
            return True
        self.sock.settimeout(timeout)
        try:
            typ, data = self._read_packet()
        except socket.timeout:
            self.sock.settimeout(10)
            return None
        self.sock.settimeout(10)
        if typ == 3:
            topic, payload = self._handle_publish(data)
            on_message(topic, payload)
        elif typ == 6:  # PUBREL -> PUBACK
            pass
        return True

    def close(self):
        s = self.sock
        self.sock = None
        if s is None:
            return
        try:
            s.sendall(bytes([0xE0, 0x00]))  # DISCONNECT
        except Exception:
            pass
        finally:
            try:
                s.close()
            except Exception:
                pass


# ---------------- основная логика ----------------

class Poster(threading.Thread):
    """Фоновый HTTP-отправитель: MQTT-цикл не блокируется ретраями релея."""

    def __init__(self, cfg):
        super().__init__(daemon=True)
        self.cfg = cfg
        self.q = queue.Queue(maxsize=64)
        self.results = queue.Queue()

    def submit(self, kind, path, payload, meta=None):
        try:
            self.q.put_nowait((kind, path, payload, meta or {}))
            return True
        except queue.Full:
            log("очередь HTTP полна — %s отброшен" % kind)
            return False

    def run(self):
        while True:
            kind, path, payload, meta = self.q.get()
            try:
                code, text = http_post(self.cfg, path, payload)
            except Exception as e:
                code, text = 0, str(e)[:160]
            log("%s -> %s %s" % (kind, code, text[:160]))
            if kind == "register" and code == 200:
                self.results.put(("last_register", json.dumps({
                    "ok": True,
                    "ts": int(time.time()),
                    "device": payload.get("device", ""),
                    "install_id": self.cfg.get("install_id", ""),
                }, ensure_ascii=False)))


def handle(cfg, poster, topic, payload):
    """Обработать MQTT-сообщение; вернуть действие для главного цикла ('status' или None)."""
    topic_ping = cfg.get("topic_ping") or "homed/push/ping"
    if topic == topic_ping:
        return "status"
    try:
        obj = json.loads(payload.decode("utf-8", "replace")) if payload else {}
    except Exception:
        log("не JSON в %s: %r" % (topic, payload[:120]))
        return
    if not isinstance(obj, dict):
        log("не объект в %s" % topic)
        return
    if topic == cfg["topic_register"]:
        token = obj.get("token")
        if not isinstance(token, str) or len(token) < 20:
            log("register: плохой токен")
            return
        body = {
            "install_id": cfg.get("install_id", ""),
            "token": token,
            "device": str(obj.get("device") or obj.get("name") or "")[:64],
        }
        poster.submit("register", "/v1/register", body)
    elif topic == cfg["topic_notify"]:
        body = {
            "title": str(obj.get("title") or "HOMEd")[:200],
            "body": str(obj.get("body") or obj.get("message") or "")[:2000],
        }
        if isinstance(obj.get("data"), dict):
            body["data"] = {str(k): str(v)[:200] for k, v in obj["data"].items()}
        poster.submit("notify", "/v1/notify", body)
    else:
        log("игнор топика %s" % topic)


def run():
    cfg = load_cfg()
    poster = Poster(cfg)
    poster.start()
    backoff = 2
    while True:
        m = Mqtt(cfg["mqtt_host"], int(cfg["mqtt_port"]), int(cfg["keepalive"]),
                 will_topic=cfg.get("topic_agent"), will_payload='{"online":false}')
        try:
            m.connect()

            def status_payload():
                return json.dumps({
                    "online": True,
                    "ts": int(time.time()),
                    "version": VERSION,
                    "install_id": cfg.get("install_id", ""),
                })

            def pub_status():
                m.publish(cfg.get("topic_agent", "homed/push/agent"), status_payload(), retain=True)

            topics = [cfg["topic_register"], cfg["topic_notify"], cfg.get("topic_ping") or "homed/push/ping"]
            m.subscribe(topics)
            try:
                pub_status()
            except Exception as e:
                log("publish agent status error: %s" % str(e)[:120])
            log("подключён к MQTT %s:%s, слушаю %s, %s" % (
                cfg["mqtt_host"], cfg["mqtt_port"], cfg["topic_register"], cfg["topic_notify"]))
            backoff = 2
            last_status = 0.0
            while True:
                want_status = [False]

                def on_msg(t, p, mm=m, ws=want_status):
                    if handle(cfg, poster, t, p) == "status":
                        ws[0] = True

                m.poll(1.0, on_msg)
                while True:
                    try:
                        kind, payload_text = poster.results.get_nowait()
                    except queue.Empty:
                        break
                    if kind == "last_register":
                        try:
                            m.publish(cfg["topic_last_register"], payload_text, retain=True)
                        except Exception as e:
                            log("publish last_register error: %s" % str(e)[:120])
                if want_status[0] or time.time() - last_status >= 30:
                    last_status = time.time()
                    try:
                        pub_status()
                    except Exception:
                        pass
                if time.time() - m.last_tx > max(10, int(cfg["keepalive"]) // 2):
                    m.ping()
                    # PINGRESP придёт в poll и будет проигнорирован (тип 13)
        except Exception as e:
            log("ошибка MQTT: %s; переподключение через %ds" % (str(e)[:160], backoff))
            try:
                m.close()
            except Exception:
                pass
            time.sleep(backoff)
            backoff = min(60, backoff * 2)


if __name__ == "__main__":
    run()
