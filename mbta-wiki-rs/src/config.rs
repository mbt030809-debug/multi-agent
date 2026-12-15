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

impl Default for SharedConfig {
    fn default() -> Self {
        let home = ingest::default_user_home();
        let base = home.join(".local/share/mbta");
        Self {
            wiki_dir: base.join("wiki").to_string_lossy().into_owned(),
            raw_dir: base.join("raw").to_string_lossy().into_owned(),
            db_path: base.join("wiki-index.db").to_string_lossy().into_owned(),
            claude_model: String::new(),
        }
    }
}

pub fn config_path() -> PathBuf {
    ingest::default_user_home()
        .join(".config")
        .join("mbta-wiki")
        .join("config.json")
}

fn legacy_gui_config_path() -> PathBuf {
    ingest::default_user_home()
        .join(".config")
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

pub fn load() -> SharedConfig {
    load_from(&config_path())
        .or_else(|| load_from(&legacy_gui_config_path()))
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
}
