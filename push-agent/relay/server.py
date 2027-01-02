#!/usr/bin/env python3
"""HOMEd push relay — приём регистраций FCM-токенов и отправка пушей через FCM HTTP v1.

Слушает 127.0.0.1:8788 (снаружи — только через nginx + TLS, push.bond-ma.ru).
Только stdlib. Секреты (ключ service account, install-ключи) не логируются.
"""
import base64
import hashlib
import json
import os
import secrets
import sqlite3
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from collections import deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
DB_PATH = os.environ.get("HOMED_PUSH_DB", os.path.join(BASE_DIR, "push.db"))
SA_JSON = os.environ.get("HOMED_PUSH_SA", os.path.join(BASE_DIR, "fcm-service-account.json"))
SA_PEM = os.environ.get("HOMED_PUSH_PEM", os.path.join(BASE_DIR, "sa-key.pem"))
LOG_PATH = os.environ.get("HOMED_PUSH_LOG", "/var/log/homed-push.log")
LISTEN_HOST = os.environ.get("HOMED_PUSH_HOST", "127.0.0.1")
LISTEN_PORT = int(os.environ.get("HOMED_PUSH_PORT", "8788"))
FCM_PROJECT = "homed-android"
FCM_ENDPOINT = "https://fcm.googleapis.com/v1/projects/%s/messages:send" % FCM_PROJECT
TOKEN_URI = "https://oauth2.googleapis.com/token"
SCOPE = "https://www.googleapis.com/auth/firebase.messaging"
MAX_BODY = 16384
MAX_CRASH_BODY = 32768   # /v1/crash: тела больше 32 КБ отбрасываем
RATE_LIMIT = 60          # запросов в минуту на установку (notify и register вместе)
ENROLL_RATE_LIMIT = 5    # /v1/enroll в час на IP
ENROLL_WINDOW = 3600
CRASH_RATE_LIMIT = 60    # /v1/crash в час на IP
CRASH_WINDOW = 3600
CRASH_DIR = os.environ.get("HOMED_PUSH_CRASH", os.path.join(BASE_DIR, "crashes"))
CRASH_MAX_FILES = 500          # ротация: держим не больше 500 файлов
CRASH_MAX_AGE = 30 * 86400     # и не старше 30 дней
HTTP_TIMEOUT = 20              # таймаут сокета на соединение (сек)
MAX_NAME = 64
MAX_TITLE = 200
MAX_BODY_TEXT = 2000
MAX_TOKENS_PER_INSTALL = 20
IMG_DIR = os.environ.get("HOMED_PUSH_IMG", os.path.join(BASE_DIR, "img"))
IMG_MAX_BYTES = 1024 * 1024     # изображение к пушу (JPEG), больше — отбрасываем
IMG_MAX_AGE = 3 * 86400         # картинки живут 3 дня
PUBLIC_BASE = os.environ.get("HOMED_PUSH_PUBLIC", "https://push.bond-ma.ru")

_lock = threading.RLock()


def log(msg):
    line = "%s %s" % (time.strftime("%Y-%m-%d %H:%M:%S"), msg)
    try:
        sys.stderr.write(line + "\n")
        sys.stderr.flush()
    except Exception:
        pass


def db():
    conn = sqlite3.connect(DB_PATH, timeout=10)
    conn.row_factory = sqlite3.Row
    return conn


def init_db():
    conn = db()
    conn.executescript(
        """
        CREATE TABLE IF NOT EXISTS installs (
            id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            key_hash TEXT NOT NULL UNIQUE,
            created INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS tokens (
            token TEXT PRIMARY KEY,
            install_id TEXT NOT NULL,
            device TEXT,
            created INTEGER NOT NULL,
            last_seen INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_tokens_install ON tokens(install_id);
        """
    )
    conn.commit()
    conn.close()


def hash_key(key):
    return hashlib.sha256(key.encode("utf-8")).hexdigest()


def create_install(name):
    """Создать установку. Возвращает (install_id, key). Ключ показывается один раз."""
    install_id = "ins_" + secrets.token_hex(8)
    key = "hp_" + secrets.token_hex(24)
    conn = db()
    conn.execute(
        "INSERT INTO installs(id, name, key_hash, created) VALUES(?,?,?,?)",
        (install_id, name, hash_key(key), int(time.time())),
    )
    conn.commit()
    conn.close()
    return install_id, key


def auth_install(auth_header):
    """Проверить Authorization: Bearer <key>. Вернуть строку installs или None."""
    if not auth_header or not auth_header.startswith("Bearer "):
        return None
    key = auth_header[7:].strip()
    if not key or len(key) > 256:
        return None
    conn = db()
    row = conn.execute("SELECT * FROM installs WHERE key_hash=?", (hash_key(key),)).fetchone()
    conn.close()
    return row


def find_install(ident):
    """Найти установку по id или имени."""
    conn = db()
    row = conn.execute("SELECT * FROM installs WHERE id=?", (ident,)).fetchone()
    if row is None:
        row = conn.execute("SELECT * FROM installs WHERE name=?", (ident,)).fetchone()
    conn.close()
    return row


# ---------------- FCM HTTP v1 ----------------

class OAuth:
    def __init__(self):
        self._access = None
        self._exp = 0
        self._cred = None
        self._lock = threading.Lock()

    def _load_cred(self):
        if self._cred is None:
            with open(SA_JSON, "r", encoding="utf-8") as f:
                cred = json.load(f)
            pem = cred.get("private_key")
            if not pem:
                raise RuntimeError("service account: нет private_key")
            need_write = True
            if os.path.exists(SA_PEM):
                try:
                    with open(SA_PEM, "r", encoding="utf-8") as pf:
                        need_write = pf.read() != pem
                except OSError:
                    need_write = True
            if need_write:
                fd = os.open(SA_PEM, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
                with os.fdopen(fd, "w", encoding="utf-8") as pf:
                    pf.write(pem)
            self._cred = cred
        return self._cred

    def _make_jwt(self):
        cred = self._load_cred()
        now = int(time.time())
        header = {"alg": "RS256", "typ": "JWT"}
        claims = {
            "iss": cred["client_email"],
            "scope": SCOPE,
            "aud": cred.get("token_uri", TOKEN_URI),
            "iat": now,
            "exp": now + 3600,
        }

        def b64u(b):
            return base64.urlsafe_b64encode(b).rstrip(b"=").decode("ascii")

        signing_input = b64u(json.dumps(header, separators=(",", ":")).encode()) + "." + \
            b64u(json.dumps(claims, separators=(",", ":")).encode())
        p = subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", SA_PEM],
            input=signing_input.encode("ascii"),
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=15,
        )
        if p.returncode != 0:
            raise RuntimeError("openssl sign failed: %s" % p.stderr.decode("utf-8", "replace")[:200])
        return signing_input + "." + b64u(p.stdout)

    def access_token(self, force=False):
        with self._lock:
            now = time.time()
            if not force and self._access and now < self._exp:
                return self._access
            jwt = self._make_jwt()
            data = ("grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer&assertion=" + jwt).encode()
            req = urllib.request.Request(
                TOKEN_URI, data=data,
                headers={"Content-Type": "application/x-www-form-urlencoded"},
            )
            with urllib.request.urlopen(req, timeout=20) as r:
                resp = json.load(r)
            tok = resp["access_token"]
            ttl = int(resp.get("expires_in", 3600))
            # кэш ~50 минут (или меньше, если сервер дал меньше)
            self._access = tok
            self._exp = now + max(60, min(ttl, 3600) - 600)
            return self._access

    def invalidate(self):
        with self._lock:
            self._access = None
            self._exp = 0


OAUTH = OAuth()


def fcm_send(token, title, body, data=None):
    """Отправить одно сообщение. Возвращает (status, ok, error_code).

    status: "ok" | "unregistered" | "retry" | "error"
    """
    d = {str(k): str(v) for k, v in (data or {}).items()}
    d.setdefault("title", title)
    d.setdefault("body", body)
    # DATA-ONLY: без блока notification, чтобы приложение само показывало уведомление
    # (и могло запомнить пуш для списка «пришедшие уведомления» при открытии приложения).
    msg = {
        "message": {
            "token": token,
            "data": d,
            "android": {
                "priority": "high",
            },
        }
    }
    payload = json.dumps(msg, ensure_ascii=False).encode("utf-8")
    last_err = None
    for attempt in range(4):  # 1 попытка + до 3 ретраев
        try:
            at = OAUTH.access_token(force=(attempt > 0 and last_err == 401))
            req = urllib.request.Request(
                FCM_ENDPOINT, data=payload,
                headers={"Authorization": "Bearer " + at,
                         "Content-Type": "application/json; charset=utf-8"},
            )
            with urllib.request.urlopen(req, timeout=20) as r:
                r.read()
                return "ok", True, None
        except urllib.error.HTTPError as e:
            code = e.code
            raw = ""
            try:
                raw = e.read().decode("utf-8", "replace")
            except Exception:
                pass
            err_code = None
            try:
                err_code = json.loads(raw).get("error", {}).get("details", [{}])
                err_code = next((d.get("errorCode") for d in err_code if isinstance(d, dict) and d.get("errorCode")), None)
            except Exception:
                pass
            if err_code == "UNREGISTERED":
                return "unregistered", False, err_code
            if code == 401:
                OAUTH.invalidate()
                last_err = 401
                continue  # сразу повтор с новым токеном
            if code == 429 or 500 <= code < 600:
                last_err = code
                time.sleep(min(4, 0.5 * (2 ** attempt)))
                continue
            log("fcm error %s %s" % (code, err_code or raw[:120]))
            return "error", False, err_code or str(code)
        except Exception as e:  # сетевые/таймауты
            last_err = str(e)[:120]
            time.sleep(min(4, 0.5 * (2 ** attempt)))
            continue
    return "error", False, last_err


def notify_install(install_id, title, body, data=None):
    """Отправить пуш на все токены установки. Возвращает summary-словарь."""
    conn = db()
    rows = conn.execute("SELECT token FROM tokens WHERE install_id=?", (install_id,)).fetchall()
    conn.close()
    sent = failed = 0
    removed = []
    errors = []
    for row in rows:
        tok = row["token"]
        status, ok, err = fcm_send(tok, title, body, data)
        if status == "ok":
            sent += 1
            c = db()
            c.execute("UPDATE tokens SET last_seen=? WHERE token=?", (int(time.time()), tok))
            c.commit()
            c.close()
        elif status == "unregistered":
            removed.append(tok)
            c = db()
            c.execute("DELETE FROM tokens WHERE token=?", (tok,))
            c.commit()
            c.close()
        else:
            failed += 1
            errors.append(str(err)[:80])
    return {"sent": sent, "failed": failed, "removed": len(removed), "errors": errors[:5]}


# ---------------- rate limit ----------------

_rate = {}
_rate_lock = threading.Lock()


_last_prune = [0.0]


def _prune_rate(d, now, window, max_keys=10000):
    """Удалить протухшие ключи лимитера (иначе словарь растёт с числом уникальных IP/установок)."""
    if len(d) <= max_keys:
        return
    for k in list(d):
        q = d[k]
        if not q or now - q[-1] > window:
            del d[k]


def _periodic_prune(now):
    """Раз в минуту чистим все лимитеры целиком (не только при переполнении)."""
    if now - _last_prune[0] < 60:
        return
    _last_prune[0] = now
    for dct, win in ((_rate, 60), (_enroll_rate, ENROLL_WINDOW), (_crash_rate, CRASH_WINDOW)):
        for k in list(dct):
            q = dct[k]
            if not q or now - q[-1] > win:
                del dct[k]


def prune_images():
    """Удалить старые картинки к пушам (старше IMG_MAX_AGE)."""
    try:
        now = time.time()
        for name in os.listdir(IMG_DIR):
            if not name.endswith(".jpg"):
                continue
            fp = os.path.join(IMG_DIR, name)
            try:
                if now - os.stat(fp).st_mtime > IMG_MAX_AGE:
                    os.remove(fp)
            except OSError:
                pass
    except OSError:
        pass


def rate_ok(install_id):
    now = time.time()
    with _rate_lock:
        q = _rate.get(install_id)
        if q is None:
            q = deque()
            _rate[install_id] = q
        while q and now - q[0] > 60:
            q.popleft()
        if len(q) >= RATE_LIMIT:
            return False
        q.append(now)
        _prune_rate(_rate, now, 60)
        _periodic_prune(now)
        return True


_enroll_rate = {}


def enroll_rate_ok(ip):
    """Лимит /v1/enroll: ENROLL_RATE_LIMIT запросов за ENROLL_WINDOW секунд на IP."""
    now = time.time()
    with _rate_lock:
        q = _enroll_rate.get(ip)
        if q is None:
            q = deque()
            _enroll_rate[ip] = q
        while q and now - q[0] > ENROLL_WINDOW:
            q.popleft()
        if len(q) >= ENROLL_RATE_LIMIT:
            return False
        q.append(now)
        _prune_rate(_enroll_rate, now, ENROLL_WINDOW)
        _periodic_prune(now)
        return True


_crash_rate = {}


def crash_rate_ok(ip):
    """Лимит /v1/crash: CRASH_RATE_LIMIT запросов за CRASH_WINDOW секунд на IP."""
    now = time.time()
    with _rate_lock:
        q = _crash_rate.get(ip)
        if q is None:
            q = deque()
            _crash_rate[ip] = q
        while q and now - q[0] > CRASH_WINDOW:
            q.popleft()
        if len(q) >= CRASH_RATE_LIMIT:
            return False
        q.append(now)
        _prune_rate(_crash_rate, now, CRASH_WINDOW)
        _periodic_prune(now)
        return True


def _prune_crashes():
    """Ротация каталога crashes: старые по возрасту и лишние по количеству."""
    try:
        now = time.time()
        names = []
        for n in os.listdir(CRASH_DIR):
            if not n.endswith(".json"):
                continue
            p = os.path.join(CRASH_DIR, n)
            try:
                st = os.stat(p)
            except OSError:
                continue
            if now - st.st_mtime > CRASH_MAX_AGE:
                try:
                    os.unlink(p)
                except OSError:
                    pass
                continue
            names.append((st.st_mtime, p))
        if len(names) > CRASH_MAX_FILES:
            names.sort()
            for _, p in names[:len(names) - CRASH_MAX_FILES]:
                try:
                    os.unlink(p)
                except OSError:
                    pass
    except OSError:
        pass


def save_crash(obj):
    """Сохранить краш-репорт в crashes/<YYYYmmdd-HHMMSS>-<rand>.json (права 600)."""
    os.makedirs(CRASH_DIR, mode=0o700, exist_ok=True)
    name = "%s-%s.json" % (time.strftime("%Y%m%d-%H%M%S"), secrets.token_hex(3))
    path = os.path.join(CRASH_DIR, name)
    doc = dict(obj)
    doc.setdefault("received", int(time.time()))
    data = json.dumps(doc, ensure_ascii=False, indent=1).encode("utf-8")
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(data)
    _prune_crashes()
    return path


def clean_name(value, fallback=""):
    if not isinstance(value, str):
        return None
    s = "".join(ch for ch in value if ch == " " or (ord(ch) >= 32 and ord(ch) != 127))
    s = s.strip()[:MAX_NAME]
    return s or fallback


# ---------------- HTTP ----------------

class Handler(BaseHTTPRequestHandler):
    server_version = "homed-push/1.0"
    protocol_version = "HTTP/1.1"
    timeout = HTTP_TIMEOUT  # StreamRequestHandler ставит этот таймаут на сокет

    def log_message(self, fmt, *args):
        pass  # свой лог, без токенов/ключей

    def _reply(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        if getattr(self, "close_connection", False):
            self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)

    def _read_json(self, allow_empty=False, max_body=MAX_BODY):
        try:
            n = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            return None, "bad length"
        if n > max_body:
            return None, "too large"
        if n <= 0:
            if allow_empty:
                return {}, None
            return None, "empty body"
        raw = self.rfile.read(n)
        try:
            obj = json.loads(raw.decode("utf-8"))
        except Exception:
            return None, "bad json"
        if not isinstance(obj, dict):
            return None, "bad json"
        return obj, None

    def _client_ip(self):
        """IP клиента за nginx (заголовок X-Real-IP доверяем только от localhost)."""
        peer = self.client_address[0] if self.client_address else ""
        if peer in ("127.0.0.1", "::1"):
            real = (self.headers.get("X-Real-IP") or "").strip()
            if real:
                return real[:64]
        return peer

    def do_GET(self):
        path = self.path.split("?", 1)[0]
        if path == "/health":
            self._reply(200, {"ok": True})
            return
        if path.startswith("/v1/img/") and path.endswith(".jpg"):
            self._serve_image(path[len("/v1/img/"):-4])
            return
        self._reply(404, {"ok": False, "error": "not found"})

    def _serve_image(self, img_id):
        import re
        if not re.match(r"^[A-Za-z0-9_-]{8,32}$", img_id or ""):
            self._reply(404, {"ok": False, "error": "not found"})
            return
        fp = os.path.join(IMG_DIR, img_id + ".jpg")
        try:
            with open(fp, "rb") as f:
                data = f.read()
        except OSError:
            self._reply(404, {"ok": False, "error": "not found"})
            return
        self.send_response(200)
        self.send_header("Content-Type", "image/jpeg")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "public, max-age=259200")
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        path = self.path.split("?", 1)[0]
        if path == "/v1/enroll":
            self._handle_enroll()
            return
        if path == "/v1/crash":
            self._handle_crash()
            return
        if path not in ("/v1/register", "/v1/notify", "/v1/image"):
            self.close_connection = True
            self._reply(404, {"ok": False, "error": "not found"})
            return
        install = auth_install(self.headers.get("Authorization"))
        if install is None:
            self.close_connection = True
            self._reply(401, {"ok": False, "error": "unauthorized"})
            return
        if not rate_ok(install["id"]):
            self.close_connection = True
            self._reply(429, {"ok": False, "error": "rate limited"})
            return
        if path == "/v1/image":
            self._handle_image(install)
            return
        obj, err = self._read_json()
        if err:
            self._reply(400, {"ok": False, "error": err})
            return
        if path == "/v1/register":
            self._handle_register(install, obj)
        else:
            self._handle_notify(install, obj)

    def _handle_image(self, install):
        """Загрузка JPEG-картинки к пушу (тело запроса — сам JPEG). Возвращает публичный URL."""
        try:
            n = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            n = 0
        if n <= 0 or n > IMG_MAX_BYTES:
            self._reply(400, {"ok": False, "error": "bad size"})
            return
        data = self.rfile.read(n)
        if len(data) < 100 or data[:2] != b"\xff\xd8":
            self._reply(400, {"ok": False, "error": "not jpeg"})
            return
        try:
            os.makedirs(IMG_DIR, mode=0o755, exist_ok=True)
        except OSError:
            self._reply(500, {"ok": False, "error": "storage"})
            return
        img_id = secrets.token_urlsafe(9)
        fp = os.path.join(IMG_DIR, img_id + ".jpg")
        try:
            with open(fp, "wb") as f:
                f.write(data)
            os.chmod(fp, 0o644)
        except OSError:
            self._reply(500, {"ok": False, "error": "storage"})
            return
        if secrets.randbelow(10) == 0:
            prune_images()
        log("image from %s: id=%s %d bytes" % (install["id"], img_id, len(data)))
        self._reply(200, {"ok": True, "id": img_id, "url": PUBLIC_BASE + "/v1/img/" + img_id + ".jpg"})

    def _handle_enroll(self):
        """Самовыдача установки без авторизации: ключ показывается один раз, хранится хэш."""
        ip = self._client_ip()
        if not enroll_rate_ok(ip):
            self.close_connection = True
            self._reply(429, {"ok": False, "error": "too many enroll requests, try later"})
            return
        obj, err = self._read_json(allow_empty=True)
        if err:
            self._reply(400, {"ok": False, "error": err})
            return
        name = None
        if "name" in obj:
            name = clean_name(obj.get("name"))
            if name is None:
                self._reply(400, {"ok": False, "error": "bad name"})
                return
        device = None
        if "device" in obj:
            device = clean_name(obj.get("device"))
            if device is None:
                self._reply(400, {"ok": False, "error": "bad device"})
                return
        if not name:
            name = device or ("homed-" + secrets.token_hex(3))
        install_id, key = create_install(name)
        log("enroll install=%s id=%s ip=%s" % (name, install_id, ip))
        self._reply(200, {"ok": True, "install_id": install_id, "name": name, "key": key})

    def _handle_crash(self):
        """Приём краш-репорта от приложения без авторизации (только сохранение файла)."""
        ip = self._client_ip()
        if not crash_rate_ok(ip):
            self.close_connection = True
            self._reply(429, {"ok": False, "error": "rate limited"})
            return
        obj, err = self._read_json(max_body=MAX_CRASH_BODY)
        if err:
            self._reply(400, {"ok": False, "error": err})
            return
        try:
            path = save_crash(obj)
        except Exception as e:
            log("crash save error: %s" % str(e)[:160])
            self._reply(500, {"ok": False, "error": "save failed"})
            return
        log("crash version=%r ip=%s file=%s" % (
            str(obj.get("version"))[:32], ip, os.path.basename(path)))
        self._reply(200, {"ok": True})

    def _handle_register(self, install, obj):
        want = obj.get("install_id")
        if want and want != install["id"]:
            log("register: install_id mismatch for %s" % install["name"])
            self._reply(403, {"ok": False, "error": "install_id does not match key"})
            return
        token = obj.get("token")
        raw_dev = obj.get("device")
        if raw_dev is None:
            raw_dev = obj.get("name")
        if isinstance(raw_dev, (int, float, bool)):
            raw_dev = str(raw_dev)
        device = clean_name(raw_dev) if raw_dev is not None else ""
        if device is None:
            self._reply(400, {"ok": False, "error": "bad device"})
            return
        if not isinstance(token, str) or not (20 <= len(token) <= 4096):
            self._reply(400, {"ok": False, "error": "bad token"})
            return
        now = int(time.time())
        conn = db()
        try:
            conn.execute("BEGIN IMMEDIATE")  # сериализуем параллельные регистрации
            cnt = conn.execute("SELECT COUNT(*) FROM tokens WHERE install_id=?", (install["id"],)).fetchone()[0]
            exist = conn.execute("SELECT 1 FROM tokens WHERE token=?", (token,)).fetchone()
            if exist is None and cnt >= MAX_TOKENS_PER_INSTALL:
                # выкидываем самый старый токен установки
                old = conn.execute("SELECT token FROM tokens WHERE install_id=? ORDER BY last_seen ASC LIMIT ?",
                                   (install["id"], cnt - MAX_TOKENS_PER_INSTALL + 1)).fetchall()
                for r in old:
                    conn.execute("DELETE FROM tokens WHERE token=?", (r["token"],))
            conn.execute(
                "INSERT INTO tokens(token, install_id, device, created, last_seen) VALUES(?,?,?,?,?) "
                "ON CONFLICT(token) DO UPDATE SET install_id=excluded.install_id, device=excluded.device, last_seen=excluded.last_seen",
                (token, install["id"], device, now, now),
            )
            conn.commit()
            total = conn.execute("SELECT COUNT(*) FROM tokens WHERE install_id=?", (install["id"],)).fetchone()[0]
        except Exception:
            try:
                conn.rollback()
            except Exception:
                pass
            conn.close()
            raise
        conn.close()
        log("register install=%s device=%r tokens=%d" % (install["name"], device, total))
        self._reply(200, {"ok": True, "install_id": install["id"], "tokens": total})

    def _handle_notify(self, install, obj):
        title = obj.get("title")
        body = obj.get("body")
        clean_data = {}
        raw_data = obj.get("data")
        if isinstance(raw_data, dict):
            for k, v in list(raw_data.items())[:20]:
                if isinstance(v, (str, int, float, bool)) and k is not None:
                    clean_data[str(k)[:64]] = str(v)[:1024]
        if not isinstance(title, str) or not title.strip():
            title = "HOMEd"
        if not isinstance(body, str):
            body = ""
        title = title.strip()[:MAX_TITLE]
        body = body[:MAX_BODY_TEXT]
        # FCM лимит 4096 байт на сообщение; title/body идут и в notification, и в data (×2)
        def payload_bytes(bb):
            return len(title.encode("utf-8")) * 2 + len(bb.encode("utf-8")) * 2 + 512 + sum(
                len(k.encode("utf-8")) + len(v.encode("utf-8")) + 8 for k, v in clean_data.items())
        while body and payload_bytes(body) > 3500:
            body = body[:max(0, len(body) * 3 // 4)]
        data = clean_data
        data.setdefault("title", title)
        data.setdefault("body", body)
        res = notify_install(install["id"], title, body, data)
        log("notify install=%s sent=%d failed=%d removed=%d" % (
            install["name"], res["sent"], res["failed"], res["removed"]))
        self._reply(200, dict({"ok": True}, **res))


def main():
    init_db()
    srv = ThreadingHTTPServer((LISTEN_HOST, LISTEN_PORT), Handler)
    srv.daemon_threads = True
    log("homed-push listening on %s:%d" % (LISTEN_HOST, LISTEN_PORT))
    srv.serve_forever()


if __name__ == "__main__":
    main()
