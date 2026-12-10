use crate::icons::{folder_badge_colors, icon_button, paint_folder_badge, paint_inline_icon, paint_status_badge, IconKind};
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

    let entries = group_sessions_by_folder(&app.sessions, app.settings.session_sort_mode);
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
                        let main_id = app
                            .sessions
                            .iter()
                            .find(|s| s.is_folder_main && s.group_folder_key() == folder_key)
                            .map(|s| s.id.clone());
                        let has_active = session_ids
                            .iter()
                            .chain(main_id.iter())
                            .any(|id| primary_id.as_deref() == Some(id.as_str()));
                        let badge = folder_badge(app, &session_ids);
                        let folder_drag_key = format!("f:{}", folder_key);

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
                                    paint_folder_badge(ui, &badge);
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
                            .interact(Sense::click_and_drag());
                        drag_source(&resp, &folder_drag_key);
                        drop_target(ui, resp.rect, &folder_drag_key, palette, actions);

                        if resp.clicked() {
                            actions.push(AppAction::OpenFolderMain(folder_key.clone()));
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
                            ui.horizontal(|ui| {
                                ui.add_space(10.0);
                                if icon_button(ui, IconKind::Plus, 20.0, palette.text_muted, Color32::TRANSPARENT, "이 폴더에 새 세션") {
                                    actions.push(AppAction::OpenNewSessionInFolder(folder_key.clone()));
                                }
                            });
                            ui.add_space(4.0);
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
    let drag_key = format!("s:{}", sid);
    let role = s.role.trim();
    let show_role = indented && !role.is_empty();

    ui.horizontal(|ui| {
        if indented {
            ui.add_space(10.0);
        }
        // 주의: 바깥 Frame에 interact(click)를 걸지 않아 내부 x 삭제 버튼 클릭을 가로채지 않음!
        let row = egui::Frame::none()
            .fill(bg)
            .stroke(Stroke::new(1.0, border))
            .rounding(Rounding::same(9.0))
            // 역할이 있는 폴더 세션은 아래 여백을 줄인다 (안드로이드 4dp → 2dp)
            .inner_margin(egui::Margin { left: 8.0, right: 8.0, top: 5.0, bottom: if show_role { 3.0 } else { 5.0 } })
            .show(ui, |ui| {
                ui.set_min_width(ui.available_width());
                // 바깥이 가로 배치라 역할 줄이 옆으로 붙지 않게 세로로 쌓는다
                ui.vertical(|ui| {
                ui.spacing_mut().item_spacing.y = 0.0;
                ui.horizontal(|ui| {
                    ui.spacing_mut().item_spacing.x = 5.0;
                    paint_status_badge(ui, sending, unread, has_q, palette);
                    if s.is_pinned() {
                        paint_inline_icon(ui, IconKind::Pin, 11.0, palette.primary.linear_multiply(if is_selected { 1.0 } else { 0.6 }));
                    }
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
                        .sense(Sense::click_and_drag()),
                    );
                    drag_source(&title_resp, &drag_key);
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
                        if ui.button(if s.is_pinned() { "핀 고정 해제" } else { "위에 핀 고정" }).clicked() {
                            actions.push(AppAction::TogglePin(sid.to_string()));
                            ui.close_menu();
                        }
                        if ui.button("역할 설정").clicked() {
                            actions.push(AppAction::OpenRoleDialog(sid.to_string()));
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
                if show_role {
                    // 세션 탭 아래 역할 (안드로이드 8sp·줄 높이 10sp 를 제목 12 기준으로 맞춤)
                    ui.add(
                        egui::Label::new(
                            RichText::new(role)
                                .size(9.0)
                                .line_height(Some(11.0))
                                .color(palette.text_muted.linear_multiply(if is_selected { 1.0 } else { 0.7 })),
                        )
                        .truncate(),
                    );
                }
                });
            });
        drop_target(ui, row.response.rect, &drag_key, palette, actions);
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

/// 끌어서 순서 바꾸기에 싣는 값 (`f:<폴더>` 또는 `s:<세션 id>`)
pub(crate) struct NavDrag(String);

pub(crate) fn drag_source(resp: &egui::Response, key: &str) {
    if resp.drag_started() {
        egui::DragAndDrop::set_payload(&resp.ctx, NavDrag(key.to_string()));
    }
    if resp.dragged() {
        resp.ctx.set_cursor_icon(egui::CursorIcon::Grabbing);
    }
}

/// 끌고 있는 항목을 이 자리에 놓으면 순서를 바꾼다
pub(crate) fn drop_target(ui: &Ui, rect: egui::Rect, key: &str, palette: &Palette, actions: &mut Vec<AppAction>) {
    let Some(p) = egui::DragAndDrop::payload::<NavDrag>(ui.ctx()) else {
        return;
    };
    if p.0 == key || !ui.rect_contains_pointer(rect) {
        return;
    }
    ui.painter().rect_stroke(rect, Rounding::same(9.0), Stroke::new(1.5, palette.primary));
    if ui.input(|i| i.pointer.any_released()) {
        if let Some(p) = egui::DragAndDrop::take_payload::<NavDrag>(ui.ctx()) {
            actions.push(AppAction::ReorderDrag {
                from: p.0.clone(),
                to: key.to_string(),
            });
        }
    }
}

/// 폴더 안 세션들의 상태를 모아 폴더 배지 색을 정한다
pub fn folder_badge(app: &MbtAApp, ids: &[String]) -> Vec<Color32> {
    let (mut working, mut question, mut error, mut unread) = (false, false, false, false);
    for id in ids {
        let Some(s) = app.find_session(id) else {
            continue;
        };
        let last = s.messages.last();
        if app.is_sending(id) {
            working = true;
        } else if last.map(|m| m.is_error).unwrap_or(false) {
            error = true;
        } else if last
            .filter(|m| m.role == crate::model::MessageRole::Assistant)
            .and_then(|m| detect_question_prompt(&m.content, 0))
            .is_some()
        {
            question = true;
        } else if app.unread_done.contains(id) {
            unread = true;
        }
    }
    folder_badge_colors(working, question, error, unread)
}
