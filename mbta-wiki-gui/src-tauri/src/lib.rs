use std::fs;
use std::path::{Path, PathBuf};

use mbta_wiki_rs::doc_parser::{self, ParsedDocument};
use mbta_wiki_rs::index::{RawHit, WikiEdge, WikiIndex};
use mbta_wiki_rs::ingest::{
    self, ClaudeStatus, CommitIngestRequest, CommitIngestResult, IngestPreview,
};
use mbta_wiki_rs::ontology;
use mbta_wiki_rs::router;
use mbta_wiki_rs::store::{self, SearchHit, WikiStore};
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GuiConfig {
    pub wiki_dir: String,
    pub raw_dir: String,
    pub db_path: String,
    pub claude_model: String,
}

impl Default for GuiConfig {
    fn default() -> Self {
        let home = ingest::default_user_home();
        let base = home.join(".local/share/mbta");
        Self {
            wiki_dir: base.join("wiki").to_string_lossy().into_owned(),
            raw_dir: base.join("raw").to_string_lossy().into_owned(),
            db_path: base.join("wiki-index.db").to_string_lossy().into_owned(),
            claude_model: String::new(),
        }
    }
}

fn config_file_path() -> PathBuf {
    ingest::default_user_home()
        .join(".config")
        .join("mbta-wiki-gui")
        .join("config.json")
}

fn load_config() -> GuiConfig {
    let path = config_file_path();
    fs::read_to_string(&path)
        .ok()
        .and_then(|s| serde_json::from_str::<GuiConfig>(&s).ok())
        .unwrap_or_default()
}

fn persist_config(cfg: &GuiConfig) -> Result<(), String> {
    let path = config_file_path();
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let body = serde_json::to_string_pretty(cfg).map_err(|e| e.to_string())?;
    fs::write(&path, body).map_err(|e| e.to_string())
}

fn make_store(cfg: &GuiConfig) -> WikiStore {
    let wiki_dir = PathBuf::from(&cfg.wiki_dir);
    let lock_file = wiki_dir.join(".wiki.lock");
    WikiStore::new(wiki_dir, lock_file)
}

#[derive(Debug, Serialize)]
pub struct SearchResponse {
    pub route: String,
    pub hits: Vec<SearchHit>,
    pub edges: Vec<WikiEdge>,
    pub raw_hits: Vec<RawHit>,
    pub text: String,
}

#[derive(Debug, Serialize)]
pub struct WikiPageSummary {
    pub name: String,
    pub class: String,
    pub active_facts: usize,
    pub ended_facts: usize,
}

#[derive(Debug, Serialize)]
pub struct FactItem {
    pub id: String,
    pub text: String,
    pub source: String,
    pub start: String,
    pub end: String,
    pub relation: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct WikiPageDetail {
    pub name: String,
    pub class: String,
    pub facts: Vec<FactItem>,
    pub backlinks: Vec<String>,
    pub edges: Vec<WikiEdge>,
}

#[derive(Debug, Serialize)]
pub struct RebuildStats {
    pub wiki_chunks: usize,
    pub raw_chunks: usize,
}

#[tauri::command]
fn get_config() -> GuiConfig {
    load_config()
}

#[tauri::command]
fn save_config(cfg: GuiConfig) -> Result<GuiConfig, String> {
    persist_config(&cfg)?;
    Ok(cfg)
}

#[tauri::command]
async fn check_claude_cli() -> Result<ClaudeStatus, String> {
    tauri::async_runtime::spawn_blocking(ingest::check_claude_cli)
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn parse_document(path: String) -> Result<ParsedDocument, String> {
    tauri::async_runtime::spawn_blocking(move || {
        doc_parser::parse_file(Path::new(&path)).map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn extract_document_with_claude(
    doc: ParsedDocument,
    model: Option<String>,
    use_claude: bool,
) -> Result<IngestPreview, String> {
    let cfg = load_config();
    tauri::async_runtime::spawn_blocking(move || {
        let store = make_store(&cfg);
        let existing: Vec<String> = store.entries().into_iter().map(|(n, _)| n).collect();
        let m = model
            .filter(|s| !s.trim().is_empty())
            .or_else(|| {
                if cfg.claude_model.trim().is_empty() {
                    None
                } else {
                    Some(cfg.claude_model.clone())
                }
            });
        if use_claude {
            ingest::extract_with_claude(&doc, &existing, m.as_deref())
        } else {
            ingest::fallback_preview(&doc, m.as_deref(), "로컬 파싱 초안 모드".to_string())
        }
    })
    .await
    .map_err(|e| e.to_string())
}

#[tauri::command]
async fn commit_ingest_preview(req: CommitIngestRequest) -> Result<CommitIngestResult, String> {
    let cfg = load_config();
    tauri::async_runtime::spawn_blocking(move || {
        ingest::commit_ingest(
            &req,
            Path::new(&cfg.wiki_dir),
            Path::new(&cfg.raw_dir),
            Path::new(&cfg.db_path),
        )
        .map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn wiki_search(
    query: String,
    mode: String,
    limit: usize,
) -> Result<SearchResponse, String> {
    let cfg = load_config();
    tauri::async_runtime::spawn_blocking(move || {
        let store = make_store(&cfg);
        let idx = WikiIndex::new(&cfg.db_path);
        let raw_dir = PathBuf::from(&cfg.raw_dir);
        let raw_opt = if raw_dir.is_dir() {
            Some(raw_dir.as_path())
        } else {
            None
        };
        let res = router::routed_search(&store, &idx, raw_opt, &query, limit.max(1), &mode);
        SearchResponse {
            route: res.route,
            hits: res.hits,
            edges: res.edges,
            raw_hits: res.raw_hits,
            text: res.text,
        }
    })
    .await
    .map_err(|e| e.to_string())
}

#[tauri::command]
async fn wiki_list() -> Result<Vec<WikiPageSummary>, String> {
    let cfg = load_config();
    tauri::async_runtime::spawn_blocking(move || {
        let store = make_store(&cfg);
        let mut out = Vec::new();
        for (name, path) in store.entries() {
            let facts = store::parse_file_facts(&path).unwrap_or_default();
            let active_facts = facts.iter().filter(|f| f.end.is_empty()).count();
            let ended_facts = facts.len() - active_facts;
            out.push(WikiPageSummary {
                class: ontology::infer_class(&name).unwrap_or("Component").to_string(),
                name,
                active_facts,
                ended_facts,
            });
        }
        out
    })
    .await
    .map_err(|e| e.to_string())
}

#[tauri::command]
async fn wiki_page(name: String) -> Result<WikiPageDetail, String> {
    let cfg = load_config();
    tauri::async_runtime::spawn_blocking(move || {
        let store = make_store(&cfg);
        let idx = WikiIndex::new(&cfg.db_path);
        let Some((resolved_name, path)) = store.resolve(&name) else {
            return Err(format!("페이지를 찾을 수 없습니다: {}", name));
        };
        let parsed = store::parse_file_facts(&path).unwrap_or_default();
        let facts = parsed
            .into_iter()
            .map(|f| {
                let relation = if !f.rel_pred.is_empty() && !f.rel_target.is_empty() {
                    Some(format!("{} -> {}", f.rel_pred, f.rel_target))
                } else {
                    None
                };
                FactItem {
                    id: f.fact_id,
                    text: f.text,
                    source: f.src,
                    start: f.start,
                    end: f.end,
                    relation,
                }
            })
            .collect();
        let backlinks = store.backlinks(&resolved_name);
        let edges = idx.edges(&store, &resolved_name).unwrap_or_default();
        Ok(WikiPageDetail {
            class: ontology::infer_class(&resolved_name).unwrap_or("Component").to_string(),
            name: resolved_name,
            facts,
            backlinks,
            edges,
        })
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn wiki_rebuild() -> Result<RebuildStats, String> {
    let cfg = load_config();
    tauri::async_runtime::spawn_blocking(move || {
        let store = make_store(&cfg);
        let idx = WikiIndex::new(&cfg.db_path);
        let wiki_chunks = idx.rebuild(&store).map_err(|e| e.to_string())?;
        let raw_dir = PathBuf::from(&cfg.raw_dir);
        let raw_chunks = if raw_dir.is_dir() {
            idx.rebuild_raw(&raw_dir).map_err(|e| e.to_string())?
        } else {
            0
        };
        Ok(RebuildStats {
            wiki_chunks,
            raw_chunks,
        })
    })
    .await
    .map_err(|e| e.to_string())?
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .invoke_handler(tauri::generate_handler![
            get_config,
            save_config,
            check_claude_cli,
            parse_document,
            extract_document_with_claude,
            commit_ingest_preview,
            wiki_search,
            wiki_list,
            wiki_page,
            wiki_rebuild,
        ])
        .run(tauri::generate_context!())
        .expect("error while running MbtA Wiki GUI");
}
