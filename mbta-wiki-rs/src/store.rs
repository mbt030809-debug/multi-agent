//! Markdown SSOT wiki store: fact line format, page resolution, recording, reading, exact search.

use std::collections::HashSet;
use std::fs::{self, File, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;

use chrono::Local;
use regex::Regex;
use serde::{Deserialize, Serialize};
use walkdir::WalkDir;

use crate::error::{Result, WikiError};
use crate::ontology::{self, Relation};
use crate::raw::{has_secret, redact_secrets};

static TMP_COUNTER: AtomicU64 = AtomicU64::new(0);

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedFact {
    pub id_num: u64,
    pub fact_id: String,
    pub text: String,
    pub src: String,
    pub start: String,
    pub end: String,
    pub rel_pred: String,
    pub rel_target: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SearchHit {
    pub ended: bool,
    pub neg_score: i64,
    pub page: String,
    pub line: String,
}

pub fn fact_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"^- \[f(\d+)\] (.*) \| 출처: (.*) \| (\d{4}-\d{2}-\d{2})~(\d{4}-\d{2}-\d{2})?(?: \| 관계: ([a-z_]+) -> \[\[([^\[\]]+)\]\])?(?: \| 대체: f\d+)?$",
        )
        .unwrap()
    })
}

fn link_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\[\[([^\[\]]+?)\]\]").unwrap())
}

fn wiki_link_raw_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\[\[[^\[\]]*\]\]").unwrap())
}

fn ws_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\s+").unwrap())
}

fn part_clean_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"[:*?"<>|#^\[\]\r\n\t]+"#).unwrap())
}

fn flat_clean_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"[\\/:*?"<>|#^\[\]\r\n\t]+"#).unwrap())
}

fn code_fence_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?s)```.*?```").unwrap())
}

fn inline_code_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"`[^`\n]+`").unwrap())
}

pub fn parse_fact_line(line: &str) -> Option<ParsedFact> {
    let caps = fact_re().captures(line)?;
    let num_str = caps.get(1)?.as_str();
    let id_num = num_str.parse::<u64>().ok()?;
    Some(ParsedFact {
        id_num,
        fact_id: format!("f{}", num_str),
        text: caps.get(2).map(|m| m.as_str()).unwrap_or("").to_string(),
        src: caps.get(3).map(|m| m.as_str()).unwrap_or("").to_string(),
        start: caps.get(4).map(|m| m.as_str()).unwrap_or("").to_string(),
        end: caps.get(5).map(|m| m.as_str()).unwrap_or("").to_string(),
        rel_pred: caps.get(6).map(|m| m.as_str()).unwrap_or("").to_string(),
        rel_target: caps.get(7).map(|m| m.as_str()).unwrap_or("").to_string(),
    })
}

/// Clean text to preserve single-line fact format (`|` inside `[[...]]` is preserved).
pub fn wiki_clean(text: &str) -> String {
    let protected = wiki_link_raw_re().replace_all(text, |caps: &regex::Captures| {
        caps[0].replace('|', "\x00")
    });
    let replaced = protected.replace('|', "/").replace("~~", "");
    let collapsed = ws_re().replace_all(&replaced, " ");
    collapsed.replace('\x00', "|").trim().to_string()
}

/// 페이지 이름·관계 대상은 파일·index·log 에 그대로 남으므로 가리지 않고 거절함. 오류 문구에 값을 넣지 않음.
fn reject_secret_name(value: &str, what: &str) -> Result<()> {
    if has_secret(value) || has_secret(&wiki_clean(value)) {
        return Err(WikiError::InvalidInput(format!(
            "{}에 비밀값(토큰·비밀번호) 패턴이 있어 기록하지 않습니다",
            what
        )));
    }
    Ok(())
}

/// Extract `[[page]]`, `[[page|alias]]`, `[[page#heading]]` links (skipping code blocks/inline code and `wiki:`/`wiki+`).
pub fn wiki_links(text: &str) -> Vec<String> {
    let no_fence = code_fence_re().replace_all(text, "");
    let cleaned = inline_code_re().replace_all(&no_fence, "");
    let mut out = Vec::new();
    for caps in link_re().captures_iter(&cleaned) {
        let raw_s = caps[1].trim();
        let low = raw_s.to_lowercase();
        if low.starts_with("wiki:") || low.starts_with("wiki+") {
            continue;
        }
        let name = raw_s
            .split(|c| c == '|' || c == '#')
            .next()
            .unwrap_or("")
            .trim();
        if !name.is_empty() && !out.iter().any(|x| x == name) {
            out.push(name.to_string());
        }
    }
    out
}

fn truncate_chars(s: &str, max_chars: usize) -> String {
    s.chars().take(max_chars).collect()
}

fn basename_slash(s: &str) -> &str {
    s.rsplit('/').next().unwrap_or(s)
}

fn section_end_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^#{1,2}\s").unwrap())
}

/// `## <title>` 로 시작하는 절 제목 줄인지. 제목 뒤에 다른 말이 붙어도 됨.
fn is_section_title(line: &str, title: &str) -> bool {
    line.strip_prefix("##")
        .filter(|rest| rest.starts_with(char::is_whitespace))
        .map_or(false, |rest| rest.trim_start().starts_with(title))
}

/// index.md 의 해당 절 마지막 항목 뒤에 넣음. 절이 없으면 파일 끝에 만듦 (폰 store.py `_index_insert` 와 같은 규칙).
fn index_insert(text: &str, name: &str, entry: &str) -> String {
    let low = name.to_lowercase();
    let title = if low.starts_with("projects/") {
        "프로젝트"
    } else if low.starts_with("concepts/") {
        "공통 개념"
    } else {
        "기타"
    };
    let mut lines: Vec<String> = text.split_inclusive('\n').map(str::to_string).collect();
    if let Some(last) = lines.last_mut() {
        if !last.ends_with('\n') {
            last.push('\n');
        }
    }
    let Some(start) = lines.iter().position(|l| is_section_title(l, title)) else {
        let gap = if lines.last().map_or(false, |l| !l.trim().is_empty()) {
            "\n"
        } else {
            ""
        };
        return format!("{}{}## {}\n{}\n", lines.concat(), gap, title, entry);
    };
    let mut end = lines
        .iter()
        .skip(start + 1)
        .position(|l| section_end_re().is_match(l))
        .map_or(lines.len(), |i| start + 1 + i);
    while end > start + 1 && lines[end - 1].trim().is_empty() {
        end -= 1;
    }
    lines.insert(end, format!("{}\n", entry));
    lines.concat()
}

/// (글, 깨짐). UTF-8 이 아닌 글자는 U+FFFD 로 바꿔 읽음. 이 글을 원본에 다시 쓰면 안 됨.
pub fn read_page(path: &Path) -> std::io::Result<(String, bool)> {
    Ok(match String::from_utf8(fs::read(path)?) {
        Ok(text) => (text, false),
        Err(e) => (String::from_utf8_lossy(e.as_bytes()).into_owned(), true),
    })
}

#[derive(Debug, Clone)]
pub struct WikiStore {
    pub wiki_dir: PathBuf,
    pub lock_file: PathBuf,
}

impl WikiStore {
    pub fn new(wiki_dir: impl Into<PathBuf>, lock_file: impl Into<PathBuf>) -> Self {
        Self {
            wiki_dir: wiki_dir.into(),
            lock_file: lock_file.into(),
        }
    }

    /// 같은 위키를 쓰는 모든 프로그램(GUI·문서 넣기·CLI·MCP)이 함께 쓰는 잠금 파일.
    pub fn default_lock_file(wiki_dir: &Path) -> PathBuf {
        wiki_dir.join(".wiki.lock")
    }

    /// 쓰기 잠금. 돌려준 파일을 닫으면 풀림. 윈도우 잠금에는 읽기 권한이 필요해 read 도 켬.
    fn lock(&self) -> Result<File> {
        if let Some(parent) = self.lock_file.parent() {
            fs::create_dir_all(parent)?;
        }
        let fh = OpenOptions::new()
            .create(true)
            .read(true)
            .append(true)
            .open(&self.lock_file)?;
        fh.lock()?;
        Ok(fh)
    }

    pub fn wiki_path(&self, page: &str) -> Result<(String, PathBuf)> {
        let raw = page.trim();
        if raw.contains('/') && !raw.contains('\\') {
            let raw_parts: Vec<&str> = raw.split('/').collect();
            if raw_parts
                .iter()
                .all(|p| !p.is_empty() && !p.starts_with('.') && !p.contains(".."))
            {
                let cleaned_parts: Vec<String> = raw_parts
                    .iter()
                    .map(|p| {
                        let c = part_clean_re().replace_all(p, " ");
                        truncate_chars(c.trim(), 40).trim().to_string()
                    })
                    .collect();
                if cleaned_parts
                    .iter()
                    .all(|p| !p.is_empty() && !p.starts_with('.'))
                {
                    let name = truncate_chars(&cleaned_parts.join("/"), 100);
                    let mut target = self.wiki_dir.clone();
                    for (i, part) in cleaned_parts.iter().enumerate() {
                        if i + 1 == cleaned_parts.len() {
                            target.push(format!("{}.md", part));
                        } else {
                            target.push(part);
                        }
                    }
                    // Guard against path escape
                    let root_norm = fs::canonicalize(&self.wiki_dir)
                        .unwrap_or_else(|_| self.wiki_dir.clone());
                    let mut check = root_norm.clone();
                    for (i, part) in cleaned_parts.iter().enumerate() {
                        if i + 1 == cleaned_parts.len() {
                            check.push(format!("{}.md", part));
                        } else {
                            check.push(part);
                        }
                    }
                    if check.starts_with(&root_norm) {
                        return Ok((name, target));
                    }
                }
            }
        }

        let cleaned = flat_clean_re().replace_all(raw, " ");
        let name = truncate_chars(cleaned.trim(), 80).trim().to_string();
        if name.is_empty() || name.starts_with('.') {
            return Err(WikiError::InvalidInput(
                "페이지 이름이 비었거나 쓸 수 없습니다".to_string(),
            ));
        }
        let target = self.wiki_dir.join(format!("{}.md", name));
        Ok((name, target))
    }

    pub fn entries(&self) -> Vec<(String, PathBuf)> {
        if !self.wiki_dir.is_dir() {
            return Vec::new();
        }
        let mut out = Vec::new();
        let walker = WalkDir::new(&self.wiki_dir).into_iter().filter_entry(|e| {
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
            let fname = entry.file_name().to_string_lossy();
            if fname.starts_with('.') || !fname.ends_with(".md") {
                continue;
            }
            if let Ok(rel) = entry.path().strip_prefix(&self.wiki_dir) {
                let rel_str = rel.to_string_lossy().replace('\\', "/");
                if let Some(name) = rel_str.strip_suffix(".md") {
                    out.push((name.to_string(), entry.path().to_path_buf()));
                }
            }
        }
        out.sort_by(|a, b| a.0.cmp(&b.0));
        out
    }

    pub fn resolve(&self, page: &str) -> Option<(String, PathBuf)> {
        let raw = page.trim().replace('\\', "/");
        if raw.is_empty()
            || raw.starts_with('.')
            || raw.starts_with('/')
            || raw.split('/').any(|s| s == "..")
        {
            return None;
        }
        let q = if raw.to_lowercase().ends_with(".md") {
            &raw[..raw.len() - 3]
        } else {
            &raw
        };
        let ql = q.to_lowercase();
        let entries = self.entries();
        for (name, path) in &entries {
            if name.to_lowercase() == ql {
                return Some((name.clone(), path.clone()));
            }
        }
        for (name, path) in &entries {
            if basename_slash(name).to_lowercase() == ql {
                return Some((name.clone(), path.clone()));
            }
        }
        None
    }

    pub fn names(&self) -> Vec<String> {
        self.entries().into_iter().map(|(n, _)| n).collect()
    }

    pub fn record(
        &self,
        page: &str,
        fact: &str,
        source: &str,
        replaces: &str,
        relation: Option<&Relation>,
    ) -> Result<String> {
        // 정리(~~ 제거 등) 뒤에 가려야 쪼개 적은 토큰도 걸림. 이후 페이지·index·log 는 가린 값만 씀
        let fact = redact_secrets(&wiki_clean(fact));
        let source = redact_secrets(&wiki_clean(source));
        if fact.is_empty() {
            return Err(WikiError::InvalidInput("사실 내용이 비었습니다".to_string()));
        }
        if source.is_empty() {
            return Err(WikiError::InvalidInput(
                "출처가 없습니다. 어디서 확인했는지(파일·커밋·대화·URL)를 적으세요".to_string(),
            ));
        }

        reject_secret_name(page, "페이지 이름")?;
        if let Some(r) = relation {
            reject_secret_name(&r.target, "관계 대상(target)")?;
        }
        let rel = ontology::validate_relation(relation)?;
        if let Some((_, target)) = &rel {
            reject_secret_name(target, "관계 대상(target)")?;
        }
        let rel_suffix = match &rel {
            Some((pred, target)) => format!(" | 관계: {} -> [[{}]]", pred, target),
            None => String::new(),
        };

        let (name, path) = match self.resolve(page) {
            Some(found) => found,
            None => self.wiki_path(page)?,
        };

        let today = Local::now().format("%Y-%m-%d").to_string();

        let lock_fh = self.lock()?;

        let mut lines: Vec<String> = match fs::read_to_string(&path) {
            Ok(content) => content.lines().map(|l| l.to_string()).collect(),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                vec![format!("# {}", name), String::new()]
            }
            Err(e) => return Err(WikiError::Io(e)),
        };

        let max_id = lines
            .iter()
            .filter_map(|l| parse_fact_line(l).map(|f| f.id_num))
            .max()
            .unwrap_or(0);
        let mut new_id = format!("f{}", max_id + 1);

        let replaces_trimmed = replaces.trim();
        // 같은 현재 사실(내용·관계가 같음)은 다시 쓰지 않음. 끝난 사실은 보지 않음
        let (want_pred, want_target) = rel
            .as_ref()
            .map(|(p, t)| (p.as_str(), t.as_str()))
            .unwrap_or(("", ""));
        let same: Vec<u64> = lines
            .iter()
            .filter_map(|l| parse_fact_line(l))
            .filter(|f| {
                f.end.is_empty()
                    && f.text == fact
                    && f.rel_pred == want_pred
                    && f.rel_target == want_target
            })
            .map(|f| f.id_num)
            .collect();
        if let Some(first) = same.first() {
            let replaced_num = replaces_trimmed
                .trim_start_matches(['f', 'F'])
                .parse::<u64>()
                .ok();
            if replaces_trimmed.is_empty() || replaced_num.map_or(false, |n| same.contains(&n)) {
                return Ok(format!(
                    "{} 에 같은 사실(f{})이 이미 있어 다시 쓰지 않음",
                    name, first
                ));
            }
            // 바뀐 내용이 이미 있으면 옛 사실만 끝내고 그 사실을 가리킴
            new_id = format!("f{}", first);
        }
        if !replaces_trimmed.is_empty() {
            let want = replaces_trimmed.trim_start_matches(['f', 'F']);
            let mut found = false;
            for line in &mut lines {
                if let Some(parsed) = parse_fact_line(line) {
                    if parsed.id_num.to_string() == want {
                        if !parsed.end.is_empty() {
                            return Err(WikiError::InvalidInput(format!(
                                "f{} 는 이미 {} 에 끝난 사실입니다",
                                want, parsed.end
                            )));
                        }
                        let old_rel = if !parsed.rel_pred.is_empty() && !parsed.rel_target.is_empty()
                        {
                            format!(" | 관계: {} -> [[{}]]", parsed.rel_pred, parsed.rel_target)
                        } else {
                            String::new()
                        };
                        *line = format!(
                            "- [f{}] ~~{}~~ | 출처: {} | {}~{}{}{}",
                            want,
                            parsed.text,
                            parsed.src,
                            parsed.start,
                            today,
                            old_rel,
                            format!(" | 대체: {}", new_id)
                        );
                        found = true;
                        break;
                    }
                }
            }
            if !found {
                return Err(WikiError::InvalidInput(format!(
                    "{} 에 f{} 사실이 없습니다",
                    name, want
                )));
            }
        }

        if same.is_empty() {
            lines.push(format!(
                "- [{}] {} | 출처: {} | {}~{}",
                new_id, fact, source, today, rel_suffix
            ));
        }

        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)?;
        }
        let mut out = lines.join("\n");
        out.push('\n');
        Self::atomic_write(&path, out.as_bytes())?;

        // Auto-sync Karpathy wiki index.md / log.md if they already exist
        self.sync_karpathy_meta(&name, &today, "record", &fact);

        drop(lock_fh);

        let mut msg = format!("{} 에 {} 기록", name, new_id);
        if !replaces_trimmed.is_empty() {
            msg.push_str(&format!(", {} 종료", replaces_trimmed));
        }
        Ok(msg)
    }

    fn atomic_write(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
        let seq = TMP_COUNTER.fetch_add(1, Ordering::Relaxed);
        let tmp_path = PathBuf::from(format!(
            "{}.{}.{}.tmp",
            path.display(),
            std::process::id(),
            seq
        ));
        let write_res = (|| -> std::io::Result<()> {
            let mut f = fs::File::create(&tmp_path)?;
            f.write_all(bytes)?;
            f.sync_all()?;
            fs::rename(&tmp_path, path)?;
            Ok(())
        })();
        if write_res.is_err() && tmp_path.exists() {
            let _ = fs::remove_file(&tmp_path);
        }
        write_res
    }

    fn sync_karpathy_meta(&self, name: &str, today: &str, action: &str, detail: &str) {
        let name_low = name.to_lowercase();
        if name_low == "index" || name_low == "log" {
            return;
        }
        let index_path = self.wiki_dir.join("index.md");
        if index_path.is_file() {
            if let Ok(idx_text) = fs::read_to_string(&index_path) {
                let base_name = basename_slash(name).to_lowercase();
                let idx_links: HashSet<String> = wiki_links(&idx_text)
                    .into_iter()
                    .map(|l| l.to_lowercase())
                    .collect();
                if !idx_links.contains(&name_low) && !idx_links.contains(&base_name) {
                    let entry = format!("- [[{}]] — {}", name, truncate_chars(detail, 80));
                    let updated = index_insert(&idx_text, name, &entry);
                    let _ = Self::atomic_write(&index_path, updated.as_bytes());
                }
            }
        }

        let log_path = self.wiki_dir.join("log.md");
        if log_path.is_file() {
            if let Ok(log_text) = fs::read_to_string(&log_path) {
                if let Ok(mut fh) = OpenOptions::new().append(true).open(&log_path) {
                    if !log_text.is_empty() && !log_text.ends_with('\n') {
                        let _ = fh.write_all(b"\n");
                    }
                    let summary = truncate_chars(detail, 100);
                    let _ = writeln!(fh, "- [{}] {} | `{}.md`: {}", today, action, name, summary);
                }
            }
        }
    }

    /// Write (overwrite or append) full markdown content to a wiki page safely with file lock + atomic rename.
    pub fn write_page(
        &self,
        page: &str,
        content: &str,
        append: bool,
        summary: &str,
    ) -> Result<String> {
        reject_secret_name(page, "페이지 이름")?;
        let content = redact_secrets(content);
        let content = content.as_str();
        let summary = redact_secrets(summary);
        let summary = summary.as_str();
        let trimmed_content = content.trim();
        if trimmed_content.is_empty() {
            return Err(WikiError::InvalidInput("작성할 내용이 비었습니다".to_string()));
        }

        let (name, path) = match self.resolve(page) {
            Some(found) => found,
            None => self.wiki_path(page)?,
        };

        let today = Local::now().format("%Y-%m-%d").to_string();

        let lock_fh = self.lock()?;

        let final_body = if append {
            match fs::read_to_string(&path) {
                Ok(existing) => {
                    let mut out = existing.trim_end_matches('\n').to_string();
                    if !out.is_empty() {
                        out.push('\n');
                    }
                    out.push_str(content.trim_end_matches('\n'));
                    out.push('\n');
                    out
                }
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                    let mut out = format!("# {}\n\n", name);
                    out.push_str(content.trim_end_matches('\n'));
                    out.push('\n');
                    out
                }
                Err(e) => return Err(WikiError::Io(e)),
            }
        } else {
            // 읽을 수 없는 원본을 덮어써 잃지 않게 함
            if path.is_file() && read_page(&path)?.1 {
                return Err(WikiError::InvalidInput(format!(
                    "{}.md 는 UTF-8 이 아닙니다. 원본을 지키려고 덮어쓰지 않습니다",
                    name
                )));
            }
            let mut out = content.trim_end_matches('\n').to_string();
            out.push('\n');
            out
        };

        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)?;
        }
        Self::atomic_write(&path, final_body.as_bytes())?;

        let meta_detail = if !summary.trim().is_empty() {
            wiki_clean(summary)
        } else {
            let first = trimmed_content
                .lines()
                .find(|l| !l.trim().is_empty())
                .unwrap_or(&name);
            wiki_clean(first.trim_start_matches('#').trim())
        };
        let action = if append { "append" } else { "write" };
        self.sync_karpathy_meta(&name, &today, action, &meta_detail);

        drop(lock_fh);

        Ok(format!(
            "{} 페이지 {} 완료 ({}자)",
            name,
            if append { "추가" } else { "저장" },
            final_body.chars().count()
        ))
    }

    pub fn backlinks(&self, name: &str) -> Vec<String> {
        let want = name.trim().to_lowercase();
        let want_base = basename_slash(&want).to_string();
        let mut out = Vec::new();
        for (other, path) in self.entries() {
            if other.to_lowercase() == want {
                continue;
            }
            if let Ok((text, _)) = read_page(&path) {
                if wiki_links(&text).iter().any(|n| {
                    let nl = n.to_lowercase();
                    let nb = basename_slash(&nl);
                    nl == want || nl == want_base || nb == want || nb == want_base
                }) {
                    out.push(other);
                }
            }
        }
        out
    }

    fn page_relations(&self, name: &str, text: &str) -> Vec<String> {
        let mut out_rels = Vec::new();
        for line in text.lines() {
            if let Some(m) = parse_fact_line(line) {
                if !m.rel_pred.is_empty() && !m.rel_target.is_empty() && m.end.is_empty() {
                    out_rels.push(format!("{} -> {}", m.rel_pred, m.rel_target));
                }
            }
        }
        let want = name.trim().to_lowercase();
        let want_base = basename_slash(&want).to_string();
        let mut in_rels = Vec::new();
        for (other, path) in self.entries() {
            if other.to_lowercase() == want {
                continue;
            }
            if let Ok((other_text, _)) = read_page(&path) {
                for line in other_text.lines() {
                    if let Some(m) = parse_fact_line(line) {
                        if !m.rel_pred.is_empty() && !m.rel_target.is_empty() && m.end.is_empty() {
                            let tgt = m.rel_target.trim().to_lowercase();
                            let tgt_base = basename_slash(&tgt);
                            if tgt == want
                                || tgt == want_base
                                || tgt_base == want
                                || tgt_base == want_base
                            {
                                in_rels.push(format!("{} --{}--> {}", other, m.rel_pred, name));
                            }
                        }
                    }
                }
            }
        }
        out_rels.extend(in_rels);
        out_rels
    }

    pub fn read(&self, page: &str) -> String {
        if !page.is_empty() {
            if let Some((name, path)) = self.resolve(page) {
                if let Ok((text, bad)) = read_page(&path) {
                    let back = self.backlinks(&name);
                    let rels = self.page_relations(&name, &text);
                    let mut out = if bad {
                        format!(
                            "[경고] {}.md 는 UTF-8 이 아닙니다. 일부 글자가 깨져 보입니다.\n{}",
                            name, text
                        )
                    } else {
                        text
                    };
                    if !rels.is_empty() {
                        out.push_str(&format!("\n관계: {}\n", rels.join(", ")));
                    }
                    if !back.is_empty() {
                        out.push_str(&format!("\n역링크: {}\n", back.join(", ")));
                    }
                    return out;
                }
            }
        }
        let names = self.names();
        let head = if !page.is_empty() {
            format!("'{}' 페이지가 없습니다. ", page)
        } else {
            String::new()
        };
        if names.is_empty() {
            format!("{}위키가 비어 있습니다", head)
        } else {
            format!("{}페이지: {}", head, names.join(", "))
        }
    }

    pub fn exact_hits(&self, query: &str, limit: usize) -> Vec<SearchHit> {
        let lower_q = query.to_lowercase();
        let words: Vec<&str> = lower_q.split_whitespace().collect();
        if words.is_empty() {
            return Vec::new();
        }
        let mut hits: Vec<(bool, i64, u8, String, String)> = Vec::new();
        for (name, path) in self.entries() {
            let content = match read_page(&path) {
                Ok((c, _)) => c,
                Err(_) => continue,
            };
            let mut matched = false;
            let mut first_line = String::new();
            let title_line = format!("# {}", basename_slash(&name));
            let full_title_line = format!("# {}", name);
            let name_low = name.to_lowercase();

            for raw in content.lines() {
                let s = raw.trim();
                if !s.is_empty() && first_line.is_empty() {
                    first_line = s.to_string();
                }
                if let Some(m) = parse_fact_line(raw) {
                    let hay = format!("{} {}", name_low, raw.to_lowercase());
                    let score = words.iter().filter(|w| hay.contains(*w)).count() as i64;
                    if score > 0 {
                        matched = true;
                        let disp = s.strip_prefix("- ").unwrap_or(s).to_string();
                        hits.push((!m.end.is_empty(), -score, 0, name.clone(), disp));
                    }
                } else if !s.is_empty()
                    && s != title_line
                    && s != full_title_line
                    && s != "---"
                    && s != "***"
                {
                    let sl = s.to_lowercase();
                    if words.iter().any(|w| sl.contains(*w)) {
                        matched = true;
                        let hay = format!("{} {}", name_low, sl);
                        let score = words.iter().filter(|w| hay.contains(*w)).count() as i64;
                        let disp = if let Some(rest) = s.strip_prefix("- ") {
                            rest.trim().to_string()
                        } else if let Some(rest) = s.strip_prefix("* ") {
                            rest.trim().to_string()
                        } else {
                            s.to_string()
                        };
                        hits.push((false, -score, 1, name.clone(), disp));
                    }
                }
            }
            if !matched && words.iter().any(|w| name_low.contains(*w)) {
                let score = words.iter().filter(|w| name_low.contains(*w)).count() as i64;
                let disp = if first_line.is_empty() {
                    name.clone()
                } else {
                    first_line
                };
                hits.push((false, -score, 2, name.clone(), disp));
            }
        }
        hits.sort();
        hits.into_iter()
            .take(limit)
            .map(|(ended, neg_score, _, page, line)| SearchHit {
                ended,
                neg_score,
                page,
                line,
            })
            .collect()
    }
}

pub fn parse_file_facts(path: &Path) -> Option<Vec<ParsedFact>> {
    let (content, _) = read_page(path).ok()?;
    let out = content.lines().filter_map(parse_fact_line).collect();
    Some(out)
}
