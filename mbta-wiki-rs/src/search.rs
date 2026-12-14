//! Hybrid wiki search: exact match first, FTS5 derived index fallback on 0 hits.

use crate::index::WikiIndex;
use crate::store::{SearchHit, WikiStore};

pub fn hybrid_search(store: &WikiStore, idx: &WikiIndex, query: &str, limit: usize) -> Vec<SearchHit> {
    let hits = store.exact_hits(query, limit);
    if !hits.is_empty() {
        return hits;
    }
    idx.search(store, query, limit).unwrap_or_default()
}
