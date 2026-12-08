use crate::clipboard::singleline_input;
use crate::icons::{paint_inline_icon, IconKind};
use crate::theme::Palette;
use egui::{RichText, Ui};
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FilePickerTarget {
    NewSessionWorkDir,
    SettingsClaudeBin,
    SettingsDefaultWorkDir,
    SettingsCustomFont,
    SettingsWikiDir,
    ChatAttachFile,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FilePickerMode {
    Directory,
    File,
}

#[derive(Debug, Clone)]
pub struct FilePickerState {
    pub target: FilePickerTarget,
    pub mode: FilePickerMode,
    pub current_dir: PathBuf,
    pub path_input: String,
    pub selected_file: Option<PathBuf>,
    pub show_hidden: bool,
    pub error: String,
}

impl FilePickerState {
    pub fn open(target: FilePickerTarget, mode: FilePickerMode, initial_path: &str) -> Self {
        let expanded = expand_path(initial_path);
        let start_dir = if expanded.is_dir() {
            expanded
        } else if let Some(parent) = expanded.parent() {
            if parent.is_dir() {
                parent.to_path_buf()
            } else {
                dirs::home_dir().unwrap_or_else(|| PathBuf::from("/"))
            }
        } else {
            dirs::home_dir().unwrap_or_else(|| PathBuf::from("/"))
        };
        let path_input = start_dir.to_string_lossy().to_string();
        Self {
            target,
            mode,
            current_dir: start_dir,
            path_input,
            selected_file: None,
            show_hidden: target == FilePickerTarget::SettingsClaudeBin,
            error: String::new(),
        }
    }
}

pub fn expand_path(raw: &str) -> PathBuf {
    let t = raw.trim();
    if t == "~" {
        return dirs::home_dir().unwrap_or_else(|| PathBuf::from("/"));
    }
    if let Some(rest) = t.strip_prefix("~/") {
        if let Some(home) = dirs::home_dir() {
            return home.join(rest);
        }
    }
    PathBuf::from(t)
}

pub fn render_file_picker(
    ctx: &egui::Context,
    picker: &mut FilePickerState,
    recent_dirs: &[String],
    palette: &Palette,
) -> (Option<(FilePickerTarget, String)>, bool) {
    let mut chosen: Option<(FilePickerTarget, String)> = None;
    let mut open = true;
    let mut cancelled = false;

    let title = match picker.mode {
        FilePickerMode::Directory => "폴더 선택",
        FilePickerMode::File => "파일 선택",
    };

    egui::Window::new(title)
        .open(&mut open)
        .collapsible(false)
        .default_width(560.0)
        .default_height(440.0)
        .show(ctx, |ui| {
            // 상단 탐색 버튼
            ui.horizontal(|ui| {
                if ui.button("상위 폴더").clicked() {
                    if let Some(parent) = picker.current_dir.parent() {
                        picker.current_dir = parent.to_path_buf();
                        picker.path_input = picker.current_dir.to_string_lossy().to_string();
                        picker.selected_file = None;
                        picker.error.clear();
                    }
                }
                if ui.button("홈 (~)").clicked() {
                    if let Some(home) = dirs::home_dir() {
                        picker.current_dir = home;
                        picker.path_input = picker.current_dir.to_string_lossy().to_string();
                        picker.selected_file = None;
                        picker.error.clear();
                    }
                }
                if picker.target == FilePickerTarget::SettingsClaudeBin
                    && ui.button("claude 자동 찾기").clicked()
                {
                    let auto = crate::claude::resolve_claude_binary("");
                    let p = PathBuf::from(&auto);
                    if p.is_file() {
                        chosen = Some((picker.target, auto));
                    } else {
                        picker.error = "표준 경로에서 claude 파일을 찾지 못했습니다. 직접 선택해 주세요.".to_string();
                    }
                }
                ui.checkbox(&mut picker.show_hidden, "숨김 파일");
            });

            // 최근 폴더 빠른 이동 칩
            if !recent_dirs.is_empty() {
                ui.horizontal_wrapped(|ui| {
                    ui.label(RichText::new("최근:").size(11.0).color(palette.text_muted));
                    for rd in recent_dirs.iter().take(4) {
                        let short = crate::model::folder_display_name(rd);
                        if ui.small_button(short).on_hover_text(rd).clicked() {
                            let p = expand_path(rd);
                            if p.is_dir() {
                                picker.current_dir = p;
                                picker.path_input = picker.current_dir.to_string_lossy().to_string();
                                picker.selected_file = None;
                            }
                        }
                    }
                });
            }

            // 경로 직접 입력 바
            ui.horizontal(|ui| {
                let edit_w = (ui.available_width() - 56.0).max(160.0);
                let resp = singleline_input(ui, &mut picker.path_input, Some(edit_w), "경로 입력");
                let go = ui.button("이동").clicked()
                    || (resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter)));
                if go {
                    let p = expand_path(&picker.path_input);
                    if p.is_dir() {
                        picker.current_dir = p;
                        picker.path_input = picker.current_dir.to_string_lossy().to_string();
                        picker.selected_file = None;
                        picker.error.clear();
                    } else if p.is_file() && picker.mode == FilePickerMode::File {
                        chosen = Some((picker.target, p.to_string_lossy().to_string()));
                    } else {
                        picker.error = "경로를 찾을 수 없습니다.".to_string();
                    }
                }
            });

            if !picker.error.is_empty() {
                ui.label(RichText::new(&picker.error).size(11.5).color(palette.danger));
            }
            ui.separator();

            // 디렉토리 / 파일 목록
            let mut dirs_list: Vec<PathBuf> = Vec::new();
            let mut files_list: Vec<PathBuf> = Vec::new();
            match fs::read_dir(&picker.current_dir) {
                Ok(rd) => {
                    for entry in rd.flatten() {
                        let p = entry.path();
                        let name = p.file_name().and_then(|n| n.to_str()).unwrap_or("");
                        if !picker.show_hidden && name.starts_with('.') {
                            continue;
                        }
                        if p.is_dir() {
                            dirs_list.push(p);
                        } else if picker.mode == FilePickerMode::File {
                            files_list.push(p);
                        }
                    }
                }
                Err(e) => {
                    picker.error = format!("읽기 실패: {}", e);
                }
            }
            dirs_list.sort();
            files_list.sort();

            let list_h = (ui.available_height() - 42.0).max(180.0);
            egui::ScrollArea::vertical()
                .max_height(list_h)
                .show(ui, |ui| {
                    ui.set_min_width(ui.available_width());
                    for d in dirs_list {
                        let name = d.file_name().and_then(|n| n.to_str()).unwrap_or("");
                        let clicked = ui
                            .horizontal(|ui| {
                                paint_inline_icon(ui, IconKind::Folder, 14.0, palette.primary);
                                ui.selectable_label(false, RichText::new(name).size(12.5))
                                    .clicked()
                            })
                            .inner;
                        if clicked {
                            picker.current_dir = d;
                            picker.path_input = picker.current_dir.to_string_lossy().to_string();
                            picker.selected_file = None;
                            picker.error.clear();
                        }
                    }
                    for f in files_list {
                        let name = f.file_name().and_then(|n| n.to_str()).unwrap_or("");
                        let is_sel = picker.selected_file.as_ref() == Some(&f);
                        let resp = ui
                            .horizontal(|ui| {
                                paint_inline_icon(ui, IconKind::File, 14.0, palette.text_muted);
                                ui.selectable_label(is_sel, RichText::new(name).size(12.5))
                            })
                            .inner;
                        if resp.clicked() {
                            picker.selected_file = Some(f.clone());
                        }
                        if resp.double_clicked() {
                            chosen = Some((picker.target, f.to_string_lossy().to_string()));
                        }
                    }
                });

            ui.separator();
            render_picker_footer(ui, picker, &mut chosen, &mut cancelled);
        });

    let closed = !open || cancelled || chosen.is_some();
    (chosen, closed)
}

fn render_picker_footer(
    ui: &mut Ui,
    picker: &FilePickerState,
    chosen: &mut Option<(FilePickerTarget, String)>,
    cancelled: &mut bool,
) {
    ui.horizontal(|ui| {
        match picker.mode {
            FilePickerMode::Directory => {
                if ui.button(RichText::new("이 폴더 선택").strong()).clicked() {
                    *chosen = Some((
                        picker.target,
                        picker.current_dir.to_string_lossy().to_string(),
                    ));
                }
            }
            FilePickerMode::File => {
                let can_pick = picker
                    .selected_file
                    .as_ref()
                    .map(|p| Path::new(p).is_file())
                    .unwrap_or(false);
                if ui
                    .add_enabled(can_pick, egui::Button::new(RichText::new("파일 선택").strong()))
                    .clicked()
                {
                    if let Some(f) = &picker.selected_file {
                        *chosen = Some((picker.target, f.to_string_lossy().to_string()));
                    }
                }
            }
        }
        if ui.button("취소").clicked() {
            *cancelled = true;
        }
    });
}
