mod claude;
mod clipboard;
mod git_ops;
mod handoff;
mod icons;
mod model;
mod orch;
mod quick_replies;
mod storage;
mod theme;
mod ui;
mod wiki;

use eframe::egui;
use std::path::Path;

fn load_system_korean_font(ctx: &egui::Context, custom_path: &str) {
    let mut candidates: Vec<String> = Vec::new();
    if !custom_path.trim().is_empty() {
        candidates.push(custom_path.trim().to_string());
    }
    candidates.extend([
        "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/truetype/noto/NotoSansKR-Regular.ttf".to_string(),
        "/usr/share/fonts/truetype/nanum/NanumGothic.ttf".to_string(),
        "/usr/share/fonts/truetype/unfonts-core/UnDotum.ttf".to_string(),
        "/usr/share/fonts/google-noto-cjk/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/TTF/NotoSansCJK-Regular.ttc".to_string(),
    ]);

    for path in candidates {
        if Path::new(&path).is_file() {
            if let Ok(bytes) = std::fs::read(&path) {
                let mut fonts = egui::FontDefinitions::default();
                fonts.font_data.insert(
                    "korean_fallback".to_owned(),
                    egui::FontData::from_owned(bytes),
                );
                if let Some(prop) = fonts.families.get_mut(&egui::FontFamily::Proportional) {
                    prop.insert(0, "korean_fallback".to_owned());
                }
                if let Some(mono) = fonts.families.get_mut(&egui::FontFamily::Monospace) {
                    mono.push("korean_fallback".to_owned());
                }
                ctx.set_fonts(fonts);
                return;
            }
        }
    }
}

fn main() -> eframe::Result<()> {
    let settings = storage::load_settings();
    let initial_size = match settings.layout_mode {
        model::LayoutMode::Desktop => egui::vec2(1280.0, 820.0),
        model::LayoutMode::Mobile => egui::vec2(460.0, 840.0),
    };

    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("MbtA Linux — Claude Code")
            .with_inner_size(initial_size)
            .with_min_inner_size(egui::vec2(380.0, 520.0)),
        ..Default::default()
    };

    eframe::run_native(
        "MbtA Linux",
        options,
        Box::new(move |cc| {
            load_system_korean_font(&cc.egui_ctx, &settings.custom_font_path);
            theme::apply_theme(&cc.egui_ctx, settings.theme);
            Ok(Box::new(ui::MbtAApp::new(settings)))
        }),
    )
}
