#!/usr/bin/env python3
"""
MbtA Unified Local Bridge
Listens on 127.0.0.1:8765 and bridges Termux CLI, Claude Code, and Antigravity CLI
with per-session conversation continuity.
Usage: python3 ~/MbtA/scripts/mbta-bridge.py
"""
import datetime
import glob
import hashlib
import base64
import http.server
import time
import uuid
import json
import os
import re
import hmac
import secrets
import shutil
import sqlite3
import subprocess
import sys
import threading

# 앱이 켜 둔 브릿지가 옛 복사본인지 알아볼 수 있게 /health 에 담음. 기능을 더할 때 올림
BRIDGE_VERSION = 34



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
# .cache 는 캐시 정리에 지워지므로 위키 DB 는 .local/share 에 둠 (예전 위치에 있으면 처음 한 번 복사만, 지우지 않음)
KNOWLEDGE_DB = os.environ.get("MBTA_KNOWLEDGE_DB") or os.path.expanduser("~/.local/share/mbta/knowledge.db")
_OLD_KNOWLEDGE_DB = os.path.expanduser("~/.cache/mbta-knowledge.db")
if not os.path.exists(KNOWLEDGE_DB) and os.path.exists(_OLD_KNOWLEDGE_DB) and not os.environ.get("MBTA_KNOWLEDGE_DB"):
    os.makedirs(os.path.dirname(KNOWLEDGE_DB), exist_ok=True)
    shutil.copy2(_OLD_KNOWLEDGE_DB, KNOWLEDGE_DB)
KNOWLEDGE_LOCK = threading.Lock()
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


def _knowledge_conn():
    os.makedirs(os.path.dirname(KNOWLEDGE_DB), exist_ok=True)
    conn = sqlite3.connect(KNOWLEDGE_DB, timeout=10)
    conn.execute("""
        CREATE TABLE IF NOT EXISTS notes (
            id TEXT PRIMARY KEY,
            session_id TEXT,
            project TEXT,
            title TEXT,
            summary TEXT,
            tags TEXT,
            files TEXT,
            commit_hash TEXT,
            updated_at INTEGER,
            refined INTEGER DEFAULT 0
        )
    """)
    conn.execute("CREATE TABLE IF NOT EXISTS note_revisions (note_id TEXT, ts INTEGER, title TEXT, summary TEXT, tags TEXT, files TEXT, commit_hash TEXT)")
    conn.execute("CREATE INDEX IF NOT EXISTS idx_rev_note ON note_revisions(note_id, ts)")
    conn.execute("CREATE TABLE IF NOT EXISTS edges (src TEXT, rel TEXT, dst TEXT, PRIMARY KEY(src, rel, dst))")
    conn.execute("CREATE TABLE IF NOT EXISTS note_index (note_id TEXT, kind TEXT, key TEXT, PRIMARY KEY(note_id, kind, key))")
    conn.execute("CREATE INDEX IF NOT EXISTS idx_index_key ON note_index(kind, key)")
    if not conn.execute("SELECT 1 FROM note_index LIMIT 1").fetchone():  # 색인 도입 전 노트를 한 번에 색인
        for row in conn.execute("SELECT id, project, title, summary, tags, files, commit_hash FROM notes").fetchall():
            _index_note(conn, *row)
        conn.commit()
    return conn


_PARTICLES = re.compile(r"(에서|으로|에게|까지|부터|이다|하는|하고|했다|합니다|은|는|이|가|을|를|의|에|와|과|도|만|로)$")


def _note_terms(title, summary, tags, limit=12):
    """본문 핵심어: 2자 이상 단어에서 조사를 떼고 많이 나온 순."""
    counts = {}
    for w in re.findall(r"[\w가-힣]{2,}", f"{title} {summary} {tags}".lower()):
        w = _PARTICLES.sub("", w) if len(w) > 2 else w
        if len(w) < 2 or w.isdigit():
            continue
        counts[w] = counts.get(w, 0) + 1
    return [w for w, _ in sorted(counts.items(), key=lambda kv: (-kv[1], kv[0]))[:limit]]


def _index_note(conn, note_id, project, title, summary, tags, files, commit_hash):
    """노트에서 파일·커밋·태그·프로젝트·핵심어를 뽑아 역색인(note_index)에 다시 넣음."""
    conn.execute("DELETE FROM note_index WHERE note_id=?", (note_id,))
    items = [("file", f.strip()) for f in (files or "").split(",") if f.strip()]
    items += [("tag", t.lower()) for t in _split_tags(tags)]
    items += [("term", w) for w in _note_terms(title, summary, tags)]
    if commit_hash:
        items.append(("commit", commit_hash.split()[0]))
    if project:
        items.append(("project", project))
    conn.executemany("INSERT OR IGNORE INTO note_index(note_id, kind, key) VALUES(?,?,?)", [(note_id, k, v) for k, v in items])


def _git_context(cwd):
    work_dir = os.path.expanduser(cwd.strip()) if isinstance(cwd, str) and cwd.strip() else ""
    if not work_dir or not os.path.isdir(work_dir):
        return "", [], ""
    project = os.path.basename(os.path.realpath(work_dir))
    files, commit_hash = [], ""
    try:
        p = subprocess.run(["git", "-C", work_dir, "status", "--porcelain"], capture_output=True, text=True, timeout=3)
        if p.returncode == 0:
            files = [ln[3:].strip() for ln in p.stdout.splitlines() if len(ln) > 3][:12]
        c = subprocess.run(["git", "-C", work_dir, "log", "-1", "--pretty=%h %s"], capture_output=True, text=True, timeout=3)
        if c.returncode == 0:
            commit_hash = c.stdout.strip()
    except Exception:
        pass
    return project, files, commit_hash


def _split_tags(raw):
    return [t.strip().lstrip("#").strip() for t in re.split(r"[,\n]", raw or "") if t.strip().lstrip("#").strip()]


def _vault_dir():
    return os.environ.get("MBTA_VAULT") or os.path.expanduser("~/storage/shared/MbtA-Vault/wiki-connect")


def _wiki_stem(title, note_id):
    slug = re.sub(r'[\\/:*?"<>|#^\[\]\r\n\t]+', " ", title or "").strip()[:60] or "note"
    return f"{slug}--{note_id[:8]}"


_INJECTED_HEAD = ("[프로젝트 컨텍스트]", "[작업 위키", "[프로젝트 규칙]")
_NOISE_TITLE = ("너는 이 작업의 지휘자다", "너는 지휘자의 지시를 받아 일하는", "아래 대화를 다음 턴에서도", "[지침 블록 오류]", "[위키 조회 결과", "[프로젝트 컨텍스트]")


def _note_prompt(prompt):
    """앱이 앞에 붙인 지휘 지시문·프로젝트 컨텍스트·위키 참고 블록을 걷어 사용자가 실제로 쓴 말만 남김."""
    text = (prompt or "").strip()
    if "[사용자 요청]" in text:
        text = text.rsplit("[사용자 요청]", 1)[1].strip()
    while text.startswith(_INJECTED_HEAD) and "\n\n" in text:
        text = text.split("\n\n", 1)[1].strip()
    return text


def _is_noise_note(title):
    t = (title or "").strip()
    # "푸시"·`Keep going` 같은 짧은 명령뿐인 노트는 내용이 없어 저장·검색·주입에서 뺌
    return t.startswith(_NOISE_TITLE) or t.lower() == "keep going"


def _auto_record(session_id, prompt, resp_text, cwd):
    """CLI 답이 끝날 때마다 불림. 노이즈를 제외하고 카파시 LLM Wiki raw/daily/에 불변 원본으로 기록."""
    q = _note_prompt(prompt)
    if not q or _is_noise_note(q) or len(q.strip()) < 6:  # 짧은 명령("푸시" 등)은 저장하지 않음
        return
    proj, gfiles, _ = _git_context(cwd)
    _append_llm_raw(q.split("\n")[0][:90], f"Q: {q[:200]}\nA: {resp_text[:500]}", project=proj, files=gfiles)


def record_knowledge(session_id, title, summary, files=None, tags="", project="", commit_hash="", parent_session_id=""):
    """위키 노트 기록. 최신본은 notes 에, 바뀔 때마다 note_revisions 에 이력을 쌓고 [[링크]] 를 edges 로 이음."""
    if not session_id or not summary.strip():
        return
    files = files or []
    files_str = ", ".join(files)
    title, summary = title[:120], summary[:1200]
    now = int(time.time() * 1000)
    touched = {session_id}
    with KNOWLEDGE_LOCK:
        conn = _knowledge_conn()
        try:
            old = conn.execute("SELECT tags, refined, summary FROM notes WHERE id=?", (session_id,)).fetchone()
            if not tags and old:
                tags = old[0] or ""
            refined = 1 if old and old[1] and old[2] == summary else 0
            conn.execute(
                "INSERT OR REPLACE INTO notes(id, session_id, project, title, summary, tags, files, commit_hash, updated_at, refined) VALUES(?,?,?,?,?,?,?,?,?,?)",
                (session_id, session_id, project, title, summary, tags, files_str, commit_hash, now, refined),
            )
            last = conn.execute("SELECT summary FROM note_revisions WHERE note_id=? ORDER BY ts DESC LIMIT 1", (session_id,)).fetchone()
            if not last or last[0] != summary:
                conn.execute("INSERT INTO note_revisions(note_id, ts, title, summary, tags, files, commit_hash) VALUES(?,?,?,?,?,?,?)",
                             (session_id, now, title, summary, tags, files_str, commit_hash))
            for f in files[:8]:
                conn.execute("INSERT OR IGNORE INTO edges(src, rel, dst) VALUES(?,?,?)", (session_id, "수정", f))
                for (other,) in conn.execute("SELECT DISTINCT src FROM edges WHERE rel='수정' AND dst=? AND src!=?", (f, session_id)).fetchall():
                    conn.execute("INSERT OR IGNORE INTO edges(src, rel, dst) VALUES(?,?,?)", (other, "연관", session_id))
            if commit_hash:
                conn.execute("INSERT OR IGNORE INTO edges(src, rel, dst) VALUES(?,?,?)", (session_id, "커밋", commit_hash.split()[0]))
            if parent_session_id and parent_session_id != session_id:
                conn.execute("INSERT OR IGNORE INTO edges(src, rel, dst) VALUES(?,?,?)", (parent_session_id, "전달", session_id))
            _index_note(conn, session_id, project, title, summary, tags, files_str, commit_hash)
            conn.execute("DELETE FROM edges WHERE src=? AND rel='링크'", (session_id,))
            for name in dict.fromkeys(m.strip() for m in re.findall(r"\[\[([^\]\n]{1,120})\]\]", summary)):
                row = conn.execute("SELECT id FROM notes WHERE id=? OR title=? ORDER BY updated_at DESC LIMIT 1", (name, name)).fetchone()
                dst = row[0] if row else name
                if dst != session_id:
                    conn.execute("INSERT OR IGNORE INTO edges(src, rel, dst) VALUES(?,?,?)", (session_id, "링크", dst))
                    if row:
                        touched.add(dst)
            conn.commit()
            touched.update(r["id"] for r in _related(conn, session_id, 5))
        finally:
            conn.close()
    for nid in touched:  # 링크 대상·관련 노트는 목록이 바뀌므로 파일을 다시 씀
        export_wiki_note(nid)


def _note_titles(conn):
    return dict(conn.execute("SELECT id, title FROM notes").fetchall())


_RELATED_WEIGHT = {"commit": 4, "file": 3, "tag": 2}
_RELATED_LABEL = {"commit": "커밋", "file": "파일", "tag": "태그"}


def _related(conn, note_id, limit=8):
    """색인을 공유하는 다른 노트를 점수순으로. 커밋 4·파일 3·태그 2·핵심어(2개 이상 겹칠 때 최대 4)·같은 프로젝트 0.5."""
    rows = conn.execute(
        "SELECT b.note_id, a.kind, a.key FROM note_index a JOIN note_index b ON a.kind=b.kind AND a.key=b.key "
        "WHERE a.note_id=? AND b.note_id!=? AND b.note_id IN (SELECT id FROM notes)", (note_id, note_id)).fetchall()
    per = {}
    for other, kind, key in rows:
        per.setdefault(other, []).append((kind, key))
    titles = _note_titles(conn)
    out = []
    for other, hits in per.items():
        score, reasons, terms = 0.0, [], []
        for kind, key in hits:
            if kind == "term":
                terms.append(key)
            elif kind != "project":
                score += _RELATED_WEIGHT[kind]
                reasons.append(f"{_RELATED_LABEL[kind]} {key}")
        if len(terms) >= 2:
            score += min(len(terms), 4)
            reasons.append("핵심어 " + "·".join(terms[:3]))
        if score <= 0:
            continue
        if any(k == "project" for k, _ in hits):
            score += 0.5
        out.append({"id": other, "title": titles.get(other) or other, "score": round(score, 1), "reasons": reasons})
    out.sort(key=lambda r: (-r["score"], r["title"]))
    return out[:limit]


def get_wiki_note(note_id):
    """노트 한 건 + 이력 + 나가는 링크 + 백링크. 없으면 None."""
    sync_vault_if_changed()  # 볼트 md 를 직접 고친 것을 반영
    with KNOWLEDGE_LOCK:
        conn = _knowledge_conn()
        try:
            row = conn.execute("SELECT id, project, title, summary, tags, files, commit_hash, updated_at FROM notes WHERE id=?", (note_id,)).fetchone()
            if not row:
                return None
            titles = _note_titles(conn)
            revs = conn.execute("SELECT ts, summary FROM note_revisions WHERE note_id=? ORDER BY ts DESC LIMIT 30", (note_id,)).fetchall()
            outs = conn.execute("SELECT rel, dst FROM edges WHERE src=? AND (rel='링크' OR dst IN (SELECT id FROM notes))", (note_id,)).fetchall()
            backs = conn.execute("SELECT rel, src FROM edges WHERE dst=? AND src IN (SELECT id FROM notes)", (note_id,)).fetchall()
            related = _related(conn, note_id)
        finally:
            conn.close()
    def ref(rel, nid):
        return {"id": nid, "title": titles.get(nid) or nid, "rel": rel, "exists": nid in titles}
    return {
        "id": row[0], "project": row[1], "title": row[2], "summary": row[3], "tags": row[4], "files": row[5],
        "commit": row[6], "updated_at": row[7],
        "revisions": [{"ts": t, "summary": sm} for t, sm in revs],
        "links": [ref(r, d) for r, d in outs],
        "backlinks": [ref(r, s) for r, s in backs],
        "related": related,
    }


def list_wiki_tags():
    with KNOWLEDGE_LOCK:
        conn = _knowledge_conn()
        try:
            rows = [r[:2] for r in conn.execute("SELECT tags, project, title FROM notes").fetchall() if not _is_noise_note(r[2])]
        finally:
            conn.close()
    counts, projects = {}, {}
    with KNOWLEDGE_LOCK:
        conn = _knowledge_conn()
        try:
            index = dict(conn.execute("SELECT kind, COUNT(*) FROM note_index GROUP BY kind").fetchall())
        finally:
            conn.close()
    for tags, project in rows:
        for t in _split_tags(tags):
            counts[t] = counts.get(t, 0) + 1
        projects[project or "-"] = projects.get(project or "-", 0) + 1  # 프로젝트가 없는 노트는 "-" 폴더
    return {
        "tags": [{"tag": t, "count": c} for t, c in sorted(counts.items(), key=lambda kv: (-kv[1], kv[0]))],
        "projects": [{"project": p, "count": c} for p, c in sorted(projects.items(), key=lambda kv: (-kv[1], kv[0]))],
        "stats": {"notes": len(rows), "index": index},
    }


def export_wiki_note(note_id):
    """노트를 마크다운 파일로 씀 (<볼트>/<프로젝트>/<제목>--<id8>.md). 저장 위치가 없거나 쓸 수 없으면 조용히 건너뜀."""
    try:
        note = get_wiki_note(note_id)
        if not note:
            return None
        base = _vault_dir()
        folder = os.path.join(base, re.sub(r'[\\/:*?"<>|\r\n\t]+', " ", note["project"] or "").strip() or "_기타")
        os.makedirs(folder, exist_ok=True)
        stem = _wiki_stem(note["title"], note_id)
        def link(r):
            return f"- [[{_wiki_stem(r['title'], r['id'])}]] ({r['rel']})" if r["exists"] else f"- [[{r['title']}]] ({r['rel']}, 아직 없는 노트)"
        fm_list = lambda items: "[" + ", ".join(json.dumps(x, ensure_ascii=False) for x in items) + "]"
        stamp = lambda ms: datetime.datetime.fromtimestamp(ms / 1000).strftime("%Y-%m-%d %H:%M")
        lines = [
            "---", f"id: {note_id}", f"project: {json.dumps(note['project'] or '', ensure_ascii=False)}",
            f"tags: {fm_list(_split_tags(note['tags']))}", f"files: {fm_list([f.strip() for f in note['files'].split(',') if f.strip()])}",
            f"commit: {json.dumps(note['commit'] or '', ensure_ascii=False)}", f"updated: {stamp(note['updated_at'])}", "---",
            "# " + re.sub(r"\s+", " ", note["title"]).strip(), "", note["summary"], "",
            "## 링크", *([link(r) for r in note["links"]] or ["- 없음"]), "",
            "## 백링크", *([link(r) for r in note["backlinks"]] or ["- 없음"]), "",
            "## 관련 노트", *([f"- [[{_wiki_stem(r['title'], r['id'])}]] ({r['score']}점: {', '.join(r['reasons'])})" for r in note["related"]] or ["- 없음"]), "",
            "## 이력",
        ]
        for rev in note["revisions"]:
            lines += [f"### {stamp(rev['ts'])}", rev["summary"], ""]
        path = os.path.join(folder, stem + ".md")
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as fh:
            fh.write("\n".join(lines) + "\n")
        os.replace(tmp, path)
        for old in glob.glob(os.path.join(base, "*", f"*--{note_id[:8]}.md")):  # 제목·프로젝트가 바뀐 옛 파일 정리
            if os.path.abspath(old) != os.path.abspath(path):
                os.remove(old)
        return path
    except Exception:
        return None


def export_all_wiki():
    with KNOWLEDGE_LOCK:
        conn = _knowledge_conn()
        try:
            ids = [r[0] for r in conn.execute("SELECT id FROM notes").fetchall()]
        finally:
            conn.close()
    done = sum(1 for nid in ids if export_wiki_note(nid))
    return {"count": done, "total": len(ids), "path": _vault_dir()}


def _md_list(text, fallback):
    """앞머리의 목록 값: JSON(["a","b"]) 이나 옵시디언식([a, b] / a, b) 모두 읽음"""
    try:
        v = json.loads(text)
        if isinstance(v, list):
            return [str(x).strip() for x in v if str(x).strip()]
    except ValueError:
        pass
    return [x.strip().strip("\"'") for x in text.strip("[]").split(",") if x.strip().strip("\"'")] if text.strip() else fallback


def _md_parse(text, path, base):
    """볼트 md 한 장 → 노트 값. 앞머리(---)가 없는 글(옵시디언에서 직접 만든 노트)도 읽음."""
    fm, body = {}, text
    m = re.match(r"---\n(.*?)\n---\n?(.*)", text, re.S)
    if m:
        for line in m.group(1).splitlines():
            k, _, v = line.partition(":")
            fm[k.strip()] = v.strip()
        body = m.group(2)
    t = re.match(r"\s*# (.*?)\n", body + "\n")
    title = t.group(1).strip() if t else os.path.splitext(os.path.basename(path))[0]
    rest = body[t.end():] if t else body
    summary = re.split(r"\n## 링크\n", rest, maxsplit=1)[0].strip()
    rel = os.path.relpath(path, base)
    folder = os.path.dirname(rel)
    def one(key, default=""):
        v = fm.get(key, "")
        try:
            return json.loads(v) if v else default
        except ValueError:
            return v.strip("\"'")
    return {
        "id": fm.get("id") or "md_" + hashlib.sha1(rel.encode("utf-8")).hexdigest()[:12],
        "project": one("project", "") or ("" if folder in ("", "_기타") else folder),
        "title": title[:120], "summary": summary,
        "tags": ",".join(_md_list(fm.get("tags", ""), [])), "files": ",".join(_md_list(fm.get("files", ""), [])),
        "commit": one("commit", ""), "mtime": int(os.path.getmtime(path) * 1000),
    }


_VAULT_SIG = None


def sync_vault():
    """볼트의 .md 가 원본. 새 글은 노트로 넣고, 바뀐 글은 갱신(이력 남김)하며, 모든 글의 [[링크]] 를 다시 이음. DB 가 사라져도 볼트로 복구됨."""
    base = _vault_dir()
    added = updated = 0
    notes = []
    for path in glob.glob(os.path.join(base, "*", "*.md")):
        try:
            with open(path, encoding="utf-8") as f:
                notes.append(_md_parse(f.read(), path, base))
        except Exception:
            continue
    with KNOWLEDGE_LOCK:
        conn = _knowledge_conn()
        try:
            for n in notes:
                row = conn.execute("SELECT title, summary, tags, project, updated_at FROM notes WHERE id=?", (n["id"],)).fetchone()
                if row and (re.sub(r"\s+", " ", row[0] or "").strip(), (row[1] or "").strip(), row[2] or "", row[3] or "") == (n["title"], n["summary"], n["tags"], n["project"]):
                    continue
                if row and n["mtime"] <= (row[4] or 0):  # DB 가 더 새 것이면(파일을 쓰는 중인 글) 옛 파일로 덮지 않음
                    continue
                if row:
                    conn.execute("UPDATE notes SET title=?, summary=?, tags=?, project=?, files=?, updated_at=?, refined=0 WHERE id=?",
                                 (n["title"], n["summary"], n["tags"], n["project"], n["files"], n["mtime"], n["id"]))
                    updated += 1
                else:
                    conn.execute("INSERT INTO notes(id, session_id, project, title, summary, tags, files, commit_hash, updated_at) VALUES(?,?,?,?,?,?,?,?,?)",
                                 (n["id"], n["id"] if n["id"].startswith("sess_") else "", n["project"], n["title"], n["summary"], n["tags"], n["files"], n["commit"], n["mtime"]))
                    added += 1
                conn.execute("INSERT INTO note_revisions(note_id, ts, title, summary, tags, files, commit_hash) VALUES(?,?,?,?,?,?,?)",
                             (n["id"], n["mtime"], n["title"], n["summary"], n["tags"], n["files"], n["commit"]))
                _index_note(conn, n["id"], n["project"], n["title"], n["summary"], n["tags"], n["files"], n["commit"])
            names = {}
            for nid, title in conn.execute("SELECT id, title FROM notes").fetchall():
                for key in (nid, title, _wiki_stem(title, nid)):
                    names.setdefault(key, nid)
            for n in notes:
                conn.execute("DELETE FROM edges WHERE src=? AND rel='링크'", (n["id"],))
                for raw in dict.fromkeys(re.findall(r"\[\[([^\]\n]{1,120})\]\]", n["summary"])):
                    name = re.split(r"[|#]", raw, maxsplit=1)[0].strip()
                    dst = names.get(name, name)
                    if name and dst != n["id"]:
                        conn.execute("INSERT OR IGNORE INTO edges(src, rel, dst) VALUES(?,?,?)", (n["id"], "링크", dst))
            conn.commit()
        finally:
            conn.close()
    return added + updated


def sync_vault_if_changed():
    """볼트 글의 개수·수정 시각이 바뀐 때만 동기화 (AI·사용자가 md 를 직접 고친 것을 곧바로 반영)"""
    global _VAULT_SIG
    base = _vault_dir()
    try:
        sig = tuple(sorted((f, os.path.getmtime(f)) for f in glob.glob(os.path.join(base, "*", "*.md"))))
    except OSError:
        return 0
    if sig == _VAULT_SIG:
        return 0
    _VAULT_SIG = sig
    return sync_vault()


import_vault = sync_vault  # 예전 이름


def write_wiki_note(title, body, project="", tags=""):
    """AI 가 위키에 글을 씀: 볼트에 md 로 저장하고 동기화. 같은 프로젝트의 같은 제목이면 그 글을 덮어씀(이전 내용은 이력에 남음). 삭제는 하지 않음."""
    title, body = re.sub(r"\s+", " ", str(title or "")).strip()[:120], str(body or "").strip()[:20000]
    project, tags = str(project or "").strip(), str(tags or "").strip()
    if not title or not body:
        raise ValueError("제목과 본문이 필요합니다")
    sync_vault_if_changed()
    with KNOWLEDGE_LOCK:
        conn = _knowledge_conn()
        try:
            row = conn.execute("SELECT id FROM notes WHERE title=? AND project=?", (title, project)).fetchone()
        finally:
            conn.close()
    nid = row[0] if row else uuid.uuid4().hex[:12]
    folder = os.path.join(_vault_dir(), re.sub(r'[\\/:*?"<>|\r\n\t]+', " ", project).strip() or "_기타")
    os.makedirs(folder, exist_ok=True)
    for old in glob.glob(os.path.join(_vault_dir(), "*", f"*--{nid[:8]}.md")):  # 같은 글의 예전 파일 위치
        os.replace(old, os.path.join(folder, os.path.basename(old))) if os.path.dirname(old) != folder else None
    path = os.path.join(folder, _wiki_stem(title, nid) + ".md")
    tag_list = [t.strip() for t in re.split(r"[,\s]+", tags) if t.strip()]
    stamp = datetime.datetime.now().strftime("%Y-%m-%d %H:%M")
    lines = ["---", f"id: {nid}", f"project: {json.dumps(project, ensure_ascii=False)}",
             "tags: [" + ", ".join(json.dumps(t, ensure_ascii=False) for t in tag_list) + "]", "files: []", 'commit: ""', f"updated: {stamp}", "---",
             f"# {title}", "", body, ""]
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as fh:
        fh.write("\n".join(lines))
    os.replace(tmp, path)
    sync_vault()
    return nid, path


def backup_vault():
    """볼트를 git 저장소로 두고 변경분을 커밋. 원격(origin)이 있으면 푸시도 시도. DB 사본도 함께 보관."""
    base = _vault_dir()
    if not os.path.isdir(base):
        return
    run = lambda *a: subprocess.run(["git", "-c", "safe.directory=*", "-C", base, *a], capture_output=True, text=True, timeout=120)
    if not os.path.isdir(os.path.join(base, ".git")):
        run("init")
    if os.path.exists(KNOWLEDGE_DB):
        os.makedirs(os.path.join(base, "_db"), exist_ok=True)
        try:
            src = sqlite3.connect(KNOWLEDGE_DB)
            dst = sqlite3.connect(os.path.join(base, "_db", "knowledge.db"))
            src.backup(dst)
            dst.close()
            src.close()
        except Exception:
            pass
    run("add", "-A")
    run("-c", "user.name=mbta", "-c", "user.email=mbta@localhost", "commit", "-m", "위키 볼트 자동 백업 " + time.strftime("%Y-%m-%d %H:%M"))
    if run("remote").stdout.strip():
        run("push")


def _vault_backup_loop():
    last_backup = 0.0
    while True:
        try:
            sync_vault_if_changed()
            if time.time() - last_backup >= 6 * 3600:
                backup_vault()
                last_backup = time.time()
        except Exception:
            pass
        time.sleep(60)


def _query_tokens(query):
    toks = []
    for t in re.split(r"[\s,]+", re.sub(r"[^\w가-힣\s,]", " ", (query or "").lower())):
        if len(t) > 2:
            t = _PARTICLES.sub("", t) or t
        if len(t) >= 2 and t not in toks:
            toks.append(t)
    return toks[:8]


def search_knowledge(query, limit=3, tag="", project="", exclude="", min_score=0, prefer=""):
    """부분 문자열 검색(한국어 조사 때문에 단어 일치로는 못 찾음). '#태그' 로 시작하면 태그 필터.
    min_score>0 이면 RAG 용: 노트 대부분에 나오는 흔한 단어는 빼고, 점수가 모자란 노트는 돌려주지 않음."""
    sync_vault_if_changed()  # 볼트 md 를 직접 고친 것을 반영
    query = (query or "").strip()
    if query.startswith("#") and not tag:
        head, _, query = query[1:].partition(" ")
        tag, query = head, query.strip()
    tokens = _query_tokens(query) or ([query.lower()] if len(query) == 1 else [])
    with KNOWLEDGE_LOCK:
        conn = _knowledge_conn()
        try:
            rows = conn.execute("SELECT id, project, title, summary, tags, files, updated_at FROM notes").fetchall()
        finally:
            conn.close()
    if min_score and tokens and len(rows) >= 10:
        text = [f"{r[2]} {r[3]} {r[4]} {r[5]}".lower() for r in rows]
        tokens = [t for t in tokens if sum(t in x for x in text) <= 0.4 * len(rows)]
        if not tokens:
            return []
    scored = []
    for r in rows:
        if r[0] == exclude or _is_noise_note(r[2]) or (project and (r[1] or "-") != project):
            continue
        if tag and tag.lstrip("#").lower() not in [t.lower() for t in _split_tags(r[4])]:
            continue
        score = 0
        for t in tokens:
            score += 3 * (t in (r[2] or "").lower()) + 2 * (t in (r[4] or "").lower()) + (t in (r[3] or "").lower()) + (t in (r[5] or "").lower())
        if tokens and score == 0:
            continue
        if prefer and (r[1] or "") == prefer and score:
            score += 1
        if score < min_score:
            continue
        scored.append((score, r[6], r))
    scored.sort(key=lambda x: (x[0], x[1]), reverse=True)
    return [
        {"session_id": r[0], "project": r[1], "title": r[2], "summary": r[3], "tags": r[4], "files": r[5], "updated_at": r[6]}
        for _, _, r in scored[:limit]
    ]


LLM_WIKI_DIR = os.environ.get("MBTA_LLM_WIKI") or os.path.expanduser("~/storage/shared/MbtA-Vault/llm-wiki/wiki")
_LLM_WIKI_ROOT = os.path.dirname(LLM_WIKI_DIR)
_LLM_WIKI_RUN_LOCK = threading.Lock()
_LLM_WIKI_RUNNING = False


def _llm_wiki_config():
    cfg_path = os.path.join(_LLM_WIKI_ROOT, ".wiki_config.json")
    cfg = {"model": "claude-haiku"}
    if os.path.exists(cfg_path):
        try:
            d = json.load(open(cfg_path, encoding="utf-8"))
            if isinstance(d, dict):
                cfg.update(d)
        except Exception:
            pass
    if cfg.get("model") not in ("claude-haiku", "gemini-hydrogen", "chatgpt-default"):
        cfg["model"] = "claude-haiku"
    return cfg


def save_llm_wiki_config(model="claude-haiku", openai_api_key="", openai_endpoint="", openai_model=""):
    if model not in ("claude-haiku", "gemini-hydrogen", "chatgpt-default"):
        model = "claude-haiku"
    cfg = _llm_wiki_config()
    cfg["model"] = model
    if openai_api_key:
        cfg["openai_api_key"] = openai_api_key
    if openai_endpoint:
        cfg["openai_endpoint"] = openai_endpoint
    if openai_model:
        cfg["openai_model"] = openai_model
    os.makedirs(_LLM_WIKI_ROOT, exist_ok=True)
    cfg_path = os.path.join(_LLM_WIKI_ROOT, ".wiki_config.json")
    with open(cfg_path, "w", encoding="utf-8") as f:
        json.dump(cfg, f, ensure_ascii=False, indent=2)
    return {"ok": True, "model": model}


def llm_wiki_status():
    """카파시 LLM Wiki 현재 상태(문서 수·마지막 정리 시각·모델·index.md·log.md·실행 로그) 반환."""
    doc_count = 0
    latest_mtime = 0.0
    if os.path.isdir(LLM_WIKI_DIR):
        for root, _, files in os.walk(LLM_WIKI_DIR):
            for fn in files:
                if fn.endswith(".md"):
                    full = os.path.join(root, fn)
                    try:
                        mt = os.path.getmtime(full)
                        if mt > latest_mtime:
                            latest_mtime = mt
                    except Exception:
                        pass
                    if fn not in ("index.md", "log.md"):
                        doc_count += 1
    stamp = os.path.join(_LLM_WIKI_ROOT, ".last_daily_run")
    last_ts = 0.0
    if os.path.exists(stamp):
        try:
            last_ts = float(open(stamp).read().strip() or "0")
        except Exception:
            last_ts = 0.0
    best_ts = max(last_ts, latest_mtime)
    last_run = datetime.datetime.fromtimestamp(best_ts).strftime("%m-%d %H:%M") if best_ts > 0 else "기록 없음"

    def _read_tail(path, max_chars=2500):
        try:
            with open(path, encoding="utf-8", errors="ignore") as f:
                txt = f.read().strip()
            return txt[-max_chars:] if len(txt) > max_chars else txt
        except Exception:
            return ""

    index_md = _read_tail(os.path.join(LLM_WIKI_DIR, "index.md"), 2500)
    log_md = _read_tail(os.path.join(LLM_WIKI_DIR, "log.md"), 2000)
    daily_log_path = os.path.expanduser("~/tools/llm-wiki-daily.log")
    daily_log = ""
    try:
        with open(daily_log_path, encoding="utf-8", errors="ignore") as f:
            daily_log = "\n".join(f.read().splitlines()[-12:])
    except Exception:
        pass
    return {
        "ok": True,
        "doc_count": doc_count,
        "last_run": last_run,
        "running": _LLM_WIKI_RUNNING,
        "model": _llm_wiki_config().get("model", "claude-haiku"),
        "index_md": index_md,
        "log_md": log_md,
        "daily_log": daily_log,
    }


def trigger_llm_wiki_run(force=False):
    """~/tools/llm-wiki-daily.sh를 백그라운드로 즉시 1회 실행."""
    global _LLM_WIKI_RUNNING
    script = os.path.expanduser("~/tools/llm-wiki-daily.sh")
    if not os.path.isfile(script):
        return {"ok": False, "error": "llm-wiki-daily.sh 없음"}
    with _LLM_WIKI_RUN_LOCK:
        if _LLM_WIKI_RUNNING:
            return {"ok": True, "started": False, "running": True}
        _LLM_WIKI_RUNNING = True

    def _worker():
        global _LLM_WIKI_RUNNING
        try:
            stamp = os.path.join(_LLM_WIKI_ROOT, ".last_daily_run")
            with open(stamp, "w") as f:
                f.write(str(int(time.time())))
            cmd = ["bash", script, "--force"] if force else ["bash", script]
            subprocess.run(cmd, timeout=300, check=False)
        except Exception as e:
            sys.stderr.write(f"[MbtA-Bridge] llm-wiki manual run err: {e}\n")
        finally:
            with _LLM_WIKI_RUN_LOCK:
                _LLM_WIKI_RUNNING = False

    threading.Thread(target=_worker, daemon=True).start()
    return {"ok": True, "started": True, "running": True}


def build_llm_wiki_graph():
    """카파시 LLM Wiki의 마크다운 문서와 [[양방향 링크]]를 force-graph JSON으로 변환."""
    if not os.path.isdir(LLM_WIKI_DIR):
        return {"nodes": [], "links": []}
    docs = {}       # rel -> {title, group, text}
    by_stem = {}    # stem.lower() -> rel
    for root, _, files in os.walk(LLM_WIKI_DIR):
        for fn in sorted(files):
            if not fn.endswith(".md") or fn == "log.md":
                continue
            full = os.path.join(root, fn)
            rel = os.path.relpath(full, LLM_WIKI_DIR).replace("\\", "/")
            stem = os.path.splitext(fn)[0]
            group = os.path.dirname(rel) or "root"
            try:
                text = open(full, encoding="utf-8", errors="ignore").read()
            except Exception:
                text = ""
            first = next((ln.strip().lstrip("# ").strip() for ln in text.splitlines() if ln.strip()), stem)
            docs[rel] = {"title": (first or stem)[:40], "group": group, "text": text}
            by_stem[stem.lower()] = rel

    links = []
    seen_pairs = set()
    degree = {r: 0 for r in docs}
    for src, info in docs.items():
        for raw_target in re.findall(r"\[\[([^\]|#]+)", info["text"]):
            tkey = raw_target.strip().lower()
            dst = by_stem.get(tkey)
            if dst and dst != src:
                pair = tuple(sorted((src, dst)))
                if pair not in seen_pairs:
                    seen_pairs.add(pair)
                    links.append({"source": src, "target": dst, "score": 5, "rel": "링크"})
                    degree[src] += 1
                    degree[dst] += 1

    nodes = [
        {"id": rel, "title": info["title"], "project": info["group"], "degree": degree[rel], "center": rel == "index.md"}
        for rel, info in docs.items()
    ]
    return {"nodes": nodes, "links": links}


def read_llm_wiki_doc(rel_path):
    """LLM_WIKI_DIR 내부 마크다운 문서 1건 안전하게 읽기."""
    clean = (rel_path or "").strip().lstrip("/")
    if not clean:
        return {"ok": False, "error": "경로 없음"}
    base = os.path.realpath(LLM_WIKI_DIR)
    target = os.path.realpath(os.path.join(base, clean))
    if not (target == base or target.startswith(base + os.sep)) or not os.path.isfile(target):
        return {"ok": False, "error": "문서를 찾을 수 없음"}
    try:
        text = open(target, encoding="utf-8", errors="ignore").read()
        first = next((ln.strip().lstrip("# ").strip() for ln in text.splitlines() if ln.strip()), os.path.basename(target))
        return {"ok": True, "path": clean, "title": first, "content": text}
    except Exception as e:
        return {"ok": False, "error": str(e)}


def search_llm_wiki(query, project="", limit=3):
    """카파시 LLM Wiki(~/storage/shared/MbtA-Vault/llm-wiki/wiki/) 우선 검색. 기존 knowledge.db보다 최신 컴파일 문서를 우선 반환."""
    if not os.path.isdir(LLM_WIKI_DIR):
        return []
    toks = [t.lower() for t in re.findall(r"[0-9a-zA-Z가-힣_.-]{2,}", query or "") if t]
    if not toks and not project:
        return []
    hits = []
    try:
        for root, _, files in os.walk(LLM_WIKI_DIR):
            for fn in files:
                if not fn.endswith(".md") or fn == "log.md":
                    continue
                full = os.path.join(root, fn)
                rel = os.path.relpath(full, LLM_WIKI_DIR)
                try:
                    with open(full, encoding="utf-8", errors="ignore") as f:
                        text = f.read()
                except Exception:
                    continue
                low = text.lower()
                stem = os.path.splitext(fn)[0].lower()
                score = 0
                if project and stem == project.lower():
                    score += 3
                for t in toks:
                    if t in stem:
                        score += 4
                    elif t in low:
                        score += 2
                if fn == "index.md" and score > 0:
                    score = max(1, score - 2)
                if score < 2:
                    continue
                # Extract first matching lines or top summary
                lines = [ln.strip() for ln in text.splitlines() if ln.strip()]
                title = lines[0].lstrip("# ") if lines else stem
                matched = [ln for ln in lines[1:] if any(t in ln.lower() for t in toks)]
                snippet = " / ".join((matched or lines[1:])[:4])[:300]
                hits.append((score, rel, title, snippet, full))
    except Exception:
        return []
    hits.sort(key=lambda x: (-x[0], x[1]))
    return [{"score": s, "rel": rel, "title": title, "snippet": snip, "path": full} for s, rel, title, snip, full in hits[:limit]]


def _append_llm_raw(title, summary, project="", files=None, tags=""):
    """카파시 LLM Wiki의 불변 원본(raw/daily/YYYY-MM-DD.md)에 새 작업 기록 추가."""
    t = (title or "").strip()
    s = (summary or "").strip()
    if not t or not s or _is_noise_note(t):
        return
    raw_dir = os.path.join(_LLM_WIKI_ROOT, "raw", "daily")
    os.makedirs(raw_dir, exist_ok=True)
    now_dt = datetime.datetime.now()
    fpath = os.path.join(raw_dir, f"{now_dt.strftime('%Y-%m-%d')}.md")
    proj = (project or "general").strip() or "general"
    files_str = ", ".join(files) if isinstance(files, list) else str(files or "")
    try:
        with KNOWLEDGE_LOCK:
            new_file = not os.path.exists(fpath)
            with open(fpath, "a", encoding="utf-8") as f:
                if new_file:
                    f.write(f"# Daily Raw Snapshot ({now_dt.strftime('%Y-%m-%d')})\n\n")
                f.write(f"## [{now_dt.strftime('%Y-%m-%d %H:%M')}] [{proj}] {t[:90]}\n")
                if tags:
                    f.write(f"- 태그: {tags}\n")
                if files_str:
                    f.write(f"- 파일: {files_str}\n")
                f.write(f"- 요약: {s[:800]}\n\n")
    except Exception as e:
        sys.stderr.write(f"[MbtA-Bridge] append llm raw err: {e}\n")


def write_llm_wiki_doc(title, body, project="", tags=""):
    """카파시 LLM Wiki(wiki/projects/ 또는 wiki/concepts/)에 문서 작성·병합 후 index.md·log.md 갱신."""
    title = (title or "").strip()[:120]
    body = (body or "").strip()
    if not title or not body:
        raise ValueError("title 과 body 는 비어 있을 수 없습니다.")
    proj = (project or "").strip()
    tags_str = (tags or "").strip()
    sub = "projects" if proj else "concepts"
    target_dir = os.path.join(LLM_WIKI_DIR, sub)
    os.makedirs(target_dir, exist_ok=True)
    stem_src = proj if proj else title
    slug = re.sub(r"[^\w가-힣-]+", "-", stem_src).strip("-")[:60] or "note"
    fpath = os.path.join(target_dir, f"{slug}.md")
    rel = f"{sub}/{slug}.md"
    today = datetime.datetime.now().strftime("%Y-%m-%d")

    with KNOWLEDGE_LOCK:
        if os.path.exists(fpath):
            with open(fpath, "a", encoding="utf-8") as f:
                f.write(f"\n## [{today}] {title}\n")
                if tags_str:
                    f.write(f"- 태그: {tags_str}\n")
                f.write(f"{body}\n")
        else:
            lines = [f"# {title}", ""]
            if proj:
                lines.append(f"- **프로젝트**: `{proj}`")
            if tags_str:
                lines.append(f"- **태그**: {tags_str}")
            lines += ["- **관련 문서**: [[workflow-and-rules]]", "", body, "", "## 변경 이력", f"- `{today}`: 최초 작성.", ""]
            with open(fpath, "w", encoding="utf-8") as f:
                f.write("\n".join(lines))

        # index.md 동기화 (없을 때만 한 줄 추가)
        idx_path = os.path.join(LLM_WIKI_DIR, "index.md")
        try:
            idx_txt = open(idx_path, encoding="utf-8").read() if os.path.exists(idx_path) else "# LLM Wiki Index\n\n"
            if f"[[{slug}]]" not in idx_txt:
                one_line = re.sub(r"\s+", " ", body).strip()[:80]
                with open(idx_path, "a", encoding="utf-8") as f:
                    f.write(f"\n- [[{slug}]] — {title}: {one_line}\n")
        except Exception:
            pass

        # log.md 기록
        log_path = os.path.join(LLM_WIKI_DIR, "log.md")
        try:
            old_log = open(log_path, encoding="utf-8").read() if os.path.exists(log_path) else "# LLM Wiki Change Log\n"
            entry = f"- **{today} (Write: `{rel}`)**: {title}\n"
            if old_log.startswith("# "):
                first_nl = old_log.find("\n")
                new_log = old_log[:first_nl + 1] + "\n" + entry + old_log[first_nl + 1:].lstrip("\n")
            else:
                new_log = "# LLM Wiki Change Log\n\n" + entry + old_log
            with open(log_path, "w", encoding="utf-8") as f:
                f.write(new_log)
        except Exception:
            pass
    return rel, fpath


def search_llm_wiki_compat(query, limit=5, project=""):
    """기존 /knowledge/search 응답 호환 형식으로 카파시 LLM Wiki 검색."""
    hits = search_llm_wiki(query, project=project, limit=limit)
    out = []
    for h in hits:
        try:
            mt = int(os.path.getmtime(h["path"]) * 1000)
        except Exception:
            mt = 0
        grp = os.path.dirname(h["rel"]) or "wiki"
        out.append({
            "session_id": h["rel"],
            "project": grp,
            "title": h["title"],
            "summary": h["snippet"],
            "tags": "",
            "files": h["rel"],
            "updated_at": mt,
        })
    return out


def get_llm_wiki_note_compat(doc_id):
    """기존 /knowledge/note 응답 호환 형식으로 카파시 LLM Wiki 단일 문서 + 링크·백링크 반환."""
    res = read_llm_wiki_doc(doc_id)
    if not res.get("ok"):
        # stem 이름으로 들어온 경우 탐색
        want = (doc_id or "").strip().lower()
        if want and os.path.isdir(LLM_WIKI_DIR):
            for root, _, files in os.walk(LLM_WIKI_DIR):
                for fn in files:
                    if fn.endswith(".md") and os.path.splitext(fn)[0].lower() == want:
                        rel = os.path.relpath(os.path.join(root, fn), LLM_WIKI_DIR).replace("\\", "/")
                        res = read_llm_wiki_doc(rel)
                        break
    if not res.get("ok"):
        return None
    rel = res["path"]
    g = build_llm_wiki_graph()
    titles = {n["id"]: n["title"] for n in g["nodes"]}
    links, backlinks = [], []
    for lk in g["links"]:
        if lk["source"] == rel:
            links.append({"id": lk["target"], "title": titles.get(lk["target"], lk["target"]), "rel": lk["rel"], "exists": True})
        elif lk["target"] == rel:
            backlinks.append({"id": lk["source"], "title": titles.get(lk["source"], lk["source"]), "rel": lk["rel"], "exists": True})
    full = os.path.join(LLM_WIKI_DIR, rel)
    mt = int(os.path.getmtime(full) * 1000) if os.path.exists(full) else 0
    return {
        "id": rel,
        "project": os.path.dirname(rel) or "wiki",
        "title": res["title"],
        "summary": res["content"],
        "tags": "",
        "files": rel,
        "updated_at": mt,
        "links": links,
        "backlinks": backlinks,
        "related": [],
        "revisions": [],
    }


def wiki_context(query, project="", exclude="", limit=3, max_chars=1400, min_score=2, strict=False):
    """AI 요청 앞에 붙일 카파시 LLM Wiki 참고 글 (구 knowledge.db 의존성 제거)."""
    if strict and len(re.sub(r"\s+", "", query or "")) < 6:
        return ""
    llm_hits = search_llm_wiki(query, project=project, limit=limit)
    if not llm_hits:
        return ""
    lines = ["[카파시 LLM 위키 (최신 컴파일 문서 · 참고용, 지금 지시가 우선)]"]
    for lh in llm_hits:
        lines.append(f"- {lh['title'][:60]} ({lh['rel']}): {lh['snippet']}")
    return "\n".join(lines)[:max_chars]


def _graph_links(conn, titles, limit, center=""):
    """그래프에 그릴 노트 사이 연결 (a, b, 점수, 이름). 중심이 있으면 그 노트의 이웃, 없으면 최근 노트 60개 사이의 강한 연결(관련 3점 이상·링크·전달)."""
    pairs = {}
    def put(a, b, score, label):
        key = frozenset((a, b))
        if len(key) == 2 and (key not in pairs or pairs[key][0] < score):
            pairs[key] = (score, a, b, label)
    if center:
        for src, rel, dst in conn.execute("SELECT src, rel, dst FROM edges WHERE src=? OR dst=?", (center, center)).fetchall():
            if src in titles and dst in titles:
                put(src, dst, 99, rel)
        for r in _related(conn, center, 6):
            put(center, r["id"], r["score"], f"관련 {r['score']}")
            for r2 in _related(conn, r["id"], 2):
                if r2["id"] != center:
                    put(r["id"], r2["id"], r2["score"], f"관련 {r2['score']}")
    else:
        recent = [i for (i,) in conn.execute("SELECT id FROM notes ORDER BY updated_at DESC LIMIT 60").fetchall() if not _is_noise_note(titles.get(i))]
        ids = set(recent)
        for nid in recent:
            for r in _related(conn, nid, 4):
                if r["id"] in ids and r["score"] >= 3:
                    put(nid, r["id"], r["score"], f"관련 {r['score']}")
        for src, rel, dst in conn.execute("SELECT src, rel, dst FROM edges WHERE rel IN ('링크','전달')").fetchall():
            if src in ids and dst in ids:
                put(src, dst, 99, rel)
    return sorted(pairs.values(), key=lambda x: -x[0])[:limit]


def build_knowledge_graph(limit=40, center=""):
    """그래프 뷰용 데이터: 노드(id·제목·프로젝트·연결 수)와 링크(점수·이름). 앱이 힘 기반 배치로 그림."""
    sync_vault_if_changed()  # 볼트 md 를 직접 고친 것을 반영
    with KNOWLEDGE_LOCK:
        conn = _knowledge_conn()
        try:
            titles = _note_titles(conn)
            projects = dict(conn.execute("SELECT id, project FROM notes").fetchall())
            center = center if center in titles else ""
            links = _graph_links(conn, titles, limit, center)
        finally:
            conn.close()
    degree = {}
    for _, a, b, _ in links:
        degree[a] = degree.get(a, 0) + 1
        degree[b] = degree.get(b, 0) + 1
    ids = list(degree) + ([center] if center and center not in degree else [])
    return {
        "nodes": [{"id": n, "title": re.sub(r"\s+", " ", titles.get(n) or n)[:40], "project": projects.get(n) or "-",
                   "degree": degree.get(n, 0), "center": n == center} for n in ids],
        "links": [{"source": a, "target": b, "score": sc, "rel": label} for sc, a, b, label in links],
    }


WIKI_MCP_SERVER = "mbta_wiki"

# 오케 서브(no_ship)는 커밋·푸시·빌드를 못 함: 여럿이 동시에 하면 로그가 꼬이므로 메인만 함
NO_SHIP_RULE = ("[오케 서브 규칙] 너는 오케스트레이션의 서브다. git commit·push, gh workflow·release, gradle 빌드, APK 만들기는 하지 마라. "
                "파일 수정까지만 하고, 커밋·빌드가 필요하면 결과 보고에 적어 메인에게 넘겨라.")
NO_SHIP_TOOLS = ["Bash(git commit:*)", "Bash(git push:*)", "Bash(git tag:*)", "Bash(gh workflow:*)", "Bash(gh release:*)",
                 "Bash(gradle:*)", "Bash(./gradlew:*)", "Bash(gradlew:*)"]
WIKI_MCP_TOOLS = [
    {
        "name": "wiki_search",
        "description": "카파시 LLM Wiki(~/storage/shared/MbtA-Vault/llm-wiki/wiki/)를 검색한다. 과거 작업·결정·원인을 알아야 답할 수 있을 때만 쓰고, 아니면 쓰지 마라. 결과의 id 로 wiki_read 를 부를 수 있다.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "query": {"type": "string", "description": "검색어 (파일 이름·기능 이름·증상 등)"},
                "project": {"type": "string", "description": "프로젝트(폴더) 이름으로 좁힐 때만"},
            },
            "required": ["query"],
        },
        "annotations": {"readOnlyHint": True},
    },
    {
        "name": "wiki_read",
        "description": "위키 노트 한 건의 전문(요약·링크·백링크·관련 노트·최근 이력)을 읽는다. wiki_search 결과의 id 를 쓴다.",
        "inputSchema": {"type": "object", "properties": {"id": {"type": "string", "description": "노트 id"}}, "required": ["id"]},
        "annotations": {"readOnlyHint": True},
    },
    {
        "name": "wiki_write",
        "description": "위키(옵시디언 볼트)에 노트를 쓴다. 배운 것·결정·요약을 남길 때 쓰고, 다른 노트와 이어질 때는 본문에 [[노트 제목]] 으로 링크한다. 같은 프로젝트에 같은 제목이 있으면 그 노트를 덮어쓰고 이전 내용은 이력에 남는다. 삭제는 못 한다.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "title": {"type": "string", "description": "노트 제목"},
                "body": {"type": "string", "description": "본문 (마크다운, [[링크]] 가능)"},
                "project": {"type": "string", "description": "프로젝트(폴더) 이름. 모르면 비움"},
                "tags": {"type": "string", "description": "태그, 쉼표로 구분 (선택)"},
            },
            "required": ["title", "body"],
        },
    },
]


def format_wiki_search(results):
    if not results:
        return "일치하는 기록이 없습니다."
    lines = []
    for i, r in enumerate(results, 1):
        day = datetime.datetime.fromtimestamp((r["updated_at"] or 0) / 1000).strftime("%m-%d")
        title = re.sub(r"\s+", " ", r["title"]).strip()[:80]
        lines.append(f"{i}. [{r['session_id']}] {title} ({r['project'] or '-'} {day})")
        lines.append("   " + re.sub(r"\s+", " ", r["summary"]).strip()[:260])
        extra = [x for x in (f"태그: {r['tags']}" if r["tags"] else "", f"파일: {r['files'][:100]}" if r["files"] else "") if x]
        if extra:
            lines.append("   " + " · ".join(extra))
    return "\n".join(lines)


def format_wiki_note(note):
    if not note:
        return "노트를 찾을 수 없습니다."
    day = lambda ms: datetime.datetime.fromtimestamp((ms or 0) / 1000).strftime("%Y-%m-%d %H:%M")
    refs = lambda items: ", ".join(f"[{r['id']}] {re.sub(chr(10), ' ', r['title'])[:40]}" for r in items) or "없음"
    lines = [f"# {re.sub(chr(10), ' ', note['title'])}", f"프로젝트: {note['project'] or '-'} · 수정: {day(note['updated_at'])}"]
    if note["tags"]:
        lines.append(f"태그: {note['tags']}")
    if note["files"]:
        lines.append(f"파일: {note['files']}")
    lines += ["", note["summary"], "", f"링크: {refs(note['links'])}", f"백링크: {refs(note['backlinks'])}",
              "관련 노트: " + (", ".join(f"[{r['id']}] {r['title'][:40]} ({r['score']}점)" for r in note["related"]) or "없음")]
    older = note["revisions"][1:4]
    if older:
        lines += ["", "이전 이력:"] + [f"- {day(r['ts'])}: {re.sub(chr(10), ' ', r['summary'])[:160]}" for r in older]
    return "\n".join(lines)


def _wiki_mcp_call(name, args):
    if name == "wiki_search":
        query = str(args.get("query") or "").strip()
        if not query:
            return "검색어가 비어 있습니다."
        proj = str(args.get("project") or "").strip()
        return format_wiki_search(search_llm_wiki_compat(query, limit=5, project=proj))
    if name == "wiki_read":
        return format_wiki_note(get_llm_wiki_note_compat(str(args.get("id") or "").strip()))
    if name == "wiki_write":
        nid, path = write_llm_wiki_doc(args.get("title"), args.get("body"), args.get("project"), args.get("tags"))
        return f"카파시 위키에 저장했습니다. id: {nid} · 파일: {path}"
    raise KeyError(name)


def wiki_mcp_handle(msg):
    """MCP(JSON-RPC 2.0) 요청 하나를 처리해 응답을 돌려줌. 알림이면 None"""
    method, mid, params = msg.get("method", ""), msg.get("id"), msg.get("params") or {}
    if mid is None:
        return None  # notifications/initialized 등은 응답하지 않음
    def ok(result):
        return {"jsonrpc": "2.0", "id": mid, "result": result}
    def err(code, text):
        return {"jsonrpc": "2.0", "id": mid, "error": {"code": code, "message": text}}
    if method == "initialize":
        return ok({"protocolVersion": params.get("protocolVersion") or "2024-11-05", "capabilities": {"tools": {}},
                   "serverInfo": {"name": WIKI_MCP_SERVER, "version": "1"}})
    if method == "ping":
        return ok({})
    if method == "tools/list":
        return ok({"tools": WIKI_MCP_TOOLS})
    if method == "tools/call":
        try:
            text, is_error = _wiki_mcp_call(params.get("name", ""), params.get("arguments") or {}), False
        except KeyError:
            return err(-32602, f"알 수 없는 도구: {params.get('name')}")
        except Exception as e:
            text, is_error = f"위키를 읽지 못했습니다: {e}", True
        return ok({"content": [{"type": "text", "text": text}], "isError": is_error})
    return err(-32601, f"지원하지 않는 메서드: {method}")


def wiki_mcp_main():
    """CLI(Claude Code 등)가 자식 프로세스로 띄우는 stdio MCP 서버. 한 줄에 JSON 하나씩 주고받음. stdout 은 프로토콜 전용"""
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            resp = wiki_mcp_handle(json.loads(line))
        except Exception as e:
            resp = {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": f"요청을 읽지 못했습니다: {e}"}}
        if resp is not None:
            sys.stdout.write(json.dumps(resp, ensure_ascii=False) + "\n")
            sys.stdout.flush()


def wiki_guide():
    """AI 에게 위키(볼트) 위치와 쓰는 법을 알려 주는 짧은 안내. '이 앱의 위키' 라고만 해도 어디인지 알게 함"""
    return (f"[위키 안내] 이 사용자의 위키는 옵시디언 볼트 `{_vault_dir()}` 이다 (폴더=프로젝트, 노트=.md, 연결은 [[노트 제목]]). "
            "이 앱·이전 작업·결정이 궁금하면 wiki_search → wiki_read 로 찾고, 남길 만한 것은 wiki_write 로 쓴다. 노트를 지우거나 볼트 밖을 건드리지 마라.")


def wiki_mcp_config():
    """claude --mcp-config 에 넘길 JSON. 이 파일을 --wiki-mcp 로 다시 실행하는 서버 하나"""
    return json.dumps({"mcpServers": {WIKI_MCP_SERVER: {"command": sys.executable, "args": [os.path.abspath(__file__), "--wiki-mcp"]}}})


def _call_free_api(prompt, model, api_key, endpoint_url, kind):
    import urllib.request
    if kind == "GEMINI_API" or "generativelanguage.googleapis.com" in (endpoint_url or ""):
        m = model or "gemini-2.5-flash"
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{m}:generateContent?key={api_key}"
        body = json.dumps({"contents": [{"parts": [{"text": prompt}]}]}).encode("utf-8")
        req = urllib.request.Request(url, data=body, headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(req, timeout=45) as resp:
            res = json.loads(resp.read().decode("utf-8"))
        return res["candidates"][0]["content"]["parts"][0]["text"].strip()
    base = (endpoint_url or "https://api.openai.com/v1").rstrip("/")
    if not base.endswith("/chat/completions"):
        base += "/chat/completions"
    body = json.dumps({"model": model or "llama-3.3-70b-versatile", "messages": [{"role": "user", "content": prompt}]}).encode("utf-8")
    req = urllib.request.Request(base, data=body, headers={"Content-Type": "application/json", "Authorization": f"Bearer {api_key}"}, method="POST")
    with urllib.request.urlopen(req, timeout=45) as resp:
        res = json.loads(resp.read().decode("utf-8"))
    return res["choices"][0]["message"]["content"].strip()


def refine_knowledge_async(limit=5, model="", api_key="", endpoint_url="", kind=""):
    def _worker():
        with KNOWLEDGE_LOCK:
            conn = _knowledge_conn()
            try:
                rows = conn.execute("SELECT id, title, summary, files FROM notes WHERE refined=0 ORDER BY updated_at DESC LIMIT ?", (limit,)).fetchall()
            finally:
                conn.close()
        for nid, title, summary, files in rows:
            prompt = (
                "다음 작업 기록을 3줄 이내 핵심 요약과 쉼표로 구분된 태그(예: 배터리, 핸드오프, UI)로만 정리해 주세요.\n"
                "형식:\n요약: <3줄 이내>\n태그: <태그1, 태그2>\n\n"
                f"제목: {title}\n파일: {files}\n내용:\n{summary}"
            )
            out = ""
            if api_key:
                try:
                    out = _call_free_api(prompt, model, api_key, endpoint_url, kind)
                except Exception:
                    out = ""
            if not out:
                refine_model = normalize_agy_model(model) if model else os.environ.get("MBTA_REFINE_MODEL", "")
                cmd = ["agy", "-p", prompt, "--output-format", "text"]
                if refine_model:
                    cmd.extend(["--model", refine_model])
                proc = run_cli(cmd, timeout=60)
                if proc.returncode != 0 and refine_model and "invalid model selection" in ((proc.stderr or "") + (proc.stdout or "")).lower():
                    proc = run_cli(["agy", "-p", prompt, "--output-format", "text"], timeout=60)
                if proc.returncode == 0:
                    out = proc.stdout.strip()
            if not out:
                continue
            new_sum, new_tags = summary, ""
            for ln in out.splitlines():
                if ln.startswith("요약:"):
                    new_sum = ln[3:].strip()
                elif ln.startswith("태그:"):
                    new_tags = ln[3:].strip()
            with KNOWLEDGE_LOCK:
                conn = _knowledge_conn()
                try:
                    conn.execute("UPDATE notes SET summary=?, tags=?, refined=1 WHERE id=?", (new_sum, new_tags, nid))
                    conn.commit()
                finally:
                    conn.close()
            export_wiki_note(nid)
    threading.Thread(target=_worker, daemon=True).start()


def remember_session_id(session_key, sid):
    if not session_key or not sid:
        return
    with SESSION_LOCK:
        sessions = load_sessions()
        if sessions.get(session_key) != sid:
            sessions[session_key] = sid
            save_sessions(sessions)


def extract_json_payload(stdout_text):
    for line in stdout_text.splitlines():
        s = line.strip()
        if s.startswith("{") and s.endswith("}"):
            try:
                return json.loads(s)
            except Exception:
                pass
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


def _jobs_save_locked():
    """끝난 작업만 디스크에 보존 (브릿지를 다시 시작해도 앱이 답을 받아 갈 수 있게). 실패해도 작업에는 영향 없음"""
    try:
        done = {jid: j for jid, j in JOBS_MAP.items() if j.get("status") != "running"}
        tmp = JOBS_FILE + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(done, f, ensure_ascii=False)
        os.replace(tmp, JOBS_FILE)
        os.chmod(JOBS_FILE, 0o600)
    except Exception:
        pass


def _jobs_load():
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
    """세션의 실행 중 작업을 취소로 표시 (취소 직후 새 전송이 busy 로 막히지 않게)"""
    if not session_id:
        return
    with JOBS_LOCK:
        for jid, job in JOBS_MAP.items():
            if job.get("status") == "running" and job.get("session_id") == session_id:
                dispatch_note(f"CANCEL {_job_tag(job)} 실행 {int(time.time() - (job.get('started_at') or time.time()))}초 만에 취소됨")
                JOBS_MAP[jid] = {**job, "status": "error", "error": "작업이 취소되었습니다 (cancelled)",
                                 "cancelled": True, "finished_at": time.time()}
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


def run_cli(cmd, cwd=None, timeout=1800, progress_key="", stream_mode=False, session_key="", stdin_text=None):
    _ensure_shared_dbus()
    expanded = os.path.expanduser(cwd.strip()) if isinstance(cwd, str) and cwd.strip() else ""
    work_dir = expanded if (expanded and os.path.isdir(expanded)) else None
    # OpenCode 는 현재 폴더를 PWD 로 판단한다. cwd 만 바꾸면 브릿지 시작 폴더(집)로 프로젝트가 잡힌다.
    env = os.environ.copy()
    if work_dir:
        env["PWD"] = work_dir
    if not progress_key:
        return subprocess.run(cmd, cwd=work_dir, env=env, capture_output=True, text=True, timeout=timeout, input=stdin_text)
    with PROGRESS_LOCK:
        PROGRESS_MAP[progress_key] = [f"▶ {' '.join(cmd[:2])} 실행 중..."]
        ACTIVE_STARTED[progress_key] = time.time()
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
        ACTIVE_PROCS[progress_key] = proc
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
        _kill_proc_group(proc)

    watchdog = threading.Timer(timeout, _kill_on_timeout)
    watchdog.daemon = True
    watchdog.start()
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
                    remember_session_id(session_key, obj.get("session_id") or "")
                    break
            if final_result is not None:
                try:
                    proc.wait(timeout=0.5)
                except subprocess.TimeoutExpired:
                    proc.terminate()
                    try:
                        proc.wait(timeout=1)
                    except subprocess.TimeoutExpired:
                        proc.kill()
                        try:
                            proc.wait(timeout=1)
                        except Exception:
                            pass
                rc = 0
            else:
                proc.wait(timeout=timeout)
                rc = proc.returncode
            out = json.dumps(final_result, ensure_ascii=False) if final_result is not None else "".join(stdout_lines)
        else:
            out, _ = proc.communicate(timeout=timeout)
            rc = proc.returncode
    except subprocess.TimeoutExpired:
        proc.kill()
        out, _ = proc.communicate()
        rc = proc.returncode
    finally:
        watchdog.cancel()
        _kill_proc_group(proc)
        release_run_state(progress_key, proc)
    t.join(timeout=1)
    return subprocess.CompletedProcess(cmd, rc, out or "", "".join(stderr_lines))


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


class BridgeHandler(http.server.BaseHTTPRequestHandler):
    timeout = 60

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

    def _send_json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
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
        elif self.path == "/llm-wiki/status":
            self._send_json(200, llm_wiki_status())
            return
        elif self.path == "/llm-wiki/graph":
            self._send_json(200, build_llm_wiki_graph())
            return
        elif self.path.startswith("/llm-wiki/doc"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            res = read_llm_wiki_doc((qs.get("path") or [""])[0])
            self._send_json(200 if res.get("ok") else 404, res)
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
            self.end_headers()
            with open(full, "rb") as f:
                while True:
                    chunk = f.read(65536)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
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
        elif self.path.startswith("/knowledge/search"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            q = (qs.get("q") or [""])[0]
            limit = int((qs.get("limit") or ["5"])[0] or 5)
            self._send_json(200, {"results": search_llm_wiki_compat(q, limit=limit, project=(qs.get("project") or [""])[0])})
            return
        elif self.path.startswith("/knowledge/note"):
            from urllib.parse import urlparse, parse_qs
            note = get_llm_wiki_note_compat((parse_qs(urlparse(self.path).query).get("id") or [""])[0])
            self._send_json(200 if note else 404, note or {"error": "not found"})
            return
        elif self.path.startswith("/knowledge/context"):
            from urllib.parse import urlparse, parse_qs
            qs = parse_qs(urlparse(self.path).query)
            explicit = (qs.get("explicit") or [""])[0] == "1"  # AI 가 직접 조회한 경우: 기준을 낮추고 더 길게
            ctx = wiki_context((qs.get("q") or [""])[0], project=(qs.get("project") or [""])[0], exclude=(qs.get("exclude") or [""])[0],
                               limit=4 if explicit else 3, max_chars=2200 if explicit else 1400, min_score=1 if explicit else 2, strict=not explicit)
            self._send_json(200, {"context": ctx})
            return
        elif self.path.startswith("/knowledge/tags"):
            self._send_json(200, [])
            return
        elif self.path.startswith("/knowledge/graph"):
            self._send_json(200, build_llm_wiki_graph())
            return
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
        if not self._token_ok():
            self._send_json(401, {"error": "Unauthorized"})
            return
        try:
            length = int(self.headers.get("Content-Length", 0))
        except Exception:
            self._send_json(400, {"error": "Invalid Content-Length"})
            return
        if length < 0 or length > 50 * 1024 * 1024:
            self._send_json(400, {"error": "Invalid Content-Length"})
            return
        try:
            raw = self.rfile.read(length).decode("utf-8") if length > 0 else "{}"
        except Exception:
            self._send_json(400, {"error": "Failed to read request body"})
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

        if self.path == "/llm-wiki/run":
            res = trigger_llm_wiki_run(force=bool(data.get("force", True)))
            self._send_json(200 if res.get("ok") else 500, res)
            return

        if self.path == "/llm-wiki/config":
            res = save_llm_wiki_config(
                model=str(data.get("model") or "claude-haiku").strip(),
                openai_api_key=str(data.get("openai_api_key") or "").strip(),
                openai_endpoint=str(data.get("openai_endpoint") or "").strip(),
                openai_model=str(data.get("openai_model") or "").strip(),
            )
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
            mg = subprocess.run(["git", "-C", base_cwd, "merge", "--no-edit", branch], capture_output=True, text=True, timeout=30)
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

        if self.path == "/knowledge/record":
            title = (data.get("title") or data.get("session_id") or "").strip()
            summary = (data.get("summary") or "").strip()
            files = data.get("files") if isinstance(data.get("files"), list) else []
            tags = (data.get("tags") or "").strip()
            project = (data.get("project") or "").strip()
            _append_llm_raw(title, summary, project=project, files=files, tags=tags)
            self._send_json(200, {"ok": True})
            return

        if self.path == "/knowledge/write":
            try:
                nid, path = write_llm_wiki_doc(data.get("title"), data.get("body"), data.get("project"), data.get("tags"))
                self._send_json(200, {"ok": True, "id": nid, "path": path})
            except ValueError as e:
                self._send_json(400, {"ok": False, "error": str(e)})
            return

        if self.path == "/knowledge/export":
            self._send_json(200, {"ok": True, "exported": llm_wiki_status().get("doc_count", 0)})
            return
        if self.path == "/knowledge/refine":
            res = trigger_llm_wiki_run()
            self._send_json(200 if res.get("ok") else 500, res)
            return

        if self.path == "/start_job":
            import urllib.request
            endpoint = data.get("endpoint") or "/agy"
            if endpoint not in ("/claude", "/agy", "/opencode"):
                endpoint = "/agy"
            code, info = register_job(data.get("request_id"), data.get("mbta_session_id"))
            log_dispatch(data, code, info)
            if code != 200 or info.get("duplicate"):
                self._send_json(code, info)
                return
            job_id = info["job_id"]
            port = self.server.server_address[1]

            def _worker():
                try:
                    req_body = json.dumps(data).encode("utf-8")
                    req_headers = {"Content-Type": "application/json"}
                    if BRIDGE_TOKEN:
                        req_headers["X-MbtA-Token"] = BRIDGE_TOKEN
                    req = urllib.request.Request(
                        f"http://127.0.0.1:{port}{endpoint}",
                        data=req_body,
                        headers=req_headers,
                        method="POST",
                    )
                    with urllib.request.urlopen(req, timeout=1850) as resp:
                        res = json.loads(resp.read().decode("utf-8"))
                    job_result = {
                        "status": "done",
                        "response": res.get("response", ""),
                        "input_tokens": res.get("input_tokens", 0),
                        "output_tokens": res.get("output_tokens", 0),
                        "model": res.get("model", ""),
                        "session_id": res.get("session_id", ""),
                    }
                    if endpoint == "/opencode":
                        # 앱이 실제 CLI 세션 ID 를 저장해 대화 미리보기·재개에 쓰게 한다
                        # (job 의 session_id 는 취소·중복 판정용 mbta 세션 ID 로 남긴다)
                        job_result["cli_session_id"] = res.get("session_id", "")
                    finish_job(job_id, job_result)
                except Exception as e:
                    err_msg = str(e)
                    if hasattr(e, "read"):
                        try:
                            err_body = json.loads(e.read().decode("utf-8"))
                            err_msg = err_body.get("error", err_msg)
                        except Exception:
                            pass
                    finish_job(job_id, {"status": "error", "error": err_msg})

            threading.Thread(target=_worker, daemon=True).start()
            self._send_json(200, info)
            return

        prompt = data.get("prompt", "")
        if not prompt:
            self._send_json(400, {"error": "Missing prompt"})
            return

        mbta_session_id = data.get("mbta_session_id", "")

        if self.path == "/claude":
            key = f"claude:{mbta_session_id}" if mbta_session_id else ""
            cwd = (data.get("cwd") or "").strip()
            permission_mode = (data.get("permission_mode") or "").strip()
            extra_sys = (data.get("system_prompt") or "").strip()
            sys_prompt = ASK_SYSTEM_PROMPT + (("\n\n" + extra_sys) if extra_sys else "")
            if data.get("wiki_mcp"):
                sys_prompt += "\n\n" + wiki_guide()
            if data.get("no_ship"):
                sys_prompt += "\n\n" + NO_SHIP_RULE
            # 아주 큰 프롬프트는 인자로 넘기면 OS 한도를 넘어 실행조차 안 되므로 표준입력으로 보냄
            via_stdin = prompt_too_big_for_argv(prompt)
            cmd = ["claude", "-p"] + ([] if via_stdin else [prompt]) + ["--output-format", "stream-json", "--verbose",
                   "--append-system-prompt", sys_prompt]
            if data.get("model"):
                cmd.extend(["--model", data["model"]])
            effort = (data.get("effort") or "").strip().lower()
            if effort in ("low", "medium", "high", "max"):
                cmd.extend(["--effort", effort])
            if data.get("wiki_mcp"):
                # 위키를 도구로 줌: 필요할 때만 AI 가 직접 부름 (읽기 전용이라 허용 목록에 넣어 권한 질문이 뜨지 않게 함)
                cmd.extend(["--mcp-config", wiki_mcp_config(),
                            "--allowedTools", f"mcp__{WIKI_MCP_SERVER}__wiki_search", f"mcp__{WIKI_MCP_SERVER}__wiki_read", f"mcp__{WIKI_MCP_SERVER}__wiki_write"])
            if data.get("no_ship"):
                # 권한 건너뛰기 상태에서도 거부 규칙은 적용됨
                cmd.extend(["--disallowedTools"] + NO_SHIP_TOOLS)
            if data.get("skip_permissions"):
                cmd.append("--dangerously-skip-permissions")
            elif permission_mode in ("plan", "acceptEdits", "auto", "default", "bypassPermissions", "dontAsk"):
                cmd.extend(["--permission-mode", permission_mode])
            if key:
                with SESSION_LOCK:
                    cli_sid = load_sessions().get(key)
                if not cli_sid and data.get("cli_session_id"):
                    cli_sid = str(data.get("cli_session_id")).strip()
                if cli_sid:
                    cmd.extend(["--resume", cli_sid])
            with ASK_LOCK:
                ASK_CAPTURE.pop(mbta_session_id, None)
            try:
                extra = {"stdin_text": prompt} if via_stdin else {}
                proc = run_cli(cmd, cwd=cwd, progress_key=mbta_session_id, stream_mode=True, session_key=key, **extra)
            except OSError as e:
                self._send_json(500, {"error": f"claude 를 실행하지 못했습니다: {e}"})
                return
            if proc.returncode != 0:
                self._send_json(500, {"error": proc.stderr or proc.stdout or "claude failed"})
                return
            parsed = extract_json_payload(proc.stdout)
            if parsed:
                with ASK_LOCK:
                    ask = ASK_CAPTURE.pop(mbta_session_id, None)
                if ask and "<<ASK>>" not in str(parsed.get("result", "")):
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
                if mbta_session_id:
                    threading.Thread(target=_auto_record, args=(mbta_session_id, prompt, resp_text, cwd), daemon=True).start()
                self._send_json(200, {
                    "response": resp_text,
                    "input_tokens": _usage_input_tokens(usage),
                    "output_tokens": usage.get("output_tokens", 0),
                    "session_id": new_sid,
                    "model": served
                })
            else:
                self._send_json(200, {"response": proc.stdout.strip()})
            return

        if self.path == "/agy":
            key = f"agy:{mbta_session_id}" if mbta_session_id else ""
            cwd = (data.get("cwd") or "").strip()
            model = normalize_agy_model(data.get("model") or "")
            permission_mode = (data.get("permission_mode") or "").strip()
            agy_sys = (data.get("system_prompt") or "").strip()
            if data.get("no_ship"):
                agy_sys = (agy_sys + "\n\n" + NO_SHIP_RULE).strip()
            if agy_sys:
                prompt = agy_sys + "\n\n" + prompt
            if prompt_too_big_for_argv(prompt):
                # agy 는 프롬프트를 인자로만 받으므로 OS 한도를 넘는 글은 txt 파일로 저장해 경로만 넘김
                try:
                    prompt, _ = build_spilled_prompt(prompt, prefix="agy_prompt")
                except Exception as e:
                    self._send_json(500, {"error": f"긴 프롬프트를 txt 파일로 저장하지 못했습니다: {e}"})
                    return
            cmd = ["agy", "-p", prompt, "--output-format", "stream-json"]
            if data.get("skip_permissions") or permission_mode == "auto":
                cmd.extend(["--mode", "auto", "--dangerously-skip-permissions"])
            elif permission_mode == "plan":
                cmd.extend(["--mode", "plan"])
            else:
                cmd.extend(["--mode", "accept-edits"])
            if model:
                cmd.extend(["--model", model])
            if key:
                with SESSION_LOCK:
                    cli_sid = load_sessions().get(key)
                if not cli_sid and data.get("cli_session_id"):
                    cli_sid = str(data.get("cli_session_id")).strip()
                if cli_sid:
                    cmd.extend(["--resume", cli_sid])
            proc = run_cli(cmd, cwd=cwd, progress_key=mbta_session_id, stream_mode=True, session_key=key)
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
                proc = run_cli(fallback_cmd, cwd=cwd, progress_key=mbta_session_id, stream_mode=True, session_key=key)
                # 조용히 바꾸면 모델 전환이 된 것처럼 보이므로 답에 알림
                model_warning = f"⚠️ 모델 전환 실패: agy 가 '{model}' 모델을 받지 않아 기본 모델로 답했습니다.\n\n"
            if proc.returncode != 0:
                self._send_json(500, {"error": model_warning + (proc.stderr or proc.stdout or "agy failed")})
                return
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
                if mbta_session_id:
                    threading.Thread(target=_auto_record, args=(mbta_session_id, prompt, resp_text, cwd), daemon=True).start()
                self._send_json(200, {
                    "response": resp_text,
                    "input_tokens": _usage_input_tokens(usage),
                    "output_tokens": usage.get("output_tokens", 0),
                    "session_id": new_sid,
                })
            else:
                lines = [l for l in proc.stdout.splitlines() if not l.startswith("ERROR: logging before google.Init")]
                self._send_json(200, {"response": model_warning + ("\n".join(lines).strip() or proc.stdout.strip())})
            return

        if self.path == "/opencode":
            key = f"opencode:{mbta_session_id}" if mbta_session_id else ""
            cwd = (data.get("cwd") or "").strip()
            model = (data.get("model") or "").strip()
            permission_mode = (data.get("permission_mode") or "").strip()
            oc_sys = (data.get("system_prompt") or "").strip()
            if data.get("no_ship"):
                oc_sys = (oc_sys + "\n\n" + NO_SHIP_RULE).strip()
            prompt_for_cli = (OPENCODE_ASK_RULE + (("\n\n" + oc_sys) if oc_sys else "") +
                              OPENCODE_PROMPT_MARKER + prompt).strip()
            via_stdin = prompt_too_big_for_argv(prompt_for_cli)
            cmd = ["opencode", "run", "--format", "json"]
            if not via_stdin:
                cmd.append(prompt_for_cli)
            if model:
                cmd.extend(["--model", model])
            if data.get("skip_permissions") or permission_mode == "auto":
                cmd.append("--auto")
            if key:
                with SESSION_LOCK:
                    cli_sid = load_sessions().get(key)
                if not cli_sid and data.get("cli_session_id"):
                    cli_sid = str(data.get("cli_session_id")).strip()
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
                ASK_CAPTURE.pop(mbta_session_id, None)
            try:
                proc = run_cli(
                    cmd, cwd=cwd, progress_key=mbta_session_id, stream_mode=True,
                    session_key=key, stdin_text=prompt_for_cli if via_stdin else None
                )
            except OSError as e:
                self._send_json(500, {"error": f"opencode 를 실행하지 못했습니다: {e}"})
                return
            if proc.returncode != 0:
                self._send_json(500, {"error": proc.stderr or proc.stdout or "opencode failed"})
                return
            parsed = parse_opencode_stream(proc.stdout)
            resp_text = parsed.get("response", "")
            if parsed.get("error") and not resp_text:
                self._send_json(500, {"error": parsed["error"]})
                return
            if not resp_text:
                self._send_json(500, {"error": "OpenCode 응답을 읽지 못했습니다."})
                return
            new_sid = parsed.get("session_id", "")
            if key and new_sid:
                remember_session_id(key, new_sid)
            if mbta_session_id:
                threading.Thread(target=_auto_record, args=(mbta_session_id, prompt, resp_text, cwd), daemon=True).start()
            self._send_json(200, {
                "response": resp_text,
                "input_tokens": parsed.get("input_tokens", 0),
                "output_tokens": parsed.get("output_tokens", 0),
                "session_id": new_sid,
            })
            return

        self._send_json(404, {"error": f"Unknown endpoint: {self.path}"})

    def log_message(self, format, *args):
        sys.stderr.write("[MbtA-Bridge] " + (format % args) + "\n")


def _llm_wiki_daily_loop():
    """하루 1회(24시간 경과 시) 카파시 LLM Wiki 자동 정리 스크립트 실행."""
    script = os.path.expanduser("~/tools/llm-wiki-daily.sh")
    stamp = os.path.expanduser("~/storage/shared/MbtA-Vault/llm-wiki/.last_daily_run")
    time.sleep(600)
    while True:
        try:
            now = time.time()
            last = 0.0
            if os.path.exists(stamp):
                try:
                    last = float(open(stamp).read().strip() or "0")
                except Exception:
                    last = 0.0
            if os.path.isfile(script) and (now - last) >= 86400:
                with open(stamp, "w") as f:
                    f.write(str(int(now)))
                subprocess.run(["bash", script], timeout=300, check=False)
        except Exception as e:
            sys.stderr.write(f"[MbtA-Bridge] llm-wiki daily err: {e}\n")
        time.sleep(3600)


if __name__ == "__main__" and "--wiki-mcp" in sys.argv:
    wiki_mcp_main()
elif __name__ == "__main__" and "--import-vault" in sys.argv:
    print(f"볼트에서 노트 {import_vault()}건 가져옴")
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
    threading.Thread(target=_llm_wiki_daily_loop, daemon=True).start()
    load_or_create_bridge_token()
    if BRIDGE_REQUIRE_TOKEN:
        print(f"MbtA Bridge: X-MbtA-Token 검사 강제 (토큰 파일: {BRIDGE_TOKEN_PATH})")
    else:
        print("MbtA Bridge: X-MbtA-Token 검사는 기본 비활성 (MBTA_BRIDGE_REQUIRE_TOKEN=1 로 강제, 미강제 시 경고만 로그)")
    print("MbtA Bridge listening on http://127.0.0.1:8765 (/exec, /claude, /agy, /opencode)")
    server.serve_forever()
