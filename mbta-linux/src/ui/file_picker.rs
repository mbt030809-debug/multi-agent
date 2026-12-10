use crate::clipboard::singleline_input;
use crate::icons::{paint_inline_icon, IconKind};
use crate::theme::Palette;
use crate::ui::common::{chip_button, primary_button};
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
    RenameWorkDir,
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
    pub new_folder_name: String,
    // 프레임당 디스크 I/O를 없애기 위한 디렉토리 목록 캐시
    cached_dirs: Vec<PathBuf>,
    cached_files: Vec<PathBuf>,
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
        let mut st = Self {
            target,
            mode,
            current_dir: start_dir,
            path_input,
            selected_file: None,
            show_hidden: target == FilePickerTarget::SettingsClaudeBin,
            error: String::new(),
            new_folder_name: String::new(),
            cached_dirs: Vec::new(),
            cached_files: Vec::new(),
        };
        st.reload_entries();
        st
    }

    pub fn reload_entries(&mut self) {
        self.cached_dirs.clear();
        self.cached_files.clear();
        self.error.clear();
        match fs::read_dir(&self.current_dir) {
            Ok(rd) => {
                for entry in rd.flatten() {
                    let p = entry.path();
                    let name = p.file_name().and_then(|n| n.to_str()).unwrap_or("");
                    if !self.show_hidden && name.starts_with('.') {
                        continue;
                    }
                    if p.is_dir() {
                        self.cached_dirs.push(p);
                    } else if self.mode == FilePickerMode::File {
                        self.cached_files.push(p);
                    }
                }
                self.cached_dirs.sort();
                self.cached_files.sort();
            }
            Err(e) => {
                self.error = format!("읽기 실패: {}", e);
            }
        }
    }

    fn navigate(&mut self, next: PathBuf) {
        self.current_dir = next;
        self.path_input = self.current_dir.to_string_lossy().to_string();
        self.selected_file = None;
        self.reload_entries();
    }
}

/// 지금 폴더 안에 새 폴더를 만든다 (이미 있으면 실패)
pub fn create_child_dir(parent: &Path, name: &str) -> Result<PathBuf, String> {
    let name = name.trim();
    if name.is_empty() || name == "." || name == ".." || name.contains('/') {
        return Err("폴더 이름을 확인해 주세요".to_string());
    }
    let p = parent.join(name);
    fs::create_dir(&p).map_err(|e| format!("새 폴더를 만들지 못했습니다: {}", e))?;
    Ok(p)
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
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
        .default_width(540.0)
        .default_height(420.0)
        .show(ctx, |ui| {
            ui.horizontal(|ui| {
                if chip_button(ui, "상위", Some(IconKind::Up), palette.text, palette) {
                    if let Some(parent) = picker.current_dir.parent().map(|p| p.to_path_buf()) {
                        picker.navigate(parent);
                    }
                }
                if chip_button(ui, "홈", Some(IconKind::Home), palette.text, palette) {
                    if let Some(home) = dirs::home_dir() {
                        picker.navigate(home);
                    }
                }
                if chip_button(ui, "새로고침", None, palette.text_muted, palette) {
                    picker.reload_entries();
                }
                if picker.target == FilePickerTarget::SettingsClaudeBin
                    && chip_button(ui, "자동 찾기", None, palette.primary, palette)
                {
                    let auto = crate::claude::resolve_claude_binary("");
                    let p = PathBuf::from(&auto);
                    if p.is_file() {
                        chosen = Some((picker.target, auto));
                    } else {
                        picker.error = "표준 경로에 claude 없음".to_string();
                    }
                }
                if ui.checkbox(&mut picker.show_hidden, "숨김").changed() {
                    picker.reload_entries();
                }
            });

            if !recent_dirs.is_empty() {
                ui.horizontal_wrapped(|ui| {
                    for rd in recent_dirs.iter().take(4) {
                        let short = crate::model::folder_display_name(rd);
                        if chip_button(ui, &short, None, palette.text_muted, palette) {
                            let p = expand_path(rd);
                            if p.is_dir() {
                                picker.navigate(p);
                            }
                        }
                    }
                });
            }

            ui.horizontal(|ui| {
                let edit_w = (ui.available_width() - 56.0).max(160.0);
                let resp = singleline_input(ui, &mut picker.path_input, Some(edit_w), "경로");
                let go = chip_button(ui, "이동", None, palette.primary, palette)
                    || (resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter)));
                if go {
                    let p = expand_path(&picker.path_input);
                    if p.is_dir() {
                        picker.navigate(p);
                    } else if p.is_file() && picker.mode == FilePickerMode::File {
                        chosen = Some((picker.target, p.to_string_lossy().to_string()));
                    } else {
                        picker.error = "경로 없음".to_string();
                    }
                }
            });

            if picker.mode == FilePickerMode::Directory {
                ui.horizontal(|ui| {
                    let edit_w = (ui.available_width() - 80.0).max(160.0);
                    let resp = singleline_input(ui, &mut picker.new_folder_name, Some(edit_w), "새 폴더 이름");
                    let make = chip_button(ui, "새 폴더", Some(IconKind::Plus), palette.primary, palette)
                        || (resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter)));
                    if make {
                        match create_child_dir(&picker.current_dir, &picker.new_folder_name) {
                            Ok(p) => {
                                picker.new_folder_name.clear();
                                picker.navigate(p);
                            }
                            Err(e) => picker.error = e,
                        }
                    }
                });
            }

            if !picker.error.is_empty() {
                ui.label(RichText::new(&picker.error).size(11.5).color(palette.danger));
            }
            ui.separator();

            let mut next_dir: Option<PathBuf> = None;
            let list_h = (ui.available_height() - 42.0).max(180.0);
            egui::ScrollArea::vertical()
                .max_height(list_h)
                .show(ui, |ui| {
                    ui.set_min_width(ui.available_width());
                    for d in &picker.cached_dirs {
                        let name = d.file_name().and_then(|n| n.to_str()).unwrap_or("");
                        let clicked = ui
                            .horizontal(|ui| {
                                paint_inline_icon(ui, IconKind::Folder, 14.0, palette.primary);
                                ui.selectable_label(false, RichText::new(name).size(12.5))
                                    .clicked()
                            })
                            .inner;
                        if clicked {
                            next_dir = Some(d.clone());
                        }
                    }
                    for f in &picker.cached_files {
                        let name = f.file_name().and_then(|n| n.to_str()).unwrap_or("");
                        let is_sel = picker.selected_file.as_ref() == Some(f);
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
            if let Some(nd) = next_dir {
                picker.navigate(nd);
            }

            ui.separator();
            render_picker_footer(ui, picker, &mut chosen, &mut cancelled, palette);
        });

    let closed = !open || cancelled || chosen.is_some();
    (chosen, closed)
}

fn render_picker_footer(
    ui: &mut Ui,
    picker: &FilePickerState,
    chosen: &mut Option<(FilePickerTarget, String)>,
    cancelled: &mut bool,
    palette: &Palette,
) {
    ui.horizontal(|ui| {
        match picker.mode {
            FilePickerMode::Directory => {
                if primary_button(ui, "이 폴더 선택", true, palette) {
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
                if primary_button(ui, "선택", can_pick, palette) {
                    if let Some(f) = &picker.selected_file {
                        *chosen = Some((picker.target, f.to_string_lossy().to_string()));
                    }
                }
            }
        }
        if chip_button(ui, "취소", None, palette.text_muted, palette) {
            *cancelled = true;
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn new_folder_is_created_once_inside_parent() {
        let base = std::env::temp_dir().join(format!("bh-mkdir-{}", uuid::Uuid::new_v4().simple()));
        fs::create_dir_all(&base).unwrap();
        let p = create_child_dir(&base, " 새 폴더 ").unwrap();
        assert_eq!(p, base.join("새 폴더"));
        assert!(p.is_dir());
        assert!(create_child_dir(&base, "새 폴더").is_err());
        assert!(create_child_dir(&base, "../밖").is_err());
        assert!(create_child_dir(&base, "").is_err());
    }
}
