mod claude;
mod clipboard;
mod flow;
mod git_ops;
mod handoff;
mod icons;
mod model;
mod orch;
mod quick_replies;
mod storage;
mod theme;
mod tools;
mod ui;
mod wiki;

use eframe::egui;
use std::path::Path;
use std::process::Command;

/// 리눅스 fontconfig(`fc-match`) + 표준 경로에서 한글 폰트를 찾아 로드한다.
/// 기존 egui 기본 폰트를 fallback으로 유지해 영문·기호·한글 모두 네모 깨짐을 방지한다.
fn load_system_korean_font(ctx: &egui::Context, custom_path: &str) {
    let mut candidates: Vec<String> = Vec::new();
    if !custom_path.trim().is_empty() {
        candidates.push(claude::expand_tilde(custom_path));
    }

    // 1. fontconfig(fc-match)로 시스템에 실제 설치된 한글 폰트 자동 탐색
    for pattern in [":lang=ko:style=Regular", ":lang=ko", "Noto Sans CJK KR", "NanumGothic"] {
        if let Ok(out) = Command::new("fc-match")
            .args(["-f", "%{file}", pattern])
            .output()
        {
            if out.status.success() {
                let p = String::from_utf8_lossy(&out.stdout).trim().to_string();
                if !p.is_empty() && !candidates.contains(&p) {
                    candidates.push(p);
                }
            }
        }
    }

    // 2. 주요 리눅스 배포판 표준 경로 폴백
    candidates.extend([
        "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/truetype/noto/NotoSansKR-Regular.ttf".to_string(),
        "/usr/share/fonts/truetype/nanum/NanumGothic.ttf".to_string(),
        "/usr/share/fonts/truetype/nanum/NanumBarunGothic.ttf".to_string(),
        "/usr/share/fonts/truetype/unfonts-core/UnDotum.ttf".to_string(),
        "/usr/share/fonts/google-noto-cjk/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/TTF/NotoSansCJK-Regular.ttc".to_string(),
    ]);

    for path in candidates {
        if Path::new(&path).is_file() {
            if let Ok(bytes) = std::fs::read(&path) {
                let mut fonts = egui::FontDefinitions::default();
                fonts.font_data.insert(
                    "korean_system".to_owned(),
                    egui::FontData::from_owned(bytes),
                );
                // 기본 폰트 뒤에 넣지 않고 앞에 두되, 기존 egui 폰트(Ubuntu/Hack)를 바로 뒤에 유지해
                // 한글 폰트에 없는 기호가 네모로 깨지지 않게 함
                if let Some(prop) = fonts.families.get_mut(&egui::FontFamily::Proportional) {
                    prop.insert(0, "korean_system".to_owned());
                }
                if let Some(mono) = fonts.families.get_mut(&egui::FontFamily::Monospace) {
                    mono.push("korean_system".to_owned());
                }
                ctx.set_fonts(fonts);
                return;
            }
        }
    }
}

fn main() -> eframe::Result<()> {
    let mut settings = storage::load_settings();
    if let Ok(m) = std::env::var("MBTA_DEBUG_LAYOUT") {
        if m == "mobile" {
            settings.layout_mode = model::LayoutMode::Mobile;
        } else if m == "desktop" {
            settings.layout_mode = model::LayoutMode::Desktop;
        }
    }
    if let Ok(s) = std::env::var("MBTA_DEBUG_SPLIT") {
        if s == "horiz" {
            settings.split_mode = model::SplitMode::SplitHorizontal;
        } else if s == "vert" {
            settings.split_mode = model::SplitMode::SplitVertical;
        } else if s == "single" {
            settings.split_mode = model::SplitMode::Single;
        }
    }
    let initial_size = match settings.layout_mode {
        model::LayoutMode::Desktop => egui::vec2(1240.0, 800.0),
        model::LayoutMode::Mobile => egui::vec2(460.0, 820.0),
    };

    let mut vp = egui::ViewportBuilder::default()
        .with_title("MbtA")
        .with_decorations(false) // OS 기본 창 대신 테마와 일치하는 커스텀 타이틀바 사용
        .with_inner_size(initial_size)
        .with_min_inner_size(egui::vec2(380.0, 520.0));
    if let Some(icon) = ui::common::load_window_icon() {
        vp = vp.with_icon(std::sync::Arc::new(icon));
    }
    let options = eframe::NativeOptions {
        viewport: vp,
        ..Default::default()
    };

    eframe::run_native(
        "MbtA Linux",
        options,
        Box::new(move |cc| {
            load_system_korean_font(&cc.egui_ctx, &settings.custom_font_path);
            theme::apply_theme(&cc.egui_ctx, settings.theme);
            Ok(Box::new(ui::MbtAApp::new(settings, cc.egui_ctx.clone())))
        }),
    )
}
