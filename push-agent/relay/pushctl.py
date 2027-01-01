#!/usr/bin/env python3
"""pushctl — управление реестром установок homed-push (на VPS).

  pushctl.py install add <name>       создать установку (печатает install_id и ключ ОДИН раз)
  pushctl.py install list             список установок (id, имя, дата, токенов)
  pushctl.py install revoke <install> удалить установку и её токены (id или имя)
  pushctl.py tokens list [install]    токены (все или одной установки)
  pushctl.py send-test <install> [текст]  тестовый пуш через FCM
  pushctl.py crashes [N]              последние N краш-репортов (по умолчанию 3)
"""
import json
import os
import sys
import time

import server as S


def cmd_install(argv):
    if len(argv) >= 2 and argv[0] == "add":
        name = argv[1].strip()
        if not name:
            print("нужно имя установки")
            return 1
        install_id, key = S.create_install(name)
        print("install_id: %s" % install_id)
        print("name:       %s" % name)
        print("key:        %s" % key)
        print("(ключ показывается один раз — сохраните его в agent.json на homed)")
        return 0
    if argv and argv[0] == "revoke":
        if len(argv) < 2:
            print("нужно: install revoke <install_id|имя>")
            return 1
        inst = S.find_install(argv[1])
        if inst is None:
            print("установка не найдена: %s" % argv[1])
            return 1
        conn = S.db()
        n = conn.execute("DELETE FROM tokens WHERE install_id=?", (inst["id"],)).rowcount
        conn.execute("DELETE FROM installs WHERE id=?", (inst["id"],))
        conn.commit()
        conn.close()
        print("удалена установка %s (%s), токенов удалено: %d" % (inst["name"], inst["id"], n))
        return 0
    if argv and argv[0] == "list":
        conn = S.db()
        rows = conn.execute(
            "SELECT i.id, i.name, i.created, (SELECT COUNT(*) FROM tokens t WHERE t.install_id=i.id) AS n "
            "FROM installs i ORDER BY i.created").fetchall()
        conn.close()
        if not rows:
            print("установок нет")
        for r in rows:
            print("%s  %-24s  создана %s  токенов: %d" % (
                r["id"], r["name"], time.strftime("%Y-%m-%d %H:%M", time.localtime(r["created"])), r["n"]))
        return 0
    print(__doc__)
    return 1


def cmd_tokens(argv):
    conn = S.db()
    if argv and argv[0] not in ("list",):
        print(__doc__)
        return 1
    if len(argv) >= 2:
        inst = S.find_install(argv[1])
        if inst is None:
            print("установка не найдена: %s" % argv[1])
            return 1
        rows = conn.execute(
            "SELECT token, device, created, last_seen FROM tokens WHERE install_id=? ORDER BY last_seen DESC",
            (inst["id"],)).fetchall()
        print("установка %s (%s):" % (inst["name"], inst["id"]))
    else:
        rows = conn.execute(
            "SELECT t.token, t.device, t.created, t.last_seen, i.name FROM tokens t "
            "JOIN installs i ON i.id=t.install_id ORDER BY t.last_seen DESC").fetchall()
    conn.close()
    if not rows:
        print("токенов нет")
        return 0
    for r in rows:
        tok = r["token"]
        print("  %s…%s  %-22s  last_seen %s%s" % (
            tok[:10], tok[-6:], (r["device"] or "")[:22],
            time.strftime("%Y-%m-%d %H:%M", time.localtime(r["last_seen"])),
            ("  [%s]" % r["name"]) if "name" in r.keys() else ""))
    return 0


def cmd_send_test(argv):
    if not argv:
        print(__doc__)
        return 1
    inst = S.find_install(argv[0])
    if inst is None:
        print("установка не найдена: %s" % argv[0])
        return 1
    text = argv[1] if len(argv) >= 2 else "Тестовый пуш от HOMEd"
    res = S.notify_install(inst["id"], "HOMEd", text, {"title": "HOMEd", "body": text})
    print("отправлено: %d, ошибок: %d, удалено токенов: %d" % (res["sent"], res["failed"], res["removed"]))
    if res["errors"]:
        print("ошибки: %s" % ", ".join(res["errors"]))
    return 0 if res["sent"] > 0 else 2


def cmd_crashes(argv):
    try:
        n = int(argv[0]) if argv else 3
    except ValueError:
        print(__doc__)
        return 1
    d = S.CRASH_DIR
    if not os.path.isdir(d):
        print("крашей нет (%s отсутствует)" % d)
        return 0
    names = sorted((f for f in os.listdir(d) if f.endswith(".json")), reverse=True)[:max(1, n)]
    if not names:
        print("крашей нет (%s пуст)" % d)
        return 0
    for name in names:
        path = os.path.join(d, name)
        try:
            with open(path, "r", encoding="utf-8") as f:
                obj = json.load(f)
        except Exception as e:
            print("=== %s (не прочитан: %s)" % (path, e))
            continue
        ts = obj.get("ts") or obj.get("received")
        when = time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(ts)) if isinstance(ts, (int, float)) else str(ts)
        print("=== %s" % path)
        print("когда: %s   версия: %s   устройство: %s   android: %s   поток: %s" % (
            when, obj.get("version"), obj.get("device"), obj.get("android"), obj.get("thread")))
        stack = obj.get("stack")
        if not isinstance(stack, str):
            stack = json.dumps(obj, ensure_ascii=False)
        lines = stack.splitlines()[:20]
        for ln in lines:
            print("  " + ln[:300])
        if len(stack.splitlines()) > len(lines):
            print("  ... (всего строк: %d, см. файл)" % len(stack.splitlines()))
        print()
    return 0


def main():
    S.init_db()
    if len(sys.argv) < 2:
        print(__doc__)
        return 1
    cmd, rest = sys.argv[1], sys.argv[2:]
    if cmd == "install":
        return cmd_install(rest)
    if cmd == "tokens":
        return cmd_tokens(rest)
    if cmd == "send-test":
        return cmd_send_test(rest)
    if cmd == "crashes":
        return cmd_crashes(rest)
    print(__doc__)
    return 1


if __name__ == "__main__":
    sys.exit(main())
