//! Lightweight ontology specification: 6 Classes, 6 Predicates (enum validation), page Class inference.

use std::sync::OnceLock;

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::error::{Result, WikiError};

pub const CLASSES: [&str; 6] = [
    "Project",
    "Feature",
    "Component",
    "Decision",
    "Bug",
    "Rule",
];

pub const PREDICATES: [&str; 6] = [
    "depends_on",
    "part_of",
    "caused_by",
    "fixes",
    "supersedes",
    "constrained_by",
];

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Relation {
    pub predicate: String,
    pub target: String,
}

fn bracket_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^\[\[([^\[\]]+)\]\]$").unwrap())
}

fn clean_target_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[\r\n\t|\[\]]+").unwrap())
}

/// Infer ontology Class from folder convention. Returns `None` if no rule matches.
pub fn infer_class(page: &str) -> Option<&'static str> {
    let p = page.trim().replace('\\', "/").to_lowercase();
    if p.starts_with("projects/") {
        Some("Project")
    } else if p.starts_with("concepts/") {
        Some("Rule")
    } else {
        None
    }
}

/// Validate `Relation` and normalize `(predicate, target)`.
pub fn validate_relation(relation: Option<&Relation>) -> Result<Option<(String, String)>> {
    let rel = match relation {
        None => return Ok(None),
        Some(r) if r.predicate.trim().is_empty() && r.target.trim().is_empty() => return Ok(None),
        Some(r) => r,
    };

    let pred = rel.predicate.trim();
    if !PREDICATES.contains(&pred) {
        return Err(WikiError::InvalidInput(format!(
            "허용되지 않은 관계(predicate): '{}'. 허용: {}",
            pred,
            PREDICATES.join(", ")
        )));
    }

    let mut raw_target = rel.target.trim();
    if let Some(caps) = bracket_re().captures(raw_target) {
        if let Some(m) = caps.get(1) {
            raw_target = m.as_str().trim();
        }
    }

    let target = clean_target_re()
        .replace_all(raw_target, " ")
        .trim()
        .to_string();
    if target.is_empty() {
        return Err(WikiError::InvalidInput(
            "관계 대상(target)이 비었습니다".to_string(),
        ));
    }

    Ok(Some((pred.to_string(), target)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_classes_and_predicates_count() {
        assert_eq!(CLASSES.len(), 6);
        assert_eq!(PREDICATES.len(), 6);
    }

    #[test]
    fn test_infer_class() {
        assert_eq!(infer_class("projects/MbtA"), Some("Project"));
        assert_eq!(infer_class("Projects\\demo"), Some("Project"));
        assert_eq!(infer_class("concepts/rules"), Some("Rule"));
        assert_eq!(infer_class("notes/misc"), None);
        assert_eq!(infer_class(""), None);
    }

    #[test]
    fn test_validate_relation_ok() {
        assert_eq!(validate_relation(None).unwrap(), None);
        let rel = Relation {
            predicate: "depends_on".into(),
            target: "[[projects/Bridge]]".into(),
        };
        assert_eq!(
            validate_relation(Some(&rel)).unwrap(),
            Some(("depends_on".into(), "projects/Bridge".into()))
        );
    }

    #[test]
    fn test_validate_relation_invalid() {
        let bad_pred = Relation {
            predicate: "unknown_rel".into(),
            target: "projects/A".into(),
        };
        assert!(validate_relation(Some(&bad_pred)).is_err());

        let empty_target = Relation {
            predicate: "fixes".into(),
            target: "   ".into(),
        };
        assert!(validate_relation(Some(&empty_target)).is_err());
    }
}
