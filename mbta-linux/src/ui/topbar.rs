use crate::model::{group_sessions_by_folder, SessionNavEntry};
use crate::theme::Palette;
use crate::ui::{AppAction, MbtAApp};
use egui::{Color32, RichText, Rounding, Sense, Stroke, Ui};

/// MbtA 세로모드(닫힘) 상단 탭 바 + 연결 폴더 트레이 1:1 포팅
pub fn render_mobile_topbar(
    app: &mut MbtAApp,
    ui: &mut Ui,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    let entries = group_sessions_by_folder(&app.sessions);
    let primary_id = app.primary_session_id.clone();

    let mut expanded_sessions: Option<Vec<String>> = None;

    // 1줄: [단독 세션 / 📁 폴더 그룹 (N) / +] + 우측 아이콘 (데스크톱 펼침 · 분할 · 검색 · 설정)
    ui.horizontal(|ui| {
        let right_tools_w = 132.0;
        let tabs_w = (ui.available_width() - right_tools_w).max(120.0);

        ui.allocate_ui(egui::vec2(tabs_w, 30.0), |ui| {
            egui::ScrollArea::horizontal()
                .id_salt("mobile_session_tabs")
                .show(ui, |ui| {
                    ui.horizontal(|ui| {
                        ui.spacing_mut().item_spacing.x = 5.0;
                        for entry in &entries {
                            match entry {
                                SessionNavEntry::Single(sid) => {
                                    if let Some(s) = app.find_session(sid) {
                                        let is_selected = primary_id.as_deref() == Some(sid.as_str());
                                        let sending = app.is_sending(sid);
                                        let unread = app.unread_done.contains(sid);
                                        render_tab_chip(
                                            ui,
                                            sid,
                                            &s.title,
                                            is_selected,
                                            sending,
                                            unread,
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
                                    let is_expanded =
                                        app.expanded_folder_key.as_deref() == Some(folder_key.as_str());
                                    let contains_selected = session_ids
                                        .iter()
                                        .any(|id| primary_id.as_deref() == Some(id.as_str()));
                                    if is_expanded {
                                        expanded_sessions = Some(session_ids.clone());
                                    }
                                    let bg = if is_expanded {
                                        palette.surface_variant.linear_multiply(0.62)
                                    } else if contains_selected {
                                        palette.surface_variant.linear_multiply(0.92)
                                    } else {
                                        palette.surface_variant.linear_multiply(0.20)
                                    };
                                    let border = if is_expanded || contains_selected {
                                        palette.outline.linear_multiply(0.45)
                                    } else {
                                        palette.outline.linear_multiply(0.16)
                                    };
                                    let txt_col = if contains_selected || is_expanded {
                                        palette.text
                                    } else {
                                        palette.text_muted.linear_multiply(0.55)
                                    };

                                    let resp = egui::Frame::none()
                                        .fill(bg)
                                        .stroke(Stroke::new(1.0, border))
                                        .rounding(Rounding::same(9.0))
                                        .inner_margin(egui::Margin::symmetric(8.0, 4.0))
                                        .show(ui, |ui| {
                                            ui.label(
                                                RichText::new(format!("📁 {} ({})", label, session_ids.len()))
                                                    .size(11.5)
                                                    .strong()
                                                    .color(txt_col),
                                            );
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

                        // "+" 새 세션 버튼
                        let plus_btn = egui::Button::new(RichText::new("+").size(13.0))
                            .fill(Color32::TRANSPARENT)
                            .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.35)))
                            .rounding(Rounding::same(9.0));
                        if ui.add(plus_btn).on_hover_text("새 세션").clicked() {
                            actions.push(AppAction::OpenNewSessionDialog);
                        }
                    });
                });
        });

        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            ui.spacing_mut().item_spacing.x = 2.0;
            if small_icon_btn(ui, "⚙", "설정", palette.text_muted) {
                actions.push(AppAction::OpenSettingsDialog);
            }
            if small_icon_btn(ui, "🔍", "통합 검색", palette.text_muted) {
                actions.push(AppAction::OpenSearchDialog);
            }
            if small_icon_btn(
                ui,
                "⊞",
                &format!("화면 분할 ({})", app.settings.split_mode.label()),
                palette.text_muted,
            ) {
                actions.push(AppAction::CycleSplitMode);
            }
            // 데스크톱 모드(펼침) 전환 버튼
            let desktop_btn = egui::Button::new(RichText::new("🖥").size(13.0).color(palette.primary))
                .fill(palette.surface_variant.linear_multiply(0.6))
                .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.45)))
                .rounding(Rounding::same(7.0))
                .min_size(egui::vec2(28.0, 26.0));
            if ui
                .add(desktop_btn)
                .on_hover_text("데스크톱 모드(펼침 사이드바)로 전환 (Ctrl+M)")
                .clicked()
            {
                actions.push(AppAction::ToggleLayoutMode);
            }
        });
    });

    // 2줄: 폴더 펼침 시 하위 세션 트레이 (MbtA 동일)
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
                                        is_selected,
                                        app.is_sending(&sid),
                                        app.unread_done.contains(&sid),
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
    is_selected: bool,
    sending: bool,
    unread: bool,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    let bg = if is_selected {
        palette.surface_variant.linear_multiply(0.92)
    } else {
        palette.surface_variant.linear_multiply(0.20)
    };
    let border = if is_selected {
        palette.outline.linear_multiply(0.45)
    } else {
        palette.outline.linear_multiply(0.16)
    };
    let text_col = if is_selected {
        palette.text
    } else {
        palette.text_muted.linear_multiply(0.55)
    };

    let mut select_clicked = false;
    let mut del_clicked = false;

    let resp = egui::Frame::none()
        .fill(bg)
        .stroke(Stroke::new(1.0, border))
        .rounding(Rounding::same(9.0))
        .inner_margin(egui::Margin::symmetric(8.0, 4.0))
        .show(ui, |ui| {
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 4.0;
                if sending {
                    ui.label(RichText::new("●").size(9.5).color(palette.warning));
                } else if unread {
                    ui.label(RichText::new("●").size(9.5).color(palette.success));
                } else {
                    ui.label(RichText::new("✦").size(10.5).color(palette.warning.linear_multiply(if is_selected { 1.0 } else { 0.55 })));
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

                if ui
                    .add(
                        egui::Label::new(RichText::new("×").size(12.5).color(text_col))
                            .sense(Sense::click()),
                    )
                    .clicked()
                {
                    del_clicked = true;
                }
            });
        })
        .response
        .interact(Sense::click());

    if resp.clicked() {
        select_clicked = true;
    }

    if del_clicked {
        actions.push(AppAction::DeleteSession(sid.to_string()));
    } else if select_clicked {
        actions.push(AppAction::SelectSession {
            session_id: sid.to_string(),
            secondary: false,
        });
    }
}

fn small_icon_btn(ui: &mut Ui, icon: &str, tooltip: &str, color: Color32) -> bool {
    let btn = egui::Button::new(RichText::new(icon).size(13.5).color(color))
        .fill(Color32::TRANSPARENT)
        .stroke(Stroke::NONE)
        .min_size(egui::vec2(26.0, 26.0));
    ui.add(btn).on_hover_text(tooltip).clicked()
}
