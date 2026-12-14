"""규칙 기반 Read-Time 라우터 (추가 LLM 호출 0, 지연 ~0ms).

3가지 경로:
- WIKI_ONLY: 페이지명 또는 위키 정확 일치로 바로 해결
- ONTOLOGY_WIKI: 원인·의존·영향·제약 질의 + 관련 wiki_edges 존재 시 관계 확장
- WIKI_THEN_RAG: 위키 정확 일치 0건일 때 FTS5 파생 인덱스 폴백
"""
from . import scope as scope_mod
from . import search as search_mod
from . import store
from .index import WikiIndex

ROUTE_WIKI_ONLY = "WIKI_ONLY"
ROUTE_ONTOLOGY_WIKI = "ONTOLOGY_WIKI"
ROUTE_WIKI_THEN_RAG = "WIKI_THEN_RAG"

_ONTOLOGY_KEYWORDS = (
    "원인", "의존", "영향", "관계", "연결", "제약", "금지", "대체",
    "depends", "caused", "fixes", "supersedes", "constrained", "part_of", "edge", "graph",
)


def _has_ontology_intent(query):
    ql = (query or "").lower()
    return any(k in ql for k in _ONTOLOGY_KEYWORDS)


def _matched_pages(query):
    """질의 단어와 이름(전체 또는 basename)이 겹치는 위키 페이지 목록."""
    words = [w for w in (query or "").lower().split() if w]
    if not words:
        return []
    out = []
    for name, _ in store._wiki_entries():
        nl = name.lower()
        base = nl.rsplit("/", 1)[-1]
        if any(w in nl or nl in w or (len(base) >= 2 and base in w) for w in words):
            out.append(name)
    return out


def _collect_edges(idx, pages, query):
    """관련 페이지들의 wiki_edges 수집 (페이지 매칭 없으면 전체 edge 중 질의 관련분)."""
    seen = set()
    out = []
    targets = pages if pages else [""]
    for pg in targets:
        for e in idx.edges(pg):
            key = (e["src_page"], e["src_fact"], e["predicate"], e["dst_page"])
            if key not in seen:
                seen.add(key)
                out.append(e)
    if not pages and out:
        words = [w for w in (query or "").lower().split() if w]
        filtered = [
            e for e in out
            if any(w in (e["src_page"] + " " + e["dst_page"] + " " + e["predicate"]).lower() for w in words)
        ]
        return filtered or out
    return out


def route(query, mode="auto"):
    """질의에 대한 라우팅 경로 문자열(WIKI_ONLY | ONTOLOGY_WIKI | WIKI_THEN_RAG)을 반환."""
    m = (mode or "auto").strip().lower()
    if m == "wiki":
        return ROUTE_WIKI_ONLY
    if m == "ontology":
        return ROUTE_ONTOLOGY_WIKI
    if m == "rag":
        return ROUTE_WIKI_THEN_RAG

    words = [w for w in (query or "").lower().split() if w]
    if not words:
        return ROUTE_WIKI_ONLY

    pages = _matched_pages(query)
    if _has_ontology_intent(query):
        try:
            idx = WikiIndex(search_mod._index_path_getter())
            edges = _collect_edges(idx, pages, query)
            if edges:
                return ROUTE_ONTOLOGY_WIKI
        except Exception:
            pass

    if pages or store.exact_hits(query, limit=1):
        return ROUTE_WIKI_ONLY

    return ROUTE_WIKI_THEN_RAG


def routed_search(query, limit=15, mode="auto"):
    """라우팅 실행 결과: {'route': str, 'hits': list, 'edges': list, 'raw_hits': list, 'text': str}."""
    chosen = route(query, mode=mode)
    pages = _matched_pages(query)
    edges = []
    hits = []
    raw_hits = []

    if chosen == ROUTE_WIKI_ONLY:
        hits = store.exact_hits(query, limit)
    elif chosen == ROUTE_ONTOLOGY_WIKI:
        hits = store.exact_hits(query, limit)
        if not hits:
            try:
                hits = WikiIndex(search_mod._index_path_getter()).search(query, limit)
            except Exception:
                hits = []
        try:
            idx = WikiIndex(search_mod._index_path_getter())
            hit_pages = list(dict.fromkeys(pages + [h[2] for h in hits]))
            edges = _collect_edges(idx, hit_pages, query)
        except Exception:
            edges = []
    else:  # ROUTE_WIKI_THEN_RAG
        hits = store.exact_hits(query, limit)
        if not hits:
            try:
                hits = WikiIndex(search_mod._index_path_getter()).search(query, limit)
            except Exception:
                hits = []
        if not hits or (mode or "").strip().lower() == "rag":
            try:
                scope_pages = list(dict.fromkeys(pages + [h[2] for h in hits]))
                raw_hits = scope_mod.scoped_search(query, pages=scope_pages, limit=min(limit, 8))
            except Exception:
                raw_hits = []

    lines = [f"{page} | {text}" for _, _, page, text in hits]
    if edges:
        rel_str = ", ".join(f"{e['src_page']} --{e['predicate']}--> {e['dst_page']}" for e in edges[:10])
        lines.append(f"관계: {rel_str}")
    if raw_hits:
        for rh in raw_hits[:5]:
            hd = f" ({rh['heading']})" if rh.get("heading") else ""
            lines.append(f"원문(raw): {rh['rel_path']}{hd} — {rh['snippet']}")
    body = "\n".join(lines) if lines else "일치하는 사실이 없습니다"
    text = f"{body}\n[경로: {chosen}]"
    return {"route": chosen, "hits": hits, "edges": edges, "raw_hits": raw_hits, "text": text}
