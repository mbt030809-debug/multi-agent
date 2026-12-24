//! Rule-based Read-Time 3-way router (0 extra LLM calls, ~0ms overhead).
//!
//! Routes:
//! - `WIKI_ONLY`: resolved directly by page name or exact wiki match
//! - `ONTOLOGY_WIKI`: ontology intent query + existing `wiki_edges`
//! - `WIKI_THEN_RAG`: 0 exact hits -> FTS5 derived index + Scoped RAG `raw/` fallback
//!
//! In `auto` mode `raw/` is also searched when a query word appears in none of the wiki hits.

use std::collections::HashSet;
use std::path::Path;

use crate::index::{RawHit, WikiEdge, WikiIndex};
use crate::scope;
use crate::store::{SearchHit, WikiStore};

pub const ROUTE_WIKI_ONLY: &str = "WIKI_ONLY";
pub const ROUTE_ONTOLOGY_WIKI: &str = "ONTOLOGY_WIKI";
pub const ROUTE_WIKI_THEN_RAG: &str = "WIKI_THEN_RAG";

const ONTOLOGY_KEYWORDS: [&str; 16] = [
    "원인",
    "의존",
    "영향",
    "관계",
    "연결",
    "제약",
    "금지",
    "대체",
    "depends",
    "caused",
    "fixes",
    "supersedes",
    "constrained",
    "part_of",
    "edge",
    "graph",
];

#[derive(Debug, Clone)]
pub struct RoutedResult {
    pub route: String,
    pub hits: Vec<SearchHit>,
    pub edges: Vec<WikiEdge>,
    pub raw_hits: Vec<RawHit>,
    pub text: String,
}

pub fn has_ontology_intent(query: &str) -> bool {
    let ql = query.to_lowercase();
    ONTOLOGY_KEYWORDS.iter().any(|k| ql.contains(k))
}

fn matched_pages(store: &WikiStore, query: &str) -> Vec<String> {
    let ql = query.to_lowercase();
    let words: Vec<&str> = ql.split_whitespace().collect();
    if words.is_empty() {
        return Vec::new();
    }
    let mut out = Vec::new();
    for (name, _) in store.entries() {
        let nl = name.to_lowercase();
        let base = nl.rsplit('/').next().unwrap_or(&nl);
        if words
            .iter()
            .any(|w| nl.contains(w) || w.contains(&nl) || (base.chars().count() >= 2 && w.contains(base)))
        {
            out.push(name);
        }
    }
    out
}

fn collect_edges(
    store: &WikiStore,
    idx: &WikiIndex,
    pages: &[String],
    query: &str,
) -> Vec<WikiEdge> {
    let mut seen: HashSet<(String, String, String, String)> = HashSet::new();
    let mut out = Vec::new();
    let targets: Vec<&str> = if pages.is_empty() {
        vec![""]
    } else {
        pages.iter().map(|s| s.as_str()).collect()
    };
    for pg in targets {
        if let Ok(edges) = idx.edges(store, pg) {
            for e in edges {
                let key = (
                    e.src_page.clone(),
                    e.src_fact.clone(),
                    e.predicate.clone(),
                    e.dst_page.clone(),
                );
                if seen.insert(key) {
                    out.push(e);
                }
            }
        }
    }
    if pages.is_empty() && !out.is_empty() {
        let ql = query.to_lowercase();
        let words: Vec<&str> = ql.split_whitespace().collect();
        let filtered: Vec<WikiEdge> = out
            .iter()
            .filter(|e| {
                let hay = format!("{} {} {}", e.src_page, e.dst_page, e.predicate).to_lowercase();
                words.iter().any(|w| hay.contains(w))
            })
            .cloned()
            .collect();
        if !filtered.is_empty() {
            return filtered;
        }
    }
    out
}

/// Decide routing path (`WIKI_ONLY` | `ONTOLOGY_WIKI` | `WIKI_THEN_RAG`).
pub fn route(store: &WikiStore, idx: &WikiIndex, query: &str, mode: &str) -> &'static str {
    let m = mode.trim().to_lowercase();
    match m.as_str() {
        "wiki" => return ROUTE_WIKI_ONLY,
        "ontology" => return ROUTE_ONTOLOGY_WIKI,
        "rag" => return ROUTE_WIKI_THEN_RAG,
        _ => {}
    }

    if query.split_whitespace().next().is_none() {
        return ROUTE_WIKI_ONLY;
    }

    let pages = matched_pages(store, query);
    if has_ontology_intent(query) {
        let edges = collect_edges(store, idx, &pages, query);
        if !edges.is_empty() {
            return ROUTE_ONTOLOGY_WIKI;
        }
    }

    if !pages.is_empty() || !store.exact_hits(query, 1).is_empty() {
        return ROUTE_WIKI_ONLY;
    }

    ROUTE_WIKI_THEN_RAG
}

/// 위키 결과가 없거나, 어느 결과에도 안 나오는 검색어가 있는지. 뒤에 붙은 조사는 떼고 봄.
fn uncovered(query: &str, hits: &[SearchHit]) -> bool {
    if hits.is_empty() {
        return true;
    }
    let found = hits
        .iter()
        .map(|h| format!("{} {}", h.page, h.line))
        .collect::<Vec<_>>()
        .join(" ")
        .to_lowercase();
    query.to_lowercase().split_whitespace().any(|w| {
        let count = w.chars().count();
        let stem: String = w.chars().take(count.saturating_sub(1)).collect();
        !found.contains(w) && !(count >= 3 && found.contains(&stem))
    })
}

/// Execute routed search and format human-readable output matching Python `router.routed_search`.
pub fn routed_search(
    store: &WikiStore,
    idx: &WikiIndex,
    raw_dir: Option<&Path>,
    query: &str,
    limit: usize,
    mode: &str,
) -> RoutedResult {
    let chosen = route(store, idx, query, mode);
    let pages = matched_pages(store, query);
    let mut edges: Vec<WikiEdge> = Vec::new();
    let mut raw_hits: Vec<RawHit> = Vec::new();

    let mut hits = store.exact_hits(query, limit);
    if hits.is_empty() {
        hits = idx.search(store, query, limit).unwrap_or_default();
    }
    let mut hit_pages = pages;
    for h in &hits {
        if !hit_pages.contains(&h.page) {
            hit_pages.push(h.page.clone());
        }
    }
    if chosen == ROUTE_ONTOLOGY_WIKI {
        edges = collect_edges(store, idx, &hit_pages, query);
    }
    // 위키 결과에 없는 검색어가 있으면 경로와 상관없이 원문도 찾음 (페이지 이름만 걸린 질문 포함).
    // 사용자가 wiki·ontology 를 직접 고른 때는 원문을 찾지 않음
    let want_raw = match mode.trim().to_lowercase().as_str() {
        "wiki" | "ontology" => false,
        "rag" => true,
        _ => uncovered(query, &hits),
    };
    if want_raw {
        raw_hits = scope::scoped_search(query, &hit_pages, store, idx, raw_dir, limit.min(8))
            .unwrap_or_default();
    }

    let mut lines: Vec<String> = hits
        .iter()
        .map(|h| format!("{} | {}", h.page, h.line))
        .collect();
    // 끝난 관계를 현재 관계처럼 보이지 않게 뺌 (edges 에는 상태와 함께 남음)
    let rel_str = edges
        .iter()
        .filter(|e| e.status != "ended")
        .take(10)
        .map(|e| format!("{} --{}--> {}", e.src_page, e.predicate, e.dst_page))
        .collect::<Vec<_>>()
        .join(", ");
    if !rel_str.is_empty() {
        lines.push(format!("관계: {}", rel_str));
    }
    if !raw_hits.is_empty() {
        for rh in raw_hits.iter().take(5) {
            let hd = if rh.heading.is_empty() {
                String::new()
            } else {
                format!(" ({})", rh.heading)
            };
            lines.push(format!("원문(raw): {}{} — {}", rh.rel_path, hd, rh.snippet));
        }
    }

    let body = if lines.is_empty() {
        "일치하는 사실이 없습니다".to_string()
    } else {
        lines.join("\n")
    };
    let text = format!("{}\n[경로: {}]", body, chosen);

    RoutedResult {
        route: chosen.to_string(),
        hits,
        edges,
        raw_hits,
        text,
    }
}
