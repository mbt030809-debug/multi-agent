//! 폴더 메인창의 흐름 차트 · 배분 카드 · 단계 창 (안드로이드 FlowChartPanel·FolderPlanCard 이식)
use super::{AppAction, FlowOp, MbtAApp};
use crate::flow::*;
use crate::theme::Palette;
use eframe::egui::{self, Color32, Pos2, Rect, RichText, Rounding, Sense, Stroke, Ui, Vec2};

const NODE_W: f32 = 118.0;
const NODE_H: f32 = 58.0;
const COL_GAP: f32 = 34.0;
const ROW_GAP: f32 = 10.0;
const PER_COL: usize = 3;
const LANES: usize = 5;

fn status_color(st: FlowStatus, p: &Palette) -> Color32 {
    match st {
        FlowStatus::Waiting => p.text_muted,
        FlowStatus::Running => Color32::from_rgb(0x3B, 0x82, 0xF6),
        FlowStatus::Done => Color32::from_rgb(0x22, 0xC5, 0x5E),
        FlowStatus::Attention => Color32::from_rgb(0xF5, 0x9E, 0x0B),
    }
}

fn status_mark(st: FlowStatus) -> &'static str {
    match st {
        FlowStatus::Waiting => "○ 대기",
        FlowStatus::Running => "▶ 진행",
        FlowStatus::Done => "✓ 완료",
        FlowStatus::Attention => "! 확인 필요",
    }
}

/// 같은 깊이의 단계를 세 개씩 끊어 세로 칸으로 (앞 단계보다 항상 오른쪽)
pub fn visual_columns(chart: &FlowChart) -> Vec<Vec<FlowStep>> {
    chart.columns().into_iter().flat_map(|c| c.chunks(PER_COL).map(|x| x.to_vec()).collect::<Vec<_>>()).collect()
}

/// 단계 id → 노드 사각형 (배율 1, 원점 0)
pub fn layout(chart: &FlowChart) -> (Vec<(FlowStep, Rect)>, Vec2) {
    let cols = visual_columns(chart);
    let max_rows = cols.iter().map(|c| c.len()).max().unwrap_or(0);
    let total_h = max_rows as f32 * (NODE_H + ROW_GAP) - ROW_GAP;
    let mut out = Vec::new();
    for (ci, col) in cols.iter().enumerate() {
        let col_h = col.len() as f32 * (NODE_H + ROW_GAP) - ROW_GAP;
        let top = (total_h - col_h) / 2.0;
        for (ri, s) in col.iter().enumerate() {
            let min = Pos2::new(ci as f32 * (NODE_W + COL_GAP), top + ri as f32 * (NODE_H + ROW_GAP));
            out.push((s.clone(), Rect::from_min_size(min, Vec2::new(NODE_W, NODE_H))));
        }
    }
    let w = cols.len() as f32 * (NODE_W + COL_GAP) - COL_GAP;
    (out, Vec2::new(w.max(0.0), total_h.max(0.0)))
}

/// 차트를 그린다. 누른 단계 id 를 돌려줌
fn draw_chart(ui: &mut Ui, chart: &FlowChart, scale: f32, palette: &Palette, id_salt: &str) -> Option<String> {
    let (nodes, size) = layout(chart);
    // 아래 18px 은 칸을 건너뛰는 선이 지나는 통로
    let (rect, _) = ui.allocate_exact_size(size * scale + Vec2::new(8.0, 8.0 + 18.0 * scale), Sense::hover());
    let origin = rect.min + Vec2::splat(4.0);
    let at = |r: Rect| Rect::from_min_size(origin + r.min.to_vec2() * scale, r.size() * scale);
    let painter = ui.painter_at(rect);
    let line_col = palette.outline.linear_multiply(0.9);
    // 연결선: 앞 단계 오른쪽 → 칸 사이 통로(선마다 다른 줄) → 뒤 단계 왼쪽
    let mut lane = 0usize;
    for (s, r) in &nodes {
        for a in &s.after {
            let Some((_, pr)) = nodes.iter().find(|(p, _)| &p.id == a) else { continue };
            let (from, to) = (at(*pr), at(*r));
            let start = Pos2::new(from.right(), from.center().y);
            let end = Pos2::new(to.left(), to.center().y);
            let slot = (lane % LANES + 1) as f32 / (LANES + 1) as f32;
            let mid_x = to.left() - COL_GAP * scale * (1.0 - slot);
            let st = Stroke::new(1.2, line_col);
            let mut pts = vec![start];
            if to.left() - from.right() > COL_GAP * scale * 1.5 {
                // 사이에 칸이 있으면 노드를 가로지르지 않게 아래 통로로 돌아간다
                let x1 = from.right() + COL_GAP * scale * slot;
                let cy = origin.y + size.y * scale + (4.0 + (lane % LANES) as f32 * 3.0) * scale;
                pts.extend([Pos2::new(x1, start.y), Pos2::new(x1, cy), Pos2::new(mid_x, cy)]);
            } else {
                pts.push(Pos2::new(mid_x, start.y));
            }
            pts.extend([Pos2::new(mid_x, end.y), end]);
            lane += 1;
            painter.add(egui::Shape::line(pts, st));
            let h = 4.0 * scale;
            painter.add(egui::Shape::convex_polygon(
                vec![end, Pos2::new(end.x - h, end.y - h), Pos2::new(end.x - h, end.y + h)],
                line_col,
                Stroke::NONE,
            ));
        }
    }
    let mut clicked = None;
    for (s, r) in &nodes {
        let nr = at(*r);
        let st = s.status();
        let col = status_color(st, palette);
        let resp = ui.interact(nr, ui.id().with((id_salt, &s.id)), Sense::click());
        let fill = if resp.hovered() { palette.surface_variant } else { palette.surface };
        painter.rect(nr, Rounding::same(7.0 * scale), fill, Stroke::new(1.4, col));
        let font = |sz: f32| egui::FontId::proportional(sz * scale);
        let title_job = egui::text::LayoutJob {
            wrap: egui::text::TextWrapping {
                max_width: nr.width() - 10.0 * scale,
                max_rows: 3,
                break_anywhere: true,
                overflow_character: Some('…'),
            },
            ..egui::text::LayoutJob::simple(s.title.clone(), font(10.5), palette.text, nr.width() - 10.0 * scale)
        };
        let galley = ui.fonts(|f| f.layout_job(title_job));
        painter.galley(nr.min + Vec2::new(5.0, 4.0) * scale, galley, palette.text);
        let date = if s.updated_at > 0 { format_flow_time(s.updated_at) } else { String::new() };
        painter.text(nr.left_bottom() + Vec2::new(5.0, -3.0) * scale, egui::Align2::LEFT_BOTTOM, status_mark(st), font(9.0), col);
        painter.text(nr.right_bottom() + Vec2::new(-5.0, -3.0) * scale, egui::Align2::RIGHT_BOTTOM, date, font(8.5), palette.text_muted);
        if resp.clicked() {
            clicked = Some(s.id.clone());
        }
        resp.on_hover_text(format!("{}\n{}개 작업", s.title, s.tasks.len()));
    }
    clicked
}

fn legend(ui: &mut Ui, palette: &Palette) {
    ui.horizontal_wrapped(|ui| {
        for st in [FlowStatus::Waiting, FlowStatus::Running, FlowStatus::Done, FlowStatus::Attention] {
            ui.label(RichText::new(status_mark(st)).size(11.0).color(status_color(st, palette)));
        }
    });
}

/// 폴더 메인창 위쪽 흐름 차트 칸 (최대 160px, 넓으면 0.75배까지 줄이고 그래도 넓으면 가로 스크롤)
pub fn render_chart_panel(ui: &mut Ui, main_id: &str, chart: &FlowChart, collapsed: bool, palette: &Palette, actions: &mut Vec<AppAction>) {
    if chart.steps.is_empty() {
        return;
    }
    let edit = |op| AppAction::FlowEdit { main_id: main_id.to_string(), op };
    egui::Frame::none()
        .fill(palette.surface.linear_multiply(0.9))
        .inner_margin(egui::Margin::symmetric(10.0, 4.0))
        .show(ui, |ui| {
            ui.set_min_width(ui.available_width());
            ui.horizontal(|ui| {
                ui.label(RichText::new(format!("흐름 차트 ({}단계)", chart.steps.len())).size(11.5).strong().color(palette.text));
                if chart.updated_at > 0 {
                    ui.label(RichText::new(format!("수정 {}", format_flow_time(chart.updated_at))).size(10.0).color(palette.text_muted));
                }
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if ui.small_button(if collapsed { "펼치기" } else { "접기" }).clicked() {
                        actions.push(edit(FlowOp::ToggleCollapse));
                    }
                    if ui.small_button("확대").clicked() {
                        actions.push(edit(FlowOp::Zoom));
                    }
                });
            });
            if collapsed {
                return;
            }
            let (_, size) = layout(chart);
            let avail = ui.available_width() - 8.0;
            let scale = if size.x > avail { (avail / size.x).max(0.75) } else { 1.0 };
            egui::ScrollArea::both()
                .id_salt(("flow_panel", main_id))
                .max_height(160.0)
                .auto_shrink([false, true])
                .show(ui, |ui| {
                    if let Some(step) = draw_chart(ui, chart, scale, palette, "panel") {
                        actions.push(edit(FlowOp::OpenStep(step)));
                    }
                });
        });
}

/// 배분 카드 (말풍선 위). 카운트다운 중이면 '바로 실행' 버튼
pub fn render_plan_card(ui: &mut Ui, main_id: &str, view: &FolderPlanView, can_run_now: bool, palette: &Palette, actions: &mut Vec<AppAction>) {
    egui::Frame::none()
        .fill(palette.surface)
        .stroke(Stroke::new(1.0, palette.primary.linear_multiply(0.6)))
        .rounding(Rounding::same(9.0))
        .inner_margin(egui::Margin::same(8.0))
        .show(ui, |ui| {
            ui.set_max_width(ui.available_width().min(560.0));
            ui.horizontal(|ui| {
                let state = match view.state.as_str() {
                    "countdown" => "배분 계획",
                    "running" => "실행 중",
                    "done" => "완료",
                    _ => "중단됨",
                };
                ui.label(RichText::new(format!("📋 폴더 배분 · {}", state)).size(12.0).strong().color(palette.primary));
                if can_run_now && ui.small_button("바로 실행").clicked() {
                    actions.push(AppAction::FolderRunNow(main_id.to_string()));
                }
            });
            if !view.summary.is_empty() {
                ui.label(RichText::new(&view.summary).size(11.0).color(palette.text_muted));
            }
            for it in &view.items {
                let (mark, col) = match it.status.as_str() {
                    "running" => ("▶", Color32::from_rgb(0x3B, 0x82, 0xF6)),
                    "done" => ("✓", palette.success),
                    "error" => ("✕", palette.danger),
                    "cancelled" => ("⛔", palette.text_muted),
                    _ => ("○", palette.text_muted),
                };
                ui.horizontal_wrapped(|ui| {
                    ui.label(RichText::new(mark).size(11.0).color(col));
                    let who = if it.role.is_empty() { it.title.clone() } else { format!("{} · {}", it.title, it.role) };
                    ui.label(RichText::new(who).size(11.0).strong().color(palette.text));
                    ui.label(RichText::new(it.task.chars().take(140).collect::<String>()).size(11.0).color(palette.text_muted));
                });
            }
        });
}

/// 확대 창과 단계 창
pub fn render_flow_windows(app: &mut MbtAApp, ctx: &egui::Context, palette: &Palette, actions: &mut Vec<AppAction>) {
    if let Some(main_id) = app.flow_zoom.clone() {
        let chart = app.find_session(&main_id).and_then(|s| s.flow_chart.clone()).unwrap_or_default();
        let mut open = true;
        let scale_id = egui::Id::new(("flow_zoom_scale", &main_id));
        let mut scale: f32 = ctx.data(|d| d.get_temp(scale_id)).unwrap_or(1.0);
        egui::Window::new("흐름 차트 확대")
            .open(&mut open)
            .default_size([720.0, 420.0])
            .resizable(true)
            .show(ctx, |ui| {
                ui.horizontal(|ui| {
                    ui.add(egui::Slider::new(&mut scale, 0.5..=2.0).text("배율"));
                    if ui.button("원래대로").clicked() {
                        scale = 1.0;
                    }
                });
                legend(ui, palette);
                ui.separator();
                egui::ScrollArea::both().auto_shrink([false, false]).show(ui, |ui| {
                    if let Some(step) = draw_chart(ui, &chart, scale, palette, "zoom") {
                        actions.push(AppAction::FlowEdit { main_id: main_id.clone(), op: FlowOp::OpenStep(step) });
                    }
                });
            });
        ctx.data_mut(|d| d.insert_temp(scale_id, scale));
        if !open {
            app.flow_zoom = None;
        }
    }

    let Some((main_id, step_id)) = app.flow_step_dialog.clone() else { return };
    let step = app.find_session(&main_id).and_then(|s| s.flow_chart.as_ref()).and_then(|c| c.step(&step_id).cloned());
    let Some(step) = step else {
        app.flow_step_dialog = None;
        return;
    };
    let titles: Vec<(String, String)> = app.sessions.iter().map(|s| (s.id.clone(), s.title.clone())).collect();
    let mut open = true;
    let edit = |op| AppAction::FlowEdit { main_id: main_id.clone(), op };
    egui::Window::new("흐름 단계")
        .open(&mut open)
        .collapsible(false)
        .resizable(false)
        .default_width(380.0)
        .show(ctx, |ui| {
            let st = step.status();
            ui.horizontal(|ui| {
                ui.label(RichText::new(&step.title).strong().size(13.0).color(palette.text));
                ui.label(RichText::new(status_mark(st)).size(11.0).color(status_color(st, palette)));
            });
            if step.updated_at > 0 {
                ui.label(RichText::new(format!("수정 {}", format_flow_time(step.updated_at))).size(10.5).color(palette.text_muted));
            }
            ui.separator();
            if step.tasks.is_empty() {
                ui.label(RichText::new("맡긴 작업이 없습니다.").size(11.0).color(palette.text_muted));
            }
            for t in &step.tasks {
                let name = titles.iter().find(|(id, _)| id == &t.session_id).map(|(_, n)| n.clone()).unwrap_or_else(|| "(삭제된 세션)".into());
                ui.horizontal_wrapped(|ui| {
                    let label = match t.status.as_str() {
                        FLOW_RUNNING => "진행",
                        FLOW_DONE => "완료",
                        FLOW_ASKING => "질문 대기",
                        FLOW_STOPPED => "중단",
                        _ => "실패",
                    };
                    ui.label(RichText::new(format!("{} [{}]", name, label)).size(11.0).strong());
                    if ui.small_button("세션 열기").clicked() {
                        actions.push(AppAction::SelectSession { session_id: t.session_id.clone(), secondary: false });
                    }
                });
                ui.label(RichText::new(&t.summary).size(10.5).color(palette.text_muted));
            }
            ui.separator();
            ui.horizontal(|ui| {
                ui.add(egui::TextEdit::singleline(&mut app.flow_rename_draft).desired_width(200.0).hint_text("새 이름"));
                if ui.button("이름 바꾸기").clicked() && !app.flow_rename_draft.trim().is_empty() {
                    actions.push(edit(FlowOp::Rename(step_id.clone(), app.flow_rename_draft.trim().to_string())));
                }
            });
            ui.horizontal(|ui| {
                if st == FlowStatus::Attention && ui.button("확인 완료").clicked() {
                    actions.push(edit(FlowOp::Ack(step_id.clone())));
                }
                let del = match app.flow_delete_confirm {
                    0 => "단계 삭제",
                    1 => "정말 삭제? (한 번 더)",
                    _ => "삭제",
                };
                if ui.button(RichText::new(del).color(palette.danger)).clicked() {
                    app.flow_delete_confirm += 1;
                    if app.flow_delete_confirm >= 2 {
                        actions.push(edit(FlowOp::Delete(step_id.clone())));
                        app.flow_delete_confirm = 0;
                        app.flow_step_dialog = None;
                    }
                }
            });
        });
    if !open {
        app.flow_step_dialog = None;
        app.flow_delete_confirm = 0;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn step(id: &str, after: &[&str]) -> FlowStep {
        FlowStep {
            id: id.into(),
            title: id.into(),
            after: after.iter().map(|s| s.to_string()).collect(),
            tasks: vec![],
            done_at_start: false,
            updated_at: 0,
        }
    }

    #[test]
    fn columns_hold_at_most_three_and_follow_order() {
        let chart = FlowChart {
            steps: vec![step("a", &[]), step("b", &["a"]), step("c", &["a"]), step("d", &["a"]), step("e", &["a"]), step("f", &["b"])],
            updated_at: 0,
        };
        let cols = visual_columns(&chart);
        assert!(cols.iter().all(|c| c.len() <= 3));
        assert_eq!(cols.len(), 4); // a | b c d | e | f
        let (nodes, _) = layout(&chart);
        let x = |id: &str| nodes.iter().find(|(s, _)| s.id == id).unwrap().1.left();
        assert!(x("a") < x("b") && x("b") < x("f"));
    }
}
