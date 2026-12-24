//! 내장 웹 GUI 서버 (`mbta-wiki serve`).
//! `libwebkit2gtk`가 없거나 `glibc 2.28` 등 구형 리눅스 서버 환경에서도
//! musl 정적 바이너리 1개만으로 브라우저에서 Tauri GUI와 100% 동일한 화면을 제공한다.

use std::fs;
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use base64::Engine as _;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tiny_http::{Header, Method, Request, Response, Server, StatusCode};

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
        if let Ok((raw_text, _)) = store::read_page(&path) {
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
    let lock_file = WikiStore::default_lock_file(&wiki_dir);
    WikiStore::new(wiki_dir, lock_file)
}

fn current_binary_path() -> Option<String> {
    std::env::current_exe()
        .ok()
        .map(|p| p.to_string_lossy().into_owned())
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

/// MCP 로 등록할 때 `mbta-wiki` 에 넘길 인자. 인자로 정한 경로를 쓰는 중이면 그 경로도 넘김.
fn mcp_args(fixed: Option<&SharedConfig>) -> Vec<String> {
    let mut args = Vec::new();
    if let Some(cfg) = fixed {
        for (flag, value) in [
            ("--wiki-dir", &cfg.wiki_dir),
            ("--raw-dir", &cfg.raw_dir),
            ("--db", &cfg.db_path),
        ] {
            args.push(flag.to_string());
            args.push(absolute_path(value));
        }
    }
    args.push("mcp".to_string());
    args
}

/// Claude Code 는 다른 폴더에서 MCP 를 실행하므로 상대 경로를 절대 경로로 바꿈.
fn absolute_path(path: &str) -> String {
    std::path::absolute(path)
        .map(|p| p.to_string_lossy().into_owned())
        .unwrap_or_else(|_| path.to_string())
}

fn build_mcp_status(fixed: Option<&SharedConfig>) -> McpBridgeStatus {
    let bin_str = current_binary_path();
    let cmd_bin = bin_str.as_deref().unwrap_or("mbta-wiki");
    let shown_args: Vec<String> = mcp_args(fixed)
        .into_iter()
        .map(|a| if a.contains(' ') { format!("\"{}\"", a) } else { a })
        .collect();
    let command = format!(
        "claude mcp add -s user mbta-wiki -- \"{}\" {}",
        cmd_bin,
        shown_args.join(" ")
    );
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
    dispatch_api_with(None, cmd, body)
}

/// `fixed` 가 있으면 설정 파일 대신 그 경로만 씀 (`serve` 를 경로 인자·환경변수로 켠 경우).
pub fn dispatch_api_with(
    fixed: Option<&SharedConfig>,
    cmd: &str,
    body: Value,
) -> Result<Value, String> {
    let load = || fixed.cloned().unwrap_or_else(config::load);
    match cmd {
        "get_config" => serde_json::to_value(load()).map_err(|e| e.to_string()),

        "save_config" => {
            if fixed.is_some() {
                return Err(
                    "인자나 환경변수로 정한 경로를 쓰는 중이라 설정을 저장하지 않습니다".to_string(),
                );
            }
            let cfg_val = body.get("cfg").cloned().unwrap_or(body);
            let cfg: SharedConfig = serde_json::from_value(cfg_val).map_err(|e| e.to_string())?;
            let cfg = config::fill_empty_paths(cfg);
            config::save(&cfg)?;
            serde_json::to_value(cfg).map_err(|e| e.to_string())
        }

        "check_claude_cli" => {
            serde_json::to_value(ingest::check_claude_cli()).map_err(|e| e.to_string())
        }

        "get_mcp_status" => serde_json::to_value(build_mcp_status(fixed)).map_err(|e| e.to_string()),

        "register_claude_mcp" => {
            if fixed.is_none() {
                let _ = config::save(&load());
            }
            let Some(bin_str) = current_binary_path() else {
                let status = build_mcp_status(fixed);
                return serde_json::to_value(McpRegisterResult {
                    ok: false,
                    message: "실행 중인 mbta-wiki 경로를 확인할 수 없습니다.".to_string(),
                    status,
                })
                .map_err(|e| e.to_string());
            };
            let _ = run_claude_cmd(&["mcp", "remove", "-s", "user", "mbta-wiki"]);
            let server_args = mcp_args(fixed);
            let mut add_args = vec!["mcp", "add", "-s", "user", "mbta-wiki", "--", bin_str.as_str()];
            add_args.extend(server_args.iter().map(String::as_str));
            let res = match run_claude_cmd(&add_args) {
                Ok(out) if out.status.success() => McpRegisterResult {
                    ok: true,
                    message: format!("Claude Code MCP 등록 완료 ({})", bin_str),
                    status: build_mcp_status(fixed),
                },
                Ok(out) => McpRegisterResult {
                    ok: false,
                    message: format!(
                        "등록 실패: {} {}",
                        String::from_utf8_lossy(&out.stderr).trim(),
                        String::from_utf8_lossy(&out.stdout).trim()
                    ),
                    status: build_mcp_status(fixed),
                },
                Err(e) => McpRegisterResult {
                    ok: false,
                    message: format!("claude 실행 실패: {}", e),
                    status: build_mcp_status(fixed),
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
            let cfg = load();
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
            let cfg = load();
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
            let cfg = load();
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
            let cfg = load();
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
            let cfg = load();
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
            let cfg = load();
            let store = make_store(&cfg);
            let idx = WikiIndex::new(&cfg.db_path);
            serde_json::to_value(build_wiki_graph(&store, &idx)).map_err(|e| e.to_string())
        }

        "wiki_rebuild" => {
            let cfg = load();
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
            let cfg = load();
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

/// `Host` 머리글에서 포트를 뗀 이름. `[::1]:8766` 은 `::1`.
fn host_name(host: &str) -> &str {
    if let Some(rest) = host.strip_prefix('[') {
        return rest.split(']').next().unwrap_or("");
    }
    host.split(':').next().unwrap_or("")
}

/// 다른 웹 페이지가 보낸 요청을 막음. 막을 이유가 있으면 그 이유를 돌려줌.
/// - JSON 만 받음: 브라우저는 다른 출처의 JSON 요청에 사전 확인(OPTIONS)을 하고, 이 서버는 허용하지 않음
/// - Host 는 localhost, IP 주소, `--host` 값만 받음: DNS rebinding 은 낯선 이름을 씀
/// - Origin 이 있으면 Host 와 같아야 함
fn check_api_request(
    bind_host: &str,
    host: Option<&str>,
    origin: Option<&str>,
    content_type: Option<&str>,
) -> Result<(), &'static str> {
    let mime = content_type.unwrap_or("").split(';').next().unwrap_or("").trim();
    if !mime.eq_ignore_ascii_case("application/json") {
        return Err("Content-Type 은 application/json 이어야 합니다");
    }
    let host = host.unwrap_or("").trim();
    let name = host_name(host);
    let known = name.eq_ignore_ascii_case("localhost")
        || name.parse::<IpAddr>().is_ok()
        || (!name.is_empty() && name.eq_ignore_ascii_case(bind_host));
    if !known {
        return Err("허용하지 않은 Host 입니다. 이름으로 접속하려면 serve --host 에 그 이름을 주세요");
    }
    if let Some(origin) = origin {
        let same = origin
            .trim()
            .split_once("://")
            .map_or(false, |(_, rest)| rest.eq_ignore_ascii_case(host));
        if !same {
            return Err("다른 웹 페이지에서 온 요청이라 거절합니다");
        }
    }
    Ok(())
}

fn header_value<'a>(req: &'a Request, name: &'static str) -> Option<&'a str> {
    req.headers()
        .iter()
        .find(|h| h.field.equiv(name))
        .map(|h| h.value.as_str())
}

/// `fixed` 는 인자·환경변수로 정한 경로. 없으면 요청마다 설정 파일을 읽음.
pub fn serve_web_gui(host: &str, port: u16, fixed: Option<SharedConfig>) -> Result<(), String> {
    let addr = format!("{}:{}", host, port);
    let server = Server::http(&addr).map_err(|e| format!("웹 서버 바인딩 실패 ({addr}): {e}"))?;
    eprintln!("MbtA Wiki 내장 웹 GUI 실행 중: http://{addr}");
    eprintln!("(원격 서버인 경우 SSH 포트포워딩 예: ssh -L {port}:127.0.0.1:{port} <user>@<host>)");
    eprintln!("종료하려면 Ctrl+C를 누르세요.");
    serve_requests(&server, host, fixed.as_ref());
    Ok(())
}

fn serve_requests(server: &Server, bind_host: &str, fixed: Option<&SharedConfig>) {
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
            let checked = check_api_request(
                bind_host,
                header_value(&req, "Host"),
                header_value(&req, "Origin"),
                header_value(&req, "Content-Type"),
            );
            if let Err(why) = checked {
                let resp = Response::from_string(json!({ "error": why }).to_string())
                    .with_status_code(StatusCode(403))
                    .with_header(content_type("application/json; charset=utf-8"));
                let _ = req.respond(resp);
                continue;
            }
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

            let resp = match dispatch_api_with(fixed, cmd, body_val) {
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

    #[test]
    fn only_same_origin_json_requests_are_allowed() {
        let json_type = Some("application/json");
        let ok = [
            ("127.0.0.1", "127.0.0.1:8766", Some("http://127.0.0.1:8766")),
            ("127.0.0.1", "localhost:8766", Some("http://localhost:8766")),
            // SSH 포트 전달로 다른 포트에 연결한 경우
            ("127.0.0.1", "localhost:9000", Some("http://localhost:9000")),
            ("::1", "[::1]:8766", Some("http://[::1]:8766")),
            ("wiki.lan", "wiki.lan:8766", Some("http://wiki.lan:8766")),
            ("127.0.0.1", "127.0.0.1:8766", None),
        ];
        for (bind, host, origin) in ok {
            assert_eq!(check_api_request(bind, Some(host), origin, json_type), Ok(()), "{host}");
        }
        let host = Some("127.0.0.1:8766");
        let own = Some("http://127.0.0.1:8766");
        assert!(check_api_request("127.0.0.1", host, own, Some("application/json; charset=utf-8")).is_ok());

        let bad = [
            (host, own, Some("text/plain")),
            (host, own, None),
            (host, Some("https://evil.example"), json_type),
            (host, Some("http://127.0.0.1:3000"), json_type),
            (host, Some("null"), json_type),
            (Some("evil.example:8766"), Some("http://evil.example:8766"), json_type),
            (Some("localhost.evil.example"), None, json_type),
            (Some(""), None, json_type),
            (None, None, json_type),
        ];
        for (h, o, c) in bad {
            assert!(check_api_request("127.0.0.1", h, o, c).is_err(), "{h:?} {o:?} {c:?}");
        }
    }

    fn vault_config(root: &Path) -> SharedConfig {
        SharedConfig {
            wiki_dir: root.join("wiki").to_string_lossy().into_owned(),
            raw_dir: root.join("raw").to_string_lossy().into_owned(),
            db_path: root.join("wiki-index.db").to_string_lossy().into_owned(),
            claude_model: String::new(),
        }
    }

    fn commit_body() -> Value {
        json!({ "req": {
            "document": {
                "title": "인자 경로", "format": "md", "source_path": "인자 경로.md",
                "markdown": "인자로 정한 위키에만 기록한다.", "units": 1, "char_count": 17,
                "warnings": []
            },
            "facts": [{
                "page": "concepts/인자-경로", "fact": "인자로 정한 위키에만 기록한다",
                "source": "인자 경로.md"
            }]
        }})
    }

    /// 실제 서버에 요청 하나를 보내고 상태 줄을 돌려줌.
    fn post(port: u16, cmd: &str, extra: &str, body: &str) -> String {
        use std::io::{Read, Write};
        let mut conn = std::net::TcpStream::connect(("127.0.0.1", port)).unwrap();
        write!(
            conn,
            "POST /api/{cmd} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\n{extra}Content-Length: {}\r\nConnection: close\r\n\r\n{body}",
            body.len()
        )
        .unwrap();
        let mut resp = Vec::new();
        let _ = conn.read_to_end(&mut resp);
        String::from_utf8_lossy(&resp)
            .lines()
            .next()
            .unwrap_or("")
            .to_string()
    }

    #[test]
    fn foreign_requests_get_403_and_do_not_touch_the_wiki() {
        let dir = tempfile::tempdir().unwrap();
        let cfg = vault_config(dir.path());
        let page = dir.path().join("wiki").join("concepts").join("인자-경로.md");
        let server = Server::http("127.0.0.1:0").unwrap();
        let port = server.server_addr().to_ip().unwrap().port();
        std::thread::spawn(move || serve_requests(&server, "127.0.0.1", Some(&cfg)));

        let body = commit_body().to_string();
        let plain = "Content-Type: text/plain\r\nOrigin: https://evil.example\r\n";
        let other = "Content-Type: application/json\r\nOrigin: https://evil.example\r\n";
        for extra in [plain, other] {
            let status = post(port, "commit_ingest_preview", extra, &body);
            assert!(status.contains("403"), "{status}");
        }
        assert!(!page.exists());

        // 내장 화면(app.js)이 보내는 모양
        let own = format!(
            "Content-Type: application/json\r\nOrigin: http://127.0.0.1:{port}\r\n"
        );
        let status = post(port, "commit_ingest_preview", &own, &body);
        assert!(status.contains("200"), "{status}");
        assert!(page.is_file());
    }

    #[test]
    fn fixed_paths_are_used_instead_of_the_config_file() {
        let dir = tempfile::tempdir().unwrap();
        let cfg = vault_config(dir.path());
        let call = |cmd: &str, body: Value| dispatch_api_with(Some(&cfg), cmd, body);

        assert_eq!(call("get_config", json!({})).unwrap()["wiki_dir"], json!(cfg.wiki_dir));
        call("commit_ingest_preview", commit_body()).unwrap();
        assert!(dir.path().join("wiki/concepts/인자-경로.md").is_file());
        let list = call("wiki_list", json!({})).unwrap();
        assert_eq!(list.as_array().unwrap().len(), 1);
        assert_eq!(list[0]["name"], json!("concepts/인자-경로"));

        let err = call("save_config", json!({ "cfg": vault_config(Path::new("other")) })).unwrap_err();
        assert!(err.contains("인자"), "{err}");

        let args = mcp_args(Some(&cfg));
        assert_eq!(args.last().map(String::as_str), Some("mcp"));
        assert!(args.contains(&"--wiki-dir".to_string()));
        assert_eq!(mcp_args(None), ["mcp"]);
    }
}
