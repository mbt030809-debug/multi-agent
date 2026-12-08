use crate::model::AppThemeMode;
use egui::{Color32, Rounding, Stroke, Visuals};

#[derive(Debug, Clone, Copy)]
pub struct Palette {
    pub primary: Color32,
    pub secondary: Color32,
    pub sky_blue: Color32,
    pub bg: Color32,
    pub surface: Color32,
    pub surface_variant: Color32,
    pub text: Color32,
    pub text_muted: Color32,
    pub outline: Color32,
    pub user_bubble: Color32,
    pub user_bubble_text: Color32,
    pub assistant_bubble: Color32,
    pub danger: Color32,
    pub success: Color32,
    pub warning: Color32,
}

impl Palette {
    pub fn for_mode(mode: AppThemeMode) -> Self {
        match mode {
            // MbtA Android DarkColorScheme (Catppuccin Mocha + #2F4170 user bubble)
            AppThemeMode::Dark => Self {
                primary: Color32::from_rgb(0x89, 0xB4, 0xFA),
                secondary: Color32::from_rgb(0xCB, 0xA6, 0xF7),
                sky_blue: Color32::from_rgb(0x38, 0xBD, 0xF8),
                bg: Color32::from_rgb(0x11, 0x11, 0x1B),
                surface: Color32::from_rgb(0x1E, 0x1E, 0x2E),
                surface_variant: Color32::from_rgb(0x31, 0x32, 0x44),
                text: Color32::from_rgb(0xF0, 0xF2, 0xFA),
                text_muted: Color32::from_rgb(0xCD, 0xD3, 0xE8),
                outline: Color32::from_rgb(0x45, 0x47, 0x5A),
                user_bubble: Color32::from_rgb(0x2F, 0x41, 0x70),
                user_bubble_text: Color32::from_rgb(0xF0, 0xF2, 0xFA),
                assistant_bubble: Color32::from_rgb(0x31, 0x32, 0x44),
                danger: Color32::from_rgb(0xF3, 0x8B, 0xA8),
                success: Color32::from_rgb(0xA6, 0xE3, 0xA1),
                warning: Color32::from_rgb(0xFF, 0x98, 0x00),
            },
            // MbtA Android LightColorScheme (Catppuccin Latte)
            AppThemeMode::Light => Self {
                primary: Color32::from_rgb(0x1E, 0x66, 0xF5),
                secondary: Color32::from_rgb(0x88, 0x39, 0xEF),
                sky_blue: Color32::from_rgb(0x02, 0x84, 0xC7),
                bg: Color32::from_rgb(0xEF, 0xF1, 0xF5),
                surface: Color32::from_rgb(0xFF, 0xFF, 0xFF),
                surface_variant: Color32::from_rgb(0xE6, 0xE9, 0xEF),
                text: Color32::from_rgb(0x4C, 0x4F, 0x69),
                text_muted: Color32::from_rgb(0x6C, 0x6F, 0x85),
                outline: Color32::from_rgb(0xBC, 0xC0, 0xCC),
                user_bubble: Color32::from_rgb(0xDC, 0xE4, 0xFF),
                user_bubble_text: Color32::from_rgb(0x0A, 0x1D, 0x4D),
                assistant_bubble: Color32::from_rgb(0xE6, 0xE9, 0xEF),
                danger: Color32::from_rgb(0xD2, 0x0F, 0x39),
                success: Color32::from_rgb(0x40, 0xA0, 0x2B),
                warning: Color32::from_rgb(0xDF, 0x8E, 0x1D),
            },
        }
    }
}

pub fn apply_theme(ctx: &egui::Context, mode: AppThemeMode) {
    let p = Palette::for_mode(mode);
    let mut visuals = match mode {
        AppThemeMode::Dark => Visuals::dark(),
        AppThemeMode::Light => Visuals::light(),
    };

    visuals.window_fill = p.surface;
    visuals.window_rounding = Rounding::same(12.0);
    visuals.panel_fill = p.bg;
    visuals.faint_bg_color = p.surface;
    visuals.extreme_bg_color = p.bg;
    visuals.override_text_color = Some(p.text);
    visuals.selection.bg_fill = p.primary.linear_multiply(0.35);
    visuals.selection.stroke = Stroke::new(1.0, p.primary);

    visuals.widgets.noninteractive.bg_fill = p.surface;
    visuals.widgets.noninteractive.bg_stroke = Stroke::new(1.0, p.outline.linear_multiply(0.45));
    visuals.widgets.noninteractive.rounding = Rounding::same(8.0);

    visuals.widgets.inactive.bg_fill = p.surface_variant.linear_multiply(0.6);
    visuals.widgets.inactive.bg_stroke = Stroke::new(1.0, p.outline.linear_multiply(0.45));
    visuals.widgets.inactive.rounding = Rounding::same(8.0);

    visuals.widgets.hovered.bg_fill = p.surface_variant;
    visuals.widgets.hovered.bg_stroke = Stroke::new(1.0, p.primary);
    visuals.widgets.hovered.rounding = Rounding::same(8.0);

    visuals.widgets.active.bg_fill = p.primary.linear_multiply(0.85);
    visuals.widgets.active.bg_stroke = Stroke::new(1.0, p.primary);
    visuals.widgets.active.rounding = Rounding::same(8.0);

    ctx.set_visuals(visuals);
}
