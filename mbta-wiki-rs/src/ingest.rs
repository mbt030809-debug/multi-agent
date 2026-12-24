//! Document ingestion pipeline: Claude Code CLI structured extraction + preview/commit to Wiki & Scoped RAG.

use std::collections::BTreeSet;
use std::ffi::OsStr;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

use chrono::Local;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};

use crate::doc_parser::{self, ParsedDocument};
use crate::error::{Result, WikiError};
use crate::index::WikiIndex;
use crate::ontology::{self, Relation};
use crate::raw::{self, redact_secrets};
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
    /// 이미 넣은 문서에도 사실을 더 씀 (반영한 미리보기를 고쳐 다시 반영할 때)
    #[serde(default)]
    pub allow_reimport: bool,
    /// Claude 가 뽑은 사실인지. 로컬 초안이면 문서를 "이미 넣음"으로 적지 않아 다시 추출할 수 있음
    #[serde(default = "default_true")]
    pub used_claude: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CommitIngestResult {
    pub recorded_ids: Vec<String>,
    pub skipped_count: usize,
    pub errors: Vec<String>,
    pub raw_saved_path: Option<String>,
    pub indexed_wiki_chunks: usize,
    pub indexed_raw_chunks: usize,
    /// 같은 문서·같은 사실이라 다시 쓰지 않은 건수
    #[serde(default)]
    pub duplicate_count: usize,
    #[serde(default)]
    pub already_imported: bool,
    /// 저장은 됐지만 알려야 할 내용
    #[serde(default)]
    pub warnings: Vec<String>,
}

/// 파일 하나의 처리 결과.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FileOutcome {
    pub path: String,
    pub ok: bool,
    pub message: String,
    pub preview: Option<IngestPreview>,
    pub result: Option<CommitIngestResult>,
}

/// 외부 명령을 만듦. 윈도우에서는 콘솔 창을 띄우지 않음.
pub fn quiet_command(program: impl AsRef<OsStr>) -> Command {
    #[allow(unused_mut)]
    let mut cmd = Command::new(program);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    cmd
}

fn find_claude_binary() -> &'static str {
    #[cfg(windows)]
    {
        for cand in ["claude.cmd", "claude.exe", "claude"] {
            if quiet_command(cand)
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
    match quiet_command(bin).arg("--version").output() {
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

/// 추출 명령의 인자. 문서 글이 지시문처럼 읽혀도 도구·MCP 를 쓰지 못하게 모두 끔.
fn extraction_args(model: Option<&str>) -> Vec<String> {
    let mut args: Vec<String> = [
        "-p",
        "--output-format",
        "json",
        "--tools",
        "",
        "--strict-mcp-config",
    ]
    .iter()
    .map(|s| s.to_string())
    .collect();
    if let Some(m) = model.map(str::trim).filter(|m| !m.is_empty()) {
        args.push("--model".to_string());
        args.push(m.to_string());
    }
    args
}

pub fn extract_with_claude(
    doc: &ParsedDocument,
    existing_pages: &[String],
    model: Option<&str>,
) -> IngestPreview {
    let bin = find_claude_binary();
    let prompt = build_extraction_prompt(doc, existing_pages);

    let mut cmd = quiet_command(bin);
    cmd.args(extraction_args(model));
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
    // 밖으로 보내기 전에 가림. 자른 뒤에 가리면 경계에 걸친 값이 남으므로 먼저 가림
    let safe = redact_secrets(&doc.markdown);
    let title = redact_secrets(&doc.title);
    let body: String = safe.chars().take(MAX_PROMPT_CHARS).collect();
    let truncated = safe.chars().count() > MAX_PROMPT_CHARS;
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
        title = title,
        format = doc.format,
        slug = sanitize_slug(&title),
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

    // 줄로 나누면 여러 줄 개인 키를 알아볼 수 없으므로 먼저 가림
    let safe = redact_secrets(&doc.markdown);
    for line in safe.lines() {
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

    let summary: String = safe.chars().take(240).collect();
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

/// 이미 사실을 쓴 문서 목록 (점 파일이라 페이지·색인에서 빠짐).
/// 한 줄은 `해시<TAB>페이지<TAB>페이지…` 이고, 옛 줄에는 해시만 있음.
const IMPORTED_MARKER: &str = ".imported-docs";

/// 이미 넣은 문서인지. 그때 쓴 페이지가 모두 없어졌으면 새 문서로 봄. 해시만 있는 옛 줄은 넣은 것으로 봄.
fn is_imported(marker_text: &str, digest: &str, store: &WikiStore) -> bool {
    let mut existing: Option<Vec<String>> = None;
    marker_text.lines().any(|line| {
        let mut cols = line.split('\t');
        if cols.next() != Some(digest) {
            return false;
        }
        let pages: Vec<&str> = cols.filter(|p| !p.is_empty()).collect();
        if pages.is_empty() {
            return true;
        }
        let names = existing.get_or_insert_with(|| store.names());
        pages.iter().any(|p| names.iter().any(|n| n == p))
    })
}

fn sha256_hex(text: &str) -> String {
    Sha256::digest(text.as_bytes())
        .iter()
        .map(|b| format!("{:02x}", b))
        .collect()
}

/// 본문이 같은 원문이 `imports/` 에 있으면 그것을 쓰고, 없으면 덮어쓰지 않는 새 이름으로 씀.
fn save_raw_import(imports_dir: &Path, doc: &ParsedDocument) -> Result<PathBuf> {
    fs::create_dir_all(imports_dir)?;
    let slug = sanitize_slug(&doc.title);
    let body = format!("{}\n", doc.markdown);
    for entry in fs::read_dir(imports_dir)?.flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        if !name.starts_with(&slug) || !name.ends_with(".md") {
            continue;
        }
        if let Ok(text) = fs::read_to_string(entry.path()) {
            if text.split_once("\n---\n\n").map(|(_, b)| b) == Some(body.as_str()) {
                return Ok(entry.path());
            }
        }
    }

    let now = Local::now();
    let content = format!(
        "# {}\n\n- source: `{}`\n- format: `{}`\n- imported_at: `{}`\n\n---\n\n{}",
        doc.title,
        doc.source_path,
        doc.format,
        now.format("%Y-%m-%d %H:%M:%S"),
        body,
    );
    let stamp = now.format("%Y%m%d_%H%M%S").to_string();
    let mut target = imports_dir.join(format!("{}.md", slug));
    let mut seq = 1usize;
    loop {
        match fs::OpenOptions::new().write(true).create_new(true).open(&target) {
            Ok(mut fh) => {
                fh.write_all(content.as_bytes())?;
                return Ok(target);
            }
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
                target = imports_dir.join(if seq == 1 {
                    format!("{}_{}.md", slug, stamp)
                } else {
                    format!("{}_{}_{}.md", slug, stamp, seq)
                });
                seq += 1;
            }
            Err(e) => return Err(e.into()),
        }
    }
}

pub fn commit_ingest(
    req: &CommitIngestRequest,
    wiki_dir: &Path,
    raw_dir: &Path,
    db_path: &Path,
) -> Result<CommitIngestResult> {
    // 저장하는 값은 모두 여기서 가림
    let mut doc = req.document.clone();
    doc.title = redact_secrets(&doc.title);
    doc.source_path = redact_secrets(&doc.source_path);
    doc.markdown = redact_secrets(&doc.markdown);
    if !doc.markdown.chars().any(char::is_alphanumeric) {
        return Err(WikiError::InvalidInput(
            "글자를 얻지 못한 문서라 저장하지 않았습니다".to_string(),
        ));
    }

    fs::create_dir_all(wiki_dir)?;
    let store = WikiStore::new(wiki_dir, WikiStore::default_lock_file(wiki_dir));

    let digest = sha256_hex(&doc.markdown);
    let marker = wiki_dir.join(IMPORTED_MARKER);
    let known = fs::read_to_string(&marker)
        .map(|s| is_imported(&s, &digest, &store))
        .unwrap_or(false);
    let already_imported = known && !req.allow_reimport;

    let mut recorded_ids = Vec::new();
    let mut skipped_count = 0usize;
    let mut duplicate_count = 0usize;
    let mut errors = Vec::new();
    let mut warnings = Vec::new();
    let mut written_pages: BTreeSet<String> = BTreeSet::new();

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
        if already_imported {
            duplicate_count += 1;
            continue;
        }
        let rel_opt = item
            .relation
            .as_deref()
            .and_then(parse_relation_str);

        let outcome = store.record(page, fact, source, "", rel_opt.as_ref());
        if outcome.is_ok() {
            if let Some((name, _)) = store.resolve(page).or_else(|| store.wiki_path(page).ok()) {
                written_pages.insert(name);
            }
        }
        match outcome {
            Ok(msg) if msg.ends_with("다시 쓰지 않음") => duplicate_count += 1,
            Ok(msg) => recorded_ids.push(msg),
            Err(e) => errors.push(redact_secrets(&format!("[{}] {}", page, e))),
        }
    }

    if req.used_claude && !known && errors.is_empty() && recorded_ids.len() + duplicate_count > 0 {
        let written = fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open(&marker)
            .and_then(|mut fh| {
                let pages: Vec<String> = written_pages.into_iter().collect();
                writeln!(fh, "{}\t{}", digest, pages.join("\t"))
            });
        if let Err(e) = written {
            warnings.push(format!("재입력 확인 기록 실패: {}", e));
        }
    }

    let raw_saved_path = if req.save_raw {
        match save_raw_import(&raw_dir.join("imports"), &doc) {
            Ok(target) => {
                let file_name = target
                    .file_name()
                    .map(|n| n.to_string_lossy().into_owned())
                    .unwrap_or_default();
                if raw::is_excluded(&format!("imports/{}", file_name)) {
                    warnings.push(format!(
                        "파일 이름이 비밀 파일 이름이라 원문({})은 저장만 하고 검색 색인에서 뺐습니다. 이름을 바꿔 다시 넣으면 검색됩니다.",
                        file_name
                    ));
                }
                Some(target.to_string_lossy().into_owned())
            }
            Err(e) => {
                errors.push(format!("원문 저장 실패: {}", e));
                None
            }
        }
    } else {
        None
    };

    let mut indexed_wiki_chunks = 0;
    let mut indexed_raw_chunks = 0;
    if req.rebuild_index {
        let rebuilt = (|| -> Result<(usize, usize)> {
            let idx = WikiIndex::new(db_path);
            idx.rebuild(&store)?;
            let wc = idx.count()?;
            let rc = if raw_dir.is_dir() {
                idx.rebuild_raw(raw_dir)?;
                idx.raw_count()?
            } else {
                0
            };
            Ok((wc, rc))
        })();
        match rebuilt {
            Ok((wc, rc)) => {
                indexed_wiki_chunks = wc;
                indexed_raw_chunks = rc;
            }
            Err(e) => warnings.push(format!("저장은 됐지만 검색 색인에 실패했습니다: {}", e)),
        }
    }

    Ok(CommitIngestResult {
        recorded_ids,
        skipped_count,
        errors,
        raw_saved_path,
        indexed_wiki_chunks,
        indexed_raw_chunks,
        duplicate_count,
        already_imported,
        warnings,
    })
}

/// 파일 하나를 읽고 사실을 뽑아 반영함. 실패는 오류가 아니라 결과로 돌려줌.
pub fn ingest_file(
    path: &Path,
    wiki_dir: &Path,
    raw_dir: &Path,
    db_path: &Path,
    save_raw: bool,
    rebuild_index: bool,
    extract: impl Fn(&ParsedDocument) -> IngestPreview,
) -> FileOutcome {
    let shown = path.to_string_lossy().into_owned();
    let failed = |message: String| FileOutcome {
        path: shown.clone(),
        ok: false,
        message,
        preview: None,
        result: None,
    };
    let doc = match doc_parser::parse_file(path) {
        Ok(d) => d,
        Err(e) => return failed(e.to_string()),
    };
    let preview = extract(&doc);
    let req = CommitIngestRequest {
        document: preview.document.clone(),
        facts: preview.facts.clone(),
        save_raw,
        rebuild_index,
        allow_reimport: false,
        used_claude: preview.used_claude,
    };
    match commit_ingest(&req, wiki_dir, raw_dir, db_path) {
        Ok(result) => {
            let mut notes = doc.warnings.clone();
            notes.extend(preview.warning.clone());
            FileOutcome {
                path: shown.clone(),
                ok: result.errors.is_empty(),
                message: describe_result(&result, &notes),
                preview: Some(preview),
                result: Some(result),
            }
        }
        Err(e) => failed(e.to_string()),
    }
}

/// 여러 파일을 차례로 모두 처리함. 하나가 실패해도 나머지를 계속함.
pub fn ingest_files(
    paths: &[PathBuf],
    wiki_dir: &Path,
    raw_dir: &Path,
    db_path: &Path,
    extract: impl Fn(&ParsedDocument) -> IngestPreview,
) -> Vec<FileOutcome> {
    paths
        .iter()
        .map(|p| ingest_file(p, wiki_dir, raw_dir, db_path, true, true, &extract))
        .collect()
}

/// 화면에 보일 결과 한 줄.
pub fn describe_result(res: &CommitIngestResult, notes: &[String]) -> String {
    let mut parts = Vec::new();
    if res.already_imported {
        parts.push("이미 넣은 문서라 사실을 다시 쓰지 않음".to_string());
    } else {
        parts.push(format!("위키 {}건 기록", res.recorded_ids.len()));
        if res.duplicate_count > 0 {
            parts.push(format!("같은 사실 {}건 건너뜀", res.duplicate_count));
        }
    }
    if let Some(first) = res.errors.first() {
        parts.push(format!("오류 {}건: {}", res.errors.len(), first));
    }
    parts.extend(res.warnings.iter().cloned());
    parts.extend(notes.iter().cloned());
    parts.join(" · ")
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
            allow_reimport: false,
            used_claude: true,
        };

        let res = commit_ingest(&req, &wiki_dir, &raw_dir, &db_path).unwrap();
        assert_eq!(res.recorded_ids.len(), 1);
        assert_eq!(res.skipped_count, 1);
        assert!(res.errors.is_empty());
        assert!(res.raw_saved_path.is_some());
        assert!(res.indexed_wiki_chunks >= 1);
        assert!(res.indexed_raw_chunks >= 1);
    }

    fn doc_with(markdown: String) -> ParsedDocument {
        ParsedDocument {
            title: "Note".into(),
            format: "md".into(),
            source_path: "Note.md".into(),
            char_count: markdown.chars().count(),
            markdown,
            units: 1,
            warnings: vec![],
        }
    }

    #[test]
    fn prompt_and_local_draft_never_contain_secrets() {
        let token = format!("{}_{}", "ghp", "a1B2".repeat(9));
        // 48,000자 경계에 걸친 토큰
        let pad = "가".repeat(MAX_PROMPT_CHARS - 12);
        let prompt = build_extraction_prompt(&doc_with(format!("{} {} 끝", pad, token)), &[]);
        assert!(!prompt.contains(&token[..8]), "잘린 앞부분도 남으면 안 됨");
        assert!(prompt.contains("앞부분 일부 전달"));

        let key_line = "Zm9vYmFy".repeat(8);
        let key = format!(
            "-----BEGIN {k}-----\n{l}\n{l}\n-----END {k}-----",
            k = "PRIVATE KEY",
            l = key_line
        );
        let doc = doc_with(format!("접속 값은 {} 이고 아래는 키다\n{}\n", token, key));
        let prompt = build_extraction_prompt(&doc, &[]);
        assert!(!prompt.contains(&token) && !prompt.contains(&key_line));
        assert!(prompt.contains("[REDACTED]"));

        let draft = fallback_preview(&doc, None, String::new());
        assert!(!draft.summary.contains(&key_line));
        assert!(!draft
            .facts
            .iter()
            .any(|f| f.fact.contains(&key_line) || f.fact.contains(&token)));
    }

    #[test]
    fn extraction_command_disables_tools_and_mcp() {
        let args = extraction_args(Some(" sonnet "));
        let tools = args.iter().position(|a| a == "--tools").unwrap();
        assert_eq!(args[tools + 1], "");
        assert!(args.iter().any(|a| a == "--strict-mcp-config"));
        assert_eq!(&args[args.len() - 2..], ["--model", "sonnet"]);
        assert!(!extraction_args(None).iter().any(|a| a == "--model"));
    }
}
