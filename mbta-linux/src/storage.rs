use crate::model::{AgentSession, AppSettings, ChatMessage, MessageRole};
use serde_json::Value;
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone)]
pub struct ExistingClaudeSession {
    pub session_id: String,
    pub title: String,
    pub cwd: String,
    pub jsonl_path: PathBuf,
    pub modified_ts: i64,
}

pub fn config_dir() -> PathBuf {
    let base = dirs::config_dir().unwrap_or_else(|| PathBuf::from("."));
    let dir = base.join("mbta-linux");
    let _ = fs::create_dir_all(&dir);
    dir
}

/// 압축 전 원문을 두는 폴더 (안드로이드와 같은 `~/mbta-uploads`)
pub fn backup_dir() -> PathBuf {
    dirs::home_dir().unwrap_or_else(|| PathBuf::from(".")).join("mbta-uploads")
}

/// 대화 원문을 새 파일로 저장한다. 같은 이름이 있으면 덮어쓰지 않고 번호를 붙인다.
pub fn backup_transcript(
    dir: &std::path::Path,
    title: &str,
    messages: &[crate::model::ChatMessage],
) -> std::io::Result<PathBuf> {
    use std::io::Write;
    fs::create_dir_all(dir)?;
    let mut body = String::new();
    for m in messages.iter().filter(|m| !m.content.trim().is_empty()) {
        let speaker = match m.role {
            crate::model::MessageRole::User => "사용자",
            crate::model::MessageRole::Assistant => "Claude",
            crate::model::MessageRole::System => "시스템",
        };
        body.push_str(&format!("### {}\n{}\n\n", speaker, m.content.trim_end()));
    }
    if body.is_empty() {
        return Err(std::io::Error::new(std::io::ErrorKind::InvalidInput, "저장할 대화가 없습니다"));
    }
    let name: String = title
        .chars()
        .take(24)
        .map(|c| if c.is_alphanumeric() { c } else { '_' })
        .collect();
    let stamp = chrono::Utc::now().timestamp();
    for n in 0..100 {
        let suffix = if n == 0 { String::new() } else { format!("_{}", n) };
        let path = dir.join(format!("{}_compact_{}{}.txt", stamp, name, suffix));
        match fs::OpenOptions::new().write(true).create_new(true).open(&path) {
            Ok(mut file) => {
                file.write_all(body.as_bytes())?;
                file.sync_all()?;
                return Ok(path);
            }
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {}
            Err(e) => return Err(e),
        }
    }
    Err(std::io::Error::new(std::io::ErrorKind::AlreadyExists, "파일 이름을 만들지 못했습니다"))
}

pub fn load_settings() -> AppSettings {
    let path = config_dir().join("settings.json");
    fs::read_to_string(&path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

pub fn save_settings(settings: &AppSettings) {
    let path = config_dir().join("settings.json");
    if let Ok(json) = serde_json::to_string_pretty(settings) {
        let _ = fs::write(path, json);
    }
}

pub fn load_sessions() -> Vec<AgentSession> {
    let path = config_dir().join("sessions.json");
    fs::read_to_string(&path)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

pub fn save_sessions(sessions: &[AgentSession]) {
    let path = config_dir().join("sessions.json");
    if let Ok(json) = serde_json::to_string_pretty(sessions) {
        let _ = fs::write(path, json);
    }
}

/// ~/.claude/projects/**/*.jsonl 에서 기존 Claude Code CLI 세션 목록을 스캔한다.
pub fn scan_claude_sessions(limit: usize) -> Vec<ExistingClaudeSession> {
    let Some(home) = dirs::home_dir() else {
        return Vec::new();
    };
    let projects_dir = home.join(".claude").join("projects");
    if !projects_dir.is_dir() {
        return Vec::new();
    }

    let mut found = Vec::new();
    let Ok(project_entries) = fs::read_dir(&projects_dir) else {
        return Vec::new();
    };

    for proj in project_entries.flatten() {
        let proj_path = proj.path();
        if !proj_path.is_dir() {
            continue;
        }
        let Ok(files) = fs::read_dir(&proj_path) else {
            continue;
        };
        for file in files.flatten() {
            let p = file.path();
            if p.extension().and_then(|e| e.to_str()) != Some("jsonl") {
                continue;
            }
            let Some(stem) = p.file_stem().and_then(|s| s.to_str()) else {
                continue;
            };
            if stem.starts_with("agent-") {
                continue;
            }
            let modified_ts = fs::metadata(&p)
                .and_then(|m| m.modified())
                .ok()
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map(|d| d.as_secs() as i64)
                .unwrap_or(0);

            let (title, cwd) = extract_claude_session_meta(&p);
            found.push(ExistingClaudeSession {
                session_id: stem.to_string(),
                title: if title.is_empty() {
                    format!("세션 {}", &stem.chars().take(8).collect::<String>())
                } else {
                    title
                },
                cwd,
                jsonl_path: p,
                modified_ts,
            });
        }
    }

    found.sort_by(|a, b| b.modified_ts.cmp(&a.modified_ts));
    found.truncate(limit);
    found
}

fn extract_claude_session_meta(path: &Path) -> (String, String) {
    let Ok(content) = fs::read_to_string(path) else {
        return (String::new(), String::new());
    };
    let mut title = String::new();
    let mut cwd = String::new();
    for line in content.lines().take(60) {
        let Ok(v) = serde_json::from_str::<Value>(line) else {
            continue;
        };
        if cwd.is_empty() {
            if let Some(c) = v.get("cwd").and_then(|x| x.as_str()) {
                cwd = c.to_string();
            }
        }
        if title.is_empty() && v.get("type").and_then(|x| x.as_str()) == Some("user") {
            let text = extract_message_text(&v);
            let clean = text.lines().next().unwrap_or("").trim();
            if !clean.is_empty() && !clean.starts_with('<') {
                title = clean.chars().take(48).collect();
            }
        }
        if !title.is_empty() && !cwd.is_empty() {
            break;
        }
    }
    (title, cwd)
}

/// 기존 Claude Code jsonl 파일에서 최근 대화 메시지를 읽어온다.
pub fn load_claude_jsonl_messages(path: &Path, limit: usize) -> Vec<ChatMessage> {
    let Ok(content) = fs::read_to_string(path) else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for line in content.lines() {
        let Ok(v) = serde_json::from_str::<Value>(line) else {
            continue;
        };
        let kind = v.get("type").and_then(|x| x.as_str()).unwrap_or("");
        let role = match kind {
            "user" => MessageRole::User,
            "assistant" => MessageRole::Assistant,
            _ => continue,
        };
        let text = extract_message_text(&v);
        if text.trim().is_empty() {
            continue;
        }
        out.push(ChatMessage::new(role, text.trim().to_string()));
    }
    if out.len() > limit {
        out.split_off(out.len() - limit)
    } else {
        out
    }
}

fn extract_message_text(v: &Value) -> String {
    let Some(msg) = v.get("message") else {
        return String::new();
    };
    if let Some(s) = msg.get("content").and_then(|c| c.as_str()) {
        return s.to_string();
    }
    if let Some(arr) = msg.get("content").and_then(|c| c.as_array()) {
        let mut parts = Vec::new();
        for item in arr {
            if item.get("type").and_then(|t| t.as_str()) == Some("text") {
                if let Some(t) = item.get("text").and_then(|x| x.as_str()) {
                    parts.push(t.to_string());
                }
            }
        }
        return parts.join("\n");
    }
    String::new()
}

#[cfg(test)]
mod backup_tests {
    use super::*;
    use crate::model::{ChatMessage, MessageRole};

    #[test]
    fn backup_keeps_full_text_and_never_overwrites() {
        let dir = std::env::temp_dir().join(format!("mbta-backup-test-{}", uuid::Uuid::new_v4()));
        let msgs = vec![
            ChatMessage::new(MessageRole::User, "질문 원문"),
            ChatMessage::new(MessageRole::Assistant, "답 <<ASK>>{}<</ASK>>"),
            ChatMessage::new(MessageRole::System, "[컨텍스트 압축 완료] 이전 요약"),
        ];
        let first = backup_transcript(&dir, "세션 1/2", &msgs).expect("first");
        let second = backup_transcript(&dir, "세션 1/2", &msgs).expect("second");
        assert_ne!(first, second);
        let text = std::fs::read_to_string(&first).expect("read");
        for part in ["질문 원문", "<<ASK>>{}<</ASK>>", "이전 요약"] {
            assert!(text.contains(part), "{}", part);
        }
        assert!(backup_transcript(&dir, "빈", &[]).is_err());
    }
}
