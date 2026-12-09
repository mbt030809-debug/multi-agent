use crate::icons::{icon_button, paint_folder_badge, paint_inline_icon, paint_status_badge, IconKind};
use crate::model::{group_sessions_by_folder, SessionNavEntry};
use crate::theme::Palette;
use crate::ui::{AppAction, MbtAApp};
use egui::{Color32, RichText, Rounding, Sense, Stroke, Ui};

/// MbtA 세로모드(모바일=닫힘) 최상단 세션 탭 바 + 연결 폴더 트레이
/// 모바일 온/오프는 설정 창 안으로 이동됨.
pub fn render_mobile_topbar(
    app: &mut MbtAApp,
    ui: &mut Ui,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    let entries = group_sessions_by_folder(&app.sessions, app.settings.session_sort_mode);
    let primary_id = app.primary_session_id.clone();
    let mut expanded_sessions: Option<Vec<String>> = None;

    // 1줄: 최상단에 세션 탭들이 확실하게 표시됨 + 우측 아이콘(검색·위키·분할·설정)
    ui.horizontal(|ui| {
        ui.set_min_height(30.0);
        let right_tools_w = 116.0;
        let tabs_w = (ui.available_width() - right_tools_w).max(160.0);

        ui.allocate_ui_with_layout(
            egui::vec2(tabs_w, 30.0),
            egui::Layout::left_to_right(egui::Align::Center),
            |ui| {
                egui::ScrollArea::horizontal()
                    .id_salt("mobile_session_tabs")
                    .show(ui, |ui| {
                        ui.horizontal(|ui| {
                            ui.spacing_mut().item_spacing.x = 5.0;
                            for entry in &entries {
                                match entry {
                                    SessionNavEntry::Single(sid) => {
                                        if let Some(s) = app.find_session(sid) {
                                            let is_selected =
                                                primary_id.as_deref() == Some(sid.as_str());
                                            render_tab_chip(
                                                ui,
                                                sid,
                                                &s.title,
                                                "",
                                                is_selected,
                                                app.is_sending(sid),
                                                app.unread_done.contains(sid),
                                                s.is_orchestration,
                                                palette,
                                                actions,
                                            );
                                        }
                                    }
                                    SessionNavEntry::FolderGroup {
                                        folder_key,
                                        label,
                                        session_ids,
                                    } => {
                                        let is_expanded = app.expanded_folder_key.as_deref()
                                            == Some(folder_key.as_str());
                                        let contains_selected = session_ids
                                            .iter()
                                            .any(|id| primary_id.as_deref() == Some(id.as_str()));
                                        if is_expanded {
                                            expanded_sessions = Some(session_ids.clone());
                                        }
                                        let badge = crate::ui::sidebar::folder_badge(app, session_ids);
                                        let bg = if is_expanded {
                                            palette.surface_variant.linear_multiply(0.62)
                                        } else if contains_selected {
                                            palette.surface_variant.linear_multiply(0.92)
                                        } else {
                                            palette.surface_variant.linear_multiply(0.25)
                                        };
                                        let border = if is_expanded || contains_selected {
                                            palette.outline.linear_multiply(0.45)
                                        } else {
                                            palette.outline.linear_multiply(0.18)
                                        };
                                        let txt_col = if contains_selected || is_expanded {
                                            palette.text
                                        } else {
                                            palette.text_muted.linear_multiply(0.60)
                                        };

                                        let resp = egui::Frame::none()
                                            .fill(bg)
                                            .stroke(Stroke::new(1.0, border))
                                            .rounding(Rounding::same(9.0))
                                            .inner_margin(egui::Margin::symmetric(8.0, 4.0))
                                            .show(ui, |ui| {
                                                ui.horizontal(|ui| {
                                                    ui.spacing_mut().item_spacing.x = 4.0;
                                                    paint_folder_badge(ui, &badge);
                                                    paint_inline_icon(
                                                        ui,
                                                        if is_expanded {
                                                            IconKind::FolderOpen
                                                        } else {
                                                            IconKind::FolderGroup
                                                        },
                                                        13.0,
                                                        palette.primary.linear_multiply(
                                                            if contains_selected || is_expanded {
                                                                1.0
                                                            } else {
                                                                0.6
                                                            },
                                                        ),
                                                    );
                                                    ui.label(
                                                        RichText::new(format!(
                                                            "{} ({})",
                                                            label,
                                                            session_ids.len()
                                                        ))
                                                        .size(11.5)
                                                        .strong()
                                                        .color(txt_col),
                                                    );
                                                });
                                            })
                                            .response
                                            .interact(Sense::click());
                                        if resp.clicked() {
                                            if is_expanded {
                                                app.expanded_folder_key = None;
                                            } else {
                                                app.expanded_folder_key = Some(folder_key.clone());
                                                if !contains_selected {
                                                    if let Some(first) = session_ids.first() {
                                                        actions.push(AppAction::SelectSession {
                                                            session_id: first.clone(),
                                                            secondary: false,
                                                        });
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if icon_button(
                                ui,
                                IconKind::Plus,
                                24.0,
                                palette.text_muted,
                                Color32::TRANSPARENT,
                                "새 세션",
                            ) {
                                actions.push(AppAction::OpenNewSessionDialog);
                            }
                        });
                    });
            },
        );

        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            ui.spacing_mut().item_spacing.x = 2.0;
            if icon_button(
                ui,
                IconKind::Settings,
                26.0,
                palette.text_muted,
                Color32::TRANSPARENT,
                "설정 (모바일 모드 전환 포함)",
            ) {
                actions.push(AppAction::OpenSettingsDialog);
            }
            if icon_button(
                ui,
                IconKind::Split,
                26.0,
                palette.text_muted,
                Color32::TRANSPARENT,
                &format!("화면 분할 ({})", app.settings.split_mode.label()),
            ) {
                actions.push(AppAction::CycleSplitMode);
            }
            if icon_button(
                ui,
                IconKind::Wiki,
                26.0,
                palette.sky_blue,
                Color32::TRANSPARENT,
                "LLM Wiki 지식 그래프",
            ) {
                actions.push(AppAction::OpenWikiDialog);
            }
            if icon_button(
                ui,
                IconKind::Search,
                26.0,
                palette.text_muted,
                Color32::TRANSPARENT,
                "통합 검색",
            ) {
                actions.push(AppAction::OpenSearchDialog);
            }
        });
    });

    // 폴더 펼침 시 하위 세션 트레이
    if let Some(sids) = expanded_sessions {
        ui.add_space(4.0);
        egui::Frame::none()
            .fill(palette.surface_variant.linear_multiply(0.62))
            .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.45)))
            .rounding(Rounding::same(8.0))
            .inner_margin(egui::Margin::symmetric(6.0, 4.0))
            .show(ui, |ui| {
                ui.set_min_width(ui.available_width());
                egui::ScrollArea::horizontal()
                    .id_salt("mobile_folder_tray")
                    .show(ui, |ui| {
                        ui.horizontal(|ui| {
                            for sid in sids {
                                if let Some(s) = app.find_session(&sid) {
                                    let is_selected = primary_id.as_deref() == Some(sid.as_str());
                                    render_tab_chip(
                                        ui,
                                        &sid,
                                        &s.title,
                                        s.role.trim(),
                                        is_selected,
                                        app.is_sending(&sid),
                                        app.unread_done.contains(&sid),
                                        s.is_orchestration,
                                        palette,
                                        actions,
                                    );
                                }
                            }
                        });
                    });
            });
    }
}

#[allow(clippy::too_many_arguments)]
fn render_tab_chip(
    ui: &mut Ui,
    sid: &str,
    title: &str,
    role: &str,
    is_selected: bool,
    sending: bool,
    unread: bool,
    is_orch: bool,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    let bg = if is_selected {
        palette.surface_variant.linear_multiply(0.92)
    } else {
        palette.surface_variant.linear_multiply(0.25)
    };
    let border = if is_selected {
        palette.outline.linear_multiply(0.45)
    } else {
        palette.outline.linear_multiply(0.18)
    };
    let text_col = if is_selected {
        palette.text
    } else {
        palette.text_muted.linear_multiply(0.60)
    };

    let mut select_clicked = false;
    let mut del_clicked = false;

    // 바깥 Frame에 interact(click)를 걸지 않아 내부 x 삭제 버튼 클릭을 가로채지 않음!
    egui::Frame::none()
        .fill(bg)
        .stroke(Stroke::new(1.0, border))
        .rounding(Rounding::same(9.0))
        .inner_margin(egui::Margin { left: 8.0, right: 8.0, top: 4.0, bottom: if role.is_empty() { 4.0 } else { 2.0 } })
        .show(ui, |ui| {
          ui.vertical(|ui| {
            ui.spacing_mut().item_spacing.y = 0.0;
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 4.0;
                paint_status_badge(ui, sending, unread, false, palette);
                if is_orch {
                    paint_inline_icon(
                        ui,
                        IconKind::Orch,
                        12.0,
                        palette.sky_blue.linear_multiply(if is_selected { 1.0 } else { 0.55 }),
                    );
                }

                let short_title: String = if title.trim().is_empty() {
                    "세션".to_string()
                } else {
                    title.chars().take(14).collect()
                };
                if ui
                    .add(
                        egui::Label::new(
                            RichText::new(short_title)
                                .size(11.5)
                                .strong()
                                .color(text_col),
                        )
                        .sense(Sense::click()),
                    )
                    .clicked()
                {
                    select_clicked = true;
                }

                if icon_button(
                    ui,
                    IconKind::Close,
                    16.0,
                    text_col,
                    Color32::TRANSPARENT,
                    "세션 삭제",
                ) {
                    del_clicked = true;
                }
            });
            if !role.is_empty() {
                // 폴더 세션 탭 아래 역할 (안드로이드 test187·191)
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

    if del_clicked {
        actions.push(AppAction::DeleteSession(sid.to_string()));
    } else if select_clicked {
        actions.push(AppAction::SelectSession {
            session_id: sid.to_string(),
            secondary: false,
        });
    }
}
