use crate::theme::Palette;
use egui::{pos2, vec2, RichText, Rounding, Sense, Stroke, Ui};
use serde_json::{json, Value};
use std::collections::HashMap;

/// A2UI v1.0 JSON 코드 블록을 네이티브 egui 위젯으로 렌더링한다.
/// 사용자가 A2UI 버튼을 클릭하면 전송할 응답 텍스트를 반환한다.
pub fn render_a2ui_block(
    ui: &mut Ui,
    raw_json: &str,
    palette: &Palette,
) -> Option<String> {
    let parsed: Value = match serde_json::from_str(raw_json.trim())
        .or_else(|_| serde_json::from_str(&repair_json_closures(raw_json.trim())))
    {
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
        // 읽지 못한 형식도 사라지지 않게 원문을 보여준다.
        ui.add(
            egui::Label::new(RichText::new(raw_json.trim()).monospace().size(11.5))
                .selectable(true)
                .wrap(),
        );
        return None;
    }

    let state_id = egui::Id::new(("a2ui", raw_json));
    let mut model: Value = ui
        .data(|d| d.get_temp(state_id))
        .unwrap_or_else(|| initial_data(&parsed));
    let mut cx = Cx {
        map: &comp_map,
        model: &mut model,
        palette,
        state_id,
        action: None,
    };

    egui::Frame::none()
        .fill(palette.surface)
        .stroke(Stroke::new(1.0, palette.primary.linear_multiply(0.45)))
        .rounding(Rounding::same(10.0))
        .inner_margin(egui::Margin::same(10.0))
        .show(ui, |ui| {
            ui.set_min_width(ui.available_width());
            if comp_map.contains_key("root") {
                render_component(ui, "root", &mut cx, 0);
            } else {
                for id in &root_ids {
                    render_component(ui, id, &mut cx, 0);
                }
            }
        });
    ui.add_space(4.0);

    let action = cx.action.take();
    ui.data_mut(|d| d.insert_temp(state_id, model));
    action
}

struct Cx<'a> {
    map: &'a HashMap<String, Value>,
    model: &'a mut Value,
    palette: &'a Palette,
    state_id: egui::Id,
    action: Option<String>,
}

/// `updateDataModel` 메시지를 모아 초기 데이터 모델을 만든다.
fn initial_data(v: &Value) -> Value {
    let mut model = json!({});
    let messages = v
        .get("messages")
        .and_then(|m| m.as_array())
        .or_else(|| v.as_array())
        .cloned()
        .unwrap_or_else(|| vec![v.clone()]);
    for msg in &messages {
        let Some(upd) = msg.get("updateDataModel").or_else(|| msg.get("dataModelUpdate")) else {
            continue;
        };
        let path = upd.get("path").and_then(|p| p.as_str()).unwrap_or("/");
        let value = upd.get("value").cloned().unwrap_or(Value::Null);
        set_path(&mut model, path, value);
    }
    model
}

fn set_path(model: &mut Value, path: &str, value: Value) {
    let segs: Vec<&str> = path.split('/').filter(|p| !p.is_empty()).collect();
    if segs.is_empty() {
        if value.is_object() {
            *model = value;
        }
        return;
    }
    let mut cur = model;
    for seg in &segs[..segs.len() - 1] {
        if !cur.is_object() {
            *cur = json!({});
        }
        cur = cur
            .as_object_mut()
            .expect("object")
            .entry(seg.to_string())
            .or_insert_with(|| json!({}));
    }
    if !cur.is_object() {
        *cur = json!({});
    }
    cur[segs[segs.len() - 1]] = value;
}

fn get_path<'v>(model: &'v Value, path: &str) -> Option<&'v Value> {
    path.split('/')
        .filter(|p| !p.is_empty())
        .try_fold(model, |cur, seg| cur.get(seg))
}

fn binding_path(v: &Value) -> Option<&str> {
    v.get("path").or_else(|| v.get("@path")).and_then(|p| p.as_str())
}

/// 고정값 또는 데이터 모델 경로를 실제 값으로 바꾼다.
fn resolve(v: &Value, model: &Value) -> Value {
    if let Some(p) = binding_path(v) {
        return get_path(model, p).cloned().unwrap_or(Value::Null);
    }
    for key in ["literalString", "literalNumber", "literalBoolean"] {
        if let Some(x) = v.get(key) {
            return x.clone();
        }
    }
    v.clone()
}

fn as_text(v: &Value) -> String {
    match v {
        Value::Null => String::new(),
        Value::String(s) => s.clone(),
        other => other.to_string(),
    }
}

fn prop(comp: &Value, key: &str, cx: &Cx) -> String {
    comp.get(key).map(|v| as_text(&resolve(v, cx.model))).unwrap_or_default()
}

/// 입력 컴포넌트의 값이 저장되는 위치 (바인딩이 없으면 컴포넌트 id)
fn value_path(comp: &Value, id: &str) -> String {
    comp.get("value")
        .and_then(binding_path)
        .map(str::to_string)
        .unwrap_or_else(|| format!("/{}", id))
}

fn current_value(comp: &Value, id: &str, cx: &Cx) -> Value {
    get_path(cx.model, &value_path(comp, id))
        .cloned()
        .unwrap_or_else(|| comp.get("value").map(|v| resolve(v, cx.model)).unwrap_or(Value::Null))
}

/// 원래 앱과 같은 형식: `[A2UI 액션: 이름] {context}`
fn action_message(comp: &Value, fallback: &str, model: &Value) -> String {
    let action = comp.get("action");
    let target = action.and_then(|a| a.get("event")).or(action);
    let name = target
        .and_then(|t| t.as_str().or_else(|| t.get("name").and_then(|n| n.as_str())))
        .unwrap_or(fallback);
    match target.and_then(|t| t.get("context")).and_then(|c| c.as_object()) {
        Some(ctx) if !ctx.is_empty() => {
            let resolved: serde_json::Map<String, Value> =
                ctx.iter().map(|(k, v)| (k.clone(), resolve(v, model))).collect();
            format!("[A2UI 액션: {}] {}", name, Value::Object(resolved))
        }
        _ => format!("[A2UI 액션: {}]", name),
    }
}

fn child_ids(comp: &Value) -> Vec<String> {
    let one = comp.get("child").and_then(|c| c.as_str()).map(str::to_string);
    let many = comp
        .get("children")
        .and_then(|c| c.as_array())
        .map(|a| a.iter().filter_map(|x| x.as_str().map(str::to_string)).collect::<Vec<_>>())
        .unwrap_or_default();
    one.into_iter().chain(many).collect()
}

/// 끝의 닫는 괄호가 빠졌거나 쉼표가 남은 JSON 을 보정한다.
fn repair_json_closures(raw: &str) -> String {
    let trailing = regex::Regex::new(r",\s*([}\]])").expect("regex");
    let cleaned = trailing.replace_all(raw, "$1").into_owned();
    let mut stack = Vec::new();
    let (mut in_string, mut escaped) = (false, false);
    for ch in cleaned.chars() {
        if in_string {
            if escaped {
                escaped = false;
            } else if ch == '\\' {
                escaped = true;
            } else if ch == '"' {
                in_string = false;
            }
            continue;
        }
        match ch {
            '"' => in_string = true,
            '{' | '[' => stack.push(ch),
            '}' if stack.last() == Some(&'{') => {
                stack.pop();
            }
            ']' if stack.last() == Some(&'[') => {
                stack.pop();
            }
            _ => {}
        }
    }
    let mut out = cleaned;
    while let Some(open) = stack.pop() {
        out.push(if open == '{' { '}' } else { ']' });
    }
    out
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
    // 표준 형식 {"messages":[{createSurface}, {updateComponents}]}
    if let Some(messages) = obj.get("messages") {
        collect_components(messages, map, order);
    }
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

fn render_component(ui: &mut Ui, id: &str, cx: &mut Cx, depth: usize) {
    if depth > 12 {
        return;
    }
    let map = cx.map;
    let Some(comp) = map.get(id) else {
        return;
    };
    let palette = cx.palette;
    let kind = comp.get("component").and_then(|c| c.as_str()).unwrap_or("");
    let widget_id = cx.state_id.with(id);
    match kind {
        "Text" => {
            let text = prop(comp, "text", cx);
            let rt = match comp.get("variant").and_then(|v| v.as_str()).unwrap_or("body") {
                "h1" => RichText::new(text).size(16.0).strong().color(palette.text),
                "h2" => RichText::new(text).size(14.5).strong().color(palette.text),
                "h3" | "h4" => RichText::new(text).size(13.5).strong().color(palette.primary),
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
                    for cid in child_ids(comp) {
                        render_component(ui, &cid, cx, depth + 1);
                    }
                });
            ui.add_space(4.0);
        }
        "Column" | "List" => {
            for cid in child_ids(comp) {
                render_component(ui, &cid, cx, depth + 1);
            }
        }
        "Row" => {
            ui.horizontal_wrapped(|ui| {
                for cid in child_ids(comp) {
                    render_component(ui, &cid, cx, depth + 1);
                }
            });
        }
        "Button" => {
            let mut label = prop(comp, "label", cx);
            if label.is_empty() {
                label = comp
                    .get("child")
                    .and_then(|c| c.as_str())
                    .and_then(|cid| map.get(cid))
                    .map(|c| prop(c, "text", cx))
                    .unwrap_or_default();
            }
            if label.is_empty() {
                label = "실행".to_string();
            }
            let btn = egui::Button::new(RichText::new(&label).size(12.0).color(palette.text))
                .fill(palette.primary.linear_multiply(0.28))
                .stroke(Stroke::new(1.0, palette.primary))
                .rounding(Rounding::same(6.0));
            if ui.add(btn).clicked() {
                cx.action = Some(action_message(comp, &label, cx.model));
            }
        }
        "CheckBox" => {
            let mut val = current_value(comp, id, cx).as_bool().unwrap_or(false);
            if ui.checkbox(&mut val, prop(comp, "label", cx)).changed() {
                set_path(cx.model, &value_path(comp, id), json!(val));
            }
        }
        "TextField" | "DateTimeInput" => {
            let label = prop(comp, "label", cx);
            if !label.is_empty() {
                ui.label(RichText::new(label).size(11.5).color(palette.text_muted));
            }
            let variant = comp.get("variant").and_then(|v| v.as_str()).unwrap_or("");
            let mut text = as_text(&current_value(comp, id, cx));
            let edit = if variant == "longText" {
                egui::TextEdit::multiline(&mut text).desired_rows(3)
            } else {
                egui::TextEdit::singleline(&mut text).password(variant == "obscured")
            };
            let hint = if kind == "DateTimeInput" { "YYYY-MM-DD HH:MM" } else { "" };
            if ui
                .add(edit.id(widget_id).hint_text(hint).desired_width(f32::INFINITY))
                .changed()
            {
                set_path(cx.model, &value_path(comp, id), json!(text));
            }
        }
        "Slider" => {
            let min = comp.get("min").and_then(|v| v.as_f64()).unwrap_or(0.0);
            let max = comp.get("max").and_then(|v| v.as_f64()).unwrap_or(100.0);
            let mut val = current_value(comp, id, cx).as_f64().unwrap_or(min);
            let label = prop(comp, "label", cx);
            let mut slider = egui::Slider::new(&mut val, min..=max.max(min)).text(label);
            if max - min > 10.0 {
                slider = slider.integer();
            }
            if ui.add(slider).changed() {
                set_path(cx.model, &value_path(comp, id), json!(val));
            }
        }
        "ChoicePicker" => {
            let label = prop(comp, "label", cx);
            if !label.is_empty() {
                ui.label(RichText::new(label).size(11.5).color(palette.text_muted));
            }
            let multi = comp.get("variant").and_then(|v| v.as_str()) == Some("multipleSelection");
            let mut selected: Vec<String> = match current_value(comp, id, cx) {
                Value::Array(a) => a.iter().map(as_text).collect(),
                Value::Null => Vec::new(),
                other => vec![as_text(&other)],
            };
            let options = comp.get("options").and_then(|o| o.as_array()).cloned().unwrap_or_default();
            let mut changed = false;
            ui.horizontal_wrapped(|ui| {
                for opt in &options {
                    let value = opt.get("value").map(as_text).unwrap_or_else(|| as_text(opt));
                    let mut name = prop(opt, "label", cx);
                    if name.is_empty() {
                        name = value.clone();
                    }
                    let on = selected.contains(&value);
                    if ui.selectable_label(on, name).clicked() {
                        if !multi {
                            selected = vec![value];
                        } else if on {
                            selected.retain(|v| v != &value);
                        } else {
                            selected.push(value);
                        }
                        changed = true;
                    }
                }
            });
            if changed {
                set_path(cx.model, &value_path(comp, id), json!(selected));
            }
        }
        "Tabs" => {
            let tabs = comp
                .get("tabs")
                .or_else(|| comp.get("tabItems"))
                .and_then(|t| t.as_array())
                .cloned()
                .unwrap_or_default();
            let mut current: usize = ui.data(|d| d.get_temp(widget_id)).unwrap_or(0);
            ui.horizontal_wrapped(|ui| {
                for (i, tab) in tabs.iter().enumerate() {
                    if ui.selectable_label(i == current, prop(tab, "title", cx)).clicked() {
                        current = i;
                    }
                }
            });
            ui.data_mut(|d| d.insert_temp(widget_id, current));
            ui.separator();
            if let Some(cid) = tabs.get(current).and_then(|t| t.get("child")).and_then(|c| c.as_str()) {
                render_component(ui, cid, cx, depth + 1);
            }
        }
        "Modal" => {
            let trigger = comp
                .get("entryPointChild")
                .or_else(|| comp.get("trigger"))
                .and_then(|c| c.as_str());
            let content = comp
                .get("contentChild")
                .or_else(|| comp.get("content"))
                .and_then(|c| c.as_str());
            let mut open: bool = ui.data(|d| d.get_temp(widget_id)).unwrap_or(false);
            // 여는 버튼은 눌러도 답장을 보내지 않고 팝업만 연다.
            let title = trigger
                .and_then(|t| map.get(t))
                .map(|c| {
                    let own = prop(c, "label", cx);
                    let own = if own.is_empty() { prop(c, "text", cx) } else { own };
                    if !own.is_empty() {
                        return own;
                    }
                    c.get("child")
                        .and_then(|x| x.as_str())
                        .and_then(|x| map.get(x))
                        .map(|x| prop(x, "text", cx))
                        .unwrap_or_default()
                })
                .filter(|t| !t.is_empty())
                .unwrap_or_else(|| "자세히".to_string());
            if ui.button(&title).clicked() {
                open = true;
            }
            if open {
                if let Some(content) = content {
                    let mut keep = true;
                    egui::Window::new(&title)
                        .id(widget_id.with("window"))
                        .open(&mut keep)
                        .collapsible(false)
                        .pivot(egui::Align2::CENTER_CENTER)
                        .default_pos(ui.ctx().screen_rect().center())
                        .default_width(380.0)
                        .show(ui.ctx(), |ui| render_component(ui, content, cx, depth + 1));
                    open = keep;
                }
            }
            ui.data_mut(|d| d.insert_temp(widget_id, open));
        }
        "Icon" => {
            let name = prop(comp, "name", cx);
            ui.label(RichText::new(format!("[{}]", name)).size(11.0).color(palette.text_muted));
        }
        "Image" => {
            let url = prop(comp, "url", cx);
            render_image(ui, &url, &prop(comp, "description", cx), palette);
        }
        "AudioPlayer" | "Video" => {
            let url = prop(comp, "url", cx);
            let name = if kind == "Video" { "영상 열기" } else { "오디오 열기" };
            if ui.button(name).on_hover_text(&url).clicked() {
                open_external(&url);
            }
        }
        "VegaChart" | "Chart" => match parse_chart(comp) {
            Some(chart) => render_chart(ui, &chart, palette),
            None => {
                ui.label(RichText::new("차트 데이터를 읽지 못했습니다.").color(palette.text_muted));
            }
        },
        other => {
            ui.label(
                RichText::new(format!("지원하지 않는 컴포넌트: {}", other))
                    .size(11.0)
                    .color(palette.warning),
            );
        }
    }
}

/// http(s) 주소나 실제 파일만 연다 (그 밖의 문자열은 무시).
fn open_external(url: &str) {
    if url.starts_with("http://") || url.starts_with("https://") || std::path::Path::new(url).is_file() {
        let _ = std::process::Command::new("xdg-open").arg(url).spawn();
    }
}

fn render_image(ui: &mut Ui, url: &str, description: &str, palette: &Palette) {
    let path = url.strip_prefix("file://").unwrap_or(url);
    let id = egui::Id::new(("a2ui_image", path));
    let mut tex: Option<egui::TextureHandle> = ui.data(|d| d.get_temp(id));
    if tex.is_none() && std::path::Path::new(path).is_file() {
        if let Ok(img) = image::open(path) {
            let img = img.thumbnail(1024, 1024).to_rgba8();
            let size = [img.width() as usize, img.height() as usize];
            let color = egui::ColorImage::from_rgba_unmultiplied(size, img.as_raw());
            let handle = ui.ctx().load_texture(path, color, egui::TextureOptions::LINEAR);
            ui.data_mut(|d| d.insert_temp(id, handle.clone()));
            tex = Some(handle);
        }
    }
    match tex {
        Some(t) => {
            ui.add(egui::Image::new(&t).max_width(ui.available_width().min(420.0)));
        }
        None => {
            let name = if description.is_empty() { "이미지 열기" } else { description };
            if ui.button(RichText::new(name).color(palette.sky_blue)).on_hover_text(url).clicked() {
                open_external(url);
            }
        }
    }
}

struct Chart {
    title: String,
    kind: &'static str,
    points: Vec<(String, f64)>,
}

fn parse_chart(comp: &Value) -> Option<Chart> {
    if let Some(spec) = comp.get("spec").or_else(|| comp.get("vegaLiteSpec")) {
        let mark = spec
            .get("mark")
            .and_then(|m| m.as_str().or_else(|| m.get("type").and_then(|t| t.as_str())))
            .unwrap_or("bar")
            .to_lowercase();
        let field = |a: &str, b: &str| {
            [a, b]
                .iter()
                .find_map(|k| spec.get("encoding")?.get(*k)?.get("field")?.as_str().map(str::to_string))
        };
        let x = field("x", "color");
        let y = field("y", "theta");
        let points: Vec<(String, f64)> = spec
            .get("data")
            .and_then(|d| d.get("values"))
            .and_then(|v| v.as_array())
            .map(|rows| {
                rows.iter()
                    .enumerate()
                    .filter_map(|(i, row)| {
                        let obj = row.as_object()?;
                        let label = x
                            .as_deref()
                            .and_then(|k| obj.get(k))
                            .or_else(|| obj.values().find(|v| v.is_string()))
                            .map(as_text)
                            .unwrap_or_else(|| format!("#{}", i + 1));
                        let value = y
                            .as_deref()
                            .and_then(|k| obj.get(k))
                            .or_else(|| obj.values().find(|v| v.is_number()))?
                            .as_f64()?;
                        Some((label, value))
                    })
                    .collect()
            })
            .unwrap_or_default();
        if !points.is_empty() {
            let title = spec
                .get("title")
                .and_then(|t| t.as_str().or_else(|| t.get("text").and_then(|x| x.as_str())))
                .or_else(|| comp.get("title").and_then(|t| t.as_str()))
                .unwrap_or("")
                .to_string();
            return Some(Chart { title, kind: chart_kind(&mark), points });
        }
    }
    let points: Vec<(String, f64)> = comp
        .get("data")?
        .as_array()?
        .iter()
        .filter_map(|row| {
            let label = ["label", "name", "x"].iter().find_map(|k| row.get(*k)).map(as_text)?;
            let value = row.get("value").or_else(|| row.get("y"))?.as_f64()?;
            Some((label, value))
        })
        .collect();
    if points.is_empty() {
        return None;
    }
    let kind = comp.get("chartType").and_then(|t| t.as_str()).unwrap_or("bar").to_lowercase();
    let title = comp.get("title").and_then(|t| t.as_str()).unwrap_or("").to_string();
    Some(Chart { title, kind: chart_kind(&kind), points })
}

fn chart_kind(mark: &str) -> &'static str {
    if mark.contains("line") || mark.contains("area") {
        "line"
    } else if mark.contains("arc") || mark.contains("pie") {
        "pie"
    } else {
        "bar"
    }
}

fn render_chart(ui: &mut Ui, chart: &Chart, palette: &Palette) {
    if !chart.title.is_empty() {
        ui.label(RichText::new(&chart.title).size(12.5).strong().color(palette.text));
    }
    let colors = [palette.primary, palette.secondary, palette.sky_blue, palette.warning, palette.danger];
    let font = egui::FontId::proportional(11.0);
    let width = ui.available_width().clamp(200.0, 520.0);
    let count = chart.points.len().min(30);
    let points = &chart.points[..count];
    let max = points.iter().map(|p| p.1.abs()).fold(0.0_f64, f64::max).max(1e-9);
    match chart.kind {
        "pie" => {
            let total: f64 = points.iter().map(|p| p.1.max(0.0)).sum::<f64>().max(1e-9);
            let height = (count as f32 * 18.0).max(130.0);
            let (rect, _) = ui.allocate_exact_size(vec2(width, height), Sense::hover());
            let painter = ui.painter_at(rect);
            let center = pos2(rect.left() + 65.0, rect.top() + 65.0);
            let mut angle = -std::f32::consts::FRAC_PI_2;
            for (i, (label, value)) in points.iter().enumerate() {
                let color = colors[i % colors.len()];
                let sweep = (value.max(0.0) / total) as f32 * std::f32::consts::TAU;
                let steps = (sweep / 0.1).ceil().max(1.0) as usize;
                for step in 0..steps {
                    let a0 = angle + sweep * step as f32 / steps as f32;
                    let a1 = angle + sweep * (step + 1) as f32 / steps as f32;
                    painter.add(egui::Shape::convex_polygon(
                        vec![
                            center,
                            center + vec2(a0.cos(), a0.sin()) * 62.0,
                            center + vec2(a1.cos(), a1.sin()) * 62.0,
                        ],
                        color,
                        Stroke::NONE,
                    ));
                }
                angle += sweep;
                let y = rect.top() + 10.0 + i as f32 * 18.0;
                painter.circle_filled(pos2(rect.left() + 145.0, y), 4.0, color);
                painter.text(
                    pos2(rect.left() + 155.0, y),
                    egui::Align2::LEFT_CENTER,
                    format!("{} {} ({:.0}%)", label, value, value.max(0.0) / total * 100.0),
                    font.clone(),
                    palette.text,
                );
            }
        }
        "line" => {
            let (rect, _) = ui.allocate_exact_size(vec2(width, 140.0), Sense::hover());
            let painter = ui.painter_at(rect);
            let low = points.iter().map(|p| p.1).fold(0.0_f64, f64::min);
            let high = points.iter().map(|p| p.1).fold(0.0_f64, f64::max);
            let span = (high - low).max(1e-9);
            let step = (width - 40.0) / (count.max(2) - 1) as f32;
            let pts: Vec<egui::Pos2> = points
                .iter()
                .enumerate()
                .map(|(i, p)| {
                    let t = ((p.1 - low) / span) as f32;
                    pos2(rect.left() + 20.0 + step * i as f32, rect.bottom() - 22.0 - t * 98.0)
                })
                .collect();
            painter.add(egui::Shape::line(pts.clone(), Stroke::new(2.0, palette.primary)));
            for (p, (label, value)) in pts.iter().zip(points) {
                painter.circle_filled(*p, 3.0, palette.primary);
                painter.text(*p - vec2(0.0, 6.0), egui::Align2::CENTER_BOTTOM, value.to_string(), font.clone(), palette.text);
                painter.text(pos2(p.x, rect.bottom() - 2.0), egui::Align2::CENTER_BOTTOM, label, font.clone(), palette.text_muted);
            }
        }
        _ => {
            let (rect, _) = ui.allocate_exact_size(vec2(width, count as f32 * 20.0), Sense::hover());
            let painter = ui.painter_at(rect);
            let bar_max = (width - 180.0).max(40.0);
            for (i, (label, value)) in points.iter().enumerate() {
                let y = rect.top() + i as f32 * 20.0 + 10.0;
                let short: String = label.chars().take(14).collect();
                painter.text(pos2(rect.left(), y), egui::Align2::LEFT_CENTER, short, font.clone(), palette.text_muted);
                let w = (value.abs() / max) as f32 * bar_max;
                let bar = egui::Rect::from_min_size(pos2(rect.left() + 105.0, y - 6.0), vec2(w.max(1.0), 12.0));
                painter.rect_filled(bar, Rounding::same(3.0), colors[0]);
                painter.text(pos2(bar.right() + 6.0, y), egui::Align2::LEFT_CENTER, value.to_string(), font.clone(), palette.text);
            }
        }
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

    #[test]
    fn action_message_resolves_bound_context() {
        let mut model = json!({});
        set_path(&mut model, "/form/name", json!("bh"));
        let comp = json!({"action":{"event":{"name":"save","context":{"n":{"path":"/form/name"}}}}});
        assert_eq!(action_message(&comp, "x", &model), r#"[A2UI 액션: save] {"n":"bh"}"#);
    }

    #[test]
    fn collects_from_messages_wrapper() {
        let v = json!({"messages":[{"createSurface":{"surfaceId":"s"}},{"updateComponents":{"components":[{"id":"root","component":"Text"}]}}]});
        let (mut map, mut order) = (HashMap::new(), Vec::new());
        collect_components(&v, &mut map, &mut order);
        assert!(map.contains_key("root"));
    }

    #[test]
    fn repairs_missing_closers_and_trailing_commas() {
        let broken = r#"{"messages":[{"updateComponents":{"components":[{"id":"root","component":"Text","text":"a}]",},"#;
        let fixed = repair_json_closures(broken.trim_end_matches(','));
        let v: Value = serde_json::from_str(&fixed).expect("repaired");
        assert_eq!(v["messages"][0]["updateComponents"]["components"][0]["text"], "a}]");
    }

    #[test]
    fn parses_vega_pie() {
        let comp = json!({"spec":{"mark":"arc","data":{"values":[{"k":"a","v":1}]}}});
        let chart = parse_chart(&comp).expect("chart");
        assert_eq!((chart.kind, chart.points.len()), ("pie", 1));
    }
}
