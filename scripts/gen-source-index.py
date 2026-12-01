#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 FnDepot（fnpack.json，schema_version=2）与 Moo（moo.json）的应用源索引。

CI 在 Release 上传完成后调用：读取 VERSION、两个 fpk 的 sha256/大小，
把新版本写进 releases（保留历史版本），同时更新最新版字段。
"""
import argparse
import hashlib
import json
import os
import re
import datetime

APP_KEY = "meeko-console-client"
DISPLAY_NAME = "Meeko 面板"
DESC = ("SSL 证书自动申请与续期、DDNS 动态解析、EasyTier 组网、NPS 客户端、"
        "本地与七牛云备份还原一体化控制台。飞牛原生应用（内置 node / caddy / easytier / npc，免 Docker）。")
CATEGORY = "系统工具"
SERVICE_PORT = "9443"
OS_MIN = "0.9.0"


def sha256_of(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def extract_changelog(version):
    """从 CHANGELOG.md 里取该版本的正文，作为源里的更新说明。"""
    path = "CHANGELOG.md"
    if not os.path.exists(path):
        return ""
    with open(path, encoding="utf-8") as f:
        text = f.read()
    m = re.search(r"^##\s+%s\s*.*$" % re.escape(version), text, re.M)
    if not m:
        return ""
    start = m.end()
    nxt = re.search(r"^##\s+", text[start:], re.M)
    body = text[start:start + nxt.start()] if nxt else text[start:]
    lines = []
    for line in body.splitlines():
        s = line.strip()
        if not s or s.startswith("###"):
            continue
        s = re.sub(r"^[-*]\s*", "", s)
        # 源里的更新说明是纯文本/HTML，去掉 markdown 记号
        s = s.replace("**", "").replace("`", "")
        if s:
            lines.append(s)
    return "\n".join(lines)[:900]


def load_json(path, default):
    if os.path.exists(path):
        try:
            with open(path, encoding="utf-8") as f:
                return json.load(f)
        except Exception:
            pass
    return default


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", required=True)
    ap.add_argument("--tag", required=True)
    ap.add_argument("--repo", required=True)
    ap.add_argument("--x86-file", required=True)
    ap.add_argument("--arm-file", required=True)
    ap.add_argument("--x86-url", required=True)
    ap.add_argument("--arm-url", required=True)
    args = ap.parse_args()

    raw = "https://raw.githubusercontent.com/%s/main" % args.repo
    homepage = "https://github.com/%s" % args.repo
    now = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8))).replace(microsecond=0).isoformat()
    changelog = extract_changelog(args.version) or ("Meeko 面板 v%s 发布" % args.version)

    pkgs = {
        "x86": {
            "download_url": args.x86_url,
            "sha256": sha256_of(args.x86_file),
            "size": os.path.getsize(args.x86_file),
        },
        "arm": {
            "download_url": args.arm_url,
            "sha256": sha256_of(args.arm_file),
            "size": os.path.getsize(args.arm_file),
        },
    }

    # ---------- FnDepot ----------
    fnpack = load_json("fnpack.json", {
        "schema_version": "2",
        "source_info": {
            "name": "Meeko 面板",
            "author": "cnMeeko",
            "homepage": homepage,
            "description": "Meeko 面板（SSL 证书 / DDNS / EasyTier / NPS 客户端 / 备份还原）与飞牛原生客户端版安装包。",
        },
        "apps": {},
    })
    fnpack["schema_version"] = "2"
    apps = fnpack.setdefault("apps", {})
    app = apps.setdefault(APP_KEY, {})
    app.update({
        "display_name": DISPLAY_NAME,
        "desc": DESC,
        "platform": ["x86", "arm"],
        "categories": [CATEGORY],
        "icon_url": "%s/FN/ICON_256.PNG" % raw,
        "readme_url": "%s/README.md" % raw,
        "bug_report_url": "%s/issues" % homepage,
        "maintainer": "cnMeeko",
        "distributor": "cnMeeko",
        "run_as": "root",
        "install_type": "",
        "is_docker": False,
        "service_port": SERVICE_PORT,
    })
    releases = app.setdefault("releases", {})
    releases[args.version] = {
        "changelog": changelog,
        "updated_at": now,
        "os_min_version": OS_MIN,
        "packages": pkgs,
    }
    with open("fnpack.json", "w", encoding="utf-8", newline="\n") as f:
        json.dump(fnpack, f, ensure_ascii=False, indent=2)
        f.write("\n")

    # ---------- Moo ----------
    moo = load_json("moo.json", {
        "schema_version": "moo",
        "source_info": {},
        "apps": {},
    })
    moo["schema_version"] = "moo"
    moo["source_info"] = {
        "name": "Meeko 面板源",
        "homepage": homepage,
        "distributor": "cnMeeko",
        "generated_by": "fnos-fpk workflow (gen-source-index.py)",
        "description": "Meeko 面板的飞牛原生安装包源（x86 / arm），由 GitHub Action 自动构建与更新。",
        "updated_at": now,
    }
    mapp = moo.setdefault("apps", {}).setdefault(APP_KEY, {})
    mrel = mapp.setdefault("releases", {})
    mrel[args.version] = {
        "updated_at": now,
        "changelog": changelog,
        "os_min_version": OS_MIN,
        "packages": {
            "x86": dict(pkgs["x86"], size_mb=round(pkgs["x86"]["size"] / 1048576.0, 2)),
            "arm": dict(pkgs["arm"], size_mb=round(pkgs["arm"]["size"] / 1048576.0, 2)),
        },
    }
    # 最新版字段用刚发布这份
    first = mapp.get("first_release_at") or now
    mapp.update({
        "display_name": DISPLAY_NAME,
        "app_type": "native",
        "platform": ["x86", "arm"],
        "desc": DESC,
        "author": "cnMeeko",
        "distributor": "cnMeeko",
        "homepage": homepage,
        "bug_report_url": "%s/issues" % homepage,
        "license": "MIT",
        "icon_url": "%s/FN/ICON_256.PNG" % raw,
        "readme_url": "%s/README.md" % raw,
        "labels": CATEGORY,
        "install_type": "系统空间",
        "preview_urls": [],
        "download_count": 0,
        "first_release_at": first,
        "updated_at": now,
        "version": args.version,
        "download_url": pkgs["x86"]["download_url"],
        "sha256": pkgs["x86"]["sha256"],
        "size": pkgs["x86"]["size"],
        "size_mb": round(pkgs["x86"]["size"] / 1048576.0, 2),
        "service_port": SERVICE_PORT,
    })
    with open("moo.json", "w", encoding="utf-8", newline="\n") as f:
        json.dump(moo, f, ensure_ascii=False, indent=2)
        f.write("\n")

    print("生成 fnpack.json / moo.json 完成：v%s（x86 %d B, arm %d B）"
          % (args.version, pkgs["x86"]["size"], pkgs["arm"]["size"]))


if __name__ == "__main__":
    main()
