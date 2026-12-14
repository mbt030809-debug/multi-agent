"""위키 파생 인덱스: 마크다운이 원본이고 이 SQLite 파일은 언제든 지우고 rebuild 로 되살릴 수 있다.

wiki_chunks 한 행 = 사실 한 줄. wiki_fts 는 trigram 토크나이저(external-content).
검색어 3글자 이상은 FTS5, 2글자 이하는 LIKE 로 찾는다.
"""
import os
import sqlite3

from . import store

DEFAULT_DB = os.path.expanduser("~/.local/share/mbta/wiki-index.db")

_SCHEMA = """
CREATE TABLE IF NOT EXISTS wiki_chunks(
  id INTEGER PRIMARY KEY, page TEXT NOT NULL, fact_id TEXT NOT NULL, text TEXT NOT NULL,
  src TEXT NOT NULL, start TEXT NOT NULL, "end" TEXT NOT NULL DEFAULT '', ended INTEGER NOT NULL DEFAULT 0,
  UNIQUE(page, fact_id));
CREATE TABLE IF NOT EXISTS wiki_pages(page TEXT PRIMARY KEY, mtime_ns INTEGER NOT NULL, size INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS wiki_edges(
  src_page TEXT NOT NULL, src_fact TEXT NOT NULL, predicate TEXT NOT NULL,
  dst_page TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'active',
  UNIQUE(src_page, src_fact, predicate, dst_page));
CREATE VIRTUAL TABLE IF NOT EXISTS wiki_fts USING fts5(
  text, src, page, content='wiki_chunks', content_rowid='id', tokenize='trigram');
"""


def _parse(path):
    """파일 → [(fact_id, text, src, start, end, rel_pred, rel_target)] (사실 줄만)"""
    try:
        with open(path, encoding="utf-8") as fh:
            lines = fh.read().splitlines()
    except OSError:
        return None
    out = []
    for m in map(store._FACT_RE.match, lines):
        if m:
            out.append((
                f"f{m.group(1)}", m.group(2), m.group(3), m.group(4),
                m.group(5) or "", m.group(6) or "", m.group(7) or "",
            ))
    return out


class WikiIndex:
    def __init__(self, db_path=None):
        self.db_path = db_path or DEFAULT_DB

    def _connect(self):
        os.makedirs(os.path.dirname(os.path.abspath(self.db_path)), exist_ok=True)
        con = sqlite3.connect(self.db_path, timeout=10)
        con.executescript(_SCHEMA)
        return con

    @staticmethod
    def _drop_page(con, page):
        for rid, text, src, pg in con.execute("SELECT id, text, src, page FROM wiki_chunks WHERE page=?", (page,)).fetchall():
            con.execute("INSERT INTO wiki_fts(wiki_fts, rowid, text, src, page) VALUES('delete', ?, ?, ?, ?)", (rid, text, src, pg))
        con.execute("DELETE FROM wiki_chunks WHERE page=?", (page,))
        con.execute("DELETE FROM wiki_edges WHERE src_page=?", (page,))
        con.execute("DELETE FROM wiki_pages WHERE page=?", (page,))

    def _index_page(self, con, name, path):
        facts = _parse(path)
        self._drop_page(con, name)
        if facts is None:
            return
        for fid, text, src, start, end, rel_pred, rel_target in facts:
            cur = con.execute('INSERT OR REPLACE INTO wiki_chunks(page, fact_id, text, src, start, "end", ended) VALUES(?,?,?,?,?,?,?)',
                              (name, fid, text, src, start, end, 1 if end else 0))
            con.execute("INSERT INTO wiki_fts(rowid, text, src, page) VALUES(?,?,?,?)", (cur.lastrowid, text, src, name))
            if rel_pred and rel_target:
                resolved = store._wiki_resolve(rel_target)
                dst_name = resolved[0] if resolved else rel_target
                status = "active" if resolved else "missing"
                con.execute(
                    "INSERT OR REPLACE INTO wiki_edges(src_page, src_fact, predicate, dst_page, status) VALUES(?,?,?,?,?)",
                    (name, fid, rel_pred, dst_name, status),
                )
        st = os.stat(path)
        con.execute("INSERT OR REPLACE INTO wiki_pages(page, mtime_ns, size) VALUES(?,?,?)", (name, st.st_mtime_ns, st.st_size))

    @staticmethod
    def _refresh_edge_statuses(con):
        """새 페이지가 생기거나 사라졌을 때 기존 wiki_edges 의 dst_page 정규화·status 갱신."""
        rows = con.execute("SELECT src_page, src_fact, predicate, dst_page, status FROM wiki_edges").fetchall()
        for src_page, src_fact, pred, dst_page, old_status in rows:
            resolved = store._wiki_resolve(dst_page)
            new_dst = resolved[0] if resolved else dst_page
            new_status = "active" if resolved else "missing"
            if new_dst != dst_page or new_status != old_status:
                con.execute(
                    "DELETE FROM wiki_edges WHERE src_page=? AND src_fact=? AND predicate=? AND dst_page=?",
                    (src_page, src_fact, pred, dst_page),
                )
                con.execute(
                    "INSERT OR REPLACE INTO wiki_edges(src_page, src_fact, predicate, dst_page, status) VALUES(?,?,?,?,?)",
                    (src_page, src_fact, pred, new_dst, new_status),
                )

    def rebuild(self, wiki_dir=None):
        """모든 페이지를 처음부터 다시 색인"""
        entries = store._wiki_entries() if wiki_dir is None else _entries_of(wiki_dir)
        con = self._connect()
        try:
            con.execute("DELETE FROM wiki_chunks")
            con.execute("DELETE FROM wiki_edges")
            con.execute("DELETE FROM wiki_pages")
            con.execute("INSERT INTO wiki_fts(wiki_fts) VALUES('delete-all')")
            for name, path in entries:
                self._index_page(con, name, path)
            self._refresh_edge_statuses(con)
            con.commit()
        finally:
            con.close()

    def sync_page(self, name, path=None, con=None):
        """페이지 한 장의 mtime+size 가 달라졌으면 다시 색인. 바뀐 게 있으면 True"""
        own = con is None
        con = con or self._connect()
        try:
            if path is None:
                resolved = store._wiki_resolve(name)
                path = resolved[1] if resolved else None
            row = con.execute("SELECT mtime_ns, size FROM wiki_pages WHERE page=?", (name,)).fetchone()
            if path is None or not os.path.isfile(path):
                if row is None:
                    return False
                self._drop_page(con, name)
                con.commit()
                return True
            st = os.stat(path)
            if row == (st.st_mtime_ns, st.st_size):
                return False
            self._index_page(con, name, path)
            con.commit()
            return True
        finally:
            if own:
                con.close()

    def sync_all(self, entries=None):
        """바뀐 페이지만 다시 색인하고 없어진 페이지는 뺌"""
        entries = store._wiki_entries() if entries is None else entries
        con = self._connect()
        try:
            names = {n for n, _ in entries}
            for (page,) in con.execute("SELECT page FROM wiki_pages").fetchall():
                if page not in names:
                    self._drop_page(con, page)
            for name, path in entries:
                self.sync_page(name, path, con)
            con.commit()
        finally:
            con.close()

    def count(self):
        con = self._connect()
        try:
            return con.execute("SELECT COUNT(*) FROM wiki_chunks").fetchone()[0]
        finally:
            con.close()

    def edges(self, page=""):
        """페이지 관련(출발 또는 도착) 또는 전체 wiki_edges 목록. 최신 파일 동기화 후 반환."""
        self.sync_all()
        con = self._connect()
        try:
            self._refresh_edge_statuses(con)
            con.commit()
            q = (page or "").strip()
            if q:
                resolved = store._wiki_resolve(q)
                canonical = resolved[0] if resolved else q
                low = canonical.lower()
                rows = con.execute(
                    "SELECT src_page, src_fact, predicate, dst_page, status FROM wiki_edges "
                    "WHERE LOWER(src_page)=? OR LOWER(dst_page)=? ORDER BY src_page, src_fact, predicate, dst_page",
                    (low, low),
                ).fetchall()
            else:
                rows = con.execute(
                    "SELECT src_page, src_fact, predicate, dst_page, status FROM wiki_edges "
                    "ORDER BY src_page, src_fact, predicate, dst_page"
                ).fetchall()
        finally:
            con.close()
        return [
            {"src_page": r[0], "src_fact": r[1], "predicate": r[2], "dst_page": r[3], "status": r[4]}
            for r in rows
        ]

    def search(self, query, limit=15):
        """[(ended, -score, page, line)] 현재 사실 먼저. 먼저 바뀐 파일을 자동 재색인"""
        words = [w for w in (query or "").lower().split() if w]
        if not words:
            return []
        self.sync_all()
        con = self._connect()
        try:
            rows = self._query(con, words)
            if not rows:
                # 한국어 조사("브리지를")가 붙어 못 찾으면 끝 한 글자를 떼고 한 번 더
                trimmed = [w[:-1] if len(w) >= 4 else w for w in words]
                if trimmed != words:
                    rows = self._query(con, trimmed)
        finally:
            con.close()
        hits = []
        for _, page, fid, text, src, start, end, ended in rows:
            low = f"{page} {text} {src}".lower()
            score = sum(w in low for w in words)
            line = f"[{fid}] {text} | 출처: {src} | {start}~{end}"
            hits.append((bool(ended), -score, page, line))
        hits.sort(key=lambda h: (h[0], h[1], h[2], h[3]))
        return hits[:limit]

    @staticmethod
    def _query(con, words):
        conds, params = [], []
        for w in words:
            if len(w) >= 3:
                conds.append("c.id IN (SELECT rowid FROM wiki_fts WHERE wiki_fts MATCH ?)")
                params.append('"' + w.replace('"', '""') + '"')
            else:
                like = "%" + w.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
                conds.append("(LOWER(c.text) LIKE ? ESCAPE '\\' OR LOWER(c.src) LIKE ? ESCAPE '\\' OR LOWER(c.page) LIKE ? ESCAPE '\\')")
                params += [like, like, like]
        sql = ('SELECT c.id, c.page, c.fact_id, c.text, c.src, c.start, c."end", c.ended FROM wiki_chunks c WHERE '
               + " AND ".join(conds))
        return con.execute(sql, params).fetchall()


def _entries_of(wiki_dir):
    """store._wiki_entries 와 같은 규칙으로 임의 폴더의 페이지 목록"""
    old = store._dir_getter
    store._dir_getter = lambda: wiki_dir
    try:
        return store._wiki_entries()
    finally:
        store._dir_getter = old
