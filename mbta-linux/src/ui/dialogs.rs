use crate::claude::{check_claude_cli, discover_claude_models};
use crate::clipboard::{handle_linux_paste_output, singleline_input};
use crate::git_ops::{create_worktree, inspect_git_workspace};
use crate::handoff::HandoffMode;
use crate::model::{
    AgentSession, AppThemeMode, LayoutMode, SubAgentConfig, EFFORT_LEVELS, PERMISSION_MODES,
};
use crate::storage::{load_claude_jsonl_messages, save_sessions, save_settings};
use crate::theme::Palette;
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
    render_new_session_dialog(app, ctx, palette, actions);
    render_settings_dialog(app, ctx, palette, actions);
    render_search_dialog(app, ctx, palette, actions);
    render_token_dialog(app, ctx, palette);
    render_git_dialog(app, ctx, palette);
    render_handoff_dialog(app, ctx, palette);
    render_orch_editor_dialog(app, ctx, palette);
    render_wiki_dialog(app, ctx, palette, actions);
    render_rename_dialog(app, ctx);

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
                    app.claude_cli_status = check_claude_cli(&app.settings.claude_bin);
                    app.discovered_models = discover_claude_models(&app.settings.claude_bin);
                    save_settings(&app.settings);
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
        .default_width(520.0)
        .show(ctx, |ui| {
            ui.label("세션 제목 (비우면 첫 메시지로 자동 지정)");
            let _ = singleline_input(ui, &mut app.new_title, None, "예: API 버그 수정");
            ui.add_space(6.0);

            ui.label("작업 폴더 (cwd)");
            ui.horizontal(|ui| {
                let w = (ui.available_width() - 88.0).max(160.0);
                let _ = singleline_input(ui, &mut app.new_work_dir, Some(w), "~/프로젝트");
                if ui.button("찾아보기").clicked() {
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

            ui.separator();
            ui.horizontal(|ui| {
                ui.label(
                    RichText::new("기존 Claude Code CLI 세션 불러오기 (~/.claude/projects)")
                        .strong()
                        .color(palette.primary),
                );
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui.small_button("새로고침").clicked() {
                        app.existing_claude_sessions = crate::storage::scan_claude_sessions(50);
                    }
                });
            });
            let _ = singleline_input(ui, &mut app.existing_filter, None, "기존 세션 제목·경로 필터...");
            ui.add_space(4.0);

            let filt = app.existing_filter.trim().to_lowercase();
            egui::ScrollArea::vertical().max_height(210.0).show(ui, |ui| {
                let existing = app.existing_claude_sessions.clone();
                let mut count = 0;
                for item in existing {
                    if !filt.is_empty()
                        && !item.title.to_lowercase().contains(&filt)
                        && !item.cwd.to_lowercase().contains(&filt)
                    {
                        continue;
                    }
                    count += 1;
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
                if count == 0 {
                    ui.label(
                        RichText::new("표시할 기존 Claude CLI 세션이 없습니다.")
                            .size(11.5)
                            .color(palette.text_muted),
                    );
                }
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
        .default_width(540.0)
        .show(ctx, |ui| {
            egui::ScrollArea::vertical().max_height(520.0).show(ui, |ui| {
                ui.horizontal(|ui| {
                    ui.label("테마:");
                    ui.selectable_value(&mut app.settings.theme, AppThemeMode::Dark, "다크 (Mocha)");
                    ui.selectable_value(&mut app.settings.theme, AppThemeMode::Light, "라이트 (Latte)");
                });
                ui.horizontal(|ui| {
                    ui.label("화면 모드:");
                    let mut is_mobile = app.settings.layout_mode == LayoutMode::Mobile;
                    if ui
                        .checkbox(&mut is_mobile, "모바일 모드 (닫힘: 세션 탭을 상단에 배치)")
                        .changed()
                    {
                        app.settings.layout_mode = if is_mobile {
                            LayoutMode::Mobile
                        } else {
                            LayoutMode::Desktop
                        };
                        save_settings(&app.settings);
                    }
                });

                ui.separator();
                // Claude Code 연결 가이드 박스
                egui::Frame::none()
                    .fill(palette.bg)
                    .stroke(Stroke::new(1.0, palette.primary.linear_multiply(0.45)))
                    .rounding(Rounding::same(8.0))
                    .inner_margin(egui::Margin::same(8.0))
                    .show(ui, |ui| {
                        ui.set_min_width(ui.available_width());
                        ui.label(RichText::new("Claude Code 연결 가이드").strong().size(12.0).color(palette.primary));
                        ui.label(RichText::new("- 연결 대상: 리눅스에 설치된 `claude` CLI 실행 파일 (예: ~/.local/bin/claude)").size(11.0));
                        ui.label(RichText::new("- 경로 확인: 터미널에서 `which claude` 입력 후 아래에 넣거나 '찾아보기'로 선택").size(11.0));
                        ui.label(RichText::new("- 미설치 시: `npm install -g @anthropic-ai/claude-code` 설치 후 `claude login`").size(11.0).color(palette.text_muted));
                    });
                ui.add_space(6.0);

                ui.label("Claude CLI 실행 파일 경로");
                ui.horizontal(|ui| {
                    let w = (ui.available_width() - 160.0).max(160.0);
                    let _ = singleline_input(ui, &mut app.settings.claude_bin, Some(w), "which claude 결과 입력");
                    if ui.button("찾아보기").clicked() {
                        actions.push(AppAction::OpenFilePicker {
                            target: FilePickerTarget::SettingsClaudeBin,
                            mode: FilePickerMode::File,
                            initial_path: app.settings.claude_bin.clone(),
                        });
                    }
                    if ui.button("연결 확인").clicked() {
                        app.claude_cli_status = check_claude_cli(&app.settings.claude_bin);
                        app.discovered_models = discover_claude_models(&app.settings.claude_bin);
                    }
                });
                match &app.claude_cli_status {
                    Ok(v) => {
                        ui.label(RichText::new(format!("감지됨: {}", v)).color(palette.success));
                    }
                    Err(e) => {
                        ui.label(RichText::new(format!("오류: {}", e)).color(palette.danger));
                    }
                }

                ui.add_space(6.0);
                ui.label("기본 작업 폴더");
                ui.horizontal(|ui| {
                    let w = (ui.available_width() - 88.0).max(160.0);
                    let _ = singleline_input(ui, &mut app.settings.default_work_dir, Some(w), "~");
                    if ui.button("찾아보기").clicked() {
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
                ui.label(RichText::new("카파시 LLM Wiki 설정 (자체 로컬 마크다운 엔진)").strong());
                ui.checkbox(&mut app.settings.wiki_enabled, "AI 대화에 LLM Wiki 자동 조회 연동");
                ui.horizontal(|ui| {
                    let w = (ui.available_width() - 88.0).max(160.0);
                    let _ = singleline_input(ui, &mut app.settings.wiki_dir, Some(w), "~/llm-wiki");
                    if ui.button("찾아보기").clicked() {
                        actions.push(AppAction::OpenFilePicker {
                            target: FilePickerTarget::SettingsWikiDir,
                            mode: FilePickerMode::Directory,
                            initial_path: app.settings.wiki_dir.clone(),
                        });
                    }
                });

                ui.separator();
                ui.label("추가 시스템 프롬프트");
                let out_sys = egui::TextEdit::multiline(&mut app.settings.extra_system_prompt)
                    .desired_rows(3)
                    .desired_width(f32::INFINITY)
                    .show(ui);
                handle_linux_paste_output(ui, &out_sys, &mut app.settings.extra_system_prompt);

                ui.add_space(6.0);
                ui.label("커스텀 한글 폰트 파일 (비우면 시스템 Noto/Nanum 자동 탐색)");
                ui.horizontal(|ui| {
                    let w = (ui.available_width() - 88.0).max(160.0);
                    let _ = singleline_input(ui, &mut app.settings.custom_font_path, Some(w), "");
                    if ui.button("찾아보기").clicked() {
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
                    app.discovered_models = discover_claude_models(&app.settings.claude_bin);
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
                                    if ui.small_button("삭제").clicked() {
                                        remove_idx = Some(idx);
                                    }
                                    if ui.small_button("대화 초기화").clicked() {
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
                if ui.button("+ 서브 추가").clicked() && session.sub_agents.len() < 8 {
                    let next_num = session.sub_agents.len() + 1;
                    session
                        .sub_agents
                        .push(SubAgentConfig::new(format!("s{}", next_num), ""));
                    changed = true;
                }
                if ui.button("닫기").clicked() {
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
        .default_width(820.0)
        .default_height(520.0)
        .show(ctx, |ui| {
            ui.horizontal(|ui| {
                let _ = singleline_input(ui, &mut app.wiki_query, Some(260.0), "노트 제목·본문 검색...");
                if ui.button("새로고침").clicked() {
                    app.wiki_store = WikiStore::load(&app.settings.wiki_dir);
                }
                if ui.button("폴더 변경").clicked() {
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
                                    if ui.small_button(l).clicked() {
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
                                    if ui.small_button(bl).clicked() {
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

fn render_rename_dialog(app: &mut MbtAApp, ctx: &egui::Context) {
    let Some(sid) = app.rename_session_id.clone() else {
        return;
    };
    let mut open = true;
    egui::Window::new("세션 이름 변경")
        .open(&mut open)
        .collapsible(false)
        .default_width(340.0)
        .show(ctx, |ui| {
            let r = singleline_input(ui, &mut app.rename_draft, None, "새 세션 이름");
            let submit = ui.button("저장").clicked()
                || (r.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter)));
            if submit && !app.rename_draft.trim().is_empty() {
                let next_title = app.rename_draft.trim().to_string();
                if let Some(s) = app.find_session_mut(&sid) {
                    s.title = next_title;
                    save_sessions(&app.sessions);
                }
                app.rename_session_id = None;
            }
        });
    if !open {
        app.rename_session_id = None;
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
                let _ = singleline_input(ui, &mut app.git_new_branch, None, "feat/...");
            });
            ui.horizontal(|ui| {
                ui.label("대상 경로:");
                let _ = singleline_input(ui, &mut app.git_new_wt_path, None, "../worktree-dir");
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
            let _ = singleline_input(ui, &mut app.handoff_extra, None, "예: 이 부분부터 계속 구현해줘");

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
