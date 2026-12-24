//! Derived SQLite index (FTS5 trigram + ontology edges + raw/ read-only index).
//!
//! Markdown files in `wiki/` are the SSOT; this DB can be deleted and rebuilt at any time.

use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};
use std::time::{Duration, UNIX_EPOCH};

use rusqlite::{params, types::Value, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};

use crate::error::Result;
use crate::raw;
use crate::store::{parse_file_facts, SearchHit, WikiStore};

const SCHEMA: &str = r#"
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
CREATE TABLE IF NOT EXISTS raw_sources(
  rel_path TEXT PRIMARY KEY, mtime_ns INTEGER NOT NULL, size INTEGER NOT NULL, sha256 TEXT NOT NULL DEFAULT '');
CREATE TABLE IF NOT EXISTS raw_chunks(
  id INTEGER PRIMARY KEY, rel_path TEXT NOT NULL, chunk_idx INTEGER NOT NULL,
  heading TEXT NOT NULL DEFAULT '', text TEXT NOT NULL,
  UNIQUE(rel_path, chunk_idx));
CREATE VIRTUAL TABLE IF NOT EXISTS raw_fts USING fts5(
  text, heading, rel_path, content='raw_chunks', content_rowid='id', tokenize='trigram');
"#;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WikiEdge {
    pub src_page: String,
    pub src_fact: String,
    pub predicate: String,
    pub dst_page: String,
    pub status: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RawHit {
    pub rel_path: String,
    pub chunk_idx: i64,
    pub heading: String,
    pub snippet: String,
    #[serde(default)]
    pub scoped: bool,
}

#[derive(Debug, Clone)]
pub struct WikiIndex {
    pub db_path: PathBuf,
}

fn file_mtime_size(path: &Path) -> std::io::Result<(i64, i64)> {
    let meta = fs::metadata(path)?;
    let mtime_ns = meta
        .modified()?
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_nanos() as i64;
    let size = meta.len() as i64;
    Ok((mtime_ns, size))
}

fn escape_like(w: &str) -> String {
    let mut out = String::with_capacity(w.len() + 2);
    out.push('%');
    for ch in w.chars() {
        match ch {
            '\\' => out.push_str("\\\\"),
            '%' => out.push_str("\\%"),
            '_' => out.push_str("\\_"),
            _ => out.push(ch),
        }
    }
    out.push('%');
    out
}

/// 끝 한 글자를 조사로 보고 뗌. 3글자는 조사일 때만 뗌 (폰 index.py 와 같은 규칙).
fn trim_korean_particle(words: &[String]) -> Vec<String> {
    words
        .iter()
        .map(|w| {
            let count = w.chars().count();
            let ends_with_particle =
                w.ends_with(['을', '를', '은', '는', '이', '가', '의', '에']);
            if count >= 4 || (count == 3 && ends_with_particle) {
                w.chars().take(count - 1).collect()
            } else {
                w.clone()
            }
        })
        .collect()
}

/// 처음 찾은 검색어의 80자 앞부터 240자. 찾은 낱말이 뒤에 있어도 보이게 함.
fn snippet_around(text: &str, words: &[String]) -> String {
    let low = text.to_lowercase();
    let start = words
        .iter()
        .filter_map(|w| low.find(w.as_str()))
        .min()
        .map_or(0, |at| low[..at].chars().count().saturating_sub(80));
    text.chars().skip(start).take(240).collect()
}

impl WikiIndex {
    pub fn new(db_path: impl Into<PathBuf>) -> Self {
        Self {
            db_path: db_path.into(),
        }
    }

    fn connect(&self) -> Result<Connection> {
        if let Some(parent) = self.db_path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent)?;
            }
        }
        let con = Connection::open(&self.db_path)?;
        con.busy_timeout(Duration::from_secs(10))?;
        con.execute_batch(SCHEMA)?;
        Ok(con)
    }

    fn drop_page(con: &Connection, page: &str) -> Result<()> {
        let mut stmt = con.prepare("SELECT id, text, src, page FROM wiki_chunks WHERE page=?1")?;
        let rows: Vec<(i64, String, String, String)> = stmt
            .query_map(params![page], |r| {
                Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
            })?
            .collect::<std::result::Result<Vec<_>, _>>()?;
        for (rid, text, src, pg) in rows {
            con.execute(
                "INSERT INTO wiki_fts(wiki_fts, rowid, text, src, page) VALUES('delete', ?1, ?2, ?3, ?4)",
                params![rid, text, src, pg],
            )?;
        }
        con.execute("DELETE FROM wiki_chunks WHERE page=?1", params![page])?;
        con.execute("DELETE FROM wiki_edges WHERE src_page=?1", params![page])?;
        con.execute("DELETE FROM wiki_pages WHERE page=?1", params![page])?;
        Ok(())
    }

    fn index_page(con: &Connection, store: &WikiStore, name: &str, path: &Path) -> Result<()> {
        let facts = parse_file_facts(path);
        Self::drop_page(con, name)?;
        let facts = match facts {
            Some(f) => f,
            None => return Ok(()),
        };
        for f in facts {
            let ended: i64 = if f.end.is_empty() { 0 } else { 1 };
            con.execute(
                r#"INSERT OR REPLACE INTO wiki_chunks(page, fact_id, text, src, start, "end", ended) VALUES(?1,?2,?3,?4,?5,?6,?7)"#,
                params![name, f.fact_id, f.text, f.src, f.start, f.end, ended],
            )?;
            let rowid = con.last_insert_rowid();
            con.execute(
                "INSERT INTO wiki_fts(rowid, text, src, page) VALUES(?1,?2,?3,?4)",
                params![rowid, f.text, f.src, name],
            )?;
            if !f.rel_pred.is_empty() && !f.rel_target.is_empty() {
                let resolved = store.resolve(&f.rel_target);
                let (dst_name, status) = match resolved {
                    Some((canon, _)) => (canon, if ended != 0 { "ended" } else { "active" }),
                    None => (f.rel_target.clone(), if ended != 0 { "ended" } else { "missing" }),
                };
                con.execute(
                    "INSERT OR REPLACE INTO wiki_edges(src_page, src_fact, predicate, dst_page, status) VALUES(?1,?2,?3,?4,?5)",
                    params![name, f.fact_id, f.rel_pred, dst_name, status],
                )?;
            }
        }
        let (mtime_ns, size) = file_mtime_size(path)?;
        con.execute(
            "INSERT OR REPLACE INTO wiki_pages(page, mtime_ns, size) VALUES(?1,?2,?3)",
            params![name, mtime_ns, size],
        )?;
        Ok(())
    }

    fn refresh_edge_statuses(con: &Connection, store: &WikiStore) -> Result<()> {
        let mut stmt = con.prepare(
            "SELECT src_page, src_fact, predicate, dst_page, status FROM wiki_edges",
        )?;
        let rows: Vec<(String, String, String, String, String)> = stmt
            .query_map([], |r| {
                Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?))
            })?
            .collect::<std::result::Result<Vec<_>, _>>()?;
        for (src_page, src_fact, pred, dst_page, old_status) in rows {
            let resolved = store.resolve(&dst_page);
            let is_ended = old_status == "ended";
            let (new_dst, new_status) = match resolved {
                Some((canon, _)) => (canon, if is_ended { "ended" } else { "active" }),
                None => (dst_page.clone(), if is_ended { "ended" } else { "missing" }),
            };
            if new_dst != dst_page || new_status != old_status {
                con.execute(
                    "DELETE FROM wiki_edges WHERE src_page=?1 AND src_fact=?2 AND predicate=?3 AND dst_page=?4",
                    params![src_page, src_fact, pred, dst_page],
                )?;
                con.execute(
                    "INSERT OR REPLACE INTO wiki_edges(src_page, src_fact, predicate, dst_page, status) VALUES(?1,?2,?3,?4,?5)",
                    params![src_page, src_fact, pred, new_dst, new_status],
                )?;
            }
        }
        Ok(())
    }

    pub fn rebuild(&self, store: &WikiStore) -> Result<usize> {
        let entries = store.entries();
        let mut con = self.connect()?;
        let tx = con.transaction()?;
        tx.execute("DELETE FROM wiki_chunks", [])?;
        tx.execute("DELETE FROM wiki_edges", [])?;
        tx.execute("DELETE FROM wiki_pages", [])?;
        tx.execute("INSERT INTO wiki_fts(wiki_fts) VALUES('delete-all')", [])?;
        for (name, path) in &entries {
            Self::index_page(&tx, store, name, path)?;
        }
        Self::refresh_edge_statuses(&tx, store)?;
        tx.commit()?;
        Ok(entries.len())
    }

    fn sync_page_in_con(
        con: &Connection,
        store: &WikiStore,
        name: &str,
        path: Option<&Path>,
    ) -> Result<bool> {
        let resolved_owned;
        let path_opt = match path {
            Some(p) => Some(p),
            None => {
                resolved_owned = store.resolve(name).map(|(_, p)| p);
                resolved_owned.as_deref()
            }
        };
        let row: Option<(i64, i64)> = con
            .query_row(
                "SELECT mtime_ns, size FROM wiki_pages WHERE page=?1",
                params![name],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;

        let path = match path_opt {
            Some(p) if p.is_file() => p,
            _ => {
                if row.is_none() {
                    return Ok(false);
                }
                Self::drop_page(con, name)?;
                return Ok(true);
            }
        };

        let cur = file_mtime_size(path)?;
        if row == Some(cur) {
            return Ok(false);
        }
        Self::index_page(con, store, name, path)?;
        Ok(true)
    }

    pub fn sync_page(&self, store: &WikiStore, name: &str, path: Option<&Path>) -> Result<bool> {
        let mut con = self.connect()?;
        let tx = con.transaction()?;
        let changed = Self::sync_page_in_con(&tx, store, name, path)?;
        tx.commit()?;
        Ok(changed)
    }

    pub fn sync_all(&self, store: &WikiStore) -> Result<()> {
        let entries = store.entries();
        let mut con = self.connect()?;
        let tx = con.transaction()?;
        let names: HashSet<&str> = entries.iter().map(|(n, _)| n.as_str()).collect();
        let existing: Vec<String> = {
            let mut stmt = tx.prepare("SELECT page FROM wiki_pages")?;
            let rows = stmt
                .query_map([], |r| r.get(0))?
                .collect::<std::result::Result<Vec<String>, _>>()?;
            rows
        };
        for page in existing {
            if !names.contains(page.as_str()) {
                Self::drop_page(&tx, &page)?;
            }
        }
        for (name, path) in &entries {
            Self::sync_page_in_con(&tx, store, name, Some(path))?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn count(&self) -> Result<usize> {
        let con = self.connect()?;
        let c: i64 = con.query_row("SELECT COUNT(*) FROM wiki_chunks", [], |r| r.get(0))?;
        Ok(c as usize)
    }

    pub fn edges(&self, store: &WikiStore, page: &str) -> Result<Vec<WikiEdge>> {
        self.sync_all(store)?;
        let mut con = self.connect()?;
        let tx = con.transaction()?;
        Self::refresh_edge_statuses(&tx, store)?;
        tx.commit()?;

        let q = page.trim();
        let rows: Vec<WikiEdge> = if !q.is_empty() {
            let canonical = store.resolve(q).map(|(n, _)| n).unwrap_or_else(|| q.to_string());
            let low = canonical.to_lowercase();
            let mut stmt = con.prepare(
                "SELECT src_page, src_fact, predicate, dst_page, status FROM wiki_edges \
                 WHERE LOWER(src_page)=?1 OR LOWER(dst_page)=?2 \
                 ORDER BY src_page, src_fact, predicate, dst_page",
            )?;
            let mapped = stmt
                .query_map(params![low, low], |r| {
                    Ok(WikiEdge {
                        src_page: r.get(0)?,
                        src_fact: r.get(1)?,
                        predicate: r.get(2)?,
                        dst_page: r.get(3)?,
                        status: r.get(4)?,
                    })
                })?
                .collect::<std::result::Result<Vec<_>, _>>()?;
            mapped
        } else {
            let mut stmt = con.prepare(
                "SELECT src_page, src_fact, predicate, dst_page, status FROM wiki_edges \
                 ORDER BY src_page, src_fact, predicate, dst_page",
            )?;
            let mapped = stmt
                .query_map([], |r| {
                    Ok(WikiEdge {
                        src_page: r.get(0)?,
                        src_fact: r.get(1)?,
                        predicate: r.get(2)?,
                        dst_page: r.get(3)?,
                        status: r.get(4)?,
                    })
                })?
                .collect::<std::result::Result<Vec<_>, _>>()?;
            mapped
        };
        Ok(rows)
    }

    pub fn search(&self, store: &WikiStore, query: &str, limit: usize) -> Result<Vec<SearchHit>> {
        let words: Vec<String> = query
            .to_lowercase()
            .split_whitespace()
            .map(|s| s.to_string())
            .collect();
        if words.is_empty() {
            return Ok(Vec::new());
        }
        self.sync_all(store)?;
        let con = self.connect()?;
        let rows = Self::query_chunks(&con, &words)?;
        if rows.is_empty() {
            let trimmed = trim_korean_particle(&words);
            if trimmed != words {
                // 색인에는 사실 줄만 있으므로 본문까지 보는 exact_hits 를 씀
                return Ok(store.exact_hits(&trimmed.join(" "), limit));
            }
        }
        let mut hits: Vec<SearchHit> = rows
            .into_iter()
            .map(|(page, fid, text, src, start, end, ended)| {
                let low = format!("{} {} {}", page, text, src).to_lowercase();
                let score = words.iter().filter(|w| low.contains(w.as_str())).count() as i64;
                let line = format!("[{}] {} | 출처: {} | {}~{}", fid, text, src, start, end);
                SearchHit {
                    ended: ended != 0,
                    neg_score: -score,
                    page,
                    line,
                }
            })
            .collect();
        hits.sort_by(|a, b| {
            a.ended
                .cmp(&b.ended)
                .then_with(|| a.neg_score.cmp(&b.neg_score))
                .then_with(|| a.page.cmp(&b.page))
                .then_with(|| a.line.cmp(&b.line))
        });
        hits.truncate(limit);
        Ok(hits)
    }

    fn query_chunks(
        con: &Connection,
        words: &[String],
    ) -> Result<Vec<(String, String, String, String, String, String, i64)>> {
        let mut conds: Vec<String> = Vec::new();
        let mut vals: Vec<Value> = Vec::new();
        for w in words {
            if w.chars().count() >= 3 {
                conds.push("c.id IN (SELECT rowid FROM wiki_fts WHERE wiki_fts MATCH ?)".into());
                vals.push(Value::Text(format!("\"{}\"", w.replace('"', "\"\""))));
            } else {
                let like = escape_like(w);
                conds.push(
                    "(LOWER(c.text) LIKE ? ESCAPE '\\' OR LOWER(c.src) LIKE ? ESCAPE '\\' OR LOWER(c.page) LIKE ? ESCAPE '\\')"
                        .into(),
                );
                vals.push(Value::Text(like.clone()));
                vals.push(Value::Text(like.clone()));
                vals.push(Value::Text(like));
            }
        }
        let sql = format!(
            r#"SELECT c.page, c.fact_id, c.text, c.src, c.start, c."end", c.ended FROM wiki_chunks c WHERE {}"#,
            conds.join(" AND ")
        );
        let mut stmt = con.prepare(&sql)?;
        let rows = stmt
            .query_map(rusqlite::params_from_iter(vals), |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                    r.get(5)?,
                    r.get(6)?,
                ))
            })?
            .collect::<std::result::Result<Vec<_>, _>>()?;
        Ok(rows)
    }

    // ── Phase 4: raw/ read-only derived index ──

    fn drop_raw(con: &Connection, rel_path: &str) -> Result<()> {
        let mut stmt =
            con.prepare("SELECT id, text, heading, rel_path FROM raw_chunks WHERE rel_path=?1")?;
        let rows: Vec<(i64, String, String, String)> = stmt
            .query_map(params![rel_path], |r| {
                Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
            })?
            .collect::<std::result::Result<Vec<_>, _>>()?;
        for (rid, text, heading, rp) in rows {
            con.execute(
                "INSERT INTO raw_fts(raw_fts, rowid, text, heading, rel_path) VALUES('delete', ?1, ?2, ?3, ?4)",
                params![rid, text, heading, rp],
            )?;
        }
        con.execute("DELETE FROM raw_chunks WHERE rel_path=?1", params![rel_path])?;
        con.execute("DELETE FROM raw_sources WHERE rel_path=?1", params![rel_path])?;
        Ok(())
    }

    fn index_raw_file(con: &Connection, rel_path: &str, abs_path: &Path) -> Result<()> {
        let bytes = match fs::read(abs_path) {
            Ok(b) => b,
            Err(_) => return Ok(()),
        };
        let content = String::from_utf8_lossy(&bytes);
        let (mtime_ns, size) = match file_mtime_size(abs_path) {
            Ok(v) => v,
            Err(_) => return Ok(()),
        };
        let digest = match raw::sha256_file(abs_path) {
            Ok(d) => d,
            Err(_) => return Ok(()),
        };

        Self::drop_raw(con, rel_path)?;
        for (idx_i, (heading, text)) in raw::chunk_markdown(&content, 800).into_iter().enumerate() {
            con.execute(
                "INSERT OR REPLACE INTO raw_chunks(rel_path, chunk_idx, heading, text) VALUES(?1,?2,?3,?4)",
                params![rel_path, idx_i as i64, heading, text],
            )?;
            let rowid = con.last_insert_rowid();
            con.execute(
                "INSERT INTO raw_fts(rowid, text, heading, rel_path) VALUES(?1,?2,?3,?4)",
                params![rowid, text, heading, rel_path],
            )?;
        }
        con.execute(
            "INSERT OR REPLACE INTO raw_sources(rel_path, mtime_ns, size, sha256) VALUES(?1,?2,?3,?4)",
            params![rel_path, mtime_ns, size, digest],
        )?;
        Ok(())
    }

    pub fn rebuild_raw(&self, raw_dir: &Path) -> Result<usize> {
        let files = raw::iter_raw_files(raw_dir);
        let mut con = self.connect()?;
        let tx = con.transaction()?;
        tx.execute("DELETE FROM raw_chunks", [])?;
        tx.execute("DELETE FROM raw_sources", [])?;
        tx.execute("INSERT INTO raw_fts(raw_fts) VALUES('delete-all')", [])?;
        for (rel, full) in &files {
            Self::index_raw_file(&tx, rel, full)?;
        }
        tx.commit()?;
        Ok(files.len())
    }

    pub fn sync_raw(&self, raw_dir: &Path) -> Result<usize> {
        let files = raw::iter_raw_files(raw_dir);
        let mut con = self.connect()?;
        let tx = con.transaction()?;
        let current: HashSet<&str> = files.iter().map(|(r, _)| r.as_str()).collect();
        let existing: Vec<String> = {
            let mut stmt = tx.prepare("SELECT rel_path FROM raw_sources")?;
            let rows = stmt
                .query_map([], |r| r.get(0))?
                .collect::<std::result::Result<Vec<String>, _>>()?;
            rows
        };
        for rp in existing {
            if !current.contains(rp.as_str()) {
                Self::drop_raw(&tx, &rp)?;
            }
        }
        for (rel, full) in &files {
            let cur = match file_mtime_size(full) {
                Ok(v) => v,
                Err(_) => continue,
            };
            let row: Option<(i64, i64)> = tx
                .query_row(
                    "SELECT mtime_ns, size FROM raw_sources WHERE rel_path=?1",
                    params![rel],
                    |r| Ok((r.get(0)?, r.get(1)?)),
                )
                .optional()?;
            if row != Some(cur) {
                Self::index_raw_file(&tx, rel, full)?;
            }
        }
        tx.commit()?;
        Ok(files.len())
    }

    pub fn raw_count(&self) -> Result<usize> {
        let con = self.connect()?;
        let c: i64 = con.query_row("SELECT COUNT(*) FROM raw_chunks", [], |r| r.get(0))?;
        Ok(c as usize)
    }

    pub fn raw_source_paths(&self) -> Result<Vec<String>> {
        let con = self.connect()?;
        let mut stmt = con.prepare("SELECT rel_path FROM raw_sources ORDER BY rel_path")?;
        let rows = stmt
            .query_map([], |r| r.get(0))?
            .collect::<std::result::Result<Vec<String>, _>>()?;
        Ok(rows)
    }

    pub fn page_sources(&self, store: &WikiStore, page: &str) -> Result<Vec<String>> {
        self.sync_all(store)?;
        let con = self.connect()?;
        let mut stmt = con.prepare("SELECT DISTINCT src FROM wiki_chunks WHERE page=?1")?;
        let rows = stmt
            .query_map(params![page], |r| r.get(0))?
            .collect::<std::result::Result<Vec<String>, _>>()?;
        Ok(rows)
    }

    pub fn search_raw(
        &self,
        query: &str,
        scope_paths: Option<&[String]>,
        limit: usize,
    ) -> Result<Vec<RawHit>> {
        let mut words: Vec<String> = query
            .to_lowercase()
            .split_whitespace()
            .map(|s| s.to_string())
            .collect();
        if words.is_empty() {
            return Ok(Vec::new());
        }
        let con = self.connect()?;
        let mut rows = Self::query_raw(&con, &words, scope_paths)?;
        if rows.is_empty() {
            let trimmed = trim_korean_particle(&words);
            if trimmed != words {
                rows = Self::query_raw(&con, &trimmed, scope_paths)?;
                words = trimmed;
            }
        }
        let mut hits: Vec<(i64, String, i64, String, String)> = rows
            .into_iter()
            .map(|(rel_path, chunk_idx, heading, text)| {
                let low = format!("{} {} {}", rel_path, heading, text).to_lowercase();
                let score = words.iter().filter(|w| low.contains(w.as_str())).count() as i64;
                // 예전 색인에 가리지 않은 값이 남아 있을 수 있어 내보낼 때 다시 가림. 자르기 전에 가려야 함
                let clean =
                    raw::redact_secrets(&text.split_whitespace().collect::<Vec<_>>().join(" "));
                (
                    -score,
                    raw::redact_secrets(&rel_path),
                    chunk_idx,
                    raw::redact_secrets(&heading),
                    snippet_around(&clean, &words),
                )
            })
            .collect();
        hits.sort_by(|a, b| {
            a.0.cmp(&b.0)
                .then_with(|| a.1.cmp(&b.1))
                .then_with(|| a.2.cmp(&b.2))
        });
        Ok(hits
            .into_iter()
            .take(limit)
            .map(|(_, rel_path, chunk_idx, heading, snippet)| RawHit {
                rel_path,
                chunk_idx,
                heading,
                snippet,
                scoped: false,
            })
            .collect())
    }

    fn query_raw(
        con: &Connection,
        words: &[String],
        scope_paths: Option<&[String]>,
    ) -> Result<Vec<(String, i64, String, String)>> {
        let mut conds: Vec<String> = Vec::new();
        let mut vals: Vec<Value> = Vec::new();
        if let Some(paths) = scope_paths {
            if !paths.is_empty() {
                let placeholders = vec!["?"; paths.len()].join(",");
                conds.push(format!("c.rel_path IN ({})", placeholders));
                for p in paths {
                    vals.push(Value::Text(p.clone()));
                }
            }
        }
        for w in words {
            if w.chars().count() >= 3 {
                conds.push("c.id IN (SELECT rowid FROM raw_fts WHERE raw_fts MATCH ?)".into());
                vals.push(Value::Text(format!("\"{}\"", w.replace('"', "\"\""))));
            } else {
                let like = escape_like(w);
                conds.push(
                    "(LOWER(c.text) LIKE ? ESCAPE '\\' OR LOWER(c.heading) LIKE ? ESCAPE '\\' OR LOWER(c.rel_path) LIKE ? ESCAPE '\\')"
                        .into(),
                );
                vals.push(Value::Text(like.clone()));
                vals.push(Value::Text(like.clone()));
                vals.push(Value::Text(like));
            }
        }
        let sql = format!(
            "SELECT c.rel_path, c.chunk_idx, c.heading, c.text FROM raw_chunks c WHERE {}",
            conds.join(" AND ")
        );
        let mut stmt = con.prepare(&sql)?;
        let rows = stmt
            .query_map(rusqlite::params_from_iter(vals), |r| {
                Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
            })?
            .collect::<std::result::Result<Vec<_>, _>>()?;
        Ok(rows)
    }
}
