use crate::clipboard::{handle_linux_paste_output, singleline_input};
use crate::icons::{icon_button, paint_inline_icon, IconKind};
use crate::model::{folder_display_name, MessageRole, SLASH_COMMANDS};
use crate::quick_replies::{detect_question_prompt, strip_ask_markers, toggle_choice};
use crate::theme::Palette;
use crate::ui::common::{model_effort_picker, notice_banner, paint_app_icon, primary_button};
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
    let Some(sess_idx) = app.sessions.iter().position(|s| s.id == session_id) else {
        ui.vertical_centered(|ui| {
            ui.add_space(ui.available_height() * 0.4);
            paint_app_icon(ui, app.app_icon.as_ref(), 52.0, 12.0);
            ui.add_space(10.0);
            if primary_button(ui, "새 세션", true, palette) {
                actions.push(AppAction::OpenNewSessionDialog);
            }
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

    // 0-복사 렌더링: 전체 세션(messages)을 clone하지 않고 인덱스 참조로 읽기
    let session_list_brief: Vec<(String, String)> = app
        .sessions
        .iter()
        .map(|s| (s.id.clone(), s.title.clone()))
        .collect();
    let is_split = app.settings.split_mode != crate::model::SplitMode::Single;
    let default_work_dir = app.settings.default_work_dir.clone();
    let cli_connected = app.claude_cli_status.is_ok();
    let discovered_models = &app.discovered_models;
    let app_icon = app.app_icon.as_ref();
    let show_raw = app.settings.raw_view_enabled;
    let session = &app.sessions[sess_idx];

    egui::Frame::none()
        .fill(palette.bg)
        .inner_margin(egui::Margin::same(0.0))
        .show(ui, |ui| {
            // 1. MbtA 상단 얇은 세션 헤더 바 (surface 배경)
            egui::Frame::none()
                .fill(palette.surface)
                .inner_margin(egui::Margin::symmetric(10.0, 5.0))
                .show(ui, |ui| {
                    ui.set_min_width(ui.available_width());
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 5.0;

                        // 분할 모드일 때 각 창 상단에서 바로 세션 전환 가능
                        if is_split {
                            let short_t: String = session.title.chars().take(14).collect();
                            ui.menu_button(
                                RichText::new(format!("{} v", short_t))
                                    .size(11.0)
                                    .strong()
                                    .color(palette.text),
                                |ui| {
                                    for (sid, title) in &session_list_brief {
                                        if ui
                                            .selectable_label(sid == session_id, title)
                                            .clicked()
                                        {
                                            actions.push(AppAction::SelectSession {
                                                session_id: sid.clone(),
                                                secondary: is_secondary,
                                            });
                                            ui.close_menu();
                                        }
                                    }
                                },
                            );
                        }

                        if show_model_controls {
                            model_effort_picker(
                                ui,
                                session_id,
                                &session.selected_model,
                                &session.selected_effort,
                                cli_connected,
                                discovered_models,
                                palette,
                                actions,
                            );
                        }

                        // 작업 폴더 칩 (클릭 시 Git 워크스페이스)
                        let work_dir = session.effective_work_dir(&default_work_dir);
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

                        if session.is_folder_main {
                            ui.label(RichText::new("폴더 메인창").size(11.0).strong().color(palette.primary))
                                .on_hover_text("지시하면 같은 폴더의 서브 세션들에 나눠 맡기고 결과를 모읍니다");
                        }
                        // 핀 고정 · 역할 (안드로이드 세션 헤더)
                        let pinned = session.is_pinned();
                        if icon_button(
                            ui,
                            IconKind::Pin,
                            22.0,
                            if pinned { palette.primary } else { palette.text_muted.linear_multiply(0.45) },
                            Color32::TRANSPARENT,
                            if pinned { "핀 고정 해제" } else { "위에 핀 고정" },
                        ) {
                            actions.push(AppAction::TogglePin(session_id.to_string()));
                        }
                        let has_role = !session.role.trim().is_empty();
                        let role_resp = egui::Frame::none()
                            .fill(if has_role {
                                palette.primary.linear_multiply(0.18)
                            } else {
                                palette.surface_variant.linear_multiply(0.7)
                            })
                            .rounding(Rounding::same(4.0))
                            .inner_margin(egui::Margin::symmetric(5.0, 1.0))
                            .show(ui, |ui| {
                                ui.set_max_width(88.0);
                                ui.add(
                                    egui::Label::new(
                                        RichText::new(if has_role { session.role.trim() } else { "+ 역할" })
                                            .size(10.0)
                                            .color(if has_role { palette.text } else { palette.text_muted }),
                                    )
                                    .truncate(),
                                );
                            })
                            .response
                            .interact(Sense::click())
                            .on_hover_text("세션 역할");
                        if role_resp.clicked() {
                            actions.push(AppAction::OpenRoleDialog(session_id.to_string()));
                        }

                        // 우측: ... 메뉴(재시도/초기화) · 자동승인 · 오케 · 전달 · 토큰
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            ui.spacing_mut().item_spacing.x = 3.0;

                            ui.spacing_mut().interact_size.y = 26.0;
                            ui.spacing_mut().button_padding.x = 7.0;
                            ui.menu_button(
                                RichText::new("...").size(12.0).color(palette.text_muted),
                                |ui| {
                                    if ui.button("마지막 질문 재시도").clicked() {
                                        actions.push(AppAction::RetryLast(session_id.to_string()));
                                        ui.close_menu();
                                    }
                                    if ui.button("대화 초기화").clicked() {
                                        actions.push(AppAction::ClearMessages(session_id.to_string()));
                                        ui.close_menu();
                                    }
                                },
                            );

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

                            // Claude 사용 한도 (5시간 남은 비율, 누르면 토큰 창)
                            if let Some(q) = app.tools.quota.as_ref().filter(|q| q.five_left.is_some() || q.week_left.is_some()) {
                                let left = q.five_left.or(q.week_left).unwrap_or(0);
                                let btn = egui::Button::new(
                                    RichText::new(format!("한도 {}%", left)).size(10.0).color(crate::ui::tools_ui::quota_color(left, palette)),
                                )
                                .fill(palette.bg.linear_multiply(0.75))
                                .stroke(Stroke::NONE)
                                .rounding(Rounding::same(6.0));
                                if ui.add(btn).on_hover_text(format!("남은 사용 한도: {}", q.label())).clicked() {
                                    actions.push(AppAction::OpenTokenDialog);
                                }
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

            // 폴더 메인창: 흐름 차트
            if session.is_folder_main {
                if let Some(chart) = &session.flow_chart {
                    crate::ui::flow_panel::render_chart_panel(ui, session_id, chart, session.flow_collapsed, palette, actions);
                }
            }
            let countdown_card = app
                .folder_runs
                .get(session_id)
                .filter(|r| r.phase == crate::ui::folder_run::FolderPhase::Countdown)
                .map(|r| r.placeholder_id.clone());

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

            // 서브 세션 질문: 메인 자신의 질문이 없을 때 폴더 메인창 입력 위에 띄운다
            let worker_question = if active_question.is_none() && session.is_folder_main {
                app.worker_question(session_id).and_then(|(wid, title, mid)| {
                    let w = app.find_session(&wid)?;
                    let m = w.messages.iter().find(|m| m.id == mid)?;
                    let q = detect_question_prompt(&m.content, pane_state.ask_step)?;
                    (!pane_state.dismissed_questions.contains(&q.dismiss_key(&mid))).then_some((wid, title, mid, q))
                })
            } else {
                None
            };

            let mut bottom_reserve = 56.0;
            if active_question.is_some() {
                bottom_reserve += 130.0;
            }
            if worker_question.is_some() {
                bottom_reserve += 118.0;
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
            // 슬래시 명령 목록이 입력창을 화면 밖으로 밀지 않게, 직전에 그린 높이만큼 비운다.
            let slash_open = pane_state.input.starts_with('/') && pane_state.input.len() <= 16;
            if slash_open {
                bottom_reserve += pane_state.slash_menu_height;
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
                                        ui.add_space(48.0);
                                        ui.vertical_centered(|ui| {
                                            paint_app_icon(ui, app_icon, 52.0, 12.0);
                                        });
                                    }

                                    for msg in &session.messages {
                                        let (plan, rest) = crate::flow::extract_plan(&msg.content);
                                        if let Some(view) = plan {
                                            let can_run = countdown_card.as_deref() == Some(msg.id.as_str());
                                            crate::ui::flow_panel::render_plan_card(ui, session_id, &view, can_run, palette, actions);
                                            ui.add_space(4.0);
                                            if !rest.is_empty() {
                                                let mut m = msg.clone();
                                                m.content = rest;
                                                if let Some(act) = render_mbta_bubble(ui, &m, palette, &mut quote_to_input, &mut pane_state.raw_view, show_raw) {
                                                    a2ui_reply = Some(act);
                                                }
                                            }
                                            ui.add_space(8.0);
                                            continue;
                                        }
                                        if let Some(act) =
                                            render_mbta_bubble(ui, msg, palette, &mut quote_to_input, &mut pane_state.raw_view, show_raw)
                                        {
                                            a2ui_reply = Some(act);
                                        }
                                        crate::ui::tools_ui::file_ref_cards(ui, msg, &app.tools.downloads, palette, actions);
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
                                        let _ = render_mbta_bubble(ui, &tmp, palette, &mut quote_to_input, &mut pane_state.raw_view, show_raw);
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

            // 4. NoticeBar (공통 notice_banner 컴포넌트)
            if cli_err.is_some() {
                if notice_banner(ui, "Claude CLI 미연결", palette.danger, Some("설정"), palette) {
                    actions.push(AppAction::OpenSettingsDialog);
                }
            } else if let Some(status) = status_line {
                let _ = notice_banner(ui, &format!("작업 중 - {}", status), palette.warning, None, palette);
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

            if let Some((wid, title, mid, q)) = worker_question {
                ui.label(RichText::new(format!("서브 질문 · {}", title)).size(11.0).strong().color(palette.warning));
                render_question_panel(ui, &wid, &mid, &q, &mut pane_state, palette, actions);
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
                                if ui.small_button("바로").on_hover_text("지금 작업을 끊고 바로 보내기").clicked() {
                                    actions.push(AppAction::SendQueuedNow {
                                        session_id: session_id.to_string(),
                                        index: idx,
                                    });
                                }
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
            if slash_open {
                let menu = egui::Frame::none()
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
                let height = menu.response.rect.height();
                if height != pane_state.slash_menu_height {
                    pane_state.slash_menu_height = height;
                    ui.ctx().request_repaint();
                }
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
                            32.0,
                            palette.text_muted,
                            Color32::TRANSPARENT,
                            "파일 탐색기로 파일 첨부",
                        ) {
                            let init_dir = session.effective_work_dir(&default_work_dir);
                            actions.push(AppAction::OpenFilePicker {
                                target: FilePickerTarget::ChatAttachFile,
                                mode: FilePickerMode::File,
                                initial_path: init_dir,
                            });
                        }

                        let right_btns_w = if sending { 124.0 } else { 90.0 };
                        let input_w = (ui.available_width() - right_btns_w).max(100.0);

                        let mut input_id: Option<egui::Id> = None;
                        let box_resp = egui::Frame::none()
                            .fill(palette.surface_variant.linear_multiply(0.35))
                            .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.5)))
                            .rounding(Rounding::same(8.0))
                            .inner_margin(egui::Margin::symmetric(8.0, 6.0))
                            .show(ui, |ui| {
                                ui.set_min_width((input_w - 16.0).max(80.0));
                                ui.set_min_height(26.0);
                                let id = egui::Id::new(("chat_input", session_id, is_secondary));
                                let out = chat_input(ui, id, &mut pane_state.input, input_w);
                                input_id = Some(out.response.id);
                                handle_linux_paste_output(ui, &out, &mut pane_state.input);

                                let enter_send = out.response.has_focus()
                                    && ui.input(|i| {
                                        i.key_pressed(egui::Key::Enter) && !i.modifiers.shift
                                    });
                                if enter_send {
                                    submit_pane_input(session_id, &mut pane_state, actions);
                                }
                            })
                            .response;
                        // 입력 박스 여백 어디를 클릭해도 텍스트 입력창에 즉시 포커스 부여
                        if box_resp.clicked() {
                            if let Some(id) = input_id {
                                ui.memory_mut(|m| m.request_focus(id));
                            }
                        }

                        // Keep going / 즉시 전송
                        if icon_button(
                            ui,
                            IconKind::Bolt,
                            34.0,
                            palette.text,
                            Color32::TRANSPARENT,
                            "바로 보내기 (비어 있으면 'Keep going')",
                        ) {
                            if pane_state.input.trim().is_empty() && pane_state.attachments.is_empty() {
                                actions.push(AppAction::SendNow {
                                    session_id: session_id.to_string(),
                                    prompt: "Keep going".to_string(),
                                });
                            } else {
                                submit_pane_input(session_id, &mut pane_state, actions);
                                if let Some(AppAction::SendPrompt { session_id, prompt }) = actions.pop() {
                                    actions.push(AppAction::SendNow { session_id, prompt });
                                }
                            }
                        }

                        if sending
                            && icon_button(
                                ui,
                                IconKind::Stop,
                                34.0,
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
                            34.0,
                            if can_send {
                                palette.text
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

/// 대화 입력칸. ID 를 고정해야 위에 명령 목록 등이 끼어들어도 포커스가 유지된다.
fn chat_input(ui: &mut Ui, id: egui::Id, input: &mut String, width: f32) -> egui::text_edit::TextEditOutput {
    egui::TextEdit::multiline(input)
        .id(id)
        .frame(false)
        .hint_text("메세지 입력")
        .desired_rows(1)
        .min_size(egui::vec2((width - 18.0).max(80.0), 26.0))
        .show(ui)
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
    raw_view: &mut std::collections::HashSet<String>,
    show_raw: bool,
) -> Option<String> {
    let raw_on = show_raw && raw_view.contains(&msg.id);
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
                                    RichText::new(if raw_on { msg.content.as_str() } else { clean_text.as_ref() })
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
                                    ui.output_mut(|o| o.copied_text = clean_text.to_string());
                                }
                                if action_square_badge(ui, "P", "입력창에 인용", palette) {
                                    *quote_out = Some(clean_text.to_string());
                                }
                                if show_raw && action_square_badge(ui, "R", "원문(RAW) 보기", palette) && !raw_view.remove(&msg.id) {
                                    raw_view.insert(msg.id.clone());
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

                    if raw_on {
                        ui.add(
                            egui::Label::new(RichText::new(&msg.content).monospace().size(11.5))
                                .selectable(true)
                                .wrap(),
                        );
                    } else if let Some(act) = render_markdown(ui, &clean_text, palette.text, palette) {
                        a2ui_act = Some(act);
                    }

                    ui.add_space(5.0);
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 5.0;
                        if action_square_badge(ui, "C", "복사", palette) {
                            ui.output_mut(|o| o.copied_text = clean_text.to_string());
                        }
                        if action_square_badge(ui, "P", "입력창에 인용", palette) {
                            *quote_out = Some(clean_text.to_string());
                        }
                        if show_raw && action_square_badge(ui, "R", "원문(RAW) 보기", palette) && !raw_view.remove(&msg.id) {
                            raw_view.insert(msg.id.clone());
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
                            RichText::new(clean_text.as_ref())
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn input_keeps_focus_when_menu_appears_above() {
        let ctx = egui::Context::default();
        let id = egui::Id::new("chat_input_test");
        let mut input = String::new();
        let frame = |events: Vec<egui::Event>, input: &mut String| {
            let raw = egui::RawInput { events, ..Default::default() };
            let _ = ctx.run(raw, |ctx| {
                egui::CentralPanel::default().show(ctx, |ui| {
                    if input.starts_with('/') {
                        ui.horizontal(|ui| ui.button("/compact"));
                    }
                    ui.horizontal(|ui| chat_input(ui, id, input, 300.0));
                });
            });
        };
        frame(vec![], &mut input);
        ctx.memory_mut(|m| m.request_focus(id));
        frame(vec![], &mut input);
        for c in ["/", "c", "o"] {
            frame(vec![egui::Event::Text(c.into())], &mut input);
        }
        assert_eq!(input, "/co");
    }
}
