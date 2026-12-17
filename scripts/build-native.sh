#!/usr/bin/env bash
# 交叉编译上游 agent2api-server 为 Android bionic 可执行文件。
#
#   ./scripts/build-native.sh
#
# 依赖：
#   · rustup（stable 工具链，上游声明 rust-version 1.90）
#   · Android NDK r26+（ANDROID_NDK_HOME 或 ANDROID_NDK_ROOT 指向其根目录）
#
# 产物：build/native/arm64-v8a/agent2api-server
#
# ── 为什么要自己编 ────────────────────────────────────────────
# 官方发布的 agent2api-server-linux-arm64 是 glibc 动态链接（最高 GLIBC_2.35，
# NEEDED libgcc_s.so.1 / libm.so.6 / libc.so.6），Android 的 bionic 没有这些
# 符号与装载器，直接扔进去是 "not executable"。只能从源码按
# aarch64-linux-android 目标重编。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/upstream/Agent2API/desktop-tauri/src-tauri"
OUT="$ROOT/build/native/arm64-v8a"

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$NDK" ]; then
  for candidate in "$HOME/android-ndk" /opt/android-ndk /usr/local/android-ndk "${ANDROID_HOME:-/nonexistent}"/ndk/*; do
    if [ -d "$candidate/toolchains/llvm" ]; then
      NDK="$candidate"
      break
    fi
  done
fi
if [ -z "$NDK" ] || [ ! -d "$NDK/toolchains/llvm" ]; then
  echo "错误：找不到 Android NDK，请设置 ANDROID_NDK_HOME" >&2
  exit 1
fi

HOST_TAG="linux-x86_64"
case "$(uname -s)" in
  Darwin) HOST_TAG="darwin-x86_64" ;;
esac
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin"
# API 24 是 minSdk：与 app/build.gradle 保持一致
CLANG="$TOOLCHAIN/aarch64-linux-android24-clang"
if [ ! -x "$CLANG" ]; then
  echo "错误：找不到 $CLANG" >&2
  exit 1
fi

rustup target add aarch64-linux-android

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CLANG"
export CC_aarch64_linux_android="$CLANG"
export CXX_aarch64_linux_android="$TOOLCHAIN/aarch64-linux-android24-clang++"
export AR_aarch64_linux_android="$TOOLCHAIN/llvm-ar"
export RANLIB_aarch64_linux_android="$TOOLCHAIN/llvm-ranlib"
# rquickjs-sys 不提供 aarch64-linux-android 的预生成绑定，需开 bindgen 特性
# 现场生成（见 patches/rquickjs-bindgen.patch）；生成时走 NDK sysroot
# 找目标平台的系统头文件
RESOURCE_DIR="$("$TOOLCHAIN/clang" -print-resource-dir)"
if [ ! -f "$RESOURCE_DIR/include/stdbool.h" ]; then
  echo "错误：NDK clang resource-dir 缺少 stdbool.h：$RESOURCE_DIR" >&2
  exit 1
fi
export LIBCLANG_PATH="${LIBCLANG_PATH:-$NDK/toolchains/llvm/prebuilt/$HOST_TAG/lib}"
export BINDGEN_EXTRA_CLANG_ARGS="--sysroot=$NDK/toolchains/llvm/prebuilt/$HOST_TAG/sysroot -resource-dir=$RESOURCE_DIR ${BINDGEN_EXTRA_CLANG_ARGS:-}"
export CARGO_BUILD_JOBS="${CARGO_BUILD_JOBS:-2}"
# This constrained build workspace is non-root and omits a system host cc. Zig
# provides a hermetic host C compiler for procedural build dependencies; the
# Android target linker remains the official NDK clang wrapper above.
if ! command -v cc >/dev/null 2>&1; then
  if [ -n "${A2A_HOST_ZIG:-}" ] && [ -x "$A2A_HOST_ZIG" ]; then
    export CC="$A2A_HOST_ZIG cc -target x86_64-linux-gnu -fno-sanitize=all"
    export CXX="$A2A_HOST_ZIG c++ -target x86_64-linux-gnu -fno-sanitize=all"
    export AR="${A2A_HOST_ZIG%/zig}/zig ar"
  else
    echo "错误：找不到宿主机 C 编译器。可设置 A2A_HOST_ZIG=/path/to/zig 供构建期 C 依赖使用。" >&2
    exit 1
  fi
fi

cd "$SRC"

# 应用上游补丁（upstream/patches/*.patch，见 .gitignore 的例外规则）：
# android-plugin-target：Android 平台上游默认走 unknown-OS 分支，
#   本补丁显式映射为 Linux 插件包格式；
# rquickjs-bindgen：rquickjs-sys 不提供 Android 预生成绑定，开 bindgen 现场生成。
for PATCH in "$ROOT/upstream/patches/"*.patch; do
  [ -f "$PATCH" ] || continue
  if git -C "$ROOT/upstream/Agent2API" apply --check "$PATCH" >/dev/null 2>&1; then
    git -C "$ROOT/upstream/Agent2API" apply "$PATCH"
    echo "✓ 已应用补丁：$(basename "$PATCH")"
  else
    echo "补丁已被上游吸收或有冲突，检查 $PATCH" >&2
    git -C "$ROOT/upstream/Agent2API" apply --reverse --check "$PATCH" >/dev/null 2>&1 || exit 1
  fi
done

# This is a critical Android stability guard: plugin install/activation starts
# the Wasmtime engine. Never build a gateway that can fall back to native JIT
# under Android's restricted executable-memory/membarrier environment.
COMPAT="$SRC/server/src/server/core/plugin_host/wasm/compilation.rs"
if ! grep -Fq 'if cfg!(target_os = "android") {' "$COMPAT" \
  || ! grep -Fq 'apply_pulley_target(config)?;' "$COMPAT" \
  || ! grep -Fq 'Android 环境：Wasm 引擎使用解释执行兼容模式' "$COMPAT"; then
  echo "错误：Android Wasm Pulley 兼容保护缺失；拒绝构建可能触发原生 JIT 崩溃的网关" >&2
  exit 1
fi
echo "✓ Android Wasm Pulley 兼容保护已确认"

# 只编 headless 服务端；桌面壳不进入 Android 构建。
# 注意：不加 --locked。rquickjs-bindgen 补丁给依赖图新增了 bindgen 等
# crate，Cargo.lock 必须在构建时更新；cargo 会保留其余已锁定版本。
cargo build \
  --release \
  -p agent2api-server \
  --target aarch64-linux-android \
  --target-dir "$ROOT/build/cargo-target"

mkdir -p "$OUT"
cp "$ROOT/build/cargo-target/aarch64-linux-android/release/agent2api-server" \
   "$OUT/agent2api-server"
chmod 0755 "$OUT/agent2api-server"

echo "✓ 原生网关已生成：$OUT/agent2api-server"
file "$OUT/agent2api-server" 2>/dev/null || true
echo "  NEEDED 应为 libc.so / libdl.so / liblog.so（bionic），不应出现 libm.so.6"
readelf -d "$OUT/agent2api-server" 2>/dev/null | grep NEEDED || true
