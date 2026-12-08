use crate::clipboard::{handle_linux_paste_output, singleline_input};
use crate::icons::{icon_button, paint_inline_icon, IconKind};
use crate::model::{folder_display_name, MessageRole, EFFORT_LEVELS, SLASH_COMMANDS};
use crate::quick_replies::{detect_question_prompt, strip_ask_markers, toggle_choice};
use crate::theme::Palette;
use crate::ui::file_picker::{FilePickerMode, FilePickerTarget};
use crate::ui::markdown::render_markdown;
use crate::ui::{AppAction, MbtAApp, PaneUiState};
use egui::{Color32, RichText, Rounding, Sense, Stroke, Ui};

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
    let mut a2ui_reply: Option<String> = None;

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

                        if show_model_controls {
                            if app.claude_cli_status.is_err() {
                                if ui
                                    .small_button(
                                        RichText::new("Claude 미연결 (설정)")
                                            .size(11.0)
                                            .color(palette.danger),
                                    )
                                    .clicked()
                                {
                                    actions.push(AppAction::OpenSettingsDialog);
                                }
                            } else {
                                let model_label = if session.selected_model.is_empty() {
                                    "CLI 기본 모델".to_string()
                                } else {
                                    session.selected_model.chars().take(16).collect()
                                };
                                ui.menu_button(
                                    RichText::new(format!("{} v", model_label))
                                        .size(11.0)
                                        .color(palette.primary),
                                    |ui| {
                                        if ui
                                            .selectable_label(
                                                session.selected_model.is_empty(),
                                                "CLI 기본 모델",
                                            )
                                            .clicked()
                                        {
                                            actions.push(AppAction::UpdateModel {
                                                session_id: session_id.to_string(),
                                                model: String::new(),
                                            });
                                            ui.close_menu();
                                        }
                                        for m in &app.discovered_models {
                                            if ui
                                                .selectable_label(session.selected_model == *m, m)
                                                .clicked()
                                            {
                                                actions.push(AppAction::UpdateModel {
                                                    session_id: session_id.to_string(),
                                                    model: m.clone(),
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
                                    RichText::new(format!("{} v", eff_label))
                                        .size(11.0)
                                        .color(palette.secondary),
                                    |ui| {
                                        for (id, label) in EFFORT_LEVELS {
                                            if ui
                                                .selectable_label(
                                                    session.selected_effort == *id,
                                                    *label,
                                                )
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
                        }

                        // 작업 폴더 칩 (클릭 시 Git 워크스페이스)
                        let work_dir = session.effective_work_dir(&app.settings.default_work_dir);
                        let folder_lbl = if work_dir.is_empty() {
                            "폴더 미지정".to_string()
                        } else {
                            folder_display_name(&work_dir)
                        };
                        let folder_resp = egui::Frame::none()
                            .fill(palette.surface_variant.linear_multiply(0.5))
                            .rounding(Rounding::same(6.0))
                            .inner_margin(egui::Margin::symmetric(6.0, 2.0))
                            .show(ui, |ui| {
                                ui.horizontal(|ui| {
                                    ui.spacing_mut().item_spacing.x = 4.0;
                                    paint_inline_icon(ui, IconKind::Git, 12.0, palette.primary);
                                    ui.label(
                                        RichText::new(folder_lbl)
                                            .size(11.0)
                                            .color(palette.text_muted),
                                    );
                                });
                            })
                            .response
                            .interact(Sense::click())
                            .on_hover_text(format!("Git 워크스페이스 ({})", work_dir));
                        if folder_resp.clicked() {
                            actions.push(AppAction::OpenGitDialog(session_id.to_string()));
                        }

                        // 우측: 대화 토큰 칩 + 전달 · 서브편집기 · 자동승인 토글 (벡터 아이콘)
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            ui.spacing_mut().item_spacing.x = 3.0;

                            // 권한 자동 승인 토글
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
                            if icon_button(
                                ui,
                                if session.skip_permissions { IconKind::Bolt } else { IconKind::Shield },
                                26.0,
                                perm_col,
                                perm_bg,
                                if session.skip_permissions {
                                    "자동 승인 켜짐 (클릭해 끄기)"
                                } else {
                                    "권한 확인 사용 중 (클릭해 자동 승인 켜기)"
                                },
                            ) {
                                actions.push(AppAction::ToggleSkipPermissions(session_id.to_string()));
                            }

                            // 오케스트레이션 & 서브 에이전트 편집기
                            let orch_bg = if session.is_orchestration {
                                palette.sky_blue.linear_multiply(0.20)
                            } else {
                                Color32::TRANSPARENT
                            };
                            if icon_button(
                                ui,
                                IconKind::Orch,
                                26.0,
                                palette.sky_blue,
                                orch_bg,
                                "오케스트레이션 · 서브 에이전트 편집기",
                            ) {
                                actions.push(AppAction::OpenOrchEditor(session_id.to_string()));
                            }

                            // 세션 전달 (Handoff)
                            if !session.messages.is_empty()
                                && icon_button(
                                    ui,
                                    IconKind::Handoff,
                                    26.0,
                                    palette.sky_blue,
                                    Color32::TRANSPARENT,
                                    "세션 전달 (Handoff)",
                                )
                            {
                                actions.push(AppAction::OpenHandoffDialog(session_id.to_string()));
                            }

                            // 대화 추정 토큰 배지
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

            // 2. 오케스트레이션 서브 실행 현황 카드
            if !session.subagent_runs.is_empty() {
                egui::Frame::none()
                    .fill(palette.surface)
                    .stroke(Stroke::new(1.0, palette.secondary.linear_multiply(0.4)))
                    .inner_margin(egui::Margin::symmetric(8.0, 5.0))
                    .show(ui, |ui| {
                        ui.set_min_width(ui.available_width());
                        ui.horizontal_wrapped(|ui| {
                            paint_inline_icon(ui, IconKind::Orch, 12.0, palette.secondary);
                            ui.label(
                                RichText::new("서브:")
                                    .size(11.0)
                                    .strong()
                                    .color(palette.secondary),
                            );
                            for run in &session.subagent_runs {
                                let (prefix, col) = match run.status.as_str() {
                                    "done" => ("[완료]", palette.success),
                                    "error" => ("[실패]", palette.danger),
                                    "running" => ("[실행중]", palette.warning),
                                    _ => ("[대기]", palette.text_muted),
                                };
                                ui.label(
                                    RichText::new(format!("{} {}", prefix, run.label))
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
            if !pane_state.attachments.is_empty() {
                bottom_reserve += 30.0;
            }
            if status_line.is_some() || cli_err.is_some() {
                bottom_reserve += 28.0;
            }

            // 3. 대화 메시지 목록 (메시지가 적어도 입력창이 항상 최하단에 붙도록 높이 고정)
            let msg_area_h = (ui.available_height() - bottom_reserve).max(120.0);
            let pane_w = ui.available_width();
            ui.allocate_ui_with_layout(
                egui::vec2(pane_w, msg_area_h),
                egui::Layout::top_down(egui::Align::LEFT),
                |ui| {
                    egui::Frame::none()
                        .fill(palette.bg)
                        .inner_margin(egui::Margin::symmetric(10.0, 6.0))
                        .show(ui, |ui| {
                            egui::ScrollArea::vertical()
                                .id_salt(format!("chat_scroll_{}_{}", session_id, is_secondary))
                                .auto_shrink([false, false])
                                .max_height((msg_area_h - 12.0).max(80.0))
                                .stick_to_bottom(true)
                                .show(ui, |ui| {
                                    ui.set_min_width(ui.available_width());
                                    if session.messages.is_empty() && streaming_text.is_none() {
                                        ui.add_space(28.0);
                                        ui.vertical_centered(|ui| {
                                            paint_inline_icon(ui, IconKind::ClaudeSpark, 28.0, palette.warning);
                                            ui.add_space(6.0);
                                            ui.label(
                                                RichText::new("Claude Code")
                                                    .size(16.0)
                                                    .strong()
                                                    .color(palette.text),
                                            );
                                            ui.add_space(8.0);
                                            if cli_err.is_some() {
                                                let card_w = (ui.available_width() - 24.0).clamp(240.0, 440.0);
                                                egui::Frame::none()
                                                    .fill(palette.surface)
                                                    .stroke(Stroke::new(1.0, palette.primary.linear_multiply(0.5)))
                                                    .rounding(Rounding::same(10.0))
                                                    .inner_margin(egui::Margin::same(12.0))
                                                    .show(ui, |ui| {
                                                        ui.set_max_width(card_w);
                                                        ui.with_layout(egui::Layout::top_down(egui::Align::LEFT), |ui| {
                                                            ui.label(RichText::new("Claude Code CLI 연결 가이드").strong().size(13.0).color(palette.primary));
                                                            ui.add_space(4.0);
                                                            ui.add(egui::Label::new(RichText::new("1. 터미널에서 Claude Code CLI 설치 및 로그인:").size(11.5)).wrap());
                                                            ui.add(egui::Label::new(RichText::new("npm install -g @anthropic-ai/claude-code && claude login").monospace().size(11.0).color(palette.sky_blue)).wrap());
                                                            ui.add_space(3.0);
                                                            ui.add(egui::Label::new(RichText::new("2. 터미널에서 `which claude` 로 실행 파일 경로 확인").size(11.5)).wrap());
                                                            ui.add(egui::Label::new(RichText::new("(예: ~/.local/bin/claude 또는 /usr/local/bin/claude)").size(10.5).color(palette.text_muted)).wrap());
                                                            ui.add_space(3.0);
                                                            ui.add(egui::Label::new(RichText::new("3. 설정 창에서 '찾아보기'로 claude 파일을 선택하면 모델이 자동 로드됩니다.").size(11.5)).wrap());
                                                            ui.add_space(6.0);
                                                            if ui.button(RichText::new("설정 창 열기").strong()).clicked() {
                                                                actions.push(AppAction::OpenSettingsDialog);
                                                            }
                                                        });
                                                    });
                                            } else {
                                                ui.label(
                                                    RichText::new("메세지를 보내면 로컬 claude CLI가 자동으로 실행됩니다.")
                                                        .size(12.0)
                                                        .color(palette.text_muted),
                                                );
                                            }
                                        });
                                    }

                                    for msg in &session.messages {
                                        if let Some(act) =
                                            render_mbta_bubble(ui, msg, palette, &mut quote_to_input)
                                        {
                                            a2ui_reply = Some(act);
                                        }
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
                                            tool_logs: Vec::new(),
                                        };
                                        let _ = render_mbta_bubble(ui, &tmp, palette, &mut quote_to_input);
                                    }
                                });
                        });
                },
            );

            if let Some(quoted) = quote_to_input {
                if !pane_state.input.is_empty() {
                    pane_state.input.push('\n');
                }
                pane_state.input.push_str(&quoted);
            }
            if let Some(reply) = a2ui_reply {
                actions.push(AppAction::SendPrompt {
                    session_id: session_id.to_string(),
                    prompt: reply,
                });
            }

            // 4. NoticeBar (CLI 미감지 / 진행 중 상태)
            if let Some(err) = cli_err {
                render_notice_bar(ui, &format!("주의: {}", err), palette.danger, palette.surface);
            } else if let Some(status) = status_line {
                render_notice_bar(ui, &format!("작업 중 - {}", status), palette.warning, palette.surface);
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
                                if ui.small_button(format!("{} x", preview)).clicked() {
                                    actions.push(AppAction::RemoveQueued {
                                        session_id: session_id.to_string(),
                                        index: idx,
                                    });
                                }
                            }
                        });
                    });
            }

            // 7. 첨부 파일 칩 미리보기 (MbtA AttachmentUi)
            if !pane_state.attachments.is_empty() {
                let mut remove_idx: Option<usize> = None;
                egui::Frame::none()
                    .fill(palette.surface)
                    .inner_margin(egui::Margin::symmetric(8.0, 3.0))
                    .show(ui, |ui| {
                        ui.horizontal_wrapped(|ui| {
                            ui.label(
                                RichText::new(format!("첨부 ({}):", pane_state.attachments.len()))
                                    .size(11.0)
                                    .color(palette.primary),
                            );
                            for (idx, att) in pane_state.attachments.iter().enumerate() {
                                let fname = folder_display_name(att);
                                if ui
                                    .small_button(format!("{} x", fname))
                                    .on_hover_text(att)
                                    .clicked()
                                {
                                    remove_idx = Some(idx);
                                }
                            }
                        });
                    });
                if let Some(i) = remove_idx {
                    pane_state.attachments.remove(i);
                }
            }

            // 8. 슬래시 명령 팝업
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

            // 9. MbtA 하단 입력 바 (벡터 아이콘 100%)
            egui::Frame::none()
                .fill(palette.surface)
                .inner_margin(egui::Margin::symmetric(8.0, 6.0))
                .show(ui, |ui| {
                    ui.set_min_width(ui.available_width());
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 6.0;

                        if icon_button(
                            ui,
                            IconKind::Attach,
                            30.0,
                            palette.text_muted,
                            Color32::TRANSPARENT,
                            "파일 탐색기로 파일 첨부",
                        ) {
                            let init_dir =
                                session.effective_work_dir(&app.settings.default_work_dir);
                            actions.push(AppAction::OpenFilePicker {
                                target: FilePickerTarget::ChatAttachFile,
                                mode: FilePickerMode::File,
                                initial_path: init_dir,
                            });
                        }

                        let right_btns_w = if sending { 124.0 } else { 90.0 };
                        let input_w = (ui.available_width() - right_btns_w).max(100.0);

                        egui::Frame::none()
                            .fill(palette.surface_variant.linear_multiply(0.35))
                            .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.5)))
                            .rounding(Rounding::same(8.0))
                            .inner_margin(egui::Margin::symmetric(8.0, 5.0))
                            .show(ui, |ui| {
                                let out = egui::TextEdit::multiline(&mut pane_state.input)
                                    .frame(false)
                                    .hint_text("메세지 입력")
                                    .desired_rows(1)
                                    .desired_width((input_w - 18.0).max(80.0))
                                    .show(ui);
                                handle_linux_paste_output(ui, &out, &mut pane_state.input);

                                let enter_send = out.response.has_focus()
                                    && ui.input(|i| {
                                        i.key_pressed(egui::Key::Enter) && !i.modifiers.shift
                                    });
                                if enter_send {
                                    submit_pane_input(session_id, &mut pane_state, actions);
                                }
                            });

                        // Keep going / 즉시 전송
                        if icon_button(
                            ui,
                            IconKind::Bolt,
                            30.0,
                            palette.warning,
                            Color32::TRANSPARENT,
                            "비어 있으면 'Keep going' 즉시 전송",
                        ) {
                            if pane_state.input.trim().is_empty() && pane_state.attachments.is_empty() {
                                actions.push(AppAction::SendPrompt {
                                    session_id: session_id.to_string(),
                                    prompt: "Keep going".to_string(),
                                });
                            } else {
                                submit_pane_input(session_id, &mut pane_state, actions);
                            }
                        }

                        if sending
                            && icon_button(
                                ui,
                                IconKind::Stop,
                                30.0,
                                palette.danger,
                                Color32::TRANSPARENT,
                                "작업 취소",
                            )
                        {
                            actions.push(AppAction::StopSession(session_id.to_string()));
                        }

                        let can_send =
                            !pane_state.input.trim().is_empty() || !pane_state.attachments.is_empty();
                        if icon_button(
                            ui,
                            IconKind::Send,
                            30.0,
                            if can_send {
                                palette.primary
                            } else {
                                palette.text_muted.linear_multiply(0.35)
                            },
                            Color32::TRANSPARENT,
                            "전송",
                        ) && can_send
                        {
                            submit_pane_input(session_id, &mut pane_state, actions);
                        }
                    });
                });
        });

    app.pane_states.insert(session_id.to_string(), pane_state);
}

fn submit_pane_input(
    session_id: &str,
    pane_state: &mut PaneUiState,
    actions: &mut Vec<AppAction>,
) {
    let mut prompt = pane_state.input.trim().to_string();
    if !pane_state.attachments.is_empty() {
        let att_block = pane_state
            .attachments
            .iter()
            .map(|p| format!("- {}", p))
            .collect::<Vec<_>>()
            .join("\n");
        if prompt.is_empty() {
            prompt = format!("[첨부 파일]\n{}", att_block);
        } else {
            prompt = format!("{}\n\n[첨부 파일]\n{}", prompt, att_block);
        }
        pane_state.attachments.clear();
    }
    if !prompt.is_empty() {
        pane_state.input.clear();
        actions.push(AppAction::SendPrompt {
            session_id: session_id.to_string(),
            prompt,
        });
    }
}

fn render_mbta_bubble(
    ui: &mut Ui,
    msg: &crate::model::ChatMessage,
    palette: &Palette,
    quote_out: &mut Option<String>,
) -> Option<String> {
    let clean_text = strip_ask_markers(&msg.content);
    let mut a2ui_act = None;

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
                            ui.add(
                                egui::Label::new(
                                    RichText::new(&clean_text)
                                        .size(13.0)
                                        .color(palette.user_bubble_text),
                                )
                                .selectable(true)
                                .wrap(),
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

                    // 접히는 도구 실행 로그 카드 (MbtA CollapsibleMessageParser)
                    if !msg.tool_logs.is_empty() {
                        egui::CollapsingHeader::new(
                            RichText::new(format!("도구 실행 {}건", msg.tool_logs.len()))
                                .size(11.0)
                                .color(palette.text_muted),
                        )
                        .id_salt(format!("tool_log_{}", msg.id))
                        .default_open(false)
                        .show(ui, |ui| {
                            for log in &msg.tool_logs {
                                ui.add(
                                    egui::Label::new(
                                        RichText::new(format!("- {}", log))
                                            .monospace()
                                            .size(11.0)
                                            .color(palette.text_muted),
                                    )
                                    .selectable(true)
                                    .wrap(),
                                );
                            }
                        });
                        ui.add_space(4.0);
                    }

                    if let Some(act) = render_markdown(ui, &clean_text, palette.text, palette) {
                        a2ui_act = Some(act);
                    }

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
                                    "in {} / out {}",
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
                    ui.add(
                        egui::Label::new(
                            RichText::new(&clean_text)
                                .size(11.5)
                                .color(if msg.is_error {
                                    palette.danger
                                } else {
                                    palette.text_muted
                                }),
                        )
                        .selectable(true)
                        .wrap(),
                    );
                });
        }
    }

    a2ui_act
}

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
                let prefix = if q.is_permission { "[권한 확인] " } else { "[질문] " };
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
                        RichText::new("기타 직접 입력").size(12.0),
                    )
                    .clicked()
                {
                    pane_state.custom_answer_mode = !pane_state.custom_answer_mode;
                }
            });

            if pane_state.custom_answer_mode {
                ui.add_space(4.0);
                let _ = singleline_input(ui, &mut pane_state.custom_answer_text, None, "직접 답변 입력");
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
