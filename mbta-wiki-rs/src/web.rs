//! 내장 웹 GUI 서버 (`mbta-wiki serve`).
//! `libwebkit2gtk`가 없거나 `glibc 2.28` 등 구형 리눅스 서버 환경에서도
//! musl 정적 바이너리 1개만으로 브라우저에서 Tauri GUI와 100% 동일한 화면을 제공한다.

use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicU64, Ordering};

use base64::Engine as _;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tiny_http::{Header, Method, Response, Server, StatusCode};

use crate::config::{self, SharedConfig};
use crate::doc_parser::{self, ParsedDocument};
use crate::index::{RawHit, WikiEdge, WikiIndex};
use crate::ingest::{self, CommitIngestRequest};
use crate::lint;
use crate::ontology;
use crate::router;
use crate::store::{self, SearchHit, WikiStore};

const UI_HTML: &str = include_str!("../../mbta-wiki-gui/ui/index.html");
const UI_CSS: &str = include_str!("../../mbta-wiki-gui/ui/style.css");
const UI_JS: &str = include_str!("../../mbta-wiki-gui/ui/app.js");

#[derive(Debug, Serialize)]
struct SearchResponse {
    route: String,
    hits: Vec<SearchHit>,
    edges: Vec<WikiEdge>,
    raw_hits: Vec<RawHit>,
    text: String,
}

#[derive(Debug, Serialize)]
struct WikiPageSummary {
    name: String,
    class: String,
    active_facts: usize,
    ended_facts: usize,
}

#[derive(Debug, Serialize)]
struct FactItem {
    id: String,
    text: String,
    source: String,
    start: String,
    end: String,
    relation: Option<String>,
}

#[derive(Debug, Serialize)]
struct WikiPageDetail {
    name: String,
    class: String,
    facts: Vec<FactItem>,
    backlinks: Vec<String>,
    edges: Vec<WikiEdge>,
}

#[derive(Debug, Clone, Serialize)]
pub struct GraphNode {
    pub id: String,
    pub class: String,
    pub active_facts: usize,
    pub missing: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct GraphEdge {
    pub src: String,
    pub dst: String,
    pub predicate: String,
    pub kind: String, // "ontology" | "wikilink"
    pub status: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct WikiGraph {
    pub nodes: Vec<GraphNode>,
    pub edges: Vec<GraphEdge>,
}

/// 전체 위키 페이지 노드 + 온톨로지 명시 관계 + 일반 `[[위키링크]]` 를 묶은 전체 관계도 데이터.
pub fn build_wiki_graph(store: &WikiStore, idx: &WikiIndex) -> WikiGraph {
    use std::collections::{BTreeMap, HashSet};

    let mut nodes_map: BTreeMap<String, GraphNode> = BTreeMap::new();
    let mut wikilink_pairs: HashSet<(String, String)> = HashSet::new();

    for (name, path) in store.entries() {
        let facts = store::parse_file_facts(&path).unwrap_or_default();
        let active_facts = facts.iter().filter(|f| f.end.is_empty()).count();
        nodes_map.insert(
            name.clone(),
            GraphNode {
                class: ontology::infer_class(&name)
                    .unwrap_or("Component")
                    .to_string(),
                id: name.clone(),
                active_facts,
                missing: false,
            },
        );
        if let Ok(raw_text) = fs::read_to_string(&path) {
            for link in store::wiki_links(&raw_text) {
                let target = store
                    .resolve(&link)
                    .map(|(n, _)| n)
                    .unwrap_or_else(|| link.clone());
                if !target.is_empty() && target != name {
                    wikilink_pairs.insert((name.clone(), target));
                }
            }
        }
    }

    let mut edges: Vec<GraphEdge> = Vec::new();
    let mut ontology_pairs: HashSet<(String, String)> = HashSet::new();
    if let Ok(ont_edges) = idx.edges(store, "") {
        for e in ont_edges {
            if e.src_page.is_empty() || e.dst_page.is_empty() {
                continue;
            }
            ontology_pairs.insert((e.src_page.clone(), e.dst_page.clone()));
            for ep in [&e.src_page, &e.dst_page] {
                nodes_map.entry(ep.clone()).or_insert_with(|| GraphNode {
                    id: ep.clone(),
                    class: ontology::infer_class(ep)
                        .unwrap_or("Component")
                        .to_string(),
                    active_facts: 0,
                    missing: true,
                });
            }
            edges.push(GraphEdge {
                src: e.src_page,
                dst: e.dst_page,
                predicate: e.predicate,
                kind: "ontology".to_string(),
                status: e.status,
            });
        }
    }

    for (src, dst) in wikilink_pairs {
        if ontology_pairs.contains(&(src.clone(), dst.clone())) {
            continue;
        }
        nodes_map.entry(dst.clone()).or_insert_with(|| GraphNode {
            id: dst.clone(),
            class: ontology::infer_class(&dst)
                .unwrap_or("Component")
                .to_string(),
            active_facts: 0,
            missing: true,
        });
        edges.push(GraphEdge {
            src,
            dst,
            predicate: "link".to_string(),
            kind: "wikilink".to_string(),
            status: "active".to_string(),
        });
    }

    WikiGraph {
        nodes: nodes_map.into_values().collect(),
        edges,
    }
}

#[derive(Debug, Serialize)]
struct RebuildStats {
    wiki_chunks: usize,
    raw_chunks: usize,
}

#[derive(Debug, Serialize)]
struct McpBridgeStatus {
    binary_path: Option<String>,
    config_path: String,
    claude_available: bool,
    registered: bool,
    command: String,
    message: String,
}

#[derive(Debug, Serialize)]
struct McpRegisterResult {
    ok: bool,
    message: String,
    status: McpBridgeStatus,
}

#[derive(Debug, Deserialize)]
struct UploadDocRequest {
    filename: String,
    data_base64: String,
}

fn make_store(cfg: &SharedConfig) -> WikiStore {
    let wiki_dir = PathBuf::from(&cfg.wiki_dir);
    let lock_file = wiki_dir.join(".wiki.lock");
    WikiStore::new(wiki_dir, lock_file)
}

fn current_binary_path() -> Option<String> {
    std::env::current_exe()
        .ok()
        .map(|p| p.to_string_lossy().into_owned())
}

fn run_claude_cmd(args: &[&str]) -> Result<std::process::Output, String> {
    match Command::new("claude").args(args).output() {
        Ok(out) => Ok(out),
        Err(e) if cfg!(windows) => {
            let mut full = vec!["/C", "claude"];
            full.extend_from_slice(args);
            Command::new("cmd")
                .args(&full)
                .output()
                .map_err(|e2| format!("{e}; cmd fallback: {e2}"))
        }
        Err(e) => Err(e.to_string()),
    }
}

fn build_mcp_status() -> McpBridgeStatus {
    let bin_str = current_binary_path();
    let cmd_bin = bin_str.as_deref().unwrap_or("mbta-wiki");
    let command = format!("claude mcp add -s user mbta-wiki -- \"{}\" mcp", cmd_bin);
    let cfg_path = config::config_path().to_string_lossy().into_owned();
    let claude_ok = ingest::check_claude_cli().available;

    let mut registered = false;
    let mut message = "현재 실행 중인 mbta-wiki 정적 바이너리가 CLI/MCP 서버를 겸합니다.".to_string();

    if claude_ok {
        if let Ok(out) = run_claude_cmd(&["mcp", "list"]) {
            let text = format!(
                "{}\n{}",
                String::from_utf8_lossy(&out.stdout),
                String::from_utf8_lossy(&out.stderr)
            );
            if text.contains("mbta-wiki") {
                registered = true;
                message = "Claude Code에 mbta-wiki MCP가 등록되어 있으며 웹 GUI 설정을 자동 공유합니다."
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

fn upload_root() -> std::path::PathBuf {
    std::env::temp_dir().join("mbta-wiki-uploads")
}

fn sanitize_filename(name: &str) -> String {
    let base = Path::new(name)
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("document.txt");
    let cleaned: String = base
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_' | ' ') || !c.is_ascii() {
                c
            } else {
                '_'
            }
        })
        .collect();
    if cleaned.is_empty() {
        "document.txt".to_string()
    } else {
        cleaned
    }
}

/// API 커맨드 디스패처 (Tauri `invoke` 커맨드 12종 + `upload_document` 와 동일한 JSON 입출력).
pub fn dispatch_api(cmd: &str, body: Value) -> Result<Value, String> {
    match cmd {
        "get_config" => serde_json::to_value(config::load()).map_err(|e| e.to_string()),

        "save_config" => {
            let cfg_val = body.get("cfg").cloned().unwrap_or(body);
            let cfg: SharedConfig = serde_json::from_value(cfg_val).map_err(|e| e.to_string())?;
            config::save(&cfg)?;
            serde_json::to_value(cfg).map_err(|e| e.to_string())
        }

        "check_claude_cli" => {
            serde_json::to_value(ingest::check_claude_cli()).map_err(|e| e.to_string())
        }

        "get_mcp_status" => serde_json::to_value(build_mcp_status()).map_err(|e| e.to_string()),

        "register_claude_mcp" => {
            let cfg = config::load();
            let _ = config::save(&cfg);
            let Some(bin_str) = current_binary_path() else {
                let status = build_mcp_status();
                return serde_json::to_value(McpRegisterResult {
                    ok: false,
                    message: "실행 중인 mbta-wiki 경로를 확인할 수 없습니다.".to_string(),
                    status,
                })
                .map_err(|e| e.to_string());
            };
            let _ = run_claude_cmd(&["mcp", "remove", "-s", "user", "mbta-wiki"]);
            let res = match run_claude_cmd(&[
                "mcp", "add", "-s", "user", "mbta-wiki", "--", &bin_str, "mcp",
            ]) {
                Ok(out) if out.status.success() => McpRegisterResult {
                    ok: true,
                    message: format!("Claude Code MCP 등록 완료 ({})", bin_str),
                    status: build_mcp_status(),
                },
                Ok(out) => McpRegisterResult {
                    ok: false,
                    message: format!(
                        "등록 실패: {} {}",
                        String::from_utf8_lossy(&out.stderr).trim(),
                        String::from_utf8_lossy(&out.stdout).trim()
                    ),
                    status: build_mcp_status(),
                },
                Err(e) => McpRegisterResult {
                    ok: false,
                    message: format!("claude 실행 실패: {}", e),
                    status: build_mcp_status(),
                },
            };
            serde_json::to_value(res).map_err(|e| e.to_string())
        }

        "upload_document" => {
            let req: UploadDocRequest = serde_json::from_value(body).map_err(|e| e.to_string())?;
            let bytes = base64::engine::general_purpose::STANDARD
                .decode(req.data_base64.trim())
                .map_err(|e| format!("base64 디코딩 실패: {e}"))?;
            // 파일 이름이 제목이 되므로 원래 이름을 지키고, 겹침은 업로드별 폴더로 피함
            static SEQ: AtomicU64 = AtomicU64::new(0);
            let stamp = chrono::Local::now().format("%Y%m%d_%H%M%S%.6f");
            let dir = upload_root().join(format!(
                "{}_{}_{}",
                stamp,
                std::process::id(),
                SEQ.fetch_add(1, Ordering::Relaxed)
            ));
            fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
            let dest = dir.join(sanitize_filename(&req.filename));
            fs::write(&dest, &bytes).map_err(|e| e.to_string())?;
            Ok(json!({ "path": dest.to_string_lossy() }))
        }

        "parse_document" => {
            let path = body
                .get("path")
                .and_then(|v| v.as_str())
                .ok_or_else(|| "path 누락".to_string())?;
            let path = Path::new(path);
            let parsed = doc_parser::parse_file(path);
            // 올린 임시 파일은 읽은 뒤(실패해도) 지움
            if let Some(dir) = path.parent() {
                if dir.parent() == Some(upload_root().as_path()) {
                    let _ = fs::remove_dir_all(dir);
                }
            }
            let parsed = parsed.map_err(|e| e.to_string())?;
            serde_json::to_value(parsed).map_err(|e| e.to_string())
        }

        "extract_document_with_claude" => {
            let doc: ParsedDocument = serde_json::from_value(
                body.get("doc")
                    .cloned()
                    .ok_or_else(|| "doc 누락".to_string())?,
            )
            .map_err(|e| e.to_string())?;
            let cfg = config::load();
            let store = make_store(&cfg);
            let existing: Vec<String> = store.entries().into_iter().map(|(n, _)| n).collect();
            let model = body
                .get("model")
                .and_then(|v| v.as_str())
                .filter(|s| !s.trim().is_empty())
                .map(|s| s.to_string())
                .or_else(|| {
                    if cfg.claude_model.trim().is_empty() {
                        None
                    } else {
                        Some(cfg.claude_model.clone())
                    }
                });
            let use_claude = body
                .get("useClaude")
                .and_then(|v| v.as_bool())
                .unwrap_or(true);
            let preview = if use_claude {
                ingest::extract_with_claude(&doc, &existing, model.as_deref())
            } else {
                ingest::fallback_preview(&doc, model.as_deref(), "로컬 파싱 초안 모드".to_string())
            };
            serde_json::to_value(preview).map_err(|e| e.to_string())
        }

        "commit_ingest_preview" => {
            let req_val = body.get("req").cloned().unwrap_or(body);
            let req: CommitIngestRequest =
                serde_json::from_value(req_val).map_err(|e| e.to_string())?;
            let cfg = config::load();
            let res = ingest::commit_ingest(
                &req,
                Path::new(&cfg.wiki_dir),
                Path::new(&cfg.raw_dir),
                Path::new(&cfg.db_path),
            )
            .map_err(|e| e.to_string())?;
            serde_json::to_value(res).map_err(|e| e.to_string())
        }

        "wiki_search" => {
            let query = body
                .get("query")
                .and_then(|v| v.as_str())
                .unwrap_or_default();
            let mode = body.get("mode").and_then(|v| v.as_str()).unwrap_or("auto");
            let limit = body.get("limit").and_then(|v| v.as_u64()).unwrap_or(20) as usize;
            let cfg = config::load();
            let store = make_store(&cfg);
            let idx = WikiIndex::new(&cfg.db_path);
            let raw_dir = PathBuf::from(&cfg.raw_dir);
            let r = router::routed_search(
                &store,
                &idx,
                if raw_dir.is_dir() {
                    Some(raw_dir.as_path())
                } else {
                    None
                },
                query,
                limit,
                mode,
            );
            serde_json::to_value(SearchResponse {
                route: r.route,
                hits: r.hits,
                edges: r.edges,
                raw_hits: r.raw_hits,
                text: r.text,
            })
            .map_err(|e| e.to_string())
        }

        "wiki_list" => {
            let cfg = config::load();
            let store = make_store(&cfg);
            let mut out = Vec::new();
            for (name, path) in store.entries() {
                let facts = store::parse_file_facts(&path).unwrap_or_default();
                let active_facts = facts.iter().filter(|f| f.end.is_empty()).count();
                let ended_facts = facts.len() - active_facts;
                out.push(WikiPageSummary {
                    class: ontology::infer_class(&name)
                        .unwrap_or("Component")
                        .to_string(),
                    name,
                    active_facts,
                    ended_facts,
                });
            }
            serde_json::to_value(out).map_err(|e| e.to_string())
        }

        "wiki_page" => {
            let name = body
                .get("name")
                .and_then(|v| v.as_str())
                .ok_or_else(|| "name 누락".to_string())?;
            let cfg = config::load();
            let store = make_store(&cfg);
            let idx = WikiIndex::new(&cfg.db_path);
            let Some((resolved_name, path)) = store.resolve(name) else {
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
            serde_json::to_value(WikiPageDetail {
                class: ontology::infer_class(&resolved_name)
                    .unwrap_or("Component")
                    .to_string(),
                name: resolved_name,
                facts,
                backlinks,
                edges,
            })
            .map_err(|e| e.to_string())
        }

        "wiki_graph" => {
            let cfg = config::load();
            let store = make_store(&cfg);
            let idx = WikiIndex::new(&cfg.db_path);
            serde_json::to_value(build_wiki_graph(&store, &idx)).map_err(|e| e.to_string())
        }

        "wiki_rebuild" => {
            let cfg = config::load();
            let store = make_store(&cfg);
            let idx = WikiIndex::new(&cfg.db_path);
            idx.rebuild(&store).map_err(|e| e.to_string())?;
            let wiki_chunks = idx.count().map_err(|e| e.to_string())?;
            let raw_dir = PathBuf::from(&cfg.raw_dir);
            let raw_chunks = if raw_dir.is_dir() {
                idx.rebuild_raw(&raw_dir).map_err(|e| e.to_string())?;
                idx.raw_count().map_err(|e| e.to_string())?
            } else {
                0
            };
            serde_json::to_value(RebuildStats {
                wiki_chunks,
                raw_chunks,
            })
            .map_err(|e| e.to_string())
        }

        "wiki_lint" => {
            let cfg = config::load();
            let store = make_store(&cfg);
            let idx = WikiIndex::new(&cfg.db_path);
            let report = lint::lint_wiki(&store, &idx).map_err(|e| e.to_string())?;
            serde_json::to_value(report).map_err(|e| e.to_string())
        }

        _ => Err(format!("알 수 없는 API 명령: {}", cmd)),
    }
}

fn content_type(mime: &str) -> Header {
    Header::from_bytes("Content-Type", mime).unwrap()
}

pub fn serve_web_gui(host: &str, port: u16) -> Result<(), String> {
    let addr = format!("{}:{}", host, port);
    let server = Server::http(&addr).map_err(|e| format!("웹 서버 바인딩 실패 ({addr}): {e}"))?;
    eprintln!("MbtA Wiki 내장 웹 GUI 실행 중: http://{addr}");
    eprintln!("(원격 서버인 경우 SSH 포트포워딩 예: ssh -L {port}:127.0.0.1:{port} <user>@<host>)");
    eprintln!("종료하려면 Ctrl+C를 누르세요.");

    for mut req in server.incoming_requests() {
        let url_path = req.url().split('?').next().unwrap_or("/").to_string();
        let method = req.method().clone();

        if method == Method::Get {
            let resp = match url_path.as_str() {
                "/" | "/index.html" => Response::from_string(UI_HTML)
                    .with_header(content_type("text/html; charset=utf-8")),
                "/style.css" => Response::from_string(UI_CSS)
                    .with_header(content_type("text/css; charset=utf-8")),
                "/app.js" => Response::from_string(UI_JS)
                    .with_header(content_type("application/javascript; charset=utf-8")),
                "/health" => Response::from_string("{\"ok\":true}")
                    .with_header(content_type("application/json; charset=utf-8")),
                _ => Response::from_string("Not Found").with_status_code(StatusCode(404)),
            };
            let _ = req.respond(resp);
            continue;
        }

        if method == Method::Post && url_path.starts_with("/api/") {
            let cmd = &url_path["/api/".len()..];
            let mut body_str = String::new();
            let _ = req.as_reader().read_to_string(&mut body_str);
            let body_val: Value = if body_str.trim().is_empty() {
                json!({})
            } else {
                match serde_json::from_str(&body_str) {
                    Ok(v) => v,
                    Err(e) => {
                        let resp = Response::from_string(
                            json!({ "error": format!("잘못된 JSON: {e}") }).to_string(),
                        )
                        .with_status_code(StatusCode(400))
                        .with_header(content_type("application/json; charset=utf-8"));
                        let _ = req.respond(resp);
                        continue;
                    }
                }
            };

            let resp = match dispatch_api(cmd, body_val) {
                Ok(val) => Response::from_string(val.to_string())
                    .with_header(content_type("application/json; charset=utf-8")),
                Err(err) => Response::from_string(json!({ "error": err }).to_string())
                    .with_status_code(StatusCode(500))
                    .with_header(content_type("application/json; charset=utf-8")),
            };
            let _ = req.respond(resp);
            continue;
        }

        let _ = req.respond(
            Response::from_string("Method Not Allowed").with_status_code(StatusCode(405)),
        );
    }

    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn api_upload_and_parse_document_roundtrip() {
        let content = "# 테스트 문서\n\nMbtA Wiki musl 정적 바이너리 내장 웹 GUI 테스트입니다.";
        let b64 = base64::engine::general_purpose::STANDARD.encode(content.as_bytes());
        let up = dispatch_api(
            "upload_document",
            json!({ "filename": "sample.md", "data_base64": b64 }),
        )
        .unwrap();
        let path = up["path"].as_str().unwrap();
        assert!(Path::new(path).is_file());

        let parsed = dispatch_api("parse_document", json!({ "path": path })).unwrap();
        assert_eq!(parsed["format"].as_str().unwrap(), "md");
        assert!(parsed["markdown"]
            .as_str()
            .unwrap()
            .contains("musl 정적 바이너리"));
    }

    #[test]
    fn api_get_config_and_unknown_cmd() {
        let cfg = dispatch_api("get_config", json!({})).unwrap();
        assert!(cfg.get("wiki_dir").is_some());
        assert!(dispatch_api("no_such_cmd", json!({})).is_err());
    }
}
