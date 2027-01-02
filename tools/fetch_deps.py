#!/usr/bin/env python3
"""Скачивание AAR/JAR зависимостей Firebase Messaging без Gradle.

Резолвит транзитивные зависимости по POM из Google Maven и Maven Central,
складывает артефакты в third_party/ (кэш, в git не коммитится), распаковывает
classes.jar в build/deps/libs и ресурсы AAR в build/deps/res.

Запуск: python3 tools/fetch_deps.py  (build.sh вызывает сам)
"""
import os, re, sys, json, zipfile, shutil, hashlib, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CACHE = os.path.join(ROOT, "third_party")
REPOS = [
    "https://dl.google.com/dl/android/maven2/",
    "https://repo1.maven.org/maven2/",
]
# Корень(и) зависимостей: group:artifact:version
ROOTS = ["com.google.firebase:firebase-annotations:16.2.0", "com.google.firebase:firebase-messaging:23.4.1",
         "androidx.viewpager2:viewpager2:1.0.0",
         "io.github.webrtc-sdk:android:125.6422.07"]
# Исключаем то, что не нужно для FCM (аналитика/крашлитика не подключаются)
EXCLUDE = {
    "com.google.firebase:firebase-analytics",
    "com.google.firebase:firebase-analytics-ktx",
}


def fetch(path):
    """Скачать путь из репозиториев (кэш third_party/<path>)."""
    dst = os.path.join(CACHE, path.replace("/", os.sep))
    if os.path.exists(dst) and os.path.getsize(dst) > 0:
        return dst
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    last = None
    for base in REPOS:
        try:
            req = urllib.request.Request(base + path, headers={"User-Agent": "homed-mobile-build"})
            with urllib.request.urlopen(req, timeout=60) as r:
                data = r.read()
            with open(dst + ".part", "wb") as f:
                f.write(data)
            os.replace(dst + ".part", dst)
            return dst
        except Exception as e:  # noqa
            last = e
    raise RuntimeError("не удалось скачать %s: %s" % (path, last))


def parse_pom(text):
    """Вернуть (packaging, {prop:val}, deps[(g,a,v,scope,optional)], managed{(g,a):v})."""
    def tag(name, s):
        m = re.search(r"<%s>(.*?)</%s>" % (name, name), s, re.S)
        return m.group(1).strip() if m else None
    packaging = tag("packaging", text) or "jar"
    props = {}
    pm = re.search(r"<properties>(.*?)</properties>", text, re.S)
    if pm:
        for m in re.finditer(r"<([\w.\-]+)>(.*?)</\1>", pm.group(1), re.S):
            props[m.group(1)] = m.group(2).strip()
    # project version/group
    for k in ("project.version", "project.groupId", "version", "groupId"):
        v = tag(k.split(".")[-1], text[:4000]) if k in ("version", "groupId") else None
        if v:
            props.setdefault(k, v)
    deps = []
    dm = re.search(r"<dependencies>(.*?)</dependencies>", text, re.S)
    if dm:
        for m in re.finditer(r"<dependency>(.*?)</dependency>", dm.group(1), re.S):
            d = m.group(1)
            g, a = tag("groupId", d), tag("artifactId", d)
            v, sc = tag("version", d), tag("scope", d) or "compile"
            opt = (tag("optional", d) or "false") == "true"
            if g and a:
                deps.append((g, a, v, sc, opt))
    return packaging, props, deps, text


def subst(v, props):
    if not v:
        return v
    for _ in range(5):
        v2 = re.sub(r"\$\{([^}]+)\}", lambda m: props.get(m.group(1), m.group(0)), v)
        if v2 == v:
            break
        v = v2
    return v


def vver(v):
    """Ключ сравнения версий вида 1.2.0 / 1.1.0-alpha01 (числа важнее суффиксов)."""
    parts = re.split(r"[.\-+]", str(v))
    key = []
    for p in parts:
        key.append((0, int(p)) if p.isdigit() else (1, p))
    return key


def resolve():
    """BFS по зависимостям; при конфликте версий побеждает СТАРШАЯ. Возвращает список row."""
    seen = {}         # key -> row
    queue = []
    for r in ROOTS:
        g, a, v = r.split(":")
        queue.append((g, a, v))
    while queue:
        g, a, v = queue.pop(0)
        if g + ":" + a in EXCLUDE or v is None:
            continue
        key = (g, a)
        if key in seen and vver(seen[key]["v"]) >= vver(v):
            continue
        base = "%s/%s/%s/%s-%s" % (g.replace(".", "/"), a, v, a, v)
        pom_path = base + ".pom"
        try:
            pom_file = fetch(pom_path)
        except Exception as e:
            print("WARN: нет POM %s:%s:%s (%s)" % (g, a, v, e), file=sys.stderr)
            continue
        with open(pom_file, "r", encoding="utf-8", errors="replace") as f:
            text = f.read()
        packaging, props, deps, _ = parse_pom(text)
        props.setdefault("project.version", v)
        props.setdefault("project.groupId", g)
        pkg = packaging if packaging in ("aar", "jar") else "jar"
        row = seen.get(key)
        if row is None:
            row = {"g": g, "a": a, "v": v, "pkg": pkg, "base": base}
            seen[key] = row
        else:
            row["v"], row["pkg"], row["base"] = v, pkg, base
        if pkg == "aar":
            try:
                fetch(base + ".aar")
            except Exception as e:
                print("WARN: нет AAR %s:%s:%s (%s)" % (g, a, v, e), file=sys.stderr)
                continue
        elif pkg == "jar":
            try:
                fetch(base + ".jar")
            except Exception as e:
                print("WARN: нет JAR %s:%s:%s (%s)" % (g, a, v, e), file=sys.stderr)
                continue
        for (dg, da, dv, sc, opt) in deps:
            if sc not in ("compile", "runtime"):
                continue
            if opt:
                continue
            dv = subst(dv, props)
            if dv is None or "${" in str(dv):
                continue
            # исключения из POM не разбираем — лишние артефакты не страшны
            queue.append((dg, da, dv))
    return list(seen.values())


def main():
    if len(ROOTS) == 0:
        return
    rows = resolve()
    deps_dir = os.path.join(ROOT, "build", "deps")
    if os.path.isdir(deps_dir):
        shutil.rmtree(deps_dir)
    libs = os.path.join(deps_dir, "libs")
    res = os.path.join(deps_dir, "res")
    os.makedirs(libs)
    os.makedirs(os.path.join(res, "values"))
    lock = []
    for r in rows:
        base = r["base"]
        lock.append("%s:%s:%s" % (r["g"], r["a"], r["v"]))
        f = os.path.join(CACHE, (base + ("." + r["pkg"])).replace("/", os.sep))
        if r["pkg"] == "jar":
            shutil.copyfile(f, os.path.join(libs, "%s-%s.jar" % (r["a"], r["v"])))
            continue
        # AAR: classes.jar + res
        with zipfile.ZipFile(f) as z:
            names = z.namelist()
            if "classes.jar" in names:
                with z.open("classes.jar") as src, open(os.path.join(libs, "%s-%s.jar" % (r["a"], r["v"])), "wb") as dst:
                    shutil.copyfileobj(src, dst)
            # ресурсы: не-values копируем с ОРИГИНАЛЬНЫМИ именами (внутри AAR есть
            # ссылки @drawable/... между файлами), values — под уникальным именем,
            # дальше tools/merge_res.py склеивает и дедуплицирует их
            for n in names:
                if n.startswith("res/") and not n.endswith("/"):
                    rel = n[4:]
                    parts = rel.split("/", 1)
                    if len(parts) < 2:
                        continue
                    q, fn = parts
                    if q.startswith("values"):
                        data = z.read(n).decode("utf-8", "replace")
                        out = os.path.join(res, q, "%s__%s" % (r["a"].replace("-", "_"), fn))
                        os.makedirs(os.path.dirname(out), exist_ok=True)
                        with open(out, "a", encoding="utf-8") as o:
                            o.write(data + "\n")
                    else:
                        out = os.path.join(res, q, fn)
                        os.makedirs(os.path.dirname(out), exist_ok=True)
                        if not os.path.exists(out):
                            with open(out, "wb") as o:
                                o.write(z.read(n))
            # манифест — сложим рядом для справки/слияния
            if "AndroidManifest.xml" in names:
                mdir = os.path.join(deps_dir, "manifests")
                os.makedirs(mdir, exist_ok=True)
                with open(os.path.join(mdir, r["a"] + ".xml"), "wb") as o:
                    o.write(z.read("AndroidManifest.xml"))
            # нативные библиотеки (jni/<abi>/*.so) — в build/deps/jni/<abi>/
            for n in names:
                if n.startswith("jni/") and n.endswith(".so"):
                    abi = n.split("/")[1]
                    jdir = os.path.join(deps_dir, "jni", abi)
                    os.makedirs(jdir, exist_ok=True)
                    with open(os.path.join(jdir, os.path.basename(n)), "wb") as o:
                        o.write(z.read(n))
    with open(os.path.join(ROOT, "deps.lock"), "w", encoding="utf-8") as f:
        f.write("\n".join(sorted(lock)) + "\n")
    print("Зависимостей: %d (лок: deps.lock)" % len(rows))


if __name__ == "__main__":
    main()
