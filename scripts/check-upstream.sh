#!/usr/bin/env bash
# 检查上游 1812z/HyperIsland 是否有新版本。
#
# 版本号策略：本 fork 的 appVersionName / appVersionCode 与上游「正式发布」的 APK 一致，
# 自己的迭代只递增 android/gradle.properties 的 forkPatch 与 BuildConfig.FORK_PATCH。
# 上游的正式版本以 GitHub Release 的 tag 为准（main 里的 gradle.properties 有时会滞后）。
#
# 用法：
#   ./scripts/check-upstream.sh          # 打印结果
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


def fetch(url: str, accept_json: bool = True) -> str:
    headers = {"User-Agent": "hyperisland-check-upstream"}
    pat = token()
    if pat and "api.github.com" in url:
        headers["Authorization"] = "Bearer " + pat
        headers["Accept"] = "application/vnd.github+json"
    request = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(request, timeout=25) as response:
        return response.read().decode()


def parse_props(text: str) -> dict:
    out = {}
    for line in text.splitlines():
        match = re.match(r"^(appVersionName|appVersionCode)=(.+)$", line.strip())
        if match:
            out[match.group(1)] = match.group(2).strip()
    return out


local_props = os.path.join(root, "android", "gradle.properties")
with open(local_props, encoding="utf-8") as handle:
    local_text = handle.read()
local = parse_props(local_text)
patch_match = re.search(r"^forkPatch=(\d+)$", local_text, re.M)
local_patch = int(patch_match.group(1)) if patch_match else 0
local_id_match = re.search(
    r'applicationId\s*=\s*"([^"]+)"',
    open(os.path.join(root, "android", "app", "build.gradle.kts"), encoding="utf-8").read(),
)
local_id = local_id_match.group(1) if local_id_match else None

# 上游正式发布版本：优先 GitHub Release（tag 即对外版本，如 v3.3.8）
release_tag = None
release_published = ""
release_error = ""
try:
    releases = json.loads(fetch(f"https://api.github.com/repos/{UPSTREAM}/releases/latest"))
    release_tag = releases.get("tag_name")
    release_published = (releases.get("published_at") or "")[:10]
except Exception as error:  # noqa: BLE001 - 网络失败时退回 main 版本
    release_error = str(error)

# 上游 main 的 gradle.properties（可能滞后于正式 release，只作参考）
try:
    upstream_props = parse_props(
        fetch(f"https://raw.githubusercontent.com/{UPSTREAM}/main/android/gradle.properties")
    )
except Exception as error:  # noqa: BLE001
    upstream_props = {}
    release_error = (release_error + "; " + str(error)).strip("; ")

commit_head = ""
commit_date = ""
commit_message = ""
try:
    commits = json.loads(fetch(f"https://api.github.com/repos/{UPSTREAM}/commits?per_page=1"))
    if commits:
        commit_head = (commits[0].get("sha") or "")[:8]
        commit_date = (commits[0].get("commit", {}).get("committer", {}).get("date") or "")[:19]
        commit_message = ((commits[0].get("commit", {}).get("message") or "").splitlines() or [""])[0][:80]
except Exception:  # noqa: BLE001
    pass

release_version = (release_tag or "").lstrip("v")
local_name = local.get("appVersionName", "")
in_sync = bool(release_version) and release_version == local_name

result = {
    "upstreamRepo": UPSTREAM,
    "local": {
        "versionName": local_name,
        "versionCode": local.get("appVersionCode"),
        "applicationId": local_id,
        "forkPatch": local_patch,
    },
    "upstreamRelease": {
        "tag": release_tag,
        "versionName": release_version or None,
        "publishedAt": release_published,
    },
    "upstreamMain": {
        "versionName": upstream_props.get("appVersionName"),
        "versionCode": upstream_props.get("appVersionCode"),
        "head": commit_head,
        "headDate": commit_date,
        "headMessage": commit_message,
    },
    "inSyncWithRelease": in_sync,
    "releaseLookupError": release_error or None,
}

if as_json:
    print(json.dumps(result, ensure_ascii=False, indent=2))
    sys.exit(0)

print(f"本地  {local_name}({local.get('appVersionCode')}) · fork{local_patch} · {local_id}")
print(f"上游  Release {release_tag or '未知'} ({release_published or '?'}) · "
      f"main 源码 {upstream_props.get('appVersionName', '?')}({upstream_props.get('appVersionCode', '?')})")
if commit_head:
    print(f"上游头 {commit_head} {commit_date} {commit_message}")
if release_error and not release_tag:
    print(f"（读取 Release 失败：{release_error}）")
print()
if in_sync:
    print("已与上游 Release 版本号一致，没有新的正式版需要合入。")
elif release_tag:
    print(f"上游有新版本 {release_tag}：先同步上游 main 的代码，再按 MAINTAINING-FORK.md 核对补丁点。")
else:
    print("无法确认上游 Release 版本号；待网络恢复后重试。")
PY
