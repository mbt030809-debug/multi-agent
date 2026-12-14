"""위키 검색: 기존 정확 일치가 먼저, 0건일 때만 FTS5 파생 인덱스로 폴백한다."""
from . import store
from .index import WikiIndex

_index_path_getter = lambda: None  # noqa: E731


def configure(index_path_getter):
    global _index_path_getter
    _index_path_getter = index_path_getter


def hybrid_search(query, limit=15):
    """[(ended, -score, page, line)]: 끝난 사실은 뒤. 인덱스 오류는 검색 실패로 만들지 않음"""
    hits = store.exact_hits(query, limit)
    if hits:
        return hits
    try:
        return WikiIndex(_index_path_getter()).search(query, limit)
    except Exception:
        return []
