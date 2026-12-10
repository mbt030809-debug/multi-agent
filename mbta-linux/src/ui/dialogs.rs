use crate::clipboard::{handle_linux_paste_output, singleline_input};
use crate::git_ops::{create_worktree, inspect_git_workspace};
use crate::handoff::HandoffMode;
use crate::model::{
    AgentSession, AppThemeMode, LayoutMode, SubAgentConfig, EFFORT_LEVELS, PERMISSION_MODES,
};
use crate::storage::{load_claude_jsonl_messages, save_sessions, save_settings};
use crate::theme::Palette;
use crate::ui::common::{chip_button, path_picker_row, primary_button};
use crate::ui::file_picker::{render_file_picker, FilePickerMode, FilePickerTarget};
use crate::ui::markdown::render_markdown;
use crate::ui::{AppAction, MbtAApp};
use crate::wiki::WikiStore;
use egui::{pos2, vec2, Color32, RichText, Rounding, Sense, Stroke};

pub fn render_all_dialogs(
    app: &mut MbtAApp,
    ctx: &egui::Context,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    close_top_dialog_on_escape(app, ctx);
    render_new_session_dialog(app, ctx, palette, actions);
    render_settings_dialog(app, ctx, palette, actions);
    render_search_dialog(app, ctx, palette, actions);
    render_token_dialog(app, ctx, palette);
    render_git_dialog(app, ctx, palette, actions);
    render_handoff_dialog(app, ctx, palette);
    render_orch_editor_dialog(app, ctx, palette);
    render_wiki_dialog(app, ctx, palette, actions);
    render_rename_dialog(app, ctx, palette, actions);
    render_delete_dialog(app, ctx, palette, actions);
    render_permission_dialog(app, ctx, palette);
    render_role_dialog(app, ctx, palette);

    // 내장 파일/폴더 탐색기
    if let Some(mut picker) = app.file_picker.take() {
        let recent = app.settings.recent_dirs.clone();
        let (chosen, closed) = render_file_picker(ctx, &mut picker, &recent, palette);
        if let Some((target, path)) = chosen {
            match target {
                FilePickerTarget::NewSessionWorkDir => {
                    app.new_work_dir = path.clone();
                    app.remember_recent_dir(&path);
                }
                FilePickerTarget::SettingsClaudeBin => {
                    app.settings.claude_bin = path;
                    save_settings(&app.settings);
                    app.trigger_cli_probe(ctx);
                }
                FilePickerTarget::SettingsDefaultWorkDir => {
                    app.settings.default_work_dir = path.clone();
                    app.remember_recent_dir(&path);
                    save_settings(&app.settings);
                }
                FilePickerTarget::SettingsCustomFont => {
                    app.settings.custom_font_path = path;
                    save_settings(&app.settings);
                }
                FilePickerTarget::SettingsWikiDir => {
                    app.settings.wiki_dir = path;
                    save_settings(&app.settings);
                    app.wiki_store = WikiStore::load(&app.settings.wiki_dir);
                }
                FilePickerTarget::RenameWorkDir => {
                    app.rename_dir = path;
                }
                FilePickerTarget::ChatAttachFile => {
                    let target_sid = if app.active_pane_secondary {
                        app.secondary_session_id.clone()
                    } else {
                        app.primary_session_id.clone()
                    };
                    if let Some(sid) = target_sid {
                        let st = app.pane_states.entry(sid).or_default();
                        if !st.attachments.contains(&path) {
                            st.attachments.push(path);
                        }
                    }
                }
            }
        }
        if !closed {
            app.file_picker = Some(picker);
        }
    }
}

/// Esc 한 번에 창 하나를 닫는다 (나중에 그려지는 창부터).
fn close_top_dialog_on_escape(app: &mut MbtAApp, ctx: &egui::Context) {
    if !ctx.input(|i| i.key_pressed(egui::Key::Escape)) {
        return;
    }
    if app.file_picker.take().is_some()
        || app.pending_delete.take().is_some()
        || app.rename_session_id.take().is_some()
        || app.role_session_id.take().is_some()
        || std::mem::take(&mut app.show_wiki)
        || app.orch_editor_session_id.take().is_some()
        || app.handoff_source_id.take().is_some()
        || app.git_dialog_session_id.take().is_some()
        || std::mem::take(&mut app.show_tokens)
        || std::mem::take(&mut app.show_search)
        || std::mem::take(&mut app.show_settings)
    {
        return;
    }
    app.show_new_session = false;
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
    egui::Window::new("새 세션")
        .open(&mut open)
        .collapsible(false)
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
        .default_width(480.0)
        .show(ctx, |ui| {
            // 어차피 Claude Code 전용이므로 작업 폴더만 선택하면 바로 생성!
            let _ = path_picker_row(
                ui,
                "작업 폴더",
                &mut app.new_work_dir,
                "~/프로젝트",
                FilePickerTarget::NewSessionWorkDir,
                FilePickerMode::Directory,
                &app.settings.default_work_dir,
                None,
                palette,
                actions,
            );

            ui.add_space(4.0);
            ui.checkbox(&mut app.new_skip_permissions, "권한 자동 승인 (확인 없이 실행)");
            ui.checkbox(&mut app.new_use_worktree, "Git Worktree 분리")
                .on_hover_text("작업 폴더의 git 저장소에서 새 가지를 ~/.cache/mbta-worktrees 에 따로 만들어 작업");

            // 최근 폴더 원클릭으로 바로 세션 생성
            if !app.settings.recent_dirs.is_empty() {
                ui.add_space(4.0);
                let recent = app.settings.recent_dirs.clone();
                ui.horizontal_wrapped(|ui| {
                    for rd in recent.iter().take(5) {
                        let short = crate::model::folder_display_name(rd);
                        if chip_button(ui, &short, None, palette.text_muted, palette) {
                            app.new_work_dir = rd.clone();
                            app.new_title = short;
                            app.create_new_session();
                            return;
                        }
                    }
                });
            }

            ui.add_space(8.0);
            ui.horizontal(|ui| {
                if primary_button(ui, "만들기", true, palette) {
                    if app.new_title.trim().is_empty() {
                        app.new_title = crate::model::folder_display_name(&app.new_work_dir);
                    }
                    app.create_new_session();
                }
                if chip_button(ui, "취소", None, palette.text_muted, palette) {
                    app.show_new_session = false;
                }
            });

            // 기존 Claude 세션 불러오기는 접이식으로 깔끔하게 분리
            ui.add_space(6.0);
            egui::CollapsingHeader::new(
                RichText::new(format!("기존 세션 불러오기 ({})", app.existing_claude_sessions.len()))
                    .size(11.5)
                    .color(palette.text_muted),
            )
            .default_open(false)
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    let _ = singleline_input(ui, &mut app.existing_filter, Some(300.0), "검색...");
                    if chip_button(ui, "새로고침", None, palette.text_muted, palette) {
                        app.existing_claude_sessions = crate::storage::scan_claude_sessions(50);
                    }
                });
                ui.add_space(4.0);
                let filt = app.existing_filter.trim().to_lowercase();
                egui::ScrollArea::vertical().max_height(180.0).show(ui, |ui| {
                    let existing = app.existing_claude_sessions.clone();
                    for item in existing {
                        if !filt.is_empty()
                            && !item.title.to_lowercase().contains(&filt)
                            && !item.cwd.to_lowercase().contains(&filt)
                        {
                            continue;
                        }
                        ui.horizontal(|ui| {
                            if chip_button(ui, "열기", None, palette.primary, palette) {
                                let mut s = AgentSession::new(item.title.clone(), item.cwd.clone());
                                s.cli_session_id = item.session_id.clone();
                                s.selected_model = app.settings.default_model.clone();
                                s.selected_effort = app.settings.default_effort.clone();
                                s.permission_mode = app.settings.default_permission_mode.clone();
                                s.skip_permissions = app.new_skip_permissions;
                                s.messages = load_claude_jsonl_messages(&item.jsonl_path, 40);
                                let id = s.id.clone();
                                app.sessions.push(s);
                                app.primary_session_id = Some(id);
                                save_sessions(&app.sessions);
                                app.show_new_session = false;
                            }
                            ui.vertical(|ui| {
                                ui.label(RichText::new(&item.title).size(12.0));
                                if !item.cwd.is_empty() {
                                    ui.label(
                                        RichText::new(&item.cwd)
                                            .size(10.0)
                                            .color(palette.text_muted),
                                    );
                                }
                            });
                        });
                        ui.separator();
                    }
                });
            });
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
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
        .default_width(540.0)
        .show(ctx, |ui| {
            egui::ScrollArea::vertical().max_height(520.0).show(ui, |ui| {
                ui.label(RichText::new("세션 정렬").strong());
                ui.horizontal_wrapped(|ui| {
                    use crate::model::SessionSortMode as M;
                    for (mode, label) in [(M::Recent, "시간순 (최근 작업)"), (M::Name, "이름순"), (M::Manual, "유저 자유")] {
                        if ui.selectable_value(&mut app.settings.session_sort_mode, mode, label).changed() {
                            save_settings(&app.settings);
                        }
                    }
                });
                ui.label(
                    RichText::new("고정한 세션은 항상 위에 둡니다. 유저 자유에서는 끌어서 순서를 바꿉니다.")
                        .size(11.0)
                        .color(palette.text_muted),
                );
                ui.separator();
                ui.horizontal(|ui| {
                    ui.label("테마:");
                    ui.selectable_value(&mut app.settings.theme, AppThemeMode::Dark, "다크 (Mocha)");
                    ui.selectable_value(&mut app.settings.theme, AppThemeMode::Light, "라이트 (Latte)");
                });
                ui.horizontal(|ui| {
                    ui.label("화면 모드:");
                    let mut is_mobile = app.settings.layout_mode == LayoutMode::Mobile;
                    if ui.checkbox(&mut is_mobile, "모바일 모드").changed() {
                        app.settings.layout_mode = if is_mobile {
                            LayoutMode::Mobile
                        } else {
                            LayoutMode::Desktop
                        };
                        save_settings(&app.settings);
                    }
                });

                ui.separator();
                if path_picker_row(
                    ui,
                    "Claude CLI 경로",
                    &mut app.settings.claude_bin,
                    "which claude 결과 (예: ~/.local/bin/claude)",
                    FilePickerTarget::SettingsClaudeBin,
                    FilePickerMode::File,
                    "~/.local/bin",
                    Some("확인"),
                    palette,
                    actions,
                ) {
                    app.trigger_cli_probe(ctx);
                }
                match &app.claude_cli_status {
                    Ok(v) => {
                        ui.label(RichText::new(format!("감지됨: {}", v)).color(palette.success));
                    }
                    Err(e) => {
                        ui.label(RichText::new(format!("오류: {}", e)).color(palette.danger));
                    }
                }

                ui.add_space(6.0);
                let _ = path_picker_row(
                    ui,
                    "기본 작업 폴더",
                    &mut app.settings.default_work_dir,
                    "~",
                    FilePickerTarget::SettingsDefaultWorkDir,
                    FilePickerMode::Directory,
                    "~",
                    None,
                    palette,
                    actions,
                );

                ui.add_space(6.0);
                ui.horizontal(|ui| {
                    ui.label("기본 모델:");
                    if app.claude_cli_status.is_err() {
                        ui.label(
                            RichText::new("Claude CLI 연결 후 자동으로 읽어옵니다.")
                                .size(11.5)
                                .color(palette.text_muted),
                        );
                    } else {
                        let lbl = if app.settings.default_model.is_empty() {
                            "CLI 기본 모델".to_string()
                        } else {
                            app.settings.default_model.clone()
                        };
                        egui::ComboBox::from_id_salt("settings_default_model")
                            .selected_text(lbl)
                            .show_ui(ui, |ui| {
                                ui.selectable_value(
                                    &mut app.settings.default_model,
                                    String::new(),
                                    "CLI 기본 모델",
                                );
                                for m in &app.discovered_models {
                                    ui.selectable_value(
                                        &mut app.settings.default_model,
                                        m.clone(),
                                        m,
                                    );
                                }
                            });
                    }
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

                ui.separator();
                ui.label(RichText::new("LLM Wiki").strong());
                ui.checkbox(&mut app.settings.wiki_enabled, "자동 조회 연동");
                let _ = path_picker_row(
                    ui,
                    "위키 폴더",
                    &mut app.settings.wiki_dir,
                    "~/llm-wiki",
                    FilePickerTarget::SettingsWikiDir,
                    FilePickerMode::Directory,
                    "~",
                    None,
                    palette,
                    actions,
                );

                ui.separator();
                ui.label(RichText::new("대화 표시").strong());
                ui.checkbox(&mut app.settings.a2ui_auto_prompt, "AI에게 A2UI 자동 안내")
                    .on_hover_text("요청 시 폼·차트·카드에 A2UI 사용을 권장");
                ui.checkbox(&mut app.settings.raw_view_enabled, "대화 원문(RAW) 보기")
                    .on_hover_text("주고받는 말풍선에 가공 전 원문 확인 버튼 표시");

                ui.separator();
                crate::ui::tools_ui::settings_section(app, ui, palette);

                ui.separator();
                ui.label("추가 시스템 프롬프트");
                let out_sys = egui::TextEdit::multiline(&mut app.settings.extra_system_prompt)
                    .desired_rows(3)
                    .desired_width(f32::INFINITY)
                    .show(ui);
                handle_linux_paste_output(ui, &out_sys, &mut app.settings.extra_system_prompt);

                ui.add_space(6.0);
                let _ = path_picker_row(
                    ui,
                    "한글 폰트",
                    &mut app.settings.custom_font_path,
                    "",
                    FilePickerTarget::SettingsCustomFont,
                    FilePickerMode::File,
                    "/usr/share/fonts",
                    None,
                    palette,
                    actions,
                );

                ui.add_space(8.0);
                if primary_button(ui, "저장", true, palette) {
                    save_settings(&app.settings);
                    app.trigger_cli_probe(ctx);
                    app.show_settings = false;
                }
            });
        });
    if !open {
        save_settings(&app.settings);
        app.show_settings = false;
    }
}

/// MbtA SubAgentEditor 포팅: 오케스트레이션 및 서브 에이전트 개별 편집
fn render_orch_editor_dialog(app: &mut MbtAApp, ctx: &egui::Context, palette: &Palette) {
    let Some(sid) = app.orch_editor_session_id.clone() else {
        return;
    };
    let mut open = true;
    let mut changed = false;
    let mut close_clicked = false;
    let discovered_models_copy = app.discovered_models.clone();

    egui::Window::new("오케스트레이션 · 서브 에이전트 편집기")
        .open(&mut open)
        .collapsible(false)
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
        .default_width(540.0)
        .show(ctx, |ui| {
            let Some(session) = app.find_session_mut(&sid) else {
                return;
            };
            if ui
                .checkbox(&mut session.is_orchestration, "이 세션에서 오케스트레이션 활성화")
                .changed()
            {
                changed = true;
            }
            ui.horizontal(|ui| {
                ui.label("최대 지휘 라운드:");
                if ui
                    .add(egui::DragValue::new(&mut session.max_delegation_rounds).range(1..=8))
                    .changed()
                {
                    changed = true;
                }
            });
            ui.separator();

            if session.sub_agents.is_empty() {
                session
                    .sub_agents
                    .push(SubAgentConfig::new("s1", "일반 작업 수행"));
                changed = true;
            }

            let mut remove_idx: Option<usize> = None;
            egui::ScrollArea::vertical().max_height(300.0).show(ui, |ui| {
                for (idx, sub) in session.sub_agents.iter_mut().enumerate() {
                    egui::Frame::none()
                        .fill(palette.bg)
                        .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.5)))
                        .rounding(Rounding::same(8.0))
                        .inner_margin(egui::Margin::same(8.0))
                        .show(ui, |ui| {
                            ui.horizontal(|ui| {
                                ui.label(RichText::new(&sub.id).strong().color(palette.sky_blue));
                                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                                    if chip_button(ui, "삭제", None, palette.danger, palette) {
                                        remove_idx = Some(idx);
                                    }
                                    if chip_button(ui, "대화 초기화", None, palette.text_muted, palette) {
                                        sub.cli_session_id.clear();
                                        sub.history.clear();
                                        changed = true;
                                    }
                                });
                            });
                            ui.horizontal(|ui| {
                                ui.label("역할:");
                                let r = singleline_input(ui, &mut sub.role, Some(340.0), "예: 코드 분석 및 리뷰");
                                if r.changed() {
                                    changed = true;
                                }
                            });
                            ui.horizontal(|ui| {
                                ui.label("모델:");
                                let cur_m = if sub.model.is_empty() {
                                    "메인 모델 상속".to_string()
                                } else {
                                    sub.model.clone()
                                };
                                egui::ComboBox::from_id_salt(format!("sub_m_{}_{}", sid, idx))
                                    .selected_text(cur_m)
                                    .show_ui(ui, |ui| {
                                        if ui
                                            .selectable_value(
                                                &mut sub.model,
                                                String::new(),
                                                "메인 모델 상속",
                                            )
                                            .changed()
                                        {
                                            changed = true;
                                        }
                                        for m in &discovered_models_copy {
                                            if ui
                                                .selectable_value(&mut sub.model, m.clone(), m)
                                                .changed()
                                            {
                                                changed = true;
                                            }
                                        }
                                    });
                                ui.label("Effort:");
                                for (id, label) in EFFORT_LEVELS {
                                    if ui
                                        .selectable_value(&mut sub.effort, (*id).to_string(), *label)
                                        .changed()
                                    {
                                        changed = true;
                                    }
                                }
                            });
                        });
                    ui.add_space(4.0);
                }
            });

            if let Some(i) = remove_idx {
                if session.sub_agents.len() > 1 {
                    session.sub_agents.remove(i);
                    changed = true;
                }
            }

            ui.horizontal(|ui| {
                if chip_button(ui, "+ 서브 추가", None, palette.primary, palette)
                    && session.sub_agents.len() < 8
                {
                    let next_num = session.sub_agents.len() + 1;
                    session
                        .sub_agents
                        .push(SubAgentConfig::new(format!("s{}", next_num), ""));
                    changed = true;
                }
                if chip_button(ui, "닫기", None, palette.text_muted, palette) {
                    close_clicked = true;
                }
            });
        });

    if changed {
        save_sessions(&app.sessions);
    }
    if !open || close_clicked {
        app.orch_editor_session_id = None;
    }
}

/// 카파시 LLM Wiki 탐색 + 2D 이웃 그래프 뷰 (순수 Rust 자체 기능)
fn render_wiki_dialog(
    app: &mut MbtAApp,
    ctx: &egui::Context,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    if !app.show_wiki {
        return;
    }
    let mut open = app.show_wiki;
    egui::Window::new("LLM Wiki — 지식 탐색 및 이웃 그래프")
        .open(&mut open)
        .collapsible(false)
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
        .default_width(820.0)
        .default_height(520.0)
        .show(ctx, |ui| {
            ui.horizontal(|ui| {
                let _ = singleline_input(ui, &mut app.wiki_query, Some(260.0), "노트 제목·본문 검색...");
                if chip_button(ui, "새로고침", None, palette.text, palette) {
                    app.wiki_store = WikiStore::load(&app.settings.wiki_dir);
                }
                if chip_button(ui, "폴더 변경", None, palette.primary, palette) {
                    actions.push(AppAction::OpenFilePicker {
                        target: FilePickerTarget::SettingsWikiDir,
                        mode: FilePickerMode::Directory,
                        initial_path: app.settings.wiki_dir.clone(),
                    });
                }
                ui.label(
                    RichText::new(format!("{}건 · {}", app.wiki_store.notes.len(), app.wiki_store.root_dir))
                        .size(11.0)
                        .color(palette.text_muted),
                );
            });

            if !app.wiki_store.error.is_empty() {
                ui.label(RichText::new(&app.wiki_store.error).color(palette.danger));
            }
            ui.separator();

            let avail = ui.available_size();
            let left_w = 200.0;
            let right_w = 220.0;
            let mid_w = (avail.x - left_w - right_w - 20.0).max(240.0);

            ui.horizontal(|ui| {
                // 좌측: 노트 목록
                ui.allocate_ui(vec2(left_w, avail.y), |ui| {
                    egui::ScrollArea::vertical().id_salt("wiki_list").show(ui, |ui| {
                        let hits: Vec<(String, String)> = app
                            .wiki_store
                            .search(&app.wiki_query)
                            .into_iter()
                            .map(|n| (n.id.clone(), n.title.clone()))
                            .collect();
                        for (id, title) in hits {
                            let sel = app.wiki_selected_id.as_deref() == Some(id.as_str());
                            if ui.selectable_label(sel, RichText::new(title).size(12.0)).clicked() {
                                app.wiki_selected_id = Some(id);
                            }
                        }
                    });
                });

                ui.separator();

                // 중앙: 노트 마크다운 본문
                let selected_note = app
                    .wiki_selected_id
                    .as_deref()
                    .and_then(|id| app.wiki_store.find_by_key(id))
                    .or_else(|| app.wiki_store.notes.first())
                    .cloned();

                ui.allocate_ui(vec2(mid_w, avail.y), |ui| {
                    egui::ScrollArea::vertical().id_salt("wiki_body").show(ui, |ui| {
                        if let Some(note) = &selected_note {
                            ui.label(
                                RichText::new(&note.rel_path)
                                    .size(10.5)
                                    .color(palette.text_muted),
                            );
                            ui.add_space(4.0);
                            let _ = render_markdown(ui, &note.content, palette.text, palette);
                        } else {
                            ui.label(
                                RichText::new("표시할 위키 문서가 없습니다.")
                                    .color(palette.text_muted),
                            );
                        }
                    });
                });

                ui.separator();

                // 우측: 2D 이웃 그래프 + 링크/백링크 칩
                ui.allocate_ui(vec2(right_w, avail.y), |ui| {
                    if let Some(note) = &selected_note {
                        ui.label(RichText::new("이웃 그래프").strong().size(12.0));
                        render_wiki_mini_graph(ui, note, palette);
                        ui.add_space(6.0);

                        if !note.links.is_empty() {
                            ui.label(RichText::new("연결된 노트").size(11.0).color(palette.primary));
                            ui.horizontal_wrapped(|ui| {
                                for l in &note.links {
                                    if chip_button(ui, l, None, palette.primary, palette) {
                                        app.wiki_selected_id = Some(l.clone());
                                    }
                                }
                            });
                        }
                        if !note.backlinks.is_empty() {
                            ui.add_space(4.0);
                            ui.label(RichText::new("역링크 (Backlinks)").size(11.0).color(palette.secondary));
                            ui.horizontal_wrapped(|ui| {
                                for bl in &note.backlinks {
                                    if chip_button(ui, bl, None, palette.secondary, palette) {
                                        app.wiki_selected_id = Some(bl.clone());
                                    }
                                }
                            });
                        }
                    }
                });
            });
        });
    if !open {
        app.show_wiki = false;
    }
}

fn render_wiki_mini_graph(ui: &mut egui::Ui, note: &crate::wiki::WikiNote, palette: &Palette) {
    let (rect, _) = ui.allocate_exact_size(vec2(204.0, 170.0), Sense::hover());
    let p = ui.painter();
    p.rect_filled(rect, Rounding::same(8.0), palette.bg);
    p.rect_stroke(rect, Rounding::same(8.0), Stroke::new(1.0, palette.outline.linear_multiply(0.45)));

    let center = rect.center();
    let neighbors: Vec<(&str, Color32)> = note
        .links
        .iter()
        .map(|s| (s.as_str(), palette.primary))
        .chain(note.backlinks.iter().map(|s| (s.as_str(), palette.secondary)))
        .take(10)
        .collect();

    let radius = 58.0;
    for (idx, (label, col)) in neighbors.iter().enumerate() {
        let angle = (idx as f32) * std::f32::consts::TAU / (neighbors.len().max(1) as f32);
        let pos = pos2(center.x + angle.cos() * radius, center.y + angle.sin() * radius);
        p.line_segment([center, pos], Stroke::new(1.0, col.linear_multiply(0.5)));
        p.circle_filled(pos, 5.5, *col);
        let short: String = label.chars().take(10).collect();
        p.text(
            pos2(pos.x, pos.y + 11.0),
            egui::Align2::CENTER_TOP,
            short,
            egui::FontId::proportional(9.5),
            palette.text_muted,
        );
    }
    p.circle_filled(center, 8.5, palette.warning);
    let c_short: String = note.id.chars().take(12).collect();
    p.text(
        pos2(center.x, center.y + 13.0),
        egui::Align2::CENTER_TOP,
        c_short,
        egui::FontId::proportional(10.0),
        palette.text,
    );
}

fn render_rename_dialog(
    app: &mut MbtAApp,
    ctx: &egui::Context,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    let Some(sid) = app.rename_session_id.clone() else {
        return;
    };
    let mut open = true;
    egui::Window::new("세션 이름 · 폴더 변경")
        .open(&mut open)
        .collapsible(false)
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
        .default_width(420.0)
        .show(ctx, |ui| {
            ui.label(RichText::new("세션 이름").size(11.5).color(palette.text_muted));
            let r = singleline_input(ui, &mut app.rename_draft, None, "새 세션 이름");
            ui.add_space(4.0);
            let _ = path_picker_row(
                ui,
                "작업 폴더",
                &mut app.rename_dir,
                "~/프로젝트",
                FilePickerTarget::RenameWorkDir,
                FilePickerMode::Directory,
                &app.settings.default_work_dir,
                None,
                palette,
                actions,
            );
            ui.label(
                RichText::new("폴더를 바꾸면 Claude 대화 맥락은 새로 시작합니다.")
                    .size(11.0)
                    .color(palette.text_muted),
            );
            ui.add_space(6.0);
            let submit = primary_button(ui, "저장", true, palette)
                || (r.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter)));
            if submit && !app.rename_draft.trim().is_empty() {
                let next_title = app.rename_draft.trim().to_string();
                let next_dir = app.rename_dir.trim().to_string();
                let busy = app.is_sending(&sid);
                if let Some(s) = app.find_session_mut(&sid) {
                    s.title = next_title;
                    if !busy && s.work_dir != next_dir {
                        s.work_dir = next_dir;
                        s.worktree_path.clear();
                        s.cli_session_id.clear();
                    }
                    save_sessions(&app.sessions);
                }
                app.rename_session_id = None;
            }
        });
    if !open {
        app.rename_session_id = None;
    }
}

/// 세션 역할 설정 (안드로이드 SessionPane 의 역할 창)
fn render_role_dialog(app: &mut MbtAApp, ctx: &egui::Context, palette: &Palette) {
    let Some(sid) = app.role_session_id.clone() else {
        return;
    };
    let mut open = true;
    let mut done = false;
    egui::Window::new("세션 역할 설정")
        .open(&mut open)
        .collapsible(false)
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
        .default_width(360.0)
        .show(ctx, |ui| {
            ui.label(RichText::new("역할 (예: UI 수정, 백엔드)").size(11.5).color(palette.text_muted));
            let r = singleline_input(ui, &mut app.role_draft, None, "비우면 대화 중 자동 입력");
            ui.label(
                RichText::new("직접 입력하면 자동 요약으로 덮어쓰지 않습니다. 비우고 저장하면 자동 입력으로 돌아갑니다.")
                    .size(11.0)
                    .color(palette.text_muted),
            );
            ui.add_space(6.0);
            ui.horizontal(|ui| {
                if primary_button(ui, "저장", true, palette)
                    || (r.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter)))
                {
                    let role = app.role_draft.trim().to_string();
                    if let Some(s) = app.find_session_mut(&sid) {
                        s.role_pinned_by_user = !role.is_empty();
                        s.role = role;
                        s.auto_role_version = crate::model::AUTO_ROLE_VERSION;
                    }
                    save_sessions(&app.sessions);
                    done = true;
                }
                if chip_button(ui, "취소", None, palette.text_muted, palette) {
                    done = true;
                }
            });
        });
    if !open || done {
        app.role_session_id = None;
    }
}

fn render_delete_dialog(
    app: &mut MbtAApp,
    ctx: &egui::Context,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    let Some(sid) = app.pending_delete.clone() else {
        return;
    };
    let title = app.find_session(&sid).map(|s| s.title.clone()).unwrap_or_default();
    egui::Window::new("세션 삭제")
        .collapsible(false)
        .resizable(false)
        .anchor(egui::Align2::CENTER_CENTER, egui::vec2(0.0, 0.0))
        .show(ctx, |ui| {
            ui.label(format!("'{}' 세션을 삭제할까요?", title));
            ui.add_space(6.0);
            ui.horizontal(|ui| {
                if ui.button(RichText::new("삭제").color(palette.danger)).clicked() {
                    actions.push(AppAction::ConfirmDeleteSession(sid.clone()));
                    app.pending_delete = None;
                }
                if ui.button("취소").clicked() {
                    app.pending_delete = None;
                }
            });
        });
}

/// 실행 중 권한 요청. 닫기 버튼 없이 허용/거부만 받는다.
fn render_permission_dialog(app: &MbtAApp, ctx: &egui::Context, palette: &Palette) {
    let Some(req) = crate::claude::pending_permission() else {
        return;
    };
    let base_id = req.session_id.split(':').next().unwrap_or_default();
    let title = app.find_session(base_id).map(|s| s.title.clone()).unwrap_or_default();
    egui::Window::new("권한 확인")
        .collapsible(false)
        .resizable(false)
        .anchor(egui::Align2::CENTER_CENTER, egui::vec2(0.0, 0.0))
        .order(egui::Order::Foreground)
        .show(ctx, |ui| {
            ui.set_max_width(460.0);
            ui.label(format!("'{}' 에서 {} 도구를 실행하려고 합니다.", title, req.tool));
            egui::ScrollArea::vertical().max_height(220.0).show(ui, |ui| {
                ui.add(egui::Label::new(RichText::new(&req.detail).monospace().size(11.5)).wrap());
            });
            ui.add_space(6.0);
            ui.horizontal(|ui| {
                if primary_button(ui, "허용", true, palette) {
                    crate::claude::answer_permission(&req.id, true);
                }
                if ui.button("거부").clicked() {
                    crate::claude::answer_permission(&req.id, false);
                }
            });
        });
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
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
        .default_width(500.0)
        .show(ctx, |ui| {
            let _ = singleline_input(ui, &mut app.search_query, None, "세션 제목 또는 대화 내용 검색...");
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
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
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
            crate::ui::tools_ui::quota_section(app, ui, palette);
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

fn render_git_dialog(app: &mut MbtAApp, ctx: &egui::Context, palette: &Palette, actions: &mut Vec<AppAction>) {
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
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
        .default_width(500.0)
        .show(ctx, |ui| {
            ui.horizontal(|ui| {
                ui.label(RichText::new(&dir).size(11.5).color(palette.text_muted));
                if chip_button(ui, "새로고침", None, palette.text_muted, palette) {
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
                    ui.add(
                        egui::Label::new(
                            RichText::new(&app.git_status_cache.short_status)
                                .monospace()
                                .size(11.5),
                        )
                        .selectable(true),
                    );
                });
            } else {
                ui.label(RichText::new("작업 트리 깨끗함").color(palette.success));
            }

            ui.separator();
            crate::ui::tools_ui::git_section(app, ui, &sid, &dir, palette, actions);
            ui.separator();
            ui.label(RichText::new("워크트리 목록").strong());
            let wts = app.git_status_cache.worktrees.clone();
            for wt in wts {
                ui.horizontal(|ui| {
                    if chip_button(ui, "이 경로 사용", None, palette.primary, palette) {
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
                let _ = singleline_input(ui, &mut app.git_new_branch, None, "feat/...");
            });
            ui.horizontal(|ui| {
                ui.label("대상 경로:");
                let _ = singleline_input(ui, &mut app.git_new_wt_path, None, "../worktree-dir");
            });
            if primary_button(ui, "워크트리 생성 및 적용", true, palette) {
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

fn render_handoff_dialog(app: &mut MbtAApp, ctx: &egui::Context, palette: &Palette) {
    let Some(src_id) = app.handoff_source_id.clone() else {
        return;
    };
    let mut open = true;
    egui::Window::new("세션 전달 (Handoff)")
        .open(&mut open)
        .collapsible(false)
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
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
            let _ = singleline_input(ui, &mut app.handoff_extra, None, "예: 이 부분부터 계속 구현해줘");

            ui.add_space(8.0);
            ui.horizontal(|ui| {
                if primary_button(ui, "전달 실행", true, palette) {
                    app.execute_handoff(ctx);
                }
                if chip_button(ui, "취소", None, palette.text_muted, palette) {
                    app.handoff_source_id = None;
                }
            });
        });

    if !open {
        app.handoff_source_id = None;
    }
}
