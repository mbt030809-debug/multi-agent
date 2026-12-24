"""위키 마크다운 저장소: 사실 줄 형식, 페이지 찾기, 기록, 읽기, 정확 일치 검색.

디렉터리는 configure(lambda: WIKI_DIR) 로 받아 호출 시점마다 읽는다(테스트가 WIKI_DIR 을 바꿔도 따라감).
"""
import datetime
import fcntl
import os
import re
import threading
import uuid

from . import ontology, raw

_dir_getter = lambda: ""  # noqa: E731
_lock_file_getter = lambda: os.path.expanduser("~/.local/share/mbta/wiki.lock")  # noqa: E731
_lock_getter = lambda: _DEFAULT_LOCK  # noqa: E731
_git_sync = lambda name: ""  # noqa: E731
_DEFAULT_LOCK = threading.Lock()


def configure(dir_getter, lock_file_getter=None, lock_getter=None, git_sync=None):
    global _dir_getter, _lock_file_getter, _lock_getter, _git_sync
    _dir_getter = dir_getter
    if lock_file_getter:
        _lock_file_getter = lock_file_getter
    if lock_getter:
        _lock_getter = lock_getter
    if git_sync:
        _git_sync = git_sync


def wiki_dir():
    return _dir_getter()


_FACT_RE = re.compile(
    r"^- \[f(\d+)\] (.*) \| 출처: (.*) \| (\d{4}-\d{2}-\d{2})~(\d{4}-\d{2}-\d{2})?"
    r"(?: \| 관계: ([a-z_]+) -> \[\[([^\[\]]+)\]\])?"
    r"(?: \| 대체: f\d+)?$"
)


def _wiki_clean(text):
    """한 줄 형식을 깨는 줄바꿈·| ·~~ 를 걷음 ([[페이지|별칭]] 링크 안의 | 는 둠)"""
    text = re.sub(r"\[\[[^\[\]]*\]\]", lambda m: m.group(0).replace("|", "\x00"), text or "")
    return re.sub(r"\s+", " ", text.replace("|", "/").replace("~~", "")).replace("\x00", "|").strip()


_NAME_CHARS, _NAME_BYTES, _PAGE_CHARS = 80, 240, 200  # 파일 이름은 .md 를 더해 255바이트까지


def _check_length(name):
    """자르면 뒤만 다른 이름이 한 페이지로 합쳐지므로 거절"""
    if len(name) > _PAGE_CHARS or any(len(p) > _NAME_CHARS or len(p.encode("utf-8")) > _NAME_BYTES for p in name.split("/")):
        raise ValueError(f"페이지 이름이 너무 깁니다. {_NAME_CHARS}자 이하로 줄이세요")
    return name


def _wiki_path(page):
    raw = re.sub(r"(?:\.md)+$", "", (page or "").strip(), flags=re.I).strip()
    if "/" in raw and "\\" not in raw:
        raw_parts = raw.split("/")
        if all(p and not p.startswith(".") and ".." not in p for p in raw_parts):
            cleaned_parts = [re.sub(r'[:*?"<>|#^\[\]\r\n\t]+', " ", p).strip() for p in raw_parts]
            if all(p and not p.startswith(".") for p in cleaned_parts):
                name = _check_length("/".join(cleaned_parts))
                wiki_root = os.path.realpath(wiki_dir())
                target = os.path.realpath(os.path.join(wiki_root, *cleaned_parts) + ".md")
                if target.startswith(wiki_root + os.sep):
                    return name, os.path.join(wiki_dir(), *cleaned_parts) + ".md"
    name = re.sub(r'[\\/:*?"<>|#^\[\]\r\n\t]+', " ", raw).strip()
    if not name or name.startswith("."):
        raise ValueError("페이지 이름이 비었거나 쓸 수 없습니다")
    return _check_length(name), os.path.join(wiki_dir(), name + ".md")


def _wiki_entries():
    if not os.path.isdir(wiki_dir()):
        return []
    out = []
    for root, dirs, files in os.walk(wiki_dir()):
        dirs[:] = sorted(d for d in dirs if not d.startswith("."))
        rel_dir = os.path.relpath(root, wiki_dir())
        for f in sorted(files):
            if f.startswith(".") or not f.endswith(".md"):
                continue
            name = f[:-3] if rel_dir == "." else os.path.join(rel_dir, f[:-3]).replace(os.sep, "/")
            out.append((name, os.path.join(root, f)))
    out.sort(key=lambda item: item[0])
    return out


def read_page(path):
    """(글, 깨짐). UTF-8 이 아닌 글자는 U+FFFD 로 바꿔 읽음. 이 글을 원본에 다시 쓰면 안 됨"""
    with open(path, "rb") as fh:
        data = fh.read()
    try:
        text, bad = data.decode("utf-8"), False
    except UnicodeDecodeError:
        text, bad = data.decode("utf-8", "replace"), True
    return text.replace("\r\n", "\n").replace("\r", "\n"), bad


def bad_pages():
    """UTF-8 이 아닌 페이지 파일 이름들"""
    out = []
    for name, path in _wiki_entries():
        try:
            if read_page(path)[1]:
                out.append(name + ".md")
        except OSError:
            pass
    return out


def _wiki_resolve(page):
    raw = (page or "").strip().replace("\\", "/")
    if not raw or raw.startswith(".") or raw.startswith("/") or ".." in raw.split("/"):
        return None
    q = raw[:-3] if raw.lower().endswith(".md") else raw
    ql = q.lower()
    entries = _wiki_entries()
    for name, path in entries:
        if name.lower() == ql:
            return name, path
    for name, path in entries:
        if os.path.basename(name).lower() == ql:
            return name, path
    return None


def _write_atomic(path, text):
    # 페이지 이름을 붙이면 긴 이름이 255바이트를 넘음
    tmp = os.path.join(os.path.dirname(path), f".{os.getpid()}.{uuid.uuid4().hex[:8]}.tmp")
    try:
        with open(tmp, "w", encoding="utf-8", newline="") as fh:
            fh.write(text)
        os.replace(tmp, path)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)


def _index_insert(text, name, entry):
    """index.md 의 해당 절(projects/ → '## 프로젝트', concepts/ → '## 공통 개념', 그 밖 → '## 기타') 마지막 항목 뒤에 넣음.
    절이 없으면 파일 끝에 그 절을 만들어 넣음."""
    low = name.lower()
    title = "프로젝트" if low.startswith("projects/") else "공통 개념" if low.startswith("concepts/") else "기타"
    lines = text.splitlines(keepends=True)
    if lines and not lines[-1].endswith(("\n", "\r")):
        lines[-1] += "\n"
    start = next((i for i, line in enumerate(lines) if re.match(rf"##\s+{title}", line)), None)
    if start is None:
        gap = "\n" if lines and lines[-1].strip() else ""
        return "".join(lines) + f"{gap}## {title}\n{entry}\n"
    end = next((i for i in range(start + 1, len(lines)) if re.match(r"#{1,2}\s", lines[i])), len(lines))
    while end > start + 1 and not lines[end - 1].strip():
        end -= 1
    lines.insert(end, entry + "\n")
    return "".join(lines)


def _sync_index(name, fact, old_fact=""):
    """index.md 가 있으면 페이지 링크를 넣음. 이미 있고 설명이 이번에 끝난 사실(old_fact)이면 새 사실로 바꿈.
    UTF-8 이 아니라 손대지 않았으면 ['index.md']"""
    index_path = os.path.join(wiki_dir(), "index.md")
    if name.lower() in ("index", "log") or not os.path.isfile(index_path):
        return []
    try:
        with open(index_path, encoding="utf-8", newline="") as fh:
            text = fh.read()
        entry = f"- [[{name}]] — {fact[:80]}"
        links = {link.lower() for link in _wiki_links(text)}
        if name.lower() not in links and os.path.basename(name).lower() not in links:
            _write_atomic(index_path, _index_insert(text, name, entry))
        elif old_fact:
            old_entry = f"- [[{name}]] — {old_fact[:80]}"
            lines = [line.replace(old_entry, entry) if line.rstrip("\r\n") == old_entry else line for line in text.splitlines(keepends=True)]
            if "".join(lines) != text:
                _write_atomic(index_path, "".join(lines))
    except UnicodeDecodeError:
        return ["index.md"]
    except OSError:
        pass
    return []


def _has_secret(text):
    return any(raw.redact_secrets(v) != v for v in (text or "", _wiki_clean(text)))


def _skipped_note(skipped):
    return f". UTF-8 이 아니라 갱신하지 않은 파일: {', '.join(skipped)}" if skipped else ""


def wiki_record(page, fact, source, replaces="", relation=None):
    """사실 한 줄 추가. replaces(예: f2)를 주면 그 사실에 종료일·대체 id 를 붙이고 남겨 둠.
    relation(선택): {"predicate": ..., "target": ...} — 허용된 6개 predicate enum 검증 후 기록.
    """
    # 정리(~~ 제거 등) 뒤에 마스킹해야 쪼개 적은 토큰도 걸림. 이후의 페이지·index·log 는 마스킹한 값만 씀
    fact, source = raw.redact_secrets(_wiki_clean(fact)), raw.redact_secrets(_wiki_clean(source))
    if not fact:
        raise ValueError("사실 내용이 비었습니다")
    if not source:
        raise ValueError("출처가 없습니다. 어디서 확인했는지(파일·커밋·대화·URL)를 적으세요")
    rel = ontology.validate_relation(relation)
    # 이름은 파일·index·log 에 그대로 남으므로 가리지 않고 쓰기 전에 거절. 오류 문구에 값을 넣지 않음
    if _has_secret(page):
        raise ValueError("페이지 이름에 비밀값(토큰·비밀번호) 패턴이 있어 기록하지 않습니다")
    if rel and _has_secret(rel[1]):
        raise ValueError("관계 대상(target)에 비밀값(토큰·비밀번호) 패턴이 있어 기록하지 않습니다")
    rel_suffix = f" | 관계: {rel[0]} -> [[{rel[1]}]]" if rel else ""
    name, path = _wiki_resolve(page) or _wiki_path(page)
    today = datetime.date.today().isoformat()
    os.makedirs(os.path.dirname(_lock_file_getter()), exist_ok=True)
    with _lock_getter(), open(_lock_file_getter(), "a") as lock_fh:
        fcntl.flock(lock_fh, fcntl.LOCK_EX)  # 파일을 닫으면 풀림
        try:
            with open(path, encoding="utf-8") as fh:
                lines = fh.read().splitlines()
        except FileNotFoundError:
            lines = [f"# {name}", ""]
        except UnicodeDecodeError:
            raise ValueError(f"{name}.md 는 UTF-8 이 아닙니다. 원본을 지키려고 기록하지 않습니다") from None
        skipped = []  # UTF-8 이 아니라 손대지 않은 파일
        ids = [int(m.group(1)) for m in map(_FACT_RE.match, lines) if m]
        new_id = f"f{max(ids, default=0) + 1}"
        want_rel = rel or (None, None)
        # 같은 현재 사실(내용·관계가 같음). 끝난 사실은 보지 않음
        same = [m.group(1) for m in map(_FACT_RE.match, lines)
                if m and not m.group(5) and m.group(2) == fact and (m.group(6), m.group(7)) == tuple(want_rel)]
        if same and (not replaces or replaces.strip().lstrip("f") in same):
            # 앞선 기록이 페이지만 쓰고 끊겼을 수 있어 index 와 커밋을 마저 함
            skipped += _sync_index(name, fact)
            synced = _git_sync(name)
            return f"{name} 에 같은 사실(f{same[0]})이 이미 있어 다시 쓰지 않음" + (f" ({synced})" if synced else "") + _skipped_note(skipped)
        if same:
            new_id = f"f{same[0]}"  # 바뀐 내용이 이미 있으면 옛 사실만 끝내고 그 사실을 가리킴
        old_fact = ""
        if replaces:
            want = replaces.strip().lstrip("f")
            for i, line in enumerate(lines):
                m = _FACT_RE.match(line)
                if m and m.group(1) == want:
                    if m.group(5):
                        raise ValueError(f"f{want} 는 이미 {m.group(5)} 에 끝난 사실입니다")
                    old_fact = m.group(2)
                    old_rel = f" | 관계: {m.group(6)} -> [[{m.group(7)}]]" if m.group(6) and m.group(7) else ""
                    lines[i] = f"- [f{want}] ~~{m.group(2)}~~ | 출처: {m.group(3)} | {m.group(4)}~{today}{old_rel} | 대체: {new_id}"
                    break
            else:
                raise ValueError(f"{name} 에 f{want} 사실이 없습니다")
        if not same:
            lines.append(f"- [{new_id}] {fact} | 출처: {source} | {today}~{rel_suffix}")
        os.makedirs(os.path.dirname(path), exist_ok=True)
        _write_atomic(path, "\n".join(lines) + "\n")
        # 카파시 위키(index.md / log.md)가 이미 존재하면 신규 페이지 인덱스와 기록 로그를 자동 동기화
        if name.lower() not in ("index", "log"):
            skipped += _sync_index(name, fact, old_fact)
            log_path = os.path.join(wiki_dir(), "log.md")
            if os.path.isfile(log_path):
                try:
                    with open(log_path, encoding="utf-8") as fh:
                        log_text = fh.read()
                    with open(log_path, "a", encoding="utf-8") as fh:
                        if log_text and not log_text.endswith("\n"):
                            fh.write("\n")
                        fh.write(f"- [{today}] record | `{name}.md`: {fact[:100]}\n")
                except UnicodeDecodeError:
                    skipped.append("log.md")
                except OSError:
                    pass
        # 커밋도 잠금 안에서 해 다른 프로세스의 커밋과 index.lock 을 다투지 않게 함
        synced = _git_sync(name)
    done = f"기존 {new_id} 사용" if same else f"{new_id} 기록"
    return f"{name} 에 {done}" + (f", {replaces.strip()} 종료" if replaces else "") + (f" ({synced})" if synced else "") + _skipped_note(skipped)


_LINK_RE = re.compile(r"\[\[([^\[\]]+?)\]\]")
_CODE_FENCE_RE = re.compile(r"```[\s\S]*?```")
_INLINE_CODE_RE = re.compile(r"`[^`\n]+`")


def _wiki_links(text):
    """[[페이지]]·[[페이지|별칭]]·[[페이지#제목]] 의 페이지 이름들 (코드 블록/백틱·WIKI 표식 제외, 순서 유지, 중복 제거)"""
    cleaned = _INLINE_CODE_RE.sub("", _CODE_FENCE_RE.sub("", text or ""))
    out = []
    for raw in _LINK_RE.findall(cleaned):
        raw_s = raw.strip()
        low = raw_s.lower()
        if low.startswith("wiki:") or low.startswith("wiki+"):
            continue
        name = re.split(r"[|#]", raw_s, maxsplit=1)[0].strip()
        if name and name not in out:
            out.append(name)
    return out


def _wiki_names():
    return [name for name, _ in _wiki_entries()]


def _wiki_text(name):
    resolved = _wiki_resolve(name)
    path = resolved[1] if resolved else os.path.join(wiki_dir(), name + ".md")
    return read_page(path)[0]


def wiki_backlinks(name):
    """이 페이지를 [[링크]] 로 가리키는 다른 페이지들"""
    want = name.strip().lower()
    want_set = {want, os.path.basename(want)}
    out = []
    for other, path in _wiki_entries():
        if other.lower() == want:
            continue
        try:
            text = read_page(path)[0]
            if any(n.lower() in want_set or os.path.basename(n.lower()) in want_set for n in _wiki_links(text)):
                out.append(other)
        except OSError:
            pass
    return out


def _page_relations(name, text):
    """페이지 내 명시적 관계와 다른 페이지에서 이 페이지로 들어오는 명시적 관계 목록."""
    out_rels = []
    for m in map(_FACT_RE.match, (text or "").splitlines()):
        if m and m.group(6) and m.group(7) and not m.group(5):
            out_rels.append(f"{m.group(6)} -> {m.group(7)}")
    want = name.strip().lower()
    want_set = {want, os.path.basename(want)}
    in_rels = []
    for other, path in _wiki_entries():
        if other.lower() == want:
            continue
        try:
            other_lines = read_page(path)[0].splitlines()
        except OSError:
            continue
        for m in map(_FACT_RE.match, other_lines):
            if m and m.group(6) and m.group(7) and not m.group(5):
                tgt = m.group(7).strip().lower()
                if tgt in want_set or os.path.basename(tgt) in want_set:
                    in_rels.append(f"{other} --{m.group(6)}--> {name}")
    return out_rels + in_rels


def wiki_read(page=""):
    """페이지 전문. 이름을 안 주거나 없으면 페이지 목록."""
    if page:
        resolved = _wiki_resolve(page)
        if resolved:
            name, path = resolved
            try:
                text, bad = read_page(path)
                if bad:
                    text = f"[경고] {name}.md 는 UTF-8 이 아닙니다. 일부 글자가 깨져 보입니다.\n" + text
                back = wiki_backlinks(name)
                rels = _page_relations(name, text)
                extra = ""
                if rels:
                    extra += f"\n관계: {', '.join(rels)}\n"
                if back:
                    extra += f"\n역링크: {', '.join(back)}\n"
                return text + extra
            except OSError:
                pass
    names = _wiki_names()
    head = f"'{page}' 페이지가 없습니다. " if page else ""
    return head + ("페이지: " + ", ".join(names) if names else "위키가 비어 있습니다")


def exact_hits(query, limit=15):
    """(끝남, -점수, 페이지, 줄) 목록. 페이지 이름·사실·본문에 검색어가 많이 든 순, 현재 사실을 끝난 사실보다 먼저.
    log 는 옛 값이 현재처럼 나오므로 빼고, index 는 페이지의 사본이므로 맨 뒤."""
    words = [w for w in (query or "").lower().split() if w]
    if not words:
        return []
    hits = []
    for name, path in _wiki_entries():
        if name.lower() == "log":
            continue
        try:
            lines = read_page(path)[0].splitlines()
        except OSError:
            continue
        matched = False
        first_line = ""
        title_line = f"# {os.path.basename(name)}"
        for raw in lines:
            s = raw.strip()
            if s and not first_line:
                first_line = s
            m = _FACT_RE.match(raw)
            if m:
                score = sum(w in (name + " " + raw).lower() for w in words)
                if score:
                    matched = True
                    hits.append((bool(m.group(5)), -score, 0, name, s[2:]))
            elif s and s != title_line and s not in ("---", "***"):
                sl = s.lower()
                if any(w in sl for w in words):
                    matched = True
                    score = sum(w in (name + " " + sl).lower() for w in words)
                    disp = s[2:].strip() if s.startswith(("- ", "* ")) else s
                    hits.append((False, -score, 1, name, disp))
        if not matched and any(w in name.lower() for w in words):
            score = sum(w in name.lower() for w in words)
            hits.append((False, -score, 2, name, first_line or name))
    hits.sort(key=lambda h: (h[3].lower() == "index", h))
    return [(ended, neg_score, page, text) for ended, neg_score, _, page, text in hits[:limit]]
