#!/usr/bin/env python3
"""MbtA 앱이 직접 실행하는 위키 도구 (브리지 서버 없이).
  get <경로>   /wiki/pages · /wiki/graph · /wiki/page?name= · /wiki/search?q=
  record       표준입력 JSON {page, fact, source, replaces}
  raw-save <이름>  표준입력의 원문을 raw/imports/ 에 저장
  --wiki-mcp [--source <원문 경로>]   Claude Code 용 MCP 서버
출력 첫 줄은 상태 코드, 다음은 JSON."""
import json
import os
import re
import sys
import threading
from urllib.parse import parse_qs, urlparse

BRIDGE_VERSION = 38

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
from mbta_wiki import store as _wiki_store, search as _wiki_search_mod, ontology as _wiki_ontology, router as _wiki_router, raw as _wiki_raw, scope as _wiki_scope, gitsync as _wiki_gitsync  # noqa: E402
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
    _wiki_store.configure(lambda: WIKI_DIR, lambda: WIKI_LOCK_FILE, lambda: WIKI_LOCK, lambda name: _wiki_sync_and_note(name))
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
    return _wiki_router.routed_search(query, limit=limit, mode=mode, raw_dir=wiki_raw_dir() or "")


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
            text, bad = _wiki_store.read_page(path)
        except OSError:
            continue
        facts = [m for m in map(_FACT_RE.match, text.splitlines()) if m]
        ended = sum(1 for m in facts if m.group(5))
        pages.append({"name": name, "current": len(facts) - ended, "ended": ended, **({"broken": True} if bad else {})})
    return pages


def wiki_page(page):
    """페이지 한 장을 줄 단위로 (사실 줄은 나눠서), 연결·역링크와 함께. 없으면 None"""
    resolved = _wiki_resolve(page)
    if not resolved:
        return None
    name, path = resolved
    try:
        text, bad = _wiki_store.read_page(path)
    except OSError:
        return None
    lines = [{"text": f"[경고] {name}.md 는 UTF-8 이 아닙니다. 일부 글자가 깨져 보입니다."}] if bad else []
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
            text = _wiki_store.read_page(path)[0]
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


def _wiki_git_paths(root):
    """커밋할 경로. 위키 폴더가 저장소 최상위면 그 폴더. 최상위가 llm-wiki(바로 아래 wiki/)면 wiki/ 와 안내 파일
    SCHEMA.md(있을 때). 기준 규칙은 wiki/.github/SCHEMA.md. 그 밖의 저장소는 None."""
    wiki = os.path.realpath(WIKI_DIR)
    root = os.path.realpath(root)
    if root == wiki:
        return [WIKI_DIR]
    if wiki != os.path.join(root, "wiki"):
        return None

    def marked(path, marker):
        try:
            with open(path, encoding="utf-8") as fh:
                return marker in fh.read(4096)
        except (OSError, UnicodeError):
            return False

    top = os.path.join(root, "SCHEMA.md")
    if not (marked(os.path.join(wiki, ".github", "SCHEMA.md"), "# 위키 운영 규칙") or marked(top, "LLM Wiki")):
        return None
    return ["wiki", "SCHEMA.md"] if os.path.isfile(top) else ["wiki"]


def wiki_git_sync(page_name):
    """위키 저장소(_wiki_git_paths)면 커밋하고, origin 이 있으면 푸시해 실제 결과를 돌려줌.
    git 이 없거나, 저장소가 아니거나, 관계없는 상위 저장소의 하위 폴더면 아무것도 안 함(init 안 함):
    pull --rebase·push 가 저장소 전체에 걸려 사용자의 다른 커밋을 올리거나 브랜치를 rebase 하면 안 되므로.
    실패해도 기록은 로컬 커밋에 남고 다음 기록 때 함께 올라감."""
    return _wiki_gitsync.sync(WIKI_DIR, f"위키: {page_name}", _wiki_git_paths)


def _wiki_sync_status_file():
    return os.path.join(os.path.dirname(WIKI_LOCK_FILE), "wiki-sync.txt")


def _wiki_sync_and_note(name):
    """동기화 결과를 파일에도 남김. MCP 로 기록해도 앱 위키 화면에 실패가 보이게"""
    result = wiki_git_sync(name)
    if result:
        try:
            with open(_wiki_sync_status_file(), "w", encoding="utf-8") as fh:
                fh.write(result)
        except OSError:
            pass
    return result


def _wiki_sync_failure():
    try:
        with open(_wiki_sync_status_file(), encoding="utf-8") as fh:
            text = fh.read()
    except (OSError, UnicodeError):
        return ""
    return text if "실패" in text else ""


def wiki_search(query, limit=15):
    """위키 줄은 '페이지 | 내용'. 원문 줄은 '[원문] raw/경로 (제목) | 내용'"""
    result = wiki_search_routed(query, limit)
    lines = [f"{page} | {text}" for _, _, page, text in result["hits"]]
    if result["edges"]:
        lines.append("관계: " + ", ".join(f"{e['src_page']} --{e['predicate']}--> {e['dst_page']}" for e in result["edges"][:10]))
    for hit in result["raw_hits"]:
        head = f" ({hit['heading']})" if hit["heading"] else ""
        lines.append(f"[원문] raw/{hit['rel_path']}{head} | {hit['snippet']}")
    body = "\n".join(lines) or "일치하는 사실이 없습니다"
    bad = _wiki_store.bad_pages()
    return body + (f"\n[경고] UTF-8 이 아닌 파일: {', '.join(bad)}" if bad else "")


WIKI_MCP_TOOLS = [
    {"name": "wiki_search", "description": "사용자 위키에서 사실을 찾는다. 위키에 없으면 원문(raw)도 찾아 [원문] 으로 표시한다. 이전 작업·결정·원인을 알아야 할 때만 쓴다. 끝난 사실(취소선)은 뒤에 나온다.",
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


def wiki_mcp_handle(msg, forced_source=""):
    """MCP(JSON-RPC) 요청 하나 처리. 알림이면 None. forced_source 는 문서 넣기가 저장해 둔 원문 경로"""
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
                source = args.get("source", "")
                if forced_source and forced_source not in str(source):
                    source = f"{forced_source} ({source})" if source else forced_source
                text = wiki_record(args.get("page", ""), args.get("fact", ""), source,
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


def wiki_mcp_main(forced_source=""):
    for line in sys.stdin:
        if not line.strip():
            continue
        try:
            resp = wiki_mcp_handle(json.loads(line), forced_source)
        except Exception as e:
            resp = {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": f"요청을 읽지 못했습니다: {e}"}}
        if resp is not None:
            sys.stdout.write(json.dumps(resp, ensure_ascii=False) + "\n")
            sys.stdout.flush()


WIKI_HARNESSES_FILE = os.environ.get("MBTA_WIKI_HARNESSES") or os.path.expanduser("~/.config/mbta/wiki-harnesses.json")
# 하네스(CLI)별로 위키 MCP 를 붙이는 인자 틀. 자리표시자: {server_config_json} {server} {tools_csv} {tools_mcp_csv} {command} {script}
WIKI_HARNESS_BUILTIN = {
    "claude": {"args": ["--mcp-config", "{server_config_json}", "--allowedTools", "{tools_mcp_csv}"], "split_tools": True},
}


def wiki_harnesses():
    """내장 하네스 + 설정 파일(WIKI_HARNESSES_FILE)에 등록한 하네스. 설정 파일 예:
    {"codex": {"args": ["-c", "mcp_servers.{server}.command=\\"{command}\\""]}}  (enabled:false 로 끌 수 있음)"""
    out = {k: dict(v) for k, v in WIKI_HARNESS_BUILTIN.items()}
    try:
        with open(WIKI_HARNESSES_FILE, encoding="utf-8") as f:
            extra = json.load(f)
        for name, spec in (extra.items() if isinstance(extra, dict) else []):
            if isinstance(spec, dict) and isinstance(spec.get("args", []), list):
                out[str(name)] = {**out.get(name, {}), **spec}
    except (OSError, ValueError):
        pass
    return {k: v for k, v in out.items() if v.get("enabled", True)}


def wiki_mcp_args(harness="claude"):
    """하네스 CLI 에 붙일 인자: 이 파일을 --wiki-mcp 로 띄우는 MCP 서버 + 권한 질문 없이 쓰게 허용. 등록 안 된 하네스는 빈 목록"""
    spec = wiki_harnesses().get(harness)
    if not spec:
        return []
    script = os.path.abspath(__file__)
    tools = [t["name"] for t in WIKI_MCP_TOOLS]
    sub = {
        "server_config_json": json.dumps({"mcpServers": {WIKI_MCP_SERVER: {"command": sys.executable, "args": [script, "--wiki-mcp"]}}}),
        "server": WIKI_MCP_SERVER, "command": sys.executable, "script": script,
        "tools_csv": ",".join(tools),
    }
    out = []
    for a in spec.get("args", []):
        if a == "{tools_mcp_csv}":  # claude --allowedTools 는 도구마다 한 인자
            out.extend(f"mcp__{WIKI_MCP_SERVER}__{t}" for t in tools)
            continue
        for k, v in sub.items():
            a = a.replace("{" + k + "}", v)
        out.append(a)
    return out


def wiki_get(path):
    u = urlparse(path)
    qs = parse_qs(u.query)
    if u.path == "/wiki/pages":
        failed = _wiki_sync_failure()
        return 200, {"dir": WIKI_DIR, "pages": wiki_pages(), **({"sync": failed} if failed else {})}
    if u.path == "/wiki/graph":
        return 200, wiki_graph()
    if u.path == "/wiki/page":
        page = wiki_page((qs.get("name") or [""])[0])
        return (404, {"error": "페이지가 없습니다"}) if page is None else (200, page)
    if u.path == "/wiki/search":
        found = wiki_search_routed((qs.get("q") or [""])[0], limit=50)
        results = [{"page": p, "line": t, "ended": e, "kind": "wiki"} for e, _, p, t in found["hits"]]
        results += [{"page": f"raw/{h['rel_path']}", "line": f"{h['heading']} | {h['snippet']}" if h["heading"] else h["snippet"],
                     "ended": False, "kind": "raw"} for h in found["raw_hits"]]
        return 200, {"results": results}
    return 404, {"error": "Not found"}


def wiki_post(data):
    try:
        msg = wiki_record(str(data.get("page") or ""), str(data.get("fact") or ""), str(data.get("source") or ""),
                          str(data.get("replaces") or ""), data.get("relation"))
        return 200, {"ok": True, "message": msg}
    except (ValueError, OSError) as e:
        return 400, {"ok": False, "error": str(e)}


def wiki_raw_save(filename, data):
    """넣은 원문을 raw/imports/ 에 남김. (상태 코드, 본문)"""
    try:
        folder = wiki_raw_dir() or os.path.join(os.path.dirname(os.path.abspath(WIKI_DIR)), "raw")
        return 200, {"path": _wiki_raw.save_source(folder, filename, data)}
    except (ValueError, OSError) as e:
        return 400, {"error": str(e)}


def main(argv):
    if argv[:1] == ["--wiki-mcp"]:
        wiki_mcp_main(argv[2] if argv[1:2] == ["--source"] and len(argv) == 3 else "")
        return 0
    if argv[:1] == ["get"] and len(argv) == 2:
        code, body = wiki_get(argv[1])
    elif argv[:1] == ["record"]:
        code, body = wiki_post(json.loads(sys.stdin.read()))
    elif argv[:1] == ["raw-save"] and len(argv) == 2:
        code, body = wiki_raw_save(argv[1], sys.stdin.buffer.read())
    else:
        sys.stderr.write(__doc__ + "\n")
        return 2
    print(code)
    print(json.dumps(body, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
