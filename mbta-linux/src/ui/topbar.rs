use crate::model::{group_sessions_by_folder, SessionNavEntry};
use crate::theme::Palette;
use crate::ui::{AppAction, MbtAApp};
use egui::{RichText, Ui};

/// 모바일 모드 (앱 닫힘 / 세로모드 상단 탭 바)
pub fn render_mobile_topbar(
    app: &mut MbtAApp,
    ui: &mut Ui,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    // 1줄: 데스크톱 모드(펼침) 전환 버튼 + 주요 도구
    ui.horizontal(|ui| {
        if ui
            .button(RichText::new("🖥 데스크톱").size(12.0).strong())
            .on_hover_text("데스크톱 모드(펼침 사이드바)로 전환 (Ctrl+M)")
            .clicked()
        {
            actions.push(AppAction::ToggleLayoutMode);
        }
        if ui
            .button(RichText::new("+ 새 세션").size(12.0))
            .clicked()
        {
            actions.push(AppAction::OpenNewSessionDialog);
        }
        if ui
            .button(RichText::new(format!("⊞ {}", app.settings.split_mode.label())).size(12.0))
            .clicked()
        {
            actions.push(AppAction::CycleSplitMode);
        }
        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            if ui.button("⚙").on_hover_text("설정").clicked() {
                actions.push(AppAction::OpenSettingsDialog);
            }
            if ui.button("📊").on_hover_text("토큰 사용량").clicked() {
                actions.push(AppAction::OpenTokenDialog);
            }
            if ui.button("🔍").on_hover_text("통합 검색").clicked() {
                actions.push(AppAction::OpenSearchDialog);
            }
        });
    });

    ui.add_space(4.0);

    // 2줄: 가로 스크롤 세션 탭 (폴더 묶음 지원)
    let entries = group_sessions_by_folder(&app.sessions);
    let primary_id = app.primary_session_id.clone();

    egui::ScrollArea::horizontal()
        .id_salt("mobile_session_tabs")
        .show(ui, |ui| {
            ui.horizontal(|ui| {
                for entry in entries {
                    match entry {
                        SessionNavEntry::Single(sid) => {
                            if let Some(s) = app.find_session(&sid) {
                                let selected = primary_id.as_deref() == Some(&sid);
                                let dot = if app.is_sending(&sid) {
                                    "● "
                                } else if app.unread_done.contains(&sid) {
                                    "★ "
                                } else {
                                    ""
                                };
                                let label = format!("{}{}", dot, s.title);
                                if ui
                                    .selectable_label(selected, RichText::new(label).size(12.0))
                                    .clicked()
                                {
                                    actions.push(AppAction::SelectSession {
                                        session_id: sid,
                                        secondary: false,
                                    });
                                }
                            }
                        }
                        SessionNavEntry::FolderGroup {
                            label, session_ids, ..
                        } => {
                            let has_active = session_ids
                                .iter()
                                .any(|id| primary_id.as_deref() == Some(id.as_str()));
                            let menu_label = format!("📁 {} ({})", label, session_ids.len());
                            ui.menu_button(
                                RichText::new(menu_label)
                                    .size(12.0)
                                    .color(if has_active {
                                        palette.primary
                                    } else {
                                        palette.text
                                    }),
                                |ui| {
                                    for sid in session_ids {
                                        if let Some(s) = app.find_session(&sid) {
                                            let sel = primary_id.as_deref() == Some(&sid);
                                            if ui.selectable_label(sel, &s.title).clicked() {
                                                actions.push(AppAction::SelectSession {
                                                    session_id: sid,
                                                    secondary: false,
                                                });
                                                ui.close_menu();
                                            }
                                        }
                                    }
                                },
                            );
                        }
                    }
                }
            });
        });
}
