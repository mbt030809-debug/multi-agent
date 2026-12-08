use crate::icons::{icon_button, paint_inline_icon, paint_status_badge, IconKind};
use crate::model::{
    group_sessions_by_folder, SessionNavEntry, CLAUDE_MODELS, EFFORT_LEVELS,
};
use crate::quick_replies::detect_question_prompt;
use crate::theme::Palette;
use crate::ui::{AppAction, MbtAApp};
use egui::{Color32, RichText, Rounding, Sense, Stroke, Ui};

/// MbtA LandscapeSidebar 1:1 포팅 (데스크톱 모드 = 펼침, 벡터 아이콘 100%)
pub fn render_desktop_sidebar(
    app: &mut MbtAApp,
    ui: &mut Ui,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    // 1. 최상단 도구 아이콘 줄 (검색 · 위키 · 설정 · 분할 · 모바일 모드 닫힘 전환)
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 3.0;
        if icon_button(ui, IconKind::Search, 28.0, palette.text_muted, Color32::TRANSPARENT, "통합 검색 (Ctrl+F)") {
            actions.push(AppAction::OpenSearchDialog);
        }
        if icon_button(ui, IconKind::Wiki, 28.0, palette.text_muted, Color32::TRANSPARENT, "LLM Wiki 탐색 및 그래프") {
            actions.push(AppAction::OpenWikiDialog);
        }
        if icon_button(ui, IconKind::Settings, 28.0, palette.text_muted, Color32::TRANSPARENT, "설정") {
            actions.push(AppAction::OpenSettingsDialog);
        }
        if icon_button(
            ui,
            IconKind::Split,
            28.0,
            palette.text_muted,
            Color32::TRANSPARENT,
            &format!("화면 분할 전환 (현재: {})", app.settings.split_mode.label()),
        ) {
            actions.push(AppAction::CycleSplitMode);
        }
        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            let mob_resp = egui::Frame::none()
                .fill(palette.surface_variant.linear_multiply(0.55))
                .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.45)))
                .rounding(Rounding::same(7.0))
                .inner_margin(egui::Margin::symmetric(6.0, 3.0))
                .show(ui, |ui| {
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 4.0;
                        paint_inline_icon(ui, IconKind::Mobile, 13.0, palette.primary);
                        ui.label(RichText::new("모바일").size(11.0).color(palette.primary));
                    });
                })
                .response
                .interact(Sense::click())
                .on_hover_text("모바일 모드(닫힘 레이아웃)로 전환 (Ctrl+M)");
            if mob_resp.clicked() {
                actions.push(AppAction::ToggleLayoutMode);
            }
        });
    });

    ui.add_space(4.0);
    ui.separator();
    ui.add_space(4.0);

    // 2. 세션 목록 (같은 폴더 2개 이상 자동 묶음, 1개면 단독 세션)
    let entries = group_sessions_by_folder(&app.sessions);
    let primary_id = app.primary_session_id.clone();
    let secondary_id = app.secondary_session_id.clone();
    let list_height = (ui.available_height() - 46.0).max(120.0);

    egui::ScrollArea::vertical()
        .id_salt("landscape_sidebar_list")
        .max_height(list_height)
        .show(ui, |ui| {
            ui.set_min_width(ui.available_width());
            for entry in entries {
                match entry {
                    SessionNavEntry::Single(sid) => {
                        render_sidebar_session_row(
                            app,
                            ui,
                            &sid,
                            primary_id.as_deref() == Some(&sid),
                            secondary_id.as_deref() == Some(&sid),
                            palette,
                            actions,
                            false,
                        );
                    }
                    SessionNavEntry::FolderGroup {
                        folder_key,
                        label,
                        session_ids,
                    } => {
                        let is_expanded = app.expanded_folder_key.as_deref() == Some(&folder_key);
                        let has_active = session_ids
                            .iter()
                            .any(|id| primary_id.as_deref() == Some(id.as_str()));
                        let any_sending = session_ids.iter().any(|id| app.is_sending(id));
                        let any_unread = session_ids.iter().any(|id| app.unread_done.contains(id));

                        let bg = if has_active {
                            palette.surface_variant.linear_multiply(0.85)
                        } else {
                            palette.surface_variant.linear_multiply(0.20)
                        };
                        let border = if has_active {
                            palette.outline.linear_multiply(0.45)
                        } else {
                            palette.outline.linear_multiply(0.16)
                        };
                        let text_col = if has_active {
                            palette.text
                        } else {
                            palette.text.linear_multiply(0.55)
                        };

                        let resp = egui::Frame::none()
                            .fill(bg)
                            .stroke(Stroke::new(1.0, border))
                            .rounding(Rounding::same(9.0))
                            .inner_margin(egui::Margin::symmetric(8.0, 6.0))
                            .show(ui, |ui| {
                                ui.set_min_width(ui.available_width());
                                ui.horizontal(|ui| {
                                    ui.spacing_mut().item_spacing.x = 5.0;
                                    paint_status_badge(ui, any_sending, any_unread, false, palette);
                                    paint_inline_icon(
                                        ui,
                                        if is_expanded { IconKind::FolderOpen } else { IconKind::Folder },
                                        14.0,
                                        palette.primary.linear_multiply(if has_active { 1.0 } else { 0.6 }),
                                    );
                                    ui.label(
                                        RichText::new(format!("{} ({})", label, session_ids.len()))
                                            .size(12.0)
                                            .strong()
                                            .color(text_col),
                                    );
                                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                        paint_inline_icon(
                                            ui,
                                            if is_expanded { IconKind::ChevronDown } else { IconKind::ChevronRight },
                                            12.0,
                                            text_col,
                                        );
                                    });
                                });
                            })
                            .response
                            .interact(Sense::click());

                        if resp.clicked() {
                            app.expanded_folder_key = if is_expanded {
                                None
                            } else {
                                Some(folder_key.clone())
                            };
                        }
                        ui.add_space(4.0);

                        if is_expanded {
                            for sid in session_ids {
                                render_sidebar_session_row(
                                    app,
                                    ui,
                                    &sid,
                                    primary_id.as_deref() == Some(&sid),
                                    secondary_id.as_deref() == Some(&sid),
                                    palette,
                                    actions,
                                    true,
                                );
                            }
                        }
                    }
                }
            }

            // 목록 맨 아래 "+ 새 세션" 아웃라인 카드 (MbtA 동일)
            let add_resp = egui::Frame::none()
                .fill(Color32::TRANSPARENT)
                .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.35)))
                .rounding(Rounding::same(10.0))
                .inner_margin(egui::Margin::symmetric(8.0, 6.0))
                .show(ui, |ui| {
                    ui.set_min_width(ui.available_width());
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 6.0;
                        paint_inline_icon(ui, IconKind::Plus, 13.0, palette.text_muted);
                        ui.label(RichText::new("새 세션").size(12.0).color(palette.text));
                    });
                })
                .response
                .interact(Sense::click());
            if add_resp.clicked() {
                actions.push(AppAction::OpenNewSessionDialog);
            }
        });

    ui.separator();

    // 3. 최하단: 현재 선택 세션의 모델 ▾ 칩 + Effort ▾ 칩 (MbtA SidebarModelPicker 동일)
    if let Some(pid) = primary_id {
        if let Some(session) = app.find_session(&pid).cloned() {
            ui.add_space(2.0);
            ui.horizontal(|ui| {
                let model_text = CLAUDE_MODELS
                    .iter()
                    .find(|(id, _)| *id == session.selected_model)
                    .map(|(_, l)| *l)
                    .unwrap_or("기본값");
                let short_model: String = model_text.chars().take(15).collect();

                ui.menu_button(
                    RichText::new(format!("{} ▾", short_model))
                        .size(11.0)
                        .color(palette.primary),
                    |ui| {
                        for (id, label) in CLAUDE_MODELS {
                            if ui
                                .selectable_label(session.selected_model == *id, *label)
                                .clicked()
                            {
                                actions.push(AppAction::UpdateModel {
                                    session_id: pid.clone(),
                                    model: (*id).to_string(),
                                });
                                ui.close_menu();
                            }
                        }
                    },
                );

                let eff_text = if session.selected_effort.is_empty() {
                    "effort"
                } else {
                    &session.selected_effort
                };
                ui.menu_button(
                    RichText::new(format!("{} ▾", eff_text))
                        .size(11.0)
                        .color(palette.secondary),
                    |ui| {
                        for (id, label) in EFFORT_LEVELS {
                            if ui
                                .selectable_label(session.selected_effort == *id, *label)
                                .clicked()
                            {
                                actions.push(AppAction::UpdateEffort {
                                    session_id: pid.clone(),
                                    effort: (*id).to_string(),
                                });
                                ui.close_menu();
                            }
                        }
                    },
                );
            });
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn render_sidebar_session_row(
    app: &MbtAApp,
    ui: &mut Ui,
    sid: &str,
    is_selected: bool,
    is_secondary: bool,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
    indented: bool,
) {
    let Some(s) = app.find_session(sid) else {
        return;
    };
    let sending = app.is_sending(sid);
    let unread = app.unread_done.contains(sid);
    let has_q = s
        .messages
        .last()
        .filter(|m| m.role == crate::model::MessageRole::Assistant)
        .and_then(|m| detect_question_prompt(&m.content, 0))
        .is_some();

    let bg = if is_selected {
        palette.surface_variant.linear_multiply(0.92)
    } else if is_secondary {
        palette.surface_variant.linear_multiply(0.55)
    } else {
        palette.surface_variant.linear_multiply(0.20)
    };
    let border = if is_selected {
        palette.outline.linear_multiply(0.45)
    } else {
        palette.outline.linear_multiply(0.16)
    };
    let content_col = if is_selected {
        palette.text
    } else {
        palette.text_muted.linear_multiply(0.55)
    };

    let mut delete_clicked = false;
    let mut row_clicked = false;

    ui.horizontal(|ui| {
        if indented {
            ui.add_space(10.0);
        }
        let frame_resp = egui::Frame::none()
            .fill(bg)
            .stroke(Stroke::new(1.0, border))
            .rounding(Rounding::same(9.0))
            .inner_margin(egui::Margin::symmetric(8.0, 6.0))
            .show(ui, |ui| {
                ui.set_min_width(ui.available_width());
                ui.horizontal(|ui| {
                    ui.spacing_mut().item_spacing.x = 5.0;
                    paint_status_badge(ui, sending, unread, has_q, palette);
                    paint_inline_icon(
                        ui,
                        if s.is_orchestration { IconKind::Orch } else { IconKind::ClaudeSpark },
                        14.0,
                        if s.is_orchestration {
                            palette.sky_blue.linear_multiply(if is_selected { 1.0 } else { 0.55 })
                        } else {
                            palette.warning.linear_multiply(if is_selected { 1.0 } else { 0.55 })
                        },
                    );

                    let title_resp = ui.add(
                        egui::Label::new(
                            RichText::new(if s.title.trim().is_empty() { "세션" } else { &s.title })
                                .size(12.0)
                                .strong()
                                .color(content_col),
                        )
                        .truncate()
                        .sense(Sense::click()),
                    );
                    if title_resp.clicked() {
                        row_clicked = true;
                    }

                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        if icon_button(ui, IconKind::Close, 16.0, content_col, Color32::TRANSPARENT, "세션 삭제") {
                            delete_clicked = true;
                        }
                    });
                });
            })
            .response
            .interact(Sense::click());

        if frame_resp.clicked() {
            row_clicked = true;
        }
        frame_resp.context_menu(|ui| {
            if ui.button("이름 변경").clicked() {
                actions.push(AppAction::OpenRenameDialog(sid.to_string()));
                ui.close_menu();
            }
            if ui.button("보조 창(분할)에서 열기").clicked() {
                actions.push(AppAction::SelectSession {
                    session_id: sid.to_string(),
                    secondary: true,
                });
                ui.close_menu();
            }
            if ui.button("위로 이동").clicked() {
                actions.push(AppAction::MoveSession {
                    session_id: sid.to_string(),
                    up: true,
                });
                ui.close_menu();
            }
            if ui.button("아래로 이동").clicked() {
                actions.push(AppAction::MoveSession {
                    session_id: sid.to_string(),
                    up: false,
                });
                ui.close_menu();
            }
            if ui.button("세션 삭제").clicked() {
                actions.push(AppAction::DeleteSession(sid.to_string()));
                ui.close_menu();
            }
        });
    });

    if delete_clicked {
        actions.push(AppAction::DeleteSession(sid.to_string()));
    } else if row_clicked {
        actions.push(AppAction::SelectSession {
            session_id: sid.to_string(),
            secondary: false,
        });
    }
    ui.add_space(4.0);
}
