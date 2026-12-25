#!/usr/bin/env python3
"""A2UI 공식 저장소가 지난번에 맞춘 뒤로 바뀌었는지 확인 (매주 예약 작업이 부름).

  python3 scripts/a2ui_watch.py check    바뀐 점을 출력. 없으면 종료 코드 0, 있으면 10, 확인하지 못했으면 1
  python3 scripts/a2ui_watch.py accept   지금의 공식 상태를 기준으로 저장 (바뀐 점을 앱에 넣은 뒤에만)

기준은 docs/a2ui-baseline.json. 공개된 파일만 읽고, 아무것도 보내지 않음.
"""
import json
import re
import sys
import urllib.request
from pathlib import Path

REPO = "a2ui-project/a2ui"
BASELINE = Path(__file__).resolve().parent.parent / "docs" / "a2ui-baseline.json"
# 이 이름의 열쇠는 설명일 뿐이라 바뀌어도 앱이 할 일이 없음
PROSE = {"description", "title", "$comment", "examples", "instructions", "$id", "$schema"}


def fetch(url):
    request = urllib.request.Request(url, headers={"User-Agent": "a2ui-watch"})
    with urllib.request.urlopen(request, timeout=30) as reply:
        return json.load(reply)


def flatten(node, prefix=""):
    """JSON 을 '경로 = 값' 줄의 집합으로. 순서와 설명 글은 비교하지 않음"""
    if isinstance(node, dict):
        lines = set()
        for key, value in node.items():
            # properties 바로 아래의 title 같은 이름은 설명이 아니라 속성
            if key in PROSE and not prefix.endswith((".properties", ".components", ".functions")):
                continue
            lines |= flatten(value, f"{prefix}.{key}")
        return lines or {f"{prefix} = {{}}"}
    if isinstance(node, list):
        if all(not isinstance(item, (dict, list)) for item in node):
            return {f"{prefix} = {item}" for item in node} or {f"{prefix} = []"}
        return set().union(*(flatten(item, f"{prefix}[]") for item in node))
    return {f"{prefix} = {node}"}


def version_key(name):
    return tuple(int(n) for n in re.findall(r"\d+", name))


def newest(paths, pattern):
    """[pattern] 의 첫 묶음(이름)마다 둘째 묶음(버전)이 가장 높은 파일"""
    best = {}
    for path in paths:
        m = re.fullmatch(pattern, path)
        if m and (m[1] not in best or version_key(m[2]) > version_key(best[m[1]][0])):
            best[m[1]] = (m[2], path)
    return {name: path for name, (_, path) in best.items()}


def current():
    commit = fetch(f"https://api.github.com/repos/{REPO}/commits/main")["sha"]
    tree = fetch(f"https://api.github.com/repos/{REPO}/git/trees/{commit}?recursive=1")
    if tree.get("truncated"):
        raise RuntimeError("파일 목록이 잘려서 비교할 수 없음")
    paths = [item["path"] for item in tree["tree"] if item["type"] == "blob"]
    raw = f"https://raw.githubusercontent.com/{REPO}/{commit}/"
    catalogs = newest(paths, r"catalogs/([^/]+)/(v[^/]+)/catalog\.json")
    versions = sorted({m[1] for p in paths if (m := re.match(r"specification/(v[\d_]+)/json/", p))}, key=version_key)
    latest = f"specification/{versions[-1]}/json/"
    schemas = {path[len(latest):-5]: path for path in paths if path.startswith(latest) and path.endswith(".json")}
    return {
        "commit": commit,
        "versions": {v["version"]: v["status"] for v in fetch(raw + "specification/versions.json")["versions"]},
        "catalogs": {name: {"path": path, "lines": sorted(flatten(fetch(raw + path)))} for name, path in sorted(catalogs.items())},
        "schemas": {name: {"path": path, "lines": sorted(flatten(fetch(raw + path)))} for name, path in sorted(schemas.items())},
    }


def differences(old, new):
    out = []
    for version in sorted(set(old["versions"]) | set(new["versions"])):
        before, after = old["versions"].get(version), new["versions"].get(version)
        if before != after:
            out.append(f"[버전] {version}: {before or '없음'} → {after or '없음'}")
    for group, label in (("catalogs", "목록"), ("schemas", "규격")):
        for name in sorted(set(old[group]) | set(new[group])):
            before, after = old[group].get(name), new[group].get(name)
            if before is None or after is None:
                out.append(f"[{label}] {name}: {'새로 생김 ' + after['path'] if before is None else '없어짐'}")
                continue
            if before["path"] != after["path"]:
                out.append(f"[{label}] {name}: {before['path']} → {after['path']}")
            out += [f"[{label}] {name} + {line}" for line in sorted(set(after["lines"]) - set(before["lines"]))]
            out += [f"[{label}] {name} - {line}" for line in sorted(set(before["lines"]) - set(after["lines"]))]
    return out


def main(mode):
    try:
        now = current()
    except Exception as error:  # 네트워크·사용량 제한 등: '바뀐 것 없음' 으로 잘못 알리지 않게 구별함
        print(f"확인하지 못함: {error}")
        return 1
    if mode == "accept":
        BASELINE.write_text(json.dumps(now, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
        print(f"기준 저장: {now['commit'][:12]}")
        return 0
    old = json.loads(BASELINE.read_text(encoding="utf-8"))
    changes = differences(old, now)
    if not changes:
        print(f"바뀐 것 없음 (공식 {now['commit'][:12]})")
        return 0
    print(f"바뀐 것 {len(changes)}줄: https://github.com/{REPO}/compare/{old['commit'][:12]}...{now['commit'][:12]}")
    print("\n".join(changes))
    return 10


if __name__ == "__main__":
    if len(sys.argv) != 2 or sys.argv[1] not in ("check", "accept"):
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
