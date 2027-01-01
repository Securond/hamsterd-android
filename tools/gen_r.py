#!/usr/bin/env python3
"""Генерация R.java для R-классов библиотек-зависимостей (ручная сборка без Gradle).

aapt1 при сборке APK не кладёт в dex R-классы пакетов библиотек, а байткод
зависимостей (GMS/Firebase/AndroidX) на них ссылается (например
com.google.android.gms.common.R$string в FirebaseInitProvider →
NoClassDefFoundError до первого экрана).

Инструмент:
1) сканирует classes*.jar в build/deps/libs на ссылки вида pkg/R$type;
2) для каждого найденного пакета (и для пакета приложения) запускает
   aapt package с --extra-packages <pkg> и -J <out>/<путь пакета> — aapt
   генерирует R.java с реальными id из той же объединённой таблицы ресурсов,
   что и итоговый APK (id детерминированы и совпадают между запусками).

usage: gen_r.py <aapt> <android.jar> <manifest> <res_dir> <libs_dir> <out_dir> <app_pkg> [tmp_apk]
"""
import glob
import os
import re
import subprocess
import sys
import zipfile

RREF_RE = re.compile(rb"([a-z][a-z0-9_./]+)/R(?:\$[A-Za-z0-9_]+)?(?![A-Za-z0-9_/$])")
SKIP_PREFIXES = ("android.", "java.", "javax.", "kotlin.", "kotlinx.", "org.", "dalvik.")
SKIP_PKGS = {"android"}


def scan_r_packages(libs_dir):
    pkgs = set()
    for jar in sorted(glob.glob(os.path.join(libs_dir, "*.jar"))):
        try:
            z = zipfile.ZipFile(jar)
        except Exception:
            continue
        for name in z.namelist():
            if not name.endswith(".class"):
                continue
            data = z.read(name)
            for m in RREF_RE.finditer(data):
                pkg = m.group(1).decode("ascii", "ignore").replace("/", ".")
                if pkg.startswith(SKIP_PREFIXES) or pkg in SKIP_PKGS:
                    continue
                pkgs.add(pkg)
    return pkgs


def main():
    if len(sys.argv) < 8:
        print(__doc__)
        return 2
    aapt, android_jar, manifest, res_dir, libs_dir, out_dir, app_pkg = sys.argv[1:8]
    tmp_apk = sys.argv[8] if len(sys.argv) > 8 else os.path.join(out_dir, "_gen_r.apk")
    pkgs = scan_r_packages(libs_dir)
    pkgs.add(app_pkg)
    if os.path.isdir(out_dir):
        for root, dirs, files in os.walk(out_dir, topdown=False):
            for fn in files:
                if fn.endswith(".java") or fn.endswith(".apk"):
                    os.remove(os.path.join(root, fn))
            for d in dirs:
                p = os.path.join(root, d)
                try:
                    os.rmdir(p)
                except OSError:
                    pass
    os.makedirs(out_dir, exist_ok=True)
    ok = 0
    for pkg in sorted(pkgs):
        pdir = os.path.join(out_dir, *pkg.split("."))
        os.makedirs(pdir, exist_ok=True)
        cmd = [
            aapt, "package", "-f", "-M", manifest, "-S", res_dir,
            "-I", android_jar, "-F", tmp_apk, "-J", pdir,
            "--extra-packages", pkg,
        ]
        r = subprocess.run(cmd, capture_output=True, text=True)
        jf = os.path.join(pdir, "R.java")
        if r.returncode != 0 or not os.path.isfile(jf):
            print("gen_r: FAIL %s rc=%d %s" % (pkg, r.returncode, (r.stderr or r.stdout)[:300]))
            return 1
        txt = open(jf, "r", encoding="utf-8", errors="replace").read()
        if ("package %s;" % pkg) not in txt:
            print("gen_r: FAIL %s — aapt выдал другой пакет" % pkg)
            return 1
        ok += 1
    if os.path.isfile(tmp_apk):
        os.remove(tmp_apk)
    print("gen_r: R-классов сгенерировано: %d (%s)" % (ok, ", ".join(sorted(pkgs))))
    return 0


if __name__ == "__main__":
    sys.exit(main())
