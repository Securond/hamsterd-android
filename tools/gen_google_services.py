#!/usr/bin/env python3
"""Сгенерировать res/values/googleservices.xml из google-services.json (аналог Google Services plugin).

usage: gen_google_services.py <google-services.json> <out.xml>
Значения берутся для пакета ru.community.homed.
"""
import json
import sys


def xml_escape(s):
    return str(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")


def main():
    src, dst = sys.argv[1], sys.argv[2]
    with open(src, "r", encoding="utf-8") as f:
        gs = json.load(f)
    pinfo = gs.get("project_info", {})
    pkg = "ru.community.homed"
    client = None
    for c in gs.get("client", []):
        if c.get("client_info", {}).get("android_client_info", {}).get("package_name") == pkg:
            client = c
            break
    if client is None:
        raise SystemExit("в google-services.json нет клиента для %s" % pkg)
    api_key = ""
    for k in client.get("api_key", []):
        if k.get("current_key"):
            api_key = k["current_key"]
            break
    vals = {
        "google_app_id": client["client_info"]["mobilesdk_app_id"],
        "gcm_defaultSenderId": pinfo.get("project_number", ""),
        "project_id": pinfo.get("project_id", ""),
        "google_api_key": api_key,
        "google_storage_bucket": pinfo.get("storage_bucket", ""),
    }
    out = ['<?xml version="1.0" encoding="utf-8"?>', "<resources>"]
    for k, v in vals.items():
        if v:
            out.append('    <string name="%s" translatable="false">%s</string>' % (k, xml_escape(v)))
    out.append("</resources>")
    with open(dst, "w", encoding="utf-8") as f:
        f.write("\n".join(out) + "\n")
    print("googleservices.xml: %d значений (ключи не печатаются)" % len([v for v in vals.values() if v]))


if __name__ == "__main__":
    main()
