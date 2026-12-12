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

/// 저장·읽기 문제를 화면에 알리려고 쌓아 두는 글 (UI 가 매 프레임 가져가 대화에 적음)
static NOTICES: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());
/// 손상 파일을 옮기지 못해 덮어쓰면 안 되는 파일 (이 실행 동안 저장을 막음)
static WRITE_BLOCKED: std::sync::Mutex<Vec<PathBuf>> = std::sync::Mutex::new(Vec::new());

fn push_notice(text: String) {
    if let Ok(mut v) = NOTICES.lock() {
        if v.last() != Some(&text) {
            v.push(text);
        }
    }
}

/// 쌓인 저장·읽기 알림을 가져간다
pub fn take_notices() -> Vec<String> {
    NOTICES.lock().map(|mut v| std::mem::take(&mut *v)).unwrap_or_default()
}

/// 같은 폴더의 임시 파일에 쓰고 fsync 한 뒤 이름을 바꾼다. 중간에 죽거나 실패해도 원본은 그대로 남는다.
pub fn write_json_atomic<T: serde::Serialize>(path: &Path, value: &T) -> std::io::Result<()> {
    let json = serde_json::to_string_pretty(value)
        .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e.to_string()))?;
    let name = path.file_name().and_then(|n| n.to_str()).unwrap_or("data.json").to_string();
    let tmp = path.with_file_name(format!("{}.tmp", name));
    let written = (|| {
        let mut f = fs::File::create(&tmp)?;
        std::io::Write::write_all(&mut f, json.as_bytes())?;
        f.sync_all()?;
        fs::rename(&tmp, path)
    })();
    if written.is_err() {
        // 방금 만든 임시 파일만 치운다 (원본은 건드리지 않음)
        let _ = fs::remove_file(&tmp);
    }
    written
}

/// 파일을 읽는다. 없으면 기본값. 있는데 읽지 못하면 `<이름>.corrupt-<시각>` 으로 옮겨 보존하고 기본값을 돌려준다.
/// 돌려주는 두 번째 값은 사용자에게 알릴 말(없으면 None).
pub fn read_json_checked<T: serde::de::DeserializeOwned + Default>(path: &Path) -> (T, Option<String>) {
    let reason = match fs::read_to_string(path) {
        Ok(text) => match serde_json::from_str::<T>(&text) {
            Ok(v) => return (v, None),
            Err(e) => e.to_string(),
        },
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return (T::default(), None),
        Err(e) => e.to_string(),
    };
    let stamp = chrono::Local::now().format("%Y%m%d-%H%M%S").to_string();
    let name = path.file_name().and_then(|n| n.to_str()).unwrap_or("data.json").to_string();
    let mut dest = path.with_file_name(format!("{}.corrupt-{}", name, stamp));
    let mut n = 1;
    while dest.exists() {
        dest = path.with_file_name(format!("{}.corrupt-{}-{}", name, stamp, n));
        n += 1;
    }
    let note = match fs::rename(path, &dest) {
        Ok(()) => format!(
            "저장 파일 `{}` 을(를) 읽지 못해 `{}` 로 옮겨 보존했습니다 (원인: {}). 빈 상태로 시작합니다.",
            path.display(),
            dest.display(),
            reason
        ),
        Err(e) => {
            if let Ok(mut b) = WRITE_BLOCKED.lock() {
                b.push(path.to_path_buf());
            }
            format!(
                "저장 파일 `{}` 을(를) 읽지 못했고 옮기지도 못해 덮어쓰지 않도록 저장을 막았습니다 (원인: {}, 옮기기: {}).",
                path.display(),
                reason,
                e
            )
        }
    };
    (T::default(), Some(note))
}

/// 원자적으로 저장한다. 실패하면 알릴 말을 돌려준다.
pub fn save_json_checked<T: serde::Serialize>(path: &Path, value: &T) -> Result<(), String> {
    let blocked = WRITE_BLOCKED.lock().map(|b| b.iter().any(|p| p == path)).unwrap_or(false);
    if blocked {
        return Err(format!("`{}` 은(는) 손상된 파일을 보존하지 못해 저장하지 않았습니다.", path.display()));
    }
    write_json_atomic(path, value).map_err(|e| format!("`{}` 저장에 실패했습니다: {}", path.display(), e))
}

pub fn load_settings() -> AppSettings {
    let (v, note) = read_json_checked(&config_dir().join("settings.json"));
    if let Some(n) = note {
        push_notice(n);
    }
    v
}

pub fn save_settings(settings: &AppSettings) {
    if let Err(n) = save_json_checked(&config_dir().join("settings.json"), settings) {
        push_notice(n);
    }
}

pub fn load_sessions() -> Vec<AgentSession> {
    let (v, note) = read_json_checked(&config_dir().join("sessions.json"));
    if let Some(n) = note {
        push_notice(n);
    }
    v
}

pub fn save_sessions(sessions: &[AgentSession]) {
    if let Err(n) = save_json_checked(&config_dir().join("sessions.json"), &sessions) {
        push_notice(n);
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

#[cfg(test)]
mod atomic_store_tests {
    use super::*;

    fn temp_dir(tag: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("mbta-store-{}-{}", tag, uuid::Uuid::new_v4().simple()));
        fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn save_then_load_round_trips_without_leftover_temp() {
        let d = temp_dir("rt");
        let p = d.join("sessions.json");
        let data = vec!["알파".to_string(), "베타".to_string()];
        save_json_checked(&p, &data).expect("저장");
        let (back, note): (Vec<String>, _) = read_json_checked(&p);
        assert_eq!(back, data);
        assert!(note.is_none());
        assert!(!d.join("sessions.json.tmp").exists());
    }

    #[test]
    fn missing_file_loads_default_silently() {
        let d = temp_dir("missing");
        let (v, note): (Vec<String>, _) = read_json_checked(&d.join("sessions.json"));
        assert!(v.is_empty());
        assert!(note.is_none());
    }

    #[test]
    fn corrupt_file_is_kept_aside_not_deleted() {
        let d = temp_dir("corrupt");
        let p = d.join("sessions.json");
        fs::write(&p, "[\"잘린").unwrap();
        let (v, note): (Vec<String>, _) = read_json_checked(&p);
        assert!(v.is_empty(), "빈 값으로 시작");
        let note = note.expect("사용자에게 알려야 함");
        assert!(note.contains("보존"), "{}", note);
        assert!(!p.exists(), "원본 자리는 비어야 함");
        let kept: Vec<PathBuf> = fs::read_dir(&d)
            .unwrap()
            .flatten()
            .map(|e| e.path())
            .filter(|x| x.file_name().unwrap().to_string_lossy().starts_with("sessions.json.corrupt-"))
            .collect();
        assert_eq!(kept.len(), 1);
        assert_eq!(fs::read_to_string(&kept[0]).unwrap(), "[\"잘린");
    }

    #[test]
    fn failed_save_keeps_original_intact() {
        let d = temp_dir("fail");
        let p = d.join("sessions.json");
        fs::write(&p, "[\"원본\"]").unwrap();
        // 임시 파일 자리를 폴더로 막아 쓰기를 실패시킨다
        fs::create_dir(d.join("sessions.json.tmp")).unwrap();
        let r = save_json_checked(&p, &vec!["새것".to_string()]);
        assert!(r.is_err());
        assert_eq!(fs::read_to_string(&p).unwrap(), "[\"원본\"]");
    }

    #[test]
    fn save_into_missing_folder_reports_error() {
        let d = temp_dir("nofolder").join("없는폴더");
        let r = save_json_checked(&d.join("settings.json"), &vec![1]);
        assert!(r.is_err());
    }
}
