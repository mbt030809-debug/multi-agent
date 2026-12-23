//! Read-only raw/ source indexing, markdown chunking, and secret redaction.
//!
//! Never modifies, creates, or deletes files in `raw/`.

use std::fs::File;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use std::time::Instant;

use glob_match::glob_match;
use regex::Regex;
use sha2::{Digest, Sha256};
use walkdir::WalkDir;

use crate::error::Result;
use crate::index::WikiIndex;

pub const ALLOWED_EXTS: [&str; 6] = [".md", ".txt", ".log", ".json", ".yaml", ".yml"];

pub const EXCLUDED_PATTERNS: [&str; 14] = [
    ".env",
    ".env.*",
    "*token*",
    "*secret*",
    "*.key",
    "*_key*",
    "*-key*",
    "*apikey*",
    "*credential*",
    "*password*",
    "*.pem",
    "*.p12",
    "*.jks",
    "*.keystore",
];

struct SecretPatterns {
    plain: Vec<Regex>,
    group1: Vec<Regex>,
}

fn secret_patterns() -> &'static SecretPatterns {
    static PATS: OnceLock<SecretPatterns> = OnceLock::new();
    PATS.get_or_init(|| SecretPatterns {
        plain: vec![
            // ASCII 낱말 경계: 한글 조사가 바로 붙어도 가림
            Regex::new(r"(?-u:\b)github_pat_[A-Za-z0-9_]{20,}(?-u:\b)").unwrap(),
            Regex::new(r"(?-u:\b)gh[pousr]_[A-Za-z0-9]{20,}(?-u:\b)").unwrap(),
            Regex::new(r"(?-u:\b)sk-[A-Za-z0-9_-]{16,}(?-u:\b)").unwrap(),
            Regex::new(r"(?-u:\b)AKIA[0-9A-Z]{16}(?-u:\b)").unwrap(),
            Regex::new(r"(?-u:\b)AIza[0-9A-Za-z_-]{20,}(?-u:\b)").unwrap(),
            Regex::new(r"(?-u:\b)glpat-[A-Za-z0-9_-]{20,}(?:\.[A-Za-z0-9_-]+)*").unwrap(),
            Regex::new(r"(?-u:\b)xox[a-z]-[A-Za-z0-9-]{10,}").unwrap(),
            Regex::new(r"(?-u:\b)hf_[A-Za-z0-9]{20,}(?-u:\b)").unwrap(),
        ],
        group1: vec![
            Regex::new(r"(?i)(bearer\s+)[A-Za-z0-9._\-]{16,}").unwrap(),
            Regex::new(
                r#"(?i)((?:api[_-]?key|access[_-]?token|auth[_-]?token|token|secret|password|passwd)\s*[:=]\s*['"]?)([^\s'",;]{6,})"#,
            )
            .unwrap(),
        ],
    })
}

fn heading_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^(#{1,4})\s+(.*\S)\s*$").unwrap())
}

/// Sibling `raw/` directory of `wiki_dir`, if it exists.
pub fn default_raw_dir(wiki_dir: &Path) -> Option<PathBuf> {
    let abs = std::fs::canonicalize(wiki_dir).unwrap_or_else(|_| wiki_dir.to_path_buf());
    let parent = abs.parent()?;
    let cand = parent.join("raw");
    if cand.is_dir() {
        Some(cand)
    } else {
        None
    }
}

/// 비밀값 패턴이 들어 있는지 검사.
pub fn has_secret(text: &str) -> bool {
    redact_secrets(text) != text
}

/// `imports/`(문서 넣기가 저장한 원문, 내용은 저장 전에 가림)에서 이름만으로 비밀 파일로 보는 경우.
/// `token-설계.md`, `MbtA-keyboard.md` 는 해당하지 않고 `token.md`, `passwords_20260101_000000.md` 는 해당함.
fn is_secret_file_name(low_name: &str) -> bool {
    if ["*.key", "*.pem", "*.p12", "*.jks", "*.keystore"]
        .iter()
        .any(|p| glob_match(p, low_name))
    {
        return true;
    }
    let stem = low_name.rsplit_once('.').map(|(s, _)| s).unwrap_or(low_name);
    let core: String = stem
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.chars().all(|c| c.is_ascii_digit()))
        .collect();
    matches!(
        core.as_str(),
        "token" | "tokens" | "secret" | "secrets" | "apikey" | "apikeys" | "credential"
            | "credentials" | "password" | "passwords" | "passwd" | "privatekey"
            | "secretkey" | "accesskey" | "accesstoken"
    )
}

/// Check if a relative path should be excluded for security or unsupported extension.
pub fn is_excluded(rel_path: &str) -> bool {
    let norm = rel_path.replace('\\', "/");
    let imported = norm.starts_with("imports/");
    for (i, part) in norm.split('/').filter(|p| !p.is_empty()).enumerate() {
        if part.starts_with('.') && part != "." {
            return true;
        }
        let low = part.to_lowercase();
        if imported && i > 0 {
            if is_secret_file_name(&low) {
                return true;
            }
        } else if EXCLUDED_PATTERNS.iter().any(|pat| glob_match(pat, &low)) {
            return true;
        }
    }
    let low_norm = norm.to_lowercase();
    let ext = match low_norm.rfind('.') {
        Some(idx) => {
            let after_slash = low_norm.rfind('/').map(|s| idx > s).unwrap_or(true);
            if after_slash {
                &low_norm[idx..]
            } else {
                ""
            }
        }
        None => "",
    };
    !ALLOWED_EXTS.contains(&ext)
}

/// Mask API keys, tokens, and passwords with `[REDACTED]`.
pub fn redact_secrets(text: &str) -> String {
    let pats = secret_patterns();
    let mut out = text.to_string();
    for rx in &pats.plain {
        out = rx.replace_all(&out, "[REDACTED]").into_owned();
    }
    for rx in &pats.group1 {
        out = rx.replace_all(&out, "${1}[REDACTED]").into_owned();
    }
    out
}

/// Compute SHA-256 hex digest of a file (read-only).
pub fn sha256_file(path: &Path) -> std::io::Result<String> {
    let mut fh = File::open(path)?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 65536];
    loop {
        let n = fh.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    let digest = hasher.finalize();
    Ok(digest.iter().map(|b| format!("{:02x}", b)).collect())
}

/// Sorted list of `(rel_path, abs_path)` under `raw_dir` (read-only).
pub fn iter_raw_files(raw_dir: &Path) -> Vec<(String, PathBuf)> {
    if !raw_dir.is_dir() {
        return Vec::new();
    }
    let mut out = Vec::new();
    let walker = WalkDir::new(raw_dir).into_iter().filter_entry(|e| {
        if e.depth() == 0 {
            return true;
        }
        let name = e.file_name().to_string_lossy();
        !name.starts_with('.')
    });

    for entry in walker.flatten() {
        if !entry.file_type().is_file() {
            continue;
        }
        if let Ok(rel) = entry.path().strip_prefix(raw_dir) {
            let rel_str = rel.to_string_lossy().replace('\\', "/");
            if is_excluded(&rel_str) {
                continue;
            }
            out.push((rel_str, entry.path().to_path_buf()));
        }
    }
    out.sort_by(|a, b| a.0.cmp(&b.0));
    out
}

/// Split markdown text into `(heading, redacted_chunk_text)` pairs.
pub fn chunk_markdown(text: &str, max_chars: usize) -> Vec<(String, String)> {
    let mut heading = String::new();
    let mut buf: Vec<String> = Vec::new();
    let mut buf_len: usize = 0;
    let mut chunks: Vec<(String, String)> = Vec::new();

    let flush = |heading: &str, buf: &mut Vec<String>, buf_len: &mut usize, chunks: &mut Vec<(String, String)>| {
        let body = buf.join("\n").trim().to_string();
        if !body.is_empty() {
            chunks.push((heading.to_string(), redact_secrets(&body)));
        }
        buf.clear();
        *buf_len = 0;
    };

    for line in text.lines() {
        if let Some(caps) = heading_re().captures(line) {
            flush(&heading, &mut buf, &mut buf_len, &mut chunks);
            heading = caps[2].trim().chars().take(120).collect();
            continue;
        }
        if line.trim().is_empty() {
            if buf_len >= max_chars / 2 {
                flush(&heading, &mut buf, &mut buf_len, &mut chunks);
            } else if !buf.is_empty() {
                buf.push(String::new());
            }
            continue;
        }
        let line_chars = line.chars().count();
        if buf_len + line_chars + 1 > max_chars && !buf.is_empty() {
            flush(&heading, &mut buf, &mut buf_len, &mut chunks);
        }
        buf.push(line.to_string());
        buf_len += line_chars + 1;
    }
    flush(&heading, &mut buf, &mut buf_len, &mut chunks);
    chunks
}

#[derive(Debug, Clone, serde::Serialize)]
pub struct IngestStats {
    pub files: usize,
    pub chunks: usize,
    pub elapsed_ms: u64,
}

/// Read-only index ingestion of `raw_dir`.
pub fn ingest_raw(idx: &WikiIndex, raw_dir: Option<&Path>, rebuild: bool) -> Result<IngestStats> {
    let t0 = Instant::now();
    let dir = match raw_dir {
        Some(d) if d.is_dir() => d,
        _ => {
            return Ok(IngestStats {
                files: 0,
                chunks: 0,
                elapsed_ms: 0,
            });
        }
    };
    let files = if rebuild {
        idx.rebuild_raw(dir)?
    } else {
        idx.sync_raw(dir)?
    };
    let chunks = idx.raw_count()?;
    Ok(IngestStats {
        files,
        chunks,
        elapsed_ms: t0.elapsed().as_millis() as u64,
    })
}
