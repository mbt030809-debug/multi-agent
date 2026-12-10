use crate::theme::Palette;
use crate::ui::a2ui::render_a2ui_block;
use egui::text::LayoutJob;
use egui::{Color32, FontId, RichText, Rounding, Stroke, TextFormat, Ui};
use std::process::Command;

/// MbtA 풀 마크다운 렌더러 (헤딩·굵게·기울임·인라인코드·목록·인용·표·코드블록·A2UI·클릭 링크·드래그 선택)
/// A2UI 버튼이 눌리면 전송할 텍스트를 반환한다.
pub fn render_markdown(
    ui: &mut Ui,
    text: &str,
    base_color: Color32,
    palette: &Palette,
) -> Option<String> {
    let mut a2ui_action: Option<String> = None;
    let lines: Vec<&str> = text.lines().collect();
    let mut i = 0;

    while i < lines.len() {
        let line = lines[i];
        let trimmed = line.trim_start();

        // 1. 코드 블록 (```lang ... ```) 또는 A2UI 블록 (```a2ui ... ```)
        if let Some(rest) = trimmed.strip_prefix("```") {
            let lang = rest.trim().to_lowercase();
            let mut code_lines = Vec::new();
            i += 1;
            while i < lines.len() && !lines[i].trim_start().starts_with("```") {
                code_lines.push(lines[i]);
                i += 1;
            }
            if i < lines.len() {
                i += 1; // closing ```
            }
            let code_body = code_lines.join("\n");
            if lang == "a2ui" {
                if let Some(act) = render_a2ui_block(ui, &code_body, palette) {
                    a2ui_action = Some(act);
                }
            } else if let Some(graph) = (lang == "mermaid")
                .then(|| crate::ui::mermaid::parse(&code_body))
                .flatten()
            {
                crate::ui::mermaid::render(ui, &graph, palette);
            } else {
                render_code_block(ui, &lang, &code_body, palette);
            }
            continue;
        }

        // 1-2. 여러 줄 수식 ($$ ... $$, \[ ... \])
        if let Some((open, close)) = [("$$", "$$"), ("\\[", "\\]")]
            .into_iter()
            .find(|(open, _)| trimmed.starts_with(open))
        {
            let mut body = trimmed[open.len()..].to_string();
            let mut j = i;
            while !body.contains(close) && j + 1 < lines.len() {
                j += 1;
                body.push('\n');
                body.push_str(lines[j]);
            }
            if let Some(end) = body.find(close) {
                let formula = crate::ui::math::to_unicode(body[..end].trim());
                ui.vertical_centered(|ui| {
                    ui.add(
                        egui::Label::new(RichText::new(formula).size(14.5).color(base_color))
                            .selectable(true)
                            .wrap(),
                    );
                });
                i = j + 1;
                continue;
            }
        }

        // 2. 마크다운 표 (| ... |)
        if trimmed.starts_with('|') && trimmed.ends_with('|') && i + 1 < lines.len() {
            let next_t = lines[i + 1].trim();
            if next_t.starts_with('|') && next_t.contains("---") {
                let mut table_rows: Vec<Vec<String>> = Vec::new();
                table_rows.push(parse_table_row(trimmed));
                i += 2; // skip header + separator
                while i < lines.len() {
                    let rt = lines[i].trim();
                    if rt.starts_with('|') && rt.ends_with('|') {
                        table_rows.push(parse_table_row(rt));
                        i += 1;
                    } else {
                        break;
                    }
                }
                render_table(ui, &table_rows, base_color, palette);
                continue;
            }
        }

        // 3. 구분선 (--- / ***)
        if trimmed == "---" || trimmed == "***" || trimmed == "___" {
            ui.separator();
            i += 1;
            continue;
        }

        // 4. 헤딩 (#, ##, ###)
        if let Some(h) = trimmed.strip_prefix("### ") {
            ui.add(
                egui::Label::new(RichText::new(h.trim()).size(13.5).strong().color(palette.primary))
                    .selectable(true)
                    .wrap(),
            );
            i += 1;
            continue;
        }
        if let Some(h) = trimmed.strip_prefix("## ") {
            ui.add_space(2.0);
            ui.add(
                egui::Label::new(RichText::new(h.trim()).size(14.5).strong().color(base_color))
                    .selectable(true)
                    .wrap(),
            );
            i += 1;
            continue;
        }
        if let Some(h) = trimmed.strip_prefix("# ") {
            ui.add_space(3.0);
            ui.add(
                egui::Label::new(RichText::new(h.trim()).size(16.0).strong().color(base_color))
                    .selectable(true)
                    .wrap(),
            );
            i += 1;
            continue;
        }

        // 5. 인용구 (> ...)
        if let Some(q) = trimmed.strip_prefix("> ") {
            egui::Frame::none()
                .fill(palette.bg.linear_multiply(0.35))
                .stroke(Stroke::new(1.5, palette.primary.linear_multiply(0.6)))
                .rounding(Rounding::same(4.0))
                .inner_margin(egui::Margin::symmetric(8.0, 4.0))
                .show(ui, |ui| {
                    render_inline_rich(ui, q, base_color.linear_multiply(0.9), palette);
                });
            i += 1;
            continue;
        }

        // 6. 글머리 기호 (- / * )
        if let Some(item) = trimmed.strip_prefix("- ").or_else(|| trimmed.strip_prefix("* ")) {
            ui.horizontal_top(|ui| {
                ui.add_space(6.0);
                ui.label(RichText::new("-").size(13.0).color(palette.primary));
                render_inline_rich(ui, item, base_color, palette);
            });
            i += 1;
            continue;
        }

        // 7. 빈 줄
        if trimmed.is_empty() {
            ui.add_space(4.0);
            i += 1;
            continue;
        }

        // 8. 일반 문단 (인라인 서식 + 링크 클릭 + 부분 선택 가능)
        render_inline_rich(ui, line, base_color, palette);
        i += 1;
    }

    a2ui_action
}

fn render_inline_rich(ui: &mut Ui, line: &str, base_color: Color32, palette: &Palette) {
    // 링크가 포함된 줄이면 클릭 가능한 링크 버튼을 함께 제공
    let links = extract_links(line);
    let job = build_inline_layout_job(&crate::ui::math::inline(line), base_color, palette);
    ui.add(egui::Label::new(job).selectable(true).wrap());

    if !links.is_empty() {
        ui.horizontal_wrapped(|ui| {
            for (label, target) in links {
                let short: String = label.chars().take(36).collect();
                if ui
                    .small_button(RichText::new(format!("열기: {}", short)).size(10.5).color(palette.sky_blue))
                    .on_hover_text(&target)
                    .clicked()
                {
                    let open_target = target.strip_prefix("file://").unwrap_or(&target);
                    let _ = Command::new("xdg-open").arg(open_target).spawn();
                }
            }
        });
    }
}

fn build_inline_layout_job(line: &str, base_color: Color32, palette: &Palette) -> LayoutJob {
    let mut job = LayoutJob::default();
    let chars: Vec<char> = line.chars().collect();
    let mut i = 0;

    let normal_fmt = TextFormat {
        font_id: FontId::proportional(13.0),
        color: base_color,
        ..Default::default()
    };
    let bold_fmt = TextFormat {
        font_id: FontId::proportional(13.0),
        color: palette.text,
        ..Default::default()
    };
    let code_fmt = TextFormat {
        font_id: FontId::monospace(12.0),
        color: palette.primary,
        background: palette.bg.linear_multiply(0.65),
        ..Default::default()
    };
    let link_fmt = TextFormat {
        font_id: FontId::proportional(13.0),
        color: palette.sky_blue,
        underline: Stroke::new(1.0, palette.sky_blue),
        ..Default::default()
    };

    let mut buf = String::new();
    let flush = |job: &mut LayoutJob, buf: &mut String, fmt: &TextFormat| {
        if !buf.is_empty() {
            job.append(buf, 0.0, fmt.clone());
            buf.clear();
        }
    };

    while i < chars.len() {
        // 인라인 코드 `...`
        if chars[i] == '`' {
            if let Some(end) = chars[i + 1..].iter().position(|&c| c == '`') {
                flush(&mut job, &mut buf, &normal_fmt);
                let inner: String = chars[i + 1..i + 1 + end].iter().collect();
                job.append(&format!(" {} ", inner), 0.0, code_fmt.clone());
                i += end + 2;
                continue;
            }
        }
        // 굵게 **...**
        if i + 1 < chars.len() && chars[i] == '*' && chars[i + 1] == '*' {
            if let Some(end) = find_double_star(&chars[i + 2..]) {
                flush(&mut job, &mut buf, &normal_fmt);
                let inner: String = chars[i + 2..i + 2 + end].iter().collect();
                job.append(&inner, 0.0, bold_fmt.clone());
                i += end + 4;
                continue;
            }
        }
        // 마크다운 링크 [label](url)
        if chars[i] == '[' {
            if let Some((label, _url, consumed)) = try_parse_md_link(&chars[i..]) {
                flush(&mut job, &mut buf, &normal_fmt);
                job.append(&label, 0.0, link_fmt.clone());
                i += consumed;
                continue;
            }
        }
        buf.push(chars[i]);
        i += 1;
    }
    flush(&mut job, &mut buf, &normal_fmt);
    job
}

fn find_double_star(slice: &[char]) -> Option<usize> {
    for idx in 0..slice.len().saturating_sub(1) {
        if slice[idx] == '*' && slice[idx + 1] == '*' {
            return Some(idx);
        }
    }
    None
}

fn try_parse_md_link(slice: &[char]) -> Option<(String, String, usize)> {
    let close_b = slice.iter().position(|&c| c == ']')?;
    if close_b + 1 >= slice.len() || slice[close_b + 1] != '(' {
        return None;
    }
    let close_p = slice[close_b + 2..].iter().position(|&c| c == ')')?;
    let label: String = slice[1..close_b].iter().collect();
    let url: String = slice[close_b + 2..close_b + 2 + close_p].iter().collect();
    if url.starts_with("http://") || url.starts_with("https://") || url.starts_with("file://") {
        Some((label, url, close_b + 2 + close_p + 1))
    } else {
        None
    }
}

fn extract_links(line: &str) -> Vec<(String, String)> {
    let chars: Vec<char> = line.chars().collect();
    let mut out = Vec::new();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '[' {
            if let Some((label, url, consumed)) = try_parse_md_link(&chars[i..]) {
                out.push((label, url));
                i += consumed;
                continue;
            }
        }
        i += 1;
    }
    out
}

fn parse_table_row(line: &str) -> Vec<String> {
    line.trim()
        .trim_matches('|')
        .split('|')
        .map(|s| s.trim().to_string())
        .collect()
}

fn render_table(ui: &mut Ui, rows: &[Vec<String>], base_color: Color32, palette: &Palette) {
    if rows.is_empty() {
        return;
    }
    egui::Frame::none()
        .fill(palette.bg.linear_multiply(0.5))
        .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.5)))
        .rounding(Rounding::same(6.0))
        .inner_margin(egui::Margin::same(6.0))
        .show(ui, |ui| {
            egui::ScrollArea::horizontal().show(ui, |ui| {
                egui::Grid::new(ui.make_persistent_id(rows.first().and_then(|r| r.first())))
                    .striped(true)
                    .spacing([12.0, 4.0])
                    .show(ui, |ui| {
                        for (r_idx, row) in rows.iter().enumerate() {
                            for cell in row {
                                let rt = if r_idx == 0 {
                                    RichText::new(cell).size(12.0).strong().color(palette.primary)
                                } else {
                                    RichText::new(cell).size(12.0).color(base_color)
                                };
                                ui.add(egui::Label::new(rt).selectable(true));
                            }
                            ui.end_row();
                        }
                    });
            });
        });
    ui.add_space(4.0);
}

fn render_code_block(ui: &mut Ui, lang: &str, code: &str, palette: &Palette) {
    egui::Frame::none()
        .fill(palette.bg)
        .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.5)))
        .rounding(Rounding::same(8.0))
        .inner_margin(egui::Margin::same(8.0))
        .show(ui, |ui| {
            ui.set_min_width(ui.available_width());
            ui.horizontal(|ui| {
                let badge = if lang.is_empty() { "code" } else { lang };
                ui.label(RichText::new(badge).size(10.5).color(palette.text_muted));
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if crate::ui::common::chip_button(ui, "코드 복사", None, palette.text_muted, palette) {
                        ui.output_mut(|o| o.copied_text = code.trim_end().to_string());
                    }
                });
            });
            ui.separator();
            egui::ScrollArea::horizontal().show(ui, |ui| {
                ui.add(
                    egui::Label::new(RichText::new(code.trim_end()).monospace().size(12.0))
                        .selectable(true),
                );
            });
        });
    ui.add_space(4.0);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_markdown_links() {
        let links = extract_links("참고: [문서](https://example.com) 및 [파일](file:///tmp/a.txt)");
        assert_eq!(links.len(), 2);
        assert_eq!(links[0].0, "문서");
        assert_eq!(links[1].1, "file:///tmp/a.txt");
    }

    #[test]
    fn parses_table_cells() {
        let row = parse_table_row("| 이름 | 값 |");
        assert_eq!(row, vec!["이름", "값"]);
    }
}
