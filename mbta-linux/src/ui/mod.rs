pub mod a2ui;
pub mod math;
pub mod common;
pub mod dialogs;
pub mod file_picker;
pub mod flow_panel;
pub mod folder_run;
pub mod markdown;
pub mod pane;
pub mod sidebar;
pub mod topbar;
pub mod tools_ui;

use crate::claude::{RESULT_ERROR_MARK, expand_tilde, run_claude_blocking,
    spawn_claude_turn, spawn_cli_probe, CancelHandle, ClaudeEvent, ClaudeTurnRequest,
};
use crate::git_ops::{create_session_worktree, GitWorkspaceStatus};
use crate::handoff::{build_handoff_payload, build_imported_preview_messages, HandoffMode};
use crate::icons::{icon_button, IconKind};
use crate::ui::common::{load_app_icon_texture, paint_app_icon};
use crate::model::{
    AgentSession, AppSettings, ChatMessage, LayoutMode, MessageRole, SplitMode, SubAgentConfig,
    SubagentRun, AUTO_ROLE_VERSION, clean_role_reply, fallback_role, reorder_by_drag, role_prompt, role_requests,
};
use crate::orch::spawn_orchestration_turn;
use crate::storage::{backup_dir, backup_transcript, load_sessions, save_sessions, save_settings, ExistingClaudeSession};
use crate::theme::{apply_theme, Palette};
use crate::ui::file_picker::{FilePickerMode, FilePickerState, FilePickerTarget};
use crate::wiki::{build_wiki_system_prompt, extract_wiki_lookup_query, WikiStore};
use eframe::egui;
use std::collections::{BTreeSet, HashMap, HashSet};
use std::sync::mpsc;

#[derive(Debug, Clone, Default)]
pub struct PaneUiState {
    pub input: String,
    pub attachments: Vec<String>,
    pub selected_choices: BTreeSet<usize>,
    pub custom_answer_mode: bool,
    pub custom_answer_text: String,
    pub ask_step: usize,
    pub accumulated_answers: Vec<String>,
    pub dismissed_questions: HashSet<String>,
    pub show_slash_menu: bool,
    pub slash_menu_height: f32,
    pub raw_view: HashSet<String>,
}

pub enum AppAction {
    ToggleLayoutMode,
    CycleSplitMode,
    SelectSession { session_id: String, secondary: bool },
    DeleteSession(String),
    ConfirmDeleteSession(String),
    SendNow { session_id: String, prompt: String },
    SendQueuedNow { session_id: String, index: usize },
    MoveSession { session_id: String, up: bool },
    SendPrompt { session_id: String, prompt: String },
    ReorderDrag { from: String, to: String },
    TogglePin(String),
    OpenRoleDialog(String),
    OpenNewSessionInFolder(String),
    StopSession(String),
    RetryLast(String),
    ClearMessages(String),
    RemoveQueued { session_id: String, index: usize },
    UpdateModel { session_id: String, model: String },
    UpdateEffort { session_id: String, effort: String },
    OpenNewSessionDialog,
    OpenSettingsDialog,
    OpenSearchDialog,
    OpenTokenDialog,
    OpenGitDialog(String),
    OpenHandoffDialog(String),
    OpenFilePicker {
        target: FilePickerTarget,
        mode: FilePickerMode,
        initial_path: String,
    },
    OpenOrchEditor(String),
    OpenWikiDialog,
    OpenRenameDialog(String),
    OpenFolderMain(String),
    DownloadFile { url: String, name: String },
    FolderRunNow(String),
    FlowEdit { main_id: String, op: FlowOp },
}

#[derive(Debug, Clone)]
pub enum FlowOp {
    Rename(String, String),
    Delete(String),
    Ack(String),
    ToggleCollapse,
    OpenStep(String),
    Zoom,
}

pub struct MbtAApp {
    pub settings: AppSettings,
    pub sessions: Vec<AgentSession>,
    pub primary_session_id: Option<String>,
    pub secondary_session_id: Option<String>,
    pub active_pane_secondary: bool,
    pub expanded_folder_key: Option<String>,

    // 실행 상태
    pub event_tx: mpsc::Sender<ClaudeEvent>,
    pub event_rx: mpsc::Receiver<ClaudeEvent>,
    pub sub_tx: mpsc::Sender<(String, Vec<SubagentRun>)>,
    pub sub_rx: mpsc::Receiver<(String, Vec<SubagentRun>)>,
    pub probe_tx: mpsc::Sender<(Result<String, String>, Vec<String>)>,
    pub probe_rx: mpsc::Receiver<(Result<String, String>, Vec<String>)>,
    pub cancel_handles: HashMap<String, CancelHandle>,
    pub status_lines: HashMap<String, String>,
    pub streaming_texts: HashMap<String, String>,
    pub unread_done: HashSet<String>,
    pub folder_runs: HashMap<String, folder_run::FolderRun>,
    pub tools: tools_ui::ToolsState,
    pub tool_tx: mpsc::Sender<tools_ui::ToolMsg>,
    pub tool_rx: mpsc::Receiver<tools_ui::ToolMsg>,
    pub worker_runs: HashMap<String, String>,
    pub swallow_failed: HashSet<String>,
    pub flow_zoom: Option<String>,
    pub flow_step_dialog: Option<(String, String)>,
    pub flow_rename_draft: String,
    pub flow_delete_confirm: u8,
    pub pane_states: HashMap<String, PaneUiState>,
    pub claude_cli_status: Result<String, String>,
    pub discovered_models: Vec<String>,

    // 다이얼로그 상태
    pub show_new_session: bool,
    pub new_title: String,
    pub new_work_dir: String,
    pub new_is_orch: bool,
    pub pending_delete: Option<String>,
    pub rename_dir: String,
    pub send_now: HashSet<String>,
    pub new_skip_permissions: bool,
    pub new_use_worktree: bool,
    pub new_sub_count: usize,
    pub existing_claude_sessions: Vec<ExistingClaudeSession>,
    pub existing_filter: String,

    pub show_settings: bool,
    pub show_search: bool,
    pub search_query: String,
    pub show_tokens: bool,
    pub show_wiki: bool,
    pub wiki_store: WikiStore,
    pub wiki_query: String,
    pub wiki_selected_id: Option<String>,
    pub orch_editor_session_id: Option<String>,
    pub rename_session_id: Option<String>,
    pub rename_draft: String,
    pub role_session_id: Option<String>,
    pub role_draft: String,
    /// 자동 역할 결과 (세션 id, AI 가 정한 역할, 실패 시 쓸 역할)
    pub role_tx: mpsc::Sender<(String, Option<String>, String)>,
    pub role_rx: mpsc::Receiver<(String, Option<String>, String)>,
    pub role_jobs: HashSet<String>,
    pub compacting_sessions: HashMap<String, String>, // 세션 id → 압축 전 원문 파일 경로

    pub git_dialog_session_id: Option<String>,
    pub git_status_cache: GitWorkspaceStatus,
    pub git_new_branch: String,
    pub git_new_wt_path: String,
    pub git_feedback: String,

    pub handoff_source_id: Option<String>,
    pub handoff_target_id: Option<String>, // None이면 새 세션 생성
    pub handoff_mode: HandoffMode,
    pub handoff_extra: String,

    pub file_picker: Option<FilePickerState>,
    pub app_icon: Option<egui::TextureHandle>,
}

impl MbtAApp {
    pub fn new(settings: AppSettings, ctx: egui::Context) -> Self {
        let mut sessions = load_sessions();
        // 폴더 오케 진행 상태는 저장되지 않으므로, 끝나지 못한 카드·차트 진행 기록은 중단으로 닫는다
        for s in sessions.iter_mut().filter(|s| s.is_folder_main) {
            for m in s.messages.iter_mut().filter(|m| crate::flow::is_open_card(&m.content)) {
                m.content = crate::flow::close_folder(&m.content, crate::flow::INTERRUPTED);
            }
            if let Some(c) = &s.flow_chart {
                s.flow_chart = Some(c.stop_running("", crate::flow::now_ms()));
            }
        }
        if sessions.is_empty() {
            let mut default_s = AgentSession::new("새 대화", &settings.default_work_dir);
            default_s.selected_model = settings.default_model.clone();
            default_s.selected_effort = settings.default_effort.clone();
            default_s.permission_mode = settings.default_permission_mode.clone();
            default_s.skip_permissions = settings.default_skip_permissions;
            sessions.push(default_s);
            save_sessions(&sessions);
        }

        let primary_session_id = sessions.first().map(|s| s.id.clone());
        let secondary_session_id = sessions.get(1).map(|s| s.id.clone());
        let (event_tx, event_rx) = mpsc::channel();
        let (sub_tx, sub_rx) = mpsc::channel();
        let (probe_tx, probe_rx) = mpsc::channel();
        let (role_tx, role_rx) = mpsc::channel();
        let (tool_tx, tool_rx) = mpsc::channel();

        let app_icon = load_app_icon_texture(&ctx);

        // GUI 기동 지연 0ms: CLI 연결 및 모델 목록은 백그라운드 스레드에서 비동기 조회
        spawn_cli_probe(settings.claude_bin.clone(), probe_tx.clone(), ctx);

        Self {
            new_work_dir: settings.default_work_dir.clone(),
            settings,
            sessions,
            primary_session_id,
            secondary_session_id,
            active_pane_secondary: false,
            expanded_folder_key: None,
            event_tx,
            event_rx,
            sub_tx,
            sub_rx,
            probe_tx,
            probe_rx,
            cancel_handles: HashMap::new(),
            status_lines: HashMap::new(),
            streaming_texts: HashMap::new(),
            unread_done: HashSet::new(),
            folder_runs: HashMap::new(),
            tools: Default::default(),
            tool_tx,
            tool_rx,
            worker_runs: HashMap::new(),
            swallow_failed: HashSet::new(),
            flow_zoom: None,
            flow_step_dialog: None,
            flow_rename_draft: String::new(),
            flow_delete_confirm: 0,
            pane_states: HashMap::new(),
            claude_cli_status: Err("확인 중...".to_string()),
            discovered_models: Vec::new(),
            show_new_session: false,
            new_title: String::new(),
            new_is_orch: false,
            pending_delete: None,
            rename_dir: String::new(),
            send_now: HashSet::new(),
            new_skip_permissions: false,
            new_sub_count: 2,
            existing_claude_sessions: Vec::new(),
            existing_filter: String::new(),
            show_settings: false,
            show_search: false,
            search_query: String::new(),
            show_tokens: false,
            show_wiki: false,
            wiki_store: WikiStore::default(),
            wiki_query: String::new(),
            wiki_selected_id: None,
            orch_editor_session_id: None,
            rename_session_id: None,
            rename_draft: String::new(),
            compacting_sessions: HashMap::new(),
            role_session_id: None,
            role_draft: String::new(),
            role_tx,
            role_rx,
            role_jobs: HashSet::new(),
            new_use_worktree: false,
            git_dialog_session_id: None,
            git_status_cache: GitWorkspaceStatus::default(),
            git_new_branch: String::new(),
            git_new_wt_path: String::new(),
            git_feedback: String::new(),
            handoff_source_id: None,
            handoff_target_id: None,
            handoff_mode: HandoffMode::Full,
            handoff_extra: String::new(),
            file_picker: None,
            app_icon,
        }
    }

    pub fn is_sending(&self, session_id: &str) -> bool {
        self.cancel_handles.contains_key(session_id) || self.folder_runs.contains_key(session_id)
    }

    pub fn find_session(&self, id: &str) -> Option<&AgentSession> {
        self.sessions.iter().find(|s| s.id == id)
    }

    pub fn find_session_mut(&mut self, id: &str) -> Option<&mut AgentSession> {
        self.sessions.iter_mut().find(|s| s.id == id)
    }

    pub fn remember_recent_dir(&mut self, dir: &str) {
        let d = dir.trim().to_string();
        if d.is_empty() {
            return;
        }
        self.settings.recent_dirs.retain(|x| x != &d);
        self.settings.recent_dirs.insert(0, d);
        self.settings.recent_dirs.truncate(8);
        save_settings(&self.settings);
    }

    pub fn trigger_cli_probe(&self, ctx: &egui::Context) {
        spawn_cli_probe(
            self.settings.claude_bin.clone(),
            self.probe_tx.clone(),
            ctx.clone(),
        );
    }

    fn drain_events(&mut self, ctx: &egui::Context) {
        self.drain_tools();
        while let Ok((status, models)) = self.probe_rx.try_recv() {
            self.claude_cli_status = status;
            self.discovered_models = models;
        }
        while let Ok((sid, runs)) = self.sub_rx.try_recv() {
            if let Some(s) = self.find_session_mut(&sid) {
                s.subagent_runs = runs;
            }
        }

        while let Ok((sid, inferred, fallback)) = self.role_rx.try_recv() {
            self.role_jobs.remove(&sid);
            if let Some(s) = self.find_session_mut(&sid) {
                // 실패하면 있던 역할은 두고 다음 답변 때 다시 시도
                let role = match inferred {
                    Some(r) => r,
                    None if s.role.trim().is_empty() => fallback,
                    None => String::new(),
                };
                if !role.is_empty() && !s.role_pinned_by_user {
                    s.role = role;
                    s.auto_role_version = AUTO_ROLE_VERSION;
                    save_sessions(&self.sessions);
                }
            }
        }

        let mut next_queued: Vec<(String, String)> = Vec::new();
        let mut main_replies: Vec<(String, Result<String, String>, (u64, u64))> = Vec::new();
        let mut worker_done: Vec<(String, &'static str, String)> = Vec::new();
        while let Ok(ev) = self.event_rx.try_recv() {
            match ev {
                ClaudeEvent::Started { session_id } => {
                    self.status_lines
                        .insert(session_id, "Claude Code 실행 중...".to_string());
                }
                ClaudeEvent::Progress {
                    session_id,
                    status_line,
                    partial_text,
                } => {
                    self.status_lines.insert(session_id.clone(), status_line);
                    if let Some(t) = partial_text {
                        self.streaming_texts.insert(session_id, t);
                    }
                }
                ClaudeEvent::Finished {
                    session_id,
                    response,
                    cli_session_id,
                    input_tokens,
                    output_tokens,
                    model,
                    tool_logs,
                } => {
                    self.cancel_handles.remove(&session_id);
                    self.status_lines.remove(&session_id);
                    self.streaming_texts.remove(&session_id);

                    self.send_now.remove(&session_id);

                    // /compact 압축 응답 처리
                    let mut tool_logs = tool_logs;
                    let result_error = tool_logs.iter().any(|l| l == RESULT_ERROR_MARK);
                    tool_logs.retain(|l| l != RESULT_ERROR_MARK);
                    // 폴더 메인의 배분·취합 답은 진행 카드로 받는다
                    if self.folder_runs.get(&session_id).map(|r| r.awaiting_main()).unwrap_or(false) {
                        if let Some(s) = self.find_session_mut(&session_id) {
                            if !cli_session_id.is_empty() {
                                s.cli_session_id = cli_session_id;
                            }
                        }
                        let r = if result_error { Err(response) } else { Ok(response) };
                        main_replies.push((session_id, r, (input_tokens, output_tokens)));
                        continue;
                    }
                    if !self.compacting_sessions.contains_key(&session_id) {
                        let status = if result_error {
                            crate::flow::FLOW_FAILED
                        } else if crate::quick_replies::detect_question_prompt(&response, 0).is_some() {
                            crate::flow::FLOW_ASKING
                        } else {
                            crate::flow::FLOW_DONE
                        };
                        worker_done.push((session_id.clone(), status, response.clone()));
                    }
                    if let Some(backup) = self.compacting_sessions.remove(&session_id) {
                        // AI 요약을 못 받으면 로컬 요약으로 압축하고 대기열을 이어 간다 (안드로이드와 같음)
                        let failed = result_error || response.trim().is_empty();
                        let summary = if failed { "" } else { response.as_str() };
                        if let Some(s) = self.find_session_mut(&session_id) {
                            if let Some(next) = s.apply_compaction(summary, &backup) {
                                next_queued.push((session_id.clone(), next));
                            }
                        }
                        if failed {
                            let text = format!("AI 요약을 받지 못해 로컬 요약으로 압축했습니다. {}", response.trim());
                            self.notice(&session_id, text.trim(), true);
                        }
                        save_sessions(&self.sessions);
                        continue;
                    }

                    // 압축 맥락은 전달에 성공한 뒤에만 비운다. 실패하면 다음 전송에 다시 실린다.
                    if !result_error {
                        if let Some(s) = self.find_session_mut(&session_id) {
                            s.pending_context.clear();
                        }
                    }

                    // [[WIKI: 검색어]] 자동 조회 처리
                    if self.settings.wiki_enabled {
                        if let Some(query) = extract_wiki_lookup_query(&response) {
                            let store = WikiStore::load(&self.settings.wiki_dir);
                            let lookup = store.build_lookup_result(&query);
                            if let Some(s) = self.find_session_mut(&session_id) {
                                if !cli_session_id.is_empty() {
                                    s.cli_session_id = cli_session_id;
                                }
                                s.messages.push(ChatMessage::new(
                                    MessageRole::System,
                                    format!("LLM Wiki 자동 조회: {}", query),
                                ));
                            }
                            save_sessions(&self.sessions);
                            next_queued.push((session_id, lookup));
                            continue;
                        }
                    }

                    if self.primary_session_id.as_deref() != Some(&session_id)
                        && self.secondary_session_id.as_deref() != Some(&session_id)
                    {
                        self.unread_done.insert(session_id.clone());
                    }
                    if !result_error {
                        self.notify_done(ctx, &session_id, &response);
                    }

                    if let Some(s) = self.find_session_mut(&session_id) {
                        if !cli_session_id.is_empty() {
                            s.cli_session_id = cli_session_id;
                        }
                        let mut msg = ChatMessage::new(MessageRole::Assistant, response);
                        msg.input_tokens = input_tokens;
                        msg.output_tokens = output_tokens;
                        msg.tool_logs = tool_logs;
                        msg.agent_name = if model.is_empty() {
                            "Claude Code".to_string()
                        } else {
                            model
                        };
                        s.messages.push(msg);

                        if !s.queued_prompts.is_empty() {
                            let next = s.queued_prompts.remove(0);
                            next_queued.push((session_id.clone(), next));
                        }
                    }
                    save_sessions(&self.sessions);
                    if !result_error {
                        self.maybe_auto_role(&session_id, ctx);
                    }
                }
                ClaudeEvent::Failed {
                    session_id,
                    error,
                    cancelled,
                } => {
                    self.cancel_handles.remove(&session_id);
                    self.status_lines.remove(&session_id);
                    self.streaming_texts.remove(&session_id);
                    let send_now = self.send_now.remove(&session_id);
                    // 압축 요청이 실패하면 로컬 요약으로 압축, 중지하면 압축하지 않는다.
                    if let Some(backup) = self.compacting_sessions.remove(&session_id) {
                        if !cancelled {
                            if let Some(s) = self.find_session_mut(&session_id) {
                                if let Some(next) = s.apply_compaction("", &backup) {
                                    next_queued.push((session_id.clone(), next));
                                }
                            }
                            self.notice(&session_id, &format!("AI 요약을 받지 못해 로컬 요약으로 압축했습니다. {}", error), true);
                            continue;
                        }
                    }
                    if self.swallow_failed.remove(&session_id) {
                        continue;
                    }
                    if self.folder_runs.get(&session_id).map(|r| r.awaiting_main()).unwrap_or(false) {
                        main_replies.push((session_id, Err(error), (0, 0)));
                        continue;
                    }
                    worker_done.push((
                        session_id.clone(),
                        if cancelled { crate::flow::FLOW_STOPPED } else { crate::flow::FLOW_FAILED },
                        error.clone(),
                    ));

                    if let Some(s) = self.find_session_mut(&session_id) {
                        let mut msg = ChatMessage::new(
                            MessageRole::System,
                            if cancelled {
                                "응답 생성을 중지했습니다.".to_string()
                            } else {
                                format!("오류: {}", error)
                            },
                        );
                        msg.is_error = !cancelled;
                        s.messages.push(msg);

                        if (!cancelled || send_now) && !s.queued_prompts.is_empty() {
                            let next = s.queued_prompts.remove(0);
                            next_queued.push((session_id.clone(), next));
                        }
                    }
                    save_sessions(&self.sessions);
                }
            }
        }

        for (sid, r, tokens) in main_replies {
            self.folder_main_reply(&sid, r, tokens, ctx);
        }
        for (sid, status, text) in worker_done {
            self.folder_worker_done(&sid, status, text, ctx);
        }
        for (sid, prompt) in next_queued {
            self.dispatch_prompt(&sid, prompt, ctx);
        }
    }

    /// 진행 중이면 끊고 이 글을 바로 보낸다 (원래 앱의 '바로 보내기').
    fn send_now_prompt(&mut self, session_id: &str, prompt: String, ctx: &egui::Context) {
        if self.folder_runs.contains_key(session_id) {
            // 폴더 오케는 이번 실행을 '대체됨'으로 닫고 바로 새 지시를 시작한다
            self.cancel_folder(session_id, crate::flow::REPLACED);
            return self.dispatch_prompt(session_id, prompt, ctx);
        }
        if !self.is_sending(session_id) {
            return self.dispatch_prompt(session_id, prompt, ctx);
        }
        if let Some(s) = self.find_session_mut(session_id) {
            s.queued_prompts.insert(0, prompt);
            save_sessions(&self.sessions);
        }
        self.send_now.insert(session_id.to_string());
        if let Some(h) = self.cancel_handles.get(session_id) {
            h.cancel();
        }
    }

    /// 대화가 끝나면 세션의 요청 흐름으로 짧은 역할명을 정한다 (안드로이드 maybeAutoAssignRole).
    /// 별도 Claude 대화로 묻고, 15초 안에 못 받으면 첫 요청 앞 14자를 쓴다.
    fn maybe_auto_role(&mut self, session_id: &str, ctx: &egui::Context) {
        if self.role_jobs.contains(session_id) {
            return;
        }
        let Some(s) = self.find_session(session_id) else {
            return;
        };
        if !s.needs_auto_role() {
            return;
        }
        let requests = role_requests(&s.messages);
        if requests.is_empty() {
            return;
        }
        let fallback = fallback_role(&requests);
        let req = ClaudeTurnRequest {
            session_id: session_id.to_string(),
            claude_bin: self.settings.claude_bin.clone(),
            prompt: role_prompt(&requests),
            cwd: s.effective_work_dir(&self.settings.default_work_dir),
            model: if s.selected_model.is_empty() {
                self.settings.default_model.clone()
            } else {
                s.selected_model.clone()
            },
            effort: String::new(),
            permission_mode: String::new(),
            skip_permissions: true,
            cli_session_id: String::new(),
            extra_system_prompt: String::new(),
        };
        self.role_jobs.insert(session_id.to_string());
        let tx = self.role_tx.clone();
        let ctx = ctx.clone();
        std::thread::spawn(move || {
            let cancel = CancelHandle::new();
            let timer = cancel.clone();
            std::thread::spawn(move || {
                std::thread::sleep(std::time::Duration::from_secs(15));
                timer.cancel();
            });
            let inferred = run_claude_blocking(&req, &cancel, |_, _| {})
                .ok()
                .filter(|r| !r.5.iter().any(|l| l == RESULT_ERROR_MARK))
                .map(|r| clean_role_reply(&r.0))
                .filter(|r| !r.is_empty());
            let _ = tx.send((req.session_id.clone(), inferred, fallback));
            ctx.request_repaint();
        });
    }

    fn notice(&mut self, session_id: &str, text: &str, is_error: bool) {
        if let Some(s) = self.find_session_mut(session_id) {
            let mut msg = ChatMessage::new(MessageRole::System, text.to_string());
            msg.is_error = is_error;
            s.messages.push(msg);
            save_sessions(&self.sessions);
        }
    }

    pub fn dispatch_prompt(&mut self, session_id: &str, raw_prompt: String, ctx: &egui::Context) {
        let prompt = raw_prompt.trim().to_string();
        if prompt.is_empty() {
            return;
        }

        // 로컬 슬래시 단축 명령 처리
        if prompt == "/clear" {
            if let Some(s) = self.find_session_mut(session_id) {
                s.messages.clear();
                s.subagent_runs.clear();
                save_sessions(&self.sessions);
            }
            return;
        }
        if prompt == "/cost" {
            if let Some(s) = self.find_session_mut(session_id) {
                let (i, o) = s.total_tokens();
                s.messages.push(ChatMessage::new(
                    MessageRole::System,
                    format!("현재 세션 누적 토큰 — 입력: {}, 출력: {}, 합계: {}", i, o, i + o),
                ));
                save_sessions(&self.sessions);
            }
            return;
        }
        if prompt == "/compact" {
            // 진행 중인 답이 요약으로 취급되지 않게, 작업 중에는 압축하지 않는다.
            if self.is_sending(session_id) {
                self.notice(session_id, "답변이 끝난 뒤에 /compact 를 실행해 주세요.", false);
                return;
            }
            let Some(s) = self.find_session(session_id) else {
                return;
            };
            // 요약할 이전 대화가 없으면 압축하지 않는다 (안드로이드와 같음: 대화 3개 이하)
            if s.messages.iter().filter(|m| m.role != MessageRole::System && !m.is_imported()).count() <= 3 {
                self.notice(session_id, "압축할 이전 대화가 부족합니다.", false);
                return;
            }
            // 압축은 말풍선을 지우므로 원문부터 저장하고, 저장하지 못하면 압축하지 않는다.
            match backup_transcript(&backup_dir(), &s.title, &s.messages) {
                Ok(path) => {
                    self.compacting_sessions
                        .insert(session_id.to_string(), path.to_string_lossy().to_string());
                }
                Err(e) => {
                    let text = format!("원문을 저장하지 못해 압축하지 않았습니다: {}", e);
                    self.notice(session_id, &text, true);
                    return;
                }
            }
            let compact_prompt = crate::model::COMPACT_PROMPT.to_string();
            return self.dispatch_prompt(session_id, compact_prompt, ctx);
        }

        // 이미 실행 중이면 대기열(Queue)에 보관
        if self.is_sending(session_id) {
            if let Some(s) = self.find_session_mut(session_id) {
                s.queued_prompts.push(prompt);
                save_sessions(&self.sessions);
            }
            return;
        }

        let compacting = self.compacting_sessions.contains_key(session_id);
        if !compacting && self.find_session(session_id).map(|s| s.is_folder_main).unwrap_or(false) {
            if self.start_folder_run(session_id, &prompt, ctx) {
                return;
            }
        }
        // 질문으로 멈춘 서브에 답하면 흐름 차트에서 다시 진행 중으로
        if let Some(main) = self.folder_main_of(session_id) {
            let now = crate::flow::now_ms();
            self.update_chart(&main, |c| c.resume_asking(session_id, now));
        }

        let settings = self.settings.clone();
        let Some(s) = self.find_session_mut(session_id) else {
            return;
        };

        // 첫 메시지면 제목 자동 설정
        if s.messages.is_empty() && (s.title == "새 대화" || s.title.trim().is_empty()) {
            s.title = prompt.lines().next().unwrap_or("새 대화").chars().take(28).collect();
        }
        s.messages.push(ChatMessage::new(MessageRole::User, prompt.clone()));
        let prompt = s.prompt_with_context(&prompt);

        let req = ClaudeTurnRequest {
            session_id: s.id.clone(),
            claude_bin: settings.claude_bin.clone(),
            prompt,
            cwd: s.effective_work_dir(&settings.default_work_dir),
            model: if s.selected_model.is_empty() {
                settings.default_model.clone()
            } else {
                s.selected_model.clone()
            },
            effort: if s.selected_effort.is_empty() {
                settings.default_effort.clone()
            } else {
                s.selected_effort.clone()
            },
            permission_mode: if s.permission_mode.is_empty() {
                settings.default_permission_mode.clone()
            } else {
                s.permission_mode.clone()
            },
            skip_permissions: s.skip_permissions,
            cli_session_id: s.cli_session_id.clone(),
            extra_system_prompt: system_prompt(&settings, compacting),
        };

        let is_orch = s.is_orchestration && !compacting;
        let max_rounds = s.max_delegation_rounds;
        let subs = s.effective_sub_agents();
        save_sessions(&self.sessions);

        let handle = if is_orch {
            spawn_orchestration_turn(
                req,
                subs,
                max_rounds,
                self.event_tx.clone(),
                self.sub_tx.clone(),
                ctx.clone(),
            )
        } else {
            spawn_claude_turn(req, self.event_tx.clone(), ctx.clone())
        };
        self.cancel_handles.insert(session_id.to_string(), handle);
    }

    pub fn execute_handoff(&mut self, ctx: &egui::Context) {
        let Some(src_id) = self.handoff_source_id.take() else {
            return;
        };
        let Some(src) = self.find_session(&src_id).cloned() else {
            return;
        };
        let payload = build_handoff_payload(
            &src.title,
            &src.messages,
            self.handoff_mode,
            &self.handoff_extra,
        );
        let imported = build_imported_preview_messages(&src.messages);

        let target_id = if let Some(tid) = self.handoff_target_id.clone() {
            if let Some(t) = self.find_session_mut(&tid) {
                t.messages.extend(imported);
                tid
            } else {
                return;
            }
        } else {
            let mut new_s = AgentSession::new(
                format!("{} (전달)", src.title),
                src.work_dir.clone(),
            );
            new_s.selected_model = src.selected_model.clone();
            new_s.selected_effort = src.selected_effort.clone();
            new_s.permission_mode = src.permission_mode.clone();
            new_s.messages = imported;
            let id = new_s.id.clone();
            new_s.skip_permissions = self.settings.default_skip_permissions;
            self.sessions.push(new_s);
            id
        };

        self.primary_session_id = Some(target_id.clone());
        self.handoff_extra.clear();
        save_sessions(&self.sessions);
        self.dispatch_prompt(&target_id, payload, ctx);
    }

    fn apply_actions(&mut self, actions: Vec<AppAction>, ctx: &egui::Context) {
        for act in actions {
            match act {
                AppAction::ToggleLayoutMode => {
                    // 창 크기를 강제로 줄이지 않고 레이아웃(펼침/닫힘)만 즉시 전환
                    self.settings.layout_mode = self.settings.layout_mode.toggle();
                    save_settings(&self.settings);
                }
                AppAction::CycleSplitMode => {
                    self.settings.split_mode = self.settings.split_mode.next();
                    if self.settings.split_mode != SplitMode::Single
                        && self.secondary_session_id.is_none()
                    {
                        self.secondary_session_id = self
                            .sessions
                            .iter()
                            .find(|s| Some(s.id.as_str()) != self.primary_session_id.as_deref())
                            .or_else(|| self.sessions.first())
                            .map(|s| s.id.clone());
                    }
                    save_settings(&self.settings);
                }
                AppAction::SelectSession {
                    session_id,
                    secondary,
                } => {
                    self.unread_done.remove(&session_id);
                    if secondary {
                        self.secondary_session_id = Some(session_id);
                    } else {
                        // 폴더 밖 세션을 고르면 펼친 폴더를 접는다
                        let key = self.find_session(&session_id).map(|s| s.group_folder_key()).unwrap_or_default();
                        if self.expanded_folder_key.as_deref().map(|k| k != key).unwrap_or(false) {
                            self.expanded_folder_key = None;
                        }
                        self.primary_session_id = Some(session_id);
                    }
                }
                AppAction::DeleteSession(sid) => {
                    self.pending_delete = Some(sid);
                }
                AppAction::SendNow { session_id, prompt } => {
                    self.send_now_prompt(&session_id, prompt, ctx);
                }
                AppAction::SendQueuedNow { session_id, index } => {
                    let queued = self.find_session_mut(&session_id).and_then(|s| {
                        (index < s.queued_prompts.len()).then(|| s.queued_prompts.remove(index))
                    });
                    if let Some(prompt) = queued {
                        self.send_now_prompt(&session_id, prompt, ctx);
                    }
                }
                AppAction::ConfirmDeleteSession(sid) => {
                    if self.folder_runs.contains_key(&sid) {
                        self.cancel_folder(&sid, crate::flow::CANCELLED);
                    }
                    if let Some(h) = self.cancel_handles.remove(&sid) {
                        h.cancel();
                    }
                    self.sessions.retain(|s| s.id != sid);
                    if self.sessions.is_empty() {
                        let mut fresh = AgentSession::new("새 대화", &self.settings.default_work_dir);
                        fresh.skip_permissions = self.settings.default_skip_permissions;
                        self.sessions.push(fresh);
                    }
                    if self.primary_session_id.as_deref() == Some(&sid) {
                        self.primary_session_id = self.sessions.first().map(|s| s.id.clone());
                    }
                    if self.secondary_session_id.as_deref() == Some(&sid) {
                        self.secondary_session_id = self.sessions.get(1).map(|s| s.id.clone());
                    }
                    save_sessions(&self.sessions);
                }
                AppAction::MoveSession { session_id, up } => {
                    if let Some(idx) = self.sessions.iter().position(|s| s.id == session_id) {
                        if up && idx > 0 {
                            self.sessions.swap(idx, idx - 1);
                            save_sessions(&self.sessions);
                        } else if !up && idx + 1 < self.sessions.len() {
                            self.sessions.swap(idx, idx + 1);
                            save_sessions(&self.sessions);
                        }
                    }
                }
                AppAction::SendPrompt { session_id, prompt } => {
                    self.dispatch_prompt(&session_id, prompt, ctx);
                }
                AppAction::ReorderDrag { from, to } => {
                    if reorder_by_drag(&mut self.sessions, &from, &to) {
                        save_sessions(&self.sessions);
                    }
                }
                AppAction::TogglePin(sid) => {
                    let next = self
                        .sessions
                        .iter()
                        .map(|s| s.pinned_order)
                        .max()
                        .unwrap_or(0)
                        .max(chrono::Utc::now().timestamp_millis() - 1)
                        + 1;
                    if let Some(s) = self.find_session_mut(&sid) {
                        s.pinned_order = if s.is_pinned() { 0 } else { next };
                        save_sessions(&self.sessions);
                    }
                }
                AppAction::OpenRoleDialog(sid) => {
                    self.role_draft = self.find_session(&sid).map(|s| s.role.clone()).unwrap_or_default();
                    self.role_session_id = Some(sid);
                }
                AppAction::OpenNewSessionInFolder(folder) => {
                    self.apply_actions(vec![AppAction::OpenNewSessionDialog], ctx);
                    self.new_work_dir = folder;
                }
                AppAction::StopSession(sid) => {
                    if self.find_session(&sid).map(|s| s.is_folder_main).unwrap_or(false) {
                        self.cancel_folder(&sid, crate::flow::CANCELLED);
                    } else if let Some(h) = self.cancel_handles.get(&sid) {
                        h.cancel();
                    }
                }
                AppAction::OpenFolderMain(key) => self.open_folder_main(&key),
                AppAction::DownloadFile { url, name } => {
                    // 이름에 확장자가 없으면 주소 끝 파일명을 쓴다
                    let last = url.split('?').next().unwrap_or("").rsplit('/').next().unwrap_or("").to_string();
                    let name = if name.contains('.') || last.is_empty() { name } else { last };
                    self.start_download(url, name, ctx);
                }
                AppAction::FolderRunNow(main) => {
                    if let Some(r) = self.folder_runs.get_mut(&main) {
                        r.run_now = true;
                    }
                    self.tick_folder_runs(ctx);
                }
                AppAction::FlowEdit { main_id, op } => {
                    let now = crate::flow::now_ms();
                    match op {
                        FlowOp::Rename(step, title) => self.update_chart(&main_id, |c| c.rename(&step, &title, now)),
                        FlowOp::Delete(step) => self.update_chart(&main_id, |c| c.delete(&step, now)),
                        FlowOp::Ack(step) => self.update_chart(&main_id, |c| c.clear_attention(&step, now)),
                        FlowOp::OpenStep(step) => {
                            self.flow_rename_draft = self
                                .find_session(&main_id)
                                .and_then(|s| s.flow_chart.as_ref())
                                .and_then(|c| c.step(&step).map(|x| x.title.clone()))
                                .unwrap_or_default();
                            self.flow_delete_confirm = 0;
                            self.flow_step_dialog = Some((main_id.clone(), step));
                        }
                        FlowOp::Zoom => self.flow_zoom = Some(main_id.clone()),
                        FlowOp::ToggleCollapse => {
                            if let Some(s) = self.find_session_mut(&main_id) {
                                s.flow_collapsed = !s.flow_collapsed;
                            }
                        }
                    }
                    save_sessions(&self.sessions);
                }
                AppAction::RetryLast(sid) => {
                    let last_user = self.find_session(&sid).and_then(|s| {
                        s.messages
                            .iter()
                            .rev()
                            .find(|m| m.role == MessageRole::User && !m.is_imported())
                            .map(|m| m.content.clone())
                    });
                    if let Some(prompt) = last_user {
                        self.dispatch_prompt(&sid, prompt, ctx);
                    }
                }
                AppAction::ClearMessages(sid) => {
                    if let Some(s) = self.find_session_mut(&sid) {
                        s.messages.clear();
                        s.subagent_runs.clear();
                        s.cli_session_id.clear();
                        s.pending_context.clear();
                        save_sessions(&self.sessions);
                    }
                }
                AppAction::RemoveQueued { session_id, index } => {
                    if let Some(s) = self.find_session_mut(&session_id) {
                        if index < s.queued_prompts.len() {
                            s.queued_prompts.remove(index);
                            save_sessions(&self.sessions);
                        }
                    }
                }
                AppAction::UpdateModel { session_id, model } => {
                    if let Some(s) = self.find_session_mut(&session_id) {
                        s.selected_model = model;
                        save_sessions(&self.sessions);
                    }
                }
                AppAction::UpdateEffort { session_id, effort } => {
                    if let Some(s) = self.find_session_mut(&session_id) {
                        s.selected_effort = effort;
                        save_sessions(&self.sessions);
                    }
                }
                AppAction::OpenNewSessionDialog => {
                    self.show_new_session = true;
                    self.new_use_worktree = false;
                    self.new_skip_permissions = self.settings.default_skip_permissions;
                    self.new_title.clear();
                    self.new_work_dir = self.settings.default_work_dir.clone();
                    self.existing_claude_sessions = crate::storage::scan_claude_sessions(30);
                }
                AppAction::OpenSettingsDialog => {
                    self.show_settings = true;
                }
                AppAction::OpenSearchDialog => {
                    self.show_search = true;
                }
                AppAction::OpenTokenDialog => {
                    self.show_tokens = true;
                }
                AppAction::OpenGitDialog(sid) => {
                    let dir = self
                        .find_session(&sid)
                        .map(|s| s.effective_work_dir(&self.settings.default_work_dir))
                        .unwrap_or_default();
                    self.git_status_cache = crate::git_ops::inspect_git_workspace(&dir);
                    self.git_feedback.clear();
                    self.load_git_panel(dir, ctx);
                    self.git_dialog_session_id = Some(sid);
                }
                AppAction::OpenHandoffDialog(sid) => {
                    self.handoff_source_id = Some(sid);
                    self.handoff_target_id = None;
                    self.handoff_extra.clear();
                }
                AppAction::OpenFilePicker {
                    target,
                    mode,
                    initial_path,
                } => {
                    self.file_picker = Some(FilePickerState::open(target, mode, &initial_path));
                }
                AppAction::OpenOrchEditor(sid) => {
                    self.orch_editor_session_id = Some(sid);
                }
                AppAction::OpenWikiDialog => {
                    self.wiki_store = WikiStore::load(&self.settings.wiki_dir);
                    self.show_wiki = true;
                }
                AppAction::OpenRenameDialog(sid) => {
                    self.rename_draft = self
                        .find_session(&sid)
                        .map(|s| s.title.clone())
                        .unwrap_or_default();
                    self.rename_dir = self
                        .find_session(&sid)
                        .map(|s| s.work_dir.clone())
                        .unwrap_or_default();
                    self.rename_session_id = Some(sid);
                }
            }
        }
    }

    pub fn create_new_session(&mut self) {
        let title = if self.new_title.trim().is_empty() {
            "새 대화".to_string()
        } else {
            self.new_title.trim().to_string()
        };
        let mut s = AgentSession::new(title, self.new_work_dir.trim());
        if self.new_use_worktree && !self.new_work_dir.trim().is_empty() {
            let root = dirs::home_dir().unwrap_or_default().join(".cache/mbta-worktrees");
            match create_session_worktree(&expand_tilde(self.new_work_dir.trim()), &s.title, &root) {
                Ok(path) => s.worktree_path = path,
                Err(e) => {
                    let mut msg = ChatMessage::new(
                        MessageRole::System,
                        format!("Worktree 를 만들지 못해 작업 폴더에서 시작합니다: {}", e),
                    );
                    msg.is_error = true;
                    s.messages.push(msg);
                }
            }
        }
        s.selected_model = self.settings.default_model.clone();
        s.selected_effort = self.settings.default_effort.clone();
        s.permission_mode = self.settings.default_permission_mode.clone();
        s.skip_permissions = self.new_skip_permissions;
        s.is_orchestration = self.new_is_orch;
        if self.new_is_orch {
            s.sub_agents = (1..=self.new_sub_count.clamp(1, 5))
                .map(|i| SubAgentConfig::new(format!("s{}", i), format!("서브 에이전트 {}", i)))
                .collect();
        }
        let id = s.id.clone();
        self.sessions.push(s);
        if self.active_pane_secondary && self.settings.split_mode != SplitMode::Single {
            self.secondary_session_id = Some(id);
        } else {
            self.primary_session_id = Some(id);
        }
        save_sessions(&self.sessions);
        self.show_new_session = false;
    }
}

impl eframe::App for MbtAApp {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        // 저장·읽기 문제 알림은 주 창의 대화에 한 번 적는다 (저장을 다시 부르지 않아 실패가 되풀이되지 않음)
        for n in crate::storage::take_notices() {
            eprintln!("{}", n);
            if let Some(id) = self.primary_session_id.clone() {
                if let Some(s) = self.find_session_mut(&id) {
                    let mut msg = ChatMessage::new(MessageRole::System, n.clone());
                    msg.is_error = true;
                    s.messages.push(msg);
                }
            }
        }
        // 서브 에이전트의 권한 요청은 진행 이벤트가 없으므로 실행 중에는 주기적으로 다시 그린다.
        if !self.cancel_handles.is_empty() {
            ctx.request_repaint_after(std::time::Duration::from_millis(300));
        }
        self.drain_events(ctx);
        self.tick_folder_runs(ctx);
        self.refresh_quota(ctx, false);
        handle_frameless_resize(ctx);

        // 전역 단축키: Ctrl+M (데스크톱↔모바일 전환), Ctrl+N (새 세션), Ctrl+F (통합 검색)
        let mut actions = Vec::new();
        ctx.input(|i| {
            if i.modifiers.ctrl && i.key_pressed(egui::Key::M) {
                actions.push(AppAction::ToggleLayoutMode);
            }
            if i.modifiers.ctrl && i.key_pressed(egui::Key::N) {
                actions.push(AppAction::OpenNewSessionDialog);
            }
            if i.modifiers.ctrl && i.key_pressed(egui::Key::F) {
                actions.push(AppAction::OpenSearchDialog);
            }
        });

        let palette = Palette::for_mode(self.settings.theme);

        // 0. UI 테마와 일체화된 커스텀 윈도우 타이틀바 (OS 기본 창 대체)
        egui::TopBottomPanel::top("custom_titlebar")
            .exact_height(30.0)
            .frame(
                egui::Frame::none()
                    .fill(palette.bg)
                    .inner_margin(egui::Margin::symmetric(10.0, 2.0)),
            )
            .show(ctx, |ui| {
                let titlebar_rect = ui.max_rect();
                ui.horizontal_centered(|ui| {
                    ui.spacing_mut().item_spacing.x = 6.0;
                    paint_app_icon(ui, self.app_icon.as_ref(), 18.0, 4.0);
                    ui.label(
                        egui::RichText::new("MbtA")
                            .size(12.0)
                            .strong()
                            .color(palette.text),
                    );

                    // 빈 공간 드래그로 창 이동, 더블클릭으로 최대화 토글
                    let drag_w = (ui.available_width() - 96.0).max(20.0);
                    let (drag_rect, drag_resp) = ui.allocate_exact_size(
                        egui::vec2(drag_w, 24.0),
                        egui::Sense::click_and_drag(),
                    );
                    let _ = (drag_rect, titlebar_rect);
                    if drag_resp.drag_started_by(egui::PointerButton::Primary) {
                        ctx.send_viewport_cmd(egui::ViewportCommand::StartDrag);
                    }
                    if drag_resp.double_clicked() {
                        let is_max = ctx.input(|i| i.viewport().maximized.unwrap_or(false));
                        ctx.send_viewport_cmd(egui::ViewportCommand::Maximized(!is_max));
                    }

                    // 우측 창 제어 버튼 (최소화 · 최대화 · 닫기)
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        ui.spacing_mut().item_spacing.x = 2.0;
                        if icon_button(
                            ui,
                            IconKind::Close,
                            24.0,
                            palette.text_muted,
                            egui::Color32::TRANSPARENT,
                            "닫기",
                        ) {
                            ctx.send_viewport_cmd(egui::ViewportCommand::Close);
                        }
                        if icon_button(
                            ui,
                            IconKind::Maximize,
                            24.0,
                            palette.text_muted,
                            egui::Color32::TRANSPARENT,
                            "최대화 / 복원",
                        ) {
                            let is_max = ctx.input(|i| i.viewport().maximized.unwrap_or(false));
                            ctx.send_viewport_cmd(egui::ViewportCommand::Maximized(!is_max));
                        }
                        if icon_button(
                            ui,
                            IconKind::Minimize,
                            24.0,
                            palette.text_muted,
                            egui::Color32::TRANSPARENT,
                            "최소화",
                        ) {
                            ctx.send_viewport_cmd(egui::ViewportCommand::Minimized(true));
                        }
                    });
                });
            });

        match self.settings.layout_mode {
            LayoutMode::Desktop => {
                // 펼침 모드: 좌측 사이드바 (MbtA LandscapeSidebar 224dp)
                egui::SidePanel::left("desktop_sidebar")
                    .resizable(true)
                    .default_width(224.0)
                    .min_width(196.0)
                    .max_width(340.0)
                    .frame(
                        egui::Frame::none()
                            .fill(palette.surface)
                            .inner_margin(egui::Margin::same(6.0)),
                    )
                    .show(ctx, |ui| {
                        sidebar::render_desktop_sidebar(self, ui, &palette, &mut actions);
                    });
            }
            LayoutMode::Mobile => {
                // 닫힘 모드: 상단 가로 탭 바 (MbtA 세로모드)
                egui::TopBottomPanel::top("mobile_topbar")
                    .frame(
                        egui::Frame::none()
                            .fill(palette.surface)
                            .inner_margin(egui::Margin::symmetric(8.0, 6.0)),
                    )
                    .show(ctx, |ui| {
                        topbar::render_mobile_topbar(self, ui, &palette, &mut actions);
                    });
            }
        }

        // 중앙 대화 영역 (단일 / 좌우 분할 / 상하 분할)
        egui::CentralPanel::default()
            .frame(
                egui::Frame::none()
                    .fill(palette.bg)
                    .inner_margin(egui::Margin::same(0.0)),
            )
            .show(ctx, |ui| {
                let show_model_controls = self.settings.layout_mode == LayoutMode::Mobile;
                let primary_id = self.primary_session_id.clone();
                let secondary_id = self.secondary_session_id.clone();

                match self.settings.split_mode {
                    SplitMode::Single => {
                        if let Some(pid) = primary_id {
                            pane::render_session_pane(
                                self,
                                ui,
                                &pid,
                                false,
                                show_model_controls,
                                &palette,
                                &mut actions,
                            );
                        }
                    }
                    SplitMode::SplitHorizontal => {
                        // 오직 중앙 세션 영역만 정확히 좌우 50:50 클리핑 분할
                        let full = ui.available_rect_before_wrap();
                        let mid_x = full.center().x;
                        let left_rect = egui::Rect::from_min_max(full.min, egui::pos2(mid_x - 1.0, full.max.y));
                        let right_rect = egui::Rect::from_min_max(egui::pos2(mid_x + 1.0, full.min.y), full.max);

                        ui.painter().line_segment(
                            [egui::pos2(mid_x, full.min.y), egui::pos2(mid_x, full.max.y)],
                            egui::Stroke::new(1.0, palette.outline.linear_multiply(0.6)),
                        );

                        ui.allocate_new_ui(egui::UiBuilder::new().max_rect(left_rect), |ui| {
                            ui.set_clip_rect(left_rect);
                            if let Some(pid) = primary_id {
                                pane::render_session_pane(
                                    self,
                                    ui,
                                    &pid,
                                    false,
                                    true,
                                    &palette,
                                    &mut actions,
                                );
                            }
                        });
                        ui.allocate_new_ui(egui::UiBuilder::new().max_rect(right_rect), |ui| {
                            ui.set_clip_rect(right_rect);
                            let sid = secondary_id.as_deref().unwrap_or("");
                            pane::render_session_pane(
                                self,
                                ui,
                                sid,
                                true,
                                true,
                                &palette,
                                &mut actions,
                            );
                        });
                    }
                    SplitMode::SplitVertical => {
                        // 오직 중앙 세션 영역만 정확히 상하 50:50 클리핑 분할
                        let full = ui.available_rect_before_wrap();
                        let mid_y = full.center().y;
                        let top_rect = egui::Rect::from_min_max(full.min, egui::pos2(full.max.x, mid_y - 1.0));
                        let bot_rect = egui::Rect::from_min_max(egui::pos2(full.min.x, mid_y + 1.0), full.max);

                        ui.painter().line_segment(
                            [egui::pos2(full.min.x, mid_y), egui::pos2(full.max.x, mid_y)],
                            egui::Stroke::new(1.0, palette.outline.linear_multiply(0.6)),
                        );

                        ui.allocate_new_ui(egui::UiBuilder::new().max_rect(top_rect), |ui| {
                            ui.set_clip_rect(top_rect);
                            if let Some(pid) = primary_id {
                                pane::render_session_pane(
                                    self,
                                    ui,
                                    &pid,
                                    false,
                                    true,
                                    &palette,
                                    &mut actions,
                                );
                            }
                        });
                        ui.allocate_new_ui(egui::UiBuilder::new().max_rect(bot_rect), |ui| {
                            ui.set_clip_rect(bot_rect);
                            let sid = secondary_id.as_deref().unwrap_or("");
                            pane::render_session_pane(
                                self,
                                ui,
                                sid,
                                true,
                                true,
                                &palette,
                                &mut actions,
                            );
                        });
                    }
                }
            });

        // 다이얼로그 렌더링
        let prev_theme = self.settings.theme;
        dialogs::render_all_dialogs(self, ctx, &palette, &mut actions);
        flow_panel::render_flow_windows(self, ctx, &palette, &mut actions);
        tools_ui::render_tool_windows(self, ctx, &palette);
        if self.settings.theme != prev_theme {
            apply_theme(ctx, self.settings.theme);
        }

        self.apply_actions(actions, ctx);
    }
}

/// 프레임리스 창(`with_decorations(false)`)에서 가장자리 6px 드래그로 8방향 크기 조절 지원
fn handle_frameless_resize(ctx: &egui::Context) {
    let screen = ctx.screen_rect();
    let Some(pos) = ctx.input(|i| i.pointer.hover_pos()) else {
        return;
    };
    let margin = 4.0;
    let left = pos.x <= screen.left() + margin;
    let right = pos.x >= screen.right() - margin;
    let top = pos.y <= screen.top() + margin;
    let bottom = pos.y >= screen.bottom() - margin;

    let (dir, cursor) = match (left, right, top, bottom) {
        (true, _, true, _) => (egui::ResizeDirection::NorthWest, egui::CursorIcon::ResizeNwSe),
        (_, true, true, _) => (egui::ResizeDirection::NorthEast, egui::CursorIcon::ResizeNeSw),
        (true, _, _, true) => (egui::ResizeDirection::SouthWest, egui::CursorIcon::ResizeNeSw),
        (_, true, _, true) => (egui::ResizeDirection::SouthEast, egui::CursorIcon::ResizeNwSe),
        (true, _, _, _) => (egui::ResizeDirection::West, egui::CursorIcon::ResizeHorizontal),
        (_, true, _, _) => (egui::ResizeDirection::East, egui::CursorIcon::ResizeHorizontal),
        (_, _, true, _) => (egui::ResizeDirection::North, egui::CursorIcon::ResizeVertical),
        (_, _, _, true) => (egui::ResizeDirection::South, egui::CursorIcon::ResizeVertical),
        _ => return,
    };

    ctx.set_cursor_icon(cursor);
    if ctx.input(|i| i.pointer.primary_pressed()) {
        ctx.send_viewport_cmd(egui::ViewportCommand::BeginResize(dir));
    }
}

pub const A2UI_GUIDE: &str = "[A2UI 안내] 폼·카드·비교·차트·설정이 유용할 때는 ```a2ui 코드 블록(v1.0 JSON: Column/Row/Card/Text/Button/TextField/CheckBox/Slider/ChoicePicker/Tabs/Image/Modal/VegaChart/AudioPlayer/Video 지원)으로 네이티브 UI를 제공하라.";

/// 사용자 추가 지시 + 위키 안내 + A2UI 안내. 압축 요약 요청에는 A2UI 를 권하지 않는다.
fn system_prompt(settings: &AppSettings, compacting: bool) -> String {
    let mut parts = vec![settings.extra_system_prompt.trim().to_string()];
    if settings.wiki_enabled && !settings.wiki_dir.trim().is_empty() {
        parts.push(build_wiki_system_prompt(&settings.wiki_dir));
    }
    if settings.a2ui_auto_prompt && !compacting {
        parts.push(A2UI_GUIDE.to_string());
    }
    parts.retain(|p| !p.is_empty());
    parts.join("\n\n")
}

#[cfg(test)]
mod prompt_tests {
    use super::*;

    #[test]
    fn a2ui_guide_follows_setting() {
        let mut settings = AppSettings::default();
        assert!(system_prompt(&settings, false).contains("[A2UI 안내]"));
        assert!(!system_prompt(&settings, true).contains("[A2UI 안내]"));
        settings.a2ui_auto_prompt = false;
        assert!(!system_prompt(&settings, false).contains("[A2UI 안내]"));
    }

    #[test]
    fn old_settings_get_android_defaults() {
        let old: AppSettings = serde_json::from_str("{}").expect("settings");
        assert!(old.a2ui_auto_prompt);
        assert!(!old.raw_view_enabled);
    }
}
