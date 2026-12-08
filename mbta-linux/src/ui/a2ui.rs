use crate::theme::Palette;
use egui::{RichText, Rounding, Stroke, Ui};
use serde_json::Value;
use std::collections::HashMap;

/// A2UI v1.0 JSON 코드 블록을 네이티브 egui 위젯으로 렌더링한다.
/// 사용자가 A2UI 버튼을 클릭하면 전송할 응답 텍스트를 반환한다.
pub fn render_a2ui_block(
    ui: &mut Ui,
    raw_json: &str,
    palette: &Palette,
) -> Option<String> {
    let parsed: Value = match serde_json::from_str(raw_json.trim()) {
        Ok(v) => v,
        Err(_) => {
            // 파싱 실패 시 일반 코드블록 폴백
            egui::Frame::none()
                .fill(palette.bg)
                .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.5)))
                .rounding(Rounding::same(8.0))
                .inner_margin(egui::Margin::same(8.0))
                .show(ui, |ui| {
                    ui.label(RichText::new("a2ui (원문)").size(10.5).color(palette.text_muted));
                    ui.add(
                        egui::Label::new(RichText::new(raw_json.trim()).monospace().size(11.5))
                            .selectable(true),
                    );
                });
            return None;
        }
    };

    // 컴포넌트 배열 수집: 단일 객체, 배열, 또는 { components: [...] } / { updateComponents: { components: [...] } } 지원
    let mut comp_map: HashMap<String, Value> = HashMap::new();
    let mut root_ids: Vec<String> = Vec::new();
    collect_components(&parsed, &mut comp_map, &mut root_ids);

    if comp_map.is_empty() {
        return None;
    }

    let mut triggered_action: Option<String> = None;

    egui::Frame::none()
        .fill(palette.surface)
        .stroke(Stroke::new(1.0, palette.primary.linear_multiply(0.45)))
        .rounding(Rounding::same(10.0))
        .inner_margin(egui::Margin::same(10.0))
        .show(ui, |ui| {
            ui.set_min_width(ui.available_width());
            if comp_map.contains_key("root") {
                render_component(ui, "root", &comp_map, palette, &mut triggered_action, 0);
            } else {
                for id in &root_ids {
                    render_component(ui, id, &comp_map, palette, &mut triggered_action, 0);
                }
            }
        });
    ui.add_space(4.0);

    triggered_action
}

fn collect_components(v: &Value, map: &mut HashMap<String, Value>, order: &mut Vec<String>) {
    if let Some(arr) = v.as_array() {
        for item in arr {
            collect_components(item, map, order);
        }
        return;
    }
    let Some(obj) = v.as_object() else {
        return;
    };
    if let Some(upd) = obj.get("updateComponents") {
        collect_components(upd, map, order);
    }
    if let Some(comps) = obj.get("components").and_then(|c| c.as_array()) {
        for c in comps {
            if let Some(id) = c.get("id").and_then(|x| x.as_str()) {
                if !map.contains_key(id) {
                    order.push(id.to_string());
                }
                map.insert(id.to_string(), c.clone());
            }
        }
    }
    if let Some(id) = obj.get("id").and_then(|x| x.as_str()) {
        if obj.contains_key("component") {
            if !map.contains_key(id) {
                order.push(id.to_string());
            }
            map.insert(id.to_string(), v.clone());
        }
    }
}

fn render_component(
    ui: &mut Ui,
    id: &str,
    map: &HashMap<String, Value>,
    palette: &Palette,
    action_out: &mut Option<String>,
    depth: usize,
) {
    if depth > 12 {
        return;
    }
    let Some(comp) = map.get(id) else {
        return;
    };
    let kind = comp.get("component").and_then(|c| c.as_str()).unwrap_or("");
    match kind {
        "Text" => {
            let text = comp.get("text").and_then(|t| t.as_str()).unwrap_or("");
            let variant = comp.get("variant").and_then(|v| v.as_str()).unwrap_or("body");
            let rt = match variant {
                "h1" => RichText::new(text).size(16.0).strong().color(palette.text),
                "h2" => RichText::new(text).size(14.5).strong().color(palette.text),
                "h3" => RichText::new(text).size(13.5).strong().color(palette.primary),
                "caption" => RichText::new(text).size(11.0).color(palette.text_muted),
                _ => RichText::new(text).size(12.5).color(palette.text),
            };
            ui.add(egui::Label::new(rt).selectable(true).wrap());
        }
        "Divider" => {
            ui.separator();
        }
        "Card" => {
            egui::Frame::none()
                .fill(palette.bg)
                .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.5)))
                .rounding(Rounding::same(8.0))
                .inner_margin(egui::Margin::same(8.0))
                .show(ui, |ui| {
                    ui.set_min_width(ui.available_width());
                    if let Some(child) = comp.get("child").and_then(|c| c.as_str()) {
                        render_component(ui, child, map, palette, action_out, depth + 1);
                    }
                    if let Some(children) = comp.get("children").and_then(|c| c.as_array()) {
                        for ch in children {
                            if let Some(cid) = ch.as_str() {
                                render_component(ui, cid, map, palette, action_out, depth + 1);
                            }
                        }
                    }
                });
            ui.add_space(4.0);
        }
        "Column" | "List" => {
            if let Some(children) = comp.get("children").and_then(|c| c.as_array()) {
                for ch in children {
                    if let Some(cid) = ch.as_str() {
                        render_component(ui, cid, map, palette, action_out, depth + 1);
                    }
                }
            }
        }
        "Row" => {
            if let Some(children) = comp.get("children").and_then(|c| c.as_array()) {
                ui.horizontal_wrapped(|ui| {
                    for ch in children {
                        if let Some(cid) = ch.as_str() {
                            render_component(ui, cid, map, palette, action_out, depth + 1);
                        }
                    }
                });
            }
        }
        "Button" => {
            let label = comp
                .get("label")
                .and_then(|l| l.as_str())
                .or_else(|| {
                    comp.get("child")
                        .and_then(|c| c.as_str())
                        .and_then(|cid| map.get(cid))
                        .and_then(|c| c.get("text"))
                        .and_then(|t| t.as_str())
                })
                .unwrap_or("실행");
            let action_name = comp
                .get("action")
                .and_then(|a| {
                    a.as_str()
                        .or_else(|| a.get("name").and_then(|n| n.as_str()))
                        .or_else(|| a.get("event").and_then(|e| e.get("name")).and_then(|n| n.as_str()))
                })
                .unwrap_or(label);

            let btn = egui::Button::new(RichText::new(label).size(12.0).color(palette.text))
                .fill(palette.primary.linear_multiply(0.28))
                .stroke(Stroke::new(1.0, palette.primary))
                .rounding(Rounding::same(6.0));
            if ui.add(btn).clicked() {
                *action_out = Some(format!("[A2UI 선택] {} ({})", label, action_name));
            }
        }
        "CheckBox" => {
            let label = comp.get("label").and_then(|l| l.as_str()).unwrap_or("");
            let checked = comp.get("value").and_then(|v| v.as_bool()).unwrap_or(false);
            let mut val = checked;
            let _ = ui.checkbox(&mut val, label);
        }
        _ => {}
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn collects_a2ui_components() {
        let json = r#"{"updateComponents":{"components":[{"id":"root","component":"Column","children":["t1"]},{"id":"t1","component":"Text","text":"안녕"}]}}"#;
        let v: Value = serde_json::from_str(json).unwrap();
        let mut map = HashMap::new();
        let mut order = Vec::new();
        collect_components(&v, &mut map, &mut order);
        assert!(map.contains_key("root"));
        assert!(map.contains_key("t1"));
    }
}
