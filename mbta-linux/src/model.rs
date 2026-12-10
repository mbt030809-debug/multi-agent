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
    /// 핀 고정 순서 (0 이면 미고정, 고정한 시각 ms 오름차순으로 위에 둔다)
    #[serde(default)]
    pub pinned_order: i64,
    /// 세션의 역할(예: UI 수정). 자동으로 정하거나 사용자가 직접 정한다
    #[serde(default)]
    pub role: String,
    /// 사용자가 역할을 직접 정했으면 자동 역할로 덮어쓰지 않는다
    #[serde(default)]
    pub role_pinned_by_user: bool,
    /// 자동 역할을 만든 방식의 번호. 낮으면 다음 답변 때 다시 만든다
    #[serde(default)]
    pub auto_role_version: u32,
    /// 폴더 전용 메인창 세션 (세션 목록·폴더 트리에 보이지 않음)
    #[serde(default)]
    pub is_folder_main: bool,
    /// 폴더 메인창에만 있는 프로젝트 흐름 차트와 직전 모습
    #[serde(default)]
    pub flow_chart: Option<crate::flow::FlowChart>,
    #[serde(default)]
    pub prev_flow_chart: Option<crate::flow::FlowChart>,
    #[serde(default)]
    pub flow_collapsed: bool,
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
            pinned_order: 0,
            role: String::new(),
            role_pinned_by_user: false,
            auto_role_version: 0,
            is_folder_main: false,
            flow_chart: None,
            prev_flow_chart: None,
            flow_collapsed: false,
        }
    }

    /// /compact 처리 (안드로이드 ContextCompaction.applySummary). 화면에는 요약 1건과 최근 대화 2건을 남기고,
    /// 새 대화에 실을 맥락을 보관한 뒤 대기 중인 다음 글을 돌려준다. [summary] 가 비면 로컬 요약을 쓴다.
    pub fn apply_compaction(&mut self, summary: &str, backup: &str) -> Option<String> {
        // 압축 요청 글 자체는 남기지 않는다
        if self.messages.last().map(|m| m.role == MessageRole::User && m.content == COMPACT_PROMPT).unwrap_or(false) {
            self.messages.pop();
        }
        let active: Vec<ChatMessage> = self
            .messages
            .iter()
            .filter(|m| m.role != MessageRole::System && !m.is_imported())
            .cloned()
            .collect();
        let keep = active.len().min(2);
        let (older, recent) = active.split_at(active.len() - keep);
        let (head, text) = if summary.trim().is_empty() {
            (format!("[컨텍스트 압축 — 로컬 요약 · 이전 메시지 {}건 정리]", older.len()), local_summary(older))
        } else {
            (format!("[컨텍스트 압축 완료 · 이전 메시지 {}건 정리]", older.len()), summary.trim().to_string())
        };
        let body = format!("{}\n\n압축 전 대화 원문 (필요할 때만 읽기): {}", text, backup);
        let recent = recent.to_vec();
        self.messages.clear();
        self.cli_session_id.clear();
        self.messages.push(ChatMessage::new(MessageRole::System, format!("{}\n\n{}", head, body)));
        self.messages.extend(recent);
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

    pub fn is_pinned(&self) -> bool {
        self.pinned_order > 0
    }

    /// 최근 활동 시각 (마지막 메시지, 없으면 만든 시각)
    pub fn last_activity(&self) -> i64 {
        self.messages.last().map(|m| m.timestamp).unwrap_or(self.created_at)
    }

    /// 자동 역할을 (다시) 만들어야 하는지
    pub fn needs_auto_role(&self) -> bool {
        !self.role_pinned_by_user && (self.role.trim().is_empty() || self.auto_role_version < AUTO_ROLE_VERSION)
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

/// 세션 목록 정렬 방식 (안드로이드 SessionSortMode)
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum SessionSortMode {
    /// 최근 작업(마지막 메시지) 순
    Recent,
    /// 이름순
    Name,
    /// 사용자가 정한 순서 (드래그·위아래 이동)
    #[default]
    Manual,
}

impl SessionNavEntry {
    /// 드래그 순서 변경에 쓰는 키: 폴더는 `f:<폴더>`, 세션은 `s:<id>`
    pub fn key(&self) -> String {
        match self {
            SessionNavEntry::Single(id) => format!("s:{}", id),
            SessionNavEntry::FolderGroup { folder_key, .. } => format!("f:{}", folder_key),
        }
    }
}

/// 핀 고정 세션을 고정한 순서대로 먼저, 나머지는 정렬 방식대로
fn sort_session_refs<'a>(mut list: Vec<&'a AgentSession>, mode: SessionSortMode) -> Vec<&'a AgentSession> {
    let mut pinned: Vec<&AgentSession> = list.iter().copied().filter(|s| s.is_pinned()).collect();
    pinned.sort_by_key(|s| s.pinned_order);
    list.retain(|s| !s.is_pinned());
    match mode {
        SessionSortMode::Recent => list.sort_by_key(|s| std::cmp::Reverse(s.last_activity())),
        SessionSortMode::Name => list.sort_by_key(|s| s.title.to_lowercase()),
        SessionSortMode::Manual => {}
    }
    pinned.extend(list);
    pinned
}

/// 같은 폴더를 쓰는 세션이 2개 이상이면 폴더 묶음으로 합치고, 1개면 단독 세션으로 표시.
/// 고정한 항목(폴더는 안에 고정 세션이 있으면)을 먼저 두고, 나머지는 [mode] 로 정렬한다.
pub fn group_sessions_by_folder(sessions: &[AgentSession], mode: SessionSortMode) -> Vec<SessionNavEntry> {
    // 폴더 메인창 세션은 목록에 보이지 않고 세션 수에도 넣지 않는다
    let visible: Vec<AgentSession> = sessions.iter().filter(|s| !s.is_folder_main).cloned().collect();
    let sessions = visible.as_slice();
    let mut counts: HashMap<String, usize> = HashMap::new();
    for s in sessions {
        let k = s.group_folder_key();
        if !k.is_empty() {
            *counts.entry(k).or_insert(0) += 1;
        }
    }
    let by_id: HashMap<&str, &AgentSession> = sessions.iter().map(|s| (s.id.as_str(), s)).collect();
    let mut emitted_folders: HashSet<String> = HashSet::new();
    let mut entries = Vec::new();
    for s in sessions {
        let k = s.group_folder_key();
        if !k.is_empty() && counts.get(&k).copied().unwrap_or(0) >= 2 {
            if emitted_folders.insert(k.clone()) {
                let group: Vec<&AgentSession> = sessions.iter().filter(|o| o.group_folder_key() == k).collect();
                entries.push(SessionNavEntry::FolderGroup {
                    label: folder_display_name(&k),
                    folder_key: k,
                    session_ids: sort_session_refs(group, mode).iter().map(|o| o.id.clone()).collect(),
                });
            }
        } else {
            entries.push(SessionNavEntry::Single(s.id.clone()));
        }
    }
    let members = |e: &SessionNavEntry| -> Vec<&AgentSession> {
        match e {
            SessionNavEntry::Single(id) => by_id.get(id.as_str()).copied().into_iter().collect(),
            SessionNavEntry::FolderGroup { session_ids, .. } => {
                session_ids.iter().filter_map(|id| by_id.get(id.as_str()).copied()).collect()
            }
        }
    };
    let pin_order = |e: &SessionNavEntry| members(e).iter().filter(|s| s.is_pinned()).map(|s| s.pinned_order).min();
    let (mut pinned, mut rest): (Vec<SessionNavEntry>, Vec<SessionNavEntry>) =
        entries.into_iter().partition(|e| pin_order(e).is_some());
    pinned.sort_by_key(|e| pin_order(e).unwrap_or(i64::MAX));
    match mode {
        SessionSortMode::Recent => rest.sort_by_key(|e| {
            std::cmp::Reverse(members(e).iter().map(|s| s.last_activity()).max().unwrap_or(0))
        }),
        SessionSortMode::Name => rest.sort_by_key(|e| match e {
            SessionNavEntry::Single(id) => by_id.get(id.as_str()).map(|s| s.title.to_lowercase()).unwrap_or_default(),
            SessionNavEntry::FolderGroup { label, .. } => label.to_lowercase(),
        }),
        SessionSortMode::Manual => {}
    }
    pinned.extend(rest);
    pinned
}

/// 드래그 순서 변경. 맨 위 항목(단독 세션·폴더)끼리는 항목째로 옮기고,
/// 같은 폴더 안 세션끼리는 그 세션만 옮긴다. 옮기지 못하면 false.
pub fn reorder_by_drag(sessions: &mut Vec<AgentSession>, from: &str, to: &str) -> bool {
    if from == to {
        return false;
    }
    let mut entries = group_sessions_by_folder(sessions, SessionSortMode::Manual);
    let fi = entries.iter().position(|e| e.key() == from);
    let ti = entries.iter().position(|e| e.key() == to);
    if let (Some(fi), Some(ti)) = (fi, ti) {
        let moved = entries.remove(fi);
        entries.insert(ti, moved);
        let mut order: Vec<String> = Vec::new();
        for e in &entries {
            match e {
                SessionNavEntry::Single(id) => order.push(id.clone()),
                SessionNavEntry::FolderGroup { session_ids, .. } => order.extend(session_ids.iter().cloned()),
            }
        }
        let mut old = std::mem::take(sessions);
        for id in order {
            if let Some(i) = old.iter().position(|s| s.id == id) {
                sessions.push(old.remove(i));
            }
        }
        sessions.extend(old);
        return true;
    }
    let (Some(fid), Some(tid)) = (from.strip_prefix("s:"), to.strip_prefix("s:")) else {
        return false;
    };
    let (Some(fi), Some(ti)) = (
        sessions.iter().position(|s| s.id == fid),
        sessions.iter().position(|s| s.id == tid),
    ) else {
        return false;
    };
    let fk = sessions[fi].group_folder_key();
    if fk.is_empty() || fk != sessions[ti].group_folder_key() {
        return false;
    }
    let moved = sessions.remove(fi);
    sessions.insert(ti, moved);
    true
}

/// 자동 역할을 만드는 방식을 바꾸면 올린다 (안드로이드 AUTO_ROLE_VERSION)
pub const AUTO_ROLE_VERSION: u32 = 1;
pub const COMPACT_MARK: &str = "[컨텍스트 압축 완료]";

/// 역할을 정할 때 보는 글: 압축 요약, 처음 요청 3개, 그 뒤에서 고르게 뽑은 5개
pub fn role_requests(messages: &[ChatMessage]) -> Vec<String> {
    let summary = messages
        .iter()
        .filter(|m| m.role == MessageRole::System && m.content.starts_with(COMPACT_MARK))
        .map(|m| m.content.chars().take(600).collect::<String>());
    let asked: Vec<String> = messages
        .iter()
        .filter(|m| m.role == MessageRole::User && !m.is_imported())
        .map(|m| m.content.trim().to_string())
        .filter(|t| t.chars().count() >= 5 && !t.starts_with('/'))
        .collect();
    let later: Vec<&String> = asked.iter().skip(3).collect();
    let step = (later.len() / 5).max(1);
    let picked = asked
        .iter()
        .take(3)
        .chain(later.iter().enumerate().filter(|(i, _)| i % step == 0).map(|(_, t)| *t).take(5))
        .map(|t| t.chars().take(150).collect::<String>());
    summary.chain(picked).collect()
}

pub fn role_prompt(requests: &[String]) -> String {
    let mut p = String::from("아래는 한 세션에서 사용자가 보낸 요청들입니다(오래된 것부터). 마지막 작업이 아니라 이 세션이 맡은 근본 업무를 아주 짧은 한국어 명사구(2~5단어, 12자 이내, 예: 'MbtA 앱 개발', '브릿지 관리') 한 줄로만 답하세요. 따옴표나 설명 없이 역할명만 출력하세요.\n");
    for r in requests {
        p.push_str("\n- ");
        p.push_str(r);
    }
    p
}

/// AI 답에서 역할명만 꺼낸다 (첫 줄, 기호 제거, 16자)
pub fn clean_role_reply(reply: &str) -> String {
    reply
        .lines()
        .find(|l| !l.trim().is_empty())
        .unwrap_or("")
        .chars()
        .filter(|c| !"\"'`*_•-".contains(*c))
        .collect::<String>()
        .trim()
        .chars()
        .take(16)
        .collect()
}

/// AI 가 실패했을 때 쓰는 역할: 첫 요청 앞 14자
pub fn fallback_role(requests: &[String]) -> String {
    requests
        .first()
        .map(|r| r.split_whitespace().collect::<Vec<_>>().join(" ").chars().take(14).collect())
        .unwrap_or_default()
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
    #[serde(default)]
    pub session_sort_mode: SessionSortMode,
    #[serde(default = "default_true")]
    pub notify_enabled: bool,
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
            session_sort_mode: SessionSortMode::Manual,
            notify_enabled: true,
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

/// /compact 때 Claude 에게 보내는 요약 요청
pub const COMPACT_PROMPT: &str = "지금까지의 대화 핵심 결정사항, 변경 파일, 남은 작업을 간결하게 요약해 주세요. 이 요약으로 새 컨텍스트를 이어갑니다.";

/// AI 요약을 못 받았을 때 쓰는 로컬 요약: 한 줄에 한 메시지(260자), 전체 3200자 (안드로이드 compactMessages)
pub fn local_summary(messages: &[ChatMessage]) -> String {
    let mut out = String::new();
    for m in messages {
        let tag = if m.role == MessageRole::User {
            "사용자".to_string()
        } else if m.agent_name.trim().is_empty() {
            "AI".to_string()
        } else {
            m.agent_name.clone()
        };
        let body = m.content.split_whitespace().collect::<Vec<_>>().join(" ");
        let snippet: String = if body.chars().count() > 260 { format!("{}…", body.chars().take(260).collect::<String>()) } else { body };
        let line = format!("- [{}] {}\n", tag, snippet);
        if out.chars().count() + line.chars().count() > 3200 {
            out.push_str("…(이하 이전 대화 생략)\n");
            break;
        }
        out.push_str(&line);
    }
    out.trim().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compaction_keeps_recent_two_and_falls_back_to_local_summary() {
        let mut s = AgentSession::new("t", "");
        for i in 0..4 {
            s.messages.push(ChatMessage::new(MessageRole::User, format!("질문{}", i)));
            s.messages.push(ChatMessage::new(MessageRole::Assistant, format!("답{}", i)));
        }
        s.messages.push(ChatMessage::new(MessageRole::User, COMPACT_PROMPT));
        s.apply_compaction("", "/b.txt");
        assert_eq!(s.messages.len(), 3);
        assert!(s.messages[0].content.contains("로컬 요약 · 이전 메시지 6건"));
        assert!(s.messages[0].content.contains("- [사용자] 질문0") && !s.messages[0].content.contains("질문3"));
        assert_eq!(s.messages[1].content, "질문3");
        assert_eq!(s.messages[2].content, "답3");
        assert!(s.pending_context.contains("- [AI] 답2"));
        let long: Vec<ChatMessage> = (0..40).map(|_| ChatMessage::new(MessageRole::User, "가".repeat(300))).collect();
        let sum = local_summary(&long);
        assert!(sum.chars().count() <= 3300 && sum.ends_with("생략)"));
    }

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

    fn keys(entries: &[SessionNavEntry]) -> Vec<String> {
        entries.iter().map(|e| e.key()).collect()
    }

    #[test]
    fn sort_modes_keep_pinned_first() {
        let mut a = AgentSession::new("b세션", "");
        let mut b = AgentSession::new("a세션", "");
        let mut c = AgentSession::new("c세션", "");
        a.created_at = 30;
        b.created_at = 10;
        c.created_at = 20;
        let k = |s: &AgentSession| format!("s:{}", s.id);
        let list = vec![a.clone(), b.clone(), c.clone()];
        assert_eq!(keys(&group_sessions_by_folder(&list, SessionSortMode::Manual)), vec![k(&a), k(&b), k(&c)]);
        assert_eq!(keys(&group_sessions_by_folder(&list, SessionSortMode::Name)), vec![k(&b), k(&a), k(&c)]);
        assert_eq!(keys(&group_sessions_by_folder(&list, SessionSortMode::Recent)), vec![k(&a), k(&c), k(&b)]);
        c.pinned_order = 5;
        b.pinned_order = 9;
        let list = vec![a.clone(), b.clone(), c.clone()];
        assert_eq!(keys(&group_sessions_by_folder(&list, SessionSortMode::Recent)), vec![k(&c), k(&b), k(&a)]);
    }

    #[test]
    fn folder_sorts_inside_and_moves_with_pinned_member() {
        let solo = AgentSession::new("solo", "");
        let f1 = AgentSession::new("z", "/p");
        let mut f2 = AgentSession::new("a", "/p");
        f2.pinned_order = 1;
        let list = vec![solo.clone(), f1.clone(), f2.clone()];
        let e = group_sessions_by_folder(&list, SessionSortMode::Name);
        assert_eq!(e[0].key(), "f:/p");
        match &e[0] {
            SessionNavEntry::FolderGroup { session_ids, .. } => assert_eq!(session_ids, &vec![f2.id.clone(), f1.id.clone()]),
            _ => panic!("expected folder"),
        }
    }

    #[test]
    fn drag_moves_entries_and_sessions_inside_folder() {
        let a = AgentSession::new("a", "");
        let f1 = AgentSession::new("f1", "/p");
        let b = AgentSession::new("b", "");
        let f2 = AgentSession::new("f2", "/p");
        let mut list = vec![a.clone(), f1.clone(), b.clone(), f2.clone()];
        let titles = |l: &[AgentSession]| l.iter().map(|s| s.title.clone()).collect::<Vec<_>>();
        // 폴더를 맨 앞으로: 폴더 세션이 함께 움직인다
        assert!(reorder_by_drag(&mut list, "f:/p", &format!("s:{}", a.id)));
        assert_eq!(titles(&list), vec!["f1", "f2", "a", "b"]);
        // 폴더 안 순서 바꾸기
        assert!(reorder_by_drag(&mut list, &format!("s:{}", f2.id), &format!("s:{}", f1.id)));
        assert_eq!(titles(&list), vec!["f2", "f1", "a", "b"]);
        // 폴더 안 세션을 바깥 세션 자리로는 옮기지 않는다
        assert!(!reorder_by_drag(&mut list, &format!("s:{}", f1.id), &format!("s:{}", b.id)));
    }

    #[test]
    fn role_inputs_and_cleanup_match_android() {
        let mut msgs = vec![ChatMessage::new(MessageRole::System, format!("{}\n\n요약", COMPACT_MARK))];
        for t in ["/compact", "짧음", "첫 번째 요청입니다", "두 번째 요청입니다", "세 번째 요청입니다", "네 번째 요청입니다"] {
            msgs.push(ChatMessage::new(MessageRole::User, t));
        }
        let r = role_requests(&msgs);
        assert!(r[0].starts_with(COMPACT_MARK));
        assert_eq!(r[1..].to_vec(), vec!["첫 번째 요청입니다", "두 번째 요청입니다", "세 번째 요청입니다", "네 번째 요청입니다"]);
        assert!(role_prompt(&r[1..]).ends_with("\n- 네 번째 요청입니다"));
        assert_eq!(clean_role_reply("\n\"**UI 수정**\"\n설명"), "UI 수정");
        assert_eq!(fallback_role(&["가나다라마바사 아자차카타파하 abc".to_string()]), "가나다라마바사 아자차카타파");
        let mut s = AgentSession::new("t", "");
        assert!(s.needs_auto_role());
        s.role = "역할".into();
        s.auto_role_version = AUTO_ROLE_VERSION;
        assert!(!s.needs_auto_role());
        s.role.clear();
        s.role_pinned_by_user = true;
        assert!(!s.needs_auto_role());
    }

    #[test]
    fn sessions_without_pending_context_still_load() {
        let mut v = serde_json::to_value(AgentSession::new("t", "")).unwrap();
        for k in ["pending_context", "pinned_order", "role", "role_pinned_by_user", "auto_role_version"] {
            v.as_object_mut().unwrap().remove(k);
        }
        let s: AgentSession = serde_json::from_value(v).unwrap();
        assert!(s.pending_context.is_empty());
    }

    #[test]
    fn groups_sessions_with_same_folder() {
        let s1 = AgentSession::new("A", "/home/user/proj/");
        let s2 = AgentSession::new("B", "/home/user/other");
        let s3 = AgentSession::new("C", "/home/user/proj");
        let entries = group_sessions_by_folder(&[s1.clone(), s2.clone(), s3.clone()], SessionSortMode::Manual);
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
