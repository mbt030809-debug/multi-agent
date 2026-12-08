use egui::text_edit::TextEditOutput;
use egui::{PointerButton, Ui};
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

/// 문자 인덱스 기반으로 현재 커서(또는 선택 범위)에 텍스트를 삽입한다.
pub fn insert_at_cursor(text: &mut String, out: &TextEditOutput, inserted: &str) {
    if inserted.is_empty() {
        return;
    }
    if let Some(cr) = out.cursor_range {
        let a = cr.primary.ccursor.index;
        let b = cr.secondary.ccursor.index;
        let (start_char, end_char) = if a <= b { (a, b) } else { (b, a) };

        let start_byte = char_to_byte_idx(text, start_char);
        let end_byte = char_to_byte_idx(text, end_char);
        text.replace_range(start_byte..end_byte, inserted);
    } else {
        text.push_str(inserted);
    }
}

fn char_to_byte_idx(s: &str, char_idx: usize) -> usize {
    s.char_indices()
        .nth(char_idx)
        .map(|(b, _)| b)
        .unwrap_or(s.len())
}

/// TextEditOutput에 리눅스 마우스 가운데 버튼 붙여넣기(커서 위치 삽입),
/// Ctrl+Shift+V, 우클릭 메뉴를 적용한다.
pub fn handle_linux_paste_output(ui: &mut Ui, out: &TextEditOutput, text: &mut String) {
    let resp = &out.response;

    // 1. 마우스 가운데 버튼 클릭 시 Primary Selection 커서 위치 삽입
    if resp.clicked_by(PointerButton::Middle) {
        resp.request_focus();
        if let Some(pasted) = read_primary_selection() {
            insert_at_cursor(text, out, &pasted);
        }
    }

    // 2. 포커스 중 Ctrl+Shift+V 시 일반 클립보드 커서 위치 삽입
    if resp.has_focus()
        && ui.input(|i| i.modifiers.ctrl && i.modifiers.shift && i.key_pressed(egui::Key::V))
    {
        if let Some(pasted) = read_clipboard() {
            insert_at_cursor(text, out, &pasted);
        }
    }

    // 3. 우클릭 컨텍스트 메뉴
    let out_clone_cursor = out.cursor_range;
    resp.context_menu(|ui| {
        if ui.button("붙여넣기 (클립보드)").clicked() {
            if let Some(pasted) = read_clipboard() {
                insert_at_range(text, out_clone_cursor, &pasted);
            }
            ui.close_menu();
        }
        if ui.button("붙여넣기 (중클릭 선택 영역)").clicked() {
            if let Some(pasted) = read_primary_selection() {
                insert_at_range(text, out_clone_cursor, &pasted);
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

fn insert_at_range(
    text: &mut String,
    range: Option<egui::text_edit::CursorRange>,
    inserted: &str,
) {
    if let Some(cr) = range {
        let a = cr.primary.ccursor.index;
        let b = cr.secondary.ccursor.index;
        let (s, e) = if a <= b { (a, b) } else { (b, a) };
        let sb = char_to_byte_idx(text, s);
        let eb = char_to_byte_idx(text, e);
        text.replace_range(sb..eb, inserted);
    } else {
        text.push_str(inserted);
    }
}

/// 간편 래퍼: singleline TextEdit + 리눅스 중클릭/Ctrl+Shift+V 붙여넣기
pub fn singleline_input(ui: &mut Ui, text: &mut String, width: Option<f32>, hint: &str) -> egui::Response {
    let mut edit = egui::TextEdit::singleline(text).hint_text(hint);
    if let Some(w) = width {
        edit = edit.desired_width(w);
    }
    let out = edit.show(ui);
    handle_linux_paste_output(ui, &out, text);
    out.response
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn char_index_conversion_handles_korean() {
        let s = "안녕hello세계";
        assert_eq!(char_to_byte_idx(s, 0), 0);
        assert_eq!(char_to_byte_idx(s, 2), "안녕".len());
        assert_eq!(char_to_byte_idx(s, 7), "안녕hello".len());
        assert_eq!(char_to_byte_idx(s, 99), s.len());
    }
}
