use egui::{PointerButton, Response, Ui};
use std::process::Command;

/// 리눅스 X11/Wayland Primary Selection(마우스 가운데 버튼용) 읽기.
/// 실패하면 일반 클립보드로 폴백한다.
pub fn read_primary_selection() -> Option<String> {
    let candidates: &[(&str, &[&str])] = &[
        ("wl-paste", &["-p", "-n"]),
        ("xclip", &["-o", "-selection", "primary"]),
        ("xsel", &["-o", "-p"]),
        ("wl-paste", &["-n"]),
        ("xclip", &["-o", "-selection", "clipboard"]),
        ("xsel", &["-o", "-b"]),
    ];
    for (bin, args) in candidates {
        if let Ok(out) = Command::new(bin).args(*args).output() {
            if out.status.success() {
                let s = String::from_utf8_lossy(&out.stdout).to_string();
                if !s.is_empty() {
                    return Some(s);
                }
            }
        }
    }
    None
}

/// 일반 클립보드(Ctrl+V / Ctrl+Shift+V) 읽기
pub fn read_clipboard() -> Option<String> {
    let candidates: &[(&str, &[&str])] = &[
        ("wl-paste", &["-n"]),
        ("xclip", &["-o", "-selection", "clipboard"]),
        ("xsel", &["-o", "-b"]),
        ("wl-paste", &["-p", "-n"]),
        ("xclip", &["-o", "-selection", "primary"]),
        ("xsel", &["-o", "-p"]),
    ];
    for (bin, args) in candidates {
        if let Ok(out) = Command::new(bin).args(*args).output() {
            if out.status.success() {
                let s = String::from_utf8_lossy(&out.stdout).to_string();
                if !s.is_empty() {
                    return Some(s);
                }
            }
        }
    }
    None
}

/// 모든 TextEdit에 리눅스 마우스 가운데 버튼 붙여넣기, Ctrl+Shift+V, 우클릭 붙여넣기를 붙이는 헬퍼
pub fn handle_linux_paste(ui: &mut Ui, resp: &Response, text: &mut String) {
    // 1. 마우스 가운데 버튼 클릭 시 Primary Selection 붙여넣기
    if resp.clicked_by(PointerButton::Middle) {
        resp.request_focus();
        if let Some(pasted) = read_primary_selection() {
            text.push_str(&pasted);
        }
    }

    // 2. 포커스 중 Ctrl+Shift+V 시 일반 클립보드 붙여넣기
    if resp.has_focus()
        && ui.input(|i| i.modifiers.ctrl && i.modifiers.shift && i.key_pressed(egui::Key::V))
    {
        if let Some(pasted) = read_clipboard() {
            text.push_str(&pasted);
        }
    }

    // 3. 우클릭 컨텍스트 메뉴
    resp.context_menu(|ui| {
        if ui.button("붙여넣기 (클립보드)").clicked() {
            if let Some(pasted) = read_clipboard() {
                text.push_str(&pasted);
            }
            ui.close_menu();
        }
        if ui.button("붙여넣기 (선택 영역 / 중클릭)").clicked() {
            if let Some(pasted) = read_primary_selection() {
                text.push_str(&pasted);
            }
            ui.close_menu();
        }
        if ui.button("복사").clicked() {
            ui.output_mut(|o| o.copied_text = text.clone());
            ui.close_menu();
        }
        if ui.button("전체 지우기").clicked() {
            text.clear();
            ui.close_menu();
        }
    });
}
