use crate::model::{ChatMessage, MessageRole, IMPORTED_ID_PREFIX};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HandoffMode {
    Full,
    Summary,
}

/// 이전 대화 메시지를 전달용 텍스트로 정리 (연쇄 전달 헤더 중복 제거)
pub fn build_handoff_payload(
    source_title: &str,
    messages: &[ChatMessage],
    mode: HandoffMode,
    extra_instruction: &str,
) -> String {
    let real_msgs: Vec<&ChatMessage> = messages
        .iter()
        .filter(|m| m.role != MessageRole::System && !m.content.trim().is_empty())
        .collect();

    let mut body = String::new();
    match mode {
        HandoffMode::Full => {
            body.push_str(&format!("[세션 전달: {} — 대화 전문]\n\n", source_title));
            for m in &real_msgs {
                let speaker = match m.role {
                    MessageRole::User => "사용자",
                    MessageRole::Assistant => "Claude",
                    MessageRole::System => "시스템",
                };
                let cleaned = strip_nested_handoff_header(&m.content);
                body.push_str(&format!("### {}\n{}\n\n", speaker, cleaned.trim()));
            }
        }
        HandoffMode::Summary => {
            body.push_str(&format!("[세션 전달: {} — 최근 요약본]\n\n", source_title));
            let slice = if real_msgs.len() > 8 {
                &real_msgs[real_msgs.len() - 8..]
            } else {
                &real_msgs[..]
            };
            for m in slice {
                let speaker = match m.role {
                    MessageRole::User => "사용자",
                    MessageRole::Assistant => "Claude",
                    MessageRole::System => "시스템",
                };
                let cleaned = strip_nested_handoff_header(&m.content);
                let short: String = cleaned.chars().take(600).collect();
                body.push_str(&format!("- **{}**: {}\n", speaker, short.trim()));
            }
            body.push('\n');
        }
    }

    if !extra_instruction.trim().is_empty() {
        body.push_str(&format!("---\n추가 지시: {}\n", extra_instruction.trim()));
    } else {
        body.push_str("---\n위 대화 맥락을 이어받아 작업을 계속해 주세요.\n");
    }

    body
}

/// 받는 세션 화면에 보여줄 이전 대화 말풍선 복사본 생성 (`imp_` 접두사)
pub fn build_imported_preview_messages(messages: &[ChatMessage]) -> Vec<ChatMessage> {
    messages
        .iter()
        .filter(|m| m.role != MessageRole::System && !m.content.trim().is_empty())
        .map(|m| {
            let mut copy = m.clone();
            copy.id = format!("{}{}", IMPORTED_ID_PREFIX, uuid::Uuid::new_v4());
            copy
        })
        .collect()
}

fn strip_nested_handoff_header(text: &str) -> String {
    let trimmed = text.trim();
    if trimmed.starts_with("[세션 전달:") {
        if let Some(pos) = trimmed.find('\n') {
            return trimmed[pos + 1..].trim().to_string();
        }
    }
    trimmed.to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builds_full_handoff_and_strips_nested_header() {
        let m1 = ChatMessage::new(MessageRole::User, "[세션 전달: 이전]\n안녕");
        let m2 = ChatMessage::new(MessageRole::Assistant, "반갑습니다");
        let payload = build_handoff_payload("원본", &[m1, m2], HandoffMode::Full, "계속해줘");
        assert!(payload.contains("[세션 전달: 원본 — 대화 전문]"));
        assert!(!payload.contains("[세션 전달: 이전]"));
        assert!(payload.contains("추가 지시: 계속해줘"));
    }
}
