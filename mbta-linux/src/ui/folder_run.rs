//! 폴더 오케스트레이션 실행 (안드로이드 FolderOrchestrator 이식).
//! 폴더 메인창에 지시 → 메인 Claude 가 배분 JSON → 1초 뒤(또는 '바로 실행') 서브 세션들에 동시에 전송
//! → 모두 끝나면 메인이 취합. 상태는 UI 스레드에서 Claude 이벤트로 진행한다.
use super::MbtAApp;
use crate::claude::{spawn_claude_turn, ClaudeTurnRequest};
use crate::flow::*;
use crate::model::{folder_display_name, AgentSession, ChatMessage, MessageRole};
use crate::storage::save_sessions;
use eframe::egui;
use std::time::{Duration, Instant};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FolderPhase {
    Planning,
    Countdown,
    Running,
    Summarizing,
}

pub struct FolderRun {
    /// 진행 카드가 들어가는 메인 말풍선 id (흐름 차트의 실행 id 로도 씀)
    pub placeholder_id: String,
    pub prompt_text: String,
    pub phase: FolderPhase,
    pub view: FolderPlanView,
    pub deadline: Option<Instant>,
    pub run_now: bool,
    pub results: Vec<(FolderPlanItem, String)>,
    pub pending: Vec<String>,
    /// 질문으로 멈춰 답을 기다리는 서브 (답이 끝날 때까지 취합을 미룬다)
    pub asking: Vec<String>,
    /// 실패·정지로 끝난 서브 (라운드 전부 실패면 취합에서 원인만 요약)
    pub failed: Vec<String>,
    pub tokens: (u64, u64),
}

impl FolderRun {
    /// 메인 Claude 의 답(배분·취합)을 기다리는 중인지
    pub fn awaiting_main(&self) -> bool {
        matches!(self.phase, FolderPhase::Planning | FolderPhase::Summarizing)
    }
}


impl MbtAApp {
    /// 같은 폴더의 서브 세션들 (폴더 메인 제외)
    pub fn folder_workers(&self, main_id: &str) -> Vec<AgentSession> {
        let Some(main) = self.find_session(main_id) else { return Vec::new() };
        let key = main.group_folder_key();
        if key.is_empty() {
            return Vec::new();
        }
        self.sessions
            .iter()
            .filter(|s| !s.is_folder_main && s.id != main_id && s.group_folder_key() == key)
            .cloned()
            .collect()
    }

    /// 이 세션이 속한 폴더의 메인창 id
    pub fn folder_main_of(&self, session_id: &str) -> Option<String> {
        let s = self.find_session(session_id)?;
        let key = s.group_folder_key();
        if key.is_empty() || s.is_folder_main {
            return None;
        }
        self.sessions
            .iter()
            .find(|m| m.is_folder_main && m.group_folder_key() == key)
            .map(|m| m.id.clone())
    }

    /// 폴더를 누름: 메인창을 열며 펼침, 메인창에서 다시 누르면 접음 (없으면 만든다)
    pub fn open_folder_main(&mut self, folder_key: &str) {
        let existing = self
            .sessions
            .iter()
            .find(|s| s.is_folder_main && s.group_folder_key() == folder_key)
            .map(|s| s.id.clone());
        let main_id = match existing {
            Some(id) => id,
            None => {
                let mut s = AgentSession::new(format!("{} 메인창", folder_display_name(folder_key)), folder_key);
                s.is_folder_main = true;
                s.selected_model = self.settings.default_model.clone();
                s.selected_effort = self.settings.default_effort.clone();
                s.permission_mode = self.settings.default_permission_mode.clone();
                s.skip_permissions = self.settings.default_skip_permissions;
                let id = s.id.clone();
                self.sessions.push(s);
                save_sessions(&self.sessions);
                id
            }
        };
        let expanded = self.expanded_folder_key.as_deref() == Some(folder_key);
        if expanded && self.primary_session_id.as_deref() == Some(main_id.as_str()) {
            self.expanded_folder_key = None;
        } else {
            self.expanded_folder_key = Some(folder_key.to_string());
            self.unread_done.remove(&main_id);
            self.primary_session_id = Some(main_id);
        }
    }

    pub fn update_chart(&mut self, main_id: &str, f: impl FnOnce(&FlowChart) -> FlowChart) {
        if let Some(s) = self.find_session_mut(main_id) {
            let cur = s.flow_chart.clone().unwrap_or_default();
            let next = f(&cur);
            if next != cur {
                s.flow_chart = Some(next);
            }
        }
    }

    fn set_placeholder(&mut self, main_id: &str, pid: &str, content: String, is_error: bool) {
        let tokens = self.folder_runs.get(main_id).map(|r| r.tokens).unwrap_or((0, 0));
        if let Some(s) = self.find_session_mut(main_id) {
            if let Some(m) = s.messages.iter_mut().find(|m| m.id == pid) {
                m.content = content;
                m.is_error = is_error;
                m.input_tokens = tokens.0;
                m.output_tokens = tokens.1;
            }
        }
    }

    fn refresh_card(&mut self, main_id: &str, tail: &str) {
        let Some(run) = self.folder_runs.get(main_id) else { return };
        let (pid, text) = (run.placeholder_id.clone(), format!("{}\n\n{}", encode_plan(&run.view), tail));
        self.set_placeholder(main_id, &pid, text, false);
    }

    /// Claude 한 턴을 시작한다. [plain] 이면 A2UI 안내를 넣지 않는다 (JSON 답을 받을 때)
    pub fn spawn_turn(&mut self, session_id: &str, prompt: String, plain: bool, ctx: &egui::Context) {
        let settings = self.settings.clone();
        let Some(s) = self.find_session(session_id) else { return };
        let req = ClaudeTurnRequest {
            session_id: s.id.clone(),
            claude_bin: settings.claude_bin.clone(),
            prompt: s.prompt_with_context(&prompt),
            cwd: s.effective_work_dir(&settings.default_work_dir),
            model: if s.selected_model.is_empty() { settings.default_model.clone() } else { s.selected_model.clone() },
            effort: if s.selected_effort.is_empty() { settings.default_effort.clone() } else { s.selected_effort.clone() },
            permission_mode: if s.permission_mode.is_empty() {
                settings.default_permission_mode.clone()
            } else {
                s.permission_mode.clone()
            },
            skip_permissions: s.skip_permissions,
            cli_session_id: s.cli_session_id.clone(),
            extra_system_prompt: super::system_prompt(&settings, plain),
        };
        let handle = spawn_claude_turn(req, self.event_tx.clone(), ctx.clone());
        self.cancel_handles.insert(session_id.to_string(), handle);
    }

    /// 폴더 메인창의 지시를 시작. 서브가 없으면 false (일반 대화로 처리)
    pub fn start_folder_run(&mut self, main_id: &str, prompt: &str, ctx: &egui::Context) -> bool {
        let workers = self.folder_workers(main_id);
        if workers.is_empty() {
            return false;
        }
        let Some(main) = self.find_session(main_id).cloned() else { return false };
        let last_user = main.messages.iter().rposition(|m| m.role == MessageRole::User);
        let tail_stopped = last_user
            .map(|i| {
                main.messages[i..].iter().any(|m| {
                    m.content.contains(CANCELLED) || m.content.contains(REPLACED) || m.content.contains("응답 생성을 중지했습니다")
                })
            })
            .unwrap_or(false);
        let prompt_text = with_previous_notice(last_user.map(|i| main.messages[i].content.as_str()), tail_stopped, prompt);
        let default_model = self.settings.default_model.clone();
        let team = workers
            .iter()
            .map(|w| {
                let model = if !w.selected_model.is_empty() {
                    w.selected_model.clone()
                } else if !default_model.is_empty() {
                    default_model.clone()
                } else {
                    "Claude Code".to_string()
                };
                let role = if w.role.trim().is_empty() { "역할 미지정" } else { w.role.trim() };
                format!("- sessionId: \"{}\" | 이름: \"{}\" | 역할: \"{}\" | AI: \"{}\"", w.id, w.title, role, model)
            })
            .collect::<Vec<_>>()
            .join("\n");
        let work_dir = main.effective_work_dir(&self.settings.default_work_dir);
        let plan = plan_prompt(&work_dir, &team, &prompt_text, main.flow_chart.as_ref());

        let mut placeholder = ChatMessage::new(
            MessageRole::Assistant,
            format!("⏳ 폴더 팀원({}개)에게 작업을 배분하는 중...", workers.len()),
        );
        placeholder.agent_name = "Claude Code (폴더 메인창)".to_string();
        let pid = placeholder.id.clone();
        let now = now_ms();
        if let Some(s) = self.find_session_mut(main_id) {
            s.messages.push(ChatMessage::new(MessageRole::User, prompt.to_string()));
            s.messages.push(placeholder);
            if let Some(c) = &s.flow_chart {
                s.flow_chart = Some(c.clear_asking(now));
            }
        }
        save_sessions(&self.sessions);
        self.folder_runs.insert(
            main_id.to_string(),
            FolderRun {
                placeholder_id: pid,
                prompt_text,
                phase: FolderPhase::Planning,
                view: FolderPlanView { state: "countdown".into(), summary: String::new(), items: Vec::new() },
                deadline: None,
                run_now: false,
                results: Vec::new(),
                pending: Vec::new(),
                asking: Vec::new(),
                failed: Vec::new(),
                tokens: (0, 0),
            },
        );
        self.spawn_turn(main_id, plan, true, ctx);
        true
    }

    /// 메인 Claude 의 배분·취합 답
    pub fn folder_main_reply(&mut self, main_id: &str, result: Result<String, String>, tokens: (u64, u64), ctx: &egui::Context) {
        let Some(run) = self.folder_runs.get_mut(main_id) else { return };
        run.tokens.0 += tokens.0;
        run.tokens.1 += tokens.1;
        match run.phase {
            FolderPhase::Planning => match result {
                Err(e) => self.finish_folder(main_id, format!("❌ 배분 계획 실패: {}", e.trim()), true, ctx),
                Ok(raw) => {
                    let workers: Vec<(String, String, String)> = self
                        .folder_workers(main_id)
                        .into_iter()
                        .map(|w| (w.id, w.title, w.role))
                        .collect();
                    let parsed = parse_plan(&raw, &workers);
                    let patch = parse_flow_patch(&raw);
                    let now = now_ms();
                    if let Some(s) = self.find_session_mut(main_id) {
                        s.pending_context.clear();
                        if !patch.is_empty() {
                            let cur = s.flow_chart.clone().unwrap_or_default();
                            let next = cur.apply(&patch, now);
                            if next != cur {
                                s.prev_flow_chart = s.flow_chart.clone();
                                s.flow_chart = Some(next);
                            }
                        }
                    }
                    match parsed.filter(|p| !p.items.is_empty()) {
                        Some(p) => {
                            let summary = if p.summary.is_empty() { format!("{}개 세션에 작업 배분", p.items.len()) } else { p.summary };
                            if let Some(run) = self.folder_runs.get_mut(main_id) {
                                run.view = FolderPlanView { state: "countdown".into(), summary, items: p.items };
                                run.phase = FolderPhase::Countdown;
                                run.deadline = Some(Instant::now() + Duration::from_secs(1));
                            }
                            self.refresh_card(main_id, "⏳ 1초 뒤 자동 실행됩니다...");
                            save_sessions(&self.sessions);
                            ctx.request_repaint_after(Duration::from_millis(1050));
                        }
                        None => {
                            // 배분이 없으면 직접 답(차트만 바꾼 답은 요약)
                            let fallback = parse_plan(&raw, &workers);
                            let direct = fallback
                                .as_ref()
                                .map(|p| p.direct_answer.clone())
                                .filter(|d| !d.is_empty())
                                .or_else(|| fallback.as_ref().map(|p| p.summary.clone()).filter(|s| !s.is_empty() && !patch.is_empty()))
                                .unwrap_or_else(|| if raw.trim().is_empty() { "(응답 없음)".to_string() } else { raw.clone() });
                            self.finish_folder(main_id, direct, false, ctx);
                        }
                    }
                }
            },
            FolderPhase::Summarizing => {
                let mut view = run.view.clone();
                view.state = "done".into();
                let (body, is_err) = match result {
                    Ok(ans) if !ans.trim().is_empty() => (ans, false),
                    Ok(_) => ("작업이 완료되었습니다.".to_string(), false),
                    Err(e) => (format!("❌ 취합 오류: {}", e.trim()), true),
                };
                self.finish_folder(main_id, format!("{}\n\n{}", encode_plan(&view), body), is_err, ctx);
            }
            _ => {}
        }
    }

    /// 카운트다운이 끝났거나 '바로 실행'을 누른 실행을 시작
    pub fn tick_folder_runs(&mut self, ctx: &egui::Context) {
        let due: Vec<String> = self
            .folder_runs
            .iter()
            .filter(|(_, r)| r.phase == FolderPhase::Countdown && (r.run_now || r.deadline.map(|d| Instant::now() >= d).unwrap_or(true)))
            .map(|(k, _)| k.clone())
            .collect();
        for main in due {
            self.start_workers(&main, ctx);
        }
        if self.folder_runs.values().any(|r| r.phase == FolderPhase::Countdown) {
            ctx.request_repaint_after(Duration::from_millis(200));
        }
    }

    fn start_workers(&mut self, main_id: &str, ctx: &egui::Context) {
        let Some(run) = self.folder_runs.get_mut(main_id) else { return };
        run.phase = FolderPhase::Running;
        run.view.state = "running".into();
        for it in run.view.items.iter_mut() {
            it.status = "running".into();
        }
        let items = run.view.items.clone();
        let pid = run.placeholder_id.clone();
        self.refresh_card(main_id, "🔄 팀 세션이 작업 중입니다...");
        let now = now_ms();
        self.update_chart(main_id, |c| {
            items.iter().fold(c.clone(), |c, it| c.assign(&it.step_id, &it.session_id, &it.task, &pid, now))
        });
        for item in items {
            let Some(worker) = self.find_session(&item.session_id).cloned() else {
                self.record_item(main_id, &item.session_id, FLOW_FAILED, "error", "세션을 찾을 수 없습니다.".to_string());
                continue;
            };
            if self.is_sending(&worker.id) {
                // 사용자가 따로 쓰던 작업 등으로 이미 응답 중: 겹쳐 보내지 않고 메인 취합에 알림
                self.record_item(main_id, &worker.id, FLOW_FAILED, "error", WORKER_BUSY.to_string());
                continue;
            }
            let label = if item.role.is_empty() { worker.title.clone() } else { item.role.clone() };
            if let Some(w) = self.find_session_mut(&worker.id) {
                if !w.role_pinned_by_user && w.role.trim().is_empty() && !item.role.is_empty() {
                    w.role = item.role.chars().take(18).collect();
                }
                w.messages.push(ChatMessage::new(MessageRole::User, format!("[메인 배분 · {}]\n{}", label, item.task)));
            }
            self.spawn_turn(&worker.id, sub_instruction(&item.task), false, ctx);
            self.worker_runs.insert(worker.id.clone(), main_id.to_string());
            if let Some(run) = self.folder_runs.get_mut(main_id) {
                run.pending.push(worker.id.clone());
            }
        }
        save_sessions(&self.sessions);
        if self.folder_runs.get(main_id).map(|r| r.pending.is_empty()).unwrap_or(false) {
            self.summarize_folder(main_id, ctx);
        }
    }

    /// 메인창 진행 문구 (질문 답을 기다리는 서브가 있으면 그 사실을 보임)
    fn progress_line(&self, main_id: &str) -> String {
        let asking = self.folder_runs.get(main_id).map(|r| r.asking.len()).unwrap_or(0);
        if asking > 0 {
            format!("⏳ 서브 {}개가 질문 답을 기다리는 중입니다. 답이 모두 끝나면 한 번에 취합합니다.", asking)
        } else {
            "🔄 팀 세션이 작업 중입니다...".to_string()
        }
    }

    /// 서브 하나의 결과를 카드·차트에 적음 (질문 답 뒤의 결과는 같은 자리를 채움)
    fn record_item(&mut self, main_id: &str, worker_id: &str, flow_status: &str, plan_status: &str, text: String) {
        let Some(run) = self.folder_runs.get_mut(main_id) else { return };
        run.pending.retain(|w| w != worker_id);
        run.asking.retain(|w| w != worker_id);
        run.failed.retain(|w| w != worker_id);
        let Some(item) = run.view.items.iter_mut().find(|i| i.session_id == worker_id) else { return };
        item.status = plan_status.to_string();
        let item = item.clone();
        if flow_status == FLOW_ASKING {
            run.asking.push(worker_id.to_string());
        } else if flow_status == FLOW_FAILED || flow_status == FLOW_STOPPED {
            run.failed.push(worker_id.to_string());
        }
        match run.results.iter_mut().find(|slot| slot.0.session_id == worker_id) {
            Some(slot) => *slot = (item.clone(), text),
            None => run.results.push((item.clone(), text)),
        }
        let pid = run.placeholder_id.clone();
        let now = now_ms();
        self.update_chart(main_id, |c| c.finish(&item.step_id, worker_id, &pid, flow_status, now));
        let line = self.progress_line(main_id);
        self.refresh_card(main_id, &line);
    }

    /// 서브 세션의 턴이 끝남 (오케 실행 중이면 결과로, 아니면 차트의 진행 기록만 정리)
    pub fn folder_worker_done(&mut self, worker_id: &str, flow_status: &str, text: String, ctx: &egui::Context) {
        let Some(main_id) = self.worker_runs.remove(worker_id) else {
            // 질문에 답한 뒤의 턴이면 보류해 둔 결과를 채우고, 모두 끝났는지 본다
            if let Some(main) = self.folder_main_of(worker_id) {
                let now = now_ms();
                self.update_chart(&main, |c| c.settle_session(worker_id, flow_status, now));
                let waiting = self.folder_runs.get(&main).map(|r| r.asking.iter().any(|w| w == worker_id)).unwrap_or(false);
                if waiting {
                    let (flow, plan_status, body) = settle_outcome(flow_status, &text);
                    self.record_item(&main, worker_id, &flow, plan_status, body);
                    self.maybe_summarize(&main, ctx);
                }
                save_sessions(&self.sessions);
            }
            return;
        };
        let (flow, plan_status, body) = settle_outcome(flow_status, &text);
        self.record_item(&main_id, worker_id, &flow, plan_status, body);
        save_sessions(&self.sessions);
        self.maybe_summarize(&main_id, ctx);
    }

    /// 아직 도는 서브와 답을 기다리는 질문이 모두 없으면 취합
    fn maybe_summarize(&mut self, main_id: &str, ctx: &egui::Context) {
        let ready = self
            .folder_runs
            .get(main_id)
            .map(|r| r.phase == FolderPhase::Running && ready_to_summarize(r.pending.len(), r.asking.len()))
            .unwrap_or(false);
        if ready {
            self.summarize_folder(main_id, ctx);
        }
    }

    fn summarize_folder(&mut self, main_id: &str, ctx: &egui::Context) {
        let Some(run) = self.folder_runs.get_mut(main_id) else { return };
        let flags: Vec<bool> = run.results.iter().map(|(i, _)| run.failed.contains(&i.session_id)).collect();
        let all_failed = round_all_failed(&flags);
        run.phase = FolderPhase::Summarizing;
        let head = if all_failed {
            "아래는 팀 세션들이 모두 실패했거나 막힌 결과입니다. 다음 배분 없이 실패 원인을 요약하고, 사용자가 확인해야 할 것만 답하세요."
        } else {
            "아래는 팀 세션들이 각자 수행한 결과입니다. 사용자에게 최종 결과를 간결하게 종합 보고하세요."
        };
        let mut p = format!("{}\n\n원래 지시: {}\n\n", head, run.prompt_text);
        for (item, res) in &run.results {
            p.push_str(&format!("### {} ({})\n{}\n\n", item.title, item.role, res.chars().take(2500).collect::<String>()));
        }
        self.refresh_card(main_id, "⏳ 메인이 결과를 취합하는 중...");
        self.spawn_turn(main_id, p, false, ctx);
    }

    /// 실행을 끝내고 대기열의 다음 글을 보냄
    fn finish_folder(&mut self, main_id: &str, content: String, is_error: bool, ctx: &egui::Context) {
        let Some(pid) = self.folder_runs.get(main_id).map(|r| r.placeholder_id.clone()) else { return };
        if !is_error {
            self.notify_done(ctx, main_id, &extract_plan(&content).1);
        }
        self.set_placeholder(main_id, &pid, content, is_error);
        self.folder_runs.remove(main_id);
        if self.primary_session_id.as_deref() != Some(main_id) && self.secondary_session_id.as_deref() != Some(main_id) {
            self.unread_done.insert(main_id.to_string());
        }
        let next = self.find_session_mut(main_id).and_then(|s| (!s.queued_prompts.is_empty()).then(|| s.queued_prompts.remove(0)));
        save_sessions(&self.sessions);
        if let Some(next) = next {
            self.dispatch_prompt(main_id, next, ctx);
        }
    }

    /// 폴더 정지: 이번 오케 참여 서브와 차트에서 진행 중·질문 대기인 서브만 멈춤 (같은 폴더의 다른 세션은 그대로)
    pub fn cancel_folder(&mut self, main_id: &str, notice: &str) {
        let mut targets: Vec<String> = self.worker_runs.iter().filter(|(_, m)| m.as_str() == main_id).map(|(w, _)| w.clone()).collect();
        self.worker_runs.retain(|_, m| m.as_str() != main_id);
        if let Some(c) = self.find_session(main_id).and_then(|s| s.flow_chart.clone()) {
            for id in c.active_sessions() {
                if !targets.contains(&id) && id != main_id {
                    targets.push(id);
                }
            }
        }
        for w in &targets {
            if let Some(h) = self.cancel_handles.get(w) {
                h.cancel();
            }
        }
        if let Some(h) = self.cancel_handles.remove(main_id) {
            h.cancel();
            self.swallow_failed.insert(main_id.to_string());
            self.status_lines.remove(main_id);
            self.streaming_texts.remove(main_id);
        }
        let now = now_ms();
        if let Some(run) = self.folder_runs.remove(main_id) {
            let pid = run.placeholder_id.clone();
            if let Some(s) = self.find_session_mut(main_id) {
                if let Some(m) = s.messages.iter_mut().find(|m| m.id == pid) {
                    m.content = close_folder(&m.content, notice);
                }
            }
            self.update_chart(main_id, |c| c.stop_running(&pid, now));
        }
        if !targets.is_empty() {
            self.update_chart(main_id, |c| c.stop_sessions(&targets, now));
        }
        save_sessions(&self.sessions);
    }

    /// 폴더 메인창 입력창 위에 띄울 서브 질문: 차트에서 '질문 대기'이고 쉬고 있는 서브의 마지막 질문
    pub fn worker_question(&self, main_id: &str) -> Option<(String, String, String)> {
        let chart = self.find_session(main_id)?.flow_chart.as_ref()?;
        for sid in chart.asking_sessions() {
            if self.is_sending(&sid) {
                continue;
            }
            let Some(s) = self.find_session(&sid) else { continue };
            if let Some(m) = s.messages.last().filter(|m| m.role == MessageRole::Assistant) {
                if crate::quick_replies::detect_question_prompt(&m.content, 0).is_some() {
                    return Some((sid.clone(), s.title.clone(), m.id.clone()));
                }
            }
        }
        None
    }
}
