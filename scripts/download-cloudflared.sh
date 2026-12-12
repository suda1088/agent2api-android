#!/usr/bin/env bash
# 下载 cloudflared（静态链接 Go 二进制）到 build/native/arm64-v8a/。
#
#   ./scripts/download-cloudflared.sh
#
# 为什么用 cloudflared：
#   · 静态链接、单文件、直接 exec，Android 上不需要 root；
#   · quick 隧道（--url）免账号，开箱生成 *.trycloudflare.com 地址；
#   · 命名隧道（--token）走出站连接，手机无需公网 IP、无需路由器端口映射。
#
# 可选：设 CLOUDFLARED_URL 覆盖下载地址（内网镜像 / 固定版本）。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT_DIR="$ROOT/build/native/arm64-v8a"
OUT="$OUT_DIR/cloudflared"
URL="${CLOUDFLARED_URL:-https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-arm64}"

mkdir -p "$OUT_DIR"

echo "→ 下载 cloudflared：$URL"
curl -fL --retry 3 --retry-delay 2 -o "$OUT.tmp" "$URL"
mv "$OUT.tmp" "$OUT"
chmod 0755 "$OUT"

if ! head -c 4 "$OUT" | grep -q $'\x7fELF'; then
  echo "错误：下载内容不是 ELF 可执行文件（可能被墙或返回了 HTML）" >&2
  rm -f "$OUT"
  exit 1
fi

echo "✓ cloudflared 就位：$(du -h "$OUT" | cut -f1)"
