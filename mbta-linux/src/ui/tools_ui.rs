//! 4순위 도구 화면: Git diff·커밋·푸시·CI, 사용 한도, 전역 지침·스킬 창, 업데이트 확인, 파일 참조 카드
use super::{AppAction, MbtAApp};
use crate::model::{ChatMessage, MessageRole};
use crate::theme::Palette;
use crate::tools::*;
use eframe::egui::{self, Color32, RichText, Rounding, Stroke, Ui};
use std::collections::HashMap;
use std::path::PathBuf;
use std::time::{Duration, Instant};

pub enum ToolMsg {
    Quota(Quota),
    GitPanel(GitPanel),
    GitOut(String),
    GitStatus(crate::git_ops::GitWorkspaceStatus),
    Release(Result<Release, String>),
    Download { key: String, result: Result<String, String> },
}

#[derive(Default)]
pub struct ToolsState {
    pub quota: Option<Quota>,
    pub quota_loading: bool,
    pub quota_at: Option<Instant>,
    pub git: GitPanel,
    pub git_loading: bool,
    pub git_msg: String,
    pub git_feedback: String,
    pub git_busy: bool,
    pub git_out: String,
    pub show_rules: bool,
    pub rules_text: String,
    pub rules_source: String,
    pub rules_note: String,
    pub show_skills: bool,
    pub skills: Vec<Skill>,
    pub skill_sel: Option<String>,
    pub skill_name: String,
    pub skill_desc: String,
    pub skill_body: String,
    pub skill_note: String,
    pub skill_trash_armed: bool,
    pub update_note: String,
    pub update_rel: Option<Release>,
    pub update_busy: bool,
    pub downloads: HashMap<String, String>,
}

pub fn home() -> PathBuf {
    dirs::home_dir().unwrap_or_else(|| PathBuf::from("."))
}

fn downloads_dir() -> PathBuf {
    dirs::download_dir()
        .filter(|d| d.is_dir())
        .or_else(|| Some(home().join("Downloads")).filter(|d| d.is_dir()))
        .unwrap_or_else(home)
}

impl MbtAApp {
    pub fn drain_tools(&mut self) {
        while let Ok(m) = self.tool_rx.try_recv() {
            let t = &mut self.tools;
            match m {
                ToolMsg::Quota(q) => {
                    t.quota_loading = false;
                    t.quota_at = Some(Instant::now());
                    // 실패하면 이전 값은 두고 오류만 표시
                    if !q.error.is_empty() {
                        if let Some(old) = t.quota.as_mut() {
                            old.error = q.error;
                            continue;
                        }
                    }
                    t.quota = Some(q);
                }
                ToolMsg::GitPanel(p) => {
                    t.git_loading = false;
                    t.git = p;
                }
                ToolMsg::GitStatus(st) => self.git_status_cache = st,
                ToolMsg::GitOut(s) => {
                    t.git_busy = false;
                    t.git_out = s;
                }
                ToolMsg::Release(r) => {
                    t.update_busy = false;
                    match r {
                        Ok(rel) => {
                            let cur = env!("CARGO_PKG_VERSION");
                            t.update_note = if is_newer(&rel.version, cur) {
                                format!("새 버전 v{} 이 있습니다 (현재 v{}).", rel.version, cur)
                            } else {
                                format!("최신 버전입니다 (v{}).", cur)
                            };
                            t.update_rel = is_newer(&rel.version, cur).then_some(rel);
                        }
                        Err(e) => t.update_note = e,
                    }
                }
                ToolMsg::Download { key, result } => {
                    let s = match result {
                        Ok(p) => format!("저장됨 · {}", p),
                        Err(e) => format!("실패 · {}", e),
                    };
                    if key == "__update__" {
                        t.update_busy = false;
                        t.update_note = s.clone();
                    }
                    t.downloads.insert(key, s);
                }
            }
        }
    }

    /// 5분마다(또는 [force]) 사용 한도를 다시 읽는다
    pub fn refresh_quota(&mut self, ctx: &egui::Context, force: bool) {
        let t = &mut self.tools;
        if t.quota_loading || (!force && t.quota_at.map(|a| a.elapsed() < Duration::from_secs(300)).unwrap_or(false)) {
            return;
        }
        t.quota_loading = true;
        let (tx, ctx) = (self.tool_tx.clone(), ctx.clone());
        std::thread::spawn(move || {
            let _ = tx.send(ToolMsg::Quota(fetch_quota(&home())));
            ctx.request_repaint();
        });
    }

    pub fn load_git_panel(&mut self, dir: String, ctx: &egui::Context) {
        self.tools.git_loading = true;
        self.tools.git_out.clear();
        let (tx, ctx) = (self.tool_tx.clone(), ctx.clone());
        std::thread::spawn(move || {
            let _ = tx.send(ToolMsg::GitPanel(git_panel(&dir)));
            ctx.request_repaint();
        });
    }

    fn run_git(&mut self, dir: String, commit: Option<String>, ctx: &egui::Context) {
        self.tools.git_busy = true;
        let (tx, ctx) = (self.tool_tx.clone(), ctx.clone());
        std::thread::spawn(move || {
            let (ok, out) = match commit {
                Some(m) => git_commit(&dir, &m),
                None => git_push(&dir),
            };
            let _ = tx.send(ToolMsg::GitOut(format!("{} · {}", if ok { "성공" } else { "실패" }, if out.is_empty() { "완료".into() } else { out })));
            let _ = tx.send(ToolMsg::GitPanel(git_panel(&dir)));
            let _ = tx.send(ToolMsg::GitStatus(crate::git_ops::inspect_git_workspace(&dir)));
            ctx.request_repaint();
        });
    }

    pub fn start_download(&mut self, url: String, name: String, ctx: &egui::Context) {
        let dest = download_target(&downloads_dir(), &name);
        self.tools.downloads.insert(url.clone(), "내려받는 중...".into());
        let (tx, ctx) = (self.tool_tx.clone(), ctx.clone());
        std::thread::spawn(move || {
            let result = download(&url, &dest).map(|_| dest.to_string_lossy().to_string());
            let _ = tx.send(ToolMsg::Download { key: url, result });
            ctx.request_repaint();
        });
    }

    /// 답변 완료 알림: 창이 비활성일 때만
    pub fn notify_done(&self, ctx: &egui::Context, session_id: &str, text: &str) {
        if !self.settings.notify_enabled || ctx.input(|i| i.viewport().focused.unwrap_or(true)) {
            return;
        }
        let title = self.find_session(session_id).map(|s| s.title.clone()).unwrap_or_default();
        let body = crate::quick_replies::strip_ask_markers(text).lines().find(|l| !l.trim().is_empty()).unwrap_or("답변 완료").to_string();
        notify(&format!("MbtA · {}", title), &body);
    }
}

/// Git 창의 diff·커밋·푸시·CI 칸
pub fn git_section(app: &mut MbtAApp, ui: &mut Ui, sid: &str, dir: &str, palette: &Palette, actions: &mut Vec<AppAction>) {
    let ctx = ui.ctx().clone();
    ui.horizontal(|ui| {
        ui.label(RichText::new("Diff · 커밋 · CI").strong());
        if app.tools.git_loading || app.tools.git_busy {
            ui.spinner();
        }
    });
    let g = app.tools.git.clone();
    if !g.is_git {
        if !g.error.is_empty() && !app.tools.git_loading {
            ui.label(RichText::new(&g.error).size(11.0).color(palette.text_muted));
        }
        return;
    }
    ui.label(RichText::new(format!("변경 {}개", g.files.len())).size(11.5));
    if !g.ci.is_empty() {
        ui.label(RichText::new(format!("CI: {}", g.ci)).size(11.0).color(palette.primary));
    }
    ui.horizontal(|ui| {
        ui.add(egui::TextEdit::singleline(&mut app.tools.git_msg).hint_text("커밋 메시지").desired_width(260.0));
        let can = !app.tools.git_busy;
        if ui.add_enabled(can && !g.files.is_empty(), egui::Button::new("커밋")).clicked() {
            let m = app.tools.git_msg.clone();
            app.run_git(dir.to_string(), Some(m), &ctx);
            app.tools.git_msg.clear();
        }
        if ui.add_enabled(can, egui::Button::new("푸시")).clicked() {
            app.run_git(dir.to_string(), None, &ctx);
        }
    });
    if !app.tools.git_out.is_empty() {
        // 긴 git 출력은 3줄만 (전체는 마우스를 올리면)
        let short: Vec<&str> = app.tools.git_out.lines().filter(|l| !l.trim().is_empty()).take(3).collect();
        ui.label(RichText::new(short.join("\n")).size(11.0).color(palette.warning)).on_hover_text(&app.tools.git_out);
    }
    if g.diff.trim().is_empty() {
        return;
    }
    egui::ScrollArea::both().id_salt("git_diff").max_height(220.0).show(ui, |ui| {
        for line in g.diff.lines().take(200) {
            let col = if line.starts_with("@@") || line.starts_with("diff --git") {
                palette.primary
            } else if line.starts_with('+') && !line.starts_with("+++") {
                palette.success
            } else if line.starts_with('-') && !line.starts_with("---") {
                palette.danger
            } else {
                palette.text_muted
            };
            ui.label(RichText::new(line).monospace().size(11.0).color(col));
        }
    });
    ui.horizontal(|ui| {
        ui.add(egui::TextEdit::singleline(&mut app.tools.git_feedback).hint_text("Diff 수정 피드백").desired_width(300.0));
        if ui.add_enabled(!app.tools.git_feedback.trim().is_empty(), egui::Button::new("전송")).clicked() {
            actions.push(AppAction::SendPrompt { session_id: sid.to_string(), prompt: diff_feedback_prompt(&app.tools.git_feedback, &g.diff) });
            app.tools.git_feedback.clear();
        }
    });
}

/// 토큰 창의 사용 한도 칸 (5시간·주간)
pub fn quota_section(app: &mut MbtAApp, ui: &mut Ui, palette: &Palette) {
    let ctx = ui.ctx().clone();
    ui.horizontal(|ui| {
        ui.label(RichText::new("Claude 사용 한도").strong());
        if app.tools.quota_loading {
            ui.spinner();
        } else if ui.small_button("새로고침").clicked() {
            app.refresh_quota(&ctx, true);
        }
    });
    let Some(q) = app.tools.quota.clone() else {
        ui.label(RichText::new("불러오는 중...").size(11.0).color(palette.text_muted));
        return;
    };
    let now = crate::flow::now_ms();
    for (name, left, reset) in [("5시간 한도", q.five_left, q.five_reset_ms), ("주간 한도", q.week_left, q.week_reset_ms)] {
        let Some(left) = left else { continue };
        // 초기화 시각이 지났으면 다시 읽기 전까지 가득 찬 것으로 본다 (안드로이드와 같음)
        let left = if reset > 0 && now >= reset { 100 } else { left };
        ui.horizontal(|ui| {
            ui.label(RichText::new(name).size(12.0).strong());
            ui.label(RichText::new(format!("남음 {}%", left)).size(12.0).color(quota_color(left, palette)));
            let r = format_reset(reset, now);
            ui.label(RichText::new(if r.is_empty() { "초기화 시각 정보 없음".to_string() } else { format!("초기화: {}", r) }).size(11.0).color(palette.text_muted));
        });
    }
    if !q.error.is_empty() {
        ui.label(RichText::new(&q.error).size(11.0).color(palette.warning));
    }
}

pub fn quota_color(left: u8, palette: &Palette) -> Color32 {
    if left < 10 {
        palette.danger
    } else if left < 30 {
        palette.warning
    } else {
        palette.text_muted
    }
}

/// 설정 창의 도구 칸
pub fn settings_section(app: &mut MbtAApp, ui: &mut Ui, palette: &Palette) {
    let ctx = ui.ctx().clone();
    ui.label(RichText::new("도구").strong());
    ui.horizontal_wrapped(|ui| {
        if ui.button("전역 지침 편집").clicked() {
            let (text, src) = read_global_rules(&home());
            app.tools.rules_text = text;
            app.tools.rules_source = src;
            app.tools.rules_note.clear();
            app.tools.show_rules = true;
        }
        if ui.button("스킬 관리").clicked() {
            app.tools.skills = list_skills(&home());
            app.tools.skill_note.clear();
            app.tools.show_skills = true;
        }
    });
    if ui.checkbox(&mut app.settings.notify_enabled, "창이 비활성일 때 답변 완료 알림 (notify-send)").changed() {
        crate::storage::save_settings(&app.settings);
    }
    ui.horizontal_wrapped(|ui| {
        ui.label(RichText::new(format!("현재 v{}", env!("CARGO_PKG_VERSION"))).size(11.5));
        if ui.add_enabled(!app.tools.update_busy, egui::Button::new("업데이트 확인")).clicked() {
            app.tools.update_busy = true;
            app.tools.update_note = "확인 중...".into();
            let (tx, c) = (app.tool_tx.clone(), ctx.clone());
            std::thread::spawn(move || {
                let _ = tx.send(ToolMsg::Release(fetch_release()));
                c.request_repaint();
            });
        }
        if let Some(rel) = app.tools.update_rel.clone() {
            if let Some((name, url)) = asset_for_arch(&rel) {
                if ui.add_enabled(!app.tools.update_busy, egui::Button::new(format!("v{} 내려받기", rel.version))).clicked() {
                    app.tools.update_busy = true;
                    app.tools.update_note = "내려받는 중...".into();
                    let dest = download_target(&downloads_dir(), &format!("{}-v{}", name, rel.version));
                    let (tx, c) = (app.tool_tx.clone(), ctx.clone());
                    std::thread::spawn(move || {
                        let result = download(&url, &dest).map(|_| {
                            #[cfg(unix)]
                            {
                                use std::os::unix::fs::PermissionsExt;
                                let _ = std::fs::set_permissions(&dest, std::fs::Permissions::from_mode(0o755));
                            }
                            dest.to_string_lossy().to_string()
                        });
                        let _ = tx.send(ToolMsg::Download { key: "__update__".into(), result });
                        c.request_repaint();
                    });
                }
            }
        }
    });
    if !app.tools.update_note.is_empty() {
        ui.label(RichText::new(&app.tools.update_note).size(11.0).color(palette.text_muted));
    }
}

/// 전역 지침 창과 스킬 창
pub fn render_tool_windows(app: &mut MbtAApp, ctx: &egui::Context, palette: &Palette) {
    render_image_zoom(ctx);
    if app.tools.show_rules {
        let mut open = true;
        egui::Window::new("전역 지침 (CLAUDE.md)")
            .open(&mut open)
            .default_size([560.0, 420.0])
            .show(ctx, |ui| {
                let src = if app.tools.rules_source.is_empty() { "아직 없음 → ~/.claude/CLAUDE.md 에 새로 만듭니다".to_string() } else { app.tools.rules_source.clone() };
                ui.label(RichText::new(format!("읽은 파일: {}", src)).size(11.0).color(palette.text_muted));
                ui.label(RichText::new("저장하면 ~/.claude/CLAUDE.md 에 쓰고, ~/.gemini 가 있으면 GEMINI.md 도 같은 내용으로 맞춥니다.").size(11.0).color(palette.text_muted));
                egui::ScrollArea::vertical().max_height(300.0).show(ui, |ui| {
                    ui.add(egui::TextEdit::multiline(&mut app.tools.rules_text).desired_rows(14).desired_width(f32::INFINITY).code_editor());
                });
                ui.horizontal(|ui| {
                    if ui.button("저장").clicked() {
                        app.tools.rules_note = match write_global_rules(&home(), &app.tools.rules_text) {
                            Ok(w) => format!("저장함: {}", w.join(", ")),
                            Err(e) => format!("저장 실패: {}", e),
                        };
                    }
                    if ui.button("다시 읽기").clicked() {
                        let (t, s) = read_global_rules(&home());
                        app.tools.rules_text = t;
                        app.tools.rules_source = s;
                        app.tools.rules_note = "다시 읽었습니다.".into();
                    }
                });
                if !app.tools.rules_note.is_empty() {
                    ui.label(RichText::new(&app.tools.rules_note).size(11.0).color(palette.warning));
                }
            });
        app.tools.show_rules = open;
    }

    if app.tools.show_skills {
        let mut open = true;
        egui::Window::new("스킬 (~/.claude/skills)")
            .open(&mut open)
            .default_size([620.0, 440.0])
            .show(ctx, |ui| {
                ui.horizontal_top(|ui| {
                    ui.vertical(|ui| {
                        ui.set_width(170.0);
                        if ui.button("+ 새 스킬").clicked() {
                            app.tools.skill_sel = None;
                            app.tools.skill_name.clear();
                            app.tools.skill_desc.clear();
                            app.tools.skill_body.clear();
                            app.tools.skill_trash_armed = false;
                        }
                        egui::ScrollArea::vertical().id_salt("skill_list").max_height(340.0).show(ui, |ui| {
                            for s in app.tools.skills.clone() {
                                let sel = app.tools.skill_sel.as_deref() == Some(s.name.as_str());
                                if ui.selectable_label(sel, &s.name).on_hover_text(&s.description).clicked() {
                                    app.tools.skill_sel = Some(s.name.clone());
                                    app.tools.skill_name = s.name.clone();
                                    app.tools.skill_desc = s.description.clone();
                                    app.tools.skill_body = s.content.clone();
                                    app.tools.skill_trash_armed = false;
                                }
                            }
                            if app.tools.skills.is_empty() {
                                ui.label(RichText::new("스킬이 없습니다.").size(11.0).color(palette.text_muted));
                            }
                        });
                    });
                    ui.separator();
                    ui.vertical(|ui| {
                        let editing = app.tools.skill_sel.is_some();
                        ui.add_enabled(!editing, egui::TextEdit::singleline(&mut app.tools.skill_name).hint_text("이름 (영문·숫자·한글·-·_)"));
                        if !editing {
                            ui.add(egui::TextEdit::singleline(&mut app.tools.skill_desc).hint_text("설명 (언제 쓰는지)"));
                        }
                        egui::ScrollArea::vertical().id_salt("skill_body").max_height(270.0).show(ui, |ui| {
                            ui.add(egui::TextEdit::multiline(&mut app.tools.skill_body).desired_rows(12).desired_width(f32::INFINITY).code_editor());
                        });
                        ui.horizontal(|ui| {
                            if ui.button("저장").clicked() {
                                app.tools.skill_note = match save_skill(&home(), &app.tools.skill_name, &app.tools.skill_desc, &app.tools.skill_body) {
                                    Ok(n) => {
                                        app.tools.skills = list_skills(&home());
                                        app.tools.skill_sel = Some(n.clone());
                                        app.tools.skill_name = n.clone();
                                        if let Some(s) = app.tools.skills.iter().find(|s| s.name == n) {
                                            app.tools.skill_body = s.content.clone();
                                        }
                                        format!("저장함: {}", n)
                                    }
                                    Err(e) => e,
                                };
                            }
                            if editing {
                                let label = if app.tools.skill_trash_armed { "정말 휴지통으로? (한 번 더)" } else { "휴지통으로" };
                                if ui.button(RichText::new(label).color(palette.danger)).clicked() {
                                    if app.tools.skill_trash_armed {
                                        app.tools.skill_note = match trash_skill(&home(), &app.tools.skill_name) {
                                            Ok(p) => format!("~/.trash 로 옮김 {}", p),
                                            Err(e) => e,
                                        };
                                        app.tools.skills = list_skills(&home());
                                        app.tools.skill_sel = None;
                                        app.tools.skill_trash_armed = false;
                                    } else {
                                        app.tools.skill_trash_armed = true;
                                    }
                                }
                            }
                        });
                        if !app.tools.skill_note.is_empty() {
                            ui.label(RichText::new(&app.tools.skill_note).size(11.0).color(palette.warning));
                        }
                    });
                });
            });
        app.tools.show_skills = open;
    }
}

thread_local! {
    static REF_CACHE: std::cell::RefCell<HashMap<(String, usize), Vec<FileRef>>> = std::cell::RefCell::new(HashMap::new());
}

fn refs_for(msg: &ChatMessage) -> Vec<FileRef> {
    let key = (msg.id.clone(), msg.content.len());
    REF_CACHE.with(|c| {
        let mut c = c.borrow_mut();
        if c.len() > 2000 {
            c.clear();
        }
        c.entry(key)
            .or_insert_with(|| {
                extract_file_refs(&msg.content, &home().to_string_lossy())
                    .into_iter()
                    .filter(|r| r.path.as_ref().map(|p| std::path::Path::new(p).is_file()).unwrap_or(true))
                    .collect()
            })
            .clone()
    })
}

fn is_image(name: &str) -> bool {
    let n = name.to_ascii_lowercase();
    [".png", ".jpg", ".jpeg"].iter().any(|e| n.ends_with(e))
}

/// 로컬 이미지 텍스처 (실패도 기억해 매 프레임 다시 읽지 않음)
fn image_texture(ctx: &egui::Context, path: &str) -> Option<egui::TextureHandle> {
    let id = egui::Id::new(("file_ref_img", path));
    if let Some(t) = ctx.data(|d| d.get_temp::<Option<egui::TextureHandle>>(id)) {
        return t;
    }
    let tex = image::open(path).ok().map(|img| {
        let img = img.thumbnail(2048, 2048).to_rgba8();
        let color = egui::ColorImage::from_rgba_unmultiplied([img.width() as usize, img.height() as usize], img.as_raw());
        ctx.load_texture(format!("file_ref:{}", path), color, egui::TextureOptions::LINEAR)
    });
    ctx.data_mut(|d| d.insert_temp(id, tex.clone()));
    tex
}

const ZOOM_ID: &str = "file_ref_zoom";

/// 누르면 크게 보는 이미지 창
pub fn render_image_zoom(ctx: &egui::Context) {
    let id = egui::Id::new(ZOOM_ID);
    let Some(path) = ctx.data(|d| d.get_temp::<String>(id)) else { return };
    let mut open = true;
    let screen = ctx.screen_rect().size();
    egui::Window::new(path.rsplit('/').next().unwrap_or("이미지").to_string())
        .id(egui::Id::new("file_ref_zoom_win"))
        .open(&mut open)
        .collapsible(false)
        .pivot(egui::Align2::CENTER_CENTER)
        .default_pos(ctx.screen_rect().center())
        .show(ctx, |ui| match image_texture(ui.ctx(), &path) {
            Some(t) => {
                ui.add(egui::Image::new(&t).max_size(egui::vec2(screen.x * 0.85, screen.y * 0.8)).maintain_aspect_ratio(true));
            }
            None => {
                ui.label("이미지를 열 수 없습니다.");
            }
        });
    if !open {
        ctx.data_mut(|d| d.remove::<String>(id));
    }
}

/// 답변 아래 파일 카드 (로컬 파일: 열기·폴더, 링크: 열기·내려받기)
pub fn file_ref_cards(ui: &mut Ui, msg: &ChatMessage, downloads: &HashMap<String, String>, palette: &Palette, actions: &mut Vec<AppAction>) {
    if msg.role != MessageRole::Assistant {
        return;
    }
    let refs = refs_for(msg);
    for r in refs {
        // 이미지 미리보기: 로컬 파일, 또는 이번에 내려받은 링크 파일 (안드로이드는 링크도 바로 받아 보여 줌)
        let local = r.path.clone().or_else(|| {
            r.url.as_ref().and_then(|u| downloads.get(u)).and_then(|s| s.strip_prefix("저장됨 · ").map(String::from))
        });
        if let Some(p) = local.filter(|p| is_image(&r.name) || is_image(p)) {
            if let Some(t) = image_texture(ui.ctx(), &p) {
                let resp = ui
                    .add(egui::Image::new(&t).max_size(egui::vec2(280.0, 240.0)).rounding(8.0).sense(egui::Sense::click()))
                    .on_hover_text("눌러서 크게 보기");
                if resp.clicked() {
                    ui.ctx().data_mut(|d| d.insert_temp(egui::Id::new(ZOOM_ID), p.clone()));
                }
                ui.add_space(4.0);
            }
        }
        egui::Frame::none()
            .fill(palette.surface.linear_multiply(0.7))
            .stroke(Stroke::new(1.0, palette.outline.linear_multiply(0.35)))
            .rounding(Rounding::same(10.0))
            .inner_margin(egui::Margin::symmetric(10.0, 6.0))
            .show(ui, |ui| {
                ui.set_max_width(ui.available_width().min(520.0));
                ui.horizontal(|ui| {
                    ui.label(RichText::new("📄").size(16.0));
                    ui.vertical(|ui| {
                        ui.label(RichText::new(&r.name).size(12.0).strong());
                        let sub = match (&r.path, &r.url) {
                            (Some(p), _) => format!("로컬 파일 · {}", p),
                            (_, Some(u)) => downloads.get(u).cloned().unwrap_or_else(|| "링크".into()),
                            _ => String::new(),
                        };
                        ui.label(RichText::new(sub).size(10.0).color(palette.text_muted));
                    });
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| match (&r.path, &r.url) {
                        (Some(p), _) => {
                            if ui.small_button("폴더").clicked() {
                                if let Some(d) = std::path::Path::new(p).parent() {
                                    open_external(&d.to_string_lossy());
                                }
                            }
                            if ui.small_button("열기").clicked() {
                                open_external(p);
                            }
                        }
                        (_, Some(u)) => {
                            let busy = downloads.get(u).map(|s| s.starts_with("내려받는")).unwrap_or(false);
                            if ui.add_enabled(!busy, egui::Button::new("내려받기").small()).clicked() {
                                actions.push(AppAction::DownloadFile { url: u.clone(), name: r.name.clone() });
                            }
                            if ui.small_button("열기").clicked() {
                                open_external(u);
                            }
                        }
                        _ => {}
                    });
                });
            });
        ui.add_space(4.0);
    }
}
