use std::io;
use std::path::PathBuf;
use std::process;

use clap::{Parser, Subcommand};

use mbta_wiki_rs::config;
use mbta_wiki_rs::doc_parser;
use mbta_wiki_rs::ingest::{self, CommitIngestRequest};
use mbta_wiki_rs::mcp::{self, WikiContext};
use mbta_wiki_rs::ontology::Relation;
use mbta_wiki_rs::router;
use mbta_wiki_rs::web;

fn default_wiki_dir() -> PathBuf {
    ingest::default_user_home().join(".local/share/mbta/wiki")
}

fn default_db_path() -> PathBuf {
    ingest::default_user_home().join(".local/share/mbta/wiki-index.db")
}

#[derive(Parser, Debug)]
#[command(
    name = "mbta-wiki",
    version,
    about = "MbtA Wiki + Ontology + Scoped RAG (stdio MCP server & CLI)"
)]
struct Cli {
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
    Page {
        /// Page name
        name: String,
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
    let explicit_wiki_dir = cli.wiki_dir.is_some();
    let wiki_dir = cli.wiki_dir.unwrap_or_else(|| {
        if shared.wiki_dir.trim().is_empty() {
            default_wiki_dir()
        } else {
            PathBuf::from(&shared.wiki_dir)
        }
    });
    let db_path = cli.db.unwrap_or_else(|| {
        if shared.db_path.trim().is_empty() {
            default_db_path()
        } else {
            PathBuf::from(&shared.db_path)
        }
    });
    let raw_dir = cli.raw_dir.or_else(|| {
        if explicit_wiki_dir || shared.raw_dir.trim().is_empty() {
            None
        } else {
            Some(PathBuf::from(&shared.raw_dir))
        }
    });
    let ctx = WikiContext::new(wiki_dir, db_path, raw_dir);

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
            web::serve_web_gui(&host, port)?;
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
                    .unwrap_or_else(|| ctx.store.wiki_dir.parent().unwrap_or(&ctx.store.wiki_dir).join("raw"));
                let req = CommitIngestRequest {
                    document: preview.document,
                    facts: preview.facts,
                    save_raw: true,
                    rebuild_index: true,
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
