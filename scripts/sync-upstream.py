#!/usr/bin/env python3
"""同步上游 Agent2API 版本，并写出 UPSTREAM_VERSION。

用法：
  scripts/sync-upstream.py            # 检查最新 release，有新版就写文件
  scripts/sync-upstream.py --force    # 无视本地版本，直接写最新
  scripts/sync-upstream.py --print    # 只打印最新 tag

退出码：
  0  有新版本（或 --print / --force 成功）
  10 已是最新
  1  出错

CI 用它做门禁：退出码 0 时继续编译发版，10 时跳过。
"""

import argparse
import json
import os
import sys
import urllib.request

REPO = "aimod-cc/Agent2API"
API = f"https://api.github.com/repos/{REPO}/releases/latest"


def latest_tag() -> str:
    req = urllib.request.Request(
        API,
        headers={
            "Accept": "application/vnd.github+json",
            "User-Agent": "agent2api-android-sync",
        },
    )
    token = os.environ.get("GITHUB_TOKEN")
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    with urllib.request.urlopen(req, timeout=30) as resp:
        data = json.load(resp)
    tag = data.get("tag_name", "").strip()
    if not tag:
        raise RuntimeError("上游 release 没有 tag_name")
    return tag


def read_local(path: str) -> str:
    if not os.path.exists(path):
        return ""
    with open(path, encoding="utf-8") as fh:
        return fh.read().strip()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--print", dest="print_only", action="store_true")
    parser.add_argument("--file", default="UPSTREAM_VERSION")
    args = parser.parse_args()

    try:
        tag = latest_tag()
    except Exception as exc:  # noqa: BLE001
        print(f"错误：查询上游 release 失败：{exc}", file=sys.stderr)
        return 1

    if args.print_only:
        print(tag)
        return 0

    local = read_local(args.file)
    if tag == local and not args.force:
        print(f"已是最新：{tag}")
        return 10

    with open(args.file, "w", encoding="utf-8") as fh:
        fh.write(tag + "\n")
    print(f"已写入 {args.file}：{tag}（原 {local or '无'}）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
