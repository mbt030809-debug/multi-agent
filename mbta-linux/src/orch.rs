use crate::claude::{run_claude_blocking, CancelHandle, ClaudeEvent, ClaudeTurnRequest, RESULT_ERROR_MARK};
use crate::model::{SubAgentConfig, SubagentRun};
use regex::Regex;
use serde::Deserialize;
use std::collections::HashSet;
use std::sync::mpsc;

pub const OPEN_MARKER: &str = "[[SUBAGENTS]]";
pub const CLOSE_MARKER: &str = "[[/SUBAGENTS]]";

#[derive(Debug, Clone, Deserialize)]
pub struct SubTask {
    pub id: String,
    pub task: String,
    #[serde(default)]
    pub output: String,
    #[serde(default)]
    pub after: Vec<String>,
    #[serde(default)]
    pub title: String,
}

#[derive(Debug, Clone)]
pub enum MainReply {
    Direct(String),
    Delegate { preface: String, tasks: Vec<SubTask> },
    Invalid { preface: String, reason: String },
}

pub fn parse_main_reply(text: &str, valid_ids: &HashSet<String>) -> MainReply {
    let re = Regex::new(r"(?is)\[\[SUBAGENTS\]\](.*?)\[\[/SUBAGENTS\]\]").unwrap();
    let legacy = Regex::new(r"(?is)<<SUBAGENTS>>(.*?)<</SUBAGENTS>>").unwrap();

    let found = re
        .captures_iter(text)
        .last()
        .or_else(|| legacy.captures_iter(text).last());

    let Some(caps) = found else {
        if text.contains(OPEN_MARKER) && text.contains("\"task\"") {
            let preface = text
                .split(OPEN_MARKER)
                .next()
                .unwrap_or("")
                .trim()
                .to_string();
            return MainReply::Invalid {
                preface,
                reason: format!("지침 블록이 닫히지 않았습니다. {} 로 끝내야 합니다.", CLOSE_MARKER),
            };
        }
        return MainReply::Direct(text.trim().to_string());
    };

    let full = caps.get(0).unwrap();
    let preface = text[..full.start()].trim().to_string();
    let body = caps.get(1).map(|m| m.as_str()).unwrap_or("");
    let (Some(start), Some(end)) = (body.find('['), body.rfind(']')) else {
        return MainReply::Invalid {
            preface,
            reason: "블록 안에 JSON 배열이 없습니다.".to_string(),
        };
    };
    if end <= start {
        return MainReply::Invalid {
            preface,
            reason: "JSON 배열 범위가 올바르지 않습니다.".to_string(),
        };
    }

    let tasks: Vec<SubTask> = match serde_json::from_str(&body[start..=end]) {
        Ok(t) => t,
        Err(e) => {
            return MainReply::Invalid {
                preface,
                reason: format!("JSON 형식 오류: {}", e),
            };
        }
    };

    if tasks.is_empty() {
        return MainReply::Invalid {
            preface,
            reason: "지침이 비어 있습니다.".to_string(),
        };
    }

    let mut seen = HashSet::new();
    for t in &tasks {
        if !valid_ids.contains(&t.id) {
            return MainReply::Invalid {
                preface,
                reason: format!("없는 서브 id '{}'", t.id),
            };
        }
        if t.task.trim().is_empty() {
            return MainReply::Invalid {
                preface,
                reason: format!("'{}' 의 task가 비어 있습니다.", t.id),
            };
        }
        if !seen.insert(t.id.clone()) {
            return MainReply::Invalid {
                preface,
                reason: "같은 서브 id는 한 번만 쓸 수 있습니다.".to_string(),
            };
        }
    }

    for t in &tasks {
        for dep in &t.after {
            if !seen.contains(dep) {
                return MainReply::Invalid {
                    preface,
                    reason: format!("'{}' 의 after에 없는 id '{}'", t.id, dep),
                };
            }
        }
    }

    if waves(&tasks).is_none() {
        return MainReply::Invalid {
            preface,
            reason: "after가 서로를 기다립니다(순환).".to_string(),
        };
    }

    MainReply::Delegate { preface, tasks }
}

/// after 의존성 순서대로 실행 묶음(wave)을 계산. 순환이면 None.
pub fn waves(tasks: &[SubTask]) -> Option<Vec<Vec<SubTask>>> {
    let mut done: HashSet<String> = HashSet::new();
    let mut rest: Vec<SubTask> = tasks.to_vec();
    let mut out: Vec<Vec<SubTask>> = Vec::new();

    while !rest.is_empty() {
        let (ready, pending): (Vec<SubTask>, Vec<SubTask>) = rest
            .into_iter()
            .partition(|t| t.after.iter().all(|dep| done.contains(dep)));
        if ready.is_empty() {
            return None;
        }
        for t in &ready {
            done.insert(t.id.clone());
        }
        out.push(ready);
        rest = pending;
    }

    Some(out)
}

pub fn parse_verdict(output: &str) -> (String, String) {
    let re = Regex::new(r"(?m)^\s*\[결과\]\s*(완료|막힘|실패)\s*[—:\-]*\s*(.*)$").unwrap();
    if let Some(caps) = re.captures_iter(output).last() {
        let verdict = caps.get(1).map(|m| m.as_str()).unwrap_or("").to_string();
        let summary = caps.get(2).map(|m| m.as_str().trim()).unwrap_or("").to_string();
        (verdict, summary)
    } else {
        (String::new(), String::new())
    }
}

pub fn build_conductor_system_prompt(subs: &[SubAgentConfig]) -> String {
    let list = subs
        .iter()
        .map(|s| format!("- id: `{}` / 역할: {}", s.id, if s.role.is_empty() { "범용" } else { &s.role }))
        .collect::<Vec<_>>()
        .join("\n");

    format!(
        r#"당신은 메인 오케스트레이션 지휘자입니다.
직접 답할 수 있으면 바로 답하고, 서브 에이전트에게 분담해야 하면 답변 끝에 아래 JSON 블록을 넣으세요:
{OPEN_MARKER}
[
  {{"id": "s1", "title": "작업 제목", "task": "구체적 지시", "after": []}}
]
{CLOSE_MARKER}

사용 가능한 서브 에이전트:
{list}

서브 결과가 보고되면 종합해 최종 답변을 작성하거나 필요 시 다음 라운드를 지시하세요."#
    )
}

/// 오케스트레이션 세션을 백그라운드 스레드에서 실행 (최대 max_rounds 라운드)
pub fn spawn_orchestration_turn(
    base_req: ClaudeTurnRequest,
    sub_agents: Vec<SubAgentConfig>,
    max_rounds: usize,
    tx: mpsc::Sender<ClaudeEvent>,
    sub_tx: mpsc::Sender<(String, Vec<SubagentRun>)>,
    ctx: egui::Context,
) -> CancelHandle {
    let cancel = CancelHandle::new();
    let cancel_bg = cancel.clone();

    std::thread::spawn(move || {
        let session_id = base_req.session_id.clone();
        let _ = tx.send(ClaudeEvent::Started {
            session_id: session_id.clone(),
        });
        ctx.request_repaint();

        let valid_ids: HashSet<String> = sub_agents.iter().map(|s| s.id.clone()).collect();
        let orch_sys = build_conductor_system_prompt(&sub_agents);

        let mut main_req = base_req.clone();
        if main_req.extra_system_prompt.trim().is_empty() {
            main_req.extra_system_prompt = orch_sys;
        } else {
            main_req.extra_system_prompt = format!("{}\n\n{}", main_req.extra_system_prompt, orch_sys);
        }

        let mut total_in = 0u64;
        let mut total_out = 0u64;
        let mut last_model = String::new();
        let mut all_runs: Vec<SubagentRun> = Vec::new();

        for round in 0..=max_rounds {
            if cancel_bg.is_cancelled() {
                let _ = tx.send(ClaudeEvent::Failed {
                    session_id,
                    error: "사용자에 의해 중지되었습니다.".to_string(),
                    cancelled: true,
                });
                ctx.request_repaint();
                return;
            }

            let sid_prog = session_id.clone();
            let tx_prog = tx.clone();
            let ctx_prog = ctx.clone();

            let res = run_claude_blocking(&main_req, &cancel_bg, |status, partial| {
                let _ = tx_prog.send(ClaudeEvent::Progress {
                    session_id: sid_prog.clone(),
                    status_line: format!("[오케스트레이션 {}라운드] {}", round + 1, status),
                    partial_text: partial.map(|s| s.to_string()),
                });
                ctx_prog.request_repaint();
            });

            let (resp, new_sid, inp, out, served_model, round_logs) = match res {
                Ok(v) => v,
                Err(e) => {
                    let _ = tx.send(ClaudeEvent::Failed {
                        session_id,
                        error: e,
                        cancelled: cancel_bg.is_cancelled(),
                    });
                    ctx.request_repaint();
                    return;
                }
            };
            // 오류 응답 표시는 넘겨야 압축 맥락이 '전달됨'으로 처리되지 않는다.
            let error_logs: Vec<String> = round_logs.into_iter().filter(|l| l == RESULT_ERROR_MARK).collect();

            total_in += inp;
            total_out += out;
            if !new_sid.is_empty() {
                main_req.cli_session_id = new_sid;
            }
            if !served_model.is_empty() {
                last_model = served_model;
            }

            match parse_main_reply(&resp, &valid_ids) {
                MainReply::Direct(final_text) => {
                    let _ = tx.send(ClaudeEvent::Finished {
                        session_id,
                        response: final_text,
                        cli_session_id: main_req.cli_session_id,
                        input_tokens: total_in,
                        output_tokens: total_out,
                        model: last_model,
                        tool_logs: error_logs,
                    });
                    ctx.request_repaint();
                    return;
                }
                MainReply::Invalid { reason, .. } if round < max_rounds => {
                    main_req.prompt = format!(
                        "지침 블록 형식 오류가 있습니다: {}\n올바른 형식으로 다시 작성하거나 직접 답변해 주세요.",
                        reason
                    );
                }
                MainReply::Invalid { .. } => {
                    let _ = tx.send(ClaudeEvent::Finished {
                        session_id,
                        response: resp,
                        cli_session_id: main_req.cli_session_id,
                        input_tokens: total_in,
                        output_tokens: total_out,
                        model: last_model,
                        tool_logs: Vec::new(),
                    });
                    ctx.request_repaint();
                    return;
                }
                MainReply::Delegate { tasks, .. } if round < max_rounds => {
                    let mut report = String::from("[서브 에이전트 실행 결과 보고]\n\n");
                    if let Some(wave_list) = waves(&tasks) {
                        for wave in wave_list {
                            for task in wave {
                                let sub_cfg = sub_agents.iter().find(|s| s.id == task.id);
                                let run_id = uuid::Uuid::new_v4().to_string();
                                let label = if task.title.is_empty() {
                                    task.id.clone()
                                } else {
                                    format!("{} · {}", task.id, task.title)
                                };
                                let run = SubagentRun {
                                    id: run_id.clone(),
                                    sub_id: task.id.clone(),
                                    label: label.clone(),
                                    prompt: task.task.clone(),
                                    model: sub_cfg.map(|s| s.model.clone()).unwrap_or_default(),
                                    status: "running".to_string(),
                                    output: String::new(),
                                    verdict: String::new(),
                                    summary: String::new(),
                                    started_at: chrono::Utc::now().timestamp_millis(),
                                    finished_at: 0,
                                };
                                all_runs.push(run);
                                let _ = sub_tx.send((session_id.clone(), all_runs.clone()));
                                let _ = tx.send(ClaudeEvent::Progress {
                                    session_id: session_id.clone(),
                                    status_line: format!("서브 실행 중: {}", label),
                                    partial_text: None,
                                });
                                ctx.request_repaint();

                                let sub_req = ClaudeTurnRequest {
                                    session_id: format!("{}:{}", session_id, task.id),
                                    claude_bin: base_req.claude_bin.clone(),
                                    prompt: format!(
                                        "{}\n\n작업이 끝나면 마지막 줄에 `[결과] 완료|막힘|실패 — 한 줄 요약`을 적어 주세요.",
                                        task.task
                                    ),
                                    cwd: base_req.cwd.clone(),
                                    model: sub_cfg
                                        .map(|s| s.model.clone())
                                        .filter(|m| !m.is_empty())
                                        .unwrap_or_else(|| base_req.model.clone()),
                                    effort: sub_cfg
                                        .map(|s| s.effort.clone())
                                        .filter(|e| !e.is_empty())
                                        .unwrap_or_else(|| base_req.effort.clone()),
                                    permission_mode: base_req.permission_mode.clone(),
                                    skip_permissions: base_req.skip_permissions,
                                    cli_session_id: String::new(),
                                    extra_system_prompt: sub_cfg
                                        .map(|s| s.role.clone())
                                        .unwrap_or_default(),
                                };

                                let sub_res = run_claude_blocking(&sub_req, &cancel_bg, |_, _| {});
                                if let Some(last) = all_runs.iter_mut().find(|r| r.id == run_id) {
                                    last.finished_at = chrono::Utc::now().timestamp_millis();
                                    match sub_res {
                                        Ok((sub_out, _, s_in, s_out, _, _)) => {
                                            total_in += s_in;
                                            total_out += s_out;
                                            let (verdict, summary) = parse_verdict(&sub_out);
                                            last.status = if verdict == "실패" { "error" } else { "done" }.to_string();
                                            last.verdict = verdict;
                                            last.summary = summary;
                                            last.output = sub_out.clone();
                                            let clipped: String = sub_out.chars().take(6000).collect();
                                            report.push_str(&format!("### {}\n{}\n\n", label, clipped));
                                        }
                                        Err(err) => {
                                            last.status = "error".to_string();
                                            last.output = err.clone();
                                            report.push_str(&format!("### {} (실패)\n{}\n\n", label, err));
                                        }
                                    }
                                }
                                let _ = sub_tx.send((session_id.clone(), all_runs.clone()));
                                ctx.request_repaint();
                            }
                        }
                    }
                    main_req.prompt = report;
                }
                MainReply::Delegate { .. } => {
                    let _ = tx.send(ClaudeEvent::Finished {
                        session_id,
                        response: resp,
                        cli_session_id: main_req.cli_session_id,
                        input_tokens: total_in,
                        output_tokens: total_out,
                        model: last_model,
                        tool_logs: Vec::new(),
                    });
                    ctx.request_repaint();
                    return;
                }
            }
        }
    });

    cancel
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_delegate_and_computes_waves() {
        let text = "계획입니다.\n[[SUBAGENTS]]\n[{\"id\":\"s1\",\"task\":\"분석\"},{\"id\":\"s2\",\"task\":\"구현\",\"after\":[\"s1\"]}]\n[[/SUBAGENTS]]";
        let valid: HashSet<String> = ["s1", "s2"].iter().map(|s| s.to_string()).collect();
        match parse_main_reply(text, &valid) {
            MainReply::Delegate { preface, tasks } => {
                assert_eq!(preface, "계획입니다.");
                let w = waves(&tasks).expect("acyclic");
                assert_eq!(w.len(), 2);
                assert_eq!(w[0][0].id, "s1");
                assert_eq!(w[1][0].id, "s2");
            }
            other => panic!("expected delegate, got {:?}", other),
        }
    }

    #[test]
    fn detects_cycle_in_after() {
        let text = "[[SUBAGENTS]][{\"id\":\"s1\",\"task\":\"a\",\"after\":[\"s2\"]},{\"id\":\"s2\",\"task\":\"b\",\"after\":[\"s1\"]}][[/SUBAGENTS]]";
        let valid: HashSet<String> = ["s1", "s2"].iter().map(|s| s.to_string()).collect();
        assert!(matches!(parse_main_reply(text, &valid), MainReply::Invalid { .. }));
    }

    #[test]
    fn parses_verdict_line() {
        let out = "작업 끝\n[결과] 완료 — 테스트 통과";
        let (v, s) = parse_verdict(out);
        assert_eq!(v, "완료");
        assert_eq!(s, "테스트 통과");
    }
}
