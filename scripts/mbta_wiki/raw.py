"""원문(raw/) 읽기 전용 인덱싱·청킹·민감정보 마스킹 모듈.

절대 raw/ 폴더의 파일을 수정·삭제·생성하지 않는다 (read-only open).
"""
import fnmatch
import hashlib
import os
import re
import time

ALLOWED_EXTS = {".md", ".txt", ".log", ".json", ".yaml", ".yml"}

EXCLUDED_PATTERNS = (
    ".env",
    ".env.*",
    "*token*",
    "*secret*",
    "*.key",
    "*_key*",
    "*-key*",
    "*apikey*",
    "*credential*",
    "*password*",
    "*.pem",
    "*.p12",
    "*.jks",
    "*.keystore",
)

# 접두어가 있는 키는 re.ASCII: 한글 조사가 바로 붙어도(ghp_…를) 낱말 경계로 봄
_SECRET_RES = (
    re.compile(r"\bgithub_pat_[A-Za-z0-9_]{20,}\b", re.ASCII),
    re.compile(r"\bgh[pousr]_[A-Za-z0-9]{20,}\b", re.ASCII),
    re.compile(r"\bsk-[A-Za-z0-9_-]{16,}\b", re.ASCII),
    re.compile(r"\bAKIA[0-9A-Z]{16}\b", re.ASCII),
    re.compile(r"\bAIza[0-9A-Za-z_-]{20,}\b", re.ASCII),
    re.compile(r"\bglpat-[A-Za-z0-9_-]{20,}(?:\.[A-Za-z0-9_-]+)*", re.ASCII),
    re.compile(r"\bxox[a-z]-[A-Za-z0-9-]{10,}", re.ASCII),
    re.compile(r"\bhf_[A-Za-z0-9]{20,}\b", re.ASCII),
    re.compile(r"(?i)(bearer\s+)[A-Za-z0-9._\-]{16,}"),
    re.compile(r"(?i)((?:api[_-]?key|access[_-]?token|auth[_-]?token|token|secret|password|passwd)\s*[:=]\s*['\"]?)([^\s'\",;]{6,})"),
)

_HEADING_RE = re.compile(r"^(#{1,4})\s+(.*\S)\s*$")


def default_raw_dir(wiki_dir):
    """wiki_dir(예: .../llm-wiki/wiki)의 형제 raw/ 폴더 경로. 없으면 None."""
    if not wiki_dir:
        return None
    parent = os.path.dirname(os.path.abspath(wiki_dir))
    cand = os.path.join(parent, "raw")
    return cand if os.path.isdir(cand) else None


def is_excluded(rel_path):
    """보안상 인덱싱에서 제외해야 하는 경로인지 검사."""
    norm = rel_path.replace("\\", "/")
    parts = [p for p in norm.split("/") if p]
    for part in parts:
        if part.startswith(".") and part != ".":
            return True
        low = part.lower()
        for pat in EXCLUDED_PATTERNS:
            if fnmatch.fnmatch(low, pat):
                return True
    _, ext = os.path.splitext(norm.lower())
    return ext not in ALLOWED_EXTS


def redact_secrets(text):
    """원문 청크에서 API 키·토큰·비밀번호 패턴을 [REDACTED]로 마스킹."""
    out = text
    for rx in _SECRET_RES:
        if rx.groups == 2:
            out = rx.sub(r"\1[REDACTED]", out)
        elif rx.groups == 1:
            out = rx.sub(r"\1[REDACTED]", out)
        else:
            out = rx.sub("[REDACTED]", out)
    return out


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for block in iter(lambda: fh.read(65536), b""):
            h.update(block)
    return h.hexdigest()


def iter_raw_files(raw_dir):
    """(rel_path, abs_path) 목록을 정렬 반환. 읽기 전용 순회."""
    if not raw_dir or not os.path.isdir(raw_dir):
        return []
    out = []
    for dirpath, dirnames, filenames in os.walk(raw_dir):
        dirnames[:] = sorted(d for d in dirnames if not d.startswith("."))
        for fname in sorted(filenames):
            full = os.path.join(dirpath, fname)
            rel = os.path.relpath(full, raw_dir).replace("\\", "/")
            if is_excluded(rel):
                continue
            out.append((rel, full))
    return out


def chunk_markdown(text, max_chars=800):
    """헤딩 단위 섹션 분리 + 단락 병합으로 [(heading, chunk_text)] 생성."""
    heading = ""
    buf = []
    buf_len = 0
    chunks = []

    def flush():
        nonlocal buf, buf_len
        body = "\n".join(buf).strip()
        if body:
            chunks.append((heading, redact_secrets(body)))
        buf = []
        buf_len = 0

    for line in (text or "").splitlines():
        m = _HEADING_RE.match(line)
        if m:
            flush()
            heading = m.group(2).strip()[:120]
            continue
        if not line.strip():
            if buf_len >= max_chars // 2:
                flush()
            elif buf:
                buf.append("")
            continue
        if buf_len + len(line) + 1 > max_chars and buf:
            flush()
        buf.append(line)
        buf_len += len(line) + 1
    flush()
    return chunks


def ingest_raw(idx, raw_dir, rebuild=False):
    """raw_dir을 읽기 전용으로 인덱싱하고 통계 반환."""
    t0 = time.monotonic()
    if not raw_dir or not os.path.isdir(raw_dir):
        return {"files": 0, "chunks": 0, "elapsed_ms": 0}
    if rebuild:
        files = idx.rebuild_raw(raw_dir)
    else:
        files = idx.sync_raw(raw_dir)
    elapsed_ms = int((time.monotonic() - t0) * 1000)
    return {"files": files, "chunks": idx.raw_count(), "elapsed_ms": elapsed_ms}
