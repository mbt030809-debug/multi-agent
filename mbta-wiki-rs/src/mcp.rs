//! Stdio JSON-RPC 2.0 MCP server for Claude Code integration.

use std::io::{BufRead, Write};
use std::path::PathBuf;

use serde_json::{json, Value};

use crate::index::WikiIndex;
use crate::lint;
use crate::ontology::{self, Relation};
use crate::raw;
use crate::router;
use crate::scope;
use crate::store::WikiStore;

pub const SERVER_NAME: &str = "mbta-wiki";
pub const SERVER_VERSION: &str = env!("CARGO_PKG_VERSION");

#[derive(Debug, Clone)]
pub struct WikiContext {
    pub store: WikiStore,
    pub index: WikiIndex,
    pub raw_dir: Option<PathBuf>,
}

impl WikiContext {
    pub fn new(wiki_dir: PathBuf, db_path: PathBuf, raw_dir: Option<PathBuf>) -> Self {
        let lock_file = db_path
            .parent()
            .filter(|p| !p.as_os_str().is_empty())
            .map(|p| p.join("wiki.lock"))
            .unwrap_or_else(|| std::env::temp_dir().join("mbta-wiki.lock"));
        let effective_raw = raw_dir.or_else(|| raw::default_raw_dir(&wiki_dir));
        Self {
            store: WikiStore::new(wiki_dir, lock_file),
            index: WikiIndex::new(db_path),
            raw_dir: effective_raw,
        }
    }
}

pub fn tools_list() -> Value {
    json!([
        {
            "name": "wiki_search",
            "description": "위키·온톨로지·원문(raw/)을 규칙 기반 3분기 라우터(WIKI_ONLY/ONTOLOGY_WIKI/WIKI_THEN_RAG)로 검색한다. 끝난 사실(취소선)은 뒤에 나온다.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "query": {"type": "string", "description": "검색어 (띄어쓰기로 여러 개)"},
                    "mode": {
                        "type": "string",
                        "enum": ["auto", "wiki", "ontology", "rag"],
                        "default": "auto",
                        "description": "라우팅 모드 (기본 auto)"
                    },
                    "limit": {"type": "integer", "default": 15, "minimum": 1, "maximum": 100, "description": "최대 결과 수"}
                },
                "required": ["query"]
            },
            "annotations": {"readOnlyHint": true}
        },
        {
            "name": "wiki_record",
            "description": "확인한 사실 한 줄을 위키 페이지에 기록한다. projects/<이름>, concepts/<이름> 분류 권장. 출처(source) 필수. replaces 로 기존 사실 종료 가능. relation 으로 온톨로지 관계 기록 가능.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "page": {"type": "string", "description": "페이지 이름 (예: projects/MbtA, concepts/rules)"},
                    "fact": {"type": "string", "description": "사실 한 줄"},
                    "source": {"type": "string", "description": "출처 (파일·커밋·대화·URL)"},
                    "replaces": {"type": "string", "description": "종료할 예전 사실 id (예: f2, 선택)"},
                    "relation": {
                        "type": "object",
                        "description": "다른 페이지와의 온톨로지 관계 (선택)",
                        "properties": {
                            "predicate": {"type": "string", "enum": ontology::PREDICATES},
                            "target": {"type": "string", "description": "대상 페이지 이름"}
                        },
                        "required": ["predicate", "target"]
                    }
                },
                "required": ["page", "fact", "source"]
            }
        },
        {
            "name": "wiki_page",
            "description": "위키 페이지 한 장의 전문을 읽는다(명시적 관계·역링크 포함). name 이 비어 있으면 페이지 목록 반환.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "name": {"type": "string", "description": "페이지 이름"}
                },
                "required": ["name"]
            },
            "annotations": {"readOnlyHint": true}
        },
        {
            "name": "wiki_list",
            "description": "위키의 모든 페이지 목록과 추론된 온톨로지 Class를 반환한다.",
            "inputSchema": {
                "type": "object",
                "properties": {}
            },
            "annotations": {"readOnlyHint": true}
        },
        {
            "name": "wiki_edges",
            "description": "온톨로지 관계(wiki_edges)를 조회한다. page 를 비우면 전체 관계를 반환한다.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "page": {"type": "string", "description": "특정 페이지 필터 (선택)"}
                }
            },
            "annotations": {"readOnlyHint": true}
        },
        {
            "name": "wiki_raw",
            "description": "원문(raw/) 읽기 전용 Scoped RAG 검색을 수행한다. 민감 파일은 제외되고 토큰은 [REDACTED]로 마스킹된다.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "query": {"type": "string", "description": "검색어"},
                    "limit": {"type": "integer", "default": 8, "minimum": 1, "maximum": 50, "description": "최대 결과 수"},
                    "pages": {
                        "type": "array",
                        "items": {"type": "string"},
                        "description": "검색 범위를 좁힐 위키 페이지 목록 (선택)"
                    }
                },
                "required": ["query"]
            },
            "annotations": {"readOnlyHint": true}
        },
        {
            "name": "wiki_read",
            "description": "위키 페이지 한 장의 전문을 읽는다(명시적 관계·역링크 포함). name 또는 page 가 비어 있으면 페이지 목록 반환.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "name": {"type": "string", "description": "페이지 이름 (예: projects/MbtA)"},
                    "page": {"type": "string", "description": "페이지 이름 (name 의 별칭)"}
                }
            },
            "annotations": {"readOnlyHint": true}
        },
        {
            "name": "wiki_write",
            "description": "위키 페이지에 마크다운 본문을 작성하거나 덧붙인다. mode='overwrite'(기본) 또는 'append'. index.md/log.md 와 FTS5 인덱스를 자동 동기화한다.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "page": {"type": "string", "description": "페이지 이름 (예: projects/MbtA, concepts/rules)"},
                    "content": {"type": "string", "description": "작성할 마크다운 내용"},
                    "mode": {
                        "type": "string",
                        "enum": ["overwrite", "append"],
                        "default": "overwrite",
                        "description": "저장 방식 (overwrite: 전체 덮어쓰기, append: 끝에 추가)"
                    },
                    "summary": {"type": "string", "description": "index.md/log.md 기록용 한 줄 요약 (선택)"}
                },
                "required": ["page", "content"]
            }
        },
        {
            "name": "wiki_lint",
            "description": "위키 전체 정합성을 점검한다(중복 사실 ID, 깨진 대체 참조, 깨진 위키링크, 미해결 온톨로지 엣지, index.md 누락, 고아 페이지, 빈 페이지).",
            "inputSchema": {
                "type": "object",
                "properties": {}
            },
            "annotations": {"readOnlyHint": true}
        },
        {
            "name": "wiki_rebuild",
            "description": "마크다운(wiki/) 및 원문(raw/)으로부터 파생 SQLite FTS5 인덱스를 처음부터 다시 생성한다.",
            "inputSchema": {
                "type": "object",
                "properties": {}
            }
        }
    ])
}

pub fn format_list(ctx: &WikiContext) -> String {
    let names = ctx.store.names();
    if names.is_empty() {
        return "위키가 비어 있습니다".to_string();
    }
    names
        .into_iter()
        .map(|n| match ontology::infer_class(&n) {
            Some(cls) => format!("{} [{}]", n, cls),
            None => n,
        })
        .collect::<Vec<_>>()
        .join("\n")
}

pub fn format_edges(ctx: &WikiContext, page: &str) -> crate::error::Result<String> {
    let edges = ctx.index.edges(&ctx.store, page)?;
    if edges.is_empty() {
        return Ok("등록된 관계(edge)가 없습니다".to_string());
    }
    let lines: Vec<String> = edges
        .into_iter()
        .map(|e| {
            format!(
                "{} [{}] --{}--> {} ({})",
                e.src_page, e.src_fact, e.predicate, e.dst_page, e.status
            )
        })
        .collect();
    Ok(lines.join("\n"))
}

pub fn format_raw_search(
    ctx: &WikiContext,
    query: &str,
    pages: &[String],
    limit: usize,
) -> crate::error::Result<String> {
    let hits = scope::scoped_search(
        query,
        pages,
        &ctx.store,
        &ctx.index,
        ctx.raw_dir.as_deref(),
        limit,
    )?;
    if hits.is_empty() {
        return Ok("일치하는 원문(raw)이 없습니다".to_string());
    }
    let lines: Vec<String> = hits
        .into_iter()
        .map(|h| {
            let hd = if h.heading.is_empty() {
                String::new()
            } else {
                format!(" ({})", h.heading)
            };
            let tag = if h.scoped { "[scoped] " } else { "" };
            format!("{}{}{} — {}", tag, h.rel_path, hd, h.snippet)
        })
        .collect();
    Ok(lines.join("\n"))
}

pub fn format_lint(ctx: &WikiContext) -> crate::error::Result<String> {
    let report = lint::lint_wiki(&ctx.store, &ctx.index)?;
    Ok(report.format_text())
}

pub fn rebuild_all(ctx: &WikiContext) -> crate::error::Result<String> {
    let pages = ctx.index.rebuild(&ctx.store)?;
    let chunks = ctx.index.count()?;
    let raw_stats = raw::ingest_raw(&ctx.index, ctx.raw_dir.as_deref(), true)?;
    Ok(format!(
        "인덱스 재구축 완료: wiki {}페이지({}청크), raw {}파일({}청크, {}ms)",
        pages, chunks, raw_stats.files, raw_stats.chunks, raw_stats.elapsed_ms
    ))
}

fn call_tool(ctx: &WikiContext, name: &str, args: &Value) -> std::result::Result<String, String> {
    match name {
        "wiki_search" => {
            let query = args.get("query").and_then(|v| v.as_str()).unwrap_or("");
            let mode = args.get("mode").and_then(|v| v.as_str()).unwrap_or("auto");
            let limit = args
                .get("limit")
                .and_then(|v| v.as_u64())
                .unwrap_or(15)
                .clamp(1, 100) as usize;
            let res = router::routed_search(
                &ctx.store,
                &ctx.index,
                ctx.raw_dir.as_deref(),
                query,
                limit,
                mode,
            );
            Ok(res.text)
        }
        "wiki_record" => {
            let page = args.get("page").and_then(|v| v.as_str()).unwrap_or("");
            let fact = args.get("fact").and_then(|v| v.as_str()).unwrap_or("");
            let source = args.get("source").and_then(|v| v.as_str()).unwrap_or("");
            let replaces = args.get("replaces").and_then(|v| v.as_str()).unwrap_or("");
            let relation: Option<Relation> = match args.get("relation") {
                None | Some(Value::Null) => None,
                Some(v) => {
                    if v.as_object().map(|m| m.is_empty()).unwrap_or(false) {
                        None
                    } else {
                        Some(
                            serde_json::from_value(v.clone())
                                .map_err(|_| "relation 은 {predicate, target} 객체여야 합니다".to_string())?,
                        )
                    }
                }
            };
            let msg = ctx
                .store
                .record(page, fact, source, replaces, relation.as_ref())
                .map_err(|e| e.to_string())?;
            let _ = ctx.index.sync_all(&ctx.store);
            Ok(msg)
        }
        "wiki_page" | "wiki_read" => {
            let name = args
                .get("name")
                .or_else(|| args.get("page"))
                .and_then(|v| v.as_str())
                .unwrap_or("");
            Ok(ctx.store.read(name))
        }
        "wiki_write" => {
            let page = args
                .get("page")
                .or_else(|| args.get("name"))
                .and_then(|v| v.as_str())
                .unwrap_or("");
            let content = args.get("content").and_then(|v| v.as_str()).unwrap_or("");
            let mode = args
                .get("mode")
                .and_then(|v| v.as_str())
                .unwrap_or("overwrite");
            let append = match mode.trim().to_lowercase().as_str() {
                "" | "overwrite" => false,
                "append" => true,
                other => {
                    return Err(format!(
                        "허용되지 않은 mode: '{}' (overwrite 또는 append 만 허용)",
                        other
                    ))
                }
            };
            let summary = args.get("summary").and_then(|v| v.as_str()).unwrap_or("");
            let msg = ctx
                .store
                .write_page(page, content, append, summary)
                .map_err(|e| e.to_string())?;
            let _ = ctx.index.sync_all(&ctx.store);
            Ok(msg)
        }
        "wiki_lint" => format_lint(ctx).map_err(|e| e.to_string()),
        "wiki_list" => Ok(format_list(ctx)),
        "wiki_edges" => {
            let page = args.get("page").and_then(|v| v.as_str()).unwrap_or("");
            format_edges(ctx, page).map_err(|e| e.to_string())
        }
        "wiki_raw" => {
            let query = args.get("query").and_then(|v| v.as_str()).unwrap_or("");
            let limit = args
                .get("limit")
                .and_then(|v| v.as_u64())
                .unwrap_or(8)
                .clamp(1, 50) as usize;
            let pages: Vec<String> = args
                .get("pages")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|x| x.as_str().map(|s| s.to_string()))
                        .collect()
                })
                .unwrap_or_default();
            format_raw_search(ctx, query, &pages, limit).map_err(|e| e.to_string())
        }
        "wiki_rebuild" => rebuild_all(ctx).map_err(|e| e.to_string()),
        _ => Err(format!("모르는 도구: {}", name)),
    }
}

/// Handle a single JSON-RPC 2.0 message. Returns `None` for notifications (no `id`).
pub fn handle_message(ctx: &WikiContext, msg: &Value) -> Option<Value> {
    let id = msg.get("id")?;
    if id.is_null() {
        return None;
    }
    let method = msg.get("method").and_then(|v| v.as_str()).unwrap_or("");
    let params = msg.get("params").cloned().unwrap_or_else(|| json!({}));

    match method {
        "initialize" => {
            let proto = params
                .get("protocolVersion")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .unwrap_or("2025-06-18");
            Some(json!({
                "jsonrpc": "2.0",
                "id": id,
                "result": {
                    "protocolVersion": proto,
                    "capabilities": { "tools": {} },
                    "serverInfo": {
                        "name": SERVER_NAME,
                        "version": SERVER_VERSION
                    }
                }
            }))
        }
        "ping" => Some(json!({
            "jsonrpc": "2.0",
            "id": id,
            "result": {}
        })),
        "tools/list" => Some(json!({
            "jsonrpc": "2.0",
            "id": id,
            "result": {
                "tools": tools_list()
            }
        })),
        "tools/call" => {
            let name = params.get("name").and_then(|v| v.as_str()).unwrap_or("");
            let args = params
                .get("arguments")
                .cloned()
                .unwrap_or_else(|| json!({}));
            let result = match call_tool(ctx, name, &args) {
                Ok(text) => json!({
                    "content": [{"type": "text", "text": text}]
                }),
                Err(err) => json!({
                    "content": [{"type": "text", "text": err}],
                    "isError": true
                }),
            };
            Some(json!({
                "jsonrpc": "2.0",
                "id": id,
                "result": result
            }))
        }
        _ => Some(json!({
            "jsonrpc": "2.0",
            "id": id,
            "error": {
                "code": -32601,
                "message": format!("모르는 메서드: {}", method)
            }
        })),
    }
}

/// Run the stdio JSON-RPC 2.0 loop over arbitrary reader/writer.
pub fn serve_stdio<R: BufRead, W: Write>(
    ctx: &WikiContext,
    reader: R,
    mut writer: W,
) -> std::io::Result<()> {
    for line_res in reader.lines() {
        let line = line_res?;
        if line.trim().is_empty() {
            continue;
        }
        let resp = match serde_json::from_str::<Value>(&line) {
            Ok(msg) => handle_message(ctx, &msg),
            Err(e) => Some(json!({
                "jsonrpc": "2.0",
                "id": Value::Null,
                "error": {
                    "code": -32700,
                    "message": format!("요청을 읽지 못했습니다: {}", e)
                }
            })),
        };
        if let Some(r) = resp {
            serde_json::to_writer(&mut writer, &r)
                .map_err(|e| std::io::Error::new(std::io::ErrorKind::Other, e))?;
            writer.write_all(b"\n")?;
            writer.flush()?;
        }
    }
    Ok(())
}
