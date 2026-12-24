"""원문(raw/) 읽기 전용 인덱싱·청킹·민감정보 마스킹 모듈.

raw/ 의 기존 파일은 수정·삭제하지 않는다. save_source 만 새 파일을 더한다.
"""
import fnmatch
import hashlib
import os
import re
import time
import zlib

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

_SECRET_NAMES = frozenset(
    "token tokens secret secrets apikey apikeys credential credentials password passwords passwd "
    "privatekey secretkey accesskey accesstoken".split())

# "이름: 값" 의 앞부분. JSON 이면 이름 뒤에 따옴표가 있고, 문자열 안의 JSON 이면 그 앞에 \ 도 있음
_NAME = r"(?i)((?:api[_-]?key|access[_-]?token|auth[_-]?token|token|secret|password|passwd)\\?['\"]?\s*[:=]\s*"
_KO_NAME = r"((?:비밀번호|암호)\\?['\"]?\s*[:=]\s*"

# 접두어가 있는 키는 re.ASCII: 한글 조사가 바로 붙어도(ghp_…를) 낱말 경계로 봄
_SECRET_RES = (
    re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?(?:-----END [A-Z ]*PRIVATE KEY-----|\Z)"),
    re.compile(r"\bgithub_pat_[A-Za-z0-9_]{20,}\b", re.ASCII),
    re.compile(r"\bgh[pousr]_[A-Za-z0-9]{20,}\b", re.ASCII),
    re.compile(r"\bsk-[A-Za-z0-9_-]{16,}\b", re.ASCII),
    re.compile(r"\bAKIA[0-9A-Z]{16}\b", re.ASCII),
    re.compile(r"\bAIza[0-9A-Za-z_-]{20,}\b", re.ASCII),
    re.compile(r"\bglpat-[A-Za-z0-9_-]{20,}(?:\.[A-Za-z0-9_-]+)*", re.ASCII),
    re.compile(r"\bxox[a-z]-[A-Za-z0-9-]{10,}", re.ASCII),
    re.compile(r"\bhf_[A-Za-z0-9]{20,}\b", re.ASCII),
    re.compile(r"(?i)(bearer\s+)[A-Za-z0-9._\-]{16,}"),
    re.compile(r"\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*", re.ASCII),  # JWT
    re.compile(r"(://[^\s/:@'\"<>]*:)[^\s/@'\"<>]+(?=@)"),  # https://사용자:값@주소
    # 따옴표 안의 값은 쉼표도 값으로 봄. 닫는 따옴표 앞의 \ 는 남김
    re.compile(_NAME + r"\\?['\"])[^\s'\"]{5,}[^\s'\"\\]"),
    re.compile(_NAME + r")(?!(?:true|false|null|none)\b)[^\s'\",;]{6,}"),
    # 한글 이름은 문장에도 쓰이므로("비밀번호: 영문과숫자를…") 값이 ASCII 일 때만. 뒤에 붙은 조사는 남음
    re.compile(_KO_NAME + r"\\?['\"])[!#-&(-~]{5,}[!#-&(-\[\]-~]"),
    re.compile(_KO_NAME + r")[!#-&(-+\--:<-~]{6,}"),
)

_HEADING_RE = re.compile(r"^(#{1,4})\s+(.*\S)\s*$")


def default_raw_dir(wiki_dir):
    """wiki_dir(예: .../llm-wiki/wiki)의 형제 raw/ 폴더 경로. 없으면 None."""
    if not wiki_dir:
        return None
    parent = os.path.dirname(os.path.abspath(wiki_dir))
    cand = os.path.join(parent, "raw")
    return cand if os.path.isdir(cand) else None


def is_secret_file_name(low_name):
    """imports/(문서 넣기가 저장한 원문) 에서 이름만으로 비밀 파일로 보는 경우. 데스크톱(mbta-wiki-rs)과 같은 기준.
    token-설계.md 는 해당하지 않고 token.md, passwords_20260101_000000.md 는 해당함."""
    if any(fnmatch.fnmatch(low_name, p) for p in ("*.key", "*.pem", "*.p12", "*.jks", "*.keystore")):
        return True
    words = "".join(c if c.isalnum() else " " for c in os.path.splitext(low_name)[0]).split()
    return "".join(w for w in words if not (w.isascii() and w.isdigit())) in _SECRET_NAMES


def is_excluded(rel_path):
    """보안상 인덱싱에서 제외해야 하는 경로인지 검사. imports/ 안은 실제 비밀 파일 이름만 뺌."""
    norm = rel_path.replace("\\", "/")
    parts = [p for p in norm.split("/") if p]
    imported = norm.startswith("imports/")
    for i, part in enumerate(parts):
        if part.startswith(".") and part != ".":
            return True
        low = part.lower()
        if imported and i > 0:
            if is_secret_file_name(low):
                return True
        elif any(fnmatch.fnmatch(low, pat) for pat in EXCLUDED_PATTERNS):
            return True
    _, ext = os.path.splitext(norm.lower())
    return ext not in ALLOWED_EXTS


def redact_secrets(text):
    """원문 청크에서 API 키·토큰·비밀번호 패턴을 [REDACTED]로 마스킹."""
    out = text
    for rx in _SECRET_RES:
        if rx.groups == 1:
            out = rx.sub(r"\1[REDACTED]", out)
        else:
            out = rx.sub("[REDACTED]", out)
    return out


def decode_text(data):
    """UTF-8·UTF-16(BOM)·CP949 바이트를 글로. 어느 것도 아니면 None"""
    if data[:2] in (b"\xff\xfe", b"\xfe\xff"):
        return data.decode("utf-16", "replace")
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError:
        pass
    # 몇 바이트만 깨진 UTF-8 한글이나 다른 언어의 글을 CP949 로 잘못 읽어 바꾸지 않게 한글로 확인
    if re.search("[가-힣]", data.decode("utf-8", "ignore")):
        return None
    try:
        text = data.decode("cp949")
    except UnicodeDecodeError:
        return None
    return text if re.search("[가-힣]", text) else None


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

    # 자르기 전에 전체를 가림: 여러 줄에 걸친 값이 조각 경계에서 새지 않게
    for line in redact_secrets(text or "").splitlines():
        m = _HEADING_RE.match(line)
        if m:
            flush()
            heading = redact_secrets(m.group(2).strip())[:120]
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


def save_source(raw_dir, filename, data):
    """넣은 문서·웹 답의 원문을 raw/imports/ 에 비밀값을 가려 새 파일로 남기고 'raw/imports/…' 를 돌려줌."""
    if data.startswith(b"%PDF"):
        if _pdf_has_secret(data):
            raise ValueError("PDF 안에 비밀값 패턴이 있어 저장하지 않습니다")
        body = data
    else:
        text = decode_text(data)
        # surrogateescape: 읽을 수 없는 글은 가린 곳 말고는 원래 바이트 그대로 남음
        body = redact_secrets(data.decode("utf-8", "surrogateescape") if text is None else text).encode("utf-8", "surrogateescape")
    name = re.sub(r'[\\/:*?"<>|#^\[\]\s]+', "_", redact_secrets(filename.rsplit("/", 1)[-1])).strip("._") or "doc"
    stem, ext = os.path.splitext(name)
    ext = ext.lower()
    if not body.startswith(b"%PDF") and ext not in ALLOWED_EXTS:
        ext += ".txt"  # 원문 검색이 읽는 확장자
    stem = stem.encode("utf-8", "ignore")[:150].decode("utf-8", "ignore")
    if is_excluded(f"imports/{stem}.md"):
        stem = "doc"  # token·secret 같은 이름은 원문 검색에서 빠짐
    folder = os.path.join(raw_dir, "imports")
    os.makedirs(folder, exist_ok=True)
    stamp = time.strftime("%Y%m%d-%H%M%S")
    for n in range(1, 1000):
        final = f"{stamp}-{stem}{'' if n == 1 else f'-{n}'}{ext}"
        try:
            with open(os.path.join(folder, final), "xb") as fh:
                fh.write(body)
            return f"raw/imports/{final}"
        except FileExistsError:
            continue
    raise OSError("원문 파일 이름을 만들지 못했습니다")


def _pdf_has_secret(data):
    """PDF 는 고쳐 쓸 수 없어 바이트와 압축 푼 흐름을 훑어보기만 함. 글꼴 번호로 적힌 글은 못 찾음"""
    parts = [data]
    for m in re.finditer(rb"stream\r?\n(.*?)endstream", data, re.S):
        try:
            parts.append(zlib.decompressobj().decompress(m.group(1), 20_000_000))
        except zlib.error:
            pass
    return any(redact_secrets(t) != t for t in (p.decode("latin-1") for p in parts))
