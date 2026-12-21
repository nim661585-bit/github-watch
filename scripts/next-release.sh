#!/usr/bin/env bash
# 计算下一次要发布的版本；源码有变化时自动递增补丁号并提交回 main。
#
# 输出（写入 $GITHUB_OUTPUT 或标准输出）：
#   release=true|false   本次是否需要构建并发布
#   tag=vX.Y.Z           目标 Release 标签
#   version=X.Y.Z        目标版本号（对应 wear/build.sh 的 VER_NAME）
#   target_sha=<sha>     Release 应指向的提交
#   apk=dist/GitHubWatch-X.Y.Z.apk
#   bumped=true|false    是否发生了自动递增
#
# 规则：
#   1. wear/build.sh 里的 VER_NAME 对应 tag 不存在 → 按声明的版本发布（手动改版本号）
#   2. tag 已存在但 wear/src、wear/res、AndroidManifest.xml、build.sh 相对该 tag 有改动
#      → 补丁号 +1、VER_CODE +1，提交回 main 后发布新版本
#   3. 其余情况（只改了文档/脚本/工作流）→ 跳过；FORCE=true 时强制重发当前版本
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BUILD="$ROOT/wear/build.sh"
FORCE="${FORCE:-false}"
BRANCH="${BRANCH:-main}"
cd "$ROOT"

out() { if [ -n "${GITHUB_OUTPUT:-}" ]; then echo "$1" >> "$GITHUB_OUTPUT"; else echo "$1"; fi; }

read_ver() { grep -E "^$1=" "$BUILD" | head -1 | sed -E 's/.*"([^"]+)".*/\1/'; }

VER_NAME="$(read_ver VER_NAME)"
VER_CODE="$(read_ver VER_CODE)"
TAG="v$VER_NAME"

git fetch --tags --force --quiet || true
tag_exists() { git rev-parse -q --verify "refs/tags/$1" >/dev/null; }

SRC_PATHS=(wear/src wear/res wear/AndroidManifest.xml wear/build.sh)

SRC_CHANGED=false
if tag_exists "$TAG"; then
  if ! git diff --quiet "refs/tags/$TAG" HEAD -- "${SRC_PATHS[@]}"; then SRC_CHANGED=true; fi
fi

NEED=true
if tag_exists "$TAG" && [ "$SRC_CHANGED" = "false" ]; then NEED=false; fi
if [ "$NEED" = "false" ] && [ "$FORCE" = "true" ]; then NEED=true; fi

if [ "$NEED" = "false" ]; then
  out "release=false"
  echo "相对 $TAG 没有需要发布的源码改动，跳过构建。"
  exit 0
fi

BUMPED=false
if tag_exists "$TAG" && [ "$SRC_CHANGED" = "true" ]; then
  # 以声明版本与现有最新 tag 中较大的一个为基准，避免版本倒退
  BASE="$VER_NAME"
  LATEST="$(git tag -l 'v*' --sort=-v:refname | head -1 | sed 's/^v//')"
  if [ -n "$LATEST" ] && [ "$(printf '%s\n%s\n' "$BASE" "$LATEST" | sort -V | tail -1)" = "$LATEST" ]; then
    BASE="$LATEST"
  fi
  CODE="$VER_CODE"
  while :; do
    MAJOR="$(echo "$BASE" | cut -d. -f1)"
    MINOR="$(echo "$BASE" | cut -d. -f2)"
    PATCH="$(echo "$BASE" | cut -d. -f3)"
    [ -n "$PATCH" ] || PATCH=0
    NEW_VER="$MAJOR.$MINOR.$((PATCH + 1))"
    CODE=$((CODE + 1))
    TAG="v$NEW_VER"
    if ! tag_exists "$TAG"; then break; fi
    BASE="$NEW_VER"
  done

  sed -i -E "s/^VER_NAME=\"[^\"]*\"/VER_NAME=\"$NEW_VER\"/; s/^VER_CODE=\"[^\"]*\"/VER_CODE=\"$CODE\"/" "$BUILD"
  git config user.name "github-actions[bot]"
  git config user.email "41898282+github-actions[bot]@users.noreply.github.com"
  git add wear/build.sh
  git commit -q -m "chore(release): $TAG"
  git pull -q --rebase origin "$BRANCH"
  git push -q origin "HEAD:$BRANCH"
  BUMPED=true
  VER_NAME="$NEW_VER"
  echo "检测到源码更新：自动递增到 $TAG（versionCode $CODE）"
fi

TARGET_SHA="$(git rev-parse HEAD)"

out "release=true"
out "tag=$TAG"
out "version=$VER_NAME"
out "target_sha=$TARGET_SHA"
out "apk=dist/GitHubWatch-$VER_NAME.apk"
out "bumped=$BUMPED"
