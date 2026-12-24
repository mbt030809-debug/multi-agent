//! 데스크톱 "파일 넣기" 회귀 시험. 모두 임시 폴더에서 실행하며 실제 위키를 건드리지 않음.

use std::fs;
use std::path::{Path, PathBuf};

use base64::Engine as _;
use mbta_wiki_rs::doc_parser::{self, ParsedDocument};
use mbta_wiki_rs::index::WikiIndex;
use mbta_wiki_rs::ingest::{self, CommitIngestRequest, FileOutcome, IngestPreview, ProposedFact};
use mbta_wiki_rs::mcp::{self, WikiContext};
use mbta_wiki_rs::raw;
use mbta_wiki_rs::store::WikiStore;
use mbta_wiki_rs::web;
use tempfile::{tempdir, TempDir};

struct Env {
    dir: TempDir,
}

impl Env {
    fn new() -> Self {
        let dir = tempdir().unwrap();
        fs::create_dir_all(dir.path().join("in")).unwrap();
        Self { dir }
    }
    fn wiki(&self) -> PathBuf {
        self.dir.path().join("wiki")
    }
    fn raw(&self) -> PathBuf {
        self.dir.path().join("raw")
    }
    fn db(&self) -> PathBuf {
        self.dir.path().join("index.db")
    }
    fn file(&self, name: &str, bytes: &[u8]) -> PathBuf {
        let path = self.dir.path().join("in").join(name);
        fs::write(&path, bytes).unwrap();
        path
    }
    fn ingest(&self, paths: &[PathBuf]) -> Vec<FileOutcome> {
        ingest::ingest_files(paths, &self.wiki(), &self.raw(), &self.db(), local_extract)
    }
    fn pages(&self) -> Vec<(String, PathBuf)> {
        WikiStore::new(self.wiki(), self.wiki().join(".wiki.lock")).entries()
    }
    fn imports(&self) -> Vec<PathBuf> {
        let mut out: Vec<PathBuf> = fs::read_dir(self.raw().join("imports"))
            .map(|rd| rd.flatten().map(|e| e.path()).collect())
            .unwrap_or_default();
        out.sort();
        out
    }
    fn fact_count(&self) -> usize {
        self.pages()
            .iter()
            .map(|(_, p)| {
                fs::read_to_string(p)
                    .unwrap()
                    .lines()
                    .filter(|l| l.starts_with("- [f"))
                    .count()
            })
            .sum()
    }
}

/// Claude 추출이 성공한 경우를 흉내 냄 (사실은 문서의 앞 줄).
fn local_extract(doc: &ParsedDocument) -> IngestPreview {
    IngestPreview {
        used_claude: true,
        ..draft_extract(doc)
    }
}

/// Claude 를 쓰지 못해 로컬 초안으로 떨어진 경우.
fn draft_extract(doc: &ParsedDocument) -> IngestPreview {
    ingest::fallback_preview(doc, None, "시험".into())
}

/// PDF 객체 목록으로 xref 까지 맞는 파일을 만듦 (1번 객체가 Catalog).
fn build_pdf(objects: &[String]) -> Vec<u8> {
    let mut out = b"%PDF-1.4\n".to_vec();
    let mut offsets = Vec::new();
    for (i, body) in objects.iter().enumerate() {
        offsets.push(out.len());
        out.extend_from_slice(format!("{} 0 obj\n{}\nendobj\n", i + 1, body).as_bytes());
    }
    let xref = out.len();
    out.extend_from_slice(format!("xref\n0 {}\n", objects.len() + 1).as_bytes());
    out.extend_from_slice(b"0000000000 65535 f \n");
    for off in offsets {
        out.extend_from_slice(format!("{:010} 00000 n \n", off).as_bytes());
    }
    out.extend_from_slice(
        format!(
            "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{}\n%%EOF\n",
            objects.len() + 1,
            xref
        )
        .as_bytes(),
    );
    out
}

fn stream(content: &str) -> String {
    format!(
        "<< /Length {} >>\nstream\n{}\nendstream",
        content.len(),
        content
    )
}

fn pdf_without_text() -> Vec<u8> {
    build_pdf(&[
        "<< /Type /Catalog /Pages 2 0 R >>".into(),
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".into(),
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << >> /Contents 4 0 R >>"
            .into(),
        stream("q Q"),
    ])
}

/// pdf-extract 가 assert 로 중단하는 글꼴 인코딩 (옛 한글 PDF 의 KSCms-UHC-H).
fn pdf_that_panics() -> Vec<u8> {
    build_pdf(&[
        "<< /Type /Catalog /Pages 2 0 R >>".into(),
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".into(),
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 6 0 R >>".into(),
        "<< /Type /Font /Subtype /Type0 /BaseFont /Gulim /Encoding /KSCms-UHC-H /DescendantFonts [5 0 R] >>".into(),
        "<< /Type /Font /Subtype /CIDFontType0 /BaseFont /Gulim >>".into(),
        stream("BT /F1 12 Tf 100 700 Td <0001> Tj ET"),
    ])
}

// ---- 1. 글자를 얻지 못하면 실패 ----
#[test]
fn files_without_text_fail_and_create_nothing() {
    let env = Env::new();
    let docx = env.dir.path().join("in/빈 문서.docx");
    {
        use std::io::Write;
        let mut zw = zip::ZipWriter::new(fs::File::create(&docx).unwrap());
        zw.start_file("word/document.xml", zip::write::SimpleFileOptions::default())
            .unwrap();
        zw.write_all(b"<w:document><w:body/></w:document>").unwrap();
        zw.finish().unwrap();
    }
    let paths = vec![
        env.file("빈 파일.txt", b""),
        env.file("공백만.md", b" \n\n\t\n"),
        env.file("스캔.pdf", &pdf_without_text()),
        env.file("깨진.pdf", b"%PDF-1.4\nnot a pdf"),
        docx,
    ];
    for out in env.ingest(&paths) {
        assert!(!out.ok, "{} 는 실패해야 함: {}", out.path, out.message);
        assert!(!out.message.is_empty());
    }
    assert!(env.pages().is_empty());
    assert!(env.imports().is_empty());

    // 미리보기를 거치지 않은 빈 문서 반영도 거절
    let req = CommitIngestRequest {
        document: ParsedDocument {
            title: "빈".into(),
            format: "txt".into(),
            source_path: "빈.txt".into(),
            markdown: "  ".into(),
            units: 1,
            char_count: 2,
            warnings: vec![],
        },
        facts: vec![],
        save_raw: true,
        rebuild_index: false,
        allow_reimport: false,
        used_claude: true,
    };
    assert!(ingest::commit_ingest(&req, &env.wiki(), &env.raw(), &env.db()).is_err());
}

// ---- 2. 인코딩 ----
#[test]
fn cp949_and_utf16_are_read_and_unknown_bytes_are_refused() {
    let env = Env::new();
    let text = "# 회의 결정\n\n윈도우 메모장에서 저장한 한글 문서를 그대로 읽는다. ■ 항목";
    let (cp949, _, unmappable) = encoding_rs::EUC_KR.encode(text);
    assert!(!unmappable);
    let doc = doc_parser::parse_file(&env.file("회의 메모.txt", &cp949)).unwrap();
    assert_eq!(doc.markdown, text);
    assert!(doc.warnings.iter().any(|w| w.contains("CP949")));

    let mut utf16 = vec![0xFF, 0xFE];
    for unit in text.encode_utf16() {
        utf16.extend_from_slice(&unit.to_le_bytes());
    }
    let doc = doc_parser::parse_file(&env.file("유니코드.txt", &utf16)).unwrap();
    assert_eq!(doc.markdown, text);

    let mut bom = vec![0xEF, 0xBB, 0xBF];
    bom.extend_from_slice(text.as_bytes());
    let doc = doc_parser::parse_file(&env.file("bom.md", &bom)).unwrap();
    assert!(doc.markdown.starts_with("# 회의"));

    let mut half_broken = text.as_bytes().to_vec();
    half_broken.push(0xFF);
    let bad: [(&str, &[u8]); 3] = [
        ("latin1.txt", b"caf\xe9 na\xefve r\xe9sum\xe9 is not korean"),
        ("binary.txt", b"abc\x00\x01\x02\xff\xfe"),
        ("half.txt", &half_broken),
    ];
    for (name, bytes) in bad {
        let err = doc_parser::parse_file(&env.file(name, bytes)).unwrap_err();
        assert!(err.to_string().contains("인코딩"), "{}: {}", name, err);
    }

    let out = env.ingest(&[env.file("저장.txt", &cp949)]);
    assert!(out[0].ok, "{}", out[0].message);
    assert!(fs::read_to_string(&env.imports()[0])
        .unwrap()
        .contains("윈도우 메모장에서"));
}

// ---- 3. 비밀값 ----
#[test]
fn secrets_are_masked_or_refused_everywhere() {
    let env = Env::new();
    // 비밀값 차단에 걸리지 않게 실행 중에 조합
    let body = "a1B2".repeat(9);
    let secrets = [
        format!("{}_{}", "ghp", body),
        format!("{}-{}", "glpat", body),
        format!("{}-{}", "xoxb", body),
        format!("{}_{}", "hf", body),
    ];
    fs::create_dir_all(env.wiki()).unwrap();
    fs::write(env.wiki().join("index.md"), "# index\n").unwrap();
    fs::write(env.wiki().join("log.md"), "# log\n").unwrap();

    let mut text = format!("# 배포 토큰 안내\n\n배포에 쓰는 값은 {}를 넣는다\n", secrets[0]);
    for s in &secrets[1..] {
        text.push_str(&format!("다른 서비스의 접근 값은 {} 이다\n", s));
    }
    let name = format!("설정 {}.md", secrets[0]);
    let out = env.ingest(&[env.file(&name, text.as_bytes())]);
    assert!(out[0].ok, "{}", out[0].message);

    let mut stored = Vec::new();
    for log_file in ["index.md", "log.md"] {
        stored.push(fs::read_to_string(env.wiki().join(log_file)).unwrap());
    }
    for (name, path) in env.pages() {
        stored.push(name);
        stored.push(fs::read_to_string(path).unwrap());
    }
    for path in env.imports() {
        stored.push(path.to_string_lossy().into_owned());
        stored.push(fs::read_to_string(path).unwrap());
    }
    assert!(stored.iter().any(|s| s.contains("[REDACTED]")));
    for s in &secrets {
        assert!(!stored.iter().any(|t| t.contains(s.as_str())));
        assert!(!out[0].message.contains(s.as_str()));
    }

    // 사실·출처는 가리고, 페이지 이름·관계 대상은 거절
    let st = WikiStore::new(env.wiki(), env.wiki().join(".wiki.lock"));
    st.record("concepts/a", "사실 하나를 기록한다", &secrets[1], "", None)
        .unwrap();
    let page = fs::read_to_string(env.wiki().join("concepts/a.md")).unwrap();
    assert!(!page.contains(secrets[1].as_str()));
    let err = st
        .record(&format!("concepts/{}", secrets[0]), "사실", "출처", "", None)
        .unwrap_err();
    assert!(!err.to_string().contains(secrets[0].as_str()));
    let rel = mbta_wiki_rs::ontology::Relation {
        predicate: "part_of".into(),
        target: secrets[0].clone(),
    };
    assert!(st
        .record("concepts/b", "사실 둘", "출처", "", Some(&rel))
        .is_err());
    assert!(!env.wiki().join("concepts/b.md").exists());
    assert!(st
        .write_page(&format!("concepts/{}", secrets[0]), "본문", false, "")
        .is_err());
}

/// 가짜 개인 키. 저장소의 비밀값 검사에 걸리지 않게 실행 중에 조합.
fn fake_key(line: &str, closed: bool) -> String {
    let label = format!("{} {}", "PRIVATE", "KEY");
    let mut out = format!("-----BEGIN RSA {}-----\n{}\n\n{}\n", label, line, line);
    if closed {
        out.push_str(&format!("-----END RSA {}-----\n", label));
    }
    out
}

#[test]
fn json_korean_jwt_and_url_secrets_are_masked() {
    let value = "Zz9".repeat(4);
    let jwt = format!("eyJ{0}.eyJ{0}.{0}", value);
    let masked = [
        format!(r#"{{"password": "{}"}}"#, value),
        format!(r#"{{"api_key": "{}"}}"#, value),
        format!(r#"{{"access_token":"{}"}}"#, value),
        format!("{{'token': '{}'}}", value),
        format!("비밀번호: {}", value),
        format!("암호={}", value),
        format!("값은 {}이다", jwt),
        format!("https://user:{}@example.com/path", value),
        format!("postgres://app:{}@db:5432/main", value),
        format!("password={}", value),
        format!(r#"{{"body": "{{\"password\": \"{}\"}}"}}"#, value),
        format!(r#"password="ab,{}""#, value),
    ];
    for text in &masked {
        let out = raw::redact_secrets(text);
        assert!(!out.contains(&value), "{}", out);
        assert!(out.contains("[REDACTED]"), "{}", out);
        assert_eq!(raw::redact_secrets(&out), out, "다시 가려도 같아야 함");
    }
    let url = raw::redact_secrets(&masked[7]);
    assert_eq!(url, "https://user:[REDACTED]@example.com/path");

    for text in [
        "비밀번호 규칙을 8자로 바꿨다",
        "비밀번호: 8자",
        "비밀번호: 영문과숫자를섞어쓴다",
        r#"{"a": {"password": false}}, 다음"#,
        r#"{"a":{"token":null}}"#,
        "암호화: AES-256-GCM 을 쓴다",
        "토큰 사용량은 하루 120000 이다",
        r#"{"password": null, "tokens": 128000}"#,
        "http://localhost:8766/a@b",
        "https://example.com:8443/path?q=1",
        "ssh://git@example.com:22/repo.git",
        "메일은 someone@example.com 이다",
        "eyJ 로 시작하는 값은 JWT 이다",
        "-----BEGIN CERTIFICATE-----",
    ] {
        assert_eq!(raw::redact_secrets(text), text);
        assert!(!raw::has_secret(text));
    }
}

/// 폰 `tests/bridge/test_wiki_audit.py` 의 MASK·KEEP 과 같은 목록. 두 쪽의 가리기 기준이 같은지 봄.
#[test]
fn masking_matches_the_phone_examples() {
    let v = format!("{}{}", "FakePw", 12345);
    let jwt = format!("eyJ{0}.eyJ{0}.{0}", "Zz9".repeat(4));
    let mask = [
        (format!(r#"{{"password": "{}"}}"#, v), r#"{"password": "[REDACTED]"}"#),
        (format!(r#"{{"api_key": "{}"}}"#, v), r#"{"api_key": "[REDACTED]"}"#),
        (format!(r#"{{"access_token":"{}"}}"#, v), r#"{"access_token":"[REDACTED]"}"#),
        (format!("{{'token': '{}'}}", v), "{'token': '[REDACTED]'}"),
        (format!(r#"{{\"password\": \"{}\"}}"#, v), r#"{\"password\": \"[REDACTED]\"}"#),
        (format!(r#"{{"password": "a,b;{}"}}"#, v), r#"{"password": "[REDACTED]"}"#),
        (format!("비밀번호: {}", v), "비밀번호: [REDACTED]"),
        (format!("비밀번호 = {}를 씀", v), "비밀번호 = [REDACTED]를 씀"),
        (format!(r#""비밀번호": "{}""#, v), r#""비밀번호": "[REDACTED]""#),
        (format!("암호: {}, 끝", v), "암호: [REDACTED], 끝"),
        (format!("키는 {}입니다", jwt), "키는 [REDACTED]입니다"),
        (format!("https://user:{}@example.com/a", v), "https://user:[REDACTED]@example.com/a"),
        (format!("redis://:{}@localhost:6379", v), "redis://:[REDACTED]@localhost:6379"),
        (format!("password={}", v), "password=[REDACTED]"),
        // 한글 이름과 영문 이름이 겹치면 영문 이름을 먼저 봄. 순서가 바뀌면 뒤의 한글 값이 남음
        ("암호:secret=가나다라마바사".to_string(), "암호:[REDACTED]"),
    ];
    for (input, want) in &mask {
        assert_eq!(raw::redact_secrets(input), *want);
    }
    for text in [
        "비밀번호: 8자 이상으로 정함",
        "비밀번호: 사용하지 않음",
        "비밀번호: 영문과숫자를섞어서 만듦",
        "비밀번호를 바꾸는 화면을 고침",
        "비밀번호 관리: 브라우저에 맡김",
        "암호화: AES-256-GCM 을 씀",
        "암호 규칙은 concepts/password 에 있음",
        "토큰을 아끼려고 max_tokens: 100000 으로 정함",
        r#"{"max_tokens": 100000, "password": null}"#,
        r#"{"password": {"type": "string"}}"#,
        r#"{"password": "", "secret": false}"#,
        "eyJ 로 시작하면 JWT 임",
        "http://127.0.0.1:8000/wiki/page?name=a@b",
        "https://example.com:8080/@user",
        "git@github.com:owner/repo.git",
        "메일 a@example.com, 시각 12:30:45",
    ] {
        assert_eq!(raw::redact_secrets(text), text);
    }
}

#[test]
fn private_keys_and_secret_headings_never_reach_wiki_raw_or_search() {
    let env = Env::new();
    let (line_a, line_b) = ("QmFzZTY0".repeat(8), "S2V5TGlu".repeat(8));
    let token = format!("{}_{}", "ghp", "a1B2".repeat(9));
    let long_heading = format!("{} {} 배포절차", "가".repeat(105), token);
    let closed = format!(
        "# 접속 안내\n\n서버 접속에 쓰는 키를 아래에 적는다.\n{}\n끝난뒤본문 은 남아야 한다.\n\n## {}\n\n제목아래본문 을 충분히 길게 적는다.\n",
        fake_key(&line_a, true),
        long_heading
    );
    let open = format!("끝 표시가 없는 키를 넣은 문서이다.\n{}", fake_key(&line_b, false));
    for out in env.ingest(&[
        env.file("닫힌 키.md", closed.as_bytes()),
        env.file("열린 키.md", open.as_bytes()),
    ]) {
        assert!(out.ok, "{}", out.message);
    }
    // 문서 넣기를 거치지 않고 raw/ 에 직접 둔 원문
    fs::write(env.raw().join("직접.md"), closed.as_bytes()).unwrap();

    let ctx = WikiContext::new(env.wiki(), env.db(), Some(env.raw()));
    let mut shown = vec![
        mcp::format_raw_search(&ctx, "끝난뒤본문", &[], 10).unwrap(),
        mcp::format_raw_search(&ctx, "제목아래본문", &[], 10).unwrap(),
    ];
    assert!(shown.iter().all(|s| s.contains("직접.md")), "{:?}", shown);
    for (_, path) in env.pages() {
        shown.push(fs::read_to_string(path).unwrap());
    }
    for path in env.imports() {
        shown.push(fs::read_to_string(path).unwrap());
    }
    shown.push(String::from_utf8_lossy(&fs::read(env.db()).unwrap()).into_owned());
    for secret in [line_a.as_str(), line_b.as_str(), &token[..12]] {
        assert!(!shown.iter().any(|s| s.contains(secret)), "{}", secret);
    }
}

// ---- 4. 다시 넣기 ----
#[test]
fn reimporting_the_same_file_adds_no_page_fact_or_raw() {
    let env = Env::new();
    let body = "# 설계\n\n데스크톱 위키는 같은 Rust 코어를 함께 사용한다.\n";
    let path = env.file("설계 노트.md", body.as_bytes());
    let first = env.ingest(std::slice::from_ref(&path));
    assert!(first[0].ok, "{}", first[0].message);
    let (pages, facts, raws) = (env.pages().len(), env.fact_count(), env.imports().len());
    assert!(facts > 0);
    assert_eq!(raws, 1);

    let again = env.ingest(std::slice::from_ref(&path));
    assert!(again[0].ok, "{}", again[0].message);
    assert!(again[0].result.as_ref().unwrap().already_imported);
    assert_eq!(env.pages().len(), pages);
    assert_eq!(env.fact_count(), facts);
    assert_eq!(env.imports().len(), raws);

    // 모델이 다른 문장·다른 페이지를 내놓아도 쓰지 않음
    let doc = doc_parser::parse_file(&path).unwrap();
    let mut req = CommitIngestRequest {
        document: doc,
        facts: vec![ProposedFact {
            page: "concepts/다른-페이지".into(),
            fact: "같은 내용을 다르게 쓴 문장".into(),
            source: "설계 노트.md".into(),
            relation: None,
            selected: true,
        }],
        save_raw: true,
        rebuild_index: true,
        allow_reimport: false,
        used_claude: true,
    };
    ingest::commit_ingest(&req, &env.wiki(), &env.raw(), &env.db()).unwrap();
    assert_eq!(env.pages().len(), pages);
    assert_eq!(env.fact_count(), facts);

    // 사용자가 고쳐 다시 반영하면 새 사실은 쓰고, 같은 사실은 한 번만
    req.allow_reimport = true;
    for _ in 0..2 {
        ingest::commit_ingest(&req, &env.wiki(), &env.raw(), &env.db()).unwrap();
    }
    assert_eq!(env.fact_count(), facts + 1);
    assert_eq!(env.imports().len(), raws);
}

#[test]
fn local_draft_does_not_block_a_later_claude_extraction() {
    let env = Env::new();
    let path = env.file(
        "초안 문서.md",
        "Claude 가 실패하면 문서의 앞줄만 초안으로 남는다.".as_bytes(),
    );
    let run = |extract: &dyn Fn(&ParsedDocument) -> IngestPreview| {
        ingest::ingest_file(&path, &env.wiki(), &env.raw(), &env.db(), true, false, extract)
    };
    let extracted = |doc: &ParsedDocument| {
        let mut preview = local_extract(doc);
        preview.facts[0].fact = "제대로 뽑은 새 사실".into();
        preview
    };

    assert!(run(&draft_extract).ok);
    assert_eq!(env.fact_count(), 1);
    // 초안을 다시 넣어도 같은 사실은 늘지 않음
    let again = run(&draft_extract);
    assert!(!again.result.unwrap().already_imported);
    assert_eq!(env.fact_count(), 1);

    let real = run(&extracted);
    assert_eq!(real.result.unwrap().recorded_ids.len(), 1, "{}", real.message);
    assert_eq!(env.fact_count(), 2);
    // 추출에 성공한 뒤에는 다시 쓰지 않음
    assert!(run(&local_extract).result.unwrap().already_imported);
    assert_eq!(env.fact_count(), 2);
}

#[test]
fn deleted_page_can_be_imported_again() {
    let env = Env::new();
    let path = env.file("지운 문서.md", "페이지를 지운 뒤에도 다시 넣을 수 있어야 한다.".as_bytes());
    let first = env.ingest(std::slice::from_ref(&path));
    assert!(first[0].ok, "{}", first[0].message);
    let page = env.pages()[0].1.clone();

    // 페이지가 그대로면 다시 쓰지 않음
    let again = env.ingest(std::slice::from_ref(&path));
    assert!(again[0].result.as_ref().unwrap().already_imported);
    assert_eq!(env.fact_count(), 1);

    fs::remove_file(&page).unwrap();
    let back = env.ingest(std::slice::from_ref(&path));
    assert!(!back[0].result.as_ref().unwrap().already_imported);
    assert!(page.is_file());
    assert_eq!(env.fact_count(), 1);

    // 해시만 있는 옛 줄은 지금처럼 막음
    let marker = env.wiki().join(".imported-docs");
    let text = fs::read_to_string(&marker).unwrap();
    let digest = text.lines().next().unwrap().split('\t').next().unwrap();
    fs::write(&marker, format!("{}\n", digest)).unwrap();
    fs::remove_file(&page).unwrap();
    let old = env.ingest(std::slice::from_ref(&path));
    assert!(old[0].result.as_ref().unwrap().already_imported);
}

#[test]
fn web_upload_keeps_name_and_reupload_is_not_duplicated() {
    let env = Env::new();
    let b64 = base64::engine::general_purpose::STANDARD
        .encode("내장 웹으로 올린 한글 문서는 이름을 그대로 유지한다.".as_bytes());
    for _ in 0..2 {
        let up = web::dispatch_api(
            "upload_document",
            serde_json::json!({ "filename": "웹 문서.md", "data_base64": b64 }),
        )
        .unwrap();
        let path = up["path"].as_str().unwrap().to_string();
        let parsed = web::dispatch_api("parse_document", serde_json::json!({ "path": path }))
            .unwrap();
        assert!(!Path::new(&path).exists(), "임시 파일은 지움");
        let doc: ParsedDocument = serde_json::from_value(parsed).unwrap();
        assert_eq!(doc.title, "웹 문서");
        let preview = local_extract(&doc);
        let req = CommitIngestRequest {
            document: preview.document,
            facts: preview.facts,
            save_raw: true,
            rebuild_index: true,
            allow_reimport: false,
            used_claude: preview.used_claude,
        };
        ingest::commit_ingest(&req, &env.wiki(), &env.raw(), &env.db()).unwrap();
    }
    assert_eq!(env.pages().len(), 1);
    assert_eq!(env.fact_count(), 1);
    assert_eq!(env.imports().len(), 1);
}

// ---- 5·6. 여러 파일, 라이브러리 비정상 종료 ----
#[test]
fn every_file_is_processed_even_when_one_crashes_the_pdf_library() {
    let env = Env::new();
    let paths = vec![
        env.file("첫째.md", "첫째 문서의 핵심 내용을 충분히 길게 적는다.".as_bytes()),
        env.file("옛 한글.pdf", &pdf_that_panics()),
        env.file("셋째.md", "셋째 문서의 핵심 내용을 충분히 길게 적는다.".as_bytes()),
    ];
    let out = env.ingest(&paths);
    assert_eq!(out.len(), 3);
    assert!(out[0].ok, "{}", out[0].message);
    assert!(!out[1].ok);
    assert!(out[1].message.contains("비정상 종료"), "{}", out[1].message);
    assert!(out[2].ok, "{}", out[2].message);
    assert_eq!(env.imports().len(), 2);
}

// ---- 7. 이름 때문에 색인에서 빠지지 않음 ----
#[test]
fn imported_names_with_token_or_key_stay_searchable() {
    let env = Env::new();
    let paths = vec![
        env.file("MbtA keyboard.md", "키보드 배열 설계에서 자판높이조절 기능을 둔다.".as_bytes()),
        env.file("token 설계.md", "요청마다 사용량집계방식 을 적용해 비용을 줄인다.".as_bytes()),
    ];
    for out in env.ingest(&paths) {
        assert!(out.ok, "{}", out.message);
        assert!(out.result.unwrap().warnings.is_empty());
    }
    let idx = WikiIndex::new(env.db());
    let listed: Vec<String> = raw::iter_raw_files(&env.raw())
        .into_iter()
        .map(|(rel, _)| rel)
        .collect();
    assert_eq!(listed.len(), 2, "{:?}", listed);
    let chunks = idx.raw_count().unwrap();
    assert!(chunks >= 2);

    // 실제 비밀 파일 이름은 계속 제외하고, 제외한 사실을 알림
    let out = env.ingest(&[env.file("passwords.txt", "계정 목록을 여기에 적어 둔 문서".as_bytes())]);
    let res = out[0].result.as_ref().unwrap();
    assert!(res.warnings.iter().any(|w| w.contains("색인에서 뺐습니다")));
    assert!(out[0].message.contains("색인에서 뺐습니다"));
    assert_eq!(idx.raw_count().unwrap(), chunks);

    assert!(raw::is_excluded("notes/api-key.md"));
    assert!(raw::is_excluded("oauth_token.json"));
    assert!(raw::is_excluded("imports/.env"));
    assert!(raw::is_excluded("imports/api-key_20260101_000000.md"));
    assert!(!raw::is_excluded("imports/MbtA-keyboard.md"));
}
