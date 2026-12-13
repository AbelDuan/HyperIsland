#!/usr/bin/env bash
# 检查上游 1812z/HyperIsland 是否有新版本：只比版本号 + 包名，
# 因为本 fork 的 appVersionName / appVersionCode 始终与上游保持一致。
#
# 用法：
#   ./scripts/check-upstream.sh          # 只看结果
#   ./scripts/check-upstream.sh --json   # 输出机器可读结果（给 CI 用）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JSON=0
[[ "${1:-}" == "--json" ]] && JSON=1

python3 - "$ROOT" "$JSON" <<'PY'
import json
import os
import re
import sys
import urllib.request

root, as_json = sys.argv[1], sys.argv[2] == "1"
UPSTREAM = "1812z/HyperIsland"
PAT_PATTERN = r"(github_pat_[0-9A-Za-z_]+|ghp_[0-9A-Za-z]+)"


def token():
    path = os.path.expanduser("~/.dsh/ACCOUNT.md")
    if not os.path.exists(path):
        return None
    with open(path, encoding="utf-8") as handle:
        match = re.search(PAT_PATTERN, handle.read())
    return match.group(1) if match else None


def fetch(url: str) -> str:
    headers = {"User-Agent": "hyperisland-check-upstream"}
    pat = token()
    if pat and "api.github.com" in url:
        headers["Authorization"] = "Bearer " + pat
    if pat and "raw.githubusercontent.com" in url:
        # raw 走匿名即可，PAT 只用于 API 限量
        pass
    request = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(request, timeout=45) as response:
        return response.read().decode()


def parse(text: str) -> dict:
    out = {}
    for line in text.splitlines():
        match = re.match(r"^(appVersionName|appVersionCode)=(.+)$", line.strip())
        if match:
            out[match.group(1)] = match.group(2).strip()
    return out


local_props = os.path.join(root, "android", "gradle.properties")
with open(local_props, encoding="utf-8") as handle:
    local_text = handle.read()
local = parse(local_text)
patch_match = re.search(r"^forkPatch=(\d+)$", local_text, re.M)
local_patch = int(patch_match.group(1)) if patch_match else 0
local_id = re.search(r'applicationId\s*=\s*"([^"]+)"', open(
    os.path.join(root, "android", "app", "build.gradle.kts"), encoding="utf-8").read())
local["applicationId"] = local_id.group(1) if local_id else None

upstream_text = fetch(
    f"https://raw.githubusercontent.com/{UPSTREAM}/main/android/gradle.properties")
upstream = parse(upstream_text)

api = json.loads(fetch(f"https://api.github.com/repos/{UPSTREAM}/commits?per_page=1"))
latest = api[0] if isinstance(api, list) and api else {}
latest_sha = (latest.get("sha") or "")[:8]
latest_msg = ((latest.get("commit") or {}).get("message") or "").splitlines()[0][:80]
latest_date = ((latest.get("commit") or {}).get("committer") or {}).get("date", "")

local_code = int(local.get("appVersionCode", 0))
upstream_code = int(upstream.get("appVersionCode", 0))
behind = upstream_code > local_code
same = upstream_code == local_code and local.get("appVersionName") == upstream.get("appVersionName")

result = {
    "upstream": f"{UPSTREAM}",
    "local": {
        "versionName": local.get("appVersionName"),
        "versionCode": local.get("appVersionCode"),
        "applicationId": local.get("applicationId"),
        "forkPatch": local_patch,
    },
    "upstreamVersion": {
        "versionName": upstream.get("appVersionName"),
        "versionCode": upstream.get("appVersionCode"),
    },
    "upstreamHead": {"sha": latest_sha, "message": latest_msg, "date": latest_date},
    "inSync": same,
    "behind": behind,
}

if as_json:
    print(json.dumps(result, ensure_ascii=False, indent=2))
    sys.exit(0)

print(f"本地   {local.get('appVersionName')}({local.get('appVersionCode')}) · fork{local_patch}"
      f" · {local.get('applicationId')}")
print(f"上游   {upstream.get('appVersionName')}({upstream.get('appVersionCode')})")
print(f"上游头 {latest_sha} {latest_date[:19]} {latest_msg}")
print()
if same:
    print("已与上游同步：版本号完全一致，没有新版本需要合入。")
elif behind:
    print("上游有新版本：先 git merge upstream/main，再按 MAINTAINING-FORK.md 核对补丁点。")
else:
    print("本地版本号高于上游（只可能出现在手动改过 gradle.properties 时），请与上游对齐。")
PY
