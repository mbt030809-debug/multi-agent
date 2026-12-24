//! 순수 Rust X11 네이티브 GUI (`mbta-wiki-egui`, egui/eframe).
//! WebKitGTK·Chrome 없이 X11 창을 직접 그리며, `mbta-wiki` CLI/MCP와
//! `~/.config/mbta-wiki/config.json` 공유 설정을 100% 연동한다.

use std::collections::VecDeque;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::mpsc::{self, Receiver, Sender};

use eframe::egui;
use mbta_wiki_rs::config::{self, SharedConfig};
use mbta_wiki_rs::doc_parser;
use mbta_wiki_rs::index::{RawHit, WikiEdge, WikiIndex};
use mbta_wiki_rs::ingest::{
    self, ClaudeStatus, CommitIngestRequest, CommitIngestResult, IngestPreview, ProposedFact,
};
use mbta_wiki_rs::ontology;
use mbta_wiki_rs::router;
use mbta_wiki_rs::store::{self, SearchHit, WikiStore};
use mbta_wiki_rs::web::{self, WikiGraph};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Tab {
    Ingest,
    Search,
    Wiki,
    Graph,
    Settings,
}

#[derive(Debug, Clone)]
struct WikiPageSummary {
    name: String,
    class: String,
    active_facts: usize,
    ended_facts: usize,
}

#[derive(Debug, Clone)]
struct FactView {
    id: String,
    text: String,
    source: String,
    start: String,
    end: String,
    relation: Option<String>,
}

#[derive(Debug, Clone)]
struct WikiPageDetail {
    name: String,
    class: String,
    facts: Vec<FactView>,
    backlinks: Vec<String>,
    edges: Vec<WikiEdge>,
}

#[derive(Debug, Clone)]
struct SearchView {
    route: String,
    hits: Vec<SearchHit>,
    edges: Vec<WikiEdge>,
    raw_hits: Vec<RawHit>,
}

#[derive(Debug, Clone)]
struct McpStatus {
    binary_path: Option<String>,
    config_path: String,
    claude_available: bool,
    registered: bool,
    command: String,
    message: String,
}

enum BgEvent {
    ClaudeChecked(ClaudeStatus),
    McpChecked(McpStatus),
    McpRegistered { ok: bool, message: String, status: McpStatus },
    IngestProgress(String),
    FileDone {
        name: String,
        ok: bool,
        message: String,
        preview: Option<IngestPreview>,
        auto_save: bool,
        committed: bool,
    },
    BatchDone,
    IngestCommitted(Result<CommitIngestResult, String>),
    SearchDone(SearchView),
    WikiListLoaded(Vec<WikiPageSummary>),
    WikiPageLoaded(Result<WikiPageDetail, String>),
    GraphLoaded(WikiGraph),
    Rebuilt(Result<(usize, usize), String>),
}

fn make_store(cfg: &SharedConfig) -> WikiStore {
    let wiki_dir = PathBuf::from(&cfg.wiki_dir);
    let lock_file = WikiStore::default_lock_file(&wiki_dir);
    WikiStore::new(wiki_dir, lock_file)
}

fn find_mcp_binary_in_dirs(extra_dirs: &[PathBuf]) -> Option<PathBuf> {
    let bin_name = if cfg!(windows) {
        "mbta-wiki.exe"
    } else {
        "mbta-wiki"
    };
    for dir in extra_dirs {
        let p = dir.join(bin_name);
        if p.is_file() {
            return Some(p);
        }
    }
    None
}

fn find_mcp_binary() -> Option<PathBuf> {
    let mut dirs: Vec<PathBuf> = Vec::new();
    if let Ok(exe) = std::env::current_exe() {
        if let Some(parent) = exe.parent() {
            dirs.push(parent.to_path_buf());
            dirs.push(parent.join("bin"));
        }
    }
    if let Ok(path_env) = std::env::var("PATH") {
        dirs.extend(std::env::split_paths(&path_env));
    }
    let home = ingest::default_user_home();
    dirs.push(home.join(".local/bin"));
    dirs.push(home.join(".cargo/bin"));
    #[cfg(unix)]
    {
        dirs.push(PathBuf::from("/usr/local/bin"));
        dirs.push(PathBuf::from("/usr/bin"));
    }
    find_mcp_binary_in_dirs(&dirs)
}

fn find_claude_binary() -> PathBuf {
    let names: &[&str] = if cfg!(windows) {
        &["claude.cmd", "claude.exe", "claude"]
    } else {
        &["claude"]
    };
    if let Ok(path_env) = std::env::var("PATH") {
        for dir in std::env::split_paths(&path_env) {
            for name in names {
                let p = dir.join(name);
                if p.is_file() {
                    return p;
                }
            }
        }
    }
    let home = ingest::default_user_home();
    for dir in [
        home.join(".local/bin"),
        home.join(".npm-global/bin"),
        PathBuf::from("/usr/local/bin"),
    ] {
        for name in names {
            let p = dir.join(name);
            if p.is_file() {
                return p;
            }
        }
    }
    PathBuf::from("claude")
}

fn run_claude_cmd(args: &[&str]) -> Result<std::process::Output, String> {
    ingest::quiet_command(find_claude_binary())
        .args(args)
        .output()
        .map_err(|e| e.to_string())
}

fn compute_mcp_status() -> McpStatus {
    let bin = find_mcp_binary();
    let bin_str = bin.as_ref().map(|p| p.to_string_lossy().into_owned());
    let cmd_bin = bin_str.as_deref().unwrap_or("mbta-wiki");
    let command = format!("claude mcp add -s user mbta-wiki -- \"{}\" mcp", cmd_bin);
    let config_path = config::config_path().to_string_lossy().into_owned();
    let claude_available = ingest::check_claude_cli().available
        || run_claude_cmd(&["--version"])
            .map(|o| o.status.success())
            .unwrap_or(false);

    let mut registered = false;
    let mut message = if bin_str.is_some() {
        "동봉된 mbta-wiki CLI/MCP 바이너리가 감지되었습니다.".to_string()
    } else {
        "mbta-wiki 바이너리를 찾지 못했습니다. 같은 폴더나 PATH에 mbta-wiki를 두세요.".to_string()
    };

    if claude_available {
        if let Ok(out) = run_claude_cmd(&["mcp", "list"]) {
            let text = format!(
                "{}\n{}",
                String::from_utf8_lossy(&out.stdout),
                String::from_utf8_lossy(&out.stderr)
            );
            if text.contains("mbta-wiki") {
                registered = true;
                message = "Claude Code에 mbta-wiki MCP가 등록되어 있으며 GUI 설정을 공유합니다."
                    .to_string();
            }
        }
    } else {
        message = "Claude Code CLI(`claude`) 미감지 — 설치 후 원클릭 등록 가능합니다.".to_string();
    }

    McpStatus {
        binary_path: bin_str,
        config_path,
        claude_available,
        registered,
        command,
        message,
    }
}

/// 리눅스(fontconfig) + Android/Termux 시스템 한글 폰트 자동 로드
fn load_korean_font(ctx: &egui::Context) {
    let mut candidates: Vec<String> = Vec::new();
    for pattern in [":lang=ko:style=Regular", ":lang=ko", "Noto Sans CJK KR", "NanumGothic"] {
        if let Ok(out) = Command::new("fc-match")
            .args(["-f", "%{file}", pattern])
            .output()
        {
            if out.status.success() {
                let p = String::from_utf8_lossy(&out.stdout).trim().to_string();
                if !p.is_empty() && !candidates.contains(&p) {
                    candidates.push(p);
                }
            }
        }
    }
    candidates.extend([
        "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/noto/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/google-noto-cjk/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc".to_string(),
        "/usr/share/fonts/adobe-source-han-sans/SourceHanSansKR-Regular.otf".to_string(),
        "/usr/share/fonts/truetype/nanum/NanumGothic.ttf".to_string(),
        "/usr/share/fonts/nanum/NanumGothic.ttf".to_string(),
        "/system/fonts/NotoSansCJK-Regular.ttc".to_string(),
        "/system/fonts/SamsungKorean-Regular.ttf".to_string(),
        "/system/fonts/DroidSansFallback.ttf".to_string(),
    ]);

    for path in candidates {
        if Path::new(&path).is_file() {
            if let Ok(bytes) = std::fs::read(&path) {
                let mut fonts = egui::FontDefinitions::default();
                fonts
                    .font_data
                    .insert("korean".to_owned(), egui::FontData::from_owned(bytes));
                if let Some(prop) = fonts.families.get_mut(&egui::FontFamily::Proportional) {
                    prop.insert(0, "korean".to_owned());
                }
                if let Some(mono) = fonts.families.get_mut(&egui::FontFamily::Monospace) {
                    mono.push("korean".to_owned());
                }
                ctx.set_fonts(fonts);
                return;
            }
        }
    }
}

/// 고른 파일 목록. 한 줄에 한 경로.
fn pick_files_via_external_dialog() -> Vec<String> {
    let dialogs: [(&str, &[&str]); 2] = [
        (
            "zenity",
            &[
                "--file-selection",
                "--multiple",
                "--separator=\n",
                "--title=문서 선택 (PDF/PPTX/DOCX/MD/TXT)",
                "--file-filter=문서 파일 | *.pdf *.pptx *.docx *.md *.markdown *.txt",
            ],
        ),
        (
            "kdialog",
            &[
                "--getopenfilename",
                ".",
                "*.pdf *.pptx *.docx *.md *.txt",
                "--multiple",
                "--separate-output",
            ],
        ),
    ];
    for (program, args) in dialogs {
        if let Ok(out) = Command::new(program).args(args).output() {
            if out.status.success() {
                let paths: Vec<String> = String::from_utf8_lossy(&out.stdout)
                    .lines()
                    .filter(|l| !l.trim().is_empty())
                    .map(str::to_string)
                    .collect();
                if !paths.is_empty() {
                    return paths;
                }
            }
        }
    }
    Vec::new()
}

/// 아직 반영하지 않은 미리보기를 대기 목록 맨 앞으로 옮김. 이미 저장한 것은 버림.
fn stash_unsaved<T>(shown: Option<T>, saved: bool, pending: &mut VecDeque<T>) {
    if let Some(item) = shown {
        if !saved {
            pending.push_front(item);
        }
    }
}

struct WikiEguiApp {
    tab: Tab,
    cfg: SharedConfig,
    tx: Sender<BgEvent>,
    rx: Receiver<BgEvent>,

    claude_status: Option<ClaudeStatus>,
    mcp_status: Option<McpStatus>,
    status_line: String,
    busy: bool,

    // Tab 1: Ingest
    file_path_input: String,
    use_claude: bool,
    auto_save_on_ingest: bool,
    ingest_model: String,
    save_raw: bool,
    rebuild_index: bool,
    preview: Option<IngestPreview>,
    preview_committed: bool,
    /// 자동 저장이 끝난 미리보기 ("이미 넣은 문서"라 새로 쓴 것이 없는 경우도 포함)
    preview_auto_saved: bool,
    pending_previews: VecDeque<IngestPreview>,
    pending_paths: Vec<String>,
    ingest_running: bool,
    file_results: Vec<(String, bool, String)>,

    // Tab 2: Search
    search_query: String,
    search_mode: String,
    search_result: Option<SearchView>,

    // Tab 3: Wiki Explorer
    pages: Vec<WikiPageSummary>,
    selected_page: Option<String>,
    page_detail: Option<WikiPageDetail>,

    // Tab 4: Full Relation Graph
    graph: Option<WikiGraph>,
    graph_show_wikilinks: bool,
    graph_selected_node: Option<String>,
}

impl WikiEguiApp {
    fn new(cc: &eframe::CreationContext<'_>) -> Self {
        load_korean_font(&cc.egui_ctx);
        let (tx, rx) = mpsc::channel();
        let cfg = config::load();
        let ingest_model = cfg.claude_model.clone();

        let app = Self {
            tab: Tab::Ingest,
            cfg,
            tx,
            rx,
            claude_status: None,
            mcp_status: None,
            status_line: "준비됨 — 문서를 창에 드래그 앤 드롭하거나 경로를 입력하세요.".to_string(),
            busy: false,
            file_path_input: String::new(),
            use_claude: true,
            auto_save_on_ingest: true,
            ingest_model,
            save_raw: true,
            rebuild_index: true,
            preview: None,
            preview_committed: false,
            preview_auto_saved: false,
            pending_previews: VecDeque::new(),
            pending_paths: Vec::new(),
            ingest_running: false,
            file_results: Vec::new(),
            search_query: String::new(),
            search_mode: "auto".to_string(),
            search_result: None,
            pages: Vec::new(),
            selected_page: None,
            page_detail: None,
            graph: None,
            graph_show_wikilinks: true,
            graph_selected_node: None,
        };
        app.spawn_check_claude();
        app.spawn_check_mcp();
        app.spawn_load_wiki_list();
        app.spawn_load_graph();
        app
    }

    fn spawn_check_claude(&self) {
        let tx = self.tx.clone();
        std::thread::spawn(move || {
            let _ = tx.send(BgEvent::ClaudeChecked(ingest::check_claude_cli()));
        });
    }

    fn spawn_check_mcp(&self) {
        let tx = self.tx.clone();
        std::thread::spawn(move || {
            let _ = tx.send(BgEvent::McpChecked(compute_mcp_status()));
        });
    }

    fn spawn_register_mcp(&mut self) {
        let _ = config::save(&self.cfg);
        self.busy = true;
        self.status_line = "Claude Code MCP 등록 중...".to_string();
        let tx = self.tx.clone();
        std::thread::spawn(move || {
            let Some(bin) = find_mcp_binary() else {
                let _ = tx.send(BgEvent::McpRegistered {
                    ok: false,
                    message: "mbta-wiki 바이너리를 찾지 못했습니다.".to_string(),
                    status: compute_mcp_status(),
                });
                return;
            };
            let bin_str = bin.to_string_lossy().into_owned();
            let _ = run_claude_cmd(&["mcp", "remove", "-s", "user", "mbta-wiki"]);
            let (ok, message) = match run_claude_cmd(&[
                "mcp", "add", "-s", "user", "mbta-wiki", "--", &bin_str, "mcp",
            ]) {
                Ok(out) if out.status.success() => (true, format!("MCP 등록 완료 ({})", bin_str)),
                Ok(out) => (
                    false,
                    format!(
                        "등록 실패: {} {}",
                        String::from_utf8_lossy(&out.stderr).trim(),
                        String::from_utf8_lossy(&out.stdout).trim()
                    ),
                ),
                Err(e) => (false, format!("claude 실행 실패: {}", e)),
            };
            let _ = tx.send(BgEvent::McpRegistered {
                ok,
                message,
                status: compute_mcp_status(),
            });
        });
    }

    /// 여러 파일을 차례로 처리함. 처리 중에 더 들어오면 뒤에 이어 붙임.
    fn start_ingest(&mut self, paths: Vec<String>) {
        let paths: Vec<String> = paths.into_iter().filter(|p| !p.trim().is_empty()).collect();
        if paths.is_empty() {
            return;
        }
        if self.ingest_running {
            self.pending_paths.extend(paths);
            return;
        }
        self.file_results.clear();
        // 아직 반영하지 않은 미리보기는 버리지 않음
        if self.auto_save_on_ingest {
            self.stash_preview();
        } else if self.preview_committed {
            self.preview = None;
        }
        self.run_batch(paths);
    }

    fn run_batch(&mut self, paths: Vec<String>) {
        self.ingest_running = true;
        self.busy = true;
        let cfg = self.cfg.clone();
        let use_claude = self.use_claude;
        let auto_save = self.auto_save_on_ingest;
        let save_raw = self.save_raw;
        let rebuild_index = self.rebuild_index;
        let model = if self.ingest_model.trim().is_empty() {
            if cfg.claude_model.trim().is_empty() {
                None
            } else {
                Some(cfg.claude_model.clone())
            }
        } else {
            Some(self.ingest_model.trim().to_string())
        };
        let tx = self.tx.clone();
        std::thread::spawn(move || {
            let extract = |doc: &doc_parser::ParsedDocument| {
                if use_claude {
                    let existing: Vec<String> =
                        make_store(&cfg).entries().into_iter().map(|(n, _)| n).collect();
                    ingest::extract_with_claude(doc, &existing, model.as_deref())
                } else {
                    ingest::fallback_preview(doc, model.as_deref(), "로컬 파싱 초안 모드".to_string())
                }
            };
            let total = paths.len();
            for (i, path) in paths.iter().enumerate() {
                let path = Path::new(path);
                let name = path
                    .file_name()
                    .map(|n| n.to_string_lossy().into_owned())
                    .unwrap_or_else(|| path.to_string_lossy().into_owned());
                let _ = tx.send(BgEvent::IngestProgress(format!(
                    "({}/{}) 처리 중: {}",
                    i + 1,
                    total,
                    name
                )));
                let done = if auto_save {
                    let out = ingest::ingest_file(
                        path,
                        Path::new(&cfg.wiki_dir),
                        Path::new(&cfg.raw_dir),
                        Path::new(&cfg.db_path),
                        save_raw,
                        rebuild_index,
                        &extract,
                    );
                    let committed = out.result.as_ref().is_some_and(|r| !r.already_imported);
                    BgEvent::FileDone {
                        name,
                        ok: out.ok,
                        message: out.message,
                        preview: out.preview,
                        auto_save,
                        committed,
                    }
                } else {
                    let (ok, message, preview) = match doc_parser::parse_file(path) {
                        Ok(doc) => {
                            let preview = extract(&doc);
                            let mut notes = vec!["추출 완료(아직 저장 안 함)".to_string()];
                            notes.extend(doc.warnings.iter().cloned());
                            notes.extend(preview.warning.clone());
                            (true, notes.join(" · "), Some(preview))
                        }
                        Err(e) => (false, e.to_string(), None),
                    };
                    BgEvent::FileDone {
                        name,
                        ok,
                        message,
                        preview,
                        auto_save,
                        committed: false,
                    }
                };
                let _ = tx.send(done);
            }
            let _ = tx.send(BgEvent::BatchDone);
        });
    }

    fn show_next_preview(&mut self) {
        self.preview = self.pending_previews.pop_front();
        self.preview_committed = false;
        self.preview_auto_saved = false;
    }

    /// 화면의 미리보기를 비움. 반영하지 않은 것은 대기 목록으로 옮김.
    fn stash_preview(&mut self) {
        let saved = self.preview_committed || self.preview_auto_saved;
        stash_unsaved(self.preview.take(), saved, &mut self.pending_previews);
        self.preview_committed = false;
        self.preview_auto_saved = false;
    }

    fn spawn_commit_preview(&mut self) {
        let Some(prev) = self.preview.clone() else {
            return;
        };
        self.busy = true;
        self.status_line = "위키 기록 · raw/ 저장 · SQLite FTS5 재색인 중...".to_string();
        let req = CommitIngestRequest {
            document: prev.document,
            facts: prev.facts,
            save_raw: self.save_raw,
            rebuild_index: self.rebuild_index,
            allow_reimport: self.preview_committed,
            used_claude: prev.used_claude,
        };
        let cfg = self.cfg.clone();
        let tx = self.tx.clone();
        std::thread::spawn(move || {
            let res = ingest::commit_ingest(
                &req,
                Path::new(&cfg.wiki_dir),
                Path::new(&cfg.raw_dir),
                Path::new(&cfg.db_path),
            )
            .map_err(|e| e.to_string());
            let _ = tx.send(BgEvent::IngestCommitted(res));
        });
    }

    fn spawn_search(&mut self) {
        let query = self.search_query.trim().to_string();
        if query.is_empty() {
            return;
        }
        self.busy = true;
        let mode = self.search_mode.clone();
        let cfg = self.cfg.clone();
        let tx = self.tx.clone();
        std::thread::spawn(move || {
            let store = make_store(&cfg);
            let idx = WikiIndex::new(&cfg.db_path);
            let raw_dir = PathBuf::from(&cfg.raw_dir);
            let raw_opt = if raw_dir.is_dir() {
                Some(raw_dir.as_path())
            } else {
                None
            };
            let r = router::routed_search(&store, &idx, raw_opt, &query, 20, &mode);
            let _ = tx.send(BgEvent::SearchDone(SearchView {
                route: r.route,
                hits: r.hits,
                edges: r.edges,
                raw_hits: r.raw_hits,
            }));
        });
    }

    fn spawn_load_wiki_list(&self) {
        let cfg = self.cfg.clone();
        let tx = self.tx.clone();
        std::thread::spawn(move || {
            let store = make_store(&cfg);
            let mut out = Vec::new();
            for (name, path) in store.entries() {
                let facts = store::parse_file_facts(&path).unwrap_or_default();
                let active_facts = facts.iter().filter(|f| f.end.is_empty()).count();
                let ended_facts = facts.len() - active_facts;
                out.push(WikiPageSummary {
                    class: ontology::infer_class(&name).unwrap_or("Component").to_string(),
                    name,
                    active_facts,
                    ended_facts,
                });
            }
            let _ = tx.send(BgEvent::WikiListLoaded(out));
        });
    }

    fn spawn_load_wiki_page(&mut self, name: String) {
        self.selected_page = Some(name.clone());
        let cfg = self.cfg.clone();
        let tx = self.tx.clone();
        std::thread::spawn(move || {
            let store = make_store(&cfg);
            let idx = WikiIndex::new(&cfg.db_path);
            let res = match store.resolve(&name) {
                None => Err(format!("페이지를 찾을 수 없습니다: {}", name)),
                Some((resolved_name, path)) => {
                    let facts = store::parse_file_facts(&path)
                        .unwrap_or_default()
                        .into_iter()
                        .map(|f| {
                            let relation = if !f.rel_pred.is_empty() && !f.rel_target.is_empty() {
                                Some(format!("{} -> {}", f.rel_pred, f.rel_target))
                            } else {
                                None
                            };
                            FactView {
                                id: f.fact_id,
                                text: f.text,
                                source: f.src,
                                start: f.start,
                                end: f.end,
                                relation,
                            }
                        })
                        .collect();
                    let backlinks = store.backlinks(&resolved_name);
                    let edges = idx.edges(&store, &resolved_name).unwrap_or_default();
                    Ok(WikiPageDetail {
                        class: ontology::infer_class(&resolved_name)
                            .unwrap_or("Component")
                            .to_string(),
                        name: resolved_name,
                        facts,
                        backlinks,
                        edges,
                    })
                }
            };
            let _ = tx.send(BgEvent::WikiPageLoaded(res));
        });
    }

    fn spawn_load_graph(&self) {
        let cfg = self.cfg.clone();
        let tx = self.tx.clone();
        std::thread::spawn(move || {
            let store = make_store(&cfg);
            let idx = WikiIndex::new(&cfg.db_path);
            let _ = tx.send(BgEvent::GraphLoaded(web::build_wiki_graph(&store, &idx)));
        });
    }

    fn spawn_rebuild(&mut self) {
        self.busy = true;
        self.status_line = "SQLite FTS5 인덱스 재색인 중...".to_string();
        let cfg = self.cfg.clone();
        let tx = self.tx.clone();
        std::thread::spawn(move || {
            let store = make_store(&cfg);
            let idx = WikiIndex::new(&cfg.db_path);
            let res = idx.rebuild(&store).map_err(|e| e.to_string()).and_then(|wc| {
                let raw_dir = PathBuf::from(&cfg.raw_dir);
                let rc = if raw_dir.is_dir() {
                    idx.rebuild_raw(&raw_dir).map_err(|e| e.to_string())?
                } else {
                    0
                };
                Ok((wc, rc))
            });
            let _ = tx.send(BgEvent::Rebuilt(res));
        });
    }

    fn poll_events(&mut self) {
        while let Ok(ev) = self.rx.try_recv() {
            match ev {
                BgEvent::ClaudeChecked(st) => self.claude_status = Some(st),
                BgEvent::McpChecked(st) => self.mcp_status = Some(st),
                BgEvent::McpRegistered { ok: _, message, status } => {
                    self.busy = false;
                    self.status_line = message;
                    self.mcp_status = Some(status);
                }
                BgEvent::IngestProgress(line) => self.status_line = line,
                BgEvent::FileDone { name, ok, message, preview, auto_save, committed } => {
                    self.file_results.push((name, ok, message));
                    if let Some(prev) = preview {
                        if auto_save {
                            self.stash_preview();
                            self.preview = Some(prev);
                            self.preview_committed = committed;
                            self.preview_auto_saved = ok;
                        } else {
                            self.pending_previews.push_back(prev);
                        }
                    }
                }
                BgEvent::BatchDone => {
                    self.ingest_running = false;
                    self.busy = false;
                    if self.preview.is_none() || self.preview_committed || self.preview_auto_saved {
                        if !self.pending_previews.is_empty() {
                            self.show_next_preview();
                        }
                    }
                    let failed = self.file_results.iter().filter(|r| !r.1).count();
                    self.status_line = format!(
                        "파일 {}개 중 성공 {}개 · 실패 {}개",
                        self.file_results.len(),
                        self.file_results.len() - failed,
                        failed
                    );
                    self.spawn_load_wiki_list();
                    self.spawn_load_graph();
                    if !self.pending_paths.is_empty() {
                        let next = std::mem::take(&mut self.pending_paths);
                        self.run_batch(next);
                    }
                }
                BgEvent::IngestCommitted(Ok(res)) => {
                    self.busy = false;
                    let mut notes = Vec::new();
                    if let Some(prev) = &self.preview {
                        notes.extend(prev.document.warnings.iter().cloned());
                        notes.extend(prev.warning.clone());
                    }
                    self.status_line = ingest::describe_result(&res, &notes);
                    let title = self
                        .preview
                        .as_ref()
                        .map(|p| p.document.title.clone())
                        .unwrap_or_default();
                    self.file_results
                        .push((title, res.errors.is_empty(), self.status_line.clone()));
                    if !res.already_imported {
                        self.preview_committed = true;
                    }
                    if res.errors.is_empty() && !self.pending_previews.is_empty() {
                        self.show_next_preview();
                    }
                    self.spawn_load_wiki_list();
                    self.spawn_load_graph();
                }
                BgEvent::IngestCommitted(Err(e)) => {
                    self.busy = false;
                    self.status_line = format!("반영 실패: {}", e);
                }
                BgEvent::SearchDone(sv) => {
                    self.busy = false;
                    self.status_line = format!(
                        "검색 완료 [경로: {}] — 위키 {} · 관계 {} · 원문 {}",
                        sv.route,
                        sv.hits.len(),
                        sv.edges.len(),
                        sv.raw_hits.len()
                    );
                    self.search_result = Some(sv);
                }
                BgEvent::WikiListLoaded(list) => self.pages = list,
                BgEvent::WikiPageLoaded(Ok(detail)) => self.page_detail = Some(detail),
                BgEvent::WikiPageLoaded(Err(e)) => self.status_line = e,
                BgEvent::GraphLoaded(g) => self.graph = Some(g),
                BgEvent::Rebuilt(Ok((w, r))) => {
                    self.busy = false;
                    self.status_line = format!("재색인 완료 (wiki 청크 {}, raw 청크 {})", w, r);
                    self.spawn_load_wiki_list();
                }
                BgEvent::Rebuilt(Err(e)) => {
                    self.busy = false;
                    self.status_line = format!("재색인 실패: {}", e);
                }
            }
        }
    }

    fn ui_ingest(&mut self, ui: &mut egui::Ui) {
        ui.heading("문서 넣기 & Claude Code 정리");
        ui.label("PDF · PPTX · DOCX · MD · TXT 파일을 창에 드래그 앤 드롭하거나 경로를 입력하세요.");
        ui.add_space(6.0);

        ui.horizontal(|ui| {
            ui.label("문서 경로:");
            ui.add(
                egui::TextEdit::singleline(&mut self.file_path_input)
                    .desired_width(420.0)
                    .hint_text("/path/to/document.pdf"),
            );
            if ui.button("파일 찾기").clicked() {
                let picked = pick_files_via_external_dialog();
                if let Some(first) = picked.first() {
                    self.file_path_input = first.clone();
                    if self.auto_save_on_ingest || picked.len() > 1 {
                        self.start_ingest(picked);
                    }
                } else {
                    self.status_line = "파일 선택기(zenity/kdialog)가 없어 경로 입력 또는 드래그 앤 드롭을 사용하세요.".to_string();
                }
            }
            if ui
                .add_enabled(
                    !self.busy,
                    egui::Button::new(if self.auto_save_on_ingest {
                        "자동 파싱 & 즉시 저장"
                    } else {
                        "파싱 & 미리보기"
                    }),
                )
                .clicked()
            {
                let p = self.file_path_input.trim().to_string();
                self.start_ingest(vec![p]);
            }
        });

        ui.horizontal(|ui| {
            ui.checkbox(&mut self.use_claude, "Claude Code CLI 추출 사용");
            ui.checkbox(&mut self.auto_save_on_ingest, "넣자마자 자동 파싱&저장");
            ui.label("모델:");
            ui.add(
                egui::TextEdit::singleline(&mut self.ingest_model)
                    .desired_width(120.0)
                    .hint_text("기본값 (sonnet 등)"),
            );
        });

        ui.separator();

        if !self.file_results.is_empty() {
            egui::ScrollArea::vertical()
                .id_salt("file_results")
                .max_height(140.0)
                .show(ui, |ui| {
                    for (name, ok, message) in &self.file_results {
                        let color = if *ok {
                            egui::Color32::from_rgb(74, 222, 128)
                        } else {
                            egui::Color32::from_rgb(248, 113, 113)
                        };
                        let mark = if *ok { "성공" } else { "실패" };
                        ui.colored_label(color, format!("[{}] {}: {}", mark, name, message));
                    }
                });
            ui.separator();
        }

        let mut next_clicked = false;
        let mut commit_clicked = false;
        let mut add_fact_clicked = false;
        if let Some(prev) = &mut self.preview {
            ui.horizontal(|ui| {
                ui.strong(&prev.document.title);
                ui.label(format!(
                    "({} · {}자 · {})",
                    prev.document.format.to_uppercase(),
                    prev.document.char_count,
                    if prev.used_claude { "Claude 추출" } else { "로컬 초안" }
                ));
            });
            if !prev.summary.is_empty() {
                ui.label(format!("요약: {}", prev.summary));
            }
            ui.add_space(4.0);

            egui::ScrollArea::vertical().max_height(360.0).show(ui, |ui| {
                let mut remove_idx = None;
                for (idx, fact) in prev.facts.iter_mut().enumerate() {
                    ui.group(|ui| {
                        ui.horizontal(|ui| {
                            ui.checkbox(&mut fact.selected, "");
                            ui.label("페이지:");
                            ui.add(egui::TextEdit::singleline(&mut fact.page).desired_width(160.0));
                            let mut rel_str = fact.relation.clone().unwrap_or_default();
                            ui.label("관계:");
                            if ui
                                .add(
                                    egui::TextEdit::singleline(&mut rel_str)
                                        .desired_width(210.0)
                                        .hint_text("depends_on -> [[page]]"),
                                )
                                .changed()
                            {
                                fact.relation = if rel_str.trim().is_empty() {
                                    None
                                } else {
                                    Some(rel_str)
                                };
                            }
                            if ui.button("삭제").clicked() {
                                remove_idx = Some(idx);
                            }
                        });
                        ui.add(
                            egui::TextEdit::singleline(&mut fact.fact)
                                .desired_width(f32::INFINITY),
                        );
                    });
                }
                if let Some(i) = remove_idx {
                    prev.facts.remove(i);
                }
            });

            ui.add_space(6.0);
            ui.horizontal(|ui| {
                if ui.button("+ 항목 추가").clicked() {
                    add_fact_clicked = true;
                }
                ui.checkbox(&mut self.save_raw, "raw/imports/ 원문 보관");
                ui.checkbox(&mut self.rebuild_index, "반영 후 FTS5 재색인");
                if ui.add_enabled(!self.busy && !self.ingest_running, egui::Button::new("선택 항목 위키에 반영")).clicked() {
                    commit_clicked = true;
                }
                let left = self.pending_previews.len();
                if left > 0 && ui.button(format!("다음 파일 ({}개 남음)", left)).clicked() {
                    next_clicked = true;
                }
            });
        }
        if add_fact_clicked {
            if let Some(prev) = &mut self.preview {
                prev.facts.push(ProposedFact {
                    selected: true,
                    page: "notes/inbox".to_string(),
                    fact: String::new(),
                    source: prev.document.title.clone(),
                    relation: None,
                });
            }
        }
        if commit_clicked {
            self.spawn_commit_preview();
        }
        if next_clicked {
            self.show_next_preview();
        }
    }

    fn ui_search(&mut self, ui: &mut egui::Ui) {
        ui.heading("3분기 통합 검색 (Wiki · Ontology · Raw RAG)");
        ui.horizontal(|ui| {
            let enter = ui
                .add(
                    egui::TextEdit::singleline(&mut self.search_query)
                        .desired_width(360.0)
                        .hint_text("검색어 입력 (예: MbtA 의존 관계)"),
                )
                .lost_focus()
                && ui.input(|i| i.key_pressed(egui::Key::Enter));
            egui::ComboBox::from_id_salt("search_mode")
                .selected_text(&self.search_mode)
                .show_ui(ui, |ui| {
                    for m in ["auto", "wiki", "ontology", "rag"] {
                        ui.selectable_value(&mut self.search_mode, m.to_string(), m);
                    }
                });
            if ui.add_enabled(!self.busy, egui::Button::new("검색")).clicked() || enter {
                self.spawn_search();
            }
        });
        ui.separator();

        if let Some(res) = &self.search_result {
            ui.colored_label(
                egui::Color32::from_rgb(96, 165, 250),
                format!(
                    "라우팅 경로: {} | 위키 {}건 · 온톨로지 관계 {}건 · 원문 근거 {}건",
                    res.route,
                    res.hits.len(),
                    res.edges.len(),
                    res.raw_hits.len()
                ),
            );
            ui.add_space(6.0);
            egui::ScrollArea::vertical().show(ui, |ui| {
                if !res.edges.is_empty() {
                    ui.strong("온톨로지 관계");
                    for e in &res.edges {
                        ui.colored_label(
                            egui::Color32::from_rgb(56, 189, 248),
                            format!("  {} --[{}]--> {} ({})", e.src_page, e.predicate, e.dst_page, e.status),
                        );
                    }
                    ui.add_space(6.0);
                }
                if !res.hits.is_empty() {
                    ui.strong("위키 사실");
                    for h in &res.hits {
                        ui.group(|ui| {
                            ui.strong(&h.page);
                            ui.label(&h.line);
                        });
                    }
                    ui.add_space(6.0);
                }
                if !res.raw_hits.is_empty() {
                    ui.strong("원문 근거 (raw/ Scoped RAG)");
                    for r in &res.raw_hits {
                        ui.group(|ui| {
                            ui.strong(&r.rel_path);
                            ui.label(&r.snippet);
                        });
                    }
                }
            });
        }
    }

    fn ui_wiki(&mut self, ui: &mut egui::Ui) {
        ui.horizontal(|ui| {
            ui.heading("위키 & 관계 탐색");
            if ui.button("목록 새로고침").clicked() {
                self.spawn_load_wiki_list();
            }
        });
        ui.separator();

        let mut click_page: Option<String> = None;
        ui.columns(2, |cols| {
            egui::ScrollArea::vertical().id_salt("wiki_list").show(&mut cols[0], |ui| {
                for p in &self.pages {
                    let selected = self.selected_page.as_deref() == Some(p.name.as_str());
                    let label = format!("[{}] {} (활성 {} / 종료 {})", p.class, p.name, p.active_facts, p.ended_facts);
                    if ui.selectable_label(selected, label).clicked() {
                        click_page = Some(p.name.clone());
                    }
                }
            });
            egui::ScrollArea::vertical().id_salt("wiki_detail").show(&mut cols[1], |ui| {
                if let Some(d) = &self.page_detail {
                    ui.heading(format!("{} [{}]", d.name, d.class));
                    if !d.edges.is_empty() {
                        ui.add_space(4.0);
                        ui.strong("온톨로지 관계");
                        for e in &d.edges {
                            ui.colored_label(
                                egui::Color32::from_rgb(56, 189, 248),
                                format!("  {} --[{}]--> {}", e.src_page, e.predicate, e.dst_page),
                            );
                        }
                    }
                    if !d.backlinks.is_empty() {
                        ui.label(format!("역링크: {}", d.backlinks.join(", ")));
                    }
                    ui.separator();
                    for f in &d.facts {
                        ui.group(|ui| {
                            ui.horizontal(|ui| {
                                ui.strong(&f.id);
                                ui.label(format!("{}~{}", f.start, f.end));
                                ui.label(format!("출처: {}", f.source));
                            });
                            ui.label(&f.text);
                            if let Some(rel) = &f.relation {
                                ui.colored_label(egui::Color32::from_rgb(56, 189, 248), format!("관계: {}", rel));
                            }
                        });
                    }
                } else {
                    ui.label("왼쪽에서 페이지를 선택하세요.");
                }
            });
        });
        if let Some(p) = click_page {
            self.spawn_load_wiki_page(p);
        }
    }

    fn ui_graph(&mut self, ui: &mut egui::Ui) {
        ui.horizontal(|ui| {
            ui.heading("전체 관계도 (온톨로지 · 위키링크)");
            ui.checkbox(&mut self.graph_show_wikilinks, "일반 [[링크]] 포함");
            if ui.button("새로고침").clicked() {
                self.spawn_load_graph();
            }
        });
        ui.separator();

        let Some(g) = self.graph.clone() else {
            ui.label("관계도를 불러오는 중...");
            return;
        };

        let ont_cnt = g.edges.iter().filter(|e| e.kind == "ontology").count();
        ui.label(format!(
            "노드 {}개 · 온톨로지 관계 {}건 · 일반 위키링크 {}건 (노드를 클릭하면 연결 관계 표시)",
            g.nodes.len(),
            ont_cnt,
            g.edges.len() - ont_cnt
        ));

        let avail = ui.available_size();
        let canvas_h = (avail.y - 140.0).max(280.0);
        let (rect, resp) = ui.allocate_exact_size(egui::vec2(avail.x, canvas_h), egui::Sense::click());
        let painter = ui.painter_at(rect);
        painter.rect_filled(rect, 6.0, egui::Color32::from_rgb(15, 23, 42));

        let n = g.nodes.len().max(1);
        let center = rect.center();
        let rx = (rect.width() * 0.40).max(80.0);
        let ry = (rect.height() * 0.38).max(80.0);
        let mut pos_map = std::collections::HashMap::new();
        for (i, node) in g.nodes.iter().enumerate() {
            let angle = (std::f32::consts::TAU * (i as f32) / (n as f32)) - std::f32::consts::FRAC_PI_2;
            let p = egui::pos2(center.x + rx * angle.cos(), center.y + ry * angle.sin());
            pos_map.insert(node.id.as_str(), p);
        }

        // Draw edges
        for e in &g.edges {
            if !self.graph_show_wikilinks && e.kind != "ontology" {
                continue;
            }
            let (Some(&a), Some(&b)) = (pos_map.get(e.src.as_str()), pos_map.get(e.dst.as_str())) else {
                continue;
            };
            let is_ont = e.kind == "ontology";
            let col = if is_ont {
                egui::Color32::from_rgb(56, 189, 248)
            } else {
                egui::Color32::from_rgba_unmultiplied(148, 163, 184, 120)
            };
            painter.line_segment([a, b], egui::Stroke::new(if is_ont { 1.8 } else { 1.0 }, col));
            if is_ont {
                let mid = egui::pos2((a.x + b.x) * 0.5, (a.y + b.y) * 0.5 - 6.0);
                painter.text(
                    mid,
                    egui::Align2::CENTER_CENTER,
                    &e.predicate,
                    egui::FontId::proportional(10.5),
                    egui::Color32::from_rgb(125, 211, 252),
                );
            }
        }

        // Draw nodes & hit-test click
        let click_pos = if resp.clicked() { resp.interact_pointer_pos() } else { None };
        for node in &g.nodes {
            let Some(&p) = pos_map.get(node.id.as_str()) else { continue };
            let r = (10.0 + (node.active_facts as f32).sqrt() * 2.2).min(20.0);
            if let Some(cp) = click_pos {
                if cp.distance(p) <= r + 8.0 {
                    self.graph_selected_node = Some(node.id.clone());
                }
            }
            let is_sel = self.graph_selected_node.as_deref() == Some(node.id.as_str());
            let fill = if node.missing {
                egui::Color32::from_rgb(148, 163, 184)
            } else {
                match node.class.as_str() {
                    "Project" => egui::Color32::from_rgb(56, 189, 248),
                    "Rule" => egui::Color32::from_rgb(245, 158, 11),
                    "Decision" => egui::Color32::from_rgb(52, 211, 153),
                    "Bug" | "Incident" => egui::Color32::from_rgb(248, 113, 113),
                    _ => egui::Color32::from_rgb(167, 139, 250),
                }
            };
            painter.circle_filled(p, if is_sel { r + 3.0 } else { r }, fill);
            if is_sel {
                painter.circle_stroke(p, r + 3.0, egui::Stroke::new(2.5, egui::Color32::WHITE));
            }
            let short = node.id.rsplit('/').next().unwrap_or(&node.id);
            painter.text(
                egui::pos2(p.x, p.y + r + 11.0),
                egui::Align2::CENTER_CENTER,
                short,
                egui::FontId::proportional(11.5),
                egui::Color32::from_rgb(226, 232, 240),
            );
        }

        ui.separator();
        if let Some(sel) = &self.graph_selected_node {
            ui.strong(format!("선택 노드: {}", sel));
            egui::ScrollArea::vertical().max_height(100.0).show(ui, |ui| {
                for e in g.edges.iter().filter(|e| &e.src == sel || &e.dst == sel) {
                    let col = if e.kind == "ontology" {
                        egui::Color32::from_rgb(56, 189, 248)
                    } else {
                        egui::Color32::from_rgb(148, 163, 184)
                    };
                    ui.colored_label(col, format!("{} --[{}]--> {}", e.src, e.predicate, e.dst));
                }
            });
        }
    }

    fn ui_settings(&mut self, ui: &mut egui::Ui) {
        ui.heading("저장소 경로 & Claude Code MCP 자동 연계");
        ui.label("저장한 경로는 ~/.config/mbta-wiki/config.json에 기록되어 CLI 및 Claude Code MCP와 자동 공유됩니다.");
        ui.add_space(6.0);

        egui::Grid::new("cfg_grid").num_columns(2).spacing([8.0, 6.0]).show(ui, |ui| {
            ui.label("위키 폴더 (wiki/):");
            ui.add(egui::TextEdit::singleline(&mut self.cfg.wiki_dir).desired_width(480.0));
            ui.end_row();
            ui.label("원문 폴더 (raw/):");
            ui.add(egui::TextEdit::singleline(&mut self.cfg.raw_dir).desired_width(480.0));
            ui.end_row();
            ui.label("인덱스 DB (wiki-index.db):");
            ui.add(egui::TextEdit::singleline(&mut self.cfg.db_path).desired_width(480.0));
            ui.end_row();
            ui.label("기본 Claude 모델:");
            ui.add(egui::TextEdit::singleline(&mut self.cfg.claude_model).desired_width(200.0));
            ui.end_row();
        });

        ui.add_space(6.0);
        ui.horizontal(|ui| {
            if ui.button("설정 저장 (CLI/MCP 자동 공유)").clicked() {
                self.cfg = config::fill_empty_paths(self.cfg.clone());
                match config::save(&self.cfg) {
                    Ok(()) => {
                        self.status_line = "설정 저장 완료 (CLI/MCP와 공유됨).".to_string();
                        self.spawn_load_wiki_list();
                        self.spawn_check_mcp();
                    }
                    Err(e) => self.status_line = format!("설정 저장 실패: {}", e),
                }
            }
            if ui.add_enabled(!self.busy, egui::Button::new("SQLite FTS5 인덱스 재색인")).clicked() {
                self.spawn_rebuild();
            }
        });

        ui.separator();
        ui.heading("Claude Code MCP 연동");
        if let Some(st) = &self.mcp_status {
            ui.label(format!("공유 설정: {}", st.config_path));
            ui.label(format!(
                "감지된 CLI/MCP 바이너리: {}",
                st.binary_path.as_deref().unwrap_or("미감지")
            ));
            ui.colored_label(
                if st.registered {
                    egui::Color32::from_rgb(74, 222, 128)
                } else {
                    egui::Color32::from_rgb(250, 204, 21)
                },
                &st.message,
            );
            let mut cmd_copy = st.command.clone();
            ui.add(
                egui::TextEdit::singleline(&mut cmd_copy)
                    .desired_width(f32::INFINITY)
                    .interactive(false),
            );
        }
        ui.horizontal(|ui| {
            if ui.add_enabled(!self.busy, egui::Button::new("Claude Code에 원클릭 등록")).clicked() {
                self.spawn_register_mcp();
            }
            if ui.button("연결 상태 새로고침").clicked() {
                self.spawn_check_mcp();
                self.spawn_check_claude();
            }
        });
    }
}

impl eframe::App for WikiEguiApp {
    fn update(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        self.poll_events();

        // X11 네이티브 드래그 앤 드롭 수신
        let dropped: Vec<PathBuf> = ctx.input(|i| {
            i.raw
                .dropped_files
                .iter()
                .filter_map(|f| f.path.clone())
                .collect()
        });
        if let Some(first) = dropped.first() {
            self.file_path_input = first.to_string_lossy().into_owned();
            self.tab = Tab::Ingest;
            self.start_ingest(
                dropped
                    .iter()
                    .map(|p| p.to_string_lossy().into_owned())
                    .collect(),
            );
        }

        egui::TopBottomPanel::top("top_bar").show(ctx, |ui| {
            ui.horizontal(|ui| {
                ui.strong("MbtA Wiki (X11 Native)");
                ui.separator();
                ui.selectable_value(&mut self.tab, Tab::Ingest, "문서 넣기");
                ui.selectable_value(&mut self.tab, Tab::Search, "통합 검색");
                ui.selectable_value(&mut self.tab, Tab::Wiki, "위키 탐색");
                ui.selectable_value(&mut self.tab, Tab::Graph, "전체 관계도");
                ui.selectable_value(&mut self.tab, Tab::Settings, "설정 & MCP");
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    if let Some(st) = &self.claude_status {
                        let (txt, col) = if st.available {
                            ("Claude CLI 연결됨", egui::Color32::from_rgb(74, 222, 128))
                        } else {
                            ("Claude CLI 미설치", egui::Color32::from_rgb(250, 204, 21))
                        };
                        ui.colored_label(col, txt);
                    }
                });
            });
        });

        egui::TopBottomPanel::bottom("status_bar").show(ctx, |ui| {
            ui.horizontal(|ui| {
                if self.busy {
                    ui.spinner();
                }
                ui.label(&self.status_line);
            });
        });

        egui::CentralPanel::default().show(ctx, |ui| match self.tab {
            Tab::Ingest => self.ui_ingest(ui),
            Tab::Search => self.ui_search(ui),
            Tab::Wiki => self.ui_wiki(ui),
            Tab::Graph => self.ui_graph(ui),
            Tab::Settings => self.ui_settings(ui),
        });

        if self.busy {
            ctx.request_repaint();
        }
    }
}

fn main() -> eframe::Result<()> {
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("MbtA Wiki — X11 Native GUI (RAG · Ontology · Claude MCP)")
            .with_inner_size([1120.0, 740.0])
            .with_min_inner_size([760.0, 520.0]),
        ..Default::default()
    };
    eframe::run_native(
        "MbtA Wiki Native",
        options,
        Box::new(|cc| Ok(Box::new(WikiEguiApp::new(cc)))),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unsaved_preview_moves_to_front_of_pending() {
        let mut pending: VecDeque<&str> = VecDeque::from(["p2"]);
        stash_unsaved(Some("p1"), false, &mut pending);
        stash_unsaved(Some("저장됨"), true, &mut pending);
        stash_unsaved(None, false, &mut pending);
        assert_eq!(pending, ["p1", "p2"]);
    }

    #[test]
    fn find_mcp_binary_in_dirs_prefers_first_existing_dir() {
        let ts = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let base = std::env::temp_dir().join(format!("mbta_wiki_egui_test_{}", ts));
        let d1 = base.join("empty");
        let d2 = base.join("bin");
        std::fs::create_dir_all(&d1).unwrap();
        std::fs::create_dir_all(&d2).unwrap();
        let bin_name = if cfg!(windows) {
            "mbta-wiki.exe"
        } else {
            "mbta-wiki"
        };
        let target = d2.join(bin_name);
        std::fs::write(&target, b"").unwrap();

        let found = find_mcp_binary_in_dirs(&[d1.clone(), d2.clone()]);
        assert_eq!(found.as_deref(), Some(target.as_path()));

        let _ = std::fs::remove_dir_all(&base);
    }
}
