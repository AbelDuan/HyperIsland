#!/usr/bin/env bash
# 从上游 Tiamo-wow/SuperIsland 重取人脸岛源码，并重新打上本 fork 的适配补丁。
#
# 用法：
#   ./scripts/sync-superisland.sh                # 取上游 main
#   REF=v0.8.0 ./scripts/sync-superisland.sh     # 取指定 tag / 分支
#
# 只覆盖人脸岛相关路径，绝不动 module/ 里 pinGlass、pinSwipe、pinLayout、
# wallpaperBlur、applock 那些注册器（本 fork 没有移植它们）。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REF="${REF:-main}"
TMP="$(mktemp -d /tmp/si-sync.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT

echo "== 下载 SuperIsland@$REF"
python3 - "$REF" "$TMP" <<'PY'
import io, sys, urllib.request, zipfile
ref, tmp = sys.argv[1], sys.argv[2]
url = f"https://codeload.github.com/Tiamo-wow/SuperIsland/zip/refs/heads/{ref}"
if ref.startswith("v"):
    url = f"https://codeload.github.com/Tiamo-wow/SuperIsland/zip/refs/tags/{ref}"
req = urllib.request.Request(url, headers={"User-Agent": "curl/8"})
data = urllib.request.urlopen(req, timeout=180).read()
zipfile.ZipFile(io.BytesIO(data)).extractall(tmp)
print(f"   {len(data)} bytes")
PY
SRC="$(find "$TMP" -maxdepth 1 -type d -name 'SuperIsland-*' | head -1)"
[[ -d "$SRC" ]] || { echo "解包失败" >&2; exit 1; }

JAVA_SRC="$SRC/app/src/main/java"
DST_JAVA="$ROOT/android/app/src/main/java"

echo "== 覆盖人脸岛源码"
rm -rf "$DST_JAVA/com/android/systemui/faceisland"
cp -r "$JAVA_SRC/com/android/systemui/faceisland" "$DST_JAVA/com/android/systemui/"
rm -rf "$DST_JAVA/miui/systemui/dynamicisland/faceisland"
cp -r "$JAVA_SRC/miui/systemui/dynamicisland/faceisland" "$DST_JAVA/miui/systemui/dynamicisland/"

for f in module/RuntimeSettings.java module/RuntimeLogQueue.java \
         module/HookRegistrar.java module/KeyguardStatusBarHookRegistrar.java \
         module/PluginIslandWidthCalculation.java \
         compatibility/RuntimeCompatibilityChecker.java \
         settings/FaceAnimationMode.java settings/LockStyle.java \
         settings/LockscreenCollapseMode.java settings/MaterialBackgroundMode.java \
         settings/MaterialStyle.java settings/MiddleIslandSize.java settings/PinLayoutConfig.java \
         preview/SettingsPreviewProtocol.java \
         applock/AppLockEventProtocol.java applock/AppLockEventTransport.java \
         applock/AppLockRuntimeTrace.java; do
    cp "$JAVA_SRC/com/leon/superisland/$f" "$DST_JAVA/com/leon/superisland/$f"
done

echo "== 拷贝 Lottie 资源与编译桩"
mkdir -p "$ROOT/android/app/src/main/res/raw" "$ROOT/android/compile-stubs/android/hardware/face"
cp "$SRC/app/src/main/res/raw/"*.json "$ROOT/android/app/src/main/res/raw/"
cp "$SRC/compile-stubs/android/hardware/face/FaceManager.java" \
   "$ROOT/android/compile-stubs/android/hardware/face/"

echo "== 重新打适配补丁"
python3 - "$DST_JAVA" <<'PY'
import re, sys
base = sys.argv[1]

# 1) RuntimeSettings：配置源换成 HyperIsland 适配器
p = f"{base}/com/leon/superisland/module/RuntimeSettings.java"
s = open(p, encoding="utf-8").read()
s = s.replace(
    "SharedPreferences preferences = currentModule.getRemotePreferences(FILE_NAME);",
    "SharedPreferences preferences = FaceIslandPrefs.get();")
if "import io.github.hyperisland.faceisland.FaceIslandPrefs;" not in s:
    s = s.replace("import io.github.libxposed.api.XposedModule;",
                  "import io.github.libxposed.api.XposedModule;\n\nimport io.github.hyperisland.faceisland.FaceIslandPrefs;", 1)
open(p, "w", encoding="utf-8").write(s)
print("   RuntimeSettings: prefs -> FaceIslandPrefs")

# 2) HookRegistrar：公开入口 + 开关判定交给 RuntimeSettings
p = f"{base}/com/leon/superisland/module/HookRegistrar.java"
s = open(p, encoding="utf-8").read()
s = s.replace("final class HookRegistrar {", "public final class HookRegistrar {", 1)
s = s.replace("    static void register(XposedModule module, String packageName, ClassLoader classLoader) {",
              "    public static void register(XposedModule module, String packageName, ClassLoader classLoader) {", 1)
s = re.sub(r"    private static boolean isModuleEnabled\(\) \{.*?\n    \}\n",
           "    /** 开关由 HyperIsland 的面板统一判定：人脸岛开启且引擎为原生视图。 */\n"
           "    private static boolean isModuleEnabled() {\n"
           "        try {\n            return RuntimeSettings.moduleEnabled();\n"
           "        } catch (Throwable error) {\n            return false;\n        }\n    }\n",
           s, count=1, flags=re.S)
open(p, "w", encoding="utf-8").write(s)
print("   HookRegistrar: public entry + RuntimeSettings.moduleEnabled")
PY

echo
echo "完成。接下来："
echo "  1. 若上游新增设置项，在 FaceIslandPrefs.kt 的映射表补一行"
echo "  2. ./scripts/build-fork.sh（或 gradle :app:assembleRelease）出包验证"
