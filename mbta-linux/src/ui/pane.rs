use crate::clipboard::handle_linux_paste;
use crate::model::{
    folder_display_name, MessageRole, CLAUDE_MODELS, EFFORT_LEVELS, SLASH_COMMANDS,
};
use crate::quick_replies::{detect_question_prompt, strip_ask_markers, toggle_choice};
use crate::theme::Palette;
use crate::ui::file_picker::{FilePickerMode, FilePickerTarget};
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
            ui.label(RichText::new("세션을 선택하거나 새 세션을 만들어 주세요.").color(palette.text_muted));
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

    let mut quote_to_input: Option<String> = None;

    egui::Frame::none()
        .fill(palette.bg)
        .inner_margin(egui::Margin::same(0.0))
        .show(ui, |ui| {
            // 1. MbtA 상단 얇은 세션 헤더 바 (surface 배경)
            egui::Frame::none()
                .fill(palette.surface)
                .inner_margin(egui::Margin::symmetric(8.0, 4.0))
                .show(ui, |ui| {
                    ui.set_min_width(ui.available_width());
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 5.0;

                        // 모바일/분할 모드에서만 모델/effort 칩 표시 (데스크톱 단일 모드는 사이드바 하단)
                        if show_model_controls {
                            let model_label = CLAUDE_MODELS
                                .iter()
                                .find(|(id, _)| *id == session.selected_model)
                                .map(|(_, l)| *l)
                                .unwrap_or("기본값");
                            let short_m: String = model_label.chars().take(16).collect();
                            ui.menu_button(
                                RichText::new(format!("{} ▾", short_m))
                                    .size(11.0)
                                    .color(palette.primary),
                                |ui| {
                                    for (id, label) in CLAUDE_MODELS {
                                        if ui
                                            .selectable_label(session.selected_model == *id, *label)
                                            .clicked()
                                        {
                                            actions.push(AppAction::UpdateModel {
                                                session_id: session_id.to_string(),
                                                model: (*id).to_string(),
                                            });
                                            ui.close_menu();
                                        }
                                    }
                                },
                            );

                            let eff_label = if session.selected_effort.is_empty() {
                                "effort"
                            } else {
                                &session.selected_effort
                            };
                            ui.menu_button(
                                RichText::new(format!("{} ▾", eff_label))
                                    .size(11.0)
                                    .color(palette.secondary),
                                |ui| {
                                    for (id, label) in EFFORT_LEVELS {
                                        if ui
                                            .selectable_label(session.selected_effort == *id, *label)
                                            .clicked()
                                        {
                                            actions.push(AppAction::UpdateEffort {
                                                session_id: session_id.to_string(),
                                                effort: (*id).to_string(),
                                            });
                                            ui.close_menu();
                                        }
                                    }
                                },
                            );
                        }

                        // 작업 폴더 칩 (클릭 시 Git 워크스페이스)
                        let work_dir = session.effective_work_dir(&app.settings.default_work_dir);
                        let folder_lbl = if work_dir.is_empty() {
                            "폴더 미지정".to_string()
                        } else {
                            format!("📁 {}", folder_display_name(&work_dir))
                        };
                        let folder_btn = egui::Button::new(
                            RichText::new(folder_lbl).size(11.0).color(palette.text_muted),
                        )
                        .fill(palette.surface_variant.linear_multiply(0.5))
                        .stroke(Stroke::NONE)
                        .rounding(Rounding::same(6.0));
                        if ui
                            .add(folder_btn)
                            .on_hover_text(format!("Git 워크스페이스 열기 ({})", work_dir))
                            .clicked()
                        {
                            actions.push(AppAction::OpenGitDialog(session_id.to_string()));
                        }

                        // 우측: 대화 토큰 칩 + 하늘색(전달 · 오케) + 자동승인 토글 (MbtA 동일)
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            ui.spacing_mut().item_spacing.x = 3.0;

                            // 권한 자동 승인 토글 (방패 / 번개)
                            let perm_bg = if session.skip_permissions {
                                palette.danger.linear_multiply(0.22)
                            } else {
                                Color32::TRANSPARENT
                            };
                            let perm_col = if session.skip_permissions {
                                palette.danger
                            } else {
                                palette.text_muted
                            };
                            let perm_icon = if session.skip_permissions { "⚡" } else { "🛡" };
                            let perm_btn = egui::Button::new(
                                RichText::new(perm_icon).size(13.5).color(perm_col),
                            )
                            .fill(perm_bg)
                            .stroke(Stroke::NONE)
                            .rounding(Rounding::same(6.0))
                            .min_size(egui::vec2(26.0, 26.0));
                            if ui
                                .add(perm_btn)
                                .on_hover_text(if session.skip_permissions {
                                    "⚡ 자동 승인 켜짐 (클릭해 끄기)"
                                } else {
                                    "🛡 권한 확인 사용 중 (클릭해 자동 승인 켜기)"
                                })
                                .clicked()
                            {
                                actions.push(AppAction::ToggleSkipPermissions(session_id.to_string()));
                            }

                            // 오케스트레이션 토글 아이콘 (하늘색)
                            let orch_bg = if session.is_orchestration {
                                palette.sky_blue.linear_multiply(0.18)
                            } else {
                                Color32::TRANSPARENT
                            };
                            let orch_btn = egui::Button::new(
                                RichText::new("◈").size(14.0).color(palette.sky_blue),
                            )
                            .fill(orch_bg)
                            .stroke(Stroke::NONE)
                            .rounding(Rounding::same(6.0))
                            .min_size(egui::vec2(26.0, 26.0));
                            if ui
                                .add(orch_btn)
                                .on_hover_text("오케스트레이션 모드 토글")
                                .clicked()
                            {
                                actions.push(AppAction::ToggleOrchestration(session_id.to_string()));
                            }

                            // 세션 전달(Handoff) 아이콘 (하늘색)
                            if !session.messages.is_empty() {
                                let handoff_btn = egui::Button::new(
                                    RichText::new("↗").size(14.0).color(palette.sky_blue),
                                )
                                .fill(Color32::TRANSPARENT)
                                .stroke(Stroke::NONE)
                                .rounding(Rounding::same(6.0))
                                .min_size(egui::vec2(26.0, 26.0));
                                if ui
                                    .add(handoff_btn)
                                    .on_hover_text("세션 전달 (Handoff)")
                                    .clicked()
                                {
                                    actions.push(AppAction::OpenHandoffDialog(session_id.to_string()));
                                }
                            }

                            // 대화 추정 토큰 배지 (클릭 시 토큰 대시보드)
                            let est_tokens: usize =
                                session.messages.iter().map(|m| m.content.len() / 3).sum();
                            let tok_text = if est_tokens >= 1000 {
                                format!("대화 {:.1}k", est_tokens as f64 / 1000.0)
                            } else {
                                format!("대화 {}", est_tokens)
                            };
                            let tok_col = if est_tokens >= 160_000 {
                                palette.danger
                            } else if est_tokens >= 100_000 {
                                palette.warning
                            } else {
                                palette.text_muted
                            };
                            let tok_btn = egui::Button::new(
                                RichText::new(tok_text).size(10.0).color(tok_col),
                            )
                            .fill(palette.bg.linear_multiply(0.75))
                            .stroke(Stroke::NONE)
                            .rounding(Rounding::same(6.0));
                            if ui
                                .add(tok_btn)
                                .on_hover_text("토큰 사용량 대시보드")
                                .clicked()
                            {
                                actions.push(AppAction::OpenTokenDialog);
                            }
                        });
                    });
                });

            ui.separator();

            // 2. 오케스트레이션 서브 실행 현황 카드 (있을 때만)
            if !session.subagent_runs.is_empty() {
                egui::Frame::none()
                    .fill(palette.surface)
                    .stroke(Stroke::new(1.0, palette.secondary.linear_multiply(0.4)))
                    .rounding(Rounding::same(6.0))
                    .inner_margin(egui::Margin::symmetric(8.0, 5.0))
                    .show(ui, |ui| {
                        ui.horizontal_wrapped(|ui| {
                            ui.label(
                                RichText::new("◈ 서브:")
                                    .size(11.0)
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
                                        .size(11.0)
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
            }

            // 하단 예약 높이 계산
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

            let mut bottom_reserve = 56.0;
            if active_question.is_some() {
                bottom_reserve += 130.0;
            }
            if !session.queued_prompts.is_empty() {
                bottom_reserve += 32.0;
            }
            if status_line.is_some() || cli_err.is_some() {
                bottom_reserve += 28.0;
            }

            // 3. 대화 메시지 목록 (MbtA 실제 말풍선 레이아웃: 사용자 오른쪽 파랑 / AI 왼쪽 전체폭)
            let msg_area_h = (ui.available_height() - bottom_reserve).max(120.0);
            egui::Frame::none()
                .fill(palette.bg)
                .inner_margin(egui::Margin::symmetric(10.0, 6.0))
                .show(ui, |ui| {
                    egui::ScrollArea::vertical()
                        .id_salt(format!("chat_scroll_{}_{}", session_id, is_secondary))
                        .max_height(msg_area_h)
                        .stick_to_bottom(true)
                        .show(ui, |ui| {
                            ui.set_min_width(ui.available_width());
                            if session.messages.is_empty() && streaming_text.is_none() {
                                ui.add_space(40.0);
                                ui.vertical_centered(|ui| {
                                    ui.label(
                                        RichText::new("✦ Claude Code")
                                            .size(16.0)
                                            .strong()
                                            .color(palette.text),
                                    );
                                    ui.add_space(4.0);
                                    ui.label(
                                        RichText::new("메세지를 보내면 로컬 claude CLI가 자동으로 실행됩니다.")
                                            .size(12.0)
                                            .color(palette.text_muted),
                                    );
                                });
                            }

                            for msg in &session.messages {
                                render_mbta_bubble(ui, msg, palette, &mut quote_to_input);
                                ui.add_space(8.0);
                            }

                            if let Some(partial) = &streaming_text {
                                let tmp = crate::model::ChatMessage {
                                    id: "streaming".to_string(),
                                    role: MessageRole::Assistant,
                                    content: partial.clone(),
                                    timestamp: 0,
                                    input_tokens: 0,
                                    output_tokens: 0,
                                    agent_name: String::new(),
                                    is_error: false,
                                };
                                render_mbta_bubble(ui, &tmp, palette, &mut quote_to_input);
                            }
                        });
                });

            if let Some(quoted) = quote_to_input {
                if !pane_state.input.is_empty() {
                    pane_state.input.push('\n');
                }
                pane_state.input.push_str(&quoted);
            }

            // 4. NoticeBar (CLI 미감지 / 진행 중 상태)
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
            }

            // 6. 대기열(Queue) 표시
            if !session.queued_prompts.is_empty() {
                egui::Frame::none()
                    .fill(palette.surface)
                    .inner_margin(egui::Margin::symmetric(8.0, 3.0))
                    .show(ui, |ui| {
                        ui.horizontal_wrapped(|ui| {
                            ui.label(
                                RichText::new(format!("대기열 {}:", session.queued_prompts.len()))
                                    .size(11.0)
                                    .color(palette.warning),
                            );
                            for (idx, qp) in session.queued_prompts.iter().enumerate() {
                                let preview: String = qp.chars().take(24).collect();
                                if ui.small_button(format!("{} ×", preview)).clicked() {
                                    actions.push(AppAction::RemoveQueued {
                                        session_id: session_id.to_string(),
                                        index: idx,
                                    });
                                }
                            }
                        });
                    });
            }

            // 7. 슬래시 명령 팝업
            if pane_state.input.starts_with('/') && pane_state.input.len() <= 16 {
                egui::Frame::none()
                    .fill(palette.surface)
                    .inner_margin(egui::Margin::symmetric(8.0, 4.0))
                    .show(ui, |ui| {
                        ui.horizontal_wrapped(|ui| {
                            for (cmd, desc) in SLASH_COMMANDS {
                                if cmd.starts_with(pane_state.input.trim()) {
                                    if ui.small_button(format!("{} — {}", cmd, desc)).clicked() {
                                        pane_state.input = format!("{} ", cmd);
                                    }
                                }
                            }
                        });
                    });
            }

            // 8. MbtA 하단 입력 바: [📎] [둥근 입력창] [⚡] [■(실행중)] [➤]
            egui::Frame::none()
                .fill(palette.surface)
                .inner_margin(egui::Margin::symmetric(8.0, 6.0))
                .show(ui, |ui| {
                    ui.set_min_width(ui.available_width());
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 6.0;

                        // 📎 파일 첨부 (내장 파일 탐색기)
                        let att_btn = egui::Button::new(
                            RichText::new("📎").size(15.0).color(palette.text_muted),
                        )
                        .fill(Color32::TRANSPARENT)
                        .stroke(Stroke::NONE)
                        .min_size(egui::vec2(30.0, 32.0));
                        if ui
                            .add(att_btn)
                            .on_hover_text("파일 탐색기로 파일 경로 첨부")
                            .clicked()
                        {
                            let init_dir =
                                session.effective_work_dir(&app.settings.default_work_dir);
                            actions.push(AppAction::OpenFilePicker {
                                target: FilePickerTarget::ChatAttachFile,
                                mode: FilePickerMode::File,
                                initial_path: init_dir,
                            });
                        }

                        let right_btns_w = if sending { 104.0 } else { 70.0 };
                        let input_w = (ui.available_width() - right_btns_w).max(120.0);

                        // MbtA 입력창 Surface (RoundedCornerShape(8.dp))
                        egui::Frame::none()
                            .fill(palette.surface_variant.linear_multiply(0.35))
                            .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.5)))
                            .rounding(Rounding::same(8.0))
                            .inner_margin(egui::Margin::symmetric(8.0, 5.0))
                            .show(ui, |ui| {
                                let resp = ui.add_sized(
                                    [input_w - 16.0, 26.0],
                                    egui::TextEdit::multiline(&mut pane_state.input)
                                        .frame(false)
                                        .hint_text("메세지 입력 (Enter 전송 · 중클릭/Ctrl+Shift+V 붙여넣기)")
                                        .desired_rows(1),
                                );
                                handle_linux_paste(ui, &resp, &mut pane_state.input);

                                let enter_send = resp.has_focus()
                                    && ui.input(|i| {
                                        i.key_pressed(egui::Key::Enter) && !i.modifiers.shift
                                    });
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
                            });

                        // ⚡ Keep going / 즉시 전송
                        let keep_btn = egui::Button::new(
                            RichText::new("⚡").size(15.0).color(palette.warning),
                        )
                        .fill(Color32::TRANSPARENT)
                        .stroke(Stroke::NONE)
                        .min_size(egui::vec2(30.0, 32.0));
                        if ui
                            .add(keep_btn)
                            .on_hover_text("비어 있으면 'Keep going' 즉시 전송")
                            .clicked()
                        {
                            let trimmed = pane_state.input.trim().to_string();
                            let prompt = if trimmed.is_empty() {
                                "Keep going".to_string()
                            } else {
                                pane_state.input.clear();
                                trimmed
                            };
                            actions.push(AppAction::SendPrompt {
                                session_id: session_id.to_string(),
                                prompt,
                            });
                        }

                        // ■ 중지 (실행 중일 때만)
                        if sending {
                            let stop_btn = egui::Button::new(
                                RichText::new("■").size(15.0).color(palette.danger),
                            )
                            .fill(Color32::TRANSPARENT)
                            .stroke(Stroke::NONE)
                            .min_size(egui::vec2(30.0, 32.0));
                            if ui.add(stop_btn).on_hover_text("작업 취소").clicked() {
                                actions.push(AppAction::StopSession(session_id.to_string()));
                            }
                        }

                        // ➤ 전송
                        let can_send = !pane_state.input.trim().is_empty();
                        let send_btn = egui::Button::new(
                            RichText::new("➤").size(15.0).color(if can_send {
                                palette.primary
                            } else {
                                palette.text_muted.linear_multiply(0.4)
                            }),
                        )
                        .fill(Color32::TRANSPARENT)
                        .stroke(Stroke::NONE)
                        .min_size(egui::vec2(30.0, 32.0));
                        if ui
                            .add_enabled(can_send, send_btn)
                            .on_hover_text("전송")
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
                    });
                });
        });

    app.pane_states.insert(session_id.to_string(), pane_state);
}

/// MbtA 말풍선 1:1 포팅
/// - USER: 오른쪽 정렬, RoundedCornerShape(12.dp), #2F4170 (다크), C/P 사각 배지
/// - ASSISTANT: 왼쪽 정렬 전체 폭, RoundedCornerShape(12.dp), surfaceVariant, 마크다운 + C/P 배지
fn render_mbta_bubble(
    ui: &mut Ui,
    msg: &crate::model::ChatMessage,
    palette: &Palette,
    quote_out: &mut Option<String>,
) {
    let clean_text = strip_ask_markers(&msg.content);

    match msg.role {
        MessageRole::User => {
            let max_w = (ui.available_width() * 0.76).clamp(180.0, 560.0);
            ui.with_layout(egui::Layout::right_to_left(egui::Align::TOP), |ui| {
                egui::Frame::none()
                    .fill(palette.user_bubble)
                    .rounding(Rounding::same(12.0))
                    .inner_margin(egui::Margin::symmetric(10.0, 7.0))
                    .show(ui, |ui| {
                        ui.set_max_width(max_w);
                        ui.with_layout(egui::Layout::top_down(egui::Align::LEFT), |ui| {
                            if msg.is_imported() {
                                ui.label(
                                    RichText::new("이전 세션에서 전달됨")
                                        .size(10.0)
                                        .color(palette.text_muted),
                                );
                            }
                            ui.label(
                                RichText::new(&clean_text)
                                    .size(13.0)
                                    .color(palette.user_bubble_text),
                            );
                            ui.add_space(4.0);
                            ui.horizontal(|ui| {
                                ui.spacing_mut().item_spacing.x = 5.0;
                                if action_square_badge(ui, "C", "복사", palette) {
                                    ui.output_mut(|o| o.copied_text = clean_text.clone());
                                }
                                if action_square_badge(ui, "P", "입력창에 인용", palette) {
                                    *quote_out = Some(clean_text.clone());
                                }
                            });
                        });
                    });
            });
        }
        MessageRole::Assistant => {
            let bubble_bg = if msg.is_error {
                palette.danger.linear_multiply(0.22)
            } else {
                palette.assistant_bubble
            };
            egui::Frame::none()
                .fill(bubble_bg)
                .rounding(Rounding::same(12.0))
                .inner_margin(egui::Margin::symmetric(10.0, 7.0))
                .show(ui, |ui| {
                    ui.set_min_width(ui.available_width());
                    render_markdown_simple(ui, &clean_text, palette);
                    ui.add_space(5.0);
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 5.0;
                        if action_square_badge(ui, "C", "복사", palette) {
                            ui.output_mut(|o| o.copied_text = clean_text.clone());
                        }
                        if action_square_badge(ui, "P", "입력창에 인용", palette) {
                            *quote_out = Some(clean_text.clone());
                        }
                        if msg.input_tokens > 0 || msg.output_tokens > 0 {
                            ui.label(
                                RichText::new(format!(
                                    "in {} · out {}",
                                    msg.input_tokens, msg.output_tokens
                                ))
                                .size(10.0)
                                .color(palette.text_muted),
                            );
                        }
                    });
                });
        }
        MessageRole::System => {
            let border = if msg.is_error {
                palette.danger.linear_multiply(0.6)
            } else {
                palette.outline.linear_multiply(0.5)
            };
            egui::Frame::none()
                .fill(palette.surface)
                .stroke(Stroke::new(1.0, border))
                .rounding(Rounding::same(8.0))
                .inner_margin(egui::Margin::symmetric(8.0, 5.0))
                .show(ui, |ui| {
                    ui.set_min_width(ui.available_width());
                    ui.label(
                        RichText::new(&clean_text)
                            .size(11.5)
                            .color(if msg.is_error {
                                palette.danger
                            } else {
                                palette.text_muted
                            }),
                    );
                });
        }
    }
}

/// MbtA ActionSquareBadge ("C", "P")
fn action_square_badge(ui: &mut Ui, label: &str, tooltip: &str, palette: &Palette) -> bool {
    let btn = egui::Button::new(RichText::new(label).size(10.0).strong().color(palette.text_muted))
        .fill(palette.bg.linear_multiply(0.45))
        .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.4)))
        .rounding(Rounding::same(4.0))
        .min_size(egui::vec2(20.0, 18.0));
    ui.add(btn).on_hover_text(tooltip).clicked()
}

fn render_notice_bar(ui: &mut Ui, text: &str, text_color: Color32, bg: Color32) {
    egui::Frame::none()
        .fill(bg)
        .stroke(Stroke::new(1.0, text_color.linear_multiply(0.45)))
        .inner_margin(egui::Margin::symmetric(10.0, 4.0))
        .show(ui, |ui| {
            ui.set_min_width(ui.available_width());
            ui.label(RichText::new(text).size(11.5).color(text_color));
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
        .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.5)))
        .rounding(Rounding::same(8.0))
        .inner_margin(egui::Margin::same(8.0))
        .show(ui, |ui| {
            ui.horizontal(|ui| {
                let badge = if lang.is_empty() { "code" } else { lang };
                ui.label(RichText::new(badge).size(10.5).color(palette.text_muted));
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
        .stroke(Stroke::new(1.2, palette.primary))
        .rounding(Rounding::same(10.0))
        .inner_margin(egui::Margin::same(10.0))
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
            ui.add_space(6.0);

            ui.horizontal_wrapped(|ui| {
                for (idx, opt) in q.options.iter().enumerate() {
                    let selected = pane_state.selected_choices.contains(&idx);
                    if ui
                        .selectable_label(selected, RichText::new(opt).size(12.0))
                        .clicked()
                    {
                        pane_state.selected_choices =
                            toggle_choice(&pane_state.selected_choices, idx, q.multi_select);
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
                let resp = ui.text_edit_singleline(&mut pane_state.custom_answer_text);
                handle_linux_paste(ui, &resp, &mut pane_state.custom_answer_text);
            }

            ui.add_space(6.0);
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
}
