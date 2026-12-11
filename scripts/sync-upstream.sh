#!/usr/bin/env bash
# 同步上游 1812z/HyperIsland 到本 fork，并在合并后自动核对几处关键接线。
# 用法：./scripts/sync-upstream.sh [upstream 分支，默认 main]
set -euo pipefail

BRANCH="${1:-main}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if ! git remote get-url upstream >/dev/null 2>&1; then
    git remote add upstream https://github.com/1812z/HyperIsland
    echo "已添加 upstream 远端"
fi

git fetch upstream --prune
if ! git merge --no-edit "upstream/$BRANCH"; then
    cat <<'EOF'

合并有冲突。按 MAINTAINING-FORK.md 的「会冲突的地方」处理，通常只有：
  - android/gradle.properties      （保留上游数值 + -mimo.N / +N）
  - META-INF/xposed/scope.list     （保留上游全部 + com.xiaomi.aiservice）
  - compose 侧几处 pref_ai_engine 与引擎分支
处理完 git add -A && git commit，再重跑本脚本做自检。
EOF
    exit 1
fi

echo "--- 关键接线自检 ---"
check() {
    if grep -q "$2" "$1"; then
        echo "ok   $3"
    else
        echo "FAIL $3  ($1 里找不到 $2)"
    fi
}
check android/app/src/main/resources/META-INF/xposed/scope.list "com.xiaomi.aiservice" "作用域包含小米 AI 服务"
check android/app/src/main/kotlin/io/github/hyperisland/xposed/HyperIslandModule.kt "MiMoWorker.install" "模块入口分发到 MiMoWorker"
check android/app/src/main/kotlin/io/github/hyperisland/data/RemotePrefsRouting.kt "pref_ai_engine" "pref_ai_engine 路由"
check android/app/src/main/kotlin/io/github/hyperisland/compose/data/ConfigSectionRegistry.kt "pref_ai_engine" "设置分区含 pref_ai_engine"
check android/app/src/main/kotlin/io/github/hyperisland/xposed/template/AINotificationIslandNotification.kt "ENGINE_LOCAL" "AI 模板仍保留端侧分支"
check android/app/src/main/kotlin/io/github/hyperisland/xposed/template/renderer/image_text_with_buttons/ImageTextWithButtonsRenderer.kt "rightTitle.isBlank()" "空右栏改单侧布局"

echo "--- 当前版本 ---"
grep -E '^appVersion' android/gradle.properties

cat <<'EOF'

下一步：
  1. 若上游改了 AI 摘要入口（fetchAiText/callAiApi），检查 callLocalMiMo 是否仍挂在新入口上；
  2. BUMP=1 出包（SIGNING.md 里的四个环境变量）：
     KEYSTORE_PATH=... KEYSTORE_PASSWORD=... KEY_ALIAS=hyperisland KEY_PASSWORD=... \
       BUMP=1 ./scripts/build-fork.sh
  3. 安装后到 LSPosed 里把模块「关一次再打开」，否则 lspd 仍用旧 apk 路径（静默跳过模块）。
EOF
