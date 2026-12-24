use std::io;
use std::path::PathBuf;
use std::process;

use clap::{Parser, Subcommand};

use mbta_wiki_rs::config::{self, SharedConfig};
use mbta_wiki_rs::doc_parser;
use mbta_wiki_rs::ingest::{self, CommitIngestRequest};
use mbta_wiki_rs::lint;
use mbta_wiki_rs::mcp::{self, WikiContext};
use mbta_wiki_rs::ontology::Relation;
use mbta_wiki_rs::router;
use mbta_wiki_rs::web;

#[derive(Parser, Debug)]
#[command(
    name = "mbta-wiki",
    version,
    about = "MbtA Wiki + Ontology + Scoped RAG (stdio MCP server & CLI)"
)]
struct Cli {
    /// Path to Vault root directory (containing wiki/, raw/, wiki-index.db)
    #[arg(long, env = "MBTA_VAULT_DIR", global = true)]
    vault_dir: Option<PathBuf>,

    /// Path to markdown wiki/ directory
    #[arg(long, env = "MBTA_WIKI_DIR", global = true)]
    wiki_dir: Option<PathBuf>,

    /// Path to derived SQLite index DB
    #[arg(long, env = "MBTA_WIKI_DB", global = true)]
    db: Option<PathBuf>,

    /// Optional path to read-only raw/ directory (defaults to sibling raw/ of wiki-dir)
    #[arg(long, env = "MBTA_RAW_DIR", global = true)]
    raw_dir: Option<PathBuf>,

    #[command(subcommand)]
    command: Option<Commands>,
}

#[derive(Subcommand, Debug)]
enum Commands {
    /// Run stdio JSON-RPC 2.0 MCP server (default when no subcommand is given)
    Mcp,

    /// Search wiki / ontology / raw via 3-way router
    Search {
        /// Query string
        query: String,
        /// Routing mode: auto | wiki | ontology | rag
        #[arg(long, default_value = "auto")]
        mode: String,
        /// Maximum number of hits
        #[arg(long, default_value_t = 15)]
        limit: usize,
    },

    /// Record a fact line into a wiki page
    Record {
        /// Page name (e.g. projects/MbtA, concepts/rules)
        #[arg(long)]
        page: String,
        /// Single-line fact text
        #[arg(long)]
        fact: String,
        /// Source reference (file, commit, chat, URL)
        #[arg(long)]
        source: String,
        /// Optional previous fact ID to supersede (e.g. f2)
        #[arg(long, default_value = "")]
        replaces: String,
        /// Optional ontology relation predicate
        #[arg(long)]
        predicate: Option<String>,
        /// Optional ontology relation target page
        #[arg(long)]
        target: Option<String>,
    },

    /// Read a wiki page (with explicit relations and backlinks)
    #[command(visible_alias = "read")]
    Page {
        /// Page name
        name: String,
    },

    /// Write or append markdown content to a wiki page
    Write {
        /// Page name (e.g. projects/MbtA, concepts/rules)
        #[arg(long)]
        page: String,
        /// Markdown content to write
        #[arg(long)]
        content: String,
        /// Append to existing page instead of overwriting
        #[arg(long, default_value_t = false)]
        append: bool,
        /// Optional one-line summary for index.md/log.md
        #[arg(long, default_value = "")]
        summary: String,
    },

    /// Lint wiki pages for broken links, missing ontology edges, orphans, and format issues
    Lint {
        /// Output machine-readable JSON report
        #[arg(long, default_value_t = false)]
        json: bool,
    },

    /// List all wiki pages with inferred ontology Class
    List,

    /// Show ontology edges (all or filtered by page)
    Edges {
        /// Optional page name filter
        page: Option<String>,
    },

    /// Search read-only raw/ sources with Scoped RAG
    Raw {
        /// Query string
        query: String,
        /// Maximum number of hits
        #[arg(long, default_value_t = 8)]
        limit: usize,
        /// Optional wiki pages to scope raw search
        #[arg(long = "page")]
        pages: Vec<String>,
    },

    /// Rebuild derived SQLite FTS5 index from wiki/ and raw/
    Rebuild,

    /// Run embedded Web GUI server (no WebKitGTK/Tauri required — ideal for Linux servers & glibc 2.28+)
    Serve {
        /// Bind host address
        #[arg(long, default_value = "127.0.0.1")]
        host: String,
        /// Bind port
        #[arg(long, default_value_t = 8766)]
        port: u16,
    },

    /// Parse a document (PDF/PPTX/DOCX/MD/TXT), extract wiki/ontology via Claude Code CLI, and optionally apply
    Ingest {
        /// Path to source document
        file: PathBuf,
        /// Optional Claude model name (e.g. sonnet, opus, haiku)
        #[arg(long)]
        model: Option<String>,
        /// Apply extracted facts and raw import immediately (default: dry-run preview JSON)
        #[arg(long, default_value_t = false)]
        apply: bool,
        /// Skip calling Claude Code CLI and use local draft preview only
        #[arg(long, default_value_t = false)]
        no_claude: bool,
    },
}

fn run() -> Result<(), String> {
    let cli = Cli::parse();
    let shared = config::load();
    let paths_given = cli.wiki_dir.is_some()
        || cli.db.is_some()
        || cli.raw_dir.is_some()
        || cli.vault_dir.is_some();
    let resolved = config::resolve_paths(
        cli.wiki_dir,
        cli.db,
        cli.raw_dir,
        cli.vault_dir,
        &shared,
        &config::xdg_data_home(),
    );
    let ctx = WikiContext::new(resolved.wiki_dir, resolved.db_path, resolved.raw_dir);

    match cli.command.unwrap_or(Commands::Mcp) {
        Commands::Mcp => {
            let stdin = io::stdin();
            let stdout = io::stdout();
            mcp::serve_stdio(&ctx, stdin.lock(), stdout.lock()).map_err(|e| e.to_string())?;
        }
        Commands::Search { query, mode, limit } => {
            let res = router::routed_search(
                &ctx.store,
                &ctx.index,
                ctx.raw_dir.as_deref(),
                &query,
                limit,
                &mode,
            );
            println!("{}", res.text);
        }
        Commands::Record {
            page,
            fact,
            source,
            replaces,
            predicate,
            target,
        } => {
            let rel = match (predicate, target) {
                (Some(p), Some(t)) => Some(Relation {
                    predicate: p,
                    target: t,
                }),
                (None, None) => None,
                _ => {
                    return Err(
                        "--predicate 와 --target 은 함께 지정해야 합니다".to_string()
                    );
                }
            };
            let msg = ctx
                .store
                .record(&page, &fact, &source, &replaces, rel.as_ref())
                .map_err(|e| e.to_string())?;
            let _ = ctx.index.sync_all(&ctx.store);
            println!("{}", msg);
        }
        Commands::Page { name } => {
            println!("{}", ctx.store.read(&name));
        }
        Commands::Write {
            page,
            content,
            append,
            summary,
        } => {
            let msg = ctx
                .store
                .write_page(&page, &content, append, &summary)
                .map_err(|e| e.to_string())?;
            let _ = ctx.index.sync_all(&ctx.store);
            println!("{}", msg);
        }
        Commands::Lint { json } => {
            let report = lint::lint_wiki(&ctx.store, &ctx.index).map_err(|e| e.to_string())?;
            if json {
                println!(
                    "{}",
                    serde_json::to_string_pretty(&report).map_err(|e| e.to_string())?
                );
            } else {
                println!("{}", report.format_text());
            }
        }
        Commands::List => {
            println!("{}", mcp::format_list(&ctx));
        }
        Commands::Edges { page } => {
            let out = mcp::format_edges(&ctx, page.as_deref().unwrap_or(""))
                .map_err(|e| e.to_string())?;
            println!("{}", out);
        }
        Commands::Raw {
            query,
            limit,
            pages,
        } => {
            let out = mcp::format_raw_search(&ctx, &query, &pages, limit)
                .map_err(|e| e.to_string())?;
            println!("{}", out);
        }
        Commands::Rebuild => {
            let out = mcp::rebuild_all(&ctx).map_err(|e| e.to_string())?;
            println!("{}", out);
        }
        Commands::Serve { host, port } => {
            // 인자·환경변수로 정한 경로는 설정 파일보다 먼저임
            let fixed = paths_given.then(|| SharedConfig {
                wiki_dir: ctx.store.wiki_dir.to_string_lossy().into_owned(),
                raw_dir: ctx
                    .raw_dir
                    .clone()
                    .unwrap_or_else(|| config::sibling_raw_dir(&ctx.store.wiki_dir))
                    .to_string_lossy()
                    .into_owned(),
                db_path: ctx.index.db_path.to_string_lossy().into_owned(),
                claude_model: shared.claude_model.clone(),
            });
            web::serve_web_gui(&host, port, fixed)?;
        }
        Commands::Ingest {
            file,
            model,
            apply,
            no_claude,
        } => {
            let doc = doc_parser::parse_file(&file).map_err(|e| e.to_string())?;
            let existing: Vec<String> = ctx
                .store
                .entries()
                .into_iter()
                .map(|(name, _)| name)
                .collect();
            let preview = if no_claude {
                ingest::fallback_preview(&doc, model.as_deref(), "CLI --no-claude 옵션으로 로컬 초안 생성".into())
            } else {
                ingest::extract_with_claude(&doc, &existing, model.as_deref())
            };
            if apply {
                let raw_dir = ctx
                    .raw_dir
                    .clone()
                    .unwrap_or_else(|| config::sibling_raw_dir(&ctx.store.wiki_dir));
                let req = CommitIngestRequest {
                    document: preview.document,
                    facts: preview.facts,
                    save_raw: true,
                    rebuild_index: true,
                    allow_reimport: false,
                    used_claude: preview.used_claude,
                };
                let res = ingest::commit_ingest(&req, &ctx.store.wiki_dir, &raw_dir, &ctx.index.db_path)
                    .map_err(|e| e.to_string())?;
                println!(
                    "{}",
                    serde_json::to_string_pretty(&res).map_err(|e| e.to_string())?
                );
            } else {
                println!(
                    "{}",
                    serde_json::to_string_pretty(&preview).map_err(|e| e.to_string())?
                );
            }
        }
    }
    Ok(())
}

fn main() {
    if let Err(e) = run() {
        eprintln!("error: {}", e);
        process::exit(1);
    }
}
