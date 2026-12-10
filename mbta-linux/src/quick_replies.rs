use serde_json::Value;
use std::borrow::Cow;
use std::collections::BTreeSet;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DetectedQuestion {
    pub title: String,
    pub options: Vec<String>,
    pub is_permission: bool,
    pub multi_select: bool,
    pub step: usize,
    pub total: usize,
}

impl DetectedQuestion {
    pub fn dismiss_key(&self, message_id: &str) -> String {
        if self.total > 1 {
            format!("{}#{}", message_id, self.step)
        } else {
            message_id.to_string()
        }
    }
}

pub fn toggle_choice(selected: &BTreeSet<usize>, index: usize, multi_select: bool) -> BTreeSet<usize> {
    let mut next = selected.clone();
    if next.contains(&index) {
        next.remove(&index);
    } else if multi_select {
        next.insert(index);
    } else {
        next.clear();
        next.insert(index);
    }
    next
}

pub fn strip_ask_markers(raw: &str) -> Cow<'_, str> {
    if !raw.contains("<<ASK>>") {
        return Cow::Borrowed(raw.trim());
    }
    let mut result = raw.to_string();
    while let Some(start) = result.find("<<ASK>>") {
        if let Some(rel_end) = result[start..].find("<</ASK>>") {
            let end = start + rel_end + "<</ASK>>".len();
            result.replace_range(start..end, "");
        } else {
            break;
        }
    }
    Cow::Owned(result.trim().to_string())
}

pub fn parse_ask_marker(raw: &str, index: usize) -> Option<DetectedQuestion> {
    let mut last_body: Option<&str> = None;
    let mut search_from = 0;
    while let Some(rel_start) = raw[search_from..].find("<<ASK>>") {
        let start = search_from + rel_start + "<<ASK>>".len();
        if let Some(rel_end) = raw[start..].find("<</ASK>>") {
            last_body = Some(raw[start..start + rel_end].trim());
            search_from = start + rel_end + "<</ASK>>".len();
        } else {
            break;
        }
    }
    let body = last_body?;
    let obj: Value = serde_json::from_str(body).ok()?;
    let qs = obj.get("questions").and_then(|q| q.as_array());
    let total = qs.map(|a| a.len().max(1)).unwrap_or(1);
    let step = index.min(total.saturating_sub(1));
    let target = qs.and_then(|a| a.get(step)).unwrap_or(&obj);

    let question = target
        .get("question")
        .and_then(|q| q.as_str())
        .filter(|s| !s.trim().is_empty())
        .or_else(|| target.get("header").and_then(|h| h.as_str()))
        .unwrap_or("")
        .trim();

    let arr = target.get("options").and_then(|o| o.as_array())?;
    let mut opts = Vec::new();
    for item in arr {
        let label = if let Some(map) = item.as_object() {
            let l = map.get("label").and_then(|x| x.as_str()).unwrap_or("");
            let d = map.get("description").and_then(|x| x.as_str()).unwrap_or("");
            if !d.trim().is_empty() {
                format!("{} — {}", l.trim(), d.trim())
            } else {
                l.trim().to_string()
            }
        } else if let Some(s) = item.as_str() {
            s.trim().to_string()
        } else {
            item.to_string()
        };
        if !label.is_empty() {
            opts.push(label);
        }
    }
    if question.is_empty() || opts.len() < 2 {
        return None;
    }

    let title = if total > 1 {
        format!("({}/{}) {}", step + 1, total, question)
    } else {
        question.to_string()
    };

    Some(DetectedQuestion {
        title,
        options: opts,
        is_permission: false,
        multi_select: target
            .get("multiSelect")
            .and_then(|b| b.as_bool())
            .unwrap_or(false),
        step,
        total,
    })
}

pub fn detect_question_prompt(raw: &str, ask_step: usize) -> Option<DetectedQuestion> {
    if raw.trim().is_empty() {
        return None;
    }
    if let Some(q) = parse_ask_marker(raw, ask_step) {
        return Some(q);
    }

    // 권한 확인 패턴 감지
    let lower = raw.to_lowercase();
    let last_line = raw
        .lines()
        .rev()
        .map(|l| l.trim())
        .find(|l| !l.is_empty())
        .unwrap_or("");
    let last_lower = last_line.to_lowercase();

    if last_lower.contains("[y/n]")
        || last_lower.contains("(y/n)")
        || last_lower.contains("(yes/no)")
        || lower.contains("flagged as potentially unsafe")
    {
        return Some(DetectedQuestion {
            title: last_line.to_string(),
            options: vec!["허용 (Yes)".to_string(), "거부 (No)".to_string()],
            is_permission: true,
            multi_select: false,
            step: 0,
            total: 1,
        });
    }

    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_ask_marker_and_strips() {
        let raw = "설명을 드립니다.\n\n<<ASK>>{\"question\":\"어느 쪽?\",\"multiSelect\":false,\"options\":[\"A\",\"B\"]}<</ASK>>";
        let q = detect_question_prompt(raw, 0).expect("must detect");
        assert_eq!(q.title, "어느 쪽?");
        assert_eq!(q.options, vec!["A", "B"]);
        assert!(!q.multi_select);
        assert_eq!(strip_ask_markers(raw), "설명을 드립니다.");
    }

    #[test]
    fn toggles_single_and_multi_select() {
        let mut s = BTreeSet::new();
        s = toggle_choice(&s, 0, false);
        assert_eq!(s.len(), 1);
        s = toggle_choice(&s, 1, false);
        assert!(s.contains(&1) && !s.contains(&0));
        s = toggle_choice(&s, 0, true);
        assert_eq!(s.len(), 2);
    }
}
