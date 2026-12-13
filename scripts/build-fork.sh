#!/usr/bin/env bash
# 本 fork 的本地构建脚本：固定正式签名，产出可直接覆盖安装的 APK。
#
# 必需环境变量（见 SIGNING.md）：
#   KEYSTORE_PATH  KEYSTORE_PASSWORD  KEY_ALIAS  KEY_PASSWORD
# 可选：
#   JAVA_HOME       指定 JDK（需要 21+）
#   GRADLE_BIN      指定 gradle 可执行文件（默认取 PATH 里的 gradle）
#   BUMP            传 1 时把 appVersionCode +1、-mimo.N 后缀 +1
#   OUT_DIR         产物复制目录（默认不复制）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$ROOT/android"
GRADLE_BIN="${GRADLE_BIN:-gradle}"
[[ -n "${JAVA_HOME:-}" ]] && export PATH="$JAVA_HOME/bin:$PATH"

for name in KEYSTORE_PATH KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD; do
    if [[ -z "${!name:-}" ]]; then
        echo "缺少环境变量 $name（见 SIGNING.md）" >&2
        exit 1
    fi
done
[[ -f "$KEYSTORE_PATH" ]] || { echo "密钥库不存在：$KEYSTORE_PATH" >&2; exit 1; }

PROPS="$ANDROID_DIR/gradle.properties"
# 版本号与上游 HyperIsland 保持一致（appVersionName / appVersionCode 不在这里动），
# 自己的迭代只递增 forkPatch，App 关于页显示成 3.3.7(2026120701) · fork N。
if [[ "${BUMP:-0}" == "1" ]]; then
    patch=$(grep -oP '(?<=^forkPatch=)\d+' "$PROPS" 2>/dev/null || true)
    patch=${patch:-0}
    next_patch=$((patch + 1))
    if grep -q '^forkPatch=' "$PROPS"; then
        sed -i "s/^forkPatch=.*/forkPatch=$next_patch/" "$PROPS"
    else
        printf 'forkPatch=%s\n' "$next_patch" >> "$PROPS"
    fi
    echo "补丁级别 -> fork$next_patch"
    grep -E '^appVersion(Name|Code)=' "$PROPS" | sed 's/^/  版本号（跟随上游）：/'
fi

"$GRADLE_BIN" -p "$ANDROID_DIR" --no-daemon \
    -Dorg.gradle.jvmargs="-Xmx2500m -XX:MaxMetaspaceSize=1g" \
    :app:assembleReleaseFast

APK="$ROOT/build/app/outputs/apk/releaseFast/app-releaseFast.apk"
[[ -f "$APK" ]] || { echo "没有找到产物：$APK" >&2; exit 1; }

APKSIGNER="${APKSIGNER_JAR:-}"
if [[ -z "$APKSIGNER" ]]; then
    for candidate in "$ANDROID_DIR"/../build-tools/*/lib/apksigner.jar \
                     "${ANDROID_HOME:-}/build-tools"/*/lib/apksigner.jar; do
        [[ -f "$candidate" ]] && APKSIGNER="$candidate" && break
    done
fi
if [[ -n "$APKSIGNER" ]]; then
    certs=$(java -jar "$APKSIGNER" verify --print-certs "$APK" 2>&1 | head -2)
    echo "$certs"
    if grep -q "Android Debug" <<<"$certs"; then
        echo "签名错误：仍是 debug 签名，检查 KEYSTORE_* 环境变量" >&2
        exit 1
    fi
else
    echo "警告：找不到 apksigner，跳过签名自检" >&2
fi

echo "产物：$APK"
sha256sum "$APK" || true

if [[ -n "${OUT_DIR:-}" ]]; then
    mkdir -p "$OUT_DIR"
    cp "$APK" "$OUT_DIR/"
    echo "已复制到：$OUT_DIR"
fi
