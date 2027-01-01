#!/usr/bin/env python3
"""Слить каталоги ресурсов (приложение + AAR-зависимости + gen_res) в один build/res_all.

- не-values файлы копируются с оригинальными именами (первый выигрывает);
- values-файлы разбираются по элементам, дедуплицируются по (тег, name) и склеиваются
  в один values.xml на каталог (aapt1 не терпит дубли ресурсов).

usage: merge_res.py <dst_res> <src_dir> [<src_dir> ...]
"""
import os
import re
import shutil
import sys

TAG_RE = re.compile(r"<(/?)([a-zA-Z][\w-]*)((?:[^>\"']|\"[^\"]*\"|'[^']*')*?)(/?)>", re.S)
NAME_RE = re.compile(r'\bname="([^"]+)"')


def parse_values(text):
    """Вернуть [(tag, name, full_xml_строки_элемента)] верхнего уровня."""
    text = re.sub(r"<!--.*?-->", "", text, flags=re.S)
    m = re.search(r"<resources\b[^>]*>(.*?)</resources>", text, re.S)
    body = m.group(1) if m else text
    out = []
    stack = []  # [(start_index, tag, attrs_of_open)]
    for tm in TAG_RE.finditer(body):
        closing, tag, attrs, selfc = tm.groups()
        if closing:
            if stack and stack[-1][1] == tag:
                start, _, open_attrs = stack.pop()
                if not stack:
                    nm = NAME_RE.search(open_attrs or "")
                    out.append((tag, nm.group(1) if nm else None, body[start:tm.end()]))
        elif selfc:
            if not stack:
                nm = NAME_RE.search(attrs or "")
                out.append((tag, nm.group(1) if nm else None, tm.group(0)))
        else:
            stack.append((tm.start(), tag, attrs))
    return out


def main():
    dst = sys.argv[1]
    srcs = sys.argv[2:]
    os.makedirs(dst, exist_ok=True)
    seen_values = {}   # (q, tag, name) -> True
    values_elems = {}  # q -> [xml strings]
    for src in srcs:
        if not os.path.isdir(src):
            continue
        for root, dirs, files in os.walk(src):
            rel = os.path.relpath(root, src)
            if rel == ".":
                continue
            q = rel.replace(os.sep, "/")
            qtype = q.split("/")[0]
            for fn in files:
                sp = os.path.join(root, fn)
                if qtype.startswith("values") and fn.endswith(".xml"):
                    try:
                        with open(sp, "r", encoding="utf-8", errors="replace") as f:
                            txt = f.read()
                    except Exception:
                        continue
                    lst = values_elems.setdefault(q, [])
                    for tag, name, full in parse_values(txt):
                        key = (q, tag, name)
                        if name is not None:
                            if key in seen_values:
                                continue
                            seen_values[key] = True
                        lst.append(full)
                else:
                    dp = os.path.join(dst, rel, fn)
                    os.makedirs(os.path.dirname(dp), exist_ok=True)
                    if not os.path.exists(dp):
                        shutil.copyfile(sp, dp)
    for q, elems in values_elems.items():
        d = os.path.join(dst, q)
        os.makedirs(d, exist_ok=True)
        with open(os.path.join(d, "values.xml"), "w", encoding="utf-8") as f:
            f.write('<?xml version="1.0" encoding="utf-8"?>\n<resources'
                    ' xmlns:xliff="urn:oasis:names:tc:xliff:document:1.2"'
                    ' xmlns:tools="http://schemas.android.com/tools">\n')
            for e in elems:
                f.write("    " + e + "\n")
            f.write("</resources>\n")
    print("merge_res: values-каталогов %d, ресурсов %d" % (len(values_elems), len(seen_values)))


if __name__ == "__main__":
    main()
