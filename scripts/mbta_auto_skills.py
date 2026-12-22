#!/data/data/com.termux/files/usr/bin/python3
"""MbtA 주간 AI 스킬·플러그인 자동 관리기 (Claude Code & Antigravity 공용).

- ~/.claude/skills (및 심볼릭 링크 ~/.gemini/config/skills)에 스킬을 설치하고
  ~/.mbta/auto-skills.json 에 설치 날짜·출처·생성 경로를 기록한다.
- 매주 월요일 09:00 list-hot 으로 최근 7일 인기 저장소 상위 10개(중복 기능은 상위 우선)와
  7일 경과 후 순위에서 빠진 삭제 후보만 추려 출력한다.
"""
import argparse
import datetime
import json
import os
import shutil
import subprocess
import sys
import tempfile

HOME = os.path.expanduser("~")
SKILLS_DIR = os.path.join(HOME, ".claude", "skills")
AGY_SKILLS_LINK = os.path.join(HOME, ".gemini", "config", "skills")
PLUGINS_DIR = os.path.join(HOME, ".mbta", "auto-skill-plugins")
REGISTRY_PATH = os.path.join(HOME, ".mbta", "auto-skills.json")
LOG_MD_PATH = os.path.join(HOME, ".mbta", "auto-skills-log.md")

PROTECTED_SKILLS = {"asd-ste100", "mbta-phone-check", "phone-bridge", "synced", ".trash"}

# 단독 데스크톱/웹 앱이 아니라 Claude·Antigravity에 설치해 쓰는 스킬·플러그인만 남기기 위한 제외 목록
EXCLUDE_STANDALONE = {
    "NousResearch/hermes-agent",
    "stablyai/orca",
    "farion1231/cc-switch",
    "anthropics/claude-code",
    "paperclipai/paperclip",
    "nexu-io/open-design",
    "heygen-com/hyperframes",
    "career-ops-hq/career-ops",
    "Alishahryar1/free-claude-code",
}

# 중복 기능 판정용 카테고리 키워드 (같은 카테고리에서는 스타 순위가 더 높은 저장소만 채택)
CATEGORY_RULES = [
    ("ui-ux", ["ui-ux", "ui/ux", "design intelligence", "taste-skill", "impeccable", "art direction", "design vocabulary"]),
    ("diagram", ["diagram", "archify", "diagram-design", "mermaid"]),
    ("social-research", ["agent-reach", "last30days", "social search", "twitter, reddit, youtube"]),
    ("memory", ["claude-mem", "persistent context"]),
    ("token-compress", ["caveman", "fewer token", "few token", "token compression"]),
    ("code-review-qa", ["gstack", "addyosmani/agent-skills", "production-grade engineering"]),
    ("knowledge-graph", ["graphify", "knowledge graph"]),
    ("reverse-engineering", ["reverse engineer", "morluto/rea"]),
    ("official-skills", ["anthropics/skills"]),
    ("harness-suite", ["affaan-m/ecc", "harness performance"]),
    ("writing-humanize", ["humanizer", "ai-generated writing"]),
]


def load_registry():
    if not os.path.isfile(REGISTRY_PATH):
        return {"installed": {}, "last_ranked": [], "last_checked": ""}
    try:
        with open(REGISTRY_PATH, "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {"installed": {}, "last_ranked": [], "last_checked": ""}


def save_registry(data):
    os.makedirs(os.path.dirname(REGISTRY_PATH), exist_ok=True)
    tmp = REGISTRY_PATH + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    os.replace(tmp, REGISTRY_PATH)
    write_install_log_md(data)


def write_install_log_md(data):
    os.makedirs(os.path.dirname(LOG_MD_PATH), exist_ok=True)
    lines = [
        "# 자동 설치 스킬·플러그인 기록",
        "",
        f"- 마지막 점검일: {data.get('last_checked') or '-'}",
        "",
        "| 저장소 | 설치일 | 스킬 수 | Claude | Antigravity | 연결된 스킬 |",
        "|---|---|---:|---|---|---|",
    ]
    for repo, info in sorted(data.get("installed", {}).items()):
        skills = info.get("skills", [])
        preview = ", ".join(skills[:5]) + (f" 외 {len(skills) - 5}개" if len(skills) > 5 else "")
        lines.append(
            f"| `{repo}` | {info.get('installed_at', '-')} | {len(skills)} | "
            f"{'O' if info.get('claude_applied') else 'X'} | "
            f"{'O' if info.get('agy_applied') else 'X'} | {preview or '(플러그인 전용)'} |"
        )
    lines.append("")
    with open(LOG_MD_PATH, "w", encoding="utf-8") as f:
        f.write("\n".join(lines))


def ensure_agy_symlink():
    os.makedirs(SKILLS_DIR, exist_ok=True)
    os.makedirs(os.path.dirname(AGY_SKILLS_LINK), exist_ok=True)
    if not os.path.exists(AGY_SKILLS_LINK) and not os.path.islink(AGY_SKILLS_LINK):
        os.symlink(SKILLS_DIR, AGY_SKILLS_LINK)


def github_now():
    hdr = subprocess.check_output(["gh", "api", "-i", "rate_limit"], text=True)
    for line in hdr.splitlines():
        if line.lower().startswith("date:"):
            raw = line.split(":", 1)[1].strip()
            return datetime.datetime.strptime(raw, "%a, %d %b %Y %H:%M:%S GMT")
    return datetime.datetime.utcnow()


def classify_category(repo):
    hay = f"{repo['full_name']} {repo['desc']} {' '.join(repo.get('topics', []))}".lower()
    for cat, words in CATEGORY_RULES:
        if any(w in hay for w in words):
            return cat
    return f"other:{repo['full_name'].lower()}"


def fetch_hot_top10():
    now = github_now()
    since_7d = (now - datetime.timedelta(days=7)).strftime("%Y-%m-%d")
    queries = [
        f"topic:claude-code-skills pushed:>={since_7d}",
        f"topic:agent-skills pushed:>={since_7d}",
        f"topic:claude-code-plugin pushed:>={since_7d}",
        f'"SKILL.md" claude pushed:>={since_7d}',
        f"claude-code plugin OR skills pushed:>={since_7d} stars:>200",
        f"antigravity skills OR mcp-server pushed:>={since_7d} stars:>200",
    ]
    seen = {}
    for q in queries:
        try:
            out = subprocess.check_output(
                ["gh", "api", "-X", "GET", "search/repositories", "-f", f"q={q}", "-f", "sort=stars", "-f", "order=desc", "-f", "per_page=15"],
                text=True,
                stderr=subprocess.DEVNULL,
            )
            for r in json.loads(out).get("items", []):
                fn = r["full_name"]
                if fn in EXCLUDE_STANDALONE or fn in seen:
                    continue
                seen[fn] = {
                    "full_name": fn,
                    "stars": r["stargazers_count"],
                    "pushed_at": r["pushed_at"][:10],
                    "created_at": r["created_at"][:10],
                    "desc": (r.get("description") or "").strip()[:140],
                    "topics": r.get("topics") or [],
                    "url": r["html_url"],
                }
        except Exception:
            continue

    ranked = sorted(seen.values(), key=lambda x: x["stars"], reverse=True)
    picked = []
    skipped_dups = []
    used_cats = {}
    for r in ranked:
        cat = classify_category(r)
        r["category"] = cat
        if cat in used_cats:
            skipped_dups.append({"repo": r["full_name"], "stars": r["stars"], "category": cat, "kept": used_cats[cat]})
            continue
        used_cats[cat] = r["full_name"]
        picked.append(r)
        if len(picked) >= 10:
            break
    return now, since_7d, picked, skipped_dups


def cmd_list_hot(args):
    now, since_7d, top10, dups = fetch_hot_top10()
    top_names = {r["full_name"] for r in top10}
    reg = load_registry()
    delete_candidates = []
    kept_in_rank = []
    for repo_name, info in reg.get("installed", {}).items():
        inst_date = info.get("installed_at", "")
        try:
            age_days = (now.date() - datetime.date.fromisoformat(inst_date)).days
        except Exception:
            age_days = 0
        if repo_name in top_names:
            kept_in_rank.append({"repo": repo_name, "installed_at": inst_date, "age_days": age_days})
        elif age_days >= 7:
            delete_candidates.append({"repo": repo_name, "installed_at": inst_date, "age_days": age_days, "paths": info.get("installed_paths", [])})

    reg["last_ranked"] = [r["full_name"] for r in top10]
    reg["last_checked"] = now.date().isoformat()
    save_registry(reg)

    payload = {
        "checked_date": now.date().isoformat(),
        "since_7d": since_7d,
        "top10": top10,
        "dedup_skipped": dups[:10],
        "kept_in_rank": kept_in_rank,
        "delete_candidates": delete_candidates,
    }
    if args.json:
        print(json.dumps(payload, ensure_ascii=False, indent=2))
        return
    print(f"=== 주간 핫한 AI 스킬·플러그인 Top 10 ({since_7d} ~ {now.date().isoformat()}) ===")
    for i, r in enumerate(top10, 1):
        mark = " [설치됨]" if r["full_name"] in reg.get("installed", {}) else ""
        print(f"{i:2d}. {r['full_name']} (★{r['stars']:,}, {r['category']}){mark}")
        print(f"    {r['desc']}")
    if dups:
        print("\n=== 중복 기능 제외 (상위 우선 적용) ===")
        for d in dups[:6]:
            print(f"- {d['repo']} (★{d['stars']:,}) → 상위 {d['kept']} 채택")
    if kept_in_rank:
        print("\n=== 순위 유지 중 (삭제 질문 생략) ===")
        for k in kept_in_rank:
            print(f"- {k['repo']} (설치일 {k['installed_at']}, {k['age_days']}일 경과)")
    if delete_candidates:
        print("\n=== 7일 경과 · 순위 밖 삭제 후보 ===")
        for dc in delete_candidates:
            print(f"- {dc['repo']} (설치일 {dc['installed_at']}, {dc['age_days']}일 경과)")


SKIP_WALK_DIRS = {
    ".git", "node_modules", ".kiro", ".cursor", ".windsurf", ".codex",
    ".opencode", ".trae", ".roo", ".cline", ".qoder", ".factory",
    ".github", "__pycache__", "dist", "build", "tests", "test", "fixtures",
}


def cmd_install(args):
    ensure_agy_symlink()
    reg = load_registry()
    now_date = github_now().date().isoformat()
    os.makedirs(PLUGINS_DIR, exist_ok=True)
    installed_summary = []

    for repo_name in args.repos:
        safe = repo_name.replace("/", "__")
        # 재설치 시 기존에 연결했던 심볼릭 링크 먼저 정리
        prev = reg.get("installed", {}).get(repo_name)
        if prev:
            for p in prev.get("installed_paths", []):
                if os.path.basename(p) in PROTECTED_SKILLS:
                    continue
                if os.path.islink(p) or os.path.isfile(p):
                    os.unlink(p)
        dest_plugin = os.path.join(PLUGINS_DIR, safe)
        if os.path.exists(dest_plugin):
            shutil.rmtree(dest_plugin)
        subprocess.check_call(["git", "clone", "--depth", "1", f"https://github.com/{repo_name}.git", dest_plugin])
        created_paths = [dest_plugin]
        linked_skills = []
        seen_in_repo = set()

        # 같은 저장소 안에 중복 경로가 있으면 skills/ 또는 .claude/skills/ 를 우선
        candidates = []
        for root, dirs, files in os.walk(dest_plugin):
            dirs[:] = [d for d in dirs if d not in SKIP_WALK_DIRS]
            if "SKILL.md" in files:
                rel = os.path.relpath(root, dest_plugin)
                prio = 0 if rel.startswith(".claude/skills") else (1 if rel.startswith("skills") else 2)
                candidates.append((prio, len(rel), root))
        candidates.sort()

        for _, _, root in candidates:
            skill_folder = os.path.basename(root)
            if root == dest_plugin:
                skill_folder = repo_name.split("/")[-1]
            key = skill_folder.lower()
            if key in seen_in_repo:
                continue
            seen_in_repo.add(key)

            skill_name = f"auto-{safe}--{skill_folder}" if skill_folder in PROTECTED_SKILLS else f"auto-{skill_folder}"
            target = os.path.join(SKILLS_DIR, skill_name)
            if os.path.exists(target) or os.path.islink(target):
                skill_name = f"auto-{safe}--{skill_folder}"
                target = os.path.join(SKILLS_DIR, skill_name)
            if os.path.islink(target):
                os.unlink(target)
            elif os.path.exists(target):
                continue
            os.symlink(root, target)
            created_paths.append(target)
            linked_skills.append(skill_name)

        reg.setdefault("installed", {})[repo_name] = {
            "installed_at": now_date,
            "installed_paths": created_paths,
            "skills": linked_skills,
            "claude_applied": True,
            "agy_applied": os.path.islink(AGY_SKILLS_LINK) or os.path.isdir(AGY_SKILLS_LINK),
        }
        installed_summary.append({"repo": repo_name, "installed_at": now_date, "skills": len(linked_skills), "plugin_dir": dest_plugin})

    save_registry(reg)
    print(json.dumps(installed_summary, ensure_ascii=False, indent=2))


def cmd_remove(args):
    reg = load_registry()
    removed = []
    for repo_name in args.repos:
        info = reg.get("installed", {}).pop(repo_name, None)
        if not info:
            continue
        deleted_paths = []
        for p in info.get("installed_paths", []):
            base = os.path.basename(p)
            if base in PROTECTED_SKILLS:
                continue
            if os.path.islink(p) or os.path.isfile(p):
                os.unlink(p)
                deleted_paths.append(p)
            elif os.path.isdir(p):
                shutil.rmtree(p)
                deleted_paths.append(p)
        removed.append({"repo": repo_name, "deleted_paths": deleted_paths})
    save_registry(reg)
    print(json.dumps(removed, ensure_ascii=False, indent=2))


def main():
    p = argparse.ArgumentParser()
    sub = p.add_subparsers(dest="cmd", required=True)
    p_list = sub.add_parser("list-hot")
    p_list.add_argument("--json", action="store_true")
    p_list.set_defaults(func=cmd_list_hot)

    p_inst = sub.add_parser("install")
    p_inst.add_argument("repos", nargs="+")
    p_inst.set_defaults(func=cmd_install)

    p_rem = sub.add_parser("remove")
    p_rem.add_argument("repos", nargs="+")
    p_rem.set_defaults(func=cmd_remove)

    args = p.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
