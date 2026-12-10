use crate::clipboard::singleline_input;
use crate::icons::{paint_inline_icon, IconKind};
use crate::model::EFFORT_LEVELS;
use crate::theme::Palette;
use crate::ui::file_picker::{FilePickerMode, FilePickerTarget};
use crate::ui::AppAction;
use egui::{vec2, Color32, RichText, Rounding, Sense, Stroke, TextureHandle, Ui};

const APP_ICON_PNG: &[u8] = include_bytes!("../../assets/app_icon.png");

/// OS 윈도우/작업표시줄용 시그니처 앱 아이콘 로드
pub fn load_window_icon() -> Option<egui::IconData> {
    let img = image::load_from_memory(APP_ICON_PNG).ok()?.to_rgba8();
    let (w, h) = img.dimensions();
    Some(egui::IconData {
        rgba: img.into_raw(),
        width: w,
        height: h,
    })
}

/// egui 내부 렌더링용 시그니처 앱 아이콘 텍스처 (초기 1회만 생성해 캐싱)
pub fn load_app_icon_texture(ctx: &egui::Context) -> Option<TextureHandle> {
    let img = image::load_from_memory(APP_ICON_PNG).ok()?.to_rgba8();
    let (w, h) = img.dimensions();
    let color_img = egui::ColorImage::from_rgba_unmultiplied([w as usize, h as usize], img.as_raw());
    Some(ctx.load_texture("mbta_app_icon", color_img, egui::TextureOptions::LINEAR))
}

/// 시그니처 앱 아이콘을 둥근 모서리로 그린다 (타이틀바 · 빈 화면 중앙 공통)
pub fn paint_app_icon(ui: &mut Ui, tex: Option<&TextureHandle>, size: f32, rounding: f32) {
    let (rect, _) = ui.allocate_exact_size(vec2(size, size), Sense::hover());
    if let Some(t) = tex {
        egui::Image::new((t.id(), rect.size()))
            .rounding(Rounding::same(rounding))
            .paint_at(ui, rect);
        if rounding > 0.0 {
            ui.painter().rect_stroke(
                rect,
                Rounding::same(rounding),
                Stroke::new(1.0, Color32::from_white_alpha(28)),
            );
        }
    }
}

/// 앱 전역 통일 칩 버튼 (찾아보기 · 확인 · 새로고침 등 공통)
pub fn chip_button(
    ui: &mut Ui,
    label: &str,
    icon: Option<IconKind>,
    text_color: Color32,
    palette: &Palette,
) -> bool {
    let resp = egui::Frame::none()
        .fill(palette.surface_variant.linear_multiply(0.72))
        .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.5)))
        .rounding(Rounding::same(7.0))
        .inner_margin(egui::Margin::symmetric(8.0, 4.0))
        .show(ui, |ui| {
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 5.0;
                if let Some(k) = icon {
                    paint_inline_icon(ui, k, 13.0, text_color);
                }
                ui.label(RichText::new(label).size(11.5).color(text_color));
            });
        })
        .response
        .interact(Sense::click());
    resp.clicked()
}

/// 앱 전역 통일 강조 버튼 (저장 · 선택 · 실행 공통)
pub fn primary_button(ui: &mut Ui, label: &str, enabled: bool, palette: &Palette) -> bool {
    let fill = if enabled {
        palette.primary.linear_multiply(0.28)
    } else {
        palette.surface_variant.linear_multiply(0.3)
    };
    let stroke_col = if enabled {
        palette.primary
    } else {
        palette.outline.linear_multiply(0.3)
    };
    let text_col = if enabled {
        palette.text
    } else {
        palette.text_muted.linear_multiply(0.45)
    };
    let btn = egui::Button::new(RichText::new(label).size(12.0).strong().color(text_col))
        .fill(fill)
        .stroke(Stroke::new(1.0, stroke_col))
        .rounding(Rounding::same(7.0));
    ui.add_enabled(enabled, btn).clicked()
}

/// 경로 입력 + 통일된 '찾아보기' 버튼 단일 컴포넌트
/// (새 세션 · 설정 4곳 등 모든 경로 선택 UI가 이 함수 하나만 호출)
#[allow(clippy::too_many_arguments)]
pub fn path_picker_row(
    ui: &mut Ui,
    label: &str,
    value: &mut String,
    hint: &str,
    target: FilePickerTarget,
    mode: FilePickerMode,
    initial_fallback: &str,
    extra_btn_label: Option<&str>,
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) -> bool {
    let mut extra_clicked = false;
    ui.label(RichText::new(label).size(11.5).color(palette.text_muted));
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 6.0;
        let browse_w = 84.0;
        let extra_w = if extra_btn_label.is_some() { 56.0 } else { 0.0 };
        let input_w = (ui.available_width() - browse_w - extra_w - 8.0).max(140.0);

        let _ = singleline_input(ui, value, Some(input_w), hint);

        let icon = match mode {
            FilePickerMode::Directory => IconKind::Folder,
            FilePickerMode::File => IconKind::File,
        };
        if chip_button(ui, "찾아보기", Some(icon), palette.primary, palette) {
            let init = if value.trim().is_empty() {
                initial_fallback.to_string()
            } else {
                value.clone()
            };
            actions.push(AppAction::OpenFilePicker {
                target,
                mode,
                initial_path: init,
            });
        }

        if let Some(lbl) = extra_btn_label {
            if chip_button(ui, lbl, None, palette.text, palette) {
                extra_clicked = true;
            }
        }
    });
    extra_clicked
}

/// 모델 / Effort 드롭다운 단일 컴포넌트 (사이드바 하단 · 세션 헤더 공통)
#[allow(clippy::too_many_arguments)]
pub fn model_effort_picker(
    ui: &mut Ui,
    session_id: &str,
    selected_model: &str,
    selected_effort: &str,
    cli_connected: bool,
    discovered_models: &[String],
    palette: &Palette,
    actions: &mut Vec<AppAction>,
) {
    if !cli_connected {
        if chip_button(ui, "Claude 미연결", None, palette.danger, palette) {
            actions.push(AppAction::OpenSettingsDialog);
        }
        return;
    }

    let model_label = if selected_model.is_empty() {
        "기본 모델".to_string()
    } else {
        selected_model.chars().take(15).collect()
    };
    ui.menu_button(
        RichText::new(format!("{} v", model_label))
            .size(11.0)
            .color(palette.primary),
        |ui| {
            if ui
                .selectable_label(selected_model.is_empty(), "기본 모델")
                .clicked()
            {
                actions.push(AppAction::UpdateModel {
                    session_id: session_id.to_string(),
                    model: String::new(),
                });
                ui.close_menu();
            }
            for m in discovered_models {
                if ui.selectable_label(selected_model == m, m).clicked() {
                    actions.push(AppAction::UpdateModel {
                        session_id: session_id.to_string(),
                        model: m.clone(),
                    });
                    ui.close_menu();
                }
            }
            ui.separator();
            let draft_id = ui.make_persistent_id(("custom_model", session_id));
            let mut draft: String = ui.data(|d| d.get_temp(draft_id)).unwrap_or_default();
            let resp = ui.add(egui::TextEdit::singleline(&mut draft).hint_text("모델명 직접 입력").desired_width(150.0));
            let enter = resp.lost_focus() && ui.input(|i| i.key_pressed(egui::Key::Enter));
            if (ui.button("적용").clicked() || enter) && !draft.trim().is_empty() {
                actions.push(AppAction::UpdateModel {
                    session_id: session_id.to_string(),
                    model: draft.trim().to_string(),
                });
                draft.clear();
                ui.close_menu();
            }
            ui.data_mut(|d| d.insert_temp(draft_id, draft));
        },
    );

    let eff_text = if selected_effort.is_empty() {
        "effort"
    } else {
        selected_effort
    };
    ui.menu_button(
        RichText::new(format!("{} v", eff_text))
            .size(11.0)
            .color(palette.secondary),
        |ui| {
            for (id, label) in EFFORT_LEVELS {
                if ui.selectable_label(selected_effort == *id, *label).clicked() {
                    actions.push(AppAction::UpdateEffort {
                        session_id: session_id.to_string(),
                        effort: (*id).to_string(),
                    });
                    ui.close_menu();
                }
            }
        },
    );
}

/// 알림 배너 단일 컴포넌트 (NoticeBar)
pub fn notice_banner(
    ui: &mut Ui,
    text: &str,
    text_color: Color32,
    action_label: Option<&str>,
    palette: &Palette,
) -> bool {
    let mut clicked = false;
    egui::Frame::none()
        .fill(palette.surface)
        .stroke(Stroke::new(1.0, text_color.linear_multiply(0.45)))
        .inner_margin(egui::Margin::symmetric(10.0, 4.0))
        .show(ui, |ui| {
            ui.set_min_width(ui.available_width());
            ui.horizontal(|ui| {
                ui.label(RichText::new(text).size(11.5).color(text_color));
                if let Some(lbl) = action_label {
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        if chip_button(ui, lbl, None, palette.text, palette) {
                            clicked = true;
                        }
                    });
                }
            });
        });
    clicked
}
