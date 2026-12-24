"""Scoped RAG: 위키 페이지·온톨로지 이웃의 출처(src)로 raw/ 검색 범위를 좁힌다."""
import os
import re

from . import raw as raw_mod
from . import search as search_mod
from . import store
from .index import WikiIndex

_DATE_RE = re.compile(r"\b(\d{4}-\d{2}-\d{2})\b")
_FILE_RE = re.compile(r"([A-Za-z0-9_./\-]+\.(?:md|txt|log|json|ya?ml))", re.I)


def extract_scope_paths(pages, idx):
    """주어진 위키 페이지(및 1-hop 온톨로지 이웃)의 출처(src)에서 매칭되는 raw rel_path 집합을 추출."""
    if not pages:
        return []
    expanded = list(dict.fromkeys(pages))
    for pg in list(expanded):
        for e in idx.edges(pg):
            for cand in (e["src_page"], e["dst_page"]):
                if cand and cand not in expanded:
                    expanded.append(cand)

    hints = set()
    for pg in expanded:
        base = pg.rsplit("/", 1)[-1].lower()
        if len(base) >= 2:
            hints.add(base)
        for src in idx.page_sources(pg):
            for m in _DATE_RE.findall(src):
                hints.add(m)
            for m in _FILE_RE.findall(src):
                hints.add(m.lower().replace("\\", "/"))
                hints.add(os.path.basename(m).lower())

    if not hints:
        return []
    all_raw = idx.raw_source_paths()
    matched = []
    for rp in all_raw:
        rpl = rp.lower()
        base = os.path.basename(rpl)
        stem = os.path.splitext(base)[0]
        if any(h in rpl or h == base or h == stem for h in hints):
            matched.append(rp)
    return matched


def scoped_search(query, pages=None, raw_dir=None, index_path=None, limit=8):
    """raw/ 원문 Scoped RAG 검색.

    pages가 주어지면 출처·이웃 기반으로 raw_sources 범위를 먼저 좁혀 검색하고,
    결과가 없으면 전체 raw/에서 폴백 검색한다.
    모든 낱말이 든 원문이 어디에도 없을 때만 낱말이 하나라도 든 원문을 찾는다.
    """
    rdir = raw_dir if raw_dir is not None else raw_mod.default_raw_dir(store._dir_getter())
    if not rdir or not os.path.isdir(rdir):
        return []
    idx = WikiIndex(index_path or search_mod._index_path_getter())
    idx.sync_raw(rdir)

    scopes = extract_scope_paths(pages or [], idx) if pages else []
    if scopes:
        hits = idx.search_raw(query, scope_paths=scopes, limit=limit)
        if hits:
            for h in hits:
                h["scoped"] = True
            return hits
    hits = idx.search_raw(query, limit=limit) or idx.search_raw(query, limit=limit, any_word=True)
    for h in hits:
        h["scoped"] = False
    return hits
