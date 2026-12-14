use std::io;
use std::path::PathBuf;
use std::process;

use clap::{Parser, Subcommand};

use mbta_wiki_rs::mcp::{self, WikiContext};
use mbta_wiki_rs::ontology::Relation;
use mbta_wiki_rs::router;

fn default_wiki_dir() -> PathBuf {
    let home = std::env::var_os("HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("."));
    home.join(".local/share/mbta/wiki")
}

fn default_db_path() -> PathBuf {
    let home = std::env::var_os("HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("."));
    home.join(".local/share/mbta/wiki-index.db")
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
}

fn run() -> Result<(), String> {
    let cli = Cli::parse();
    let wiki_dir = cli.wiki_dir.unwrap_or_else(default_wiki_dir);
    let db_path = cli.db.unwrap_or_else(default_db_path);
    let ctx = WikiContext::new(wiki_dir, db_path, cli.raw_dir);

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
    }
    Ok(())
}

fn main() {
    if let Err(e) = run() {
        eprintln!("error: {}", e);
        process::exit(1);
    }
}
