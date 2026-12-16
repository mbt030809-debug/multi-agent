#!/usr/bin/env python3
"""
MbtA Unified Local Bridge
Listens on 127.0.0.1:8765 and bridges Termux CLI, Claude Code, and Antigravity CLI
with per-session conversation continuity.
Usage: python3 ~/MbtA/scripts/mbta-bridge.py
"""
import atexit
import datetime
import fcntl
import glob
import base64
import http.server
import time
import uuid
import json
import os
import re
import hmac
import secrets
import shlex
import shutil
import sqlite3
import subprocess
import sys
import threading

# 앱이 켜 둔 브릿지가 옛 복사본인지 알아볼 수 있게 /health 에 담음. 기능을 더할 때 올림
BRIDGE_VERSION = 38



def _data_path(name, old_cache_name):
    """.cache 는 캐시 정리에 지워지므로 지워지면 안 되는 파일은 ~/.local/share/mbta 에 둠. 예전 위치에 있으면 처음 한 번 복사만 함(지우지 않음)"""
    path = os.path.expanduser(f"~/.local/share/mbta/{name}")
    old = os.path.expanduser(f"~/.cache/{old_cache_name}")
    if os.path.exists(old) and (not os.path.exists(path) or os.path.getmtime(old) > os.path.getmtime(path)):  # 옛 브릿지가 계속 쓰던 더 새 파일도 반영
        try:
            os.makedirs(os.path.dirname(path), exist_ok=True)
            shutil.copy2(old, path)
        except OSError:
            return old
    return path


SESSION_FILE = _data_path("bridge-sessions.json", "mbta-bridge-sessions.json")
SESSION_LOCK = threading.Lock()
QUOTA_CACHE = {}
QUOTA_LOCK = threading.Lock()


def iso_to_ms(value):
    """ISO8601 문자열(예: 2026-11-28T08:00:00.123+00:00)을 epoch ms로 변환. 실패하면 0"""
    if not value or not isinstance(value, str):
        return 0
    try:
        from datetime import datetime, timezone
        v = value.strip().replace("Z", "+00:00")
        dt = datetime.fromisoformat(v)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return int(dt.timestamp() * 1000)
    except Exception:
        return 0


def duration_to_ms(text):
    """'133h24m19s', 'in 2h 30m', '3d 4h' 같은 남은 시간 문구를 ms로 변환. 못 읽으면 0"""
    if not text:
        return 0
    total = 0
    for num, unit in re.findall(r"(\d+)\s*([dhms])(?![a-z])", str(text).lower()):
        n = int(num)
        total += n * {"d": 86400, "h": 3600, "m": 60, "s": 1}[unit]
    return total * 1000


def fetch_agy_quota():
    try:
        proc = subprocess.run(
            ["agy", "-p", "/usage", "--output-format", "text"],
            capture_output=True, text=True, timeout=25
        )
        out = (proc.stdout or "") + "\n" + (proc.stderr or "")
        g5 = g7 = c5 = c7 = None
        reset5 = reset7 = 0
        now_ms = int(time.time() * 1000)
        for line in out.splitlines():
            parts = [p.strip() for p in line.split("\t")]
            if len(parts) < 3:
                continue
            group = parts[0].lower()
            metric = parts[1].lower()
            m = re.search(r"(\d{1,3})\s*%", parts[2])
            if not m:
                continue
            val = max(0, min(100, int(m.group(1))))
            raw_reset = " ".join(parts[3:]).strip() if len(parts) > 3 else ""
            abs_ms = iso_to_ms(raw_reset)
            if abs_ms > 0:
                reset_ts = abs_ms
            else:
                rest_ms = duration_to_ms(raw_reset)
                reset_ts = (now_ms + rest_ms) if rest_ms else 0
            if "gemini" in group:
                if "five hour" in metric or "5" in metric:
                    g5 = val
                    if reset_ts > 0:
                        reset5 = reset_ts
                elif "weekly" in metric or "week" in metric:
                    g7 = val
                    if reset_ts > 0:
                        reset7 = reset_ts
            elif "claude" in group or "gpt" in group:
                if "five hour" in metric or "5" in metric:
                    c5 = val
                elif "weekly" in metric or "week" in metric:
                    c7 = val
        primary = g5 if g5 is not None else (g7 if g7 is not None else c5)
        if primary is None:
            return {"ok": False, "quotaPercent": None, "quotaLabel": ""}
        lbl_parts = []
        if g5 is not None:
            lbl_parts.append(f"5시간 {g5}%")
        if g7 is not None:
            lbl_parts.append(f"주간 {g7}%")
        if c5 is not None and c7 is not None:
            lbl_parts.append(f"Claude/GPT 5시간 {c5}% · 주간 {c7}%")
        return {"ok": True, "quotaPercent": primary, "quotaLabel": " · ".join(lbl_parts),
                "fiveHourResetsAt": reset5, "weekResetsAt": reset7}
    except Exception as e:
        return {"ok": False, "quotaPercent": None, "quotaLabel": "", "error": str(e)}


def fetch_claude_quota():
    try:
        import urllib.request
        cred_path = os.path.expanduser("~/.claude/.credentials.json")
        if not os.path.exists(cred_path):
            return {"ok": False, "quotaPercent": None, "quotaLabel": ""}
        with open(cred_path, "r", encoding="utf-8") as f:
            creds = json.load(f)
        tok = (creds.get("claudeAiOauth") or {}).get("accessToken") or creds.get("accessToken")
        if not tok:
            return {"ok": False, "quotaPercent": None, "quotaLabel": ""}
        req = urllib.request.Request(
            "https://api.anthropic.com/api/oauth/usage",
            headers={
                "Authorization": f"Bearer {tok}",
                "anthropic-beta": "oauth-2025-04-20",
                "Content-Type": "application/json",
            },
        )
        with urllib.request.urlopen(req, timeout=10) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        fh = data.get("five_hour") or {}
        sd = data.get("seven_day") or {}
        h5 = max(0, min(100, round(100.0 - float(fh["utilization"])))) if isinstance(fh.get("utilization"), (int, float)) else None
        d7 = max(0, min(100, round(100.0 - float(sd["utilization"])))) if isinstance(sd.get("utilization"), (int, float)) else None
        primary = h5 if h5 is not None else d7
        if primary is None:
            return {"ok": False, "quotaPercent": None, "quotaLabel": ""}
        parts = []
        if h5 is not None:
            parts.append(f"5시간 {h5}%")
        if d7 is not None:
            parts.append(f"주간 {d7}%")
        return {"ok": True, "quotaPercent": primary, "quotaLabel": " · ".join(parts),
                "fiveHourResetsAt": iso_to_ms(fh.get("resets_at")), "weekResetsAt": iso_to_ms(sd.get("resets_at"))}
    except Exception as e:
        return {"ok": False, "quotaPercent": None, "quotaLabel": "", "error": str(e)}


QUOTA_BACKOFF = {}


def fetch_real_quota(kind, force=False):
    now = time.time()
    with QUOTA_LOCK:
        cached = QUOTA_CACHE.get(kind)
        backoff_until = QUOTA_BACKOFF.get(kind, 0)
        if not force and cached and (now - cached[0] < 120):
            return cached[1]
        if not force and now < backoff_until:
            return cached[1] if cached else {"ok": False, "quotaPercent": None, "quotaLabel": "", "error": "rate_limited"}
    res = fetch_claude_quota() if kind == "claude" else fetch_agy_quota()
    with QUOTA_LOCK:
        if res.get("ok"):
            QUOTA_CACHE[kind] = (time.time(), res)
            QUOTA_BACKOFF.pop(kind, None)
            return res
        if "429" in str(res.get("error", "")):
            QUOTA_BACKOFF[kind] = time.time() + 300
        cached = QUOTA_CACHE.get(kind)
        if cached:
            return cached[1]
    return res


DOWNLOAD_ROOTS = [os.path.expanduser("~"), "/storage/emulated/0", "/sdcard"]
DOWNLOAD_EXTS = {"apk", "zip", "pdf", "png", "jpg", "jpeg", "gif", "webp", "mp4", "mp3", "csv", "xls", "xlsx", "doc", "docx", "ppt", "pptx", "tar", "gz", "7z", "html", "htm", "txt", "md", "json", "log"}


AGY_BRAIN = os.path.join(".gemini", "antigravity-cli", "brain")


def _is_agy_artifact(rel):
    """agy 가 만든 이미지·산출물 (~/.gemini/antigravity-cli/brain/<대화>/…).
    숨김 폴더 안이지만 agy 의 결과물이라 허용하되, 그 안의 기록·로그는 계속 막음:
    숨김 폴더는 사용자가 올린 파일(.user_uploaded)과 생성 미디어(.system_generated/logs/media)만 허용."""
    parts = rel.split(os.sep)
    base = AGY_BRAIN.split(os.sep)
    if parts[:len(base)] != base or len(parts) < len(base) + 2:
        return False
    inner = parts[len(base) + 1:-1]  # 대화 폴더 아래, 파일 이름 앞
    if not inner:
        return True
    if inner == [".user_uploaded"]:
        return True
    if inner == [".system_generated", "logs", "media"]:
        return True
    return not any(part.startswith(".") for part in inner)


def safe_download_path(raw):
    """앱에서 파일 카드로 내려받을 수 있는 경로만 허용 (홈 폴더/공용 저장소 하위의 실제 파일)"""
    if not raw:
        return ""
    p = os.path.realpath(os.path.expanduser(raw))
    if not os.path.isfile(p):
        return ""
    # 자격증명 등이 새지 않도록: 산출물 확장자만, 숨김 파일/폴더(.claude, .bashrc 등) 차단
    ext = os.path.splitext(p)[1].lower().lstrip(".")
    if ext not in DOWNLOAD_EXTS:
        return ""
    for root in DOWNLOAD_ROOTS:
        rr = os.path.realpath(root)
        if p.startswith(rr + os.sep):
            rel = p[len(rr) + 1:]
            if any(part.startswith(".") for part in rel.split(os.sep)) and not _is_agy_artifact(rel):
                return ""
            return p
    return ""


def load_sessions():
    try:
        with open(SESSION_FILE, "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


def save_sessions(sessions):
    os.makedirs(os.path.dirname(SESSION_FILE), exist_ok=True)
    with open(SESSION_FILE, "w", encoding="utf-8") as f:
        json.dump(sessions, f, ensure_ascii=False, indent=2)


# 가벼운 위키 (앤트로픽 Knowledge Wiki 규칙만 따옴): 주제마다 md 한 장, 사실 한 줄마다 출처·시작일.
# 바뀐 사실은 지우지 않고 취소선·종료일·대체 id 를 붙임. 형식: "- [f3] 내용 | 출처: … | 2026-12-11~"
def _default_wiki_dir(home=None):
    env = os.environ.get("MBTA_WIKI")
    if env:
        return os.path.expanduser(env)
    base = home or os.path.expanduser("~")
    llm_wiki = os.path.join(base, "storage", "shared", "MbtA-Vault", "llm-wiki", "wiki")
    if os.path.isdir(llm_wiki):
        return llm_wiki
    return os.path.join(base, "storage", "shared", "MbtA-Vault", "wiki")


WIKI_DIR = _default_wiki_dir()
WIKI_LOCK = threading.Lock()
# claude 실행마다 따로 뜨는 --wiki-mcp 프로세스끼리도 막는 파일 잠금. 위키 폴더(git 에 올라감) 밖에 둠
WIKI_LOCK_FILE = os.environ.get("MBTA_WIKI_LOCK") or os.path.expanduser("~/.local/share/mbta/wiki.lock")
WIKI_MCP_SERVER = "mbta_wiki"


# 위키 핵심 로직은 scripts/mbta_wiki/ 에 있고 여기서는 얇게 부름. 폴더·잠금·git 동기화는 호출 시점에 이 파일의 전역을 읽음(테스트가 패치함)
if os.path.dirname(os.path.abspath(__file__)) not in sys.path:
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mbta_wiki import store as _wiki_store, search as _wiki_search_mod, ontology as _wiki_ontology, router as _wiki_router, raw as _wiki_raw, scope as _wiki_scope  # noqa: E402
from mbta_wiki.index import DEFAULT_DB as _WIKI_INDEX_DB, WikiIndex as _WikiIndex  # noqa: E402

_DEFAULT_WIKI_DIR = WIKI_DIR


def _wiki_index_path():
    """기본 위키면 ~/.local/share/mbta/wiki-index.db, 다른 폴더(테스트 등)면 그 폴더 안 숨김 파일 (실제 Vault 에 안 씀)"""
    env = os.environ.get("MBTA_WIKI_INDEX")
    if env:
        return os.path.expanduser(env)
    if os.path.realpath(WIKI_DIR) == os.path.realpath(_DEFAULT_WIKI_DIR):
        return _WIKI_INDEX_DB
    return os.path.join(WIKI_DIR, ".wiki-index.db")


def _wiki_bind():
    """store 는 프로세스에 하나라 이 파일 사본이 둘 이상 불려도(테스트) 부른 쪽 전역을 읽게 매번 다시 묶음"""
    _wiki_store.configure(lambda: WIKI_DIR, lambda: WIKI_LOCK_FILE, lambda: WIKI_LOCK, lambda name: wiki_git_sync(name))
    _wiki_search_mod.configure(_wiki_index_path)


def _wiki_call(fn):
    def wrapper(*args, **kwargs):
        _wiki_bind()
        return fn(*args, **kwargs)
    wrapper.__name__ = fn.__name__
    wrapper.__doc__ = fn.__doc__
    return wrapper


_FACT_RE = _wiki_store._FACT_RE
_wiki_clean = _wiki_store._wiki_clean
_wiki_path = _wiki_call(_wiki_store._wiki_path)
_wiki_entries = _wiki_call(_wiki_store._wiki_entries)
_wiki_resolve = _wiki_call(_wiki_store._wiki_resolve)
_wiki_links = _wiki_store._wiki_links
_wiki_names = _wiki_call(_wiki_store._wiki_names)
_wiki_text = _wiki_call(_wiki_store._wiki_text)
wiki_record = _wiki_call(_wiki_store.wiki_record)
wiki_backlinks = _wiki_call(_wiki_store.wiki_backlinks)
wiki_read = _wiki_call(_wiki_store.wiki_read)


def wiki_search_hits(query, limit=15):
    """(끝남, -점수, 페이지, 줄) 목록. 기존 검색이 0건일 때만 FTS5 인덱스로 폴백"""
    _wiki_bind()
    return _wiki_search_mod.hybrid_search(query, limit)


def wiki_edges(page=""):
    """온톨로지 관계(wiki_edges) 조회. page 비우면 전체."""
    _wiki_bind()
    return _WikiIndex(_wiki_index_path()).edges(page)


def wiki_route(query, mode="auto"):
    """질의의 라우팅 경로 반환(WIKI_ONLY | ONTOLOGY_WIKI | WIKI_THEN_RAG)."""
    _wiki_bind()
    return _wiki_router.route(query, mode=mode)


def wiki_search_routed(query, limit=15, mode="auto"):
    """라우터 기반 검색: {'route', 'hits', 'edges', 'raw_hits', 'text'}."""
    _wiki_bind()
    return _wiki_router.routed_search(query, limit=limit, mode=mode)


def wiki_raw_dir():
    """raw/ 원문 폴더 경로(읽기 전용). MBTA_WIKI_RAW 우선, 없으면 WIKI_DIR 형제 raw/."""
    env = os.environ.get("MBTA_WIKI_RAW")
    if env:
        return os.path.expanduser(env)
    return _wiki_raw.default_raw_dir(WIKI_DIR)


def wiki_raw_ingest(rebuild=False):
    """raw/ 원문 읽기 전용 인덱싱 통계 반환."""
    _wiki_bind()
    return _wiki_raw.ingest_raw(_WikiIndex(_wiki_index_path()), wiki_raw_dir(), rebuild=rebuild)


def wiki_raw_search(query, pages=None, limit=8):
    """raw/ Scoped RAG 검색."""
    _wiki_bind()
    return _wiki_scope.scoped_search(query, pages=pages, raw_dir=wiki_raw_dir(), index_path=_wiki_index_path(), limit=limit)



def wiki_pages():
    """페이지 목록: 이름, 현재·끝난 사실 수"""
    pages = []
    for name, path in _wiki_entries():
        try:
            with open(path, encoding="utf-8") as fh:
                facts = [m for m in map(_FACT_RE.match, fh.read().splitlines()) if m]
        except OSError:
            continue
        ended = sum(1 for m in facts if m.group(5))
        pages.append({"name": name, "current": len(facts) - ended, "ended": ended})
    return pages


def wiki_page(page):
    """페이지 한 장을 줄 단위로 (사실 줄은 나눠서), 연결·역링크와 함께. 없으면 None"""
    resolved = _wiki_resolve(page)
    if not resolved:
        return None
    name, path = resolved
    try:
        with open(path, encoding="utf-8") as fh:
            text = fh.read()
    except OSError:
        return None
    lines = []
    for line in text.splitlines():
        m = _FACT_RE.match(line)
        if m:
            by = re.search(r"\| 대체: (f\d+)$", line)
            item = {"id": f"f{m.group(1)}", "text": m.group(2).replace("~~", ""), "source": m.group(3),
                    "start": m.group(4), "end": m.group(5) or "", "by": by.group(1) if by else ""}
            if m.group(6) and m.group(7):
                item["relation"] = f"{m.group(6)} -> {m.group(7)}"
            lines.append(item)
        elif line.strip() and line.strip() != f"# {name}":
            lines.append({"text": line})
    return {"name": name, "lines": lines, "links": _wiki_links(text), "backlinks": wiki_backlinks(name)}


def _wiki_extract_title(text, fallback):
    for line in (text or "").splitlines():
        s = line.strip()
        if s.startswith("# "):
            t = s[2:].strip()
            if t:
                return t
            break
    return fallback


def wiki_graph():
    """위키 문서 간 [[링크]] 연결 관계도 데이터 (노드·엣지·미작성 링크 포함)"""
    entries = _wiki_entries()
    by_full = {}
    by_base = {}
    for name, _ in entries:
        low = name.lower()
        by_full.setdefault(low, name)
        by_base.setdefault(os.path.basename(low), name)

    nodes_by_id = {}
    texts = {}
    for name, path in entries:
        try:
            with open(path, encoding="utf-8") as fh:
                text = fh.read()
        except OSError:
            continue
        texts[name] = text
        group = name.split("/", 1)[0] if "/" in name else "root"
        nodes_by_id[name] = {
            "id": name,
            "name": name,
            "title": _wiki_extract_title(text, os.path.basename(name)),
            "group": group,
            "degree": 0,
            "missing": False,
        }

    missing_canonical = {}
    edges = []
    seen_edges = set()
    neighbors = {}

    for source, text in texts.items():
        for raw_link in _wiki_links(text):
            norm = raw_link.strip().replace("\\", "/")
            if norm.lower().endswith(".md"):
                norm = norm[:-3]
            if not norm or norm.startswith(".") or norm.startswith("/") or ".." in norm.split("/"):
                continue
            ql = norm.lower()
            target = by_full.get(ql) or by_base.get(ql)
            if target is None:
                target = missing_canonical.setdefault(ql, norm)
                if target not in nodes_by_id:
                    nodes_by_id[target] = {
                        "id": target,
                        "name": target,
                        "title": os.path.basename(target),
                        "group": "missing",
                        "degree": 0,
                        "missing": True,
                    }
            if target == source:
                continue
            pair = (source, target)
            if pair not in seen_edges:
                seen_edges.add(pair)
                edges.append({"source": source, "target": target})
            neighbors.setdefault(source, set()).add(target)
            neighbors.setdefault(target, set()).add(source)

    for nid, node in nodes_by_id.items():
        node["degree"] = len(neighbors.get(nid, ()))

    existing = [n for n in nodes_by_id.values() if not n["missing"]]
    missing = sorted((n for n in nodes_by_id.values() if n["missing"]), key=lambda n: n["id"])
    return {"dir": WIKI_DIR, "nodes": existing + missing, "edges": edges}


def _wiki_git(args, cwd, timeout=30):
    return subprocess.run(["git", "-c", "safe.directory=*", "-c", "core.fileMode=false"] + args,
                          cwd=cwd, capture_output=True, text=True, timeout=timeout)


def _wiki_git_retry(args, cwd, tries=10):
    """index.lock 을 다른 git(뒤에서 도는 푸시·사용자 명령)이 잡고 있으면 잠깐 기다렸다 다시 함. 조용히 건너뛰지 않음"""
    for i in range(tries):
        res = _wiki_git(args, cwd)
        if res.returncode == 0 or "index.lock" not in (res.stderr or ""):
            return res
        time.sleep(0.3)
    return res


def wiki_git_sync(page_name):
    """위키 폴더가 그 자체로 git 저장소(최상위)면 커밋하고, origin 이 있으면 뒤에서 푸시.
    git 이 없거나, 저장소가 아니거나, 더 큰 저장소의 하위 폴더면 아무것도 안 함(init 안 함):
    pull --rebase·push 가 저장소 전체에 걸려 사용자의 다른 커밋을 올리거나 브랜치를 rebase 하면 안 되므로.
    실패해도 기록은 남고 다음 기록 때 함께 올라감."""
    if os.environ.get("MBTA_WIKI_GIT", "1") == "0" or not shutil.which("git"):
        return ""
    try:
        top = _wiki_git(["rev-parse", "--show-toplevel"], WIKI_DIR)
        if top.returncode != 0:
            return ""
        root = top.stdout.strip()
        if os.path.realpath(root) != os.path.realpath(WIKI_DIR):
            return ""
        ident = []
        if not _wiki_git(["config", "user.email"], root).stdout.strip():
            ident = ["-c", "user.name=MbtA 위키", "-c", "user.email=mbta-wiki@localhost"]
        _wiki_git_retry(["add", "-A", "--", WIKI_DIR], root)
        done = _wiki_git_retry(ident + ["commit", "-q", "-m", f"위키: {page_name}", "--", WIKI_DIR], root)
        if done.returncode != 0:
            return ""
        if _wiki_git(["remote", "get-url", "origin"], root).returncode != 0:
            return "git 커밋"
        # 푸시는 기다리지 않음 (MCP 서버가 먼저 끝나도 이어지게 따로 띄움). 거절되면 받아서 다시 얹고 한 번 더, 꼬이면 되돌림
        g = shlex.join(["git", "-c", "safe.directory=*", "-c", "core.fileMode=false"] + ident)
        script = (f"{g} push -q origin HEAD || {{ {g} pull -q --rebase --autostash origin HEAD && {g} push -q origin HEAD"
                  f" || {g} rebase --abort; }}")
        subprocess.Popen(["sh", "-c", script], cwd=root, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL, start_new_session=True)
        return "git 커밋·푸시 시작"
    except (OSError, subprocess.SubprocessError):
        return ""




def wiki_search(query, limit=15):
    return "\n".join(f"{page} | {text}" for _, _, page, text in wiki_search_hits(query, limit)) or "일치하는 사실이 없습니다"


WIKI_MCP_TOOLS = [
    {"name": "wiki_search", "description": "사용자 위키에서 사실을 찾는다. 이전 작업·결정·원인을 알아야 할 때만 쓴다. 끝난 사실(취소선)은 뒤에 나온다.",
     "inputSchema": {"type": "object", "properties": {"query": {"type": "string", "description": "검색어 (띄어쓰기로 여러 개)"}}, "required": ["query"]},
     "annotations": {"readOnlyHint": True}},
    {"name": "wiki_read", "description": "위키 페이지 한 장을 읽는다(이 페이지를 가리키는 역링크 포함). page 를 비우면 페이지 목록.",
     "inputSchema": {"type": "object", "properties": {"page": {"type": "string", "description": "페이지(주제) 이름"}}},
     "annotations": {"readOnlyHint": True}},
    {"name": "wiki_record", "description": "확인한 사실 한 줄을 위키 페이지에 남긴다. 프로젝트별 문서는 projects/<이름>, 공통 개념·규칙은 concepts/<이름> 으로 분류한다. 출처(파일·커밋·대화·URL)는 반드시 적는다. 예전 사실이 바뀌었으면 replaces 에 그 id(예: f2)를 주면 지우지 않고 종료일을 붙인다. 다른 페이지와 관계가 있으면 사실 안에 [[페이지]] 로 적는다. 삭제는 못 한다.",
     "inputSchema": {"type": "object", "properties": {
         "page": {"type": "string", "description": "페이지(주제) 이름 (예: projects/MbtA, concepts/workflow-and-rules). 없으면 새로 만든다"},
         "fact": {"type": "string", "description": "사실 한 줄"},
         "source": {"type": "string", "description": "출처"},
         "replaces": {"type": "string", "description": "이 사실로 바뀌는 예전 사실 id (선택)"},
         "relation": {"type": "object", "description": "다른 페이지와의 온톨로지 관계 (선택)",
                      "properties": {
                          "predicate": {"type": "string", "enum": list(_wiki_ontology.PREDICATES)},
                          "target": {"type": "string", "description": "대상 페이지 이름"},
                      },
                      "required": ["predicate", "target"]}},
         "required": ["page", "fact", "source"]}},
]


def wiki_mcp_handle(msg):
    """MCP(JSON-RPC) 요청 하나 처리. 알림이면 None."""
    mid, method, params = msg.get("id"), msg.get("method", ""), msg.get("params") or {}
    if mid is None:
        return None
    if method == "initialize":
        result = {"protocolVersion": params.get("protocolVersion") or "2025-06-18", "capabilities": {"tools": {}},
                  "serverInfo": {"name": WIKI_MCP_SERVER, "version": str(BRIDGE_VERSION)}}
    elif method == "tools/list":
        result = {"tools": WIKI_MCP_TOOLS}
    elif method == "tools/call":
        args, name = params.get("arguments") or {}, params.get("name")
        try:
            if name == "wiki_search":
                text = wiki_search(args.get("query", ""))
            elif name == "wiki_read":
                text = wiki_read(args.get("page", ""))
            elif name == "wiki_record":
                text = wiki_record(args.get("page", ""), args.get("fact", ""), args.get("source", ""),
                                   args.get("replaces", ""), args.get("relation"))
            else:
                raise ValueError(f"모르는 도구: {name}")
            result = {"content": [{"type": "text", "text": text}]}
        except (ValueError, OSError) as e:
            result = {"content": [{"type": "text", "text": str(e)}], "isError": True}
    elif method == "ping":
        result = {}
    else:
        return {"jsonrpc": "2.0", "id": mid, "error": {"code": -32601, "message": f"모르는 메서드: {method}"}}
    return {"jsonrpc": "2.0", "id": mid, "result": result}


def wiki_mcp_main():
    for line in sys.stdin:
        if not line.strip():
            continue
        try:
            resp = wiki_mcp_handle(json.loads(line))
        except Exception as e:
            resp = {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": f"요청을 읽지 못했습니다: {e}"}}
        if resp is not None:
            sys.stdout.write(json.dumps(resp, ensure_ascii=False) + "\n")
            sys.stdout.flush()


def wiki_mcp_args():
    """claude -p 에 붙일 인자: 이 파일을 --wiki-mcp 로 띄우는 MCP 서버 + 권한 질문 없이 쓰게 허용"""
    cfg = json.dumps({"mcpServers": {WIKI_MCP_SERVER: {"command": sys.executable, "args": [os.path.abspath(__file__), "--wiki-mcp"]}}})
    return ["--mcp-config", cfg, "--allowedTools"] + [f"mcp__{WIKI_MCP_SERVER}__{t['name']}" for t in WIKI_MCP_TOOLS]


# 오케 서브(no_ship)는 커밋·푸시·빌드를 못 함: 여럿이 동시에 하면 로그가 꼬이므로 메인만 함
# [결과] 줄의 뜻: 앱의 FolderOrchestrator.VERDICT_MEANING 과 같은 말 (tests/bridge/test_no_ship_rule.py 가 같은지 확인).
# 이 환경에서 확인할 수 없는 것을 막힘으로 쓰면 일이 끝났는데도 흐름도가 '확인 필요'로 남음
VERDICT_MEANING = ("맡은 일을 다 했으면 완료다. 이 환경에서 확인할 수 없는 것(Kotlin 컴파일·CI·폰 확인)은 막힘으로 쓰지 말고 완료로 쓰되 확인하지 못한 것을 본문에 적는다. "
                   "막힘은 사용자의 결정이나 외부 조치 없이는 다음 일을 진행할 수 없을 때만, 실패는 시도했지만 되지 않았을 때만 쓴다.")
NO_SHIP_RULE = ("[오케 서브 규칙] 너는 오케스트레이션의 서브다. git commit·push, gh workflow·release, gradle 빌드, APK 만들기는 하지 마라. "
                "파일 수정까지만 하고, 커밋·빌드가 필요하면 결과 보고에 적어 메인에게 넘겨라. "
                "마지막 줄에 `[결과] 완료|막힘|실패 — 한 줄 요약` 을 쓴다. " + VERDICT_MEANING)
NO_SHIP_TOOLS = ["Bash(git commit:*)", "Bash(git push:*)", "Bash(git tag:*)", "Bash(gh workflow:*)", "Bash(gh release:*)",
                 "Bash(gradle:*)", "Bash(./gradlew:*)", "Bash(gradlew:*)"]


def remember_session_id(session_key, sid):
    if not session_key or not sid:
        return
    with SESSION_LOCK:
        sessions = load_sessions()
        if sessions.get(session_key) != sid:
            sessions[session_key] = sid
            save_sessions(sessions)


def resolve_cli_session(session_key, data):
    """이어 갈 CLI 대화 ID. 앱이 기준이다: new_conversation 이면 저장된 연결을 지우고 새 대화(''),
    앱이 cli_session_id 를 보내면 그 값, 아무것도 안 보냈을 때만 브릿지가 기억한 값.
    (압축·지우기 뒤 앱이 비운 대화를 브릿지 기록으로 다시 이어 붙이던 문제)"""
    if data.get("new_conversation"):
        if session_key:
            with SESSION_LOCK:
                sessions = load_sessions()
                if sessions.pop(session_key, None) is not None:
                    save_sessions(sessions)
        return ""
    sent = str(data.get("cli_session_id") or "").strip()
    if sent and sent == str(data.get("mbta_session_id") or "").strip():
        sent = ""  # 예전 버그로 앱이 mbta 세션 ID 를 CLI 대화 ID 로 저장해 보낸 값
    if sent or not session_key:
        return sent
    with SESSION_LOCK:
        return load_sessions().get(session_key) or ""


def extract_json_payload(stdout_text):
    first = None
    last_result = None
    for line in stdout_text.splitlines():
        s = line.strip()
        if s.startswith("{") and s.endswith("}"):
            try:
                obj = json.loads(s)
            except Exception:
                continue
            if first is None:
                first = obj
            # stream-json 출력은 훅·init 이벤트가 앞에 오고 답은 마지막 type=result 줄에 있음
            if isinstance(obj, dict) and obj.get("type") == "result":
                last_result = obj
    if last_result is not None:
        return last_result
    if first is not None:
        return first
    idx = stdout_text.find("{")
    if idx != -1:
        try:
            return json.loads(stdout_text[idx:])
        except Exception:
            pass
    return None


def normalize_agy_model(raw_model):
    m = (raw_model or "").strip()
    if not m:
        return ""
    mapping = {
        "gemini 4 neon": "gemini-4-neon-medium",
        "gemini 4 neon (low)": "gemini-4-neon-low",
        "gemini 4 neon (medium)": "gemini-4-neon-medium",
        "gemini 4 neon (high)": "gemini-4-neon-high",
        "gemini 4 neon (xhigh)": "gemini-4-neon-xhigh",
        "gemini 4 hydrogen (low)": "gemini-4-hydrogen-low",
        "gemini 4 hydrogen (medium)": "gemini-4-hydrogen-medium",
        "gemini 4 hydrogen (high)": "gemini-4-hydrogen-high",
        "claude sonnet": "claude-sonnet-5-5-medium",
        "claude sonnet 5.5 (medium)": "claude-sonnet-5-5-medium",
        "claude opus": "claude-opus-5-5-medium",
        "claude opus 5.5 (medium)": "claude-opus-5-5-medium",
    }
    return mapping.get(m.lower(), m)


def fmt_mtime(path):
    try:
        from datetime import datetime
        return datetime.fromtimestamp(os.path.getmtime(path)).strftime("%m/%d %H:%M")
    except Exception:
        return ""


def extract_agy_title(brain_dir):
    sid = os.path.basename(brain_dir)
    tpath = os.path.join(brain_dir, ".system_generated", "logs", "transcript.jsonl")
    try:
        with open(tpath, "r", encoding="utf-8", errors="ignore") as f:
            for i, line in enumerate(f):
                if i > 15:
                    break
                obj = json.loads(line)
                if obj.get("type") == "USER_INPUT":
                    c = str(obj.get("content") or "")
                    m = re.search(r"<USER_REQUEST>\s*(.*?)\s*</USER_REQUEST>", c, re.S)
                    txt = (m.group(1) if m else c).strip()
                    txt = re.sub(r"\s+", " ", txt)
                    if txt:
                        return txt[:45]
    except Exception:
        pass
    return f"Antigravity ({sid[:8]})"


def extract_claude_title(jsonl_path):
    proj = os.path.basename(os.path.dirname(jsonl_path)).lstrip("-").replace("-", "/")
    try:
        with open(jsonl_path, "r", encoding="utf-8", errors="ignore") as f:
            for i, line in enumerate(f):
                if i > 20:
                    break
                obj = json.loads(line)
                if obj.get("type") == "user":
                    msg = obj.get("message", {})
                    content = msg.get("content") if isinstance(msg, dict) else ""
                    if isinstance(content, list):
                        content = " ".join(
                            b.get("text", "") for b in content if isinstance(b, dict) and b.get("type") == "text"
                        )
                    txt = re.sub(r"\s+", " ", str(content or "")).strip()
                    if txt:
                        return txt[:45]
    except Exception:
        pass
    return f"Claude · {proj}"


PROGRESS_LOCK = threading.Lock()
PROGRESS_MAP = {}
ACTIVE_PROCS = {}
ACTIVE_STARTED = {}
MODELS_LOCK = threading.Lock()
MODELS_CACHE = {}
JOBS_LOCK = threading.Lock()
JOBS_MAP = {}
# 앱이 전송마다 만드는 request_id → job_id. 같은 request_id 가 다시 오면(응답 유실·재시도) 새로 실행하지 않고 기존 작업을 돌려줌
JOBS_BY_REQ = {}
JOBS_FILE = os.path.expanduser("~/.mbta-bridge-jobs.json")
JOB_KEEP_SEC = 6 * 3600
JOB_KEEP_MAX = 60


def _jobs_prune_locked(now):
    """끝난 작업 중 오래됐거나 너무 많은 것을 지움 (JOBS_LOCK 을 잡은 상태에서 호출)"""
    finished = sorted((j.get("finished_at") or j.get("started_at") or 0, jid)
                      for jid, j in JOBS_MAP.items() if j.get("status") != "running")
    drop = {jid for ts, jid in finished if now - ts > JOB_KEEP_SEC}
    kept = [jid for ts, jid in finished if jid not in drop]
    if len(kept) > JOB_KEEP_MAX:
        drop.update(kept[: len(kept) - JOB_KEEP_MAX])
    for jid in drop:
        job = JOBS_MAP.pop(jid, None)
        if job and JOBS_BY_REQ.get(job.get("request_id")) == jid:
            JOBS_BY_REQ.pop(job.get("request_id"), None)


_JOBS_WRITER_LOCK = threading.Lock()
_JOBS_DIRTY = threading.Event()
_JOBS_WRITER_IDLE = threading.Event()
_JOBS_WRITER_IDLE.set()
_JOBS_PENDING_SNAPSHOT = None
_JOBS_WRITER_THREAD = None


def _write_jobs_snapshot(path, done):
    try:
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(done, f, ensure_ascii=False)
        os.replace(tmp, path)
        os.chmod(path, 0o600)
    except Exception:
        pass


def _jobs_writer_loop():
    global _JOBS_PENDING_SNAPSHOT
    while True:
        _JOBS_DIRTY.wait()
        while True:
            with _JOBS_WRITER_LOCK:
                snap = _JOBS_PENDING_SNAPSHOT
                _JOBS_PENDING_SNAPSHOT = None
                _JOBS_DIRTY.clear()
                if snap is None:
                    _JOBS_WRITER_IDLE.set()
                    break
            _write_jobs_snapshot(snap[0], snap[1])
            with _JOBS_WRITER_LOCK:
                if _JOBS_PENDING_SNAPSHOT is None and not _JOBS_DIRTY.is_set():
                    _JOBS_WRITER_IDLE.set()
                    break


def _ensure_jobs_writer():
    global _JOBS_WRITER_THREAD
    with _JOBS_WRITER_LOCK:
        if _JOBS_WRITER_THREAD is None or not _JOBS_WRITER_THREAD.is_alive():
            t = threading.Thread(target=_jobs_writer_loop, name="mbta-jobs-writer", daemon=True)
            t.start()
            _JOBS_WRITER_THREAD = t


def _flush_jobs_writer(timeout=2.0):
    """대기 중인 잡 디스크 저장을 직렬 flush (프로세스 종료 및 재로딩 시 유실 방지)."""
    global _JOBS_PENDING_SNAPSHOT
    with _JOBS_WRITER_LOCK:
        alive = _JOBS_WRITER_THREAD is not None and _JOBS_WRITER_THREAD.is_alive()
    if alive and _JOBS_WRITER_IDLE.wait(timeout=timeout):
        return
    with _JOBS_WRITER_LOCK:
        snap = _JOBS_PENDING_SNAPSHOT
        _JOBS_PENDING_SNAPSHOT = None
        _JOBS_DIRTY.clear()
    if snap is not None:
        _write_jobs_snapshot(snap[0], snap[1])
    _JOBS_WRITER_IDLE.set()


atexit.register(_flush_jobs_writer)


def _jobs_save_locked():
    """끝난 작업만 디스크에 보존 (브릿지를 다시 시작해도 앱이 답을 받아 갈 수 있게).
    JOBS_LOCK 안에서 호출되며 스냅샷만 떠서 단일 전용 writer 스레드로 비동기 직렬 저장한다."""
    global _JOBS_PENDING_SNAPSHOT
    try:
        done = {jid: dict(j) for jid, j in JOBS_MAP.items() if j.get("status") != "running"}
        target = JOBS_FILE
        with _JOBS_WRITER_LOCK:
            _JOBS_PENDING_SNAPSHOT = (target, done)
            _JOBS_WRITER_IDLE.clear()
            _JOBS_DIRTY.set()
        _ensure_jobs_writer()
    except Exception:
        pass


def _jobs_load():
    _flush_jobs_writer(timeout=2.0)
    try:
        with open(JOBS_FILE, "r", encoding="utf-8") as f:
            saved = json.load(f)
    except Exception:
        return
    with JOBS_LOCK:
        for jid, j in saved.items():
            if isinstance(j, dict) and j.get("status") in ("done", "error"):
                JOBS_MAP[jid] = j
                if j.get("request_id"):
                    JOBS_BY_REQ[j["request_id"]] = jid


DISPATCH_LOG = os.environ.get("MBTA_DISPATCH_LOG") or _data_path("dispatch.log", "mbta-dispatch.log")
_LAST_PROMPT = {}


def log_dispatch(data, code, info):
    """앱이 보낸 작업 요청을 시각·세션·request_id·글 해시로 남김. 같은 세션에 같은 글이 120초 안에 다른 request_id 로 오면
    DUP-SUSPECT 로 표시(앱이 두 번 보낸 것). 같은 request_id 면 duplicate(응답 유실 재시도)라 정상. 진단용이라 실패해도 무시"""
    try:
        import hashlib
        prompt = (data.get("prompt") or "")
        # 앞에 붙는 지침·컨텍스트를 빼고 사용자 요청만 비교
        body = prompt.rsplit("[사용자 요청]", 1)[-1].strip()
        sid = data.get("mbta_session_id") or ""
        rid = (data.get("request_id") or "")[:80]
        h = hashlib.md5(body.encode("utf-8")).hexdigest()[:8]
        now = time.time()
        tag = ""
        prev = _LAST_PROMPT.get(sid)
        if prev and prev[0] == h and prev[1] != rid and now - prev[2] < 120:
            tag = f" DUP-SUSPECT(앞 요청 {prev[1][:12]} 과 {int(now - prev[2])}초 차이)"
        if code == 200 and not info.get("duplicate"):
            _LAST_PROMPT[sid] = (h, rid, now)
        os.makedirs(os.path.dirname(DISPATCH_LOG), exist_ok=True)
        with open(DISPATCH_LOG, "a", encoding="utf-8") as f:
            f.write(f"{time.strftime('%m-%d %H:%M:%S')} {data.get('endpoint') or '/claude'} sess={sid[:12]} req={rid[:12]} code={code}"
                    f"{' duplicate' if info.get('duplicate') else ''} md5={h} {body[:30]!r}{tag}\n")
    except Exception:
        pass


def register_job(request_id, session_id):
    """작업 등록. (HTTP 코드, 본문). 같은 request_id 는 기존 작업을 돌려주고(duplicate), 같은 세션에서 이미 실행 중이면 409(busy)"""
    now = time.time()
    request_id = (request_id or "").strip()[:80]
    session_id = (session_id or "").strip()
    with JOBS_LOCK:
        _jobs_prune_locked(now)
        if request_id:
            jid = JOBS_BY_REQ.get(request_id)
            if jid and jid in JOBS_MAP:
                return 200, {"job_id": jid, "request_id": request_id, "duplicate": True}
        if session_id:
            for jid, job in JOBS_MAP.items():
                if job.get("status") == "running" and job.get("session_id") == session_id:
                    return 409, {"error": "busy", "job_id": jid, "request_id": job.get("request_id", "")}
        job_id = str(uuid.uuid4())
        # request_id 를 안 보내는 예전 앱은 job_id 를 그대로 요청 ID 로 씀
        request_id = request_id or job_id
        JOBS_MAP[job_id] = {"status": "running", "request_id": request_id, "session_id": session_id, "started_at": now}
        JOBS_BY_REQ[request_id] = job_id
        return 200, {"job_id": job_id, "request_id": request_id, "duplicate": False}


def dispatch_note(text):
    """요청 기록(dispatch 로그)에 작업의 끝·취소 같은 사건을 한 줄 남김. 진단용이라 실패해도 무시"""
    try:
        os.makedirs(os.path.dirname(DISPATCH_LOG), exist_ok=True)
        with open(DISPATCH_LOG, "a", encoding="utf-8") as f:
            f.write(f"{time.strftime('%m-%d %H:%M:%S')} {text}\n")
    except Exception:
        pass


def _job_tag(cur):
    return f"sess={(cur.get('session_id') or '')[:12]} req={(cur.get('request_id') or '')[:12]}"


def finish_job(job_id, result):
    """작업 결과 기록. 이미 취소된 작업은 덮어쓰지 않음"""
    with JOBS_LOCK:
        cur = JOBS_MAP.get(job_id)
        if cur is None:
            return
        dur = int(time.time() - (cur.get("started_at") or time.time()))
        if cur.get("cancelled"):
            dispatch_note(f"END {_job_tag(cur)} 취소된 작업이 뒤늦게 끝남 dur={dur}s")
            return
        text = result.get("response") or ""
        dispatch_note(f"END {_job_tag(cur)} status={result.get('status')} dur={dur}s resp_len={len(text)}"
                      f"{' BLANK' if result.get('status') == 'done' and not text.strip() else ''}"
                      f"{' err=' + repr(str(result.get('error'))[:80]) if result.get('error') else ''}")
        if result.get("status") == "done" and not text.strip():
            result = {**result, "response": "✅ 완료"}  # /compact 같은 로컬 명령은 글 없이 끝남 — 앱의 '(응답 없음)' 대신 완료 표시
        JOBS_MAP[job_id] = {**result, "request_id": cur.get("request_id", ""), "session_id": cur.get("session_id", ""),
                            "started_at": cur.get("started_at", 0), "finished_at": time.time()}
        _jobs_save_locked()


def cancel_session_jobs(session_id):
    """세션의 실행 중 작업을 취소로 표시 (취소 직후 새 전송이 busy 로 막히지 않게).
    mbta 세션 ID 없이 온 작업(오케 v2 워커·라우터)은 request_id 로 취소함"""
    if not session_id:
        return
    with JOBS_LOCK:
        for jid, job in JOBS_MAP.items():
            if job.get("status") == "running" and session_id in (job.get("session_id"), job.get("request_id")):
                dispatch_note(f"CANCEL {_job_tag(job)} 실행 {int(time.time() - (job.get('started_at') or time.time()))}초 만에 취소됨")
                JOBS_MAP[jid] = {**job, "status": "error", "error": "작업이 취소되었습니다 (cancelled)",
                                 "cancelled": True, "finished_at": time.time()}


def job_cancelled(request_id):
    """이 요청의 작업이 이미 취소로 표시됐는지 (CLI 를 띄우기 전에 /cancel 이 먼저 온 경우)"""
    if not request_id:
        return False
    with JOBS_LOCK:
        job = JOBS_MAP.get(JOBS_BY_REQ.get(request_id, ""))
        return bool(job and job.get("cancelled"))


def run_key_for(data):
    """실행 상태(진행·취소)의 키: mbta 세션 ID, 없으면 request_id, 그것도 없으면 이번 실행만의 키.
    세션 ID 없이 온 요청도 같은 경로로 돌려야 /cancel·시간 초과·프로세스 그룹 정리가 됨"""
    return (data.get("mbta_session_id") or "").strip() or (data.get("request_id") or "").strip()[:80] or f"run:{uuid.uuid4().hex}"


ASK_LOCK = threading.Lock()
ASK_CAPTURE = {}

BRIDGE_TOKEN_PATH = os.path.expanduser("~/.mbta-bridge-token")
BRIDGE_REQUIRE_TOKEN = os.environ.get("MBTA_BRIDGE_REQUIRE_TOKEN") == "1"
BRIDGE_TOKEN = ""
TOKEN_WARNED = False


def load_or_create_bridge_token():
    """브리지 토큰 파일을 준비한다 (없으면 생성, 권한 600)."""
    global BRIDGE_TOKEN
    try:
        if not os.path.exists(BRIDGE_TOKEN_PATH):
            fd = os.open(BRIDGE_TOKEN_PATH, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                f.write(secrets.token_urlsafe(32) + "\n")
        os.chmod(BRIDGE_TOKEN_PATH, 0o600)
        with open(BRIDGE_TOKEN_PATH, encoding="utf-8") as f:
            BRIDGE_TOKEN = f.read().strip()
    except OSError as e:
        sys.stderr.write(f"[MbtA-Bridge] 토큰 파일 준비 실패: {e}\n")

ASK_SYSTEM_PROMPT = (
    "사용자의 결정이 필요하거나 질문할 때는 반드시 AskUserQuestion 도구로 선택지(2~4개)와 함께 질문하세요. "
    "도구를 쓸 수 없으면 답변 끝에 <<ASK>>{\"question\":\"질문\",\"options\":[\"선택지1\",\"선택지2\"]}<</ASK>> 형식으로만 질문하세요. "
    "질문이 아닌 일반 답변에는 질문창용 선택지를 만들지 마세요."
)


AGY_FALLBACK_MODELS = [
    "Gemini 4 Neon (Medium)",
    "Gemini 4 Neon (High)",
    "Gemini 4 Neon (Low)",
    "Gemini 4 Hydrogen (Low)",
    "Claude Sonnet 5.5 (Medium)",
    "Claude Opus 5.5 (Medium)",
]


def fetch_agy_models_live():
    try:
        _ensure_shared_dbus()
        proc = subprocess.run(["agy", "models"], capture_output=True, text=True, timeout=25)
        out = []
        for line in (proc.stdout or "").splitlines():
            line = line.strip()
            if not line or line.startswith("Fetching") or line.startswith("ERROR:"):
                continue
            parts = re.split(r"\t|\s{2,}", line, maxsplit=1)
            if len(parts) == 2 and parts[1].strip():
                out.append(parts[1].strip())
        if out:
            return out
    except Exception:
        pass
    return None


def fetch_agy_models():
    return fetch_agy_models_live() or list(AGY_FALLBACK_MODELS)


COMMANDS_CACHE = {}


def _tab_lines(args):
    """agy 의 슬래시 명령 출력(탭으로 나뉜 줄)을 [(이름, 설명)] 로"""
    try:
        proc = subprocess.run(["agy", "-p", *args, "--output-format", "text"], capture_output=True, text=True, timeout=25)
    except Exception:
        return []
    rows = []
    for line in (proc.stdout or "").splitlines():
        parts = line.split("\t", 1)
        if len(parts) == 2 and parts[0].strip() and not parts[0].startswith(("ERROR", "Fetching")):
            rows.append((parts[0].strip(), parts[1].strip()))
    return rows


def _front_matter(path):
    """SKILL.md·명령 파일 맨 위의 name·description"""
    meta = {}
    try:
        with open(path, "r", encoding="utf-8", errors="ignore") as f:
            text = f.read(4000)
    except OSError:
        return meta
    m = re.match(r"^---\s*\n(.*?)\n---", text, re.S)
    if m:
        lines = m.group(1).splitlines()
        i = 0
        while i < len(lines):
            line = lines[i]
            i += 1
            if ":" not in line or line.startswith((" ", "\t")):
                continue
            k, v = line.split(":", 1)
            v = v.strip()
            if v in (">", "|", ">-", "|-"):
                # 여러 줄로 쓴 값: 들여쓴 줄을 이어 붙임
                block = []
                while i < len(lines) and (lines[i].startswith((" ", "\t")) or not lines[i].strip()):
                    block.append(lines[i].strip())
                    i += 1
                v = " ".join(b for b in block if b)
            meta[k.strip()] = v.strip("\"'")
    if "description" not in meta:
        body = text[m.end():] if m else text
        first = next((ln.strip().lstrip("# ") for ln in body.splitlines() if ln.strip()), "")
        meta["description"] = first[:160]
    return meta


_AGY_BUILTIN_COMMANDS = [
    ("/compact", "대화 컨텍스트 압축"),
    ("/usage", "모델 쿼터 사용량 확인"),
    ("/plan", "단계별 구현 계획 수립"),
    ("/goal", "장기 목표 자율 수행"),
    ("/schedule", "타이머·반복 스케줄 설정"),
    ("/grill-me", "인터뷰로 설계 결정 정리"),
    ("/teamwork", "멀티 에이전트 협업 실행"),
    ("/learn", "작업 규칙·설정 영구 학습"),
    ("/boost", "심층 분석·검증 모드"),
    ("/model", "모델 변경"),
    ("/effort", "추론 강도 설정"),
    ("/skills", "사용 가능한 스킬 목록"),
    ("/agents", "에이전트 목록"),
    ("/help", "도움말"),
]

_CLAUDE_BUILTIN_COMMANDS = [
    ("/compact", "대화 컨텍스트 압축"),
    ("/clear", "대화 초기화"),
    ("/model", "모델 변경"),
    ("/cost", "토큰·비용 확인"),
    ("/status", "세션 상태 확인"),
    ("/review", "코드 리뷰"),
    ("/help", "도움말"),
]


def _scan_skill_dirs(dirs):
    items = []
    for sdir in dirs:
        if not sdir or not os.path.isdir(sdir):
            continue
        for path in sorted(glob.glob(os.path.join(sdir, "*", "SKILL.md"))):
            meta = _front_matter(path)
            name = (meta.get("name") or os.path.basename(os.path.dirname(path))).strip()
            if name:
                items.append({"command": "/" + name.lstrip("/"), "description": meta.get("description", ""), "type": "skill"})
    return items


_GLOBAL_RULE_FRONTMATTER = "---\ntrigger: always_on\ndescription: 전역 작업 규칙 (CLAUDE.md·GEMINI.md 통합)\n---\n\n"


def _strip_rule_frontmatter(text):
    m = re.match(r"^---\r?\n[\s\S]*?\r?\n---\r?\n*", text or "")
    return text[m.end():] if m else (text or "")


def _default_global_rule_paths():
    return [
        os.path.expanduser("~/.claude/CLAUDE.md"),
        os.path.expanduser("~/.gemini/GEMINI.md"),
    ]


def read_global_rules(paths=None):
    """CLAUDE.md·GEMINI.md 중 가장 최근에 수정된 파일에서 전역 지침을 읽음 (AI 가 파일 수정 시 즉시 반영)."""
    cands = [p for p in (paths or _default_global_rule_paths()) if p and os.path.isfile(p)]
    if not cands:
        return {"ok": True, "rules": "", "updated_at": 0, "source": ""}
    newest = max(cands, key=lambda p: os.path.getmtime(p))
    try:
        with open(newest, "r", encoding="utf-8", errors="ignore") as f:
            raw = f.read()
        body = _strip_rule_frontmatter(raw).strip()
        return {"ok": True, "rules": body, "updated_at": int(os.path.getmtime(newest)), "source": newest}
    except Exception as e:
        return {"ok": False, "rules": "", "error": str(e)}


def write_global_rules(content, paths=None):
    """전역 지침을 CLAUDE.md(본문)와 GEMINI.md(frontmatter+본문) 양쪽에 동시에 동기화 저장."""
    body = _strip_rule_frontmatter(content or "").strip()
    targets = paths or _default_global_rule_paths()
    try:
        for idx, p in enumerate(targets):
            if not p:
                continue
            os.makedirs(os.path.dirname(p), exist_ok=True)
            is_gemini = p.endswith("GEMINI.md") or (len(targets) > 1 and idx == 1)
            text = (_GLOBAL_RULE_FRONTMATTER + body + "\n") if (is_gemini and body) else ((body + "\n") if body else "")
            with open(p, "w", encoding="utf-8") as f:
                f.write(text)
        return {"ok": True, "updated_at": int(time.time()), "chars": len(body)}
    except Exception as e:
        return {"ok": False, "error": str(e)}


def _usage_input_tokens(usage):
    """세션 실제 컨텍스트 크기 계산 (캐시 읽기·생성 토큰 포함)."""
    if not isinstance(usage, dict):
        return 0
    base = int(usage.get("input_tokens") or usage.get("prompt_tokens") or 0)
    cache_read = int(usage.get("cache_read_input_tokens") or usage.get("cached_tokens") or 0)
    cache_create = int(usage.get("cache_creation_input_tokens") or 0)
    return base + cache_read + cache_create


def _default_skill_dirs():
    return (
        os.path.expanduser("~/.claude/skills"),
        os.path.expanduser("~/.gemini/config/skills"),
    )


def _sanitize_skill_name(raw):
    s = (raw or "").strip().lstrip("/")
    if not s or ".." in s or "/" in s or "\\" in s:
        return ""
    s = re.sub(r"[^a-zA-Z0-9가-힣_-]+", "-", s).strip("-")
    return "" if s in ("", ".", "..", ".trash", "synced") else s


def list_global_skills(primary_dir=None, link_dir=None):
    """통합 스킬 목록 조회 (~/.claude/skills 원본 + ~/.gemini/config/skills 링크 중복 제거)."""
    pdir, ldir = primary_dir or _default_skill_dirs()[0], link_dir or _default_skill_dirs()[1]
    seen = {}
    for base in (pdir, ldir):
        if not base or not os.path.isdir(base):
            continue
        for entry in sorted(os.listdir(base)):
            if entry.startswith(".") or entry == "synced" or entry in seen:
                continue
            sdir = os.path.join(base, entry)
            md = os.path.join(sdir, "SKILL.md")
            if not os.path.isfile(md):
                continue
            meta = _front_matter(md)
            try:
                with open(md, "r", encoding="utf-8", errors="ignore") as f:
                    content = f.read()
            except Exception:
                content = ""
            seen[entry] = {
                "name": entry,
                "description": meta.get("description", ""),
                "content": content,
                "synced": os.path.exists(os.path.join(ldir, entry)) if ldir else False,
            }
    return {"ok": True, "skills": [seen[k] for k in sorted(seen.keys())]}


def get_global_skill(name, primary_dir=None, link_dir=None):
    safe = _sanitize_skill_name(name)
    if not safe:
        return {"ok": False, "error": "Invalid skill name"}
    pdir, ldir = primary_dir or _default_skill_dirs()[0], link_dir or _default_skill_dirs()[1]
    for base in (pdir, ldir):
        md = os.path.join(base, safe, "SKILL.md")
        if os.path.isfile(md):
            meta = _front_matter(md)
            with open(md, "r", encoding="utf-8", errors="ignore") as f:
                content = f.read()
            return {"ok": True, "skill": {"name": safe, "description": meta.get("description", ""), "content": content}}
    return {"ok": False, "error": "Skill not found"}


def save_global_skill(name, content, description="", primary_dir=None, link_dir=None):
    """스킬을 ~/.claude/skills/<name>/SKILL.md 에 저장하고 ~/.gemini/config/skills/<name> 심볼릭 링크를 동기화."""
    safe = _sanitize_skill_name(name)
    if not safe:
        return {"ok": False, "error": "스킬 이름이 올바르지 않습니다 (영문·숫자·한글·-·_)"}
    pdir, ldir = primary_dir or _default_skill_dirs()[0], link_dir or _default_skill_dirs()[1]
    body = (content or "").strip()
    if not body.startswith("---"):
        desc = (description or "").replace('"', "'").replace("\n", " ").strip()
        body = f'---\nname: {safe}\ndescription: "{desc}"\n---\n\n{body}'
    try:
        target_dir = os.path.join(pdir, safe)
        os.makedirs(target_dir, exist_ok=True)
        with open(os.path.join(target_dir, "SKILL.md"), "w", encoding="utf-8") as f:
            f.write(body + "\n")
        if ldir:
            os.makedirs(ldir, exist_ok=True)
            link_path = os.path.join(ldir, safe)
            if not os.path.lexists(link_path):
                os.symlink(target_dir, link_path)
        return {"ok": True, "name": safe}
    except Exception as e:
        return {"ok": False, "error": str(e)}


def delete_global_skill(name, primary_dir=None, link_dir=None, trash_dir=None):
    """스킬 삭제 시 영구 삭제 대신 ~/.trash 로 이동하고 심볼릭 링크만 해제."""
    safe = _sanitize_skill_name(name)
    if not safe:
        return {"ok": False, "error": "Invalid skill name"}
    pdir, ldir = primary_dir or _default_skill_dirs()[0], link_dir or _default_skill_dirs()[1]
    tdir = trash_dir or os.path.expanduser("~/.trash")
    ts = time.strftime("%Y%m%d_%H%M%S")
    moved = False
    try:
        os.makedirs(tdir, exist_ok=True)
        if ldir:
            lpath = os.path.join(ldir, safe)
            if os.path.islink(lpath):
                os.unlink(lpath)
                moved = True
            elif os.path.exists(lpath):
                shutil.move(lpath, os.path.join(tdir, f"skill-gemini-{safe}-{ts}"))
                moved = True
        ppath = os.path.join(pdir, safe)
        if os.path.islink(ppath):
            os.unlink(ppath)
            moved = True
        elif os.path.exists(ppath):
            shutil.move(ppath, os.path.join(tdir, f"skill-{safe}-{ts}"))
            moved = True
        if not moved:
            return {"ok": False, "error": "Skill not found"}
        return {"ok": True, "name": safe, "trashed": True}
    except Exception as e:
        return {"ok": False, "error": str(e)}


def fetch_commands(kind, cwd=""):
    """앱의 / 목록에 보여줄 CLI 의 명령과 스킬: [{command, description, type}] (서브프로세스 없이 즉시 스캔)"""
    items = []
    norm_cwd = os.path.expanduser(cwd.strip()) if cwd else ""
    if kind == "agy":
        for cmd, desc in _AGY_BUILTIN_COMMANDS:
            items.append({"command": cmd, "description": desc, "type": "command"})
        skill_dirs = [
            os.path.expanduser("~/.gemini/config/skills"),
            os.path.expanduser("~/.gemini/antigravity-cli/builtin/skills"),
        ]
        if norm_cwd and os.path.isdir(norm_cwd):
            skill_dirs.extend([
                os.path.join(norm_cwd, ".gemini", "skills"),
                os.path.join(norm_cwd, ".claude", "skills"),
            ])
        items.extend(_scan_skill_dirs(skill_dirs))
    else:
        for cmd, desc in _CLAUDE_BUILTIN_COMMANDS:
            items.append({"command": cmd, "description": desc, "type": "command"})
        base = os.path.expanduser("~/.claude")
        skill_dirs = [os.path.join(base, "skills")]
        cmd_dirs = [os.path.join(base, "commands")]
        if norm_cwd and os.path.isdir(norm_cwd):
            skill_dirs.append(os.path.join(norm_cwd, ".claude", "skills"))
            cmd_dirs.append(os.path.join(norm_cwd, ".claude", "commands"))
        items.extend(_scan_skill_dirs(skill_dirs))
        for cdir in cmd_dirs:
            if not os.path.isdir(cdir):
                continue
            for path in sorted(glob.glob(os.path.join(cdir, "**", "*.md"), recursive=True)):
                meta = _front_matter(path)
                name = os.path.splitext(os.path.relpath(path, cdir))[0].replace(os.sep, ":")
                items.append({"command": "/" + name.lstrip("/"), "description": meta.get("description", ""), "type": "command"})
    seen, out = set(), []
    for it in items:
        if it["command"] not in seen:
            seen.add(it["command"])
            out.append(it)
    return out


def fetch_claude_models():
    models = ["sonnet", "opus", "haiku", "claude-sonnet-4-6", "claude-opus-4-6", "claude-haiku-4-5"]
    try:
        cfg_path = os.path.expanduser("~/.claude/settings.json")
        if os.path.exists(cfg_path):
            with open(cfg_path, "r", encoding="utf-8") as f:
                cfg = json.load(f)
            m = (cfg.get("model") or "").strip()
            if m and m not in models:
                models.insert(0, m)
    except Exception:
        pass
    return models


def append_progress(key, line):
    if not key or not line:
        return
    clean = line.strip()
    if not clean or "Initialized Android local timezone" in clean:
        return
    with PROGRESS_LOCK:
        arr = PROGRESS_MAP.setdefault(key, [])
        arr.append(clean[:160])
        if len(arr) > 30:
            del arr[:-30]


def load_agy_messages(sid, limit=40):
    tpath = os.path.expanduser(f"~/.gemini/antigravity-cli/brain/{sid}/.system_generated/logs/transcript.jsonl")
    msgs = []
    try:
        with open(tpath, "r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                if not line.strip():
                    continue
                try:
                    obj = json.loads(line)
                except Exception:
                    continue
                t = obj.get("type")
                if t == "USER_INPUT":
                    c = str(obj.get("content") or "")
                    m = re.search(r"<USER_REQUEST>\s*(.*?)\s*</USER_REQUEST>", c, re.S)
                    txt = (m.group(1) if m else c).strip()
                    if txt:
                        msgs.append({"role": "user", "content": txt})
                elif t == "PLANNER_RESPONSE":
                    txt = str(obj.get("content") or "").strip()
                    if txt:
                        msgs.append({"role": "assistant", "content": txt})
    except Exception:
        pass
    return msgs[-limit:]


def load_claude_messages(sid, limit=40):
    import glob
    matches = glob.glob(os.path.expanduser(f"~/.claude/projects/*/{sid}.jsonl"))
    if not matches:
        return []
    msgs = []
    try:
        with open(matches[0], "r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                if not line.strip():
                    continue
                try:
                    obj = json.loads(line)
                except Exception:
                    continue
                t = obj.get("type")
                if t in ("user", "assistant"):
                    msg = obj.get("message", {})
                    content = msg.get("content") if isinstance(msg, dict) else ""
                    if isinstance(content, list):
                        content = "\n".join(
                            b.get("text", "") for b in content if isinstance(b, dict) and b.get("type") == "text"
                        )
                    txt = str(content or "").strip()
                    if txt and not txt.startswith(("<task-notification>", "<system-reminder>", "<command-name>", "<local-command-stdout>")):
                        msgs.append({"role": t, "content": txt})
    except Exception:
        pass
    return msgs[-limit:]


OPENCODE_DB = os.path.expanduser("~/.local/share/opencode/opencode.db")
# OpenCode 는 시스템 프롬프트 CLI 옵션이 없어 사용자 글 앞에 규칙을 붙인다.
# 앱에서 대화를 다시 읽을 때 이 부분이 내 말풍선에 섞이지 않게 구분자를 둔다.
OPENCODE_PROMPT_MARKER = "\n\n[MBTA_USER_PROMPT]\n"
OPENCODE_ASK_RULE = (
    "사용자의 결정이 필요할 때만 답변 끝에 "
    "<<ASK>>{\"question\":\"질문\",\"options\":[\"선택지1\",\"선택지2\"]}<</ASK>> 형식으로 쓰세요. "
    "일반 답변에는 쓰지 마세요."
)


def _opencode_db_path(db_path=None):
    return db_path or OPENCODE_DB


def parse_opencode_models(stdout_text):
    """`opencode models` 출력(한 줄에 provider/model)을 목록으로 바꾼다."""
    out = []
    for line in (stdout_text or "").splitlines():
        s = line.strip()
        if not s or s.startswith("#") or "/" not in s:
            continue
        out.append(s)
    return out


def fetch_opencode_models():
    try:
        proc = subprocess.run(["opencode", "models"], capture_output=True, text=True, timeout=25)
        return parse_opencode_models(proc.stdout)
    except Exception:
        return []


def _opencode_query(db_path, sql, args=()):
    conn = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=2.0)
    try:
        return conn.execute(sql, args).fetchall()
    finally:
        conn.close()


def opencode_session_directory(sid, db_path=None):
    path = _opencode_db_path(db_path)
    if not sid or not os.path.isfile(path):
        return ""
    try:
        rows = _opencode_query(path, "SELECT directory FROM session_v2 WHERE id=? LIMIT 1", (sid,))
        return str(rows[0][0] or "") if rows else ""
    except Exception:
        return ""


def list_opencode_sessions(limit=25, db_path=None):
    """OpenCode 세션 목록. DB 를 읽고, 실패하면 CLI 목록으로 대체한다."""
    path = _opencode_db_path(db_path)
    items = []
    if os.path.isfile(path):
        try:
            rows = _opencode_query(
                path,
                "SELECT id, title, directory, time_updated FROM session_v2 "
                "WHERE parent_id IS NULL AND COALESCE(time_archived,0)=0 "
                "AND title IS NOT NULL AND title <> '' ORDER BY time_updated DESC LIMIT ?",
                (limit,),
            )
            for sid, title, directory, updated in rows:
                sid = str(sid or "")
                title = clean_session_title(str(title or ""))
                if not sid or not title:
                    continue
                items.append({
                    "id": sid,
                    "title": title,
                    "kind": "opencode",
                    "updatedAt": int(updated or 0),
                    "directory": str(directory or ""),
                })
            return items[:limit]
        except Exception:
            items = []
    try:
        proc = subprocess.run(
            ["opencode", "session", "list", "--format", "json"],
            capture_output=True, text=True, timeout=25
        )
        data = json.loads(proc.stdout or "[]")
        if isinstance(data, list):
            for obj in data[:limit]:
                if not isinstance(obj, dict):
                    continue
                sid = str(obj.get("id") or "")
                title = clean_session_title(str(obj.get("title") or sid))
                if sid and title:
                    items.append({
                        "id": sid,
                        "title": title,
                        "kind": "opencode",
                        "updatedAt": int(obj.get("updated") or 0),
                        "directory": str(obj.get("directory") or ""),
                    })
    except Exception:
        pass
    return items[:limit]


def _opencode_message_text(mtype, data):
    if not isinstance(data, dict):
        return ""
    if mtype == "user":
        text = str(data.get("text") or "")
        idx = text.rfind(OPENCODE_PROMPT_MARKER)
        if idx >= 0:
            text = text[idx + len(OPENCODE_PROMPT_MARKER):]
        return text.strip()
    if mtype == "assistant":
        parts = data.get("content") or []
        if isinstance(parts, list):
            texts = [str(p.get("text") or "") for p in parts if isinstance(p, dict) and p.get("type") == "text"]
            return "\n".join(t for t in texts if t.strip()).strip()
        return str(data.get("text") or "").strip()
    return ""


def load_opencode_messages(sid, limit=40, db_path=None):
    """OpenCode 세션 대화. DB 의 session_message 에 사용자·도우미 글이 들어 있다."""
    path = _opencode_db_path(db_path)
    msgs = []
    if sid and os.path.isfile(path):
        try:
            rows = _opencode_query(
                path,
                "SELECT type, data FROM session_message WHERE session_id=? "
                "AND type IN ('user','assistant') ORDER BY seq",
                (sid,),
            )
            for mtype, raw in rows:
                try:
                    data = json.loads(raw or "{}")
                except Exception:
                    continue
                txt = _opencode_message_text(mtype, data)
                if txt:
                    msgs.append({"role": mtype, "content": txt})
            if msgs:
                return msgs[-limit:]
        except Exception:
            msgs = []
    # DB 스키마가 바뀐 경우 CLI 내보내기로 대체
    try:
        proc = subprocess.run(
            ["opencode", "session", "export", sid],
            capture_output=True, text=True, timeout=25
        )
        data = json.loads(proc.stdout or "{}")
        for item in (data.get("messages") or []):
            if not isinstance(item, dict):
                continue
            mtype = str(item.get("type") or "")
            txt = _opencode_message_text(mtype, item)
            if txt:
                msgs.append({"role": mtype, "content": txt})
    except Exception:
        pass
    return msgs[-limit:]


def parse_opencode_stream(stdout_text):
    """`opencode run --format json` 의 줄 단위 이벤트에서 답변·세션·토큰을 꺼낸다."""
    texts = []
    session_id = ""
    last_input = 0
    output_tokens = 0
    error = ""
    for line in (stdout_text or "").splitlines():
        s = line.strip()
        if not s.startswith("{"):
            continue
        try:
            obj = json.loads(s)
        except Exception:
            continue
        sid = obj.get("sessionID") or obj.get("session_id") or ""
        if sid:
            session_id = str(sid)
        tp = obj.get("type")
        part = obj.get("part") if isinstance(obj.get("part"), dict) else {}
        if tp == "text" and part.get("type") == "text":
            txt = str(part.get("text") or "").strip()
            if txt:
                texts.append(txt)
        elif tp == "step_finish":
            tokens = part.get("tokens") if isinstance(part.get("tokens"), dict) else {}
            last_input = int(tokens.get("input") or 0)
            output_tokens += int(tokens.get("output") or 0)
        elif tp == "error":
            error = str(part.get("error") or part.get("message") or obj.get("error") or "OpenCode 오류")
    return {
        "response": "\n".join(texts).strip(),
        "session_id": session_id,
        "input_tokens": last_input,
        "output_tokens": output_tokens,
        "error": error,
    }


def release_run_state(progress_key, proc):
    """프로세스가 끝났을 때 세션의 실행 상태를 정리. 같은 세션에 더 새 프로세스가 있으면 그쪽 상태(시작 시각·진행 줄)를 지우지 않음.
    소유자가 없으면(/cancel 이 먼저 지움) 정리함"""
    with PROGRESS_LOCK:
        owner = ACTIVE_PROCS.get(progress_key)
        if owner is None or owner is proc:
            if owner is proc:
                ACTIVE_PROCS.pop(progress_key, None)
            ACTIVE_STARTED.pop(progress_key, None)
            PROGRESS_MAP.pop(progress_key, None)


# 한 인자의 길이 한도(리눅스 MAX_ARG_STRLEN 128KB)를 넘지 않도록, 이 크기를 넘는 프롬프트는 인자 대신 표준입력으로 보냄
ARG_PROMPT_LIMIT = 60_000


def prompt_too_big_for_argv(prompt):
    return len(prompt.encode("utf-8")) > ARG_PROMPT_LIMIT


def spill_prompt_to_file(prompt, prefix="agy_prompt", upload_dir=None):
    up_dir = upload_dir or os.path.expanduser("~/mbta-uploads")
    os.makedirs(up_dir, exist_ok=True)
    fname = f"{prefix}_{int(time.time())}_{uuid.uuid4().hex[:8]}.txt"
    fpath = os.path.join(up_dir, fname)
    with open(fpath, "w", encoding="utf-8") as f:
        f.write(prompt)
    return fpath


def build_spilled_prompt(prompt, prefix="agy_prompt", upload_dir=None):
    fpath = spill_prompt_to_file(prompt, prefix=prefix, upload_dir=upload_dir)
    fname = os.path.basename(fpath)
    return (
        f"프롬프트 본문이 길어({len(prompt):,}자) 아래 파일로 저장했습니다. "
        f"먼저 이 파일을 읽어 전체 지시와 맥락을 확인한 뒤 답변해 주세요.\n\n"
        f"[📎 첨부: {fname}]\n경로: {fpath}"
    ), fpath


_DBUS_LOCK = threading.Lock()


def _ensure_shared_dbus():
    """agy 실행마다 dbus-daemon 이 새로 fork 되어 누적(안드로이드 32개 팬텀 프로세스 한도 초과)되는 것을 방지.
    공용 세션 버스 1개만 띄워 DBUS_SESSION_BUS_ADDRESS 를 재사용한다."""
    if os.environ.get("DBUS_SESSION_BUS_ADDRESS"):
        return
    with _DBUS_LOCK:
        if os.environ.get("DBUS_SESSION_BUS_ADDRESS"):
            return
        import shutil
        import socket as _sock
        import tempfile
        dbus_bin = shutil.which("dbus-daemon")
        if not dbus_bin:
            return
        sock_path = os.path.join(tempfile.gettempdir(), "mbta-dbus.sock")
        # 이미 살아 있는 공용 소켓이 있으면 그대로 재사용
        if os.path.exists(sock_path):
            try:
                s = _sock.socket(_sock.AF_UNIX, _sock.SOCK_STREAM)
                s.settimeout(0.3)
                s.connect(sock_path)
                s.close()
                os.environ["DBUS_SESSION_BUS_ADDRESS"] = f"unix:path={sock_path}"
                return
            except Exception:
                try:
                    os.unlink(sock_path)
                except Exception:
                    pass
        try:
            res = subprocess.run(
                [dbus_bin, "--session", f"--address=unix:path={sock_path}", "--fork"],
                capture_output=True,
                text=True,
                timeout=3,
            )
            if res.returncode == 0 and os.path.exists(sock_path):
                os.environ["DBUS_SESSION_BUS_ADDRESS"] = f"unix:path={sock_path}"
        except Exception:
            pass


def _kill_proc_group(proc):
    """CLI 프로세스 종료/취소 시 MCP 서버·서브셸 등 자식 프로세스 그룹까지 함께 정리."""
    import signal as _sig
    try:
        os.killpg(proc.pid, _sig.SIGTERM)
    except Exception:
        pass
    try:
        if proc.poll() is None:
            proc.wait(timeout=0.4)
    except Exception:
        try:
            os.killpg(proc.pid, _sig.SIGKILL)
        except Exception:
            try:
                proc.kill()
            except Exception:
                pass
        try:
            proc.wait(timeout=0.5)
        except Exception:
            pass


# CLI 한 번의 실행 시간 한도. 앱 AiApiClient.BRIDGE_MAX_WAIT_MS(90분)와 같은 값
# (예전 30분이면 앱은 90분까지 기다리는데 브릿지가 먼저 끊어 날것의 stream-json 이 오류로 보였음)
CLI_TIMEOUT_SEC = 90 * 60
CANCELLED_MSG = "작업이 취소되었습니다 (cancelled)"


def cli_result_error(obj):
    """stream-json 의 type=result 줄이 CLI 오류(is_error, 또는 result 없는 error_* subtype)면 보일 오류 글, 아니면 ''"""
    if not isinstance(obj, dict):
        return ""
    sub = str(obj.get("subtype") or "")
    if not obj.get("is_error") and not (sub.startswith("error") and not obj.get("result")):
        return ""
    errs = obj.get("errors")
    detail = obj.get("result") or ("; ".join(map(str, errs)) if isinstance(errs, list) and errs else "") or sub or "알 수 없는 오류"
    return f"CLI 오류: {detail}"


def _limit_text(sec):
    return f"{sec // 60}분" if sec >= 60 else f"{sec}초"


_REAPER_LOCK = threading.Lock()
_REAPER_EVENTS = {}
SESSION_DRAIN_TIMEOUT_SEC = 0.2


def _drain_session_reaper(drain_key, timeout=SESSION_DRAIN_TIMEOUT_SEC):
    """동일 세션 재진입 시 직전 CLI 의 비동기 정리가 세션 jsonl 을 flush 할 시간을 최대 200ms 보장."""
    if not drain_key:
        return
    with _REAPER_LOCK:
        ev = _REAPER_EVENTS.get(drain_key)
    if ev is not None and not ev.is_set():
        ev.wait(timeout=timeout)


def _reap_proc_async(proc, stderr_thread, drain_key=""):
    """final_result 수신 뒤 프로세스 그룹 정리와 stderr 스레드 join 을 독립 reaper 스레드로 비동기화."""
    done_ev = threading.Event()
    if drain_key:
        with _REAPER_LOCK:
            _REAPER_EVENTS[drain_key] = done_ev

    def _reaper():
        try:
            try:
                if proc.poll() is None:
                    proc.wait(timeout=0.5)
            except Exception:
                pass
            _kill_proc_group(proc)
            for stream in (proc.stdout, proc.stderr):
                if stream is not None:
                    try:
                        stream.close()
                    except Exception:
                        pass
            if stderr_thread is not None:
                try:
                    stderr_thread.join(timeout=1.0)
                except Exception:
                    pass
        finally:
            done_ev.set()
            if drain_key:
                with _REAPER_LOCK:
                    if _REAPER_EVENTS.get(drain_key) is done_ev:
                        _REAPER_EVENTS.pop(drain_key, None)

    threading.Thread(target=_reaper, name="mbta-proc-reaper", daemon=True).start()


def run_cli(cmd, cwd=None, timeout=CLI_TIMEOUT_SEC, progress_key="", stream_mode=False, session_key="", stdin_text=None, request_id=""):
    _ensure_shared_dbus()
    expanded = os.path.expanduser(cwd.strip()) if isinstance(cwd, str) and cwd.strip() else ""
    work_dir = expanded if (expanded and os.path.isdir(expanded)) else None
    # OpenCode 는 현재 폴더를 PWD 로 판단한다. cwd 만 바꾸면 브릿지 시작 폴더(집)로 프로젝트가 잡힌다.
    env = os.environ.copy()
    if work_dir:
        env["PWD"] = work_dir
    # 키 없는 호출도 같은 경로(취소·시간 초과·프로세스 그룹 정리)로 돌림
    progress_key = progress_key or f"run:{uuid.uuid4().hex}"
    drain_key = session_key or progress_key
    if job_cancelled(request_id):  # CLI 를 띄우기 전에 /cancel 이 먼저 옴
        return subprocess.CompletedProcess(cmd, -15, "", CANCELLED_MSG)
    _drain_session_reaper(drain_key)
    # 실행 상태는 Popen 이 성공한 뒤에만 남김 (실패하면 남은 상태 때문에 앱이 계속 실행 중으로 봄)
    proc = subprocess.Popen(
        cmd,
        cwd=work_dir,
        env=env,
        stdin=subprocess.PIPE if stdin_text is not None else None,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        start_new_session=True,
    )
    with PROGRESS_LOCK:
        # Popen 사이에 /cancel 이 왔으면(잡혀 있던 프로세스가 없어 표시만 됨) 바로 끝냄.
        # 등록 뒤에 온 /cancel 은 ACTIVE_PROCS 에서 이 프로세스를 찾아 죽임
        cancelled = job_cancelled(request_id)
        if not cancelled:
            PROGRESS_MAP[progress_key] = [f"▶ {' '.join(cmd[:2])} 실행 중..."]
            ACTIVE_STARTED[progress_key] = time.time()
            ACTIVE_PROCS[progress_key] = proc
    if cancelled:
        _kill_proc_group(proc)
        return subprocess.CompletedProcess(cmd, -15, "", CANCELLED_MSG)
    if stdin_text is not None:
        def _feed_stdin():
            try:
                proc.stdin.write(stdin_text)
                proc.stdin.close()
            except Exception:
                pass
        threading.Thread(target=_feed_stdin, daemon=True).start()
    stderr_lines = []
    stdout_lines = []
    final_result = None
    result_error = ""
    timed_out = threading.Event()
    delta_buf = ""

    def _read_err():
        try:
            for line in proc.stderr:
                stderr_lines.append(line)
                append_progress(progress_key, line)
        except Exception:
            pass

    t = threading.Thread(target=_read_err, daemon=True)
    t.start()

    def _kill_on_timeout():
        # 스트림 루프는 readline 에서 블록되므로 전체 타임아웃은 워치독으로 강제한다.
        timed_out.set()
        _kill_proc_group(proc)

    watchdog = threading.Timer(timeout, _kill_on_timeout)
    watchdog.daemon = True
    watchdog.start()
    async_reap = False
    try:
        if stream_mode and proc.stdout:
            for line in proc.stdout:
                stdout_lines.append(line)
                s = line.strip()
                if not s:
                    continue
                try:
                    obj = json.loads(s)
                except Exception:
                    continue
                if not isinstance(obj, dict):  # 숫자·배열 같은 줄에 .get 을 부르면 응답 없이 연결이 끊김
                    continue
                ev = obj.get("event")
                tp = obj.get("type")
                # OpenCode: 모든 이벤트에 sessionID 가 붙고, 글은 type=text part 로 온다
                oc_sid = obj.get("sessionID")
                if oc_sid:
                    remember_session_id(session_key, oc_sid)
                if tp == "text":
                    oc_part = obj.get("part") if isinstance(obj.get("part"), dict) else {}
                    if oc_part.get("type") == "text":
                        oc_text = str(oc_part.get("text") or "").strip()
                        if oc_text:
                            append_progress(progress_key, f"💬 {oc_text[:100].replace(chr(10), ' ')}")
                elif tp == "tool_use":
                    oc_part = obj.get("part") if isinstance(obj.get("part"), dict) else {}
                    append_progress(progress_key, f"🔧 {oc_part.get('tool') or '도구'} 실행")
                if ev == "init":
                    init_obj = obj.get("init") if isinstance(obj.get("init"), dict) else {}
                    init_sid = (
                        obj.get("conversation_id")
                        or obj.get("session_id")
                        or init_obj.get("conversation_id")
                        or init_obj.get("session_id")
                        or ""
                    )
                    remember_session_id(session_key, init_sid)
                    append_progress(progress_key, "🔗 Antigravity 세션 연결됨")
                elif ev == "step_update":
                    su = obj.get("step_update") or {}
                    st = su.get("step_type", "")
                    state = su.get("state", "")
                    delta = su.get("text_delta", "")
                    if delta:
                        delta_buf = (delta_buf + delta)[-300:]
                        with PROGRESS_LOCK:
                            arr = PROGRESS_MAP.setdefault(progress_key, [])
                            arr[:] = [x for x in arr if not x.startswith("⚙️ ")]
                            msg = f"💬 {delta_buf.replace(chr(10), ' ')}"
                            if arr and arr[-1].startswith("💬 "):
                                arr[-1] = msg
                            else:
                                arr.append(msg)
                    elif st and st != "user_input":
                        if state in ("done", "completed", "finished", "idle", ""):
                            continue
                        detail = su.get("tool_name") or su.get("name") or su.get("summary") or su.get("title") or ""
                        if detail:
                            with PROGRESS_LOCK:
                                arr = PROGRESS_MAP.setdefault(progress_key, [])
                                item = f"🔧 {detail}"
                                if not arr or arr[-1] != item:
                                    arr.append(item)
                        else:
                            with PROGRESS_LOCK:
                                arr = PROGRESS_MAP.setdefault(progress_key, [])
                                if not any(x.startswith("💬 ") for x in arr):
                                    label = "⚙️ 도구 작업 중..." if st == "tool" else f"⚙️ {st} 진행 중..."
                                    if arr and arr[-1].startswith("⚙️ "):
                                        arr[-1] = label
                                    else:
                                        arr.append(label)
                elif ev == "result":
                    final_result = obj.get("result")
                    result_error = cli_result_error(obj)
                    res_obj = final_result if isinstance(final_result, dict) else {}
                    res_sid = (
                        obj.get("conversation_id")
                        or obj.get("session_id")
                        or res_obj.get("conversation_id")
                        or res_obj.get("session_id")
                        or ""
                    )
                    remember_session_id(session_key, res_sid)
                    break
                elif tp == "system" and obj.get("subtype") == "init":
                    remember_session_id(session_key, obj.get("session_id") or "")
                    append_progress(progress_key, "🔗 Claude 세션 연결됨")
                elif tp == "assistant":
                    msg = obj.get("message") or {}
                    for blk in (msg.get("content") or []):
                        if isinstance(blk, dict):
                            if blk.get("type") == "tool_use":
                                if blk.get("name") == "AskUserQuestion" and isinstance(blk.get("input"), dict):
                                    # 질문 도구를 여러 번 부르면 마지막 것만 남지 않게 질문을 모아 한 창에서 차례로 묻게 함
                                    with ASK_LOCK:
                                        prev = ASK_CAPTURE.get(progress_key)
                                        cur = blk["input"]
                                        if isinstance(prev, dict) and isinstance(prev.get("questions"), list) and isinstance(cur.get("questions"), list):
                                            seen = {str(q.get("question")) for q in prev["questions"] if isinstance(q, dict)}
                                            cur = {**prev, "questions": prev["questions"] + [q for q in cur["questions"] if not (isinstance(q, dict) and str(q.get("question")) in seen)]}
                                        ASK_CAPTURE[progress_key] = cur
                                append_progress(progress_key, f"🔧 도구 실행: {blk.get('name', '')}")
                            elif blk.get("type") == "text" and blk.get("text"):
                                append_progress(progress_key, f"💬 {blk['text'][:100].replace(chr(10), ' ')}")
                elif tp == "result":
                    final_result = obj
                    result_error = cli_result_error(obj)
                    remember_session_id(session_key, obj.get("session_id") or "")
                    break
            if final_result is not None:
                # is_error 인 result 는 정상 답이 아니라 오류로 돌려줌 (예전엔 rc=0 으로 오류 글이 답처럼 보였음)
                rc = 1 if result_error else 0
                async_reap = True
            else:
                proc.wait(timeout=timeout)
                rc = proc.returncode
            out = json.dumps(final_result, ensure_ascii=False) if final_result is not None else "".join(stdout_lines)
        else:
            out, _ = proc.communicate(timeout=timeout)
            rc = proc.returncode
    except subprocess.TimeoutExpired:
        timed_out.set()
        _kill_proc_group(proc)  # MCP 서버 같은 손자 프로세스까지
        try:
            out, _ = proc.communicate(timeout=5)
        except Exception:
            out = "".join(stdout_lines)
        rc = proc.returncode
    finally:
        watchdog.cancel()
        release_run_state(progress_key, proc)
        if async_reap:
            _reap_proc_async(proc, t, drain_key)
        else:
            _kill_proc_group(proc)
            t.join(timeout=1)
    err = "".join(list(stderr_lines))
    if timed_out.is_set():
        rc = 124
        err = f"⏱️ 시간 초과: CLI 실행이 {_limit_text(timeout)} 한도를 넘어 중단했습니다." + (f"\n{err.strip()[-500:]}" if err.strip() else "")
    elif result_error:
        err = result_error
    return subprocess.CompletedProcess(cmd, rc, out or "", err)


TRIVIAL_GREETINGS = {"ㅎㅇ", "ㅎㅇㅎㅇ", "ㅎㅎ", "ㅎㅎㅇ", "ㅇㅇ", "ㅇㅇㅇ", "ㅇㅇㅇ?", "안녕", "안녕하세요", "hi", "hello", "hey", "test", "테스트"}


def clean_session_title(text, max_len=80):
    if not text:
        return ""
    s = re.sub(r"\s+", " ", str(text)).strip()
    if len(s) > max_len:
        s = s[: max_len - 1].rstrip() + "…"
    return s


def is_trivial_greeting(text):
    s = re.sub(r"[\s!?.,~]+", "", (text or "").lower())
    return s in TRIVIAL_GREETINGS or len(s) <= 2


def extract_claude_session_title(jsonl_path):
    custom_title = ""
    summary = ""
    first_user = ""
    better_user = ""
    try:
        with open(jsonl_path, "r", encoding="utf-8", errors="ignore") as fp:
            for line in fp:
                if not line.strip():
                    continue
                try:
                    obj = json.loads(line)
                except Exception:
                    continue
                t = obj.get("type")
                if t == "custom-title" and obj.get("customTitle"):
                    custom_title = str(obj["customTitle"]).strip()
                elif t == "summary" and obj.get("summary"):
                    summary = str(obj["summary"]).strip()
                elif t == "user":
                    msg = obj.get("message", {})
                    content = msg.get("content", "")
                    if isinstance(content, list):
                        content = " ".join(
                            c.get("text", "")
                            for c in content
                            if isinstance(c, dict) and c.get("type") == "text"
                        )
                    s = str(content).strip()
                    if (
                        s
                        and not s.startswith("<local-command")
                        and not s.startswith("<command-name")
                        and not s.startswith("<system")
                    ):
                        if not first_user:
                            first_user = s
                        elif not better_user and is_trivial_greeting(first_user) and not is_trivial_greeting(s):
                            better_user = s
    except Exception:
        pass
    chosen = custom_title or summary or better_user or first_user
    return clean_session_title(chosen)


def parse_iso_to_ms(ts_str):
    if not ts_str or ts_str.startswith("0001-"):
        return 0
    try:
        s = str(ts_str).strip().replace(" ", "T")
        # Truncate fractional seconds to 6 digits for Python <3.11 compatibility
        s = re.sub(r"(\.\d{6})\d+", r"\1", s)
        if s.endswith("Z"):
            s = s[:-1] + "+00:00"
        dt = datetime.datetime.fromisoformat(s)
        return int(dt.timestamp() * 1000)
    except Exception:
        return 0


def extract_agy_transcript_title(brain_dir):
    tr_path = os.path.join(brain_dir, ".system_generated", "logs", "transcript.jsonl")
    if not os.path.isfile(tr_path):
        return ""
    first_req = ""
    better_req = ""
    try:
        with open(tr_path, "r", encoding="utf-8", errors="ignore") as fp:
            for i, line in enumerate(fp):
                if i > 60:
                    break
                if '"USER_INPUT"' not in line:
                    continue
                try:
                    obj = json.loads(line)
                except Exception:
                    continue
                if obj.get("type") != "USER_INPUT":
                    continue
                content = str(obj.get("content", ""))
                m = re.search(r"<USER_REQUEST>\s*(.*?)\s*</USER_REQUEST>", content, re.S)
                req = (m.group(1) if m else content).strip()
                if not req:
                    continue
                if not first_req:
                    first_req = req
                elif not better_req and is_trivial_greeting(first_req) and not is_trivial_greeting(req):
                    better_req = req
                    break
    except Exception:
        pass
    return clean_session_title(better_req or first_req)


def list_agy_sessions(limit=25):
    summaries = {}
    db_path = os.path.expanduser("~/.gemini/antigravity-cli/conversation_summaries.db")
    if os.path.isfile(db_path):
        try:
            conn = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=2.0)
            cur = conn.cursor()
            cur.execute(
                "SELECT conversation_id, title, preview, step_count, last_modified_time FROM conversation_summaries"
            )
            for cid, title, preview, step_count, lmt in cur.fetchall():
                summaries[cid] = {
                    "title": (title or "").strip(),
                    "preview": (preview or "").strip(),
                    "step_count": step_count or 0,
                    "updated_at": parse_iso_to_ms(lmt),
                }
            conn.close()
        except Exception:
            pass

    brain_root = os.path.expanduser("~/.gemini/antigravity-cli/brain")
    brain_dirs = {}
    if os.path.isdir(brain_root):
        for d in glob.glob(os.path.join(brain_root, "*")):
            base = os.path.basename(d)
            if os.path.isdir(d) and base != "tempmediaStorage":
                brain_dirs[base] = d

    all_ids = set(brain_dirs.keys()) | set(summaries.keys())
    items = []
    for sid in all_ids:
        info = summaries.get(sid, {})
        bdir = brain_dirs.get(sid)
        title = clean_session_title(info.get("title") or "")
        if not title:
            title = clean_session_title(info.get("preview") or "")
        if not title and bdir:
            title = extract_agy_transcript_title(bdir)
        if not title:
            continue

        updated_at = info.get("updated_at", 0)
        if bdir:
            tr_path = os.path.join(bdir, ".system_generated", "logs", "transcript.jsonl")
            try:
                file_ms = int(os.path.getmtime(tr_path if os.path.isfile(tr_path) else bdir) * 1000)
                if file_ms > updated_at:
                    updated_at = file_ms
            except Exception:
                pass

        items.append({"id": sid, "title": title, "kind": "agy", "updatedAt": updated_at})

    items.sort(key=lambda x: x.get("updatedAt", 0), reverse=True)
    return items[:limit]


_DIFF_NAMES_IGNORED_EXACT = frozenset({
    ".mbta",
    "mbta-wiki-egui/Cargo.lock",
    ".DS_Store",
})
_DIFF_NAMES_IGNORED_PREFIXES = (
    ".mbta/",
    "mbta-wiki-egui/target/",
    "mbta-wiki-rs/target/",
    "target/",
    ".gradle/",
    ".kotlin/",
    ".idea/",
    ".cxx/",
    ".pytest_cache/",
    "__pycache__/",
    "node_modules/",
)
_DIFF_NAMES_IGNORED_SEGMENTS = (
    "/.mbta/",
    "/__pycache__/",
    "/.pytest_cache/",
)


def _is_ignored_diff_path(raw_path):
    """로컬 시스템·빌드 산출물 미추적 경로 여부 (오케 v2 scope 이탈 오탐 방지)."""
    p = str(raw_path or "").strip().replace("\\", "/").lstrip("/")
    while p.startswith("./"):
        p = p[2:]
    if not p:
        return True
    if p in _DIFF_NAMES_IGNORED_EXACT:
        return True
    if any(p.startswith(pref) for pref in _DIFF_NAMES_IGNORED_PREFIXES):
        return True
    if any(seg in p for seg in _DIFF_NAMES_IGNORED_SEGMENTS):
        return True
    if p.endswith(".pyc") or p.endswith("/.DS_Store"):
        return True
    return False


def _dispatch_cli_endpoint(endpoint, data):
    """/claude, /agy, /opencode 실행 공통 내부 함수. (status_code, response_dict) 반환."""
    prompt = data.get("prompt", "")
    if not prompt:
        return 400, {"error": "Missing prompt"}

    mbta_session_id = data.get("mbta_session_id", "")
    # 진행·취소 키. 세션 ID 없이 온 요청(오케 v2 워커·라우터)은 request_id 로 취소할 수 있음
    run_key = run_key_for(data)
    request_id = (data.get("request_id") or "").strip()[:80]
    no_ship = bool(data.get("no_ship"))
    no_ship_text_rule = True if data.get("no_ship_text_rule") is None else bool(data.get("no_ship_text_rule"))
    disable_ask_and_wiki = bool(data.get("disable_ask_and_wiki"))

    if endpoint == "/claude":
        key = f"claude:{mbta_session_id}" if mbta_session_id else ""
        cwd = (data.get("cwd") or "").strip()
        permission_mode = (data.get("permission_mode") or "").strip()
        extra_sys = (data.get("system_prompt") or "").strip()
        sys_parts = []
        if not disable_ask_and_wiki:
            sys_parts.append(ASK_SYSTEM_PROMPT)
        if extra_sys:
            sys_parts.append(extra_sys)
        if no_ship and no_ship_text_rule:
            sys_parts.append(NO_SHIP_RULE)
        sys_prompt = "\n\n".join(sys_parts)
        # 아주 큰 프롬프트는 인자로 넘기면 OS 한도를 넘어 실행조차 안 되므로 표준입력으로 보냄
        via_stdin = prompt_too_big_for_argv(prompt)
        cmd = ["claude", "-p"] + ([] if via_stdin else [prompt]) + ["--output-format", "stream-json", "--verbose"]
        if sys_prompt:
            cmd.extend(["--append-system-prompt", sys_prompt])
        if data.get("model"):
            cmd.extend(["--model", data["model"]])
        effort = (data.get("effort") or "").strip().lower()
        if effort in ("low", "medium", "high", "max"):
            cmd.extend(["--effort", effort])
        if not disable_ask_and_wiki:
            cmd.extend(wiki_mcp_args())  # 위키 도구는 일반 대화에서 항상 붙임 (필요할 때만 AI 가 부름)
        if no_ship:
            # 권한 건너뛰기 상태에서도 거부 규칙은 적용됨 (no_ship_text_rule=False 여도 도구 차단은 유지)
            cmd.extend(["--disallowedTools"] + NO_SHIP_TOOLS)
        if data.get("skip_permissions"):
            cmd.append("--dangerously-skip-permissions")
        elif permission_mode in ("plan", "acceptEdits", "auto", "default", "bypassPermissions", "dontAsk"):
            cmd.extend(["--permission-mode", permission_mode])
        cli_sid = resolve_cli_session(key, data)
        if cli_sid:
            cmd.extend(["--resume", cli_sid])
        with ASK_LOCK:
            ASK_CAPTURE.pop(run_key, None)
        try:
            extra = {"stdin_text": prompt} if via_stdin else {}
            if request_id:
                extra["request_id"] = request_id
            proc = run_cli(cmd, cwd=cwd, progress_key=run_key, stream_mode=True, session_key=key, **extra)
        except OSError as e:
            return 500, {"error": f"claude 를 실행하지 못했습니다: {e}"}
        if proc.returncode != 0:
            return 500, {"error": proc.stderr or proc.stdout or "claude failed"}
        parsed = extract_json_payload(proc.stdout)
        if parsed:
            with ASK_LOCK:
                ask = ASK_CAPTURE.pop(run_key, None)
            if not disable_ask_and_wiki and ask and "<<ASK>>" not in str(parsed.get("result", "")):
                parsed["result"] = (str(parsed.get("result", "")).rstrip() + "\n\n<<ASK>>"
                                    + json.dumps(ask, ensure_ascii=False) + "<</ASK>>")
            usage = parsed.get("usage", {})
            new_sid = parsed.get("session_id", "")
            if key and new_sid:
                with SESSION_LOCK:
                    sessions = load_sessions()
                    sessions[key] = new_sid
                    save_sessions(sessions)
            mu = parsed.get("modelUsage")
            served = next(iter(mu.keys()), "") if isinstance(mu, dict) and mu else ""
            resp_text = str(parsed.get("result", proc.stdout))
            return 200, {
                "response": resp_text,
                "input_tokens": _usage_input_tokens(usage),
                "output_tokens": usage.get("output_tokens", 0),
                "session_id": new_sid,
                "model": served
            }
        return 200, {"response": proc.stdout.strip()}

    if endpoint == "/agy":
        key = f"agy:{mbta_session_id}" if mbta_session_id else ""
        cwd = (data.get("cwd") or "").strip()
        model = normalize_agy_model(data.get("model") or "")
        permission_mode = (data.get("permission_mode") or "").strip()
        agy_sys = (data.get("system_prompt") or "").strip()
        if no_ship and no_ship_text_rule:
            agy_sys = (agy_sys + "\n\n" + NO_SHIP_RULE).strip()
        if agy_sys:
            prompt = agy_sys + "\n\n" + prompt
        if prompt_too_big_for_argv(prompt):
            # agy 는 프롬프트를 인자로만 받으므로 OS 한도를 넘는 글은 txt 파일로 저장해 경로만 넘김
            try:
                prompt, _ = build_spilled_prompt(prompt, prefix="agy_prompt")
            except Exception as e:
                return 500, {"error": f"긴 프롬프트를 txt 파일로 저장하지 못했습니다: {e}"}
        cmd = ["agy", "-p", prompt, "--output-format", "stream-json"]
        if data.get("skip_permissions") or permission_mode == "auto":
            cmd.extend(["--mode", "auto", "--dangerously-skip-permissions"])
        elif permission_mode == "plan":
            cmd.extend(["--mode", "plan"])
        else:
            cmd.extend(["--mode", "accept-edits"])
        if model:
            cmd.extend(["--model", model])
        cli_sid = resolve_cli_session(key, data)
        if cli_sid:
            cmd.extend(["--resume", cli_sid])
        extra = {"request_id": request_id} if request_id else {}
        try:
            proc = run_cli(cmd, cwd=cwd, progress_key=run_key, stream_mode=True, session_key=key, **extra)
        except OSError as e:
            return 500, {"error": f"agy 를 실행하지 못했습니다: {e}"}
        model_warning = ""
        if proc.returncode != 0 and "invalid model selection" in ((proc.stderr or "") + (proc.stdout or "")).lower():
            fallback_cmd = []
            skip_next = False
            for arg in cmd:
                if skip_next:
                    skip_next = False
                    continue
                if arg == "--model":
                    skip_next = True
                    continue
                fallback_cmd.append(arg)
            try:
                # 두 번째 실행 전에 온 /cancel 도 run_cli 가 request_id 로 확인함
                proc = run_cli(fallback_cmd, cwd=cwd, progress_key=run_key, stream_mode=True, session_key=key, **extra)
            except OSError as e:
                return 500, {"error": f"agy 를 실행하지 못했습니다: {e}"}
            # 조용히 바꾸면 모델 전환이 된 것처럼 보이므로 답에 알림
            model_warning = f"⚠️ 모델 전환 실패: agy 가 '{model}' 모델을 받지 않아 기본 모델로 답했습니다.\n\n"
        if proc.returncode != 0:
            return 500, {"error": model_warning + (proc.stderr or proc.stdout or "agy failed")}
        parsed = extract_json_payload(proc.stdout)
        if parsed:
            text = (
                parsed.get("result")
                or parsed.get("response")
                or parsed.get("text")
                or ("" if any(parsed.get(k) is not None for k in ("result", "response", "text")) else proc.stdout)
            )
            new_sid = parsed.get("conversation_id") or parsed.get("session_id") or ""
            if key and new_sid:
                with SESSION_LOCK:
                    sessions = load_sessions()
                    sessions[key] = new_sid
                    save_sessions(sessions)
            usage = parsed.get("usage", {})
            resp_text = model_warning + str(text)
            return 200, {
                "response": resp_text,
                "input_tokens": _usage_input_tokens(usage),
                "output_tokens": usage.get("output_tokens", 0),
                "session_id": new_sid,
            }
        lines = [l for l in proc.stdout.splitlines() if not l.startswith("ERROR: logging before google.Init")]
        return 200, {"response": model_warning + ("\n".join(lines).strip() or proc.stdout.strip())}

    if endpoint == "/opencode":
        key = f"opencode:{mbta_session_id}" if mbta_session_id else ""
        cwd = (data.get("cwd") or "").strip()
        model = (data.get("model") or "").strip()
        permission_mode = (data.get("permission_mode") or "").strip()
        oc_sys = (data.get("system_prompt") or "").strip()
        oc_parts = []
        if not disable_ask_and_wiki:
            oc_parts.append(OPENCODE_ASK_RULE)
        if oc_sys:
            oc_parts.append(oc_sys)
        if no_ship and no_ship_text_rule:
            oc_parts.append(NO_SHIP_RULE)
        oc_prefix = "\n\n".join(oc_parts)
        prompt_for_cli = ((oc_prefix + OPENCODE_PROMPT_MARKER + prompt) if oc_prefix else prompt).strip()
        via_stdin = prompt_too_big_for_argv(prompt_for_cli)
        cmd = ["opencode", "run", "--format", "json"]
        if not via_stdin:
            cmd.append(prompt_for_cli)
        if model:
            cmd.extend(["--model", model])
        if data.get("skip_permissions") or permission_mode == "auto":
            cmd.append("--auto")
        cli_sid = resolve_cli_session(key, data)
        if cli_sid:
            cmd.extend(["--session", cli_sid])
            # 세션이 만들어진 폴더에서 이어야 프로젝트 문맥이 유지된다
            stored_dir = opencode_session_directory(cli_sid)
            if stored_dir and os.path.isdir(stored_dir):
                cwd = stored_dir
        else:
            # 세션 목록에 시스템 규칙 대신 실제 요청이 제목으로 보이게 한다
            title = clean_session_title(prompt, 60)
            if title:
                cmd.extend(["--title", title])
        with ASK_LOCK:
            ASK_CAPTURE.pop(run_key, None)
        try:
            proc = run_cli(
                cmd, cwd=cwd, progress_key=run_key, stream_mode=True,
                session_key=key, stdin_text=prompt_for_cli if via_stdin else None, request_id=request_id
            )
        except OSError as e:
            return 500, {"error": f"opencode 를 실행하지 못했습니다: {e}"}
        if proc.returncode != 0:
            return 500, {"error": proc.stderr or proc.stdout or "opencode failed"}
        parsed = parse_opencode_stream(proc.stdout)
        resp_text = parsed.get("response", "")
        if parsed.get("error") and not resp_text:
            return 500, {"error": parsed["error"]}
        if not resp_text:
            return 500, {"error": "OpenCode 응답을 읽지 못했습니다."}
        new_sid = parsed.get("session_id", "")
        if key and new_sid:
            remember_session_id(key, new_sid)
        return 200, {
            "response": resp_text,
            "input_tokens": parsed.get("input_tokens", 0),
            "output_tokens": parsed.get("output_tokens", 0),
            "session_id": new_sid,
        }

    return 404, {"error": f"Unknown endpoint: {endpoint}"}


class BridgeHandler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    timeout = 25

    def send_error(self, code, message=None, explain=None):
        self.close_connection = True
        super().send_error(code, message, explain)

    def _local_request_ok(self):
        """웹페이지(브라우저)가 보낸 요청과 DNS 리바인딩을 막음: 브라우저는 Origin 을 붙이고, 리바인딩은 Host 가 127.0.0.1 이 아님"""
        if self.headers.get("Origin"):
            return False
        host = (self.headers.get("Host", "") or "").strip().lower()
        name = host.rsplit(":", 1)[0] if not host.startswith("[") else host.split("]")[0] + "]"
        return name in ("127.0.0.1", "localhost", "[::1]", "")

    def _token_ok(self):
        if not self._local_request_ok():
            return False
        given = self.headers.get("X-MbtA-Token", "") or ""
        if BRIDGE_TOKEN and hmac.compare_digest(given.encode("utf-8"), BRIDGE_TOKEN.encode("utf-8")):
            return True
        if BRIDGE_REQUIRE_TOKEN:
            return False
        global TOKEN_WARNED
        if not TOKEN_WARNED:
            TOKEN_WARNED = True
            sys.stderr.write("[MbtA-Bridge] 경고: X-MbtA-Token 없는 요청 허용 중 (MBTA_BRIDGE_REQUIRE_TOKEN=1 이면 차단, 이 경고는 1회만 표시)\n")
        return True

    def _send_json(self, code, obj, close_connection=False):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        if close_connection or self.close_connection:
            self.send_header("Connection", "close")
            self.close_connection = True
        else:
            self.send_header("Connection", "keep-alive")
            self.send_header("Keep-Alive", f"timeout={int(self.timeout)}")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if not self._token_ok():
            self._send_json(401, {"error": "Unauthorized"})
            return
        if self.path == "/health":
            self._send_json(200, {"status": "ok", "version": BRIDGE_VERSION, "pid": os.getpid(), "endpoints": ["/claude", "/agy", "/opencode", "/exec", "/sessions", "/progress", "/commands", "/project/rules"]})
        elif self.path.startswith("/global/rules"):
            self._send_json(200, read_global_rules())
            return
        elif self.path.startswith("/global/skills"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            sname = (qs.get("name") or [""])[0].strip()
            if sname:
                res = get_global_skill(sname)
                self._send_json(200 if res.get("ok") else 404, res)
            else:
                self._send_json(200, list_global_skills())
            return
        elif self.path.startswith("/project/rules"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            raw_cwd = (qs.get("cwd") or [""])[0].strip()
            cwd = os.path.expanduser(raw_cwd) if raw_cwd else ""
            parts = []
            loaded = []
            seen_real = set()
            total_chars = 0
            max_chars = 6000
            if cwd and os.path.isdir(cwd):
                for fname in ("CLAUDE.md", "GEMINI.md", "AGENTS.md"):
                    fpath = os.path.join(cwd, fname)
                    if not os.path.isfile(fpath):
                        continue
                    real_p = os.path.realpath(fpath)
                    if real_p in seen_real:
                        continue
                    seen_real.add(real_p)
                    try:
                        with open(fpath, "r", encoding="utf-8", errors="ignore") as f:
                            content = f.read().strip()
                        if not content:
                            continue
                        remain = max_chars - total_chars
                        if remain <= 200:
                            break
                        if len(content) > remain:
                            content = content[:remain] + "\n…(생략)"
                        parts.append(f"### {fname}\n{content}")
                        loaded.append(fname)
                        total_chars += len(content)
                    except Exception:
                        pass
            self._send_json(200, {"ok": True, "rules": "\n\n".join(parts), "files": loaded})
        elif self.path.startswith("/dirs"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            raw = (qs.get("path") or ["~"])[0].strip() or "~"
            show_hidden = (qs.get("hidden") or ["0"])[0] in ("1", "true", "yes")
            home = os.path.realpath(os.path.expanduser("~"))
            def _disp(p):
                if p == home:
                    return "~"
                if p.startswith(home + "/"):
                    return "~/" + p[len(home) + 1:]
                return p
            target = os.path.realpath(os.path.expanduser(raw))
            if not os.path.isdir(target):
                target = home
            try:
                entries = []
                for name in os.listdir(target):
                    if not show_hidden and name.startswith("."):
                        continue
                    full = os.path.join(target, name)
                    if os.path.isdir(full):
                        entries.append(name)
                entries.sort(key=str.lower)
                parent_abs = os.path.dirname(target) if target != "/" else ""
                self._send_json(200, {
                    "path": _disp(target),
                    "abs_path": target,
                    "parent": _disp(parent_abs) if parent_abs else "",
                    "dirs": entries,
                })
            except Exception as e:
                self._send_json(500, {"error": str(e)})
        elif self.path.startswith("/filestat") or self.path.startswith("/download"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            raw = (qs.get("path") or [""])[0]
            full = safe_download_path(raw)
            if not full:
                self._send_json(404, {"error": "not found or not allowed"})
                return
            if self.path.startswith("/filestat"):
                self._send_json(200, {"name": os.path.basename(full), "size": os.path.getsize(full)})
                return
            import mimetypes
            ctype = mimetypes.guess_type(full)[0] or "application/octet-stream"
            size = os.path.getsize(full)
            from urllib.parse import quote
            self.send_response(200)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(size))
            self.send_header("Content-Disposition", "attachment; filename*=UTF-8''" + quote(os.path.basename(full)))
            self.send_header("Connection", "close")
            self.close_connection = True
            self.end_headers()
            with open(full, "rb") as f:
                while True:
                    chunk = f.read(65536)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
        elif self.path.startswith("/wiki/"):
            from urllib.parse import urlparse, parse_qs
            u = urlparse(self.path)
            qs = parse_qs(u.query)
            if u.path == "/wiki/pages":
                self._send_json(200, {"dir": WIKI_DIR, "pages": wiki_pages()})
            elif u.path == "/wiki/graph":
                self._send_json(200, wiki_graph())
            elif u.path == "/wiki/page":
                page = wiki_page((qs.get("name") or [""])[0])
                if page is None:
                    self._send_json(404, {"error": "페이지가 없습니다"})
                else:
                    self._send_json(200, page)
            elif u.path == "/wiki/search":
                q_str = (qs.get("q") or [""])[0]
                mode_param = (qs.get("mode") or [""])[0].strip()
                if mode_param:
                    res = wiki_search_routed(q_str, limit=50, mode=mode_param)
                    payload = {
                        "results": [{"page": page, "line": text, "ended": ended} for ended, _, page, text in res["hits"]],
                        "route": res["route"],
                        "edges": res["edges"],
                    }
                    if res.get("raw_hits"):
                        payload["raw_hits"] = res["raw_hits"]
                    self._send_json(200, payload)
                else:
                    hits = wiki_search_hits(q_str, limit=50)
                    self._send_json(200, {"results": [{"page": page, "line": text, "ended": ended} for ended, _, page, text in hits]})
            elif u.path == "/wiki/edges":
                pg = (qs.get("page") or [""])[0]
                self._send_json(200, {"page": pg, "class": _wiki_ontology.infer_class(pg), "edges": wiki_edges(pg)})
            elif u.path == "/wiki/raw":
                q_str = (qs.get("q") or [""])[0]
                pages_param = [p.strip() for p in (qs.get("pages") or [""])[0].split(",") if p.strip()]
                self._send_json(200, {"results": wiki_raw_search(q_str, pages=pages_param or None, limit=15)})
            else:
                self._send_json(404, {"error": "Not found"})
        elif self.path.startswith("/progress"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            sid = (qs.get("session_id") or [""])[0]
            with PROGRESS_LOCK:
                lines = list(PROGRESS_MAP.get(sid, []))
                proc = ACTIVE_PROCS.get(sid)
                alive = proc is not None and proc.poll() is None
                started = ACTIVE_STARTED.get(sid)
            elapsed_sec = int(time.time() - started) if (alive and started) else 0
            if alive:
                mins, secs = divmod(elapsed_sec, 60)
                t_str = f"{mins}분 {secs}초" if mins > 0 else f"{secs}초"
                lines = [f"🟢 프로세스 활성 · {t_str} 경과"] + lines
            self._send_json(200, {"lines": lines, "alive": alive, "elapsed_sec": elapsed_sec})
        elif self.path.startswith("/session_messages"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            kind = (qs.get("kind") or ["agy"])[0]
            sid = (qs.get("id") or [""])[0]
            mbta_sid = (qs.get("mbta_session_id") or [""])[0]
            if not sid and mbta_sid:
                with SESSION_LOCK:
                    sid = load_sessions().get(f"{kind}:{mbta_sid}", "")
            if not sid:
                msgs = []
            elif kind == "opencode":
                msgs = load_opencode_messages(sid)
            elif kind == "agy":
                msgs = load_agy_messages(sid)
            else:
                msgs = load_claude_messages(sid)
            self._send_json(200, {"messages": msgs, "cli_session_id": sid})
        elif self.path.startswith("/commands"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            kind = (qs.get("kind") or ["agy"])[0]
            cwd = (qs.get("cwd") or [""])[0]
            # OpenCode 의 슬래시 명령은 앱 목록으로 읽지 않는다 (입력한 글은 그대로 전달)
            commands = [] if kind == "opencode" else fetch_commands("agy" if kind == "agy" else "claude", cwd=cwd)
            self._send_json(200, {"commands": commands})
        elif self.path.startswith("/models"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            kind = (qs.get("kind") or ["agy"])[0]
            force = (qs.get("force") or ["0"])[0] in ("1", "true", "yes")
            now = time.time()
            with MODELS_LOCK:
                cached = MODELS_CACHE.get(kind)
            if not force and cached and now - cached[0] < 600:
                models = cached[1]
            elif kind == "opencode":
                models = fetch_opencode_models()
                if models:
                    with MODELS_LOCK:
                        MODELS_CACHE[kind] = (now, models)
                else:
                    models = cached[1] if cached else []
            elif kind == "claude":
                models = fetch_claude_models()
                with MODELS_LOCK:
                    MODELS_CACHE[kind] = (now, models)
            else:
                live = fetch_agy_models_live()
                if live:
                    models = live
                    with MODELS_LOCK:
                        MODELS_CACHE[kind] = (now, models)
                else:
                    models = cached[1] if cached else list(AGY_FALLBACK_MODELS)
            self._send_json(200, {"models": models})
        elif self.path.startswith("/quota"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            kind = (qs.get("kind") or ["agy"])[0]
            force = (qs.get("force") or ["0"])[0] in ("1", "true", "yes")
            if kind == "opencode":
                res = {"ok": False, "error": "OpenCode 사용량 조회는 지원하지 않습니다"}
            else:
                res = fetch_real_quota(kind, force=force)
            self._send_json(200, res)
        elif self.path.startswith("/job_status"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            jid = (qs.get("job_id") or [""])[0]
            rid = (qs.get("request_id") or [""])[0]
            with JOBS_LOCK:
                if not jid and rid:
                    jid = JOBS_BY_REQ.get(rid, "")
                job = dict(JOBS_MAP.get(jid, {"status": "error", "error": "job not found"}))
                if jid in JOBS_MAP:
                    job["job_id"] = jid
                    cur = JOBS_MAP[jid]
                    # 앱이 끝난 답을 처음 가져간 시각을 남겨 'AI 가 끝낸 시각 → 앱이 받은 시각' 지연을 잴 수 있게 함
                    if cur.get("status") in ("done", "error") and not cur.get("cancelled") and not cur.get("fetched_at"):
                        cur["fetched_at"] = time.time()
                        lag = int(cur["fetched_at"] - (cur.get("finished_at") or cur["fetched_at"]))
                        dispatch_note(f"FETCHED {_job_tag(cur)} 앱이 답을 가져감 (END 후 {lag}초)")
            self._send_json(200, job)
        elif self.path.startswith("/sessions"):
            if "kind=opencode" in self.path:
                kind = "opencode"
            else:
                kind = "claude" if "kind=claude" in self.path else ("agy" if "kind=agy" in self.path else "all")
            items = []
            if kind in ("claude", "all"):
                def _safe_mtime(p):
                    try:
                        return os.path.getmtime(p)
                    except OSError:
                        return 0.0
                files = sorted(glob.glob(os.path.expanduser("~/.claude/projects/*/*.jsonl")), key=_safe_mtime, reverse=True)
                for f in files:
                    title = extract_claude_session_title(f)
                    if not title:
                        continue
                    sid = os.path.splitext(os.path.basename(f))[0]
                    updated_at = int(_safe_mtime(f) * 1000)
                    items.append({"id": sid, "title": title, "kind": "claude", "updatedAt": updated_at})
                    if len(items) >= 25:
                        break
            if kind in ("agy", "all"):
                items.extend(list_agy_sessions(limit=25))
            if kind in ("opencode", "all"):
                items.extend(list_opencode_sessions(limit=25))
            if kind == "all":
                items.sort(key=lambda x: x.get("updatedAt", 0), reverse=True)
                items = items[:30]
            self._send_json(200, {"sessions": items})
        else:
            self._send_json(404, {"error": "Not found"})

    def do_POST(self):
        try:
            self._do_post()
        except subprocess.TimeoutExpired as e:
            # git 등 하위 명령이 시간 초과되면 연결만 끊기지 않게 오류로 답함 (응답은 명령이 끝난 뒤에 쓰므로 아직 안 보냄)
            cmd = " ".join(map(str, e.cmd[:4])) if isinstance(e.cmd, (list, tuple)) else str(e.cmd)[:60]
            msg = f"⏱️ 시간 초과: '{cmd}' 가 {_limit_text(int(e.timeout))} 안에 끝나지 않았습니다."
            self._send_json(200, {"ok": False, "isGit": False, "error": msg, "output": msg})

    def _do_post(self):
        if not self._token_ok():
            self._send_json(401, {"error": "Unauthorized"}, close_connection=True)
            return
        try:
            length = int(self.headers.get("Content-Length", 0))
        except Exception:
            self._send_json(400, {"error": "Invalid Content-Length"}, close_connection=True)
            return
        if length < 0 or length > 50 * 1024 * 1024:
            self._send_json(400, {"error": "Invalid Content-Length"}, close_connection=True)
            return
        try:
            raw = self.rfile.read(length).decode("utf-8") if length > 0 else "{}"
        except Exception:
            self._send_json(400, {"error": "Failed to read request body"}, close_connection=True)
            return
        try:
            data = json.loads(raw)
        except Exception:
            self._send_json(400, {"error": "Invalid JSON"})
            return

        if self.path == "/cancel":
            sid = (data.get("session_id") or "").strip()
            cancel_session_jobs(sid)
            with PROGRESS_LOCK:
                proc = ACTIVE_PROCS.pop(sid, None)
            if proc is not None:
                _kill_proc_group(proc)
                self._send_json(200, {"cancelled": True})
            else:
                self._send_json(200, {"cancelled": False})
            return

        if self.path == "/wiki/record":
            try:
                msg = wiki_record(str(data.get("page") or ""), str(data.get("fact") or ""),
                                  str(data.get("source") or ""), str(data.get("replaces") or ""),
                                  data.get("relation"))
                self._send_json(200, {"ok": True, "message": msg})
            except (ValueError, OSError) as e:
                self._send_json(400, {"ok": False, "error": str(e)})
            return

        if self.path == "/wiki/ingest":
            try:
                filename = os.path.basename(str(data.get("filename") or "document.txt"))
                safe_name = re.sub(r"[^A-Za-z0-9._\-\uAC00-\uD7A3]", "_", filename) or "document.txt"
                b64 = str(data.get("data_base64") or "").strip()
                if not b64:
                    self._send_json(400, {"ok": False, "error": "파일 데이터가 비어 있습니다"})
                    return
                raw_bytes = base64.b64decode(b64)
                up_dir = os.path.expanduser("~/mbta-uploads/wiki-ingest")
                os.makedirs(up_dir, exist_ok=True)
                dest = os.path.join(up_dir, f"{int(time.time())}_{safe_name}")
                with open(dest, "wb") as f:
                    f.write(raw_bytes)
                bin_path = shutil.which("mbta-wiki")
                if not bin_path:
                    cand = os.path.expanduser("~/MbtA/mbta-wiki-rs/target/release/mbta-wiki")
                    if os.path.isfile(cand):
                        bin_path = cand
                if not bin_path:
                    self._send_json(500, {"ok": False, "error": "mbta-wiki 바이너리가 설치되지 않았습니다"})
                    return
                cmd = [bin_path, "--wiki-dir", WIKI_DIR, "ingest", dest, "--apply"]
                if data.get("use_claude") is False:
                    cmd.append("--no-claude")
                proc = subprocess.run(cmd, capture_output=True, text=True, timeout=180)
                if proc.returncode != 0:
                    err = (proc.stderr or proc.stdout or f"exit {proc.returncode}").strip()
                    self._send_json(500, {"ok": False, "error": err[:300]})
                    return
                out_json = {}
                try:
                    out_json = json.loads(proc.stdout)
                except Exception:
                    pass
                commit = out_json.get("commit") or out_json
                rec = len(commit.get("recorded_ids") or [])
                wc = int(commit.get("indexed_wiki_chunks") or 0)
                rc = int(commit.get("indexed_raw_chunks") or 0)
                msg = f"{safe_name} 자동 저장 완료 (위키 {rec}건 · wiki {wc} / raw {rc} 청크)"
                self._send_json(200, {"ok": True, "message": msg, "recorded": rec, "wiki_chunks": wc, "raw_chunks": rc})
            except subprocess.TimeoutExpired:
                self._send_json(504, {"ok": False, "error": "문서 추출 시간이 초과되었습니다 (180초)"})
            except Exception as e:
                self._send_json(500, {"ok": False, "error": str(e)[:300]})
            return

        if self.path in ("/plan/write", "/plan/append"):
            work_raw = str(data.get("workDir") or "").strip()
            plan_id_raw = str(data.get("planId") or "").strip()
            safe_id = re.sub(r"[^A-Za-z0-9._-]", "_", plan_id_raw)[:64] or "plan"
            if not work_raw:
                self._send_json(400, {"ok": False, "error": "workDir 이 비어 있습니다"})
                return
            root = os.path.realpath(os.path.expanduser(work_raw))
            if not os.path.isdir(root):
                self._send_json(400, {"ok": False, "error": f"작업 폴더를 찾을 수 없습니다: {work_raw}"})
                return
            plans_dir = os.path.join(root, ".mbta", "plans")
            target = os.path.realpath(os.path.join(plans_dir, f"{safe_id}.md"))
            if not target.startswith(os.path.realpath(plans_dir) + os.sep):
                self._send_json(400, {"ok": False, "error": "잘못된 planId 입니다"})
                return
            try:
                if self.path == "/plan/write":
                    content = str(data.get("content") or "")
                    os.makedirs(plans_dir, exist_ok=True)
                    with open(target, "w", encoding="utf-8") as fh:
                        fh.write(content)
                else:
                    heading = str(data.get("heading") or "").strip()
                    body = str(data.get("body") or "").strip()
                    if not os.path.isfile(target) or not body:
                        self._send_json(400, {"ok": False, "error": "플랜 파일이 없거나 내용이 비어 있습니다"})
                        return
                    with open(target, "a", encoding="utf-8") as fh:
                        fh.write(f"\n## {heading}\n{body}\n")
                self._send_json(200, {"ok": True, "path": f".mbta/plans/{safe_id}.md"})
            except OSError as e:
                self._send_json(500, {"ok": False, "error": str(e)})
            return

        if self.path == "/mkdir":
            parent_raw = (data.get("parent") or "~").strip() or "~"
            name = (data.get("name") or "").strip()
            if not name or "/" in name or "\\" in name or name in (".", "..") or "\x00" in name:
                self._send_json(400, {"error": "올바른 폴더 이름을 입력하세요"})
                return
            home = os.path.realpath(os.path.expanduser("~"))
            parent = os.path.realpath(os.path.expanduser(parent_raw))
            if not os.path.isdir(parent):
                self._send_json(400, {"error": f"상위 폴더를 찾을 수 없습니다: {parent_raw}"})
                return
            target = os.path.join(parent, name)
            try:
                os.makedirs(target, exist_ok=True)
                real = os.path.realpath(target)
                disp = "~" if real == home else ("~/" + real[len(home) + 1:] if real.startswith(home + "/") else real)
                self._send_json(200, {"ok": True, "path": disp, "abs_path": real})
            except Exception as e:
                self._send_json(500, {"error": str(e)})
            return

        if self.path == "/global/rules":
            res = write_global_rules(str(data.get("rules") or ""))
            self._send_json(200 if res.get("ok") else 500, res)
            return

        if self.path == "/global/skills":
            res = save_global_skill(
                str(data.get("name") or ""),
                str(data.get("content") or ""),
                str(data.get("description") or ""),
            )
            self._send_json(200 if res.get("ok") else 400, res)
            return

        if self.path == "/global/skills/delete":
            res = delete_global_skill(str(data.get("name") or ""))
            self._send_json(200 if res.get("ok") else 400, res)
            return

        if self.path == "/upload":
            raw_name = os.path.basename((data.get("filename") or "file.bin").strip())
            safe_name = re.sub(r"[^A-Za-z0-9._-]", "_", raw_name) or "file.bin"
            try:
                raw_bytes = base64.b64decode(data.get("base64") or "")
            except Exception as e:
                self._send_json(400, {"error": f"Invalid base64: {e}"})
                return
            up_dir = os.path.expanduser("~/mbta-uploads")
            os.makedirs(up_dir, exist_ok=True)
            full_path = os.path.join(up_dir, f"{int(time.time())}_{safe_name}")
            with open(full_path, "wb") as f:
                f.write(raw_bytes)
            self._send_json(200, {"path": full_path})
            return

        if self.path == "/exec":
            command = data.get("command", "")
            sid = (data.get("session_id") or data.get("mbta_session_id") or "").strip()
            proc = subprocess.Popen(command, shell=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, start_new_session=True)
            if sid:
                with PROGRESS_LOCK:
                    ACTIVE_PROCS[sid] = proc
            try:
                try:
                    out, err = proc.communicate(timeout=120)
                except subprocess.TimeoutExpired:
                    _kill_proc_group(proc)
                    out, err = proc.communicate()
            finally:
                with PROGRESS_LOCK:
                    if sid and ACTIVE_PROCS.get(sid) is proc:
                        ACTIVE_PROCS.pop(sid, None)
            self._send_json(200, {"output": (out or "") + (err or ""), "exitCode": proc.returncode})
            return

        if self.path == "/git/status":
            cwd = os.path.expanduser(data.get("cwd", "~"))
            if not os.path.isdir(cwd):
                self._send_json(200, {"isGit": False, "error": f"디렉토리를 찾을 수 없습니다: {cwd}"})
                return
            branch_p = subprocess.run(["git", "-C", cwd, "rev-parse", "--abbrev-ref", "HEAD"], capture_output=True, text=True, timeout=15)
            if branch_p.returncode != 0:
                self._send_json(200, {"isGit": False, "error": "Git 저장소가 아닙니다."})
                return
            status_p = subprocess.run(["git", "-C", cwd, "status", "--short"], capture_output=True, text=True, timeout=15)
            diff_p = subprocess.run(["git", "-C", cwd, "diff"], capture_output=True, text=True, timeout=15)
            files = [l for l in status_p.stdout.splitlines() if l.strip()]
            ci_summary = ""
            try:
                env = os.environ.copy()
                env.pop("GITHUB_TOKEN", None)
                gh_p = subprocess.run(
                    ["gh", "run", "list", "--limit", "1", "--json", "status,conclusion,displayTitle"],
                    cwd=cwd, env=env, capture_output=True, text=True, timeout=10
                )
                if gh_p.returncode == 0:
                    runs = json.loads(gh_p.stdout)
                    if runs:
                        r = runs[0]
                        st = r.get("conclusion") or r.get("status") or ""
                        ci_summary = f"{st}: {r.get('displayTitle', '')}"
            except Exception:
                pass
            self._send_json(200, {
                "isGit": True,
                "branch": branch_p.stdout.strip(),
                "files": files,
                "diff": diff_p.stdout[:30000],
                "ciSummary": ci_summary
            })
            return

        if self.path == "/git/diff-names":
            cwd = os.path.expanduser(str(data.get("cwd") or "~"))
            base = str(data.get("base") or "HEAD").strip() or "HEAD"
            if not os.path.isdir(cwd):
                self._send_json(400, {"ok": False, "error": f"디렉토리를 찾을 수 없습니다: {cwd}"})
                return
            if not re.match(r"^[A-Za-z0-9._/^~-]+$", base) or base.startswith("-"):
                self._send_json(400, {"ok": False, "error": f"잘못된 base ref: {base}"})
                return
            try:
                diff_p = subprocess.run(
                    ["git", "-C", cwd, "diff", "--name-only", base],
                    capture_output=True, text=True, timeout=15
                )
                if diff_p.returncode != 0:
                    self._send_json(400, {"ok": False, "error": (diff_p.stderr or "git diff 실패").strip()[:300]})
                    return
                untracked_p = subprocess.run(
                    ["git", "-C", cwd, "ls-files", "--others", "--exclude-standard"],
                    capture_output=True, text=True, timeout=15
                )
                seen = set()
                files = []
                for line in (diff_p.stdout.splitlines() + (untracked_p.stdout.splitlines() if untracked_p.returncode == 0 else [])):
                    p = line.strip()
                    if p and p not in seen and not _is_ignored_diff_path(p):
                        seen.add(p)
                        files.append(p)
                self._send_json(200, {"ok": True, "files": files, "base": base})
            except Exception as e:
                self._send_json(500, {"ok": False, "error": str(e)[:300]})
            return

        if self.path == "/git/worktree/create":
            cwd = os.path.expanduser(data.get("cwd", "~"))
            raw_name = data.get("name", "session")
            safe = re.sub(r"[^a-zA-Z0-9_-]", "-", raw_name).strip("-") or "session"
            wt_root = os.path.expanduser("~/.cache/mbta-worktrees")
            os.makedirs(wt_root, exist_ok=True)
            suffix = uuid.uuid4().hex[:6]
            wt_path = os.path.join(wt_root, f"{safe}-{suffix}")
            branch_name = f"mbta/{safe}-{suffix}"
            p = subprocess.run(
                ["git", "-C", cwd, "worktree", "add", "-b", branch_name, wt_path],
                capture_output=True, text=True, timeout=30
            )
            if p.returncode != 0:
                self._send_json(200, {"ok": False, "error": p.stderr.strip()})
            else:
                self._send_json(200, {"ok": True, "worktreePath": wt_path, "branch": branch_name, "baseCwd": cwd})
            return

        if self.path == "/git/worktree/merge":
            base_cwd = os.path.expanduser(data.get("baseCwd") or data.get("cwd") or "~")
            wt_path = os.path.expanduser(data.get("worktreePath") or "")
            branch = (data.get("branch") or "").strip()
            remove_after = data.get("removeAfter", True)
            if not branch:
                self._send_json(200, {"ok": False, "error": "병합할 브랜치 이름이 없습니다."})
                return
            # 워크트리에 미커밋 변경이 있으면 먼저 스냅샷 커밋
            if wt_path and os.path.isdir(wt_path):
                st = subprocess.run(["git", "-C", wt_path, "status", "--porcelain"], capture_output=True, text=True, timeout=15)
                if st.returncode == 0 and st.stdout.strip():
                    subprocess.run(["git", "-C", wt_path, "add", "-A"], capture_output=True, text=True, timeout=15)
                    cm = subprocess.run(
                        ["git", "-C", wt_path, "commit", "-m", f"chore(mbta): {branch} 작업 반영"],
                        capture_output=True, text=True, timeout=30
                    )
                    if cm.returncode != 0:
                        self._send_json(200, {"ok": False, "error": f"워크트리 자동 커밋 실패: {(cm.stdout + cm.stderr).strip()}"})
                        return
            # 앱(GitBridgeClient)은 병합 응답을 180초까지 기다림. 이 단계까지 합쳐도 그보다 짧게 둠
            try:
                mg = subprocess.run(["git", "-C", base_cwd, "merge", "--no-edit", branch], capture_output=True, text=True, timeout=60)
            except subprocess.TimeoutExpired:
                subprocess.run(["git", "-C", base_cwd, "merge", "--abort"], capture_output=True, text=True, timeout=15)
                self._send_json(200, {"ok": False, "error": "⏱️ 시간 초과: 병합이 60초 안에 끝나지 않아 되돌렸습니다."})
                return
            if mg.returncode != 0:
                subprocess.run(["git", "-C", base_cwd, "merge", "--abort"], capture_output=True, text=True, timeout=15)
                self._send_json(200, {"ok": False, "error": f"병합 충돌로 중단됨: {(mg.stdout + mg.stderr).strip()}"})
                return
            out = (mg.stdout + mg.stderr).strip() or "병합 완료"
            if remove_after:
                if wt_path:
                    subprocess.run(["git", "-C", base_cwd, "worktree", "remove", "--force", wt_path], capture_output=True, text=True, timeout=15)
                if branch.startswith("mbta/"):
                    subprocess.run(["git", "-C", base_cwd, "branch", "-d", branch], capture_output=True, text=True, timeout=15)
            self._send_json(200, {"ok": True, "output": out})
            return

        if self.path == "/git/worktree/remove":
            base_cwd = os.path.expanduser(data.get("baseCwd") or data.get("cwd") or "~")
            wt_path = os.path.expanduser(data.get("worktreePath") or "")
            branch = (data.get("branch") or "").strip()
            msgs = []
            if wt_path:
                rm = subprocess.run(["git", "-C", base_cwd, "worktree", "remove", "--force", wt_path], capture_output=True, text=True, timeout=15)
                if rm.returncode != 0 and os.path.isdir(wt_path):
                    wt_root = os.path.realpath(os.path.expanduser("~/.cache/mbta-worktrees"))
                    real_wt = os.path.realpath(wt_path)
                    if real_wt.startswith(wt_root + os.sep):
                        shutil.rmtree(real_wt, ignore_errors=True)
                        subprocess.run(["git", "-C", base_cwd, "worktree", "prune"], capture_output=True, text=True, timeout=15)
                msgs.append((rm.stdout + rm.stderr).strip())
            if branch.startswith("mbta/"):
                br = subprocess.run(["git", "-C", base_cwd, "branch", "-D", branch], capture_output=True, text=True, timeout=15)
                msgs.append((br.stdout + br.stderr).strip())
            self._send_json(200, {"ok": True, "output": " ".join(m for m in msgs if m) or "워크트리 삭제 완료"})
            return

        if self.path == "/git/commit":
            cwd = os.path.expanduser(data.get("cwd", "~"))
            msg = data.get("message", "chore: update via MbtA")
            p1 = subprocess.run(["git", "-C", cwd, "add", "-A"], capture_output=True, text=True, timeout=15)
            p2 = subprocess.run(["git", "-C", cwd, "commit", "-m", msg], capture_output=True, text=True, timeout=30)
            ok = p1.returncode == 0 and p2.returncode == 0
            self._send_json(200, {"ok": ok, "output": (p2.stdout + p2.stderr).strip()})
            return

        if self.path == "/git/push":
            cwd = os.path.expanduser(data.get("cwd", "~"))
            env = os.environ.copy()
            env.pop("GITHUB_TOKEN", None)
            p = subprocess.run(["git", "-C", cwd, "push"], env=env, capture_output=True, text=True, timeout=60)
            self._send_json(200, {"ok": p.returncode == 0, "output": (p.stdout + p.stderr).strip()})
            return

        if self.path == "/start_job":
            endpoint = data.get("endpoint") or "/agy"
            if endpoint not in ("/claude", "/agy", "/opencode"):
                endpoint = "/agy"
            code, info = register_job(data.get("request_id"), data.get("mbta_session_id"))
            log_dispatch(data, code, info)
            if code != 200 or info.get("duplicate"):
                self._send_json(code, info)
                return
            job_id = info["job_id"]

            def _worker():
                finished = False
                try:
                    status_code, res = _dispatch_cli_endpoint(endpoint, data)
                    if status_code == 200:
                        job_result = {
                            "status": "done",
                            "response": res.get("response", ""),
                            "input_tokens": res.get("input_tokens", 0),
                            "output_tokens": res.get("output_tokens", 0),
                            "model": res.get("model", ""),
                            # 실제 CLI 대화 ID. job 의 session_id 는 finish_job 이 취소·중복 판정용 mbta 세션 ID 로 덮으므로
                            # 앱은 이 값만 cliSessionId 로 저장해야 함 (mbta ID 를 저장하면 새로고침·재개·복구가 깨짐)
                            "cli_session_id": res.get("session_id", ""),
                        }
                        finish_job(job_id, job_result)
                        finished = True
                    else:
                        err_msg = (res.get("error") if isinstance(res, dict) else None) or f"HTTP {status_code}"
                        finish_job(job_id, {"status": "error", "error": err_msg})
                        finished = True
                except BaseException as e:
                    finish_job(job_id, {"status": "error", "error": str(e) or type(e).__name__})
                    finished = True
                    if not isinstance(e, Exception):
                        raise
                finally:
                    if not finished:
                        finish_job(job_id, {"status": "error", "error": "작업이 비정상 종료되었습니다"})

            threading.Thread(target=_worker, daemon=True).start()
            self._send_json(200, info)
            return

        if self.path in ("/claude", "/agy", "/opencode"):
            code, res = _dispatch_cli_endpoint(self.path, data)
            self._send_json(code, res)
            return

        self._send_json(404, {"error": f"Unknown endpoint: {self.path}"})

    def log_message(self, format, *args):
        sys.stderr.write("[MbtA-Bridge] " + (format % args) + "\n")


if __name__ == "__main__" and "--wiki-mcp" in sys.argv:
    wiki_mcp_main()
elif __name__ == "__main__":
    _ensure_shared_dbus()
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 8765), BridgeHandler)
    server.daemon_threads = True
    _jobs_load()
    try:
        with open(DISPATCH_LOG, "a", encoding="utf-8") as _f:
            _f.write(time.strftime("%Y-%m-%d %H:%M:%S") + f" BRIDGE-START v{BRIDGE_VERSION} pid={os.getpid()}\n")
    except Exception:
        pass
    load_or_create_bridge_token()
    if BRIDGE_REQUIRE_TOKEN:
        print(f"MbtA Bridge: X-MbtA-Token 검사 강제 (토큰 파일: {BRIDGE_TOKEN_PATH})")
    else:
        print("MbtA Bridge: X-MbtA-Token 검사는 기본 비활성 (MBTA_BRIDGE_REQUIRE_TOKEN=1 로 강제, 미강제 시 경고만 로그)")
    print("MbtA Bridge listening on http://127.0.0.1:8765 (/exec, /claude, /agy, /opencode)")
    server.serve_forever()
