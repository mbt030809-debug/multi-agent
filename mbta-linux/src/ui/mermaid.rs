//! ```mermaid 순서도(graph / flowchart)를 egui 로 직접 그린다.
//! 해석하지 못하는 문법이면 None 을 돌려주고, 호출한 쪽은 코드 블록으로 보여준다.
use crate::theme::Palette;
use egui::{pos2, vec2, FontId, Rect, Rounding, Sense, Stroke, Ui};

#[derive(Debug)]
struct Node {
    id: String,
    label: String,
    round: bool,
}

#[derive(Debug)]
pub struct Graph {
    horizontal: bool,
    nodes: Vec<Node>,
    edges: Vec<(usize, usize, String, bool)>,
}

pub fn parse(source: &str) -> Option<Graph> {
    let mut lines = source
        .lines()
        .flat_map(|l| l.split(';'))
        .map(str::trim)
        .filter(|l| !l.is_empty() && !l.starts_with("%%"));
    let mut header = lines.next()?.split_whitespace();
    if !matches!(header.next()?, "graph" | "flowchart") {
        return None;
    }
    let horizontal = matches!(header.next(), Some("LR") | Some("RL"));
    let mut graph = Graph { horizontal, nodes: Vec::new(), edges: Vec::new() };
    for line in lines {
        let first = line.split_whitespace().next().unwrap_or("");
        if matches!(first, "subgraph" | "end" | "style" | "classDef" | "class" | "linkStyle" | "click" | "direction") {
            continue;
        }
        let (mut from, mut rest) = parse_node(line, &mut graph)?;
        while !rest.is_empty() {
            let (label, arrow, after) = parse_link(rest)?;
            let (to, next) = parse_node(after, &mut graph)?;
            graph.edges.push((from, to, label, arrow));
            from = to;
            rest = next;
        }
    }
    (!graph.nodes.is_empty() && graph.nodes.len() <= 60).then_some(graph)
}

fn parse_node<'a>(text: &'a str, graph: &mut Graph) -> Option<(usize, &'a str)> {
    let text = text.trim_start();
    let end = text
        .char_indices()
        .find(|(_, c)| !(c.is_alphanumeric() || *c == '_'))
        .map(|(i, _)| i)
        .unwrap_or(text.len());
    if end == 0 {
        return None;
    }
    let id = &text[..end];
    let mut rest = &text[end..];
    let mut shape: Option<(String, bool)> = None;
    for (open, close, round) in [
        ("((", "))", true), ("([", "])", true), ("[[", "]]", false), ("[(", ")]", true),
        ("{{", "}}", false), ("[", "]", false), ("(", ")", true), ("{", "}", false),
    ] {
        if let Some(body) = rest.strip_prefix(open) {
            let at = body.find(close)?;
            let label = body[..at].trim().trim_matches('"').replace("<br/>", "\n").replace("<br>", "\n");
            shape = Some((label, round));
            rest = &body[at + close.len()..];
            break;
        }
    }
    let index = match graph.nodes.iter().position(|n| n.id == id) {
        Some(i) => i,
        None => {
            graph.nodes.push(Node { id: id.to_string(), label: id.to_string(), round: false });
            graph.nodes.len() - 1
        }
    };
    if let Some((label, round)) = shape {
        graph.nodes[index].label = label;
        graph.nodes[index].round = round;
    }
    Some((index, rest.trim()))
}

/// `-->`, `---`, `-.->`, `==>`, `-->|글|`, `-- 글 -->` 를 읽는다.
fn parse_link(text: &str) -> Option<(String, bool, &str)> {
    for (open, closes) in [("-- ", ["-->", "---"]), ("== ", ["==>", "==="]), ("-. ", [".->", ".-"])] {
        if let Some(body) = text.strip_prefix(open) {
            for close in closes {
                if let Some(at) = body.find(close) {
                    let label = body[..at].trim().to_string();
                    return Some((label, close.ends_with('>'), body[at + close.len()..].trim_start()));
                }
            }
            return None;
        }
    }
    let end = text.find(|c| !matches!(c, '-' | '=' | '.' | '>')).unwrap_or(text.len());
    if end < 3 {
        return None;
    }
    let arrow = text[..end].ends_with('>');
    let mut rest = text[end..].trim_start();
    let mut label = String::new();
    if let Some(body) = rest.strip_prefix('|') {
        let at = body.find('|')?;
        label = body[..at].trim().trim_matches('"').to_string();
        rest = body[at + 1..].trim_start();
    }
    Some((label, arrow, rest))
}

/// 각 노드의 단계: 들어오는 선을 따라 가장 긴 거리 (순환은 노드 수만큼만 반복)
fn layers(graph: &Graph) -> Vec<usize> {
    let n = graph.nodes.len();
    let mut layer = vec![0usize; n];
    // 먼저 나온 노드에서 뒤로 가는 선만 단계를 늘려 순환을 피한다.
    for _ in 0..n {
        for &(a, b, _, _) in &graph.edges {
            if a < b && layer[b] < layer[a] + 1 {
                layer[b] = layer[a] + 1;
            }
        }
    }
    layer
}

pub fn render(ui: &mut Ui, graph: &Graph, palette: &Palette) {
    let font = FontId::proportional(12.0);
    let galleys: Vec<_> = graph
        .nodes
        .iter()
        .map(|n| ui.fonts(|f| f.layout(n.label.clone(), font.clone(), palette.text, 180.0)))
        .collect();
    let sizes: Vec<egui::Vec2> = galleys.iter().map(|g| g.size() + vec2(20.0, 14.0)).collect();
    let layer = layers(graph);
    let count = layer.iter().max().copied().unwrap_or(0) + 1;
    let horizontal = graph.horizontal;
    let (gap_main, gap_cross) = (46.0_f32, 18.0_f32);
    let main = |s: egui::Vec2| if horizontal { s.x } else { s.y };
    let cross = |s: egui::Vec2| if horizontal { s.y } else { s.x };

    let thickness: Vec<f32> = (0..count)
        .map(|l| (0..sizes.len()).filter(|&i| layer[i] == l).map(|i| main(sizes[i])).fold(0.0, f32::max))
        .collect();
    let spans: Vec<f32> = (0..count)
        .map(|l| {
            let items: Vec<f32> = (0..sizes.len()).filter(|&i| layer[i] == l).map(|i| cross(sizes[i])).collect();
            items.iter().sum::<f32>() + gap_cross * items.len().saturating_sub(1) as f32
        })
        .collect();
    let widest = spans.iter().copied().fold(0.0, f32::max);
    let length = thickness.iter().sum::<f32>() + gap_main * (count - 1) as f32;

    let mut centers = vec![vec2(0.0, 0.0); sizes.len()];
    let mut along = 0.0;
    for l in 0..count {
        let mut across = (widest - spans[l]) / 2.0;
        for i in (0..sizes.len()).filter(|&i| layer[i] == l) {
            let m = along + thickness[l] / 2.0;
            let c = across + cross(sizes[i]) / 2.0;
            centers[i] = if horizontal { vec2(m, c) } else { vec2(c, m) };
            across += cross(sizes[i]) + gap_cross;
        }
        along += thickness[l] + gap_main;
    }
    let total = if horizontal { vec2(length, widest) } else { vec2(widest, length) } + vec2(24.0, 24.0);

    egui::ScrollArea::horizontal()
        .id_salt(("mermaid", graph.nodes.len(), total.x as i32, total.y as i32))
        .show(ui, |ui| {
            let (area, _) = ui.allocate_exact_size(total, Sense::hover());
            let painter = ui.painter_at(area);
            let origin = area.min + vec2(12.0, 12.0);
            let rects: Vec<Rect> = (0..sizes.len())
                .map(|i| Rect::from_center_size(origin + centers[i], sizes[i]))
                .collect();
            let line = Stroke::new(1.2, palette.text_muted);
            for (a, b, label, arrow) in &graph.edges {
                let (from, to) = (rects[*a], rects[*b]);
                let dir = (to.center() - from.center()).normalized();
                // 상자 테두리에서 시작하고 끝나게 한다.
                let edge = |r: Rect, d: egui::Vec2| {
                    let tx = if d.x.abs() > 1e-3 { r.width() / 2.0 / d.x.abs() } else { f32::MAX };
                    let ty = if d.y.abs() > 1e-3 { r.height() / 2.0 / d.y.abs() } else { f32::MAX };
                    r.center() + d * tx.min(ty)
                };
                let (p, q) = (edge(from, dir), edge(to, -dir));
                painter.line_segment([p, q], line);
                if *arrow {
                    let side = vec2(-dir.y, dir.x) * 4.0;
                    painter.add(egui::Shape::convex_polygon(
                        vec![q, q - dir * 8.0 + side, q - dir * 8.0 - side],
                        palette.text_muted,
                        Stroke::NONE,
                    ));
                }
                if !label.is_empty() {
                    let mid = pos2((p.x + q.x) / 2.0, (p.y + q.y) / 2.0);
                    let g = painter.layout_no_wrap(label.clone(), FontId::proportional(10.5), palette.text_muted);
                    let bg = Rect::from_center_size(mid, g.size() + vec2(6.0, 2.0));
                    painter.rect_filled(bg, Rounding::same(3.0), palette.surface);
                    painter.galley(mid - g.size() / 2.0, g, palette.text_muted);
                }
            }
            for (i, r) in rects.iter().enumerate() {
                let radius = if graph.nodes[i].round { r.height() / 2.0 } else { 5.0 };
                painter.rect(*r, Rounding::same(radius), palette.bg, Stroke::new(1.2, palette.primary));
                painter.galley(r.center() - galleys[i].size() / 2.0, galleys[i].clone(), palette.text);
            }
        });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_flowchart_chain_and_labels() {
        let g = parse("flowchart LR\n A[시작] -->|예| B{판단} --> C((끝))\n B -- 아니오 --> A").expect("graph");
        assert!(g.horizontal);
        assert_eq!(g.nodes.len(), 3);
        assert_eq!(g.edges.len(), 3);
        assert_eq!(g.edges[0].2, "예");
        assert_eq!(g.edges[2].2, "아니오");
        assert_eq!(layers(&g), vec![0, 1, 2]);
    }

    #[test]
    fn leaves_other_diagrams_as_code() {
        assert!(parse("sequenceDiagram\n A->>B: hi").is_none());
    }
}
