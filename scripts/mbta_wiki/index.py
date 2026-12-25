"""위키 파생 인덱스: 마크다운이 원본이고 이 SQLite 파일은 언제든 지우고 rebuild 로 되살릴 수 있다.

wiki_chunks 한 행 = 사실 한 줄. wiki_fts 는 trigram 토크나이저(external-content).
검색어 3글자 이상은 FTS5, 2글자 이하는 LIKE 로 찾는다.
"""
import os
import sqlite3

from . import raw as raw_mod
from . import store

DEFAULT_DB = os.path.expanduser("~/.local/share/mbta/wiki-index.db")
_PARTICLES = "을를은는이가의에"
_LONG_PARTICLES = ("에서", "으로", "까지", "부터", "에게", "이나")


def strip_particle(word):
    """낱말 끝의 조사를 뗌. 4글자부터는 조사를 가리지 않고 한 글자를 뗌. 그대로 찾아 0건일 때만 쓸 것"""
    if len(word) >= 4:
        return word[:-2] if word.endswith(_LONG_PARTICLES) else word[:-1]
    return word[:-1] if len(word) == 3 and word[-1] in _PARTICLES else word


# 표 구조나 색인 규칙(가리기 포함)을 바꾸면 올림. 다르면 색인을 비우고 처음부터 다시 만듦
_VERSION = 1
_TABLES = ("wiki_fts", "raw_fts", "wiki_chunks", "wiki_pages", "wiki_edges", "raw_sources", "raw_chunks")
_SCHEMA = """
CREATE TABLE wiki_chunks(
  id INTEGER PRIMARY KEY, page TEXT NOT NULL, fact_id TEXT NOT NULL, text TEXT NOT NULL,
  src TEXT NOT NULL, start TEXT NOT NULL, "end" TEXT NOT NULL DEFAULT '', ended INTEGER NOT NULL DEFAULT 0);
CREATE INDEX wiki_chunks_page ON wiki_chunks(page);
CREATE TABLE wiki_pages(page TEXT PRIMARY KEY, mtime_ns INTEGER NOT NULL, size INTEGER NOT NULL);
CREATE TABLE wiki_edges(
  src_page TEXT NOT NULL, src_fact TEXT NOT NULL, predicate TEXT NOT NULL,
  dst_page TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'active',
  UNIQUE(src_page, src_fact, predicate, dst_page));
CREATE VIRTUAL TABLE wiki_fts USING fts5(
  text, src, page, content='wiki_chunks', content_rowid='id', tokenize='trigram');
CREATE TABLE raw_sources(
  rel_path TEXT PRIMARY KEY, mtime_ns INTEGER NOT NULL, size INTEGER NOT NULL, sha256 TEXT NOT NULL DEFAULT '');
CREATE TABLE raw_chunks(
  id INTEGER PRIMARY KEY, rel_path TEXT NOT NULL, chunk_idx INTEGER NOT NULL,
  heading TEXT NOT NULL DEFAULT '', text TEXT NOT NULL,
  UNIQUE(rel_path, chunk_idx));
CREATE VIRTUAL TABLE raw_fts USING fts5(
  text, heading, rel_path, content='raw_chunks', content_rowid='id', tokenize='trigram');
"""


def _parse(path):
    """파일 → [(fact_id, text, src, start, end, rel_pred, rel_target)] (사실 줄만)"""
    try:
        lines = store.read_page(path)[0].splitlines()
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
        if con.execute("PRAGMA user_version").fetchone()[0] != _VERSION:
            self._create(con)
        return con

    @staticmethod
    def _create(con):
        con.execute("PRAGMA secure_delete=ON")  # 예전 색인의 가리지 않은 값을 파일에서도 지움
        con.execute("BEGIN IMMEDIATE")
        if con.execute("PRAGMA user_version").fetchone()[0] != _VERSION:  # 다른 프로세스가 먼저 만들었을 수 있음
            for table in _TABLES:
                con.execute(f"DROP TABLE IF EXISTS {table}")
            for statement in _SCHEMA.split(";\n"):
                con.execute(statement)
            con.execute(f"PRAGMA user_version={_VERSION}")
        con.commit()

    def _begin(self):
        """쓰기 잠금을 먼저 잡은 연결. 읽은 뒤에 잠그면 두 프로세스가 같은 파일을 함께 색인해 FTS 가 손상됨"""
        con = self._connect()
        con.execute("BEGIN IMMEDIATE")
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
            cur = con.execute('INSERT INTO wiki_chunks(page, fact_id, text, src, start, "end", ended) VALUES(?,?,?,?,?,?,?)',
                              (name, fid, text, src, start, end, 1 if end else 0))
            con.execute("INSERT INTO wiki_fts(rowid, text, src, page) VALUES(?,?,?,?)", (cur.lastrowid, text, src, name))
            if rel_pred and rel_target and not end:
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
        con = self._begin()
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
        con = con or self._begin()
        try:
            if path is None:
                resolved = store._wiki_resolve(name)
                path = resolved[1] if resolved else None
            row = con.execute("SELECT mtime_ns, size FROM wiki_pages WHERE page=?", (name,)).fetchone()
            if path is None or not os.path.isfile(path):
                if row is None:
                    return False
                self._drop_page(con, name)
                if own:
                    con.commit()
                return True
            st = os.stat(path)
            if row == (st.st_mtime_ns, st.st_size):
                return False
            self._index_page(con, name, path)
            if own:
                con.commit()
            return True
        finally:
            if own:
                con.close()

    def sync_all(self, entries=None):
        """바뀐 페이지만 다시 색인하고 없어진 페이지는 뺌"""
        entries = store._wiki_entries() if entries is None else entries
        con = self._begin()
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
        con = self._begin()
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
                # 한국어 조사("브리지를")가 붙어 못 찾으면 떼고 한 번 더. 색인에는 사실 줄만 있으므로 본문까지 보는 exact_hits 를 씀
                trimmed = [strip_particle(w) for w in words]
                if trimmed != words:
                    return store.exact_hits(" ".join(trimmed), limit)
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

    # ── Phase 4: raw/ 원문 읽기 전용 파생 인덱스 ──

    @staticmethod
    def _drop_raw(con, rel_path):
        for rid, text, heading, rp in con.execute(
            "SELECT id, text, heading, rel_path FROM raw_chunks WHERE rel_path=?", (rel_path,)
        ).fetchall():
            con.execute(
                "INSERT INTO raw_fts(raw_fts, rowid, text, heading, rel_path) VALUES('delete', ?, ?, ?, ?)",
                (rid, text, heading, rp),
            )
        con.execute("DELETE FROM raw_chunks WHERE rel_path=?", (rel_path,))
        con.execute("DELETE FROM raw_sources WHERE rel_path=?", (rel_path,))

    def _index_raw_file(self, con, rel_path, abs_path):
        try:
            with open(abs_path, "rb") as fh:
                data = fh.read()
            content = raw_mod.decode_text(data)
            if content is None:
                content = data.decode("utf-8", "replace")
            st = os.stat(abs_path)
            digest = raw_mod.sha256_file(abs_path)
        except OSError:
            return
        self._drop_raw(con, rel_path)
        for idx_i, (heading, text) in enumerate(raw_mod.chunk_markdown(content)):
            cur = con.execute(
                "INSERT OR REPLACE INTO raw_chunks(rel_path, chunk_idx, heading, text) VALUES(?,?,?,?)",
                (rel_path, idx_i, heading, text),
            )
            con.execute(
                "INSERT INTO raw_fts(rowid, text, heading, rel_path) VALUES(?,?,?,?)",
                (cur.lastrowid, text, heading, rel_path),
            )
        con.execute(
            "INSERT OR REPLACE INTO raw_sources(rel_path, mtime_ns, size, sha256) VALUES(?,?,?,?)",
            (rel_path, st.st_mtime_ns, st.st_size, digest),
        )

    def rebuild_raw(self, raw_dir):
        """raw_dir 전체를 처음부터 다시 색인(읽기 전용). 색인된 파일 수 반환."""
        files = raw_mod.iter_raw_files(raw_dir)
        con = self._begin()
        try:
            con.execute("DELETE FROM raw_chunks")
            con.execute("DELETE FROM raw_sources")
            con.execute("INSERT INTO raw_fts(raw_fts) VALUES('delete-all')")
            for rel, full in files:
                self._index_raw_file(con, rel, full)
            con.commit()
        finally:
            con.close()
        return len(files)

    def sync_raw(self, raw_dir):
        """mtime+size가 바뀐 raw/ 파일만 증분 재색인(읽기 전용). 총 대상 파일 수 반환."""
        files = raw_mod.iter_raw_files(raw_dir)
        con = self._begin()
        try:
            current = {rel for rel, _ in files}
            for (rp,) in con.execute("SELECT rel_path FROM raw_sources").fetchall():
                if rp not in current:
                    self._drop_raw(con, rp)
            for rel, full in files:
                try:
                    st = os.stat(full)
                except OSError:
                    continue
                row = con.execute("SELECT mtime_ns, size FROM raw_sources WHERE rel_path=?", (rel,)).fetchone()
                if row != (st.st_mtime_ns, st.st_size):
                    self._index_raw_file(con, rel, full)
            con.commit()
        finally:
            con.close()
        return len(files)

    def raw_count(self):
        con = self._connect()
        try:
            return con.execute("SELECT COUNT(*) FROM raw_chunks").fetchone()[0]
        finally:
            con.close()

    def raw_source_paths(self):
        con = self._connect()
        try:
            return [r[0] for r in con.execute("SELECT rel_path FROM raw_sources ORDER BY rel_path").fetchall()]
        finally:
            con.close()

    def page_sources(self, page):
        self.sync_all()
        con = self._connect()
        try:
            return [r[0] for r in con.execute("SELECT DISTINCT src FROM wiki_chunks WHERE page=?", (page,)).fetchall()]
        finally:
            con.close()

    def search_raw(self, query, scope_paths=None, limit=8, any_word=False):
        """raw_chunks 검색: 3글자+ FTS5 trigram, 2글자 이하 LIKE, 조사 제거 재시도.
        any_word 면 낱말이 하나라도 든 덩어리를 찾고, 드문 낱말이 든 것을 먼저 둠."""
        words = [w for w in (query or "").lower().split() if w]
        if not words:
            return []
        con = self._connect()
        try:
            trimmed = [strip_particle(w) for w in words]
            if any_word:
                # 한 글자 낱말은 거의 모든 글에 있어 뺌
                words = [w for w in dict.fromkeys(words + trimmed) if len(w) >= 2]
                rows = self._query_raw(con, words, scope_paths, " OR ") if words else []
            else:
                rows = self._query_raw(con, words, scope_paths)
                if not rows and trimmed != words:
                    rows = self._query_raw(con, trimmed, scope_paths)
                    words = trimmed
        finally:
            con.close()
        # 같은 문서를 여러 번 넣은 사본이 결과를 채우지 않게, 같은 글은 경로가 앞선 하나만 둠
        unique = {}
        for row in sorted(rows, key=lambda r: (r[0], r[1])):
            unique.setdefault(" ".join(row[3].split()), row)
        rows = list(unique.values())
        hits = []
        lows = [f"{rel_path} {heading} {text}".lower() for rel_path, _, heading, text in rows]
        weight = {w: 1 / max(1, sum(w in low for low in lows)) if any_word else 1 for w in words}
        words = sorted(words, key=lambda w: -weight[w])
        for low, (rel_path, chunk_idx, heading, text) in zip(lows, rows):
            score = sum(weight[w] for w in words if w in low)
            # 예전 색인에 가리지 않은 값이 남아 있을 수 있어 내보낼 때 다시 가림. 자르기 전에 가려야 함
            clean = raw_mod.redact_secrets(" ".join(text.split()))
            found = [i for i in (clean.lower().find(w) for w in words) if i >= 0]
            start = max(0, (found[0] if any_word else min(found)) - 80) if found else 0
            snippet = clean[start:start + 240]
            hits.append((-score, raw_mod.redact_secrets(rel_path), chunk_idx, raw_mod.redact_secrets(heading), snippet))
        hits.sort(key=lambda h: (h[0], h[1], h[2]))
        return [
            {"rel_path": rp, "chunk_idx": cidx, "heading": hd, "snippet": sn}
            for _, rp, cidx, hd, sn in hits[:limit]
        ]

    @staticmethod
    def _query_raw(con, words, scope_paths=None, joiner=" AND "):
        conds, params, scope = [], [], ""
        if scope_paths:
            scope = f"c.rel_path IN ({','.join('?' for _ in scope_paths)}) AND "
            params.extend(scope_paths)
        for w in words:
            if len(w) >= 3:
                conds.append("c.id IN (SELECT rowid FROM raw_fts WHERE raw_fts MATCH ?)")
                params.append('"' + w.replace('"', '""') + '"')
            else:
                like = "%" + w.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
                conds.append("(LOWER(c.text) LIKE ? ESCAPE '\\' OR LOWER(c.heading) LIKE ? ESCAPE '\\' OR LOWER(c.rel_path) LIKE ? ESCAPE '\\')")
                params += [like, like, like]
        sql = "SELECT c.rel_path, c.chunk_idx, c.heading, c.text FROM raw_chunks c WHERE " + scope + "(" + joiner.join(conds) + ")"
        return con.execute(sql, params).fetchall()


def _entries_of(wiki_dir):
    """store._wiki_entries 와 같은 규칙으로 임의 폴더의 페이지 목록"""
    old = store._dir_getter
    store._dir_getter = lambda: wiki_dir
    try:
        return store._wiki_entries()
    finally:
        store._dir_getter = old
