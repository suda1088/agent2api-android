#!/usr/bin/env bash
# 把编好的原生二进制与上游界面铺进 APK。
#
#   ./scripts/stage-assets.sh
#
# 输入：
#   build/native/arm64-v8a/agent2api-server     （build-native.sh 产出）
#   build/native/arm64-v8a/cloudflared          （可选，download-cloudflared.sh 产出）
#   upstream/Agent2API/desktop-tauri/ui         （fetch-upstream.sh 检出）
#
# 输出：
#   app/src/main/jniLibs/arm64-v8a/libagent2api-server.so
#   app/src/main/jniLibs/arm64-v8a/libcloudflared.so
#   app/src/main/assets/ui/**
#
# 为什么二进制走 jniLibs 而不是 assets：
#   Android 10+ 禁止从 filesDir 这类可写目录 exec（W^X，error=13
#   Permission denied），chmod +x 也救不了。改成 lib*.so 放 jniLibs，
#   安装时由系统解压到 nativeLibraryDir（0755，可执行），
#   运行时直接从那里拉起（见 NativeRuntime.serverBin/cloudflaredBin）。
#   配合 app/build.gradle 里 useLegacyPackaging=true，否则 .so 只留在
#   APK 里不落盘，同样没法 exec。
#
# 注意：jniLibs 与 assets 都不打进 git（.gitignore 已排除），CI 每次构建现场生成。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC_NATIVE="$ROOT/build/native/arm64-v8a"
SRC_UI="$ROOT/upstream/Agent2API/desktop-tauri/ui"
DEST_LIB="$ROOT/app/src/main/jniLibs/arm64-v8a"
DEST_ASSETS="$ROOT/app/src/main/assets"

if [ ! -f "$SRC_NATIVE/agent2api-server" ]; then
  echo "错误：缺少 $SRC_NATIVE/agent2api-server，先跑 scripts/build-native.sh" >&2
  exit 1
fi
if [ ! -f "$SRC_UI/index.html" ] || [ ! -f "$SRC_UI/m.html" ]; then
  echo "错误：$SRC_UI 不是有效的上游界面目录，先跑 scripts/fetch-upstream.sh" >&2
  exit 1
fi

rm -rf "$DEST_LIB" "$DEST_ASSETS/ui"
mkdir -p "$DEST_LIB"

cp "$SRC_NATIVE/agent2api-server" "$DEST_LIB/libagent2api-server.so"
chmod 0755 "$DEST_LIB/libagent2api-server.so"

if [ -f "$SRC_NATIVE/cloudflared" ]; then
  cp "$SRC_NATIVE/cloudflared" "$DEST_LIB/libcloudflared.so"
  chmod 0755 "$DEST_LIB/libcloudflared.so"
  echo "✓ cloudflared 已内置（公网隧道可用）"
else
  echo "! 未找到 cloudflared：本次构建不含公网隧道功能"
fi

# 上游 ui/ 原样搬运：headless 形态由网关自己托管（AGENT2API_UI_DIR）
mkdir -p "$DEST_ASSETS"
cp -r "$SRC_UI" "$DEST_ASSETS/ui"

# 手机面板入口是 /m（ui/m.html + ui/m/），桌面面板入口是 /（ui/index.html）。
# 两者都在，用户从浏览器打开 http://ip:3065 会得到桌面面板，/m 是手机面板。

echo "✓ 资源已铺好："
du -sh "$DEST_LIB" "$DEST_ASSETS/ui" 2>/dev/null || true
