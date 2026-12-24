//! Wiki health & consistency linter (Karpathy LLM Wiki + Ontology).
//!
//! Checks:
//! - `duplicate_fact_id` (error): duplicate `[fN]` IDs in the same page
//! - `broken_replace` (warning): `| 대체: fN` pointing to a non-existent fact ID
//! - `broken_link` (warning): `[[target]]` wiki link that does not resolve to an existing page
//! - `missing_edge` (warning): active ontology edge whose target page does not exist
//! - `unindexed_page` (warning): page not linked from `index.md` (when `index.md` exists)
//! - `orphan_page` (info): page with zero inbound wiki links and zero active ontology edges
//! - `empty_page` (info): page with no body content other than heading
//! - `bad_encoding` (warning): page file that is not valid UTF-8

use std::collections::{HashMap, HashSet};
use std::sync::OnceLock;

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::error::Result;
use crate::index::WikiIndex;
use crate::store::{self, WikiStore};

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum LintSeverity {
    Error,
    Warning,
    Info,
}

impl LintSeverity {
    pub fn as_str(&self) -> &'static str {
        match self {
            LintSeverity::Error => "ERROR",
            LintSeverity::Warning => "WARN",
            LintSeverity::Info => "INFO",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LintIssue {
    pub kind: String,
    pub severity: LintSeverity,
    pub page: String,
    pub message: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LintReport {
    pub pages_checked: usize,
    pub facts_checked: usize,
    pub active_facts: usize,
    pub ended_facts: usize,
    pub issues: Vec<LintIssue>,
}

impl LintReport {
    pub fn error_count(&self) -> usize {
        self.issues
            .iter()
            .filter(|i| i.severity == LintSeverity::Error)
            .count()
    }

    pub fn warning_count(&self) -> usize {
        self.issues
            .iter()
            .filter(|i| i.severity == LintSeverity::Warning)
            .count()
    }

    pub fn info_count(&self) -> usize {
        self.issues
            .iter()
            .filter(|i| i.severity == LintSeverity::Info)
            .count()
    }

    pub fn format_text(&self) -> String {
        let mut lines = Vec::new();
        lines.push(format!(
            "위키 점검 완료: {}페이지, 사실 {}건(활성 {}, 종료 {}) — 오류 {}, 경고 {}, 참고 {}",
            self.pages_checked,
            self.facts_checked,
            self.active_facts,
            self.ended_facts,
            self.error_count(),
            self.warning_count(),
            self.info_count()
        ));
        if self.issues.is_empty() {
            lines.push("이상이 발견되지 않았습니다.".to_string());
        } else {
            for issue in &self.issues {
                lines.push(format!(
                    "[{}] ({}) {} — {}",
                    issue.severity.as_str(),
                    issue.kind,
                    issue.page,
                    issue.message
                ));
            }
        }
        lines.join("\n")
    }
}

fn replace_ref_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\| 대체: f(\d+)\s*$").unwrap())
}

fn is_meta_page(name: &str) -> bool {
    matches!(
        name.trim().to_lowercase().as_str(),
        "index" | "log" | "schema"
    )
}

fn basename_slash(s: &str) -> &str {
    s.rsplit('/').next().unwrap_or(s)
}

/// Run full lint checks across all markdown pages and ontology edges.
pub fn lint_wiki(store: &WikiStore, idx: &WikiIndex) -> Result<LintReport> {
    let entries = store.entries();
    let mut issues: Vec<LintIssue> = Vec::new();
    let mut facts_checked = 0usize;
    let mut active_facts = 0usize;
    let mut ended_facts = 0usize;

    // Collect page contents once
    let mut contents: HashMap<String, String> = HashMap::with_capacity(entries.len());
    for (name, path) in &entries {
        if let Ok((text, bad)) = store::read_page(path) {
            if bad {
                issues.push(LintIssue {
                    kind: "bad_encoding".to_string(),
                    severity: LintSeverity::Warning,
                    page: name.clone(),
                    message: "UTF-8 이 아닌 파일입니다. 원본을 UTF-8 로 다시 저장하세요".to_string(),
                });
            }
            contents.insert(name.clone(), text);
        }
    }

    // Track inbound wiki links per canonical page name
    let mut inbound_links: HashMap<String, usize> = HashMap::new();
    let mut index_links: Option<HashSet<String>> = None;

    for (name, _) in &entries {
        let Some(text) = contents.get(name) else {
            continue;
        };

        // Parse facts, check duplicate IDs and broken replace references
        let mut seen_ids: HashSet<u64> = HashSet::new();
        let mut replace_targets: Vec<(String, u64)> = Vec::new();
        let mut has_body = false;

        for line in text.lines() {
            let trimmed = line.trim();
            if !trimmed.is_empty() && !trimmed.starts_with('#') && trimmed != "---" && trimmed != "***" {
                has_body = true;
            }
            if let Some(f) = store::parse_fact_line(line) {
                facts_checked += 1;
                if f.end.is_empty() {
                    active_facts += 1;
                } else {
                    ended_facts += 1;
                }
                if !seen_ids.insert(f.id_num) {
                    issues.push(LintIssue {
                        kind: "duplicate_fact_id".to_string(),
                        severity: LintSeverity::Error,
                        page: name.clone(),
                        message: format!("중복된 사실 ID: {}", f.fact_id),
                    });
                }
                if let Some(caps) = replace_ref_re().captures(line) {
                    if let Ok(rep_num) = caps[1].parse::<u64>() {
                        replace_targets.push((f.fact_id, rep_num));
                    }
                }
            }
        }

        for (src_fid, rep_num) in replace_targets {
            if !seen_ids.contains(&rep_num) {
                issues.push(LintIssue {
                    kind: "broken_replace".to_string(),
                    severity: LintSeverity::Warning,
                    page: name.clone(),
                    message: format!("{} 가 존재하지 않는 대체 사실 f{} 를 참조합니다", src_fid, rep_num),
                });
            }
        }

        if !has_body && !is_meta_page(name) {
            issues.push(LintIssue {
                kind: "empty_page".to_string(),
                severity: LintSeverity::Info,
                page: name.clone(),
                message: "제목 외 본문이나 사실이 비어 있습니다".to_string(),
            });
        }

        // Check [[wiki_links]]
        let links = store::wiki_links(text);
        if name.eq_ignore_ascii_case("index") {
            let set: HashSet<String> = links.iter().map(|l| l.to_lowercase()).collect();
            index_links = Some(set);
        }
        for link in links {
            match store.resolve(&link) {
                Some((canon, _)) => {
                    if !canon.eq_ignore_ascii_case(name) {
                        *inbound_links.entry(canon.to_lowercase()).or_insert(0) += 1;
                    }
                }
                None => {
                    issues.push(LintIssue {
                        kind: "broken_link".to_string(),
                        severity: LintSeverity::Warning,
                        page: name.clone(),
                        message: format!("깨진 위키링크: [[{}]] (대상 페이지 없음)", link),
                    });
                }
            }
        }
    }

    // Check ontology edges (missing targets & connected pages for orphan check)
    let edges = idx.edges(store, "")?;
    let mut connected_by_edge: HashSet<String> = HashSet::new();
    for e in &edges {
        if e.status == "missing" {
            issues.push(LintIssue {
                kind: "missing_edge".to_string(),
                severity: LintSeverity::Warning,
                page: e.src_page.clone(),
                message: format!(
                    "미해결 온톨로지 관계: [{}] --{}--> [[{}]] (대상 페이지 없음)",
                    e.src_fact, e.predicate, e.dst_page
                ),
            });
        }
        if e.status != "ended" {
            connected_by_edge.insert(e.src_page.to_lowercase());
            connected_by_edge.insert(e.dst_page.to_lowercase());
        }
    }

    // Check unindexed pages & orphan pages
    for (name, _) in &entries {
        if is_meta_page(name) {
            continue;
        }
        let low = name.to_lowercase();
        let base = basename_slash(&low).to_string();

        if let Some(ref idx_set) = index_links {
            if !idx_set.contains(&low) && !idx_set.contains(&base) {
                issues.push(LintIssue {
                    kind: "unindexed_page".to_string(),
                    severity: LintSeverity::Warning,
                    page: name.clone(),
                    message: "index.md 에 등록(링크)되지 않은 페이지입니다".to_string(),
                });
            }
        }

        let has_inbound_link = inbound_links.get(&low).copied().unwrap_or(0) > 0;
        let has_edge = connected_by_edge.contains(&low);
        if !has_inbound_link && !has_edge {
            issues.push(LintIssue {
                kind: "orphan_page".to_string(),
                severity: LintSeverity::Info,
                page: name.clone(),
                message: "역링크와 온톨로지 연결이 모두 없는 고아 페이지입니다".to_string(),
            });
        }
    }

    issues.sort_by(|a, b| {
        a.severity
            .cmp(&b.severity)
            .then_with(|| a.page.cmp(&b.page))
            .then_with(|| a.kind.cmp(&b.kind))
            .then_with(|| a.message.cmp(&b.message))
    });

    Ok(LintReport {
        pages_checked: entries.len(),
        facts_checked,
        active_facts,
        ended_facts,
        issues,
    })
}
