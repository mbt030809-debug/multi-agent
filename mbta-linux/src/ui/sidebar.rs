use crate::icons::{icon_button, paint_inline_icon, paint_status_badge, IconKind};
use crate::model::{group_sessions_by_folder, SessionNavEntry};
use crate::quick_replies::detect_question_prompt;
use crate::theme::Palette;
use crate::ui::common::model_effort_picker;
use crate::ui::{AppAction, MbtAApp};
use egui::{Color32, RichText, Rounding, Sense, Stroke, Ui};

/// MbtA LandscapeSidebar (데스크톱 모드 = 펼침)
pub fn render_desktop_sidebar(
    app: &mut MbtAApp,
    ui: &mut Ui,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 4.0;
        if icon_button(ui, IconKind::Search, 28.0, palette.text_muted, Color32::TRANSPARENT, "통합 검색 (Ctrl+F)") {
            actions.push(AppAction::OpenSearchDialog);
        }
        if icon_button(ui, IconKind::Wiki, 28.0, palette.sky_blue, Color32::TRANSPARENT, "LLM Wiki") {
            actions.push(AppAction::OpenWikiDialog);
        }
        if icon_button(
            ui,
            IconKind::Split,
            28.0,
            palette.text_muted,
            Color32::TRANSPARENT,
            &format!("화면 분할 ({})", app.settings.split_mode.label()),
        ) {
            actions.push(AppAction::CycleSplitMode);
        }
        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            if icon_button(ui, IconKind::Settings, 28.0, palette.text_muted, Color32::TRANSPARENT, "설정") {
                actions.push(AppAction::OpenSettingsDialog);
            }
        });
    });

    ui.add_space(4.0);
    ui.separator();
    ui.add_space(4.0);

    let entries = group_sessions_by_folder(&app.sessions);
    let primary_id = app.primary_session_id.clone();
    let secondary_id = app.secondary_session_id.clone();
    egui::TopBottomPanel::bottom("sidebar_model_bar")
        .frame(egui::Frame::none().inner_margin(egui::Margin::symmetric(0.0, 4.0)))
        .show_inside(ui, |ui| {
        // 공통 model_effort_picker 사용 (중복 제거)
        if let Some(pid) = primary_id.clone() {
            if let Some(session) = app.find_session(&pid).cloned() {
                ui.add_space(2.0);
                ui.horizontal(|ui| {
                    model_effort_picker(
                        ui,
                        &pid,
                        &session.selected_model,
                        &session.selected_effort,
                        app.claude_cli_status.is_ok(),
                        &app.discovered_models,
                        palette,
                        actions,
                    );
                });
            }
        }
        });

    let list_height = ui.available_height().max(120.0);

    // 고정 높이 영역으로 감싸서 모델/effort 선택기가 항상 사이드바 최하단에 고정되도록 함
    ui.allocate_ui_with_layout(
        egui::vec2(ui.available_width(), list_height),
        egui::Layout::top_down(egui::Align::LEFT),
        |ui| {
            egui::ScrollArea::vertical()
                .id_salt("landscape_sidebar_list")
                .auto_shrink([false, false])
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
                                        if is_expanded { IconKind::FolderOpen } else { IconKind::FolderGroup },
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
        },
    );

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
        // 주의: 바깥 Frame에 interact(click)를 걸지 않아 내부 x 삭제 버튼 클릭을 가로채지 않음!
        egui::Frame::none()
            .fill(bg)
            .stroke(Stroke::new(1.0, border))
            .rounding(Rounding::same(9.0))
            .inner_margin(egui::Margin::symmetric(8.0, 5.0))
            .show(ui, |ui| {
                ui.set_min_width(ui.available_width());
                ui.horizontal(|ui| {
                    ui.spacing_mut().item_spacing.x = 5.0;
                    paint_status_badge(ui, sending, unread, has_q, palette);
                    if s.is_orchestration {
                        paint_inline_icon(
                            ui,
                            IconKind::Orch,
                            13.0,
                            palette.sky_blue.linear_multiply(if is_selected { 1.0 } else { 0.55 }),
                        );
                    }

                    // 제목 영역이 남은 가로폭 전체를 차지해 어디를 눌러도 선택 + 우클릭 메뉴 작동
                    let title_w = (ui.available_width() - 24.0).max(60.0); // × 18 + 간격 5 보다 작으면 사이드바가 계속 넓어짐
                    let title_str = if s.title.trim().is_empty() { "세션" } else { &s.title };
                    let title_resp = ui.add_sized(
                        [title_w, 20.0],
                        egui::Label::new(
                            RichText::new(title_str)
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
                    title_resp.context_menu(|ui| {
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

                    if icon_button(ui, IconKind::Close, 18.0, content_col, Color32::TRANSPARENT, "세션 삭제") {
                        delete_clicked = true;
                    }
                });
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
