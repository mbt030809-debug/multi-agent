//! Scoped RAG: narrow `raw/` search using wiki page sources and 1-hop ontology neighbors.

use std::collections::HashSet;
use std::path::Path;
use std::sync::OnceLock;

use regex::Regex;

use crate::error::Result;
use crate::index::{RawHit, WikiIndex};
use crate::raw;
use crate::store::WikiStore;

fn date_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\b(\d{4}-\d{2}-\d{2})\b").unwrap())
}

fn file_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)([A-Za-z0-9_./\-]+\.(?:md|txt|log|json|ya?ml))").unwrap())
}

fn basename_slash(s: &str) -> &str {
    s.rsplit('/').next().unwrap_or(s)
}

fn stem_of(base: &str) -> &str {
    match base.rfind('.') {
        Some(idx) if idx > 0 => &base[..idx],
        _ => base,
    }
}

/// Extract matching `raw_sources` rel_paths from wiki pages and their 1-hop ontology neighbors.
pub fn extract_scope_paths(
    pages: &[String],
    store: &WikiStore,
    idx: &WikiIndex,
) -> Result<Vec<String>> {
    if pages.is_empty() {
        return Ok(Vec::new());
    }
    let mut expanded: Vec<String> = Vec::new();
    for p in pages {
        if !expanded.contains(p) {
            expanded.push(p.clone());
        }
    }
    let initial = expanded.clone();
    for pg in initial {
        for e in idx.edges(store, &pg)? {
            for cand in [e.src_page, e.dst_page] {
                if !cand.is_empty() && !expanded.contains(&cand) {
                    expanded.push(cand);
                }
            }
        }
    }

    let mut hints: HashSet<String> = HashSet::new();
    for pg in &expanded {
        let base = basename_slash(pg).to_lowercase();
        if base.chars().count() >= 2 {
            hints.insert(base);
        }
        for src in idx.page_sources(store, pg)? {
            for caps in date_re().captures_iter(&src) {
                hints.insert(caps[1].to_string());
            }
            for caps in file_re().captures_iter(&src) {
                let norm = caps[1].to_lowercase().replace('\\', "/");
                let bn = basename_slash(&norm).to_string();
                hints.insert(norm);
                hints.insert(bn);
            }
        }
    }

    if hints.is_empty() {
        return Ok(Vec::new());
    }
    let all_raw = idx.raw_source_paths()?;
    let mut matched = Vec::new();
    for rp in all_raw {
        let rpl = rp.to_lowercase();
        let base = basename_slash(&rpl);
        let stem = stem_of(base);
        if hints.iter().any(|h| rpl.contains(h.as_str()) || h == base || h == stem) {
            matched.push(rp);
        }
    }
    Ok(matched)
}

/// Scoped RAG search over `raw/` with fallback to full `raw/` when scoped hits are empty.
pub fn scoped_search(
    query: &str,
    pages: &[String],
    store: &WikiStore,
    idx: &WikiIndex,
    raw_dir: Option<&Path>,
    limit: usize,
) -> Result<Vec<RawHit>> {
    let default_owned;
    let rdir = match raw_dir {
        Some(d) => Some(d),
        None => {
            default_owned = raw::default_raw_dir(&store.wiki_dir);
            default_owned.as_deref()
        }
    };
    let rdir = match rdir {
        Some(d) if d.is_dir() => d,
        _ => return Ok(Vec::new()),
    };

    idx.sync_raw(rdir)?;

    if !pages.is_empty() {
        let scopes = extract_scope_paths(pages, store, idx)?;
        if !scopes.is_empty() {
            let mut hits = idx.search_raw(query, Some(&scopes), limit)?;
            if !hits.is_empty() {
                for h in &mut hits {
                    h.scoped = true;
                }
                return Ok(hits);
            }
        }
    }

    let mut hits = idx.search_raw(query, None, limit)?;
    for h in &mut hits {
        h.scoped = false;
    }
    Ok(hits)
}
