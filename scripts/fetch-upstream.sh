#!/usr/bin/env bash
# 拉取上游 Agent2API 源码到 upstream/ 目录，并检出指定 tag。
#
#   ./scripts/fetch-upstream.sh            # 用 UPSTREAM_VERSION 里的 tag
#   ./scripts/fetch-upstream.sh v3.6.8     # 指定 tag
#
# 上游仓库：https://github.com/aimod-cc/Agent2API （AGPL-3.0-only）
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
UPSTREAM_DIR="$ROOT/upstream/Agent2API"
REPO="https://github.com/aimod-cc/Agent2API.git"

TAG="${1:-}"
if [ -z "$TAG" ] && [ -f "$ROOT/UPSTREAM_VERSION" ]; then
  TAG="$(tr -d '[:space:]' < "$ROOT/UPSTREAM_VERSION")"
fi
if [ -z "$TAG" ]; then
  echo "错误：未指定 tag，且 $ROOT/UPSTREAM_VERSION 不存在" >&2
  exit 1
fi

echo "→ 上游 tag：$TAG"

if [ ! -d "$UPSTREAM_DIR/.git" ]; then
  mkdir -p "$(dirname "$UPSTREAM_DIR")"
  git clone --filter=blob:none --no-checkout "$REPO" "$UPSTREAM_DIR"
fi

cd "$UPSTREAM_DIR"
git fetch --depth 1 origin "refs/tags/$TAG:refs/tags/$TAG" 2>/dev/null \
  || git fetch --depth 1 origin "$TAG"
git checkout -f "FETCH_HEAD" 2>/dev/null || git checkout -f "$TAG"

echo "✓ 上游源码已就位：$UPSTREAM_DIR"
echo "  版本：$(git describe --tags --always 2>/dev/null || echo "$TAG")"
