use std::path::{Path, PathBuf};

use mbta_wiki_rs::config::{self, SharedConfig};
use mbta_wiki_rs::doc_parser::{self, ParsedDocument};
use mbta_wiki_rs::index::{RawHit, WikiEdge, WikiIndex};
use mbta_wiki_rs::ingest::{
    self, ClaudeStatus, CommitIngestRequest, CommitIngestResult, IngestPreview,
};
use mbta_wiki_rs::ontology;
use mbta_wiki_rs::router;
use mbta_wiki_rs::store::{self, SearchHit, WikiStore};
use serde::Serialize;
use tauri::Manager;

pub type GuiConfig = SharedConfig;

fn load_config() -> GuiConfig {
    config::load()
}

fn persist_config(cfg: &GuiConfig) -> Result<(), String> {
    config::save(cfg)
}

fn make_store(cfg: &GuiConfig) -> WikiStore {
    let wiki_dir = PathBuf::from(&cfg.wiki_dir);
    let lock_file = WikiStore::default_lock_file(&wiki_dir);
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
    let cfg = config::fill_empty_paths(cfg);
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
async fn wiki_graph() -> Result<mbta_wiki_rs::web::WikiGraph, String> {
    let cfg = load_config();
    tauri::async_runtime::spawn_blocking(move || {
        let store = make_store(&cfg);
        let idx = WikiIndex::new(&cfg.db_path);
        mbta_wiki_rs::web::build_wiki_graph(&store, &idx)
    })
    .await
    .map_err(|e| e.to_string())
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

#[derive(Debug, Serialize)]
pub struct McpBridgeStatus {
    pub binary_path: Option<String>,
    pub config_path: String,
    pub claude_available: bool,
    pub registered: bool,
    pub command: String,
    pub message: String,
}

#[derive(Debug, Serialize)]
pub struct McpRegisterResult {
    pub ok: bool,
    pub message: String,
    pub status: McpBridgeStatus,
}

fn mcp_binary_name() -> &'static str {
    if cfg!(windows) {
        "mbta-wiki.exe"
    } else {
        "mbta-wiki"
    }
}

fn find_mcp_binary(resource_dir: Option<&Path>) -> Option<PathBuf> {
    let bin_name = mcp_binary_name();
    let mut candidates: Vec<PathBuf> = Vec::new();
    if let Ok(exe) = std::env::current_exe() {
        if let Some(parent) = exe.parent() {
            candidates.push(parent.join(bin_name));
            candidates.push(parent.join("bin").join(bin_name));
            candidates.push(parent.join("resources").join(bin_name));
        }
    }
    if let Some(res) = resource_dir {
        candidates.push(res.join(bin_name));
        candidates.push(res.join("bin").join(bin_name));
    }
    for cand in candidates {
        if cand.is_file() {
            return Some(cand);
        }
    }
    // PATH 탐색
    if let Ok(path_env) = std::env::var("PATH") {
        for dir in std::env::split_paths(&path_env) {
            let p = dir.join(bin_name);
            if p.is_file() {
                return Some(p);
            }
        }
    }
    None
}

fn run_claude_cmd(args: &[&str]) -> Result<std::process::Output, String> {
    match ingest::quiet_command("claude").args(args).output() {
        Ok(out) => Ok(out),
        Err(e) if cfg!(windows) => {
            let mut full = vec!["/C", "claude"];
            full.extend_from_slice(args);
            ingest::quiet_command("cmd")
                .args(&full)
                .output()
                .map_err(|e2| format!("{e}; cmd fallback: {e2}"))
        }
        Err(e) => Err(e.to_string()),
    }
}

fn build_mcp_status(resource_dir: Option<&Path>) -> McpBridgeStatus {
    let bin = find_mcp_binary(resource_dir);
    let bin_str = bin.as_ref().map(|p| p.to_string_lossy().into_owned());
    let cmd_bin = bin_str
        .as_deref()
        .unwrap_or_else(|| mcp_binary_name());
    let command = format!("claude mcp add -s user mbta-wiki -- \"{}\" mcp", cmd_bin);
    let cfg_path = config::config_path().to_string_lossy().into_owned();
    let claude_ok = ingest::check_claude_cli().available;

    let mut registered = false;
    let mut message = if bin_str.is_some() {
        "동봉된 mbta-wiki CLI/MCP 바이너리가 감지되었습니다.".to_string()
    } else {
        "mbta-wiki 바이너리를 찾지 못했습니다. GUI와 같은 폴더에 mbta-wiki를 두거나 PATH에 등록하세요."
            .to_string()
    };

    if claude_ok {
        if let Ok(out) = run_claude_cmd(&["mcp", "list"]) {
            let text = format!(
                "{}\n{}",
                String::from_utf8_lossy(&out.stdout),
                String::from_utf8_lossy(&out.stderr)
            );
            if text.contains("mbta-wiki") {
                registered = true;
                message = "Claude Code에 mbta-wiki MCP가 등록되어 있으며 GUI 설정을 자동 공유합니다."
                    .to_string();
            }
        }
    } else {
        message = "Claude Code CLI(`claude`)가 감지되지 않았습니다. 설치 후 자동 등록할 수 있습니다."
            .to_string();
    }

    McpBridgeStatus {
        binary_path: bin_str,
        config_path: cfg_path,
        claude_available: claude_ok,
        registered,
        command,
        message,
    }
}

#[tauri::command]
async fn get_mcp_status(app: tauri::AppHandle) -> Result<McpBridgeStatus, String> {
    let res_dir = app.path().resource_dir().ok();
    tauri::async_runtime::spawn_blocking(move || build_mcp_status(res_dir.as_deref()))
        .await
        .map_err(|e| e.to_string())
}

#[tauri::command]
async fn register_claude_mcp(app: tauri::AppHandle) -> Result<McpRegisterResult, String> {
    let res_dir = app.path().resource_dir().ok();
    tauri::async_runtime::spawn_blocking(move || {
        // 공유 설정 파일을 먼저 디스크에 보장해 MCP가 즉시 읽을 수 있게 함
        let cfg = load_config();
        let _ = persist_config(&cfg);

        let Some(bin) = find_mcp_binary(res_dir.as_deref()) else {
            let status = build_mcp_status(res_dir.as_deref());
            return McpRegisterResult {
                ok: false,
                message: "mbta-wiki 바이너리를 찾을 수 없습니다. 설치 폴더 또는 PATH를 확인하세요."
                    .to_string(),
                status,
            };
        };
        let bin_str = bin.to_string_lossy().into_owned();
        // 기존 등록이 있으면 갱신을 위해 제거 시도 (오류 무시)
        let _ = run_claude_cmd(&["mcp", "remove", "-s", "user", "mbta-wiki"]);
        match run_claude_cmd(&["mcp", "add", "-s", "user", "mbta-wiki", "--", &bin_str, "mcp"]) {
            Ok(out) if out.status.success() => {
                let status = build_mcp_status(res_dir.as_deref());
                McpRegisterResult {
                    ok: true,
                    message: format!("Claude Code MCP 등록 완료 ({})", bin_str),
                    status,
                }
            }
            Ok(out) => {
                let err = format!(
                    "{} {}",
                    String::from_utf8_lossy(&out.stderr).trim(),
                    String::from_utf8_lossy(&out.stdout).trim()
                );
                let status = build_mcp_status(res_dir.as_deref());
                McpRegisterResult {
                    ok: false,
                    message: format!("등록 실패: {}", err.trim()),
                    status,
                }
            }
            Err(e) => {
                let status = build_mcp_status(res_dir.as_deref());
                McpRegisterResult {
                    ok: false,
                    message: format!("claude 실행 실패: {}", e),
                    status,
                }
            }
        }
    })
    .await
    .map_err(|e| e.to_string())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .invoke_handler(tauri::generate_handler![
            get_config,
            save_config,
            check_claude_cli,
            get_mcp_status,
            register_claude_mcp,
            parse_document,
            extract_document_with_claude,
            commit_ingest_preview,
            wiki_search,
            wiki_list,
            wiki_page,
            wiki_graph,
            wiki_rebuild,
        ])
        .run(tauri::generate_context!())
        .expect("error while running MbtA Wiki GUI");
}
