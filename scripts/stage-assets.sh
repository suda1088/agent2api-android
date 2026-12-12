#!/usr/bin/env bash
# 把编好的原生二进制与上游界面铺进 app/src/main/assets/。
#
#   ./scripts/stage-assets.sh
#
# 输入：
#   build/native/arm64-v8a/agent2api-server     （build-native.sh 产出）
#   build/native/arm64-v8a/cloudflared          （可选，download-cloudflared.sh 产出）
#   upstream/Agent2API/desktop-tauri/ui         （fetch-upstream.sh 检出）
#
# 输出：
#   app/src/main/assets/native/arm64-v8a/agent2api-server
#   app/src/main/assets/native/arm64-v8a/cloudflared
#   app/src/main/assets/ui/**
#
# 注意：assets 不打进 git（.gitignore 已排除），CI 每次构建现场生成。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC_NATIVE="$ROOT/build/native/arm64-v8a"
SRC_UI="$ROOT/upstream/Agent2API/desktop-tauri/ui"
DEST="$ROOT/app/src/main/assets"

if [ ! -f "$SRC_NATIVE/agent2api-server" ]; then
  echo "错误：缺少 $SRC_NATIVE/agent2api-server，先跑 scripts/build-native.sh" >&2
  exit 1
fi
if [ ! -f "$SRC_UI/index.html" ] || [ ! -f "$SRC_UI/m.html" ]; then
  echo "错误：$SRC_UI 不是有效的上游界面目录，先跑 scripts/fetch-upstream.sh" >&2
  exit 1
fi

rm -rf "$DEST/native" "$DEST/ui"
mkdir -p "$DEST/native/arm64-v8a"

cp "$SRC_NATIVE/agent2api-server" "$DEST/native/arm64-v8a/agent2api-server"
chmod 0755 "$DEST/native/arm64-v8a/agent2api-server"

if [ -f "$SRC_NATIVE/cloudflared" ]; then
  cp "$SRC_NATIVE/cloudflared" "$DEST/native/arm64-v8a/cloudflared"
  chmod 0755 "$DEST/native/arm64-v8a/cloudflared"
  echo "✓ cloudflared 已内置（公网隧道可用）"
else
  echo "! 未找到 cloudflared：本次构建不含公网隧道功能"
fi

# 上游 ui/ 原样搬运：headless 形态由网关自己托管（AGENT2API_UI_DIR）
cp -r "$SRC_UI" "$DEST/ui"

# 手机面板入口是 /m（ui/m.html + ui/m/），桌面面板入口是 /（ui/index.html）。
# 两者都在，用户从浏览器打开 http://ip:3065 会得到桌面面板，/m 是手机面板。

echo "✓ 资源已铺好："
du -sh "$DEST/native" "$DEST/ui" 2>/dev/null || true
