use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

pub const IMPORTED_ID_PREFIX: &str = "imp_";

fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum AppThemeMode {
    #[default]
    Dark,
    Light,
}

/// 앱 화면 모드: Desktop = 앱 펼침(가로 사이드바), Mobile = 앱 닫힘(상단 탭 바)
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum LayoutMode {
    #[default]
    Desktop,
    Mobile,
}

impl LayoutMode {
    pub fn toggle(self) -> Self {
        match self {
            LayoutMode::Desktop => LayoutMode::Mobile,
            LayoutMode::Mobile => LayoutMode::Desktop,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            LayoutMode::Desktop => "데스크톱 (펼침)",
            LayoutMode::Mobile => "모바일 (닫힘)",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum SplitMode {
    #[default]
    Single,
    SplitHorizontal, // 좌우 분할
    SplitVertical,   // 상하 분할
}

impl SplitMode {
    pub fn next(self) -> Self {
        match self {
            SplitMode::Single => SplitMode::SplitHorizontal,
            SplitMode::SplitHorizontal => SplitMode::SplitVertical,
            SplitMode::SplitVertical => SplitMode::Single,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            SplitMode::Single => "단일",
            SplitMode::SplitHorizontal => "좌우",
            SplitMode::SplitVertical => "상하",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum MessageRole {
    User,
    Assistant,
    System,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChatMessage {
    pub id: String,
    pub role: MessageRole,
    pub content: String,
    pub timestamp: i64,
    #[serde(default)]
    pub input_tokens: u64,
    #[serde(default)]
    pub output_tokens: u64,
    #[serde(default)]
    pub agent_name: String,
    #[serde(default)]
    pub is_error: bool,
    #[serde(default)]
    pub tool_logs: Vec<String>,
}

impl ChatMessage {
    pub fn new(role: MessageRole, content: impl Into<String>) -> Self {
        Self {
            id: uuid::Uuid::new_v4().to_string(),
            role,
            content: content.into(),
            timestamp: chrono::Utc::now().timestamp_millis(),
            input_tokens: 0,
            output_tokens: 0,
            agent_name: String::new(),
            is_error: false,
            tool_logs: Vec::new(),
        }
    }

    pub fn is_imported(&self) -> bool {
        self.id.starts_with(IMPORTED_ID_PREFIX)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SubagentRun {
    pub id: String,
    pub sub_id: String,
    pub label: String,
    pub prompt: String,
    #[serde(default)]
    pub model: String,
    pub status: String, // waiting, running, done, error, cancelled
    #[serde(default)]
    pub output: String,
    #[serde(default)]
    pub verdict: String,
    #[serde(default)]
    pub summary: String,
    pub started_at: i64,
    #[serde(default)]
    pub finished_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SubAgentConfig {
    pub id: String, // s1, s2, ...
    pub uid: String,
    #[serde(default)]
    pub model: String,
    #[serde(default)]
    pub effort: String,
    #[serde(default)]
    pub role: String,
    #[serde(default)]
    pub cli_session_id: String,
    #[serde(default)]
    pub history: Vec<ChatMessage>,
}

impl SubAgentConfig {
    pub fn new(id: impl Into<String>, role: impl Into<String>) -> Self {
        Self {
            id: id.into(),
            uid: uuid::Uuid::new_v4().to_string(),
            model: String::new(),
            effort: String::new(),
            role: role.into(),
            cli_session_id: String::new(),
            history: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AgentSession {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub selected_model: String,
    #[serde(default)]
    pub selected_effort: String,
    #[serde(default)]
    pub work_dir: String,
    #[serde(default)]
    pub worktree_path: String,
    #[serde(default)]
    pub cli_session_id: String,
    #[serde(default)]
    pub messages: Vec<ChatMessage>,
    pub created_at: i64,
    #[serde(default)]
    pub is_orchestration: bool,
    #[serde(default = "default_max_rounds")]
    pub max_delegation_rounds: usize,
    #[serde(default)]
    pub skip_permissions: bool,
    #[serde(default = "default_permission_mode")]
    pub permission_mode: String,
    #[serde(default)]
    pub subagent_runs: Vec<SubagentRun>,
    #[serde(default)]
    pub sub_agents: Vec<SubAgentConfig>,
    #[serde(default)]
    pub queued_prompts: Vec<String>,
    /// /compact 뒤 새 Claude 대화에 아직 전달하지 못한 요약·원문 경로. 전송에 성공하면 비운다.
    #[serde(default)]
    pub pending_context: String,
}

fn default_max_rounds() -> usize {
    3
}

fn default_permission_mode() -> String {
    "acceptEdits".to_string()
}

impl AgentSession {
    pub fn new(title: impl Into<String>, work_dir: impl Into<String>) -> Self {
        Self {
            id: uuid::Uuid::new_v4().to_string(),
            title: title.into(),
            selected_model: String::new(),
            selected_effort: String::new(),
            work_dir: work_dir.into(),
            worktree_path: String::new(),
            cli_session_id: String::new(),
            messages: Vec::new(),
            created_at: chrono::Utc::now().timestamp_millis(),
            is_orchestration: false,
            max_delegation_rounds: 3,
            skip_permissions: false,
            permission_mode: default_permission_mode(),
            subagent_runs: Vec::new(),
            sub_agents: Vec::new(),
            queued_prompts: Vec::new(),
            pending_context: String::new(),
        }
    }

    /// /compact 성공 처리. 화면에는 요약만 남기고 새 대화에 실을 맥락을 보관한 뒤, 대기 중인 다음 글을 돌려준다.
    pub fn apply_compaction(&mut self, summary: &str, backup: &str) -> Option<String> {
        let body = format!("{}\n\n압축 전 대화 원문 (필요할 때만 읽기): {}", summary.trim(), backup);
        self.messages.clear();
        self.cli_session_id.clear();
        self.messages.push(ChatMessage::new(
            MessageRole::System,
            format!("[컨텍스트 압축 완료]\n\n{}", body),
        ));
        self.pending_context = format!("[이전 대화 요약]\n{}", body);
        (!self.queued_prompts.is_empty()).then(|| self.queued_prompts.remove(0))
    }

    /// Claude 에 실제로 보낼 글. 슬래시 명령은 맨 앞에 있어야 해서 맥락을 뒤에 붙인다.
    pub fn prompt_with_context(&self, prompt: &str) -> String {
        if self.pending_context.is_empty() {
            prompt.to_string()
        } else if prompt.starts_with('/') {
            format!("{}\n\n{}", prompt, self.pending_context)
        } else {
            format!("{}\n\n[새 요청]\n{}", self.pending_context, prompt)
        }
    }

    pub fn effective_work_dir(&self, fallback: &str) -> String {
        if !self.worktree_path.trim().is_empty() {
            self.worktree_path.trim().to_string()
        } else if !self.work_dir.trim().is_empty() {
            self.work_dir.trim().to_string()
        } else {
            fallback.trim().to_string()
        }
    }

    pub fn group_folder_key(&self) -> String {
        let base = if !self.work_dir.trim().is_empty() {
            &self.work_dir
        } else {
            &self.worktree_path
        };
        normalized_folder_key(base)
    }

    pub fn effective_sub_agents(&self) -> Vec<SubAgentConfig> {
        if !self.sub_agents.is_empty() {
            self.sub_agents.clone()
        } else {
            vec![SubAgentConfig::new("s1", "일반 작업 수행")]
        }
    }

    pub fn total_tokens(&self) -> (u64, u64) {
        self.messages.iter().fold((0, 0), |(i, o), m| {
            (i + m.input_tokens, o + m.output_tokens)
        })
    }
}

pub fn normalized_folder_key(path: &str) -> String {
    path.trim().trim_end_matches('/').to_string()
}

pub fn folder_display_name(path: &str) -> String {
    let norm = normalized_folder_key(path);
    if norm.is_empty() {
        return String::new();
    }
    norm.rsplit('/')
        .next()
        .filter(|s| !s.is_empty())
        .unwrap_or(&norm)
        .to_string()
}

#[derive(Debug, Clone)]
pub enum SessionNavEntry {
    Single(String), // session id
    FolderGroup {
        folder_key: String,
        label: String,
        session_ids: Vec<String>,
    },
}

/// 같은 폴더를 쓰는 세션이 2개 이상이면 폴더 묶음으로 합치고, 1개면 단독 세션으로 표시
pub fn group_sessions_by_folder(sessions: &[AgentSession]) -> Vec<SessionNavEntry> {
    let mut counts: HashMap<String, usize> = HashMap::new();
    for s in sessions {
        let k = s.group_folder_key();
        if !k.is_empty() {
            *counts.entry(k).or_insert(0) += 1;
        }
    }
    let mut emitted_folders: HashSet<String> = HashSet::new();
    let mut entries = Vec::new();
    for s in sessions {
        let k = s.group_folder_key();
        if !k.is_empty() && counts.get(&k).copied().unwrap_or(0) >= 2 {
            if emitted_folders.insert(k.clone()) {
                let ids: Vec<String> = sessions
                    .iter()
                    .filter(|other| other.group_folder_key() == k)
                    .map(|other| other.id.clone())
                    .collect();
                entries.push(SessionNavEntry::FolderGroup {
                    label: folder_display_name(&k),
                    folder_key: k,
                    session_ids: ids,
                });
            }
        } else {
            entries.push(SessionNavEntry::Single(s.id.clone()));
        }
    }
    entries
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AppSettings {
    #[serde(default)]
    pub theme: AppThemeMode,
    #[serde(default)]
    pub layout_mode: LayoutMode,
    #[serde(default)]
    pub split_mode: SplitMode,
    #[serde(default = "default_claude_bin")]
    pub claude_bin: String,
    #[serde(default)]
    pub default_model: String,
    #[serde(default)]
    pub default_effort: String,
    #[serde(default = "default_permission_mode")]
    pub default_permission_mode: String,
    #[serde(default)]
    pub default_skip_permissions: bool,
    #[serde(default)]
    pub default_work_dir: String,
    #[serde(default)]
    pub extra_system_prompt: String,
    #[serde(default)]
    pub custom_font_path: String,
    #[serde(default)]
    pub wiki_dir: String,
    #[serde(default)]
    pub wiki_enabled: bool,
    #[serde(default)]
    pub recent_dirs: Vec<String>,
    #[serde(default = "default_true")]
    pub a2ui_auto_prompt: bool,
    #[serde(default)]
    pub raw_view_enabled: bool,
}

fn default_claude_bin() -> String {
    "claude".to_string()
}

impl Default for AppSettings {
    fn default() -> Self {
        let home = dirs::home_dir()
            .map(|p| p.to_string_lossy().to_string())
            .unwrap_or_default();
        Self {
            theme: AppThemeMode::Dark,
            layout_mode: LayoutMode::Desktop,
            split_mode: SplitMode::Single,
            claude_bin: default_claude_bin(),
            default_model: String::new(),
            default_effort: String::new(),
            default_permission_mode: default_permission_mode(),
            default_skip_permissions: false,
            default_work_dir: home,
            extra_system_prompt: String::new(),
            custom_font_path: String::new(),
            wiki_dir: dirs::home_dir()
                .map(|h| h.join("llm-wiki").to_string_lossy().to_string())
                .unwrap_or_default(),
            wiki_enabled: false,
            recent_dirs: Vec::new(),
            a2ui_auto_prompt: true,
            raw_view_enabled: false,
        }
    }
}

pub const EFFORT_LEVELS: &[(&str, &str)] = &[
    ("", "기본"),
    ("low", "Low"),
    ("medium", "Medium"),
    ("high", "High"),
    ("max", "Max"),
];

pub const PERMISSION_MODES: &[(&str, &str)] = &[
    ("acceptEdits", "acceptEdits (편집 자동 허용)"),
    ("default", "default (기본 권한)"),
    ("plan", "plan (계획 전용)"),
    ("dontAsk", "dontAsk (묻지 않음)"),
    ("bypassPermissions", "bypassPermissions (모든 권한 우회)"),
];

pub const SLASH_COMMANDS: &[(&str, &str)] = &[
    ("/compact", "현재 대화 요약 및 컨텍스트 압축"),
    ("/clear", "현재 세션 화면 대화 초기화"),
    ("/cost", "현재 세션 토큰 사용량 확인"),
    ("/plan", "계획 모드로 전환 후 지시"),
    ("/review", "변경 사항 코드 리뷰 요청"),
];

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compaction_context_survives_restart_and_releases_queue() {
        let mut s = AgentSession::new("t", "");
        s.cli_session_id = "old".into();
        s.queued_prompts = vec!["다음".into()];
        assert_eq!(s.prompt_with_context("hi"), "hi");

        assert_eq!(s.apply_compaction(" 요약 ", "/b.txt").as_deref(), Some("다음"));
        assert!(s.cli_session_id.is_empty() && s.queued_prompts.is_empty());

        // 앱을 다시 켜도 남아 있어야 한다.
        let s: AgentSession = serde_json::from_str(&serde_json::to_string(&s).unwrap()).unwrap();
        let sent = s.prompt_with_context("다음");
        assert!(sent.contains("요약") && sent.contains("/b.txt") && sent.ends_with("다음"));
        assert!(s.prompt_with_context("/review").starts_with("/review\n"));
    }

    #[test]
    fn sessions_without_pending_context_still_load() {
        let mut v = serde_json::to_value(AgentSession::new("t", "")).unwrap();
        v.as_object_mut().unwrap().remove("pending_context");
        let s: AgentSession = serde_json::from_value(v).unwrap();
        assert!(s.pending_context.is_empty());
    }

    #[test]
    fn groups_sessions_with_same_folder() {
        let s1 = AgentSession::new("A", "/home/user/proj/");
        let s2 = AgentSession::new("B", "/home/user/other");
        let s3 = AgentSession::new("C", "/home/user/proj");
        let entries = group_sessions_by_folder(&[s1.clone(), s2.clone(), s3.clone()]);
        assert_eq!(entries.len(), 2);
        match &entries[0] {
            SessionNavEntry::FolderGroup {
                label, session_ids, ..
            } => {
                assert_eq!(label, "proj");
                assert_eq!(session_ids, &vec![s1.id, s3.id]);
            }
            _ => panic!("expected folder group"),
        }
        match &entries[1] {
            SessionNavEntry::Single(id) => assert_eq!(id, &s2.id),
            _ => panic!("expected single"),
        }
    }
}
