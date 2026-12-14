//! Pure-Rust document parser for PDF, PPTX, DOCX, Markdown, and plain text.

use std::fs::{self, File};
use std::io::Read;
use std::path::Path;

use quick_xml::events::Event;
use quick_xml::Reader;
use regex::Regex;
use serde::{Deserialize, Serialize};
use zip::ZipArchive;

use crate::error::{Result, WikiError};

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

pub fn parse_file(path: &Path) -> Result<ParsedDocument> {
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
        .unwrap_or("untitled")
        .to_string();

    let mut warnings = Vec::new();
    let (format, markdown, units) = match ext.as_str() {
        "md" | "markdown" | "txt" => {
            let bytes = fs::read(path)?;
            let text = match String::from_utf8(bytes) {
                Ok(s) => s,
                Err(e) => {
                    warnings.push("UTF-8이 아닌 바이트가 포함되어 손실 변환했습니다.".into());
                    String::from_utf8_lossy(e.as_bytes()).into_owned()
                }
            };
            let normalized = normalize_whitespace(&text);
            let lines = normalized.lines().count().max(1);
            (ext, normalized, lines)
        }
        "pdf" => {
            let raw_text = pdf_extract::extract_text(path).map_err(|e| {
                WikiError::InvalidInput(format!("PDF 텍스트 추출 실패: {}", e))
            })?;
            let normalized = normalize_whitespace(&raw_text);
            let pages = raw_text.matches('\u{000C}').count() + 1;
            if normalized.trim().is_empty() {
                warnings.push(
                    "추출된 텍스트가 없습니다. 스캔된 이미지 PDF이거나 암호화된 PDF일 수 있습니다."
                        .into(),
                );
            }
            ("pdf".to_string(), normalized, pages)
        }
        "docx" => {
            let (md, paras) = extract_docx(path)?;
            if md.trim().is_empty() {
                warnings.push("DOCX 본문에서 텍스트를 찾지 못했습니다.".into());
            }
            ("docx".to_string(), md, paras)
        }
        "pptx" => {
            let (md, slides) = extract_pptx(path)?;
            if md.trim().is_empty() {
                warnings.push("PPTX 슬라이드에서 텍스트를 찾지 못했습니다.".into());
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
    let mut current_para = String::new();
    let mut in_para = false;
    let mut in_text = false;

    loop {
        match reader.read_event_into(&mut buf) {
            Ok(Event::Start(e)) => {
                let qname = e.name();
                let lname = local_name(qname.as_ref());
                if lname == para_tag {
                    in_para = true;
                    current_para.clear();
                } else if in_para && lname == text_tag {
                    in_text = true;
                }
            }
            Ok(Event::Empty(e)) => {
                let qname = e.name();
                let lname = local_name(qname.as_ref());
                if in_para && lname == br_tag {
                    current_para.push('\n');
                } else if in_para && lname == tab_tag {
                    current_para.push('\t');
                }
            }
            Ok(Event::Text(e)) => {
                if in_para && in_text {
                    if let Ok(decoded) = e.unescape() {
                        current_para.push_str(&decoded);
                    }
                }
            }
            Ok(Event::End(e)) => {
                let qname = e.name();
                let lname = local_name(qname.as_ref());
                if lname == text_tag {
                    in_text = false;
                } else if lname == para_tag && in_para {
                    in_para = false;
                    let trimmed = current_para.trim();
                    if !trimmed.is_empty() {
                        paragraphs.push(trimmed.to_string());
                    }
                    current_para.clear();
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
