use crate::claude::expand_tilde;
use regex::Regex;
use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone)]
pub struct WikiNote {
    pub id: String,       // 파일명 stem (링크 매칭 키)
    pub rel_path: String, // 위키 루트 기준 상대 경로
    pub title: String,
    pub content: String,
    pub links: Vec<String>,
    pub backlinks: Vec<String>,
}

#[derive(Debug, Clone, Default)]
pub struct WikiStore {
    pub root_dir: String,
    pub notes: Vec<WikiNote>,
    pub error: String,
}

impl WikiStore {
    pub fn load(raw_dir: &str) -> Self {
        let expanded = expand_tilde(raw_dir);
        let root = PathBuf::from(&expanded);
        if expanded.is_empty() || !root.is_dir() {
            return Self {
                root_dir: expanded,
                notes: Vec::new(),
                error: "위키 폴더가 존재하지 않습니다. 설정에서 폴더를 지정하세요.".to_string(),
            };
        }

        let mut md_files = Vec::new();
        collect_md_files(&root, &root, &mut md_files, 0);
        md_files.sort();

        let link_re = Regex::new(r"\[\[([^\]|]+)(?:\|[^\]]+)?\]\]").unwrap();
        let mut notes = Vec::new();
        for (rel, full) in md_files {
            let Ok(content) = fs::read_to_string(&full) else {
                continue;
            };
            let id = full
                .file_stem()
                .and_then(|s| s.to_str())
                .unwrap_or(&rel)
                .to_string();
            let title = content
                .lines()
                .find_map(|l| l.trim().strip_prefix("# ").map(|s| s.trim().to_string()))
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| id.clone());

            let mut links = Vec::new();
            let mut seen = HashSet::new();
            for cap in link_re.captures_iter(&content) {
                if let Some(m) = cap.get(1) {
                    let target = m.as_str().trim().to_string();
                    if !target.is_empty() && seen.insert(target.clone()) {
                        links.push(target);
                    }
                }
            }
            notes.push(WikiNote {
                id,
                rel_path: rel,
                title,
                content,
                links,
                backlinks: Vec::new(),
            });
        }

        // 백링크 계산
        let mut back_map: HashMap<String, Vec<String>> = HashMap::new();
        for n in &notes {
            for target in &n.links {
                back_map
                    .entry(target.to_lowercase())
                    .or_default()
                    .push(n.id.clone());
            }
        }
        for n in &mut notes {
            if let Some(bl) = back_map.get(&n.id.to_lowercase()) {
                n.backlinks = bl.clone();
            }
        }

        Self {
            root_dir: expanded,
            notes,
            error: String::new(),
        }
    }

    pub fn search(&self, query: &str) -> Vec<&WikiNote> {
        let q = query.trim().to_lowercase();
        if q.is_empty() {
            return self.notes.iter().collect();
        }
        self.notes
            .iter()
            .filter(|n| {
                n.title.to_lowercase().contains(&q)
                    || n.id.to_lowercase().contains(&q)
                    || n.rel_path.to_lowercase().contains(&q)
                    || n.content.to_lowercase().contains(&q)
            })
            .collect()
    }

    pub fn find_by_key(&self, key: &str) -> Option<&WikiNote> {
        let k = key.trim().to_lowercase();
        self.notes
            .iter()
            .find(|n| n.id.to_lowercase() == k || n.title.to_lowercase() == k)
    }

    /// AI 자동 조회 결과 컨텍스트 문자열 생성
    pub fn build_lookup_result(&self, query: &str) -> String {
        let hits = self.search(query);
        if hits.is_empty() {
            return format!("[LLM Wiki 조회 결과: '{}' — 일치하는 문서 없음]", query);
        }
        let mut out = format!("[LLM Wiki 조회 결과: '{}' ({}건)]\n\n", query, hits.len().min(3));
        for note in hits.into_iter().take(3) {
            let clipped: String = note.content.chars().take(1800).collect();
            out.push_str(&format!("### {} ({})\n{}\n\n", note.title, note.rel_path, clipped));
        }
        out
    }
}

fn collect_md_files(root: &Path, dir: &Path, out: &mut Vec<(String, PathBuf)>, depth: usize) {
    if depth > 4 {
        return;
    }
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for e in entries.flatten() {
        let p = e.path();
        let name = p.file_name().and_then(|n| n.to_str()).unwrap_or("");
        if name.starts_with('.') {
            continue;
        }
        if p.is_dir() {
            collect_md_files(root, &p, out, depth + 1);
        } else if p.extension().and_then(|x| x.to_str()) == Some("md") {
            let rel = p
                .strip_prefix(root)
                .map(|r| r.to_string_lossy().to_string())
                .unwrap_or_else(|_| name.to_string());
            out.push((rel, p));
        }
    }
}

/// AI 응답이 `[[WIKI: 검색어]]` 조회 요청을 포함하는지 확인
pub fn extract_wiki_lookup_query(text: &str) -> Option<String> {
    let re = Regex::new(r"\[\[WIKI:\s*([^\]]+)\]\]").unwrap();
    re.captures(text)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().trim().to_string())
        .filter(|s| !s.is_empty())
}

pub fn build_wiki_system_prompt(wiki_dir: &str) -> String {
    format!(
        "[LLM Wiki 연동] 로컬 위키 경로는 `{}` 입니다. 과거 결정·수치·규칙이 필요하면 `index.md`를 읽거나 `[[WIKI: 검색어]]` 한 줄로 조회할 수 있습니다.",
        wiki_dir
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_wiki_lookup_marker() {
        assert_eq!(
            extract_wiki_lookup_query("[[WIKI: 키보드 둥글기]]"),
            Some("키보드 둥글기".to_string())
        );
        assert_eq!(extract_wiki_lookup_query("일반 답변입니다"), None);
    }
}
