use crate::model::{
    group_sessions_by_folder, SessionNavEntry, CLAUDE_MODELS, EFFORT_LEVELS,
};
use crate::theme::Palette;
use crate::ui::{AppAction, MbtAApp};
use egui::{Color32, RichText, Rounding, Stroke, Ui};

/// 데스크톱 모드 (앱 펼침 / 가로모드 좌측 사이드바)
pub fn render_desktop_sidebar(
    app: &mut MbtAApp,
    ui: &mut Ui,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    // 상단 도구 줄: 모바일 모드 전환 버튼 + 분할 + 검색 + 토큰 + 설정
    ui.horizontal(|ui| {
        if ui
            .button(RichText::new("📱 모바일").size(12.0))
            .on_hover_text("모바일 모드(닫힘 레이아웃)로 전환 (Ctrl+M)")
            .clicked()
        {
            actions.push(AppAction::ToggleLayoutMode);
        }
        if ui
            .button(RichText::new(format!("⊞ {}", app.settings.split_mode.label())).size(12.0))
            .on_hover_text("화면 분할 전환 (단일 / 좌우 / 상하)")
            .clicked()
        {
            actions.push(AppAction::CycleSplitMode);
        }
        if ui
            .button(RichText::new("🔍").size(12.0))
            .on_hover_text("통합 검색 (Ctrl+F)")
            .clicked()
        {
            actions.push(AppAction::OpenSearchDialog);
        }
        if ui
            .button(RichText::new("📊").size(12.0))
            .on_hover_text("토큰 사용량")
            .clicked()
        {
            actions.push(AppAction::OpenTokenDialog);
        }
        if ui
            .button(RichText::new("⚙").size(12.0))
            .on_hover_text("설정")
            .clicked()
        {
            actions.push(AppAction::OpenSettingsDialog);
        }
    });

    ui.add_space(4.0);
    // Claude Code 연결 상태 배지
    match &app.claude_cli_status {
        Ok(ver) => {
            ui.label(
                RichText::new(format!("● Claude Code ({})", ver))
                    .size(11.0)
                    .color(palette.success),
            );
        }
        Err(_) => {
            ui.label(
                RichText::new("● Claude CLI 미감지 (설정 확인)")
                    .size(11.0)
                    .color(palette.danger),
            );
        }
    }
    ui.separator();

    // 새 세션 버튼
    if ui
        .add_sized(
            [ui.available_width(), 28.0],
            egui::Button::new(RichText::new("+ 새 Claude 세션").strong()),
        )
        .clicked()
    {
        actions.push(AppAction::OpenNewSessionDialog);
    }
    ui.add_space(6.0);

    // 세션 목록 (폴더 자동 묶음)
    let entries = group_sessions_by_folder(&app.sessions);
    let primary_id = app.primary_session_id.clone();
    let secondary_id = app.secondary_session_id.clone();
    let list_height = (ui.available_height() - 92.0).max(120.0);

    egui::ScrollArea::vertical()
        .max_height(list_height)
        .show(ui, |ui| {
            for entry in entries {
                match entry {
                    SessionNavEntry::Single(sid) => {
                        render_session_row(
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
                        let expanded = app.expanded_folder_key.as_deref() == Some(&folder_key);
                        let arrow = if expanded { "▾" } else { "▸" };
                        let header = format!("{} 📁 {} ({})", arrow, label, session_ids.len());
                        if ui
                            .selectable_label(expanded, RichText::new(header).strong().size(12.5))
                            .clicked()
                        {
                            app.expanded_folder_key = if expanded {
                                None
                            } else {
                                Some(folder_key.clone())
                            };
                        }
                        if expanded {
                            for sid in session_ids {
                                render_session_row(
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
        });

    ui.separator();

    // 하단: 현재 선택된 세션의 모델 / effort 선택 (MbtA LandscapeSidebar 하단)
    if let Some(pid) = primary_id {
        if let Some(session) = app.find_session(&pid).cloned() {
            ui.label(
                RichText::new("모델 / Effort")
                    .size(11.0)
                    .color(palette.text_muted),
            );
            let current_model_label = CLAUDE_MODELS
                .iter()
                .find(|(id, _)| *id == session.selected_model)
                .map(|(_, l)| *l)
                .unwrap_or_else(|| {
                    if session.selected_model.is_empty() {
                        "기본값"
                    } else {
                        &session.selected_model
                    }
                });

            egui::ComboBox::from_id_salt("sidebar_model_combo")
                .width(ui.available_width())
                .selected_text(current_model_label)
                .show_ui(ui, |ui| {
                    for (id, label) in CLAUDE_MODELS {
                        if ui
                            .selectable_label(session.selected_model == *id, *label)
                            .clicked()
                        {
                            actions.push(AppAction::UpdateModel {
                                session_id: pid.clone(),
                                model: (*id).to_string(),
                            });
                        }
                    }
                });

            ui.add_space(4.0);
            ui.horizontal_wrapped(|ui| {
                for (id, label) in EFFORT_LEVELS {
                    let selected = session.selected_effort == *id;
                    if ui.selectable_label(selected, RichText::new(*label).size(11.5)).clicked() {
                        actions.push(AppAction::UpdateEffort {
                            session_id: pid.clone(),
                            effort: (*id).to_string(),
                        });
                    }
                }
            });
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn render_session_row(
    app: &MbtAApp,
    ui: &mut Ui,
    sid: &str,
    is_primary: bool,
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

    let bg = if is_primary {
        palette.primary.linear_multiply(0.22)
    } else if is_secondary {
        palette.secondary.linear_multiply(0.18)
    } else {
        Color32::TRANSPARENT
    };

    let stroke = if is_primary {
        Stroke::new(1.0, palette.primary)
    } else {
        Stroke::NONE
    };

    egui::Frame::none()
        .fill(bg)
        .stroke(stroke)
        .rounding(Rounding::same(6.0))
        .inner_margin(egui::Margin {
            left: if indented { 16.0 } else { 6.0 },
            right: 4.0,
            top: 4.0,
            bottom: 4.0,
        })
        .show(ui, |ui| {
            ui.horizontal(|ui| {
                let status_dot = if sending {
                    RichText::new("●").color(palette.warning)
                } else if unread {
                    RichText::new("●").color(palette.success)
                } else if s.is_orchestration {
                    RichText::new("◈").color(palette.secondary)
                } else {
                    RichText::new("○").color(palette.text_muted)
                };
                ui.label(status_dot);

                let title_text = RichText::new(&s.title).size(12.5);
                let resp = ui.add(
                    egui::Label::new(title_text)
                        .truncate()
                        .sense(egui::Sense::click()),
                );
                if resp.clicked() {
                    actions.push(AppAction::SelectSession {
                        session_id: sid.to_string(),
                        secondary: false,
                    });
                }
                if resp.secondary_clicked() {
                    actions.push(AppAction::SelectSession {
                        session_id: sid.to_string(),
                        secondary: true,
                    });
                }

                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui
                        .small_button("×")
                        .on_hover_text("세션 닫기")
                        .clicked()
                    {
                        actions.push(AppAction::DeleteSession(sid.to_string()));
                    }
                    if ui.small_button("↓").on_hover_text("아래로 이동").clicked() {
                        actions.push(AppAction::MoveSession {
                            session_id: sid.to_string(),
                            up: false,
                        });
                    }
                    if ui.small_button("↑").on_hover_text("위로 이동").clicked() {
                        actions.push(AppAction::MoveSession {
                            session_id: sid.to_string(),
                            up: true,
                        });
                    }
                });
            });
        });
    ui.add_space(2.0);
}
