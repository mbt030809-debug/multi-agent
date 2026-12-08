use crate::theme::Palette;
use egui::{pos2, vec2, Color32, Painter, Pos2, Rect, Rounding, Sense, Stroke, Ui};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum IconKind {
    ClaudeSpark,
    Search,
    Settings,
    Split,
    Desktop,
    Mobile,
    Folder,
    FolderOpen,
    Handoff,
    Orch,
    Shield,
    Bolt,
    Attach,
    Send,
    Stop,
    Plus,
    Close,
    Wiki,
    Git,
    ChevronDown,
    ChevronRight,
    File,
    Home,
    Up,
    Minimize,
    Maximize,
}

/// 이모지 대신 MbtA와 동일한 깔끔한 벡터 아이콘을 직접 그린다 (리눅스 폰트 깨짐 0%)
pub fn draw_icon(painter: &Painter, rect: Rect, kind: IconKind, color: Color32) {
    let c = rect.center();
    let r = rect.width().min(rect.height()) * 0.42;
    let sw = (r * 0.24).clamp(1.2, 2.2);
    let stroke = Stroke::new(sw, color);

    match kind {
        IconKind::ClaudeSpark => {
            // Claude 6방향 스파크 마크
            for i in 0..6 {
                let angle = (i as f32) * std::f32::consts::PI / 3.0;
                let dx = angle.cos() * r;
                let dy = angle.sin() * r;
                painter.line_segment([c, pos2(c.x + dx, c.y + dy)], Stroke::new(sw * 1.1, color));
            }
            painter.circle_filled(c, r * 0.22, color);
        }
        IconKind::Search => {
            let lens_c = pos2(c.x - r * 0.18, c.y - r * 0.18);
            painter.circle_stroke(lens_c, r * 0.58, stroke);
            painter.line_segment(
                [
                    pos2(lens_c.x + r * 0.42, lens_c.y + r * 0.42),
                    pos2(c.x + r * 0.92, c.y + r * 0.92),
                ],
                stroke,
            );
        }
        IconKind::Settings => {
            painter.circle_stroke(c, r * 0.42, stroke);
            for i in 0..6 {
                let a = (i as f32) * std::f32::consts::PI / 3.0;
                let p1 = pos2(c.x + a.cos() * r * 0.62, c.y + a.sin() * r * 0.62);
                let p2 = pos2(c.x + a.cos() * r * 0.95, c.y + a.sin() * r * 0.95);
                painter.line_segment([p1, p2], Stroke::new(sw * 1.15, color));
            }
        }
        IconKind::Split => {
            let box_r = Rect::from_center_size(c, vec2(r * 1.85, r * 1.55));
            painter.rect_stroke(box_r, Rounding::same(2.0), stroke);
            painter.line_segment([pos2(c.x, box_r.top()), pos2(c.x, box_r.bottom())], stroke);
        }
        IconKind::Desktop => {
            let mon = Rect::from_center_size(pos2(c.x, c.y - r * 0.12), vec2(r * 1.9, r * 1.35));
            painter.rect_stroke(mon, Rounding::same(2.0), stroke);
            // 좌측 펼침 사이드바 표시선
            painter.line_segment(
                [pos2(mon.left() + mon.width() * 0.32, mon.top()), pos2(mon.left() + mon.width() * 0.32, mon.bottom())],
                stroke,
            );
            painter.line_segment(
                [pos2(c.x - r * 0.45, mon.bottom() + r * 0.32), pos2(c.x + r * 0.45, mon.bottom() + r * 0.32)],
                stroke,
            );
        }
        IconKind::Mobile => {
            let phone = Rect::from_center_size(c, vec2(r * 1.25, r * 1.9));
            painter.rect_stroke(phone, Rounding::same(2.5), stroke);
            painter.line_segment(
                [pos2(phone.left() + 2.0, phone.top() + r * 0.38), pos2(phone.right() - 2.0, phone.top() + r * 0.38)],
                Stroke::new(sw * 0.85, color),
            );
            painter.circle_filled(pos2(c.x, phone.bottom() - r * 0.22), sw * 0.55, color);
        }
        IconKind::Folder | IconKind::FolderOpen => {
            let body = Rect::from_min_max(
                pos2(c.x - r * 0.95, c.y - r * 0.45),
                pos2(c.x + r * 0.95, c.y + r * 0.8),
            );
            let tab = Rect::from_min_max(
                pos2(c.x - r * 0.95, c.y - r * 0.78),
                pos2(c.x - r * 0.1, c.y - r * 0.4),
            );
            if kind == IconKind::FolderOpen {
                painter.rect_stroke(body, Rounding::same(2.0), stroke);
                painter.rect_filled(tab, Rounding::same(1.5), color);
            } else {
                painter.rect_filled(body, Rounding::same(2.0), color.linear_multiply(0.85));
                painter.rect_filled(tab, Rounding::same(1.5), color);
            }
        }
        IconKind::Handoff => {
            // 우상향 전달 화살표
            let p1 = pos2(c.x - r * 0.7, c.y + r * 0.6);
            let p2 = pos2(c.x + r * 0.7, c.y - r * 0.65);
            painter.line_segment([p1, p2], stroke);
            painter.line_segment([p2, pos2(p2.x - r * 0.55, p2.y)], stroke);
            painter.line_segment([p2, pos2(p2.x, p2.y + r * 0.55)], stroke);
        }
        IconKind::Orch => {
            // 메인 노드 -> 서브 2개 트리
            let top = pos2(c.x, c.y - r * 0.62);
            let bl = pos2(c.x - r * 0.65, c.y + r * 0.62);
            let br = pos2(c.x + r * 0.65, c.y + r * 0.62);
            painter.line_segment([top, bl], stroke);
            painter.line_segment([top, br], stroke);
            painter.circle_filled(top, r * 0.28, color);
            painter.circle_filled(bl, r * 0.24, color);
            painter.circle_filled(br, r * 0.24, color);
        }
        IconKind::Shield => {
            let pts = vec![
                pos2(c.x, c.y - r * 0.92),
                pos2(c.x + r * 0.78, c.y - r * 0.52),
                pos2(c.x + r * 0.68, c.y + r * 0.3),
                pos2(c.x, c.y + r * 0.92),
                pos2(c.x - r * 0.68, c.y + r * 0.3),
                pos2(c.x - r * 0.78, c.y - r * 0.52),
            ];
            painter.add(egui::Shape::closed_line(pts, stroke));
        }
        IconKind::Bolt => {
            let pts = vec![
                pos2(c.x + r * 0.15, c.y - r * 0.95),
                pos2(c.x - r * 0.65, c.y + r * 0.08),
                pos2(c.x + r * 0.05, c.y + r * 0.08),
                pos2(c.x - r * 0.2, c.y + r * 0.95),
                pos2(c.x + r * 0.65, c.y - r * 0.12),
                pos2(c.x - r * 0.05, c.y - r * 0.12),
            ];
            painter.add(egui::Shape::convex_polygon(pts, color, Stroke::NONE));
        }
        IconKind::Attach => {
            let r_outer = Rect::from_center_size(c, vec2(r * 0.95, r * 1.75));
            painter.rect_stroke(r_outer, Rounding::same(r * 0.45), stroke);
            let r_inner = Rect::from_center_size(pos2(c.x, c.y + r * 0.15), vec2(r * 0.45, r * 0.95));
            painter.rect_stroke(r_inner, Rounding::same(r * 0.22), Stroke::new(sw * 0.85, color));
        }
        IconKind::Send => {
            let pts = vec![
                pos2(c.x - r * 0.82, c.y - r * 0.72),
                pos2(c.x + r * 0.92, c.y),
                pos2(c.x - r * 0.82, c.y + r * 0.72),
                pos2(c.x - r * 0.35, c.y),
            ];
            painter.add(egui::Shape::closed_line(pts, stroke));
        }
        IconKind::Stop => {
            let sq = Rect::from_center_size(c, vec2(r * 1.3, r * 1.3));
            painter.rect_filled(sq, Rounding::same(2.0), color);
        }
        IconKind::Plus => {
            painter.line_segment([pos2(c.x - r * 0.75, c.y), pos2(c.x + r * 0.75, c.y)], stroke);
            painter.line_segment([pos2(c.x, c.y - r * 0.75), pos2(c.x, c.y + r * 0.75)], stroke);
        }
        IconKind::Close => {
            let d = r * 0.62;
            painter.line_segment([pos2(c.x - d, c.y - d), pos2(c.x + d, c.y + d)], stroke);
            painter.line_segment([pos2(c.x + d, c.y - d), pos2(c.x - d, c.y + d)], stroke);
        }
        IconKind::Wiki => {
            // 지식 그래프(Wiki) 노드 네트워크 아이콘: 중앙 노드 + 위성 노드 4개 + 연결선
            let n1 = pos2(c.x - r * 0.72, c.y - r * 0.58);
            let n2 = pos2(c.x + r * 0.75, c.y - r * 0.45);
            let n3 = pos2(c.x + r * 0.62, c.y + r * 0.68);
            let n4 = pos2(c.x - r * 0.68, c.y + r * 0.58);
            let edge_stroke = Stroke::new(sw * 0.85, color.linear_multiply(0.75));
            painter.line_segment([c, n1], edge_stroke);
            painter.line_segment([c, n2], edge_stroke);
            painter.line_segment([c, n3], edge_stroke);
            painter.line_segment([c, n4], edge_stroke);
            painter.line_segment([n1, n2], Stroke::new(sw * 0.6, color.linear_multiply(0.45)));
            painter.circle_filled(n1, r * 0.22, color);
            painter.circle_filled(n2, r * 0.22, color);
            painter.circle_filled(n3, r * 0.22, color);
            painter.circle_filled(n4, r * 0.22, color);
            painter.circle_filled(c, r * 0.30, color);
        }
        IconKind::Git => {
            let p1 = pos2(c.x - r * 0.45, c.y - r * 0.65);
            let p2 = pos2(c.x - r * 0.45, c.y + r * 0.65);
            let p3 = pos2(c.x + r * 0.55, c.y - r * 0.15);
            painter.line_segment([p1, p2], stroke);
            painter.line_segment([p2, p3], stroke);
            painter.circle_filled(p1, r * 0.24, color);
            painter.circle_filled(p2, r * 0.24, color);
            painter.circle_filled(p3, r * 0.24, color);
        }
        IconKind::ChevronDown => {
            painter.line_segment([pos2(c.x - r * 0.6, c.y - r * 0.25), pos2(c.x, c.y + r * 0.35)], stroke);
            painter.line_segment([pos2(c.x, c.y + r * 0.35), pos2(c.x + r * 0.6, c.y - r * 0.25)], stroke);
        }
        IconKind::ChevronRight => {
            painter.line_segment([pos2(c.x - r * 0.25, c.y - r * 0.6), pos2(c.x + r * 0.35, c.y)], stroke);
            painter.line_segment([pos2(c.x + r * 0.35, c.y), pos2(c.x - r * 0.25, c.y + r * 0.6)], stroke);
        }
        IconKind::File => {
            let doc = Rect::from_center_size(c, vec2(r * 1.4, r * 1.8));
            painter.rect_stroke(doc, Rounding::same(2.0), stroke);
            painter.line_segment(
                [pos2(doc.left() + r * 0.3, c.y), pos2(doc.right() - r * 0.3, c.y)],
                Stroke::new(sw * 0.8, color),
            );
            painter.line_segment(
                [pos2(doc.left() + r * 0.3, c.y + r * 0.35), pos2(doc.right() - r * 0.3, c.y + r * 0.35)],
                Stroke::new(sw * 0.8, color),
            );
        }
        IconKind::Home => {
            painter.line_segment([pos2(c.x - r * 0.85, c.y), pos2(c.x, c.y - r * 0.82)], stroke);
            painter.line_segment([pos2(c.x, c.y - r * 0.82), pos2(c.x + r * 0.85, c.y)], stroke);
            let house = Rect::from_min_max(pos2(c.x - r * 0.6, c.y), pos2(c.x + r * 0.6, c.y + r * 0.82));
            painter.rect_stroke(house, Rounding::same(1.0), stroke);
        }
        IconKind::Up => {
            painter.line_segment([pos2(c.x, c.y + r * 0.75), pos2(c.x, c.y - r * 0.72)], stroke);
            painter.line_segment([pos2(c.x - r * 0.55, c.y - r * 0.2), pos2(c.x, c.y - r * 0.72)], stroke);
            painter.line_segment([pos2(c.x + r * 0.55, c.y - r * 0.2), pos2(c.x, c.y - r * 0.72)], stroke);
        }
        IconKind::Minimize => {
            painter.line_segment([pos2(c.x - r * 0.7, c.y + r * 0.35), pos2(c.x + r * 0.7, c.y + r * 0.35)], stroke);
        }
        IconKind::Maximize => {
            let sq = Rect::from_center_size(c, vec2(r * 1.35, r * 1.35));
            painter.rect_stroke(sq, Rounding::same(1.5), stroke);
        }
    }
}

/// 클릭 가능한 벡터 아이콘 버튼
pub fn icon_button(
    ui: &mut Ui,
    kind: IconKind,
    box_size: f32,
    icon_color: Color32,
    bg_color: Color32,
    tooltip: &str,
) -> bool {
    let (rect, resp) = ui.allocate_exact_size(vec2(box_size, box_size), Sense::click());
    let fill = if resp.hovered() {
        if bg_color == Color32::TRANSPARENT {
            Color32::from_white_alpha(18)
        } else {
            bg_color.linear_multiply(1.25)
        }
    } else {
        bg_color
    };
    if fill != Color32::TRANSPARENT {
        ui.painter().rect_filled(rect, Rounding::same(6.0), fill);
    }
    let inner = rect.shrink(box_size * 0.2);
    draw_icon(ui.painter(), inner, kind, icon_color);
    resp.on_hover_text(tooltip).clicked()
}

/// 인라인 작은 아이콘 표시
pub fn paint_inline_icon(ui: &mut Ui, kind: IconKind, size: f32, color: Color32) {
    let (rect, _) = ui.allocate_exact_size(vec2(size, size), Sense::hover());
    draw_icon(ui.painter(), rect, kind, color);
}

/// MbtA SessionStatusBadge (작업 중 주황 원 / 완료 초록 점 / 질문 ? 배지)
pub fn paint_status_badge(
    ui: &mut Ui,
    sending: bool,
    unread_done: bool,
    has_question: bool,
    palette: &Palette,
) {
    if !sending && !unread_done && !has_question {
        return;
    }
    let (rect, _) = ui.allocate_exact_size(vec2(10.0, 14.0), Sense::hover());
    let c: Pos2 = rect.center();
    if has_question {
        ui.painter().circle_filled(c, 5.0, palette.primary);
        ui.painter().text(
            c,
            egui::Align2::CENTER_CENTER,
            "?",
            egui::FontId::proportional(8.5),
            Color32::WHITE,
        );
    } else if sending {
        ui.painter().circle_filled(c, 4.0, palette.warning);
    } else if unread_done {
        ui.painter().circle_filled(c, 4.0, palette.success);
    }
}
