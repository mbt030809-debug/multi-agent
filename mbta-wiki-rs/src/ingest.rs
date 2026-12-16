//! Document ingestion pipeline: Claude Code CLI structured extraction + preview/commit to Wiki & Scoped RAG.

use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

use chrono::Local;
use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::doc_parser::ParsedDocument;
use crate::error::Result;
use crate::index::WikiIndex;
use crate::ontology::{self, Relation};
use crate::store::WikiStore;

const MAX_PROMPT_CHARS: usize = 48_000;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ClaudeStatus {
    pub available: bool,
    pub binary: String,
    pub version: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProposedFact {
    pub page: String,
    pub fact: String,
    pub source: String,
    #[serde(default)]
    pub relation: Option<String>,
    #[serde(default = "default_true")]
    pub selected: bool,
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct IngestPreview {
    pub document: ParsedDocument,
    pub summary: String,
    pub suggested_page: String,
    pub facts: Vec<ProposedFact>,
    pub used_claude: bool,
    pub model: Option<String>,
    pub warning: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CommitIngestRequest {
    pub document: ParsedDocument,
    pub facts: Vec<ProposedFact>,
    #[serde(default = "default_true")]
    pub save_raw: bool,
    #[serde(default = "default_true")]
    pub rebuild_index: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CommitIngestResult {
    pub recorded_ids: Vec<String>,
    pub skipped_count: usize,
    pub errors: Vec<String>,
    pub raw_saved_path: Option<String>,
    pub indexed_wiki_chunks: usize,
    pub indexed_raw_chunks: usize,
}

fn find_claude_binary() -> &'static str {
    #[cfg(windows)]
    {
        for cand in ["claude.cmd", "claude.exe", "claude"] {
            if Command::new(cand)
                .arg("--version")
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status()
                .map(|s| s.success())
                .unwrap_or(false)
            {
                return cand;
            }
        }
        "claude"
    }
    #[cfg(not(windows))]
    {
        "claude"
    }
}

pub fn check_claude_cli() -> ClaudeStatus {
    let bin = find_claude_binary();
    match Command::new(bin).arg("--version").output() {
        Ok(out) if out.status.success() => {
            let ver = String::from_utf8_lossy(&out.stdout).trim().to_string();
            ClaudeStatus {
                available: true,
                binary: bin.to_string(),
                version: if ver.is_empty() {
                    String::from_utf8_lossy(&out.stderr).trim().to_string()
                } else {
                    ver
                },
            }
        }
        _ => ClaudeStatus {
            available: false,
            binary: bin.to_string(),
            version: String::new(),
        },
    }
}

pub fn extract_with_claude(
    doc: &ParsedDocument,
    existing_pages: &[String],
    model: Option<&str>,
) -> IngestPreview {
    let bin = find_claude_binary();
    let prompt = build_extraction_prompt(doc, existing_pages);

    let mut cmd = Command::new(bin);
    cmd.arg("-p").arg("--output-format").arg("json");
    if let Some(m) = model.map(str::trim).filter(|m| !m.is_empty()) {
        cmd.arg("--model").arg(m);
    }
    cmd.stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());

    let spawn_res = cmd.spawn();
    let mut child = match spawn_res {
        Ok(c) => c,
        Err(e) => {
            return fallback_preview(
                doc,
                model,
                format!(
                    "Claude Code CLI(`{}`)를 실행할 수 없어 로컬 초안으로 대체했습니다: {}",
                    bin, e
                ),
            );
        }
    };

    if let Some(mut stdin) = child.stdin.take() {
        let _ = stdin.write_all(prompt.as_bytes());
    }

    let output = match child.wait_with_output() {
        Ok(o) => o,
        Err(e) => {
            return fallback_preview(
                doc,
                model,
                format!("Claude Code 실행 대기 중 오류가 발생했습니다: {}", e),
            );
        }
    };

    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
        return fallback_preview(
            doc,
            model,
            format!(
                "Claude Code CLI가 비정상 종료되었습니다(code={:?}): {}",
                output.status.code(),
                stderr
            ),
        );
    }

    let raw_stdout = String::from_utf8_lossy(&output.stdout).to_string();
    match parse_claude_json_response(&raw_stdout, doc) {
        Ok((summary, suggested_page, facts)) => IngestPreview {
            document: doc.clone(),
            summary,
            suggested_page,
            facts,
            used_claude: true,
            model: model.map(|s| s.to_string()),
            warning: None,
        },
        Err(err_msg) => fallback_preview(
            doc,
            model,
            format!("Claude 응답 JSON 파싱 실패(로컬 초안 대체): {}", err_msg),
        ),
    }
}

fn build_extraction_prompt(doc: &ParsedDocument, existing_pages: &[String]) -> String {
    let body: String = doc.markdown.chars().take(MAX_PROMPT_CHARS).collect();
    let truncated = doc.markdown.chars().count() > MAX_PROMPT_CHARS;
    let pages_hint = if existing_pages.is_empty() {
        "(없음)".to_string()
    } else {
        existing_pages
            .iter()
            .take(40)
            .cloned()
            .collect::<Vec<_>>()
            .join(", ")
    };

    format!(
        r#"당신은 LLM Wiki + 온톨로지 지식 정리 엔진입니다.
아래 문서를 분석하여 핵심 사실을 추출하고 반드시 순수 JSON 객체 하나만 출력하세요(설명·마크다운 코드펜스 금지).

[규칙]
1. page: "projects/<이름>" 또는 "concepts/<이름>" 형식. 기존 페이지 목록과 맞으면 재사용하세요: {pages_hint}
2. facts: 문서의 핵심 결정·스펙·수치·구조·제약·이슈를 3~12개의 간결한 한국어 한 줄 사실로 추출.
3. relation (선택): 허용된 술어 6종만 사용: depends_on, part_of, caused_by, fixes, supersedes, constrained_by.
   형식: "<predicate> -> <target_page>" (예: "part_of -> projects/MbtA"). 확실하지 않으면 null.
4. source: "{title}.{format}" 형식의 출처 표기.

[출력 JSON 스키마]
{{
  "summary": "문서 핵심 2~3줄 요약",
  "suggested_page": "concepts/{slug}",
  "facts": [
    {{
      "page": "concepts/{slug}",
      "fact": "핵심 사실 한 줄",
      "source": "{title}.{format}",
      "relation": "part_of -> projects/example"
    }}
  ]
}}

[문서 정보]
제목: {title}
형식: {format}
원문 길이: {chars}자{trunc_note}

[문서 본문]
{body}
"#,
        pages_hint = pages_hint,
        title = doc.title,
        format = doc.format,
        slug = sanitize_slug(&doc.title),
        chars = doc.char_count,
        trunc_note = if truncated { " (앞부분 일부 전달)" } else { "" },
        body = body,
    )
}

pub fn parse_claude_json_response(
    stdout: &str,
    doc: &ParsedDocument,
) -> std::result::Result<(String, String, Vec<ProposedFact>), String> {
    // `claude -p --output-format json` wraps the assistant text inside `{"result": "..."}`.
    let inner_text = if let Ok(v) = serde_json::from_str::<Value>(stdout.trim()) {
        if let Some(res) = v.get("result").and_then(|r| r.as_str()) {
            res.to_string()
        } else if v.get("facts").is_some() {
            stdout.trim().to_string()
        } else {
            stdout.to_string()
        }
    } else {
        stdout.to_string()
    };

    let json_slice = extract_json_object(&inner_text)
        .ok_or_else(|| "응답에서 JSON 객체를 찾지 못했습니다".to_string())?;
    let parsed: Value = serde_json::from_str(json_slice).map_err(|e| e.to_string())?;

    let default_page = format!("concepts/{}", sanitize_slug(&doc.title));
    let default_source = format!("{}.{}", doc.title, doc.format);

    let summary = parsed
        .get("summary")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let suggested_page = parsed
        .get("suggested_page")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(&default_page)
        .to_string();

    let mut facts = Vec::new();
    if let Some(arr) = parsed.get("facts").and_then(|v| v.as_array()) {
        for item in arr {
            let fact_text = item
                .get("fact")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .replace('\n', " ");
            if fact_text.is_empty() {
                continue;
            }
            let page = item
                .get("page")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or(&suggested_page)
                .to_string();
            let source = item
                .get("source")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or(&default_source)
                .to_string();

            let raw_rel = item
                .get("relation")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty());

            let relation = raw_rel.and_then(|r| {
                let rel = parse_relation_str(r)?;
                match ontology::validate_relation(Some(&rel)) {
                    Ok(Some((p, t))) => Some(format!("{} -> {}", p, t)),
                    _ => None,
                }
            });

            facts.push(ProposedFact {
                page,
                fact: fact_text,
                source,
                relation,
                selected: true,
            });
        }
    }

    Ok((summary, suggested_page, facts))
}

fn extract_json_object(text: &str) -> Option<&str> {
    let start = text.find('{')?;
    let end = text.rfind('}')?;
    if end > start {
        Some(&text[start..=end])
    } else {
        None
    }
}

pub fn fallback_preview(doc: &ParsedDocument, model: Option<&str>, warning: String) -> IngestPreview {
    let page = format!("concepts/{}", sanitize_slug(&doc.title));
    let source = format!("{}.{}", doc.title, doc.format);
    let mut facts = Vec::new();

    for line in doc.markdown.lines() {
        let trimmed = line.trim().trim_start_matches('#').trim();
        if trimmed.chars().count() < 12 {
            continue;
        }
        let snippet: String = trimmed.chars().take(180).collect();
        facts.push(ProposedFact {
            page: page.clone(),
            fact: snippet,
            source: source.clone(),
            relation: None,
            selected: true,
        });
        if facts.len() >= 5 {
            break;
        }
    }

    let summary: String = doc.markdown.chars().take(240).collect();
    IngestPreview {
        document: doc.clone(),
        summary,
        suggested_page: page,
        facts,
        used_claude: false,
        model: model.map(|s| s.to_string()),
        warning: Some(warning),
    }
}

pub fn commit_ingest(
    req: &CommitIngestRequest,
    wiki_dir: &Path,
    raw_dir: &Path,
    db_path: &Path,
) -> Result<CommitIngestResult> {
    fs::create_dir_all(wiki_dir)?;
    let store = WikiStore::new(wiki_dir, wiki_dir.join(".wiki.lock"));

    let mut recorded_ids = Vec::new();
    let mut skipped_count = 0usize;
    let mut errors = Vec::new();

    for item in &req.facts {
        if !item.selected {
            skipped_count += 1;
            continue;
        }
        let page = item.page.trim();
        let fact = item.fact.trim();
        let source = item.source.trim();
        if page.is_empty() || fact.is_empty() {
            skipped_count += 1;
            continue;
        }
        let rel_opt = item
            .relation
            .as_deref()
            .and_then(parse_relation_str);

        match store.record(page, fact, source, "", rel_opt.as_ref()) {
            Ok(msg) => recorded_ids.push(msg),
            Err(e) => errors.push(format!("[{}] {}", page, e)),
        }
    }

    let raw_saved_path = if req.save_raw && !req.document.markdown.trim().is_empty() {
        let imports_dir = raw_dir.join("imports");
        fs::create_dir_all(&imports_dir)?;
        let slug = sanitize_slug(&req.document.title);
        let mut target = imports_dir.join(format!("{}.md", slug));
        if target.exists() {
            let stamp = Local::now().format("%Y%m%d_%H%M%S");
            target = imports_dir.join(format!("{}_{}.md", slug, stamp));
        }
        let header = format!(
            "# {}\n\n- source: `{}`\n- format: `{}`\n- imported_at: `{}`\n\n---\n\n",
            req.document.title,
            req.document.source_path,
            req.document.format,
            Local::now().format("%Y-%m-%d %H:%M:%S"),
        );
        let mut content = header;
        content.push_str(&req.document.markdown);
        content.push('\n');
        fs::write(&target, content)?;
        Some(target.to_string_lossy().into_owned())
    } else {
        None
    };

    let (indexed_wiki_chunks, indexed_raw_chunks) = if req.rebuild_index {
        let idx = WikiIndex::new(db_path);
        idx.rebuild(&store)?;
        let wc = idx.count()?;
        let rc = if raw_dir.is_dir() {
            idx.rebuild_raw(raw_dir)?;
            idx.raw_count()?
        } else {
            0
        };
        (wc, rc)
    } else {
        (0, 0)
    };

    Ok(CommitIngestResult {
        recorded_ids,
        skipped_count,
        errors,
        raw_saved_path,
        indexed_wiki_chunks,
        indexed_raw_chunks,
    })
}

pub fn parse_relation_str(s: &str) -> Option<Relation> {
    let trimmed = s.trim();
    let (pred, target) = trimmed.split_once("->")?;
    let pred = pred.trim();
    let target = target.trim();
    if pred.is_empty() || target.is_empty() {
        return None;
    }
    Some(Relation {
        predicate: pred.to_string(),
        target: target.to_string(),
    })
}

pub fn sanitize_slug(raw: &str) -> String {
    let mut out = String::new();
    let mut prev_dash = false;
    for ch in raw.chars() {
        if ch.is_alphanumeric() || ('\u{AC00}'..='\u{D7A3}').contains(&ch) {
            out.push(ch);
            prev_dash = false;
        } else if !prev_dash && !out.is_empty() {
            out.push('-');
            prev_dash = true;
        }
    }
    let trimmed = out.trim_matches('-').to_string();
    if trimmed.is_empty() {
        "document".to_string()
    } else {
        trimmed
    }
}

pub fn default_user_home() -> PathBuf {
    std::env::var_os("HOME")
        .or_else(|| std::env::var_os("USERPROFILE"))
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("."))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::doc_parser::ParsedDocument;
    use tempfile::tempdir;

    #[test]
    fn parses_claude_json_wrapper_and_validates_relations() {
        let doc = ParsedDocument {
            title: "Architecture Spec".into(),
            format: "pdf".into(),
            source_path: "/tmp/spec.pdf".into(),
            markdown: "SQLite FTS5 trigram index is used.".into(),
            units: 1,
            char_count: 34,
            warnings: vec![],
        };
        let stdout = r#"{"type":"result","result":"```json\n{\"summary\":\"요약\",\"suggested_page\":\"projects/MbtA\",\"facts\":[{\"page\":\"projects/MbtA\",\"fact\":\"FTS5 trigram 사용\",\"source\":\"Architecture Spec.pdf\",\"relation\":\"part_of -> projects/MbtA\"},{\"page\":\"projects/MbtA\",\"fact\":\"잘못된 술어 무시\",\"source\":\"Architecture Spec.pdf\",\"relation\":\"invalid_pred -> projects/X\"}]}\n```"}"#;
        let (summary, page, facts) = parse_claude_json_response(stdout, &doc).unwrap();
        assert_eq!(summary, "요약");
        assert_eq!(page, "projects/MbtA");
        assert_eq!(facts.len(), 2);
        assert_eq!(facts[0].relation.as_deref(), Some("part_of -> projects/MbtA"));
        assert_eq!(facts[1].relation, None);
    }

    #[test]
    fn commit_ingest_writes_wiki_and_raw_imports_without_overwriting() {
        let dir = tempdir().unwrap();
        let wiki_dir = dir.path().join("wiki");
        let raw_dir = dir.path().join("raw");
        let db_path = dir.path().join("wiki-index.db");

        let doc = ParsedDocument {
            title: "Design Note".into(),
            format: "md".into(),
            source_path: "/tmp/design.md".into(),
            markdown: "Tauri v2 cross-platform desktop app uses Rust core.".into(),
            units: 1,
            char_count: 50,
            warnings: vec![],
        };
        let req = CommitIngestRequest {
            document: doc,
            facts: vec![
                ProposedFact {
                    page: "projects/MbtA".into(),
                    fact: "Tauri v2 데스크톱 GUI가 Rust 코어를 공유한다".into(),
                    source: "Design Note.md".into(),
                    relation: Some("part_of -> projects/MbtA".into()),
                    selected: true,
                },
                ProposedFact {
                    page: "projects/MbtA".into(),
                    fact: "선택 해제된 항목".into(),
                    source: "Design Note.md".into(),
                    relation: None,
                    selected: false,
                },
            ],
            save_raw: true,
            rebuild_index: true,
        };

        let res = commit_ingest(&req, &wiki_dir, &raw_dir, &db_path).unwrap();
        assert_eq!(res.recorded_ids.len(), 1);
        assert_eq!(res.skipped_count, 1);
        assert!(res.errors.is_empty());
        assert!(res.raw_saved_path.is_some());
        assert!(res.indexed_wiki_chunks >= 1);
        assert!(res.indexed_raw_chunks >= 1);
    }
}
