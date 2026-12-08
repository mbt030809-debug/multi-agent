use crate::claude::check_claude_cli;
use crate::clipboard::handle_linux_paste;
use crate::git_ops::{create_worktree, inspect_git_workspace};
use crate::handoff::HandoffMode;
use crate::model::{
    AgentSession, AppThemeMode, LayoutMode, CLAUDE_MODELS, EFFORT_LEVELS, PERMISSION_MODES,
};
use crate::storage::{load_claude_jsonl_messages, save_sessions, save_settings};
use crate::theme::Palette;
use crate::ui::file_picker::{render_file_picker, FilePickerMode, FilePickerTarget};
use crate::ui::{AppAction, MbtAApp};
use egui::RichText;

pub fn render_all_dialogs(
    app: &mut MbtAApp,
    ctx: &egui::Context,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    render_new_session_dialog(app, ctx, palette, actions);
    render_settings_dialog(app, ctx, palette, actions);
    render_search_dialog(app, ctx, palette, actions);
    render_token_dialog(app, ctx, palette);
    render_git_dialog(app, ctx, palette);
    render_handoff_dialog(app, ctx, palette);

    // 내장 파일/폴더 탐색기 다이얼로그
    if let Some(mut picker) = app.file_picker.take() {
        let (chosen, closed) = render_file_picker(ctx, &mut picker, palette);
        if let Some((target, path)) = chosen {
            match target {
                FilePickerTarget::NewSessionWorkDir => {
                    app.new_work_dir = path;
                }
                FilePickerTarget::SettingsClaudeBin => {
                    app.settings.claude_bin = path;
                    app.claude_cli_status = check_claude_cli(&app.settings.claude_bin);
                    save_settings(&app.settings);
                }
                FilePickerTarget::SettingsDefaultWorkDir => {
                    app.settings.default_work_dir = path;
                    save_settings(&app.settings);
                }
                FilePickerTarget::SettingsCustomFont => {
                    app.settings.custom_font_path = path;
                    save_settings(&app.settings);
                }
                FilePickerTarget::ChatAttachFile => {
                    let target_sid = if app.active_pane_secondary {
                        app.secondary_session_id.clone()
                    } else {
                        app.primary_session_id.clone()
                    };
                    if let Some(sid) = target_sid {
                        let st = app.pane_states.entry(sid).or_default();
                        if !st.input.is_empty() && !st.input.ends_with(' ') && !st.input.ends_with('\n') {
                            st.input.push(' ');
                        }
                        st.input.push_str(&path);
                    }
                }
            }
        }
        if !closed {
            app.file_picker = Some(picker);
        }
    }
}

fn render_new_session_dialog(
    app: &mut MbtAApp,
    ctx: &egui::Context,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    if !app.show_new_session {
        return;
    }
    let mut open = app.show_new_session;
    egui::Window::new("새 Claude Code 세션")
        .open(&mut open)
        .collapsible(false)
        .default_width(500.0)
        .show(ctx, |ui| {
            ui.label("세션 제목 (비우면 첫 메시지로 자동 지정)");
            let r1 = ui.text_edit_singleline(&mut app.new_title);
            handle_linux_paste(ui, &r1, &mut app.new_title);
            ui.add_space(6.0);

            ui.label("작업 폴더 (cwd)");
            ui.horizontal(|ui| {
                let w = (ui.available_width() - 92.0).max(160.0);
                let r2 = ui.add_sized([w, 24.0], egui::TextEdit::singleline(&mut app.new_work_dir));
                handle_linux_paste(ui, &r2, &mut app.new_work_dir);
                if ui.button("📂 찾아보기").clicked() {
                    actions.push(AppAction::OpenFilePicker {
                        target: FilePickerTarget::NewSessionWorkDir,
                        mode: FilePickerMode::Directory,
                        initial_path: app.new_work_dir.clone(),
                    });
                }
            });
            ui.add_space(6.0);

            ui.horizontal(|ui| {
                ui.checkbox(&mut app.new_is_orch, "오케스트레이션 모드 (메인 + 서브 Claude)");
                if app.new_is_orch {
                    ui.label("서브 수:");
                    ui.add(egui::DragValue::new(&mut app.new_sub_count).range(1..=5));
                }
            });
            ui.add_space(8.0);

            ui.horizontal(|ui| {
                if ui.button(RichText::new("새 세션 만들기").strong()).clicked() {
                    app.create_new_session();
                }
                if ui.button("취소").clicked() {
                    app.show_new_session = false;
                }
            });

            if !app.existing_claude_sessions.is_empty() {
                ui.separator();
                ui.label(
                    RichText::new("기존 Claude Code CLI 세션 불러오기 (~/.claude/projects)")
                        .strong()
                        .color(palette.primary),
                );
                egui::ScrollArea::vertical().max_height(220.0).show(ui, |ui| {
                    let existing = app.existing_claude_sessions.clone();
                    for item in existing {
                        ui.horizontal(|ui| {
                            if ui.button("열기").clicked() {
                                let mut s = AgentSession::new(item.title.clone(), item.cwd.clone());
                                s.cli_session_id = item.session_id.clone();
                                s.selected_model = app.settings.default_model.clone();
                                s.selected_effort = app.settings.default_effort.clone();
                                s.permission_mode = app.settings.default_permission_mode.clone();
                                s.messages = load_claude_jsonl_messages(&item.jsonl_path, 40);
                                let id = s.id.clone();
                                app.sessions.push(s);
                                app.primary_session_id = Some(id);
                                save_sessions(&app.sessions);
                                app.show_new_session = false;
                            }
                            ui.vertical(|ui| {
                                ui.label(RichText::new(&item.title).size(12.5));
                                if !item.cwd.is_empty() {
                                    ui.label(
                                        RichText::new(&item.cwd)
                                            .size(10.5)
                                            .color(palette.text_muted),
                                    );
                                }
                            });
                        });
                        ui.separator();
                    }
                });
            }
        });
    if !open {
        app.show_new_session = false;
    }
}

fn render_settings_dialog(
    app: &mut MbtAApp,
    ctx: &egui::Context,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    if !app.show_settings {
        return;
    }
    let mut open = app.show_settings;
    egui::Window::new("설정 — MbtA Linux (Claude Code)")
        .open(&mut open)
        .collapsible(false)
        .default_width(520.0)
        .show(ctx, |ui| {
            ui.horizontal(|ui| {
                ui.label("테마:");
                ui.selectable_value(&mut app.settings.theme, AppThemeMode::Dark, "다크 (Mocha)");
                ui.selectable_value(&mut app.settings.theme, AppThemeMode::Light, "라이트 (Latte)");
            });
            ui.horizontal(|ui| {
                ui.label("기본 화면 모드:");
                ui.selectable_value(
                    &mut app.settings.layout_mode,
                    LayoutMode::Desktop,
                    "데스크톱 (펼침)",
                );
                ui.selectable_value(
                    &mut app.settings.layout_mode,
                    LayoutMode::Mobile,
                    "모바일 (닫힘)",
                );
            });

            ui.separator();
            ui.label("Claude CLI 실행 파일 경로 (`~` 확장 · 자동 탐색 지원)");
            ui.horizontal(|ui| {
                let w = (ui.available_width() - 170.0).max(160.0);
                let r = ui.add_sized([w, 24.0], egui::TextEdit::singleline(&mut app.settings.claude_bin));
                handle_linux_paste(ui, &r, &mut app.settings.claude_bin);
                if ui.button("📂 찾아보기").clicked() {
                    actions.push(AppAction::OpenFilePicker {
                        target: FilePickerTarget::SettingsClaudeBin,
                        mode: FilePickerMode::File,
                        initial_path: app.settings.claude_bin.clone(),
                    });
                }
                if ui.button("연결 확인").clicked() {
                    app.claude_cli_status = check_claude_cli(&app.settings.claude_bin);
                }
            });
            match &app.claude_cli_status {
                Ok(v) => {
                    ui.label(RichText::new(format!("✓ 감지됨: {}", v)).color(palette.success));
                }
                Err(e) => {
                    ui.label(RichText::new(format!("✗ {}", e)).color(palette.danger));
                }
            }

            ui.add_space(6.0);
            ui.label("기본 작업 폴더");
            ui.horizontal(|ui| {
                let w = (ui.available_width() - 92.0).max(160.0);
                let r = ui.add_sized([w, 24.0], egui::TextEdit::singleline(&mut app.settings.default_work_dir));
                handle_linux_paste(ui, &r, &mut app.settings.default_work_dir);
                if ui.button("📂 찾아보기").clicked() {
                    actions.push(AppAction::OpenFilePicker {
                        target: FilePickerTarget::SettingsDefaultWorkDir,
                        mode: FilePickerMode::Directory,
                        initial_path: app.settings.default_work_dir.clone(),
                    });
                }
            });

            ui.add_space(6.0);
            ui.horizontal(|ui| {
                ui.label("기본 모델:");
                let lbl = CLAUDE_MODELS
                    .iter()
                    .find(|(id, _)| *id == app.settings.default_model)
                    .map(|(_, l)| *l)
                    .unwrap_or("기본값");
                egui::ComboBox::from_id_salt("settings_default_model")
                    .selected_text(lbl)
                    .show_ui(ui, |ui| {
                        for (id, label) in CLAUDE_MODELS {
                            ui.selectable_value(
                                &mut app.settings.default_model,
                                (*id).to_string(),
                                *label,
                            );
                        }
                    });
            });

            ui.horizontal(|ui| {
                ui.label("기본 Effort:");
                for (id, label) in EFFORT_LEVELS {
                    ui.selectable_value(
                        &mut app.settings.default_effort,
                        (*id).to_string(),
                        *label,
                    );
                }
            });

            ui.horizontal(|ui| {
                ui.label("권한 모드:");
                let pm_label = PERMISSION_MODES
                    .iter()
                    .find(|(id, _)| *id == app.settings.default_permission_mode)
                    .map(|(_, l)| *l)
                    .unwrap_or(&app.settings.default_permission_mode);
                egui::ComboBox::from_id_salt("settings_perm_mode")
                    .selected_text(pm_label)
                    .show_ui(ui, |ui| {
                        for (id, label) in PERMISSION_MODES {
                            ui.selectable_value(
                                &mut app.settings.default_permission_mode,
                                (*id).to_string(),
                                *label,
                            );
                        }
                    });
            });

            ui.checkbox(
                &mut app.settings.default_skip_permissions,
                "--dangerously-skip-permissions 기본 사용",
            );

            ui.add_space(6.0);
            ui.label("추가 시스템 프롬프트");
            let r_sys = ui.add(
                egui::TextEdit::multiline(&mut app.settings.extra_system_prompt)
                    .desired_rows(3)
                    .desired_width(f32::INFINITY),
            );
            handle_linux_paste(ui, &r_sys, &mut app.settings.extra_system_prompt);

            ui.add_space(6.0);
            ui.label("커스텀 한글 폰트 파일 (비우면 시스템 Noto/Nanum 자동 탐색)");
            ui.horizontal(|ui| {
                let w = (ui.available_width() - 92.0).max(160.0);
                let r = ui.add_sized([w, 24.0], egui::TextEdit::singleline(&mut app.settings.custom_font_path));
                handle_linux_paste(ui, &r, &mut app.settings.custom_font_path);
                if ui.button("📂 찾아보기").clicked() {
                    actions.push(AppAction::OpenFilePicker {
                        target: FilePickerTarget::SettingsCustomFont,
                        mode: FilePickerMode::File,
                        initial_path: if app.settings.custom_font_path.is_empty() {
                            "/usr/share/fonts".to_string()
                        } else {
                            app.settings.custom_font_path.clone()
                        },
                    });
                }
            });

            ui.add_space(8.0);
            if ui.button(RichText::new("저장").strong()).clicked() {
                save_settings(&app.settings);
                app.claude_cli_status = check_claude_cli(&app.settings.claude_bin);
                app.show_settings = false;
            }
        });
    if !open {
        save_settings(&app.settings);
        app.show_settings = false;
    }
}

fn render_search_dialog(
    app: &mut MbtAApp,
    ctx: &egui::Context,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    if !app.show_search {
        return;
    }
    let mut open = app.show_search;
    egui::Window::new("통합 검색")
        .open(&mut open)
        .collapsible(false)
        .default_width(500.0)
        .show(ctx, |ui| {
            let r = ui.text_edit_singleline(&mut app.search_query);
            handle_linux_paste(ui, &r, &mut app.search_query);
            ui.separator();
            let q = app.search_query.trim().to_lowercase();
            egui::ScrollArea::vertical().max_height(320.0).show(ui, |ui| {
                for s in &app.sessions {
                    let title_match = q.is_empty() || s.title.to_lowercase().contains(&q);
                    let msg_match = s
                        .messages
                        .iter()
                        .find(|m| !q.is_empty() && m.content.to_lowercase().contains(&q));
                    if title_match || msg_match.is_some() {
                        if ui
                            .selectable_label(false, RichText::new(&s.title).strong())
                            .clicked()
                        {
                            actions.push(AppAction::SelectSession {
                                session_id: s.id.clone(),
                                secondary: false,
                            });
                            app.show_search = false;
                        }
                        if let Some(m) = msg_match {
                            let snippet: String = m.content.chars().take(120).collect();
                            ui.label(
                                RichText::new(snippet)
                                    .size(11.5)
                                    .color(palette.text_muted),
                            );
                        }
                        ui.separator();
                    }
                }
            });
        });
    if !open {
        app.show_search = false;
    }
}

fn render_token_dialog(app: &mut MbtAApp, ctx: &egui::Context, palette: &Palette) {
    if !app.show_tokens {
        return;
    }
    let mut open = app.show_tokens;
    egui::Window::new("토큰 사용량 대시보드")
        .open(&mut open)
        .collapsible(false)
        .default_width(420.0)
        .show(ctx, |ui| {
            let mut grand_in = 0u64;
            let mut grand_out = 0u64;
            for s in &app.sessions {
                let (i, o) = s.total_tokens();
                grand_in += i;
                grand_out += o;
            }
            ui.label(
                RichText::new(format!(
                    "전체 합계: 입력 {} / 출력 {} (총 {})",
                    grand_in,
                    grand_out,
                    grand_in + grand_out
                ))
                .strong()
                .color(palette.primary),
            );
            ui.separator();
            egui::ScrollArea::vertical().max_height(280.0).show(ui, |ui| {
                for s in &app.sessions {
                    let (i, o) = s.total_tokens();
                    ui.horizontal(|ui| {
                        ui.label(&s.title);
                        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                            ui.label(
                                RichText::new(format!("in {} / out {}", i, o))
                                    .size(11.5)
                                    .color(palette.text_muted),
                            );
                        });
                    });
                }
            });
        });
    if !open {
        app.show_tokens = false;
    }
}

fn render_git_dialog(app: &mut MbtAApp, ctx: &egui::Context, palette: &Palette) {
    let Some(sid) = app.git_dialog_session_id.clone() else {
        return;
    };
    let mut open = true;
    let dir = app
        .find_session(&sid)
        .map(|s| s.effective_work_dir(&app.settings.default_work_dir))
        .unwrap_or_default();

    egui::Window::new("Git 워크스페이스")
        .open(&mut open)
        .collapsible(false)
        .default_width(500.0)
        .show(ctx, |ui| {
            ui.horizontal(|ui| {
                ui.label(RichText::new(&dir).size(11.5).color(palette.text_muted));
                if ui.small_button("새로고침").clicked() {
                    app.git_status_cache = inspect_git_workspace(&dir);
                }
            });
            ui.separator();

            if !app.git_status_cache.is_repo {
                ui.label(
                    RichText::new(if app.git_status_cache.error.is_empty() {
                        "Git 저장소가 아닙니다."
                    } else {
                        &app.git_status_cache.error
                    })
                    .color(palette.danger),
                );
                return;
            }

            ui.label(
                RichText::new(format!("브랜치: {}", app.git_status_cache.branch))
                    .strong()
                    .color(palette.primary),
            );
            if !app.git_status_cache.short_status.is_empty() {
                egui::ScrollArea::vertical().max_height(110.0).show(ui, |ui| {
                    ui.label(RichText::new(&app.git_status_cache.short_status).monospace().size(11.5));
                });
            } else {
                ui.label(RichText::new("작업 트리 깨끗함").color(palette.success));
            }

            ui.separator();
            ui.label(RichText::new("워크트리 목록").strong());
            let wts = app.git_status_cache.worktrees.clone();
            for wt in wts {
                ui.horizontal(|ui| {
                    if ui.small_button("이 경로 사용").clicked() {
                        if let Some(s) = app.find_session_mut(&sid) {
                            s.worktree_path = wt.path.clone();
                            save_sessions(&app.sessions);
                        }
                        app.git_feedback = format!("세션 작업 경로를 {} 로 변경했습니다.", wt.path);
                    }
                    ui.label(format!("[{}] {}", wt.branch, wt.path));
                });
            }

            ui.separator();
            ui.label(RichText::new("새 워크트리 만들기").strong());
            ui.horizontal(|ui| {
                ui.label("새 브랜치:");
                let r = ui.text_edit_singleline(&mut app.git_new_branch);
                handle_linux_paste(ui, &r, &mut app.git_new_branch);
            });
            ui.horizontal(|ui| {
                ui.label("대상 경로:");
                let r = ui.text_edit_singleline(&mut app.git_new_wt_path);
                handle_linux_paste(ui, &r, &mut app.git_new_wt_path);
            });
            if ui.button("워크트리 생성 및 적용").clicked() {
                let new_wt_path = app.git_new_wt_path.trim().to_string();
                match create_worktree(&dir, &app.git_new_branch, &new_wt_path) {
                    Ok(msg) => {
                        if let Some(s) = app.find_session_mut(&sid) {
                            s.worktree_path = new_wt_path;
                            save_sessions(&app.sessions);
                        }
                        app.git_feedback = msg;
                        app.git_status_cache = inspect_git_workspace(&dir);
                    }
                    Err(e) => {
                        app.git_feedback = format!("오류: {}", e);
                    }
                }
            }
            if !app.git_feedback.is_empty() {
                ui.label(RichText::new(&app.git_feedback).color(palette.warning));
            }
        });

    if !open {
        app.git_dialog_session_id = None;
    }
}

fn render_handoff_dialog(app: &mut MbtAApp, ctx: &egui::Context, _palette: &Palette) {
    let Some(src_id) = app.handoff_source_id.clone() else {
        return;
    };
    let mut open = true;
    egui::Window::new("세션 전달 (Handoff)")
        .open(&mut open)
        .collapsible(false)
        .default_width(440.0)
        .show(ctx, |ui| {
            ui.horizontal(|ui| {
                ui.label("전달 방식:");
                ui.selectable_value(&mut app.handoff_mode, HandoffMode::Full, "대화 전문");
                ui.selectable_value(&mut app.handoff_mode, HandoffMode::Summary, "최근 요약");
            });

            ui.add_space(6.0);
            ui.label("받을 세션:");
            let target_label = app
                .handoff_target_id
                .as_deref()
                .and_then(|id| app.find_session(id))
                .map(|s| s.title.clone())
                .unwrap_or_else(|| "새 세션으로 만들기".to_string());

            egui::ComboBox::from_id_salt("handoff_target_combo")
                .selected_text(target_label)
                .show_ui(ui, |ui| {
                    ui.selectable_value(&mut app.handoff_target_id, None, "새 세션으로 만들기");
                    for s in &app.sessions {
                        if s.id != src_id {
                            ui.selectable_value(
                                &mut app.handoff_target_id,
                                Some(s.id.clone()),
                                &s.title,
                            );
                        }
                    }
                });

            ui.add_space(6.0);
            ui.label("추가 지시 (선택)");
            let r = ui.text_edit_singleline(&mut app.handoff_extra);
            handle_linux_paste(ui, &r, &mut app.handoff_extra);

            ui.add_space(8.0);
            ui.horizontal(|ui| {
                if ui.button(RichText::new("전달 실행").strong()).clicked() {
                    app.execute_handoff(ctx);
                }
                if ui.button("취소").clicked() {
                    app.handoff_source_id = None;
                }
            });
        });

    if !open {
        app.handoff_source_id = None;
    }
}
