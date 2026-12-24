//! Pure-Rust document parser for PDF, PPTX, DOCX, Markdown, and plain text.

use std::fs::{self, File};
use std::io::Read;
use std::path::Path;

use encoding_rs::{EUC_KR, UTF_16BE, UTF_16LE};
use quick_xml::events::Event;
use quick_xml::Reader;
use regex::Regex;
use serde::{Deserialize, Serialize};
use zip::ZipArchive;

use crate::error::{Result, WikiError};
use crate::raw::redact_secrets;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ParsedDocument {
    pub title: String,
    pub format: String,
    pub source_path: String,
    pub markdown: String,
    pub units: usize,
    pub char_count: usize,
    pub warnings: Vec<String>,
}

pub fn supported_extensions() -> &'static [&'static str] {
    &["pdf", "pptx", "docx", "md", "markdown", "txt"]
}

/// 글 파일의 바이트를 판별해 읽음. 판별하지 못하면 None (깨진 글을 저장하지 않기 위함).
pub fn decode_text(bytes: &[u8]) -> Option<(String, &'static str)> {
    let utf16 = match bytes {
        [0xFF, 0xFE, rest @ ..] => Some((UTF_16LE, rest, "UTF-16LE")),
        [0xFE, 0xFF, rest @ ..] => Some((UTF_16BE, rest, "UTF-16BE")),
        _ => None,
    };
    if let Some((encoding, rest, name)) = utf16 {
        let text = encoding.decode_without_bom_handling_and_without_replacement(rest)?;
        return if text.contains('\0') {
            None
        } else {
            Some((text.into_owned(), name))
        };
    }
    let bytes = bytes.strip_prefix(b"\xEF\xBB\xBF").unwrap_or(bytes);
    if bytes.contains(&0) {
        return None;
    }
    if let Ok(text) = std::str::from_utf8(bytes) {
        return Some((text.to_string(), "UTF-8"));
    }
    // 일부만 깨진 UTF-8 을 CP949 로 읽지 않음: 온전한 3바이트 글자(한글)가 더 많으면 UTF-8 로 봄
    let lossy = String::from_utf8_lossy(bytes);
    let broken = lossy.chars().filter(|&c| c == '\u{FFFD}').count();
    let intact = lossy
        .chars()
        .filter(|&c| c != '\u{FFFD}' && c.len_utf8() == 3)
        .count();
    if intact > broken {
        return None;
    }
    let text = EUC_KR.decode_without_bom_handling_and_without_replacement(bytes)?;
    let (mut hangul, mut non_ascii) = (0usize, 0usize);
    for c in text.chars() {
        if c.is_control() && !matches!(c, '\t' | '\n' | '\r' | '\u{000C}' | '\u{001A}') {
            return None;
        }
        if !c.is_ascii() {
            non_ascii += 1;
            if matches!(c, '\u{AC00}'..='\u{D7A3}' | '\u{3131}'..='\u{318E}') {
                hangul += 1;
            }
        }
    }
    if hangul > 0 && hangul * 10 >= non_ascii * 3 {
        Some((text.into_owned(), "CP949"))
    } else {
        None
    }
}

/// 라이브러리의 panic 을 그 파일의 실패로 바꿈 (release 도 panic=unwind 여야 함).
fn guard_panic<T>(run: impl FnOnce() -> Result<T>) -> Result<T> {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(run)).unwrap_or_else(|payload| {
        let why: String = payload
            .downcast_ref::<&str>()
            .map(|s| s.to_string())
            .or_else(|| payload.downcast_ref::<String>().cloned())
            .unwrap_or_default()
            .chars()
            .take(200)
            .collect();
        Err(WikiError::InvalidInput(format!(
            "문서 해석 라이브러리가 비정상 종료해 이 파일은 넣지 않았습니다: {}",
            why
        )))
    })
}

fn no_text(reason: &str) -> WikiError {
    WikiError::InvalidInput(format!("글자를 얻지 못해 저장하지 않았습니다: {}", reason))
}

/// 문서에서 글을 뽑음. 글자를 얻지 못하면 오류를 돌려줌.
pub fn parse_file(path: &Path) -> Result<ParsedDocument> {
    guard_panic(|| parse_file_inner(path))
}

fn parse_file_inner(path: &Path) -> Result<ParsedDocument> {
    if !path.is_file() {
        return Err(WikiError::InvalidInput(format!(
            "파일을 찾을 수 없습니다: {}",
            path.display()
        )));
    }
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    let title = path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("untitled");
    // 제목은 페이지·원문 파일 이름이 되므로 여기서 가림
    let title = redact_secrets(title);

    let mut warnings = Vec::new();
    let (format, markdown, units) = match ext.as_str() {
        "md" | "markdown" | "txt" => {
            let bytes = fs::read(path)?;
            if bytes.is_empty() {
                return Err(no_text("빈 파일입니다."));
            }
            let (text, encoding) = decode_text(&bytes).ok_or_else(|| {
                no_text("문자 인코딩을 판별하지 못했습니다(지원: UTF-8, UTF-16 BOM, CP949). UTF-8 로 다시 저장해 주세요.")
            })?;
            if encoding != "UTF-8" {
                warnings.push(format!("{} 인코딩으로 읽었습니다.", encoding));
            }
            let normalized = normalize_whitespace(&text);
            if normalized.is_empty() {
                return Err(no_text("내용이 비어 있습니다."));
            }
            let lines = normalized.lines().count().max(1);
            (ext, normalized, lines)
        }
        "pdf" => {
            let raw_text = pdf_extract::extract_text(path).map_err(|e| {
                WikiError::InvalidInput(format!("PDF 텍스트 추출 실패: {}", e))
            })?;
            let normalized = normalize_whitespace(&raw_text);
            let pages = raw_text.matches('\u{000C}').count() + 1;
            // 쪽 나눔 표시만 있는 경우도 글자가 없는 것임
            if !raw_text.chars().any(char::is_alphanumeric) {
                return Err(no_text(
                    "PDF 에 글자가 없습니다. 스캔한 이미지 PDF 이거나 암호화된 PDF 일 수 있습니다.",
                ));
            }
            ("pdf".to_string(), normalized, pages)
        }
        "docx" => {
            let (md, paras) = extract_docx(path)?;
            if md.trim().is_empty() {
                return Err(no_text("DOCX 본문에 글자가 없습니다."));
            }
            ("docx".to_string(), md, paras)
        }
        "pptx" => {
            let (md, slides) = extract_pptx(path)?;
            if md.trim().is_empty() {
                return Err(no_text("PPTX 슬라이드에 글자가 없습니다."));
            }
            ("pptx".to_string(), md, slides)
        }
        _ => {
            return Err(WikiError::InvalidInput(format!(
                "지원하지 않는 파일 형식입니다(.{}). 지원: pdf, pptx, docx, md, txt",
                ext
            )));
        }
    };

    let char_count = markdown.chars().count();
    Ok(ParsedDocument {
        title,
        format,
        source_path: path.to_string_lossy().into_owned(),
        markdown,
        units,
        char_count,
        warnings,
    })
}

fn extract_docx(path: &Path) -> Result<(String, usize)> {
    let file = File::open(path)?;
    let mut archive = ZipArchive::new(file)
        .map_err(|e| WikiError::InvalidInput(format!("DOCX ZIP 열기 실패: {}", e)))?;
    let mut xml_bytes = Vec::new();
    {
        let mut entry = archive.by_name("word/document.xml").map_err(|e| {
            WikiError::InvalidInput(format!("DOCX 내부 word/document.xml 없음: {}", e))
        })?;
        entry.read_to_end(&mut xml_bytes)?;
    }
    let paragraphs = parse_xml_paragraphs(&xml_bytes, b"p", b"t", b"br", b"tab")?;
    let count = paragraphs.len();
    Ok((paragraphs.join("\n\n"), count))
}

fn extract_pptx(path: &Path) -> Result<(String, usize)> {
    let file = File::open(path)?;
    let mut archive = ZipArchive::new(file)
        .map_err(|e| WikiError::InvalidInput(format!("PPTX ZIP 열기 실패: {}", e)))?;

    let slide_re = Regex::new(r"^ppt/slides/slide(\d+)\.xml$").unwrap();
    let mut slide_entries: Vec<(usize, String)> = Vec::new();
    for i in 0..archive.len() {
        let entry = archive
            .by_index(i)
            .map_err(|e| WikiError::InvalidInput(format!("PPTX 엔트리 읽기 실패: {}", e)))?;
        let name = entry.name().to_string();
        if let Some(caps) = slide_re.captures(&name) {
            if let Ok(num) = caps[1].parse::<usize>() {
                slide_entries.push((num, name));
            }
        }
    }
    slide_entries.sort_by_key(|(num, _)| *num);

    let mut sections = Vec::new();
    for (num, name) in &slide_entries {
        let mut xml_bytes = Vec::new();
        {
            let mut entry = archive
                .by_name(name)
                .map_err(|e| WikiError::InvalidInput(format!("슬라이드 {} 열기 실패: {}", num, e)))?;
            entry.read_to_end(&mut xml_bytes)?;
        }
        let paragraphs = parse_xml_paragraphs(&xml_bytes, b"p", b"t", b"br", b"tab")?;
        if !paragraphs.is_empty() {
            sections.push(format!("## Slide {}\n\n{}", num, paragraphs.join("\n")));
        }
    }
    Ok((sections.join("\n\n"), slide_entries.len()))
}

fn local_name(name: &[u8]) -> &[u8] {
    match name.iter().rposition(|&b| b == b':') {
        Some(idx) => &name[idx + 1..],
        None => name,
    }
}

fn parse_xml_paragraphs(
    xml: &[u8],
    para_tag: &[u8],
    text_tag: &[u8],
    br_tag: &[u8],
    tab_tag: &[u8],
) -> Result<Vec<String>> {
    let mut reader = Reader::from_reader(xml);
    reader.config_mut().trim_text(false);
    let mut buf = Vec::new();

    let mut paragraphs = Vec::new();
    // 글상자처럼 문단 안에 문단이 또 있을 수 있어 스택으로 둠
    let mut open_paras: Vec<String> = Vec::new();
    let mut in_text = false;
    // mc:Fallback 은 mc:Choice 와 같은 내용이므로 건너뜀
    let mut fallback_depth = 0usize;

    loop {
        match reader.read_event_into(&mut buf) {
            Ok(Event::Start(e)) => {
                let qname = e.name();
                let lname = local_name(qname.as_ref());
                if lname == b"Fallback" {
                    fallback_depth += 1;
                } else if fallback_depth > 0 {
                    // 건너뜀
                } else if lname == para_tag {
                    open_paras.push(String::new());
                } else if !open_paras.is_empty() && lname == text_tag {
                    in_text = true;
                }
            }
            Ok(Event::Empty(e)) => {
                let qname = e.name();
                let lname = local_name(qname.as_ref());
                if fallback_depth > 0 {
                    // 건너뜀
                } else if let Some(para) = open_paras.last_mut() {
                    if lname == br_tag {
                        para.push('\n');
                    } else if lname == tab_tag {
                        para.push('\t');
                    }
                }
            }
            Ok(Event::Text(e)) => {
                if in_text && fallback_depth == 0 {
                    if let (Some(para), Ok(decoded)) = (open_paras.last_mut(), e.unescape()) {
                        para.push_str(&decoded);
                    }
                }
            }
            Ok(Event::End(e)) => {
                let qname = e.name();
                let lname = local_name(qname.as_ref());
                if lname == b"Fallback" {
                    fallback_depth = fallback_depth.saturating_sub(1);
                } else if fallback_depth > 0 {
                    // 건너뜀
                } else if lname == text_tag {
                    in_text = false;
                } else if lname == para_tag {
                    if let Some(para) = open_paras.pop() {
                        let trimmed = para.trim();
                        if !trimmed.is_empty() {
                            paragraphs.push(trimmed.to_string());
                        }
                    }
                }
            }
            Ok(Event::Eof) => break,
            Err(e) => {
                return Err(WikiError::InvalidInput(format!("XML 파싱 오류: {}", e)));
            }
            _ => {}
        }
        buf.clear();
    }

    Ok(paragraphs)
}

fn normalize_whitespace(input: &str) -> String {
    let unified = input.replace("\r\n", "\n").replace('\r', "\n").replace('\u{000C}', "\n\n---\n\n");
    let mut out = Vec::new();
    let mut blank_run = 0usize;
    for line in unified.lines() {
        let trimmed = line.trim_end();
        if trimmed.is_empty() {
            blank_run += 1;
            if blank_run <= 1 {
                out.push(String::new());
            }
        } else {
            blank_run = 0;
            out.push(trimmed.to_string());
        }
    }
    out.join("\n").trim().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use tempfile::tempdir;
    use zip::write::SimpleFileOptions;

    #[test]
    fn library_panic_becomes_error_for_that_file() {
        let res: Result<()> = guard_panic(|| panic!("unsupported encoding"));
        let msg = res.unwrap_err().to_string();
        assert!(msg.contains("비정상 종료"), "{}", msg);
        assert!(msg.contains("unsupported encoding"), "{}", msg);
    }

    #[test]
    fn docx_text_box_keeps_surrounding_text_once() {
        let xml = r#"<w:document><w:body><w:p>
            <w:r><w:t>앞 글 </w:t></w:r>
            <w:r><mc:AlternateContent>
              <mc:Choice Requires="wps"><w:txbxContent><w:p><w:r><w:t>상자 글</w:t></w:r></w:p></w:txbxContent></mc:Choice>
              <mc:Fallback><w:pict><w:txbxContent><w:p><w:r><w:t>상자 글</w:t></w:r></w:p></w:txbxContent></w:pict></mc:Fallback>
            </mc:AlternateContent></w:r>
            <w:r><w:t>뒤 글</w:t></w:r>
          </w:p><w:p><w:r><w:t>다음 문단</w:t></w:r></w:p></w:body></w:document>"#;
        let paras = parse_xml_paragraphs(xml.as_bytes(), b"p", b"t", b"br", b"tab").unwrap();
        assert_eq!(paras, ["상자 글", "앞 글 뒤 글", "다음 문단"]);
    }

    #[test]
    fn parses_docx_and_pptx_zip_structures() {
        let dir = tempdir().unwrap();

        // Synthetic DOCX
        let docx_path = dir.path().join("sample.docx");
        {
            let f = File::create(&docx_path).unwrap();
            let mut zw = zip::ZipWriter::new(f);
            zw.start_file("word/document.xml", SimpleFileOptions::default()).unwrap();
            zw.write_all(
                br#"<?xml version="1.0" encoding="UTF-8"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:r><w:t>Hello </w:t></w:r><w:r><w:t>DOCX</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Second paragraph</w:t></w:r></w:p>
                  </w:body>
                </w:document>"#,
            )
            .unwrap();
            zw.finish().unwrap();
        }
        let doc = parse_file(&docx_path).unwrap();
        assert_eq!(doc.format, "docx");
        assert_eq!(doc.units, 2);
        assert!(doc.markdown.contains("Hello DOCX"));
        assert!(doc.markdown.contains("Second paragraph"));

        // Synthetic PPTX
        let pptx_path = dir.path().join("deck.pptx");
        {
            let f = File::create(&pptx_path).unwrap();
            let mut zw = zip::ZipWriter::new(f);
            zw.start_file("ppt/slides/slide2.xml", SimpleFileOptions::default()).unwrap();
            zw.write_all(
                br#"<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"><a:p><a:r><a:t>Slide Two</a:t></a:r></a:p></p:sld>"#,
            )
            .unwrap();
            zw.start_file("ppt/slides/slide1.xml", SimpleFileOptions::default()).unwrap();
            zw.write_all(
                br#"<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"><a:p><a:r><a:t>Slide One</a:t></a:r></a:p></p:sld>"#,
            )
            .unwrap();
            zw.finish().unwrap();
        }
        let deck = parse_file(&pptx_path).unwrap();
        assert_eq!(deck.format, "pptx");
        assert_eq!(deck.units, 2);
        let idx1 = deck.markdown.find("Slide One").unwrap();
        let idx2 = deck.markdown.find("Slide Two").unwrap();
        assert!(idx1 < idx2, "slides should be ordered numerically");
    }
}
