use std::env;
use std::fs;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::ingest;

/// GUI (`mbta-wiki-gui`) 와 CLI/MCP (`mbta-wiki`) 가 공통으로 읽고 쓰는 설정.
/// GUI에서 경로를 한 번 저장하면 CLI 및 Claude Code MCP 서버도 별도 인자 없이 같은 Vault/DB를 공유한다.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SharedConfig {
    pub wiki_dir: String,
    pub raw_dir: String,
    pub db_path: String,
    #[serde(default)]
    pub claude_model: String,
}

/// XDG Base Directory Specification (`XDG_CONFIG_HOME`, fallback `~/.config`).
pub fn xdg_config_home() -> PathBuf {
    env::var_os("XDG_CONFIG_HOME")
        .filter(|v| !v.is_empty())
        .map(PathBuf::from)
        .unwrap_or_else(|| ingest::default_user_home().join(".config"))
}

/// XDG Base Directory Specification (`XDG_DATA_HOME`, fallback `~/.local/share`).
pub fn xdg_data_home() -> PathBuf {
    env::var_os("XDG_DATA_HOME")
        .filter(|v| !v.is_empty())
        .map(PathBuf::from)
        .unwrap_or_else(|| ingest::default_user_home().join(".local/share"))
}

/// Default base data directory on Linux/Unix/Windows.
/// Prefers `$XDG_DATA_HOME/mbta-wiki` (`~/.local/share/mbta-wiki`).
/// Falls back to legacy `$XDG_DATA_HOME/mbta` only if legacy `wiki/` already exists and `mbta-wiki` does not.
pub fn default_data_dir() -> PathBuf {
    default_data_dir_in(&xdg_data_home())
}

fn default_data_dir_in(data_home: &Path) -> PathBuf {
    let standard = data_home.join("mbta-wiki");
    let legacy = data_home.join("mbta");
    if !standard.exists() && legacy.join("wiki").is_dir() {
        legacy
    } else {
        standard
    }
}

impl Default for SharedConfig {
    fn default() -> Self {
        let base = default_data_dir();
        Self {
            wiki_dir: base.join("wiki").to_string_lossy().into_owned(),
            raw_dir: base.join("raw").to_string_lossy().into_owned(),
            db_path: base.join("wiki-index.db").to_string_lossy().into_owned(),
            claude_model: String::new(),
        }
    }
}

/// Resolved runtime paths for CLI / MCP / Web GUI.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ResolvedPaths {
    pub wiki_dir: PathBuf,
    pub raw_dir: Option<PathBuf>,
    pub db_path: PathBuf,
}

fn vault_wiki_dir(vault: &Path) -> PathBuf {
    let sub = vault.join("wiki");
    if sub.is_dir() {
        return sub;
    }
    // If vault itself directly contains markdown files (and no wiki/ subdir), use vault directly.
    if vault.is_dir() {
        if let Ok(entries) = fs::read_dir(vault) {
            let has_md = entries.flatten().any(|e| {
                e.path()
                    .extension()
                    .and_then(|s| s.to_str())
                    .map(|s| s.eq_ignore_ascii_case("md"))
                    .unwrap_or(false)
            });
            if has_md {
                return vault.to_path_buf();
            }
        }
    }
    sub
}

/// Resolve runtime paths with strict precedence:
/// 1. Explicit CLI/env overrides (`--wiki-dir` / `MBTA_WIKI_DIR`, `--db` / `MBTA_WIKI_DB`, `--raw-dir` / `MBTA_RAW_DIR`)
/// 2. Vault root (`--vault-dir` / `MBTA_VAULT_DIR`)
/// 3. Saved `config.json` (`$XDG_CONFIG_HOME/mbta-wiki/config.json`)
/// 4. Linux XDG default (`$XDG_DATA_HOME/mbta-wiki/{wiki,raw,wiki-index.db}`)
pub fn resolve_paths(
    cli_wiki_dir: Option<PathBuf>,
    cli_db: Option<PathBuf>,
    cli_raw_dir: Option<PathBuf>,
    vault_dir: Option<PathBuf>,
    shared: &SharedConfig,
    data_home: &Path,
) -> ResolvedPaths {
    let default_base = default_data_dir_in(data_home);
    let explicit_wiki = cli_wiki_dir.is_some();

    let wiki_dir = cli_wiki_dir
        .or_else(|| vault_dir.as_deref().map(vault_wiki_dir))
        .unwrap_or_else(|| {
            if shared.wiki_dir.trim().is_empty() {
                default_base.join("wiki")
            } else {
                PathBuf::from(&shared.wiki_dir)
            }
        });

    let db_path = cli_db
        .or_else(|| vault_dir.as_deref().map(|v| v.join("wiki-index.db")))
        .unwrap_or_else(|| {
            if shared.db_path.trim().is_empty() {
                default_base.join("wiki-index.db")
            } else {
                PathBuf::from(&shared.db_path)
            }
        });

    let raw_dir = cli_raw_dir
        .or_else(|| {
            vault_dir.as_deref().and_then(|v| {
                let cand = v.join("raw");
                if cand.is_dir() {
                    Some(cand)
                } else {
                    None
                }
            })
        })
        .or_else(|| {
            if explicit_wiki || vault_dir.is_some() || shared.raw_dir.trim().is_empty() {
                None
            } else {
                Some(PathBuf::from(&shared.raw_dir))
            }
        });

    ResolvedPaths {
        wiki_dir,
        raw_dir,
        db_path,
    }
}

pub fn config_path() -> PathBuf {
    xdg_config_home().join("mbta-wiki").join("config.json")
}

fn legacy_gui_config_path() -> PathBuf {
    xdg_config_home()
        .join("mbta-wiki-gui")
        .join("config.json")
}

pub fn load_from(path: &Path) -> Option<SharedConfig> {
    fs::read_to_string(path)
        .ok()
        .and_then(|s| serde_json::from_str::<SharedConfig>(&s).ok())
}

pub fn save_to(path: &Path, cfg: &SharedConfig) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let body = serde_json::to_string_pretty(cfg).map_err(|e| e.to_string())?;
    fs::write(path, body).map_err(|e| e.to_string())
}

/// 빈 경로를 기본값으로 채움. raw 는 CLI(`resolve_paths`)와 같게 위키 폴더 옆의 `raw` 로 봄.
pub fn fill_empty_paths(cfg: SharedConfig) -> SharedConfig {
    fill_empty_paths_in(cfg, &default_data_dir())
}

fn fill_empty_paths_in(mut cfg: SharedConfig, base: &Path) -> SharedConfig {
    if cfg.wiki_dir.trim().is_empty() {
        cfg.wiki_dir = base.join("wiki").to_string_lossy().into_owned();
    }
    if cfg.raw_dir.trim().is_empty() {
        cfg.raw_dir = sibling_raw_dir(Path::new(&cfg.wiki_dir))
            .to_string_lossy()
            .into_owned();
    }
    if cfg.db_path.trim().is_empty() {
        cfg.db_path = base.join("wiki-index.db").to_string_lossy().into_owned();
    }
    cfg
}

/// 위키 폴더 옆의 `raw` 경로 (아직 없어도 됨).
pub fn sibling_raw_dir(wiki_dir: &Path) -> PathBuf {
    wiki_dir.parent().unwrap_or(wiki_dir).join("raw")
}

pub fn load() -> SharedConfig {
    load_from(&config_path())
        .or_else(|| load_from(&legacy_gui_config_path()))
        .map(fill_empty_paths)
        .unwrap_or_default()
}

pub fn save(cfg: &SharedConfig) -> Result<(), String> {
    save_to(&config_path(), cfg)
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn shared_config_roundtrip() {
        let dir = tempdir().unwrap();
        let path = dir.path().join("mbta-wiki/config.json");
        let cfg = SharedConfig {
            wiki_dir: "/tmp/vault/wiki".into(),
            raw_dir: "/tmp/vault/raw".into(),
            db_path: "/tmp/vault/wiki-index.db".into(),
            claude_model: "sonnet".into(),
        };
        save_to(&path, &cfg).unwrap();
        let loaded = load_from(&path).unwrap();
        assert_eq!(loaded, cfg);
    }

    #[test]
    fn empty_paths_become_defaults() {
        let base = Path::new("data").join("mbta-wiki");
        let empty = SharedConfig {
            wiki_dir: String::new(),
            raw_dir: "  ".into(),
            db_path: String::new(),
            claude_model: "sonnet".into(),
        };
        let filled = fill_empty_paths_in(empty.clone(), &base);
        assert_eq!(Path::new(&filled.wiki_dir), base.join("wiki"));
        assert_eq!(Path::new(&filled.raw_dir), base.join("raw"));
        assert_eq!(Path::new(&filled.db_path), base.join("wiki-index.db"));
        assert_eq!(filled.claude_model, "sonnet");

        // 위키 경로만 정했으면 원문은 그 위키 옆 (CLI 와 같음)
        let wiki = Path::new("vault").join("wiki");
        let custom = SharedConfig {
            wiki_dir: wiki.to_string_lossy().into_owned(),
            ..empty
        };
        let filled = fill_empty_paths_in(custom, &base);
        assert_eq!(Path::new(&filled.wiki_dir), wiki);
        assert_eq!(Path::new(&filled.raw_dir), Path::new("vault").join("raw"));
    }

    #[test]
    fn resolve_paths_xdg_fallback_and_legacy_compat() {
        let dir = tempdir().unwrap();
        let data_home = dir.path().join("share");
        let empty_shared = SharedConfig {
            wiki_dir: String::new(),
            raw_dir: String::new(),
            db_path: String::new(),
            claude_model: String::new(),
        };

        // Standard Linux XDG path (~/.local/share/mbta-wiki)
        let r1 = resolve_paths(None, None, None, None, &empty_shared, &data_home);
        assert_eq!(r1.wiki_dir, data_home.join("mbta-wiki/wiki"));
        assert_eq!(r1.db_path, data_home.join("mbta-wiki/wiki-index.db"));
        assert_eq!(r1.raw_dir, None);

        // Legacy ~/.local/share/mbta/wiki exists -> compatibility fallback
        fs::create_dir_all(data_home.join("mbta/wiki")).unwrap();
        let r2 = resolve_paths(None, None, None, None, &empty_shared, &data_home);
        assert_eq!(r2.wiki_dir, data_home.join("mbta/wiki"));
        assert_eq!(r2.db_path, data_home.join("mbta/wiki-index.db"));
    }

    #[test]
    fn resolve_paths_vault_and_explicit_precedence() {
        let dir = tempdir().unwrap();
        let data_home = dir.path().join("share");
        let vault = dir.path().join("my-vault");
        fs::create_dir_all(vault.join("wiki")).unwrap();
        fs::create_dir_all(vault.join("raw")).unwrap();

        let shared = SharedConfig {
            wiki_dir: "/from/config/wiki".into(),
            raw_dir: "/from/config/raw".into(),
            db_path: "/from/config/index.db".into(),
            claude_model: String::new(),
        };

        // MBTA_VAULT_DIR overrides config.json
        let r_vault = resolve_paths(None, None, None, Some(vault.clone()), &shared, &data_home);
        assert_eq!(r_vault.wiki_dir, vault.join("wiki"));
        assert_eq!(r_vault.raw_dir, Some(vault.join("raw")));
        assert_eq!(r_vault.db_path, vault.join("wiki-index.db"));

        // Explicit --wiki-dir / MBTA_WIKI_DIR overrides MBTA_VAULT_DIR
        let explicit_wiki = dir.path().join("custom-wiki");
        let r_exp = resolve_paths(
            Some(explicit_wiki.clone()),
            None,
            None,
            Some(vault.clone()),
            &shared,
            &data_home,
        );
        assert_eq!(r_exp.wiki_dir, explicit_wiki);
        assert_eq!(r_exp.db_path, vault.join("wiki-index.db"));
    }
}
