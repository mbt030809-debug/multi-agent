use crate::model::{
    folder_display_name, MessageRole, CLAUDE_MODELS, EFFORT_LEVELS, SLASH_COMMANDS,
};
use crate::quick_replies::{detect_question_prompt, strip_ask_markers, toggle_choice};
use crate::theme::Palette;
use crate::ui::{AppAction, MbtAApp, PaneUiState};
use egui::{Color32, RichText, Rounding, Stroke, Ui};

#[allow(clippy::too_many_arguments)]
pub fn render_session_pane(
    app: &mut MbtAApp,
    ui: &mut Ui,
    session_id: &str,
    is_secondary: bool,
    show_model_controls: bool,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    let Some(session) = app.find_session(session_id).cloned() else {
        ui.centered_and_justified(|ui| {
            ui.label("세션을 선택하거나 새 세션을 만들어 주세요.");
        });
        return;
    };

    let sending = app.is_sending(session_id);
    let status_line = app.status_lines.get(session_id).cloned();
    let streaming_text = app.streaming_texts.get(session_id).cloned();
    let cli_err = app.claude_cli_status.as_ref().err().cloned();

    let mut pane_state = app
        .pane_states
        .get(session_id)
        .cloned()
        .unwrap_or_default();

    egui::Frame::none()
        .fill(palette.bg)
        .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.5)))
        .rounding(Rounding::same(8.0))
        .inner_margin(egui::Margin::same(8.0))
        .show(ui, |ui| {
            // 1. 세션 헤더
            ui.horizontal(|ui| {
                if ui
                    .selectable_label(
                        app.active_pane_secondary == is_secondary,
                        RichText::new(&session.title).strong().size(14.0),
                    )
                    .clicked()
                {
                    app.active_pane_secondary = is_secondary;
                }

                let work_dir = session.effective_work_dir(&app.settings.default_work_dir);
                if !work_dir.is_empty() {
                    ui.label(
                        RichText::new(format!("📁 {}", folder_display_name(&work_dir)))
                            .size(11.5)
                            .color(palette.text_muted),
                    )
                    .on_hover_text(&work_dir);
                }
                if session.is_orchestration {
                    ui.label(
                        RichText::new("◈ 오케")
                            .size(11.0)
                            .color(palette.secondary),
                    );
                }
                if !session.cli_session_id.is_empty() {
                    ui.label(
                        RichText::new("● 연결됨")
                            .size(11.0)
                            .color(palette.success),
                    )
                    .on_hover_text(format!("Claude session_id: {}", session.cli_session_id));
                }

                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui.small_button("초기화").on_hover_text("대화 기록 지우기").clicked() {
                        actions.push(AppAction::ClearMessages(session_id.to_string()));
                    }
                    if ui.small_button("재시도").on_hover_text("마지막 질문 다시 보내기").clicked() {
                        actions.push(AppAction::RetryLast(session_id.to_string()));
                    }
                    if ui.small_button("전달").on_hover_text("세션 전달 (Handoff)").clicked() {
                        actions.push(AppAction::OpenHandoffDialog(session_id.to_string()));
                    }
                    if ui.small_button("Git").on_hover_text("Git 상태 및 워크트리").clicked() {
                        actions.push(AppAction::OpenGitDialog(session_id.to_string()));
                    }
                });
            });

            // 모바일 모드 또는 분할 모드일 때 모델/effort 선택 표시
            if show_model_controls {
                ui.horizontal(|ui| {
                    let current_model = CLAUDE_MODELS
                        .iter()
                        .find(|(id, _)| *id == session.selected_model)
                        .map(|(_, l)| *l)
                        .unwrap_or("기본값");
                    egui::ComboBox::from_id_salt(format!("pane_model_{}", session_id))
                        .width(150.0)
                        .selected_text(RichText::new(current_model).size(11.5))
                        .show_ui(ui, |ui| {
                            for (id, label) in CLAUDE_MODELS {
                                if ui
                                    .selectable_label(session.selected_model == *id, *label)
                                    .clicked()
                                {
                                    actions.push(AppAction::UpdateModel {
                                        session_id: session_id.to_string(),
                                        model: (*id).to_string(),
                                    });
                                }
                            }
                        });

                    for (id, label) in EFFORT_LEVELS {
                        let sel = session.selected_effort == *id;
                        if ui
                            .selectable_label(sel, RichText::new(*label).size(11.0))
                            .clicked()
                        {
                            actions.push(AppAction::UpdateEffort {
                                session_id: session_id.to_string(),
                                effort: (*id).to_string(),
                            });
                        }
                    }
                });
            }

            ui.separator();

            // 2. 오케스트레이션 서브 실행 현황 카드 (있을 때만)
            if !session.subagent_runs.is_empty() {
                egui::Frame::none()
                    .fill(palette.surface)
                    .stroke(Stroke::new(1.0, palette.secondary.linear_multiply(0.5)))
                    .rounding(Rounding::same(6.0))
                    .inner_margin(egui::Margin::same(6.0))
                    .show(ui, |ui| {
                        ui.horizontal_wrapped(|ui| {
                            ui.label(
                                RichText::new("◈ 서브 에이전트:")
                                    .size(11.5)
                                    .strong()
                                    .color(palette.secondary),
                            );
                            for run in &session.subagent_runs {
                                let (icon, col) = match run.status.as_str() {
                                    "done" => ("✓", palette.success),
                                    "error" => ("✗", palette.danger),
                                    "running" => ("⏳", palette.warning),
                                    _ => ("○", palette.text_muted),
                                };
                                ui.label(
                                    RichText::new(format!("{} {}", icon, run.label))
                                        .size(11.5)
                                        .color(col),
                                )
                                .on_hover_text(if run.summary.is_empty() {
                                    &run.prompt
                                } else {
                                    &run.summary
                                });
                            }
                        });
                    });
                ui.add_space(4.0);
            }

            // 하단 예약 높이 계산 (질문창 + 대기열 + 입력창)
            let last_assistant = session
                .messages
                .iter()
                .rev()
                .find(|m| m.role == MessageRole::Assistant && !m.is_imported());

            let active_question = last_assistant.and_then(|m| {
                let q = detect_question_prompt(&m.content, pane_state.ask_step)?;
                if pane_state.dismissed_questions.contains(&q.dismiss_key(&m.id)) {
                    None
                } else {
                    Some((m.id.clone(), q))
                }
            });

            let mut bottom_reserve = 92.0;
            if active_question.is_some() {
                bottom_reserve += 130.0;
            }
            if !session.queued_prompts.is_empty() {
                bottom_reserve += 36.0;
            }
            if status_line.is_some() || cli_err.is_some() {
                bottom_reserve += 28.0;
            }

            // 3. 대화 메시지 목록
            let msg_area_h = (ui.available_height() - bottom_reserve).max(120.0);
            egui::ScrollArea::vertical()
                .id_salt(format!("chat_scroll_{}_{}", session_id, is_secondary))
                .max_height(msg_area_h)
                .stick_to_bottom(true)
                .show(ui, |ui| {
                    ui.set_min_width(ui.available_width());
                    if session.messages.is_empty() && streaming_text.is_none() {
                        ui.add_space(32.0);
                        ui.vertical_centered(|ui| {
                            ui.label(
                                RichText::new("Claude Code 세션이 준비되었습니다.")
                                    .size(14.0)
                                    .color(palette.text_muted),
                            );
                            ui.label(
                                RichText::new("메시지를 보내면 자동으로 claude CLI가 실행됩니다.")
                                    .size(12.0)
                                    .color(palette.text_muted),
                            );
                        });
                    }

                    for msg in &session.messages {
                        render_message_bubble(ui, msg, palette);
                        ui.add_space(6.0);
                    }

                    if let Some(partial) = &streaming_text {
                        let tmp = crate::model::ChatMessage {
                            id: "streaming".to_string(),
                            role: MessageRole::Assistant,
                            content: partial.clone(),
                            timestamp: 0,
                            input_tokens: 0,
                            output_tokens: 0,
                            agent_name: "Claude Code (생성 중...)".to_string(),
                            is_error: false,
                        };
                        render_message_bubble(ui, &tmp, palette);
                    }
                });

            ui.add_space(4.0);

            // 4. NoticeBar (Claude CLI 미설치 / 진행 중 상태)
            if let Some(err) = cli_err {
                render_notice_bar(ui, &format!("⚠ {}", err), palette.danger, palette.surface);
            } else if let Some(status) = status_line {
                render_notice_bar(ui, &format!("⏳ {}", status), palette.warning, palette.surface);
            }

            // 5. 질문창 (QuickReplies 패널)
            if let Some((msg_id, q)) = active_question {
                render_question_panel(
                    ui,
                    session_id,
                    &msg_id,
                    &q,
                    &mut pane_state,
                    palette,
                    actions,
                );
                ui.add_space(4.0);
            }

            // 6. 대기열(Queue) 표시
            if !session.queued_prompts.is_empty() {
                ui.horizontal_wrapped(|ui| {
                    ui.label(
                        RichText::new(format!("대기열 ({}):", session.queued_prompts.len()))
                            .size(11.5)
                            .color(palette.warning),
                    );
                    for (idx, qp) in session.queued_prompts.iter().enumerate() {
                        let preview: String = qp.chars().take(24).collect();
                        if ui
                            .small_button(format!("{} ×", preview))
                            .on_hover_text("대기열에서 제거")
                            .clicked()
                        {
                            actions.push(AppAction::RemoveQueued {
                                session_id: session_id.to_string(),
                                index: idx,
                            });
                        }
                    }
                });
                ui.add_space(4.0);
            }

            // 7. 슬래시 명령 팝업
            if pane_state.input.starts_with('/') && pane_state.input.len() <= 16 {
                ui.horizontal_wrapped(|ui| {
                    for (cmd, desc) in SLASH_COMMANDS {
                        if cmd.starts_with(pane_state.input.trim()) {
                            if ui
                                .small_button(format!("{} — {}", cmd, desc))
                                .clicked()
                            {
                                pane_state.input = format!("{} ", cmd);
                            }
                        }
                    }
                });
            }

            // 8. 입력창 + 전송/중지 버튼
            ui.horizontal(|ui| {
                let input_w = (ui.available_width() - 84.0).max(120.0);
                let resp = ui.add_sized(
                    [input_w, 56.0],
                    egui::TextEdit::multiline(&mut pane_state.input)
                        .hint_text("메시지 입력 (Enter 전송, Shift+Enter 줄바꿈, / 명령)")
                        .desired_rows(2),
                );

                let enter_send = resp.has_focus()
                    && ui.input(|i| i.key_pressed(egui::Key::Enter) && !i.modifiers.shift);
                if enter_send {
                    let trimmed = pane_state.input.trim().to_string();
                    if !trimmed.is_empty() {
                        pane_state.input.clear();
                        actions.push(AppAction::SendPrompt {
                            session_id: session_id.to_string(),
                            prompt: trimmed,
                        });
                    }
                }

                ui.vertical(|ui| {
                    let send_label = if sending { "대기열+" } else { "전송" };
                    if ui
                        .add_sized([74.0, 26.0], egui::Button::new(send_label))
                        .clicked()
                    {
                        let trimmed = pane_state.input.trim().to_string();
                        if !trimmed.is_empty() {
                            pane_state.input.clear();
                            actions.push(AppAction::SendPrompt {
                                session_id: session_id.to_string(),
                                prompt: trimmed,
                            });
                        }
                    }
                    if sending {
                        if ui
                            .add_sized(
                                [74.0, 26.0],
                                egui::Button::new(
                                    RichText::new("■ 중지").color(palette.danger),
                                ),
                            )
                            .clicked()
                        {
                            actions.push(AppAction::StopSession(session_id.to_string()));
                        }
                    }
                });
            });
        });

    app.pane_states.insert(session_id.to_string(), pane_state);
}

fn render_notice_bar(ui: &mut Ui, text: &str, text_color: Color32, bg: Color32) {
    egui::Frame::none()
        .fill(bg)
        .stroke(Stroke::new(1.0, text_color.linear_multiply(0.5)))
        .rounding(Rounding::same(6.0))
        .inner_margin(egui::Margin::symmetric(8.0, 4.0))
        .show(ui, |ui| {
            ui.set_min_width(ui.available_width());
            ui.label(RichText::new(text).size(12.0).color(text_color));
        });
    ui.add_space(4.0);
}

fn render_message_bubble(ui: &mut Ui, msg: &crate::model::ChatMessage, palette: &Palette) {
    let (bg, border, role_label, role_color) = match msg.role {
        MessageRole::User => (
            palette.user_bubble,
            palette.primary.linear_multiply(0.5),
            if msg.is_imported() {
                "사용자 (전달됨)"
            } else {
                "사용자"
            },
            palette.primary,
        ),
        MessageRole::Assistant => (
            palette.assistant_bubble,
            palette.outline,
            if msg.agent_name.is_empty() {
                "Claude Code"
            } else {
                &msg.agent_name
            },
            palette.secondary,
        ),
        MessageRole::System => (
            palette.surface_variant,
            if msg.is_error {
                palette.danger
            } else {
                palette.outline
            },
            "시스템",
            if msg.is_error {
                palette.danger
            } else {
                palette.text_muted
            },
        ),
    };

    let clean_text = strip_ask_markers(&msg.content);

    egui::Frame::none()
        .fill(bg)
        .stroke(Stroke::new(1.0, border))
        .rounding(Rounding::same(8.0))
        .inner_margin(egui::Margin::same(8.0))
        .show(ui, |ui| {
            ui.set_min_width(ui.available_width() - 4.0);
            ui.horizontal(|ui| {
                ui.label(RichText::new(role_label).strong().size(11.5).color(role_color));
                if msg.input_tokens > 0 || msg.output_tokens > 0 {
                    ui.label(
                        RichText::new(format!(
                            "· in {} / out {}",
                            msg.input_tokens, msg.output_tokens
                        ))
                        .size(10.5)
                        .color(palette.text_muted),
                    );
                }
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui.small_button("복사").clicked() {
                        ui.output_mut(|o| o.copied_text = clean_text.clone());
                    }
                });
            });
            ui.add_space(3.0);

            // 마크다운 코드 블록(```) 분리 렌더링
            render_markdown_simple(ui, &clean_text, palette);
        });
}

fn render_markdown_simple(ui: &mut Ui, text: &str, palette: &Palette) {
    let mut in_code = false;
    let mut code_lang = String::new();
    let mut code_buf = String::new();
    let mut para_buf = String::new();

    let flush_para = |ui: &mut Ui, buf: &mut String| {
        if !buf.trim().is_empty() {
            ui.label(RichText::new(buf.trim_end()).size(13.0));
            buf.clear();
        }
    };

    for line in text.lines() {
        let trimmed = line.trim_start();
        if let Some(rest) = trimmed.strip_prefix("```") {
            if !in_code {
                flush_para(ui, &mut para_buf);
                in_code = true;
                code_lang = rest.trim().to_string();
                code_buf.clear();
            } else {
                render_code_block(ui, &code_lang, &code_buf, palette);
                in_code = false;
                code_lang.clear();
                code_buf.clear();
            }
        } else if in_code {
            code_buf.push_str(line);
            code_buf.push('\n');
        } else {
            para_buf.push_str(line);
            para_buf.push('\n');
        }
    }

    if in_code && !code_buf.is_empty() {
        render_code_block(ui, &code_lang, &code_buf, palette);
    } else {
        flush_para(ui, &mut para_buf);
    }
}

fn render_code_block(ui: &mut Ui, lang: &str, code: &str, palette: &Palette) {
    egui::Frame::none()
        .fill(palette.bg)
        .stroke(Stroke::new(1.0, palette.outline))
        .rounding(Rounding::same(6.0))
        .inner_margin(egui::Margin::same(6.0))
        .show(ui, |ui| {
            ui.horizontal(|ui| {
                let badge = if lang.is_empty() { "code" } else { lang };
                ui.label(
                    RichText::new(badge)
                        .size(10.5)
                        .color(palette.text_muted),
                );
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui.small_button("코드 복사").clicked() {
                        ui.output_mut(|o| o.copied_text = code.trim_end().to_string());
                    }
                });
            });
            egui::ScrollArea::horizontal().show(ui, |ui| {
                ui.label(RichText::new(code.trim_end()).monospace().size(12.0));
            });
        });
    ui.add_space(4.0);
}

#[allow(clippy::too_many_arguments)]
fn render_question_panel(
    ui: &mut Ui,
    session_id: &str,
    msg_id: &str,
    q: &crate::quick_replies::DetectedQuestion,
    pane_state: &mut PaneUiState,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    egui::Frame::none()
        .fill(palette.surface)
        .stroke(Stroke::new(1.5, palette.primary))
        .rounding(Rounding::same(8.0))
        .inner_margin(egui::Margin::same(8.0))
        .show(ui, |ui| {
            ui.set_min_width(ui.available_width());
            ui.horizontal(|ui| {
                let prefix = if q.is_permission { "🔐 권한 확인: " } else { "❓ " };
                ui.label(
                    RichText::new(format!("{}{}", prefix, q.title))
                        .strong()
                        .size(12.5)
                        .color(palette.primary),
                );
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui.small_button("건너뛰기").clicked() {
                        pane_state.dismissed_questions.insert(q.dismiss_key(msg_id));
                        pane_state.selected_choices.clear();
                        pane_state.custom_answer_mode = false;
                    }
                });
            });
            ui.add_space(4.0);

            ui.horizontal_wrapped(|ui| {
                for (idx, opt) in q.options.iter().enumerate() {
                    let selected = pane_state.selected_choices.contains(&idx);
                    if ui
                        .selectable_label(selected, RichText::new(opt).size(12.0))
                        .clicked()
                    {
                        pane_state.selected_choices =
                            toggle_choice(&pane_state.selected_choices, idx, q.multi_select);
                        if !q.multi_select && !pane_state.custom_answer_mode {
                            // 단일 선택은 즉시 전송 가능하도록 선택 표시
                        }
                    }
                }
                if ui
                    .selectable_label(
                        pane_state.custom_answer_mode,
                        RichText::new("✎ 기타").size(12.0),
                    )
                    .clicked()
                {
                    pane_state.custom_answer_mode = !pane_state.custom_answer_mode;
                }
            });

            if pane_state.custom_answer_mode {
                ui.add_space(4.0);
                ui.text_edit_singleline(&mut pane_state.custom_answer_text);
            }

            ui.add_space(4.0);
            ui.horizontal(|ui| {
                let can_send = !pane_state.selected_choices.is_empty()
                    || (pane_state.custom_answer_mode
                        && !pane_state.custom_answer_text.trim().is_empty());
                if ui
                    .add_enabled(can_send, egui::Button::new("답변 보내기"))
                    .clicked()
                {
                    let mut parts: Vec<String> = pane_state
                        .selected_choices
                        .iter()
                        .filter_map(|&i| q.options.get(i).cloned())
                        .collect();
                    if pane_state.custom_answer_mode
                        && !pane_state.custom_answer_text.trim().is_empty()
                    {
                        parts.push(pane_state.custom_answer_text.trim().to_string());
                    }
                    let answer = parts.join(", ");
                    pane_state.dismissed_questions.insert(q.dismiss_key(msg_id));
                    pane_state.selected_choices.clear();
                    pane_state.custom_answer_mode = false;
                    pane_state.custom_answer_text.clear();

                    if q.step + 1 < q.total {
                        pane_state
                            .accumulated_answers
                            .push(format!("{}: {}", q.title, answer));
                        pane_state.ask_step += 1;
                    } else {
                        let final_prompt = if pane_state.accumulated_answers.is_empty() {
                            answer
                        } else {
                            pane_state
                                .accumulated_answers
                                .push(format!("{}: {}", q.title, answer));
                            let joined = pane_state.accumulated_answers.join("\n");
                            pane_state.accumulated_answers.clear();
                            pane_state.ask_step = 0;
                            joined
                        };
                        actions.push(AppAction::SendPrompt {
                            session_id: session_id.to_string(),
                            prompt: final_prompt,
                        });
                    }
                }
            });
        });
}
