use std::fs;
use std::io::{BufRead, BufReader, Write};
use std::process::{Command, Stdio};

use serde_json::{json, Value};
use tempfile::TempDir;

use mbta_wiki_rs::index::WikiIndex;
use mbta_wiki_rs::lint::{self, LintSeverity};
use mbta_wiki_rs::mcp::WikiContext;
use mbta_wiki_rs::ontology::{self, Relation};
use mbta_wiki_rs::raw;
use mbta_wiki_rs::router;
use mbta_wiki_rs::scope;
use mbta_wiki_rs::store::{self, WikiStore};

fn setup_env() -> (TempDir, WikiStore, WikiIndex, std::path::PathBuf) {
    let tmp = TempDir::new().unwrap();
    let wiki_dir = tmp.path().join("wiki");
    let raw_dir = tmp.path().join("raw");
    let db_path = tmp.path().join("wiki-index.db");
    let lock_path = tmp.path().join("wiki.lock");
    fs::create_dir_all(&wiki_dir).unwrap();
    fs::create_dir_all(&raw_dir).unwrap();
    let st = WikiStore::new(&wiki_dir, &lock_path);
    let idx = WikiIndex::new(&db_path);
    (tmp, st, idx, raw_dir)
}

#[test]
fn test_store_record_replace_index_log_and_backlinks() {
    let (_tmp, st, _idx, _raw_dir) = setup_env();
    // Create Karpathy wiki index.md & log.md to verify auto-sync
    fs::write(st.wiki_dir.join("index.md"), "# Index\n").unwrap();
    fs::write(st.wiki_dir.join("log.md"), "# Log\n").unwrap();

    // Record f1 with relation and [[page|alias]] link
    let rel = Relation {
        predicate: "depends_on".into(),
        target: "concepts/sqlite".into(),
    };
    let msg1 = st
        .record(
            "projects/MbtA",
            "위키는 [[concepts/sqlite|SQLite FTS5]] | trigram 을 ~~사용~~한다",
            "src/index.rs",
            "",
            Some(&rel),
        )
        .unwrap();
    assert_eq!(msg1, "projects/MbtA 에 f1 기록");

    // Verify clean preserved | inside [[...]] and replaced outside | with / and stripped ~~
    let page_text = fs::read_to_string(st.wiki_dir.join("projects/MbtA.md")).unwrap();
    assert!(page_text.contains("- [f1] 위키는 [[concepts/sqlite|SQLite FTS5]] / trigram 을 사용한다 | 출처: src/index.rs | "));
    assert!(page_text.contains(" | 관계: depends_on -> [[concepts/sqlite]]"));

    // Verify index.md and log.md auto-sync
    let idx_text = fs::read_to_string(st.wiki_dir.join("index.md")).unwrap();
    assert!(idx_text.contains("- [[projects/MbtA]] — "));
    let log_text = fs::read_to_string(st.wiki_dir.join("log.md")).unwrap();
    assert!(log_text.contains("record | `projects/MbtA.md`: "));

    // Replace f1 with f2
    let msg2 = st
        .record(
            "projects/MbtA",
            "위키는 bundled rusqlite FTS5 를 사용한다",
            "Cargo.toml",
            "f1",
            None,
        )
        .unwrap();
    assert_eq!(msg2, "projects/MbtA 에 f2 기록, f1 종료");

    let page_text2 = fs::read_to_string(st.wiki_dir.join("projects/MbtA.md")).unwrap();
    assert!(page_text2.contains("- [f1] ~~위키는 [[concepts/sqlite|SQLite FTS5]] / trigram 을 사용한다~~"));
    assert!(page_text2.contains("| 관계: depends_on -> [[concepts/sqlite]] | 대체: f2"));
    assert!(page_text2.contains("- [f2] 위키는 bundled rusqlite FTS5 를 사용한다 | 출처: Cargo.toml | "));

    // Re-replacing already ended f1 should fail
    assert!(st
        .record("projects/MbtA", "또 교체", "src", "f1", None)
        .is_err());

    // Replacing non-existent f99 should fail
    assert!(st
        .record("projects/MbtA", "없는 교체", "src", "f99", None)
        .is_err());

    // Record target page and verify backlinks
    st.record("concepts/sqlite", "SQLite trigram 인덱스 규칙", "docs", "", None)
        .unwrap();
    let read_target = st.read("concepts/sqlite");
    assert!(read_target.contains("역링크:"));
    assert!(st.backlinks("concepts/sqlite").contains(&"projects/MbtA".to_string()));

    // Verify exact_hits puts active fact (f2) before ended fact (f1)
    let hits = st.exact_hits("FTS5", 10);
    let mbta_hits: Vec<_> = hits.iter().filter(|h| h.page == "projects/MbtA").collect();
    assert_eq!(mbta_hits.len(), 2);
    assert!(!mbta_hits[0].ended);
    assert!(mbta_hits[0].line.contains("[f2]"));
    assert!(mbta_hits[1].ended);
    assert!(mbta_hits[1].line.contains("[f1]"));

    // Verify wiki_links skips code blocks and wiki: markers
    let links = store::wiki_links("```[[ignored]]``` `[[also_ignored]]` [[wiki:skip]] [[A|alias]] [[B#sec]] [[A]]");
    assert_eq!(links, vec!["A".to_string(), "B".to_string()]);
}

#[test]
fn test_ontology_and_fts5_index_edges() {
    let (_tmp, st, idx, _raw_dir) = setup_env();
    assert_eq!(ontology::CLASSES.len(), 6);
    assert_eq!(ontology::PREDICATES.len(), 6);
    assert_eq!(ontology::infer_class("projects/Bridge"), Some("Project"));
    assert_eq!(ontology::infer_class("concepts/Security"), Some("Rule"));
    assert_eq!(ontology::infer_class("misc/Note"), None);

    let rel = Relation {
        predicate: "caused_by".into(),
        target: "concepts/MemoryLimit".into(),
    };
    st.record(
        "projects/Bridge",
        "브리지 프로세스가 메모리 부족으로 종료됨",
        "logcat",
        "",
        Some(&rel),
    )
    .unwrap();

    // Before target page exists, edge status should be "missing"
    idx.rebuild(&st).unwrap();
    let edges_before = idx.edges(&st, "projects/Bridge").unwrap();
    assert_eq!(edges_before.len(), 1);
    assert_eq!(edges_before[0].status, "missing");
    assert_eq!(edges_before[0].predicate, "caused_by");

    // Create target page -> edge status refreshes to "active"
    st.record(
        "concepts/MemoryLimit",
        "Termux 환경에서는 2GB 제한을 고려해야 한다",
        "doc",
        "",
        None,
    )
    .unwrap();
    let edges_after = idx.edges(&st, "projects/Bridge").unwrap();
    assert_eq!(edges_after.len(), 1);
    assert_eq!(edges_after[0].status, "active");
    assert_eq!(edges_after[0].dst_page, "concepts/MemoryLimit");

    // FTS5 trigram search (3+ chars)
    let fts_hits = idx.search(&st, "프로세스", 10).unwrap();
    assert_eq!(fts_hits.len(), 1);
    assert_eq!(fts_hits[0].page, "projects/Bridge");

    // Korean particle 1-char trim fallback ("브리지를" -> "브리지")
    let particle_hits = idx.search(&st, "브리지를", 10).unwrap();
    assert_eq!(particle_hits.len(), 1);
    assert_eq!(particle_hits[0].page, "projects/Bridge");

    // Short <=2 char LIKE search
    let short_hits = idx.search(&st, "2G", 10).unwrap();
    assert_eq!(short_hits.len(), 1);
    assert_eq!(short_hits[0].page, "concepts/MemoryLimit");
}

#[test]
fn test_router_three_branches() {
    let (_tmp, st, idx, raw_dir) = setup_env();
    let rel = Relation {
        predicate: "depends_on".into(),
        target: "concepts/Auth".into(),
    };
    st.record(
        "projects/Gateway",
        "게이트웨이 서버는 포트 8080을 연다",
        "2026-12-10-gateway.md",
        "",
        Some(&rel),
    )
    .unwrap();
    st.record("concepts/Auth", "JWT 인증을 사용한다", "auth.md", "", None)
        .unwrap();
    idx.rebuild(&st).unwrap();

    // Put a raw note only searchable via RAG
    fs::write(
        raw_dir.join("2026-12-10-gateway.md"),
        "# Deploy\n특수한 카나리 롤아웃 절차는 5% 트래픽부터 시작한다.\n",
    )
    .unwrap();

    // 1. WIKI_ONLY (exact match on wiki)
    let r1 = router::routed_search(&st, &idx, Some(&raw_dir), "8080", 10, "auto");
    assert_eq!(r1.route, router::ROUTE_WIKI_ONLY);
    assert!(r1.text.contains("[경로: WIKI_ONLY]"));
    assert_eq!(r1.hits.len(), 1);

    // 2. ONTOLOGY_WIKI (ontology keyword + existing edge)
    let r2 = router::routed_search(&st, &idx, Some(&raw_dir), "Gateway 의존 관계", 10, "auto");
    assert_eq!(r2.route, router::ROUTE_ONTOLOGY_WIKI);
    assert!(r2.text.contains("[경로: ONTOLOGY_WIKI]"));
    assert!(!r2.edges.is_empty());
    assert!(r2.text.contains("projects/Gateway --depends_on--> concepts/Auth"));

    // 3. WIKI_THEN_RAG (0 exact wiki hits -> falls back to raw/ Scoped RAG)
    let r3 = router::routed_search(&st, &idx, Some(&raw_dir), "카나리 롤아웃", 10, "auto");
    assert_eq!(r3.route, router::ROUTE_WIKI_THEN_RAG);
    assert!(r3.text.contains("[경로: WIKI_THEN_RAG]"));
    assert!(!r3.raw_hits.is_empty());
    assert!(r3.text.contains("원문(raw): 2026-12-10-gateway.md"));

    // Explicit modes override auto
    assert_eq!(router::route(&st, &idx, "anything", "wiki"), router::ROUTE_WIKI_ONLY);
    assert_eq!(
        router::route(&st, &idx, "anything", "ontology"),
        router::ROUTE_ONTOLOGY_WIKI
    );
    assert_eq!(
        router::route(&st, &idx, "8080", "rag"),
        router::ROUTE_WIKI_THEN_RAG
    );
}

#[test]
fn router_matches_phone_search_rules() {
    let (_tmp, st, idx, raw_dir) = setup_env();
    st.record("projects/Gateway", "위키 서버는 포트 8080을 연다", "a.md", "", None)
        .unwrap();
    st.write_page("concepts/본문", "# concepts/본문\n\n자판높이 설명은 본문에만 있다.", false, "")
        .unwrap();
    fs::write(
        raw_dir.join("gateway-notes.md"),
        format!("# Notes\n{} 카나리배포 절차를 적는다.\n", "앞글 ".repeat(120)),
    )
    .unwrap();
    let search = |q: &str| router::routed_search(&st, &idx, Some(&raw_dir), q, 10, "auto");

    // 3글자 + 조사
    let r = search("위키를");
    assert!(r.hits.iter().any(|h| h.page == "projects/Gateway"), "{}", r.text);
    // 조사를 뗀 뒤 본문에서도 찾음
    let r = search("자판높이를");
    assert!(r.hits.iter().any(|h| h.page == "concepts/본문"), "{}", r.text);
    // 페이지 이름 + 원문에만 있는 낱말. 찾은 낱말이 240자 뒤에 있어도 보임
    let r = search("gateway 카나리배포");
    assert_eq!(r.route, router::ROUTE_WIKI_ONLY);
    assert!(r.raw_hits.iter().any(|h| h.snippet.contains("카나리배포")), "{}", r.text);
    // 모두 위키에 있는 낱말이면 원문을 찾지 않음
    assert!(search("위키 8080").raw_hits.is_empty());
}

#[test]
fn ended_relations_are_not_shown_as_current() {
    let (_tmp, st, idx, raw_dir) = setup_env();
    st.record("concepts/Old", "옛 규칙", "s", "", None).unwrap();
    st.record("concepts/New", "새 규칙", "s", "", None).unwrap();
    let rel = |target: &str| Relation {
        predicate: "depends_on".into(),
        target: target.into(),
    };
    st.record("projects/App", "옛 규칙에 기댄다", "s", "", Some(&rel("concepts/Old")))
        .unwrap();
    st.record("projects/App", "새 규칙에 기댄다", "s", "f1", Some(&rel("concepts/New")))
        .unwrap();
    let r = router::routed_search(&st, &idx, Some(&raw_dir), "App 의존 관계", 10, "ontology");
    let line = r.text.lines().find(|l| l.starts_with("관계: ")).unwrap();
    assert!(line.contains("projects/App --depends_on--> concepts/New"), "{}", line);
    assert!(!line.contains("concepts/Old"), "{}", line);
    assert!(r.edges.iter().any(|e| e.status == "ended"));
}

#[test]
fn every_program_shares_one_lock_and_no_fact_is_lost() {
    let tmp = TempDir::new().unwrap();
    let wiki_dir = tmp.path().join("wiki");
    let ctx = WikiContext::new(wiki_dir.clone(), tmp.path().join("db/index.db"), None);
    let gui = WikiStore::new(&wiki_dir, wiki_dir.join(".wiki.lock"));
    assert_eq!(ctx.store.lock_file, gui.lock_file);
    assert_eq!(WikiStore::default_lock_file(&wiki_dir), gui.lock_file);

    std::thread::scope(|s| {
        for (label, st) in [("mcp", ctx.store.clone()), ("gui", gui)] {
            s.spawn(move || {
                for i in 0..50 {
                    st.record("projects/Shared", &format!("{} 사실 {}", label, i), "시험", "", None)
                        .unwrap();
                }
            });
        }
    });
    let facts = store::parse_file_facts(&wiki_dir.join("projects/Shared.md")).unwrap();
    assert_eq!(facts.len(), 100);
    let ids: std::collections::HashSet<u64> = facts.iter().map(|f| f.id_num).collect();
    assert_eq!(ids.len(), 100);
}

#[test]
fn index_entries_go_into_their_section() {
    let (_tmp, st, _idx, _raw_dir) = setup_env();
    let index = st.wiki_dir.join("index.md");
    let record = |page: &str| {
        st.record(page, "사실", "시험", "", None).unwrap();
    };

    fs::write(
        &index,
        "# 목차\n\n## 프로젝트 (앱)\n- [[projects/Old]] — 옛 앱\n\n## 공통 개념·규칙\n- [[concepts/Old]] — 옛 규칙\n\n## 백업 원본\n- [[backup]] — 원본",
    )
    .unwrap();
    record("projects/New");
    record("concepts/New");
    record("메모");
    // 폰 store.py 의 _index_insert 에 같은 입력을 넣은 결과
    assert_eq!(
        fs::read_to_string(&index).unwrap(),
        "# 목차\n\n## 프로젝트 (앱)\n- [[projects/Old]] — 옛 앱\n- [[projects/New]] — 사실\n\n## 공통 개념·규칙\n- [[concepts/Old]] — 옛 규칙\n- [[concepts/New]] — 사실\n\n## 백업 원본\n- [[backup]] — 원본\n\n## 기타\n- [[메모]] — 사실\n"
    );

    fs::write(&index, "# Index\n").unwrap();
    record("concepts/Solo");
    assert_eq!(
        fs::read_to_string(&index).unwrap(),
        "# Index\n\n## 공통 개념\n- [[concepts/Solo]] — 사실\n"
    );
}

#[test]
fn non_utf8_page_is_readable_reported_and_never_overwritten() {
    let (_tmp, st, idx, _raw_dir) = setup_env();
    let path = st.wiki_dir.join("legacy.md");
    let mut bytes = b"# legacy\n\nport 8080 is used here\n".to_vec();
    bytes.extend_from_slice(b"\xc7\xd1\xb1\xdb\n"); // CP949 "한글"
    bytes.extend_from_slice("- [f1] gateway fact | 출처: src | 2026-12-01~\n".as_bytes());
    fs::write(&path, &bytes).unwrap();

    let text = st.read("legacy");
    assert!(text.starts_with("[경고] legacy.md 는 UTF-8 이 아닙니다"), "{}", text);
    assert!(text.contains("port 8080"));
    assert!(st.exact_hits("8080", 5).iter().any(|h| h.page == "legacy"));
    assert_eq!(idx.search(&st, "gateway", 5).unwrap().len(), 1);
    let report = lint::lint_wiki(&st, &idx).unwrap();
    assert!(report
        .issues
        .iter()
        .any(|i| i.kind == "bad_encoding" && i.page == "legacy"));

    assert!(st.write_page("legacy", "새 본문", false, "").is_err());
    assert!(st.write_page("legacy", "덧붙임", true, "").is_err());
    assert!(st.record("legacy", "사실", "시험", "", None).is_err());
    assert_eq!(fs::read(&path).unwrap(), bytes);
}

#[test]
fn test_raw_readonly_exclusion_and_redaction() {
    let (_tmp, st, idx, raw_dir) = setup_env();

    // Sensitive files that MUST be excluded
    fs::write(raw_dir.join(".env"), "API_KEY=supersecret123456\n").unwrap();
    fs::write(raw_dir.join("prod.key"), "PRIVATE KEY CONTENT\n").unwrap();
    fs::write(raw_dir.join("my_key_backup.txt"), "secret backup\n").unwrap();
    fs::write(raw_dir.join("oauth_token.json"), "{\"t\":\"abc\"}\n").unwrap();
    fs::create_dir_all(raw_dir.join(".hidden")).unwrap();
    fs::write(raw_dir.join(".hidden/note.md"), "hidden content\n").unwrap();
    fs::write(raw_dir.join("binary.bin"), "not allowed ext\n").unwrap();

    // Allowed file containing inline secrets that MUST be redacted
    let safe_path = raw_dir.join("session-notes.md");
    let orig_content = concat!(
        "# Setup\n",
        "GitHub: github_pat_1234567890ABCDEFGHIJKLMN\n",
        "OpenAI: sk-1234567890abcdef1234\n",
        "AWS: AKIAIOSFODNN7EXAMPLE\n",
        "Auth: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9\n",
        "Config: api_key=my_very_secret_key_999\n",
        "Normal fact: 배포 서버는 리눅스 x86_64 환경이다.\n"
    );
    fs::write(&safe_path, orig_content).unwrap();
    let mtime_before = fs::metadata(&safe_path).unwrap().modified().unwrap();

    let stats = raw::ingest_raw(&idx, Some(&raw_dir), true).unwrap();
    assert_eq!(stats.files, 1);
    assert!(stats.chunks >= 1);

    // Verify raw file was NEVER modified (read-only)
    assert_eq!(fs::read_to_string(&safe_path).unwrap(), orig_content);
    assert_eq!(
        fs::metadata(&safe_path).unwrap().modified().unwrap(),
        mtime_before
    );

    // Search raw: secrets must be redacted, normal text found
    let hits = scope::scoped_search("리눅스", &[], &st, &idx, Some(&raw_dir), 5).unwrap();
    assert_eq!(hits.len(), 1);
    let sn = &hits[0].snippet;
    assert!(sn.contains("[REDACTED]"));
    assert!(!sn.contains("github_pat_1234567890"));
    assert!(!sn.contains("sk-1234567890abcdef1234"));
    assert!(!sn.contains("AKIAIOSFODNN7EXAMPLE"));
    assert!(!sn.contains("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"));
    assert!(!sn.contains("my_very_secret_key_999"));

    // Excluded files must never appear
    let excluded_hits = scope::scoped_search("supersecret", &[], &st, &idx, Some(&raw_dir), 5).unwrap();
    assert!(excluded_hits.is_empty());
}

#[test]
fn test_mcp_stdio_jsonrpc_roundtrip() {
    let tmp = TempDir::new().unwrap();
    let wiki_dir = tmp.path().join("wiki");
    let raw_dir = tmp.path().join("raw");
    let db_path = tmp.path().join("index.db");
    fs::create_dir_all(&wiki_dir).unwrap();
    fs::create_dir_all(&raw_dir).unwrap();
    fs::write(
        raw_dir.join("deploy.md"),
        "# Linux\n리눅스 systemd 서비스로 상시 구동한다.\n",
    )
    .unwrap();

    let bin = env!("CARGO_BIN_EXE_mbta-wiki");
    let mut child = Command::new(bin)
        .arg("--wiki-dir")
        .arg(&wiki_dir)
        .arg("--db")
        .arg(&db_path)
        .arg("mcp")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .expect("spawn mbta-wiki mcp");

    let mut stdin = child.stdin.take().unwrap();
    let mut stdout = BufReader::new(child.stdout.take().unwrap());

    let send_and_recv = |stdin: &mut std::process::ChildStdin,
                         stdout: &mut BufReader<std::process::ChildStdout>,
                         req: Value|
     -> Value {
        writeln!(stdin, "{}", serde_json::to_string(&req).unwrap()).unwrap();
        stdin.flush().unwrap();
        let mut line = String::new();
        stdout.read_line(&mut line).unwrap();
        serde_json::from_str(&line).expect("valid JSON-RPC response")
    };

    // 1. initialize
    let init_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18"}}),
    );
    assert_eq!(init_resp["id"], 1);
    assert_eq!(init_resp["result"]["serverInfo"]["name"], "mbta-wiki");
    assert_eq!(init_resp["result"]["protocolVersion"], "2025-06-18");

    // 2. notifications/initialized (no response expected!)
    writeln!(
        stdin,
        "{}",
        json!({"jsonrpc": "2.0", "method": "notifications/initialized"})
    )
    .unwrap();
    stdin.flush().unwrap();

    // 3. tools/list
    let list_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({"jsonrpc": "2.0", "id": 2, "method": "tools/list"}),
    );
    assert_eq!(list_resp["id"], 2);
    let tools = list_resp["result"]["tools"].as_array().unwrap();
    let tool_names: Vec<&str> = tools
        .iter()
        .map(|t| t["name"].as_str().unwrap())
        .collect();
    for expected in [
        "wiki_search",
        "wiki_record",
        "wiki_page",
        "wiki_read",
        "wiki_write",
        "wiki_list",
        "wiki_edges",
        "wiki_raw",
        "wiki_lint",
        "wiki_rebuild",
    ] {
        assert!(tool_names.contains(&expected), "missing tool {}", expected);
    }

    // 4. tools/call: wiki_record
    let rec_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({
            "jsonrpc": "2.0",
            "id": 3,
            "method": "tools/call",
            "params": {
                "name": "wiki_record",
                "arguments": {
                    "page": "projects/LinuxPort",
                    "fact": "독립 Rust 바이너리로 포팅 완료",
                    "source": "mbta-wiki-rs",
                    "relation": {"predicate": "part_of", "target": "projects/MbtA"}
                }
            }
        }),
    );
    assert!(rec_resp["result"]["isError"].is_null());
    assert!(rec_resp["result"]["content"][0]["text"]
        .as_str()
        .unwrap()
        .contains("projects/LinuxPort 에 f1 기록"));

    // 5. tools/call: wiki_list
    let wlist_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({"jsonrpc": "2.0", "id": 4, "method": "tools/call", "params": {"name": "wiki_list", "arguments": {}}}),
    );
    assert!(wlist_resp["result"]["content"][0]["text"]
        .as_str()
        .unwrap()
        .contains("projects/LinuxPort [Project]"));

    // 6. tools/call: wiki_page
    let page_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({"jsonrpc": "2.0", "id": 5, "method": "tools/call", "params": {"name": "wiki_page", "arguments": {"name": "projects/LinuxPort"}}}),
    );
    assert!(page_resp["result"]["content"][0]["text"]
        .as_str()
        .unwrap()
        .contains("관계: part_of -> projects/MbtA"));

    // 7. tools/call: wiki_edges
    let edges_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({"jsonrpc": "2.0", "id": 6, "method": "tools/call", "params": {"name": "wiki_edges", "arguments": {"page": "projects/LinuxPort"}}}),
    );
    assert!(edges_resp["result"]["content"][0]["text"]
        .as_str()
        .unwrap()
        .contains("--part_of--> projects/MbtA"));

    // 8. tools/call: wiki_search
    let search_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({"jsonrpc": "2.0", "id": 7, "method": "tools/call", "params": {"name": "wiki_search", "arguments": {"query": "Rust", "mode": "auto", "limit": 5}}}),
    );
    let stext = search_resp["result"]["content"][0]["text"].as_str().unwrap();
    assert!(stext.contains("projects/LinuxPort"));
    assert!(stext.contains("[경로: WIKI_ONLY]"));

    // 9. tools/call: wiki_raw
    let raw_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({"jsonrpc": "2.0", "id": 8, "method": "tools/call", "params": {"name": "wiki_raw", "arguments": {"query": "systemd", "limit": 5}}}),
    );
    assert!(raw_resp["result"]["content"][0]["text"]
        .as_str()
        .unwrap()
        .contains("deploy.md"));

    // 10. tools/call: wiki_write (overwrite + append) & wiki_read
    let write_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({
            "jsonrpc": "2.0",
            "id": 9,
            "method": "tools/call",
            "params": {
                "name": "wiki_write",
                "arguments": {
                    "page": "concepts/LinuxGuide",
                    "content": "# concepts/LinuxGuide\n\nXDG 표준 경로를 사용한다. [[projects/LinuxPort]]",
                    "mode": "overwrite",
                    "summary": "리눅스 XDG 가이드"
                }
            }
        }),
    );
    assert!(write_resp["result"]["isError"].is_null());
    assert!(write_resp["result"]["content"][0]["text"]
        .as_str()
        .unwrap()
        .contains("concepts/LinuxGuide 페이지 저장 완료"));

    let append_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({
            "jsonrpc": "2.0",
            "id": 10,
            "method": "tools/call",
            "params": {
                "name": "wiki_write",
                "arguments": {
                    "page": "concepts/LinuxGuide",
                    "content": "\n- 추가 메모: MBTA_VAULT_DIR 지원",
                    "mode": "append"
                }
            }
        }),
    );
    assert!(append_resp["result"]["isError"].is_null());

    let read_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({
            "jsonrpc": "2.0",
            "id": 11,
            "method": "tools/call",
            "params": {
                "name": "wiki_read",
                "arguments": {"page": "concepts/LinuxGuide"}
            }
        }),
    );
    let read_text = read_resp["result"]["content"][0]["text"].as_str().unwrap();
    assert!(read_text.contains("XDG 표준 경로"));
    assert!(read_text.contains("MBTA_VAULT_DIR 지원"));

    // 11. tools/call: wiki_lint
    let lint_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({"jsonrpc": "2.0", "id": 12, "method": "tools/call", "params": {"name": "wiki_lint", "arguments": {}}}),
    );
    assert!(lint_resp["result"]["isError"].is_null());
    let lint_text = lint_resp["result"]["content"][0]["text"].as_str().unwrap();
    assert!(lint_text.contains("위키 점검 완료"));
    assert!(lint_text.contains("missing_edge")); // projects/MbtA does not exist

    // 12. tools/call: wiki_rebuild
    let rebuild_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({"jsonrpc": "2.0", "id": 13, "method": "tools/call", "params": {"name": "wiki_rebuild", "arguments": {}}}),
    );
    assert!(rebuild_resp["result"]["content"][0]["text"]
        .as_str()
        .unwrap()
        .contains("인덱스 재구축 완료"));

    // 13. Unknown method -> -32601
    let err_resp = send_and_recv(
        &mut stdin,
        &mut stdout,
        json!({"jsonrpc": "2.0", "id": 14, "method": "no/such"}),
    );
    assert_eq!(err_resp["error"]["code"], -32601);

    drop(stdin);
    let status = child.wait().unwrap();
    assert!(status.success());
}

#[test]
fn test_write_page_and_ended_edge_status() {
    let (_tmp, st, idx, _raw_dir) = setup_env();
    fs::write(st.wiki_dir.join("index.md"), "# Index\n").unwrap();
    fs::write(st.wiki_dir.join("log.md"), "# Log\n").unwrap();

    // Write page and append
    let w1 = st
        .write_page("concepts/Xdg", "# concepts/Xdg\n\n초기 본문", false, "XDG 설명")
        .unwrap();
    assert!(w1.contains("concepts/Xdg 페이지 저장 완료"));
    let w2 = st
        .write_page("concepts/Xdg", "\n추가 단락", true, "")
        .unwrap();
    assert!(w2.contains("concepts/Xdg 페이지 추가 완료"));

    let full = st.read("concepts/Xdg");
    assert!(full.contains("초기 본문"));
    assert!(full.contains("추가 단락"));
    assert!(fs::read_to_string(st.wiki_dir.join("index.md"))
        .unwrap()
        .contains("[[concepts/Xdg]]"));
    assert!(fs::read_to_string(st.wiki_dir.join("log.md"))
        .unwrap()
        .contains("write | `concepts/Xdg.md`"));

    // Record fact with ontology edge, then supersede using uppercase "F1"
    let rel = Relation {
        predicate: "depends_on".into(),
        target: "concepts/Xdg".into(),
    };
    st.record("projects/App", "구 버전 의존", "src/a.rs", "", Some(&rel))
        .unwrap();
    st.record("projects/App", "신 버전 독립", "src/b.rs", "F1", None)
        .unwrap();

    idx.rebuild(&st).unwrap();
    let edges = idx.edges(&st, "projects/App").unwrap();
    assert_eq!(edges.len(), 1);
    assert_eq!(edges[0].status, "ended");
}

#[test]
fn test_lint_detects_all_issue_kinds() {
    let (_tmp, st, idx, _raw_dir) = setup_env();

    // index.md only links projects/Alpha
    fs::write(st.wiki_dir.join("index.md"), "# Index\n- [[projects/Alpha]]\n").unwrap();

    // projects/Alpha: duplicate f1, broken replace -> f99, broken link, missing ontology edge
    fs::create_dir_all(st.wiki_dir.join("projects")).unwrap();
    fs::write(
        st.wiki_dir.join("projects/Alpha.md"),
        concat!(
            "# projects/Alpha\n\n",
            "- [f1] 첫 사실 [[NoSuchPage]] | 출처: src | 2026-12-01~ | 관계: depends_on -> [[MissingTarget]]\n",
            "- [f1] 중복 아이디 | 출처: src | 2026-12-02~2026-12-03 | 대체: f99\n"
        ),
    )
    .unwrap();

    // concepts/Orphan: unindexed + orphan + empty
    fs::create_dir_all(st.wiki_dir.join("concepts")).unwrap();
    fs::write(st.wiki_dir.join("concepts/Orphan.md"), "# concepts/Orphan\n").unwrap();

    let report = lint::lint_wiki(&st, &idx).unwrap();
    assert_eq!(report.pages_checked, 3);
    assert_eq!(report.facts_checked, 2);
    assert_eq!(report.active_facts, 1);
    assert_eq!(report.ended_facts, 1);

    let kinds: Vec<&str> = report.issues.iter().map(|i| i.kind.as_str()).collect();
    assert!(kinds.contains(&"duplicate_fact_id"));
    assert!(kinds.contains(&"broken_replace"));
    assert!(kinds.contains(&"broken_link"));
    assert!(kinds.contains(&"missing_edge"));
    assert!(kinds.contains(&"unindexed_page"));
    assert!(kinds.contains(&"orphan_page"));
    assert!(kinds.contains(&"empty_page"));
    assert_eq!(report.error_count(), 1);
    assert!(report.issues[0].severity == LintSeverity::Error);

    let text = report.format_text();
    assert!(text.contains("위키 점검 완료"));
    assert!(text.contains("[ERROR] (duplicate_fact_id)"));
}

#[test]
fn test_cli_linux_xdg_and_vault_env() {
    let tmp = TempDir::new().unwrap();
    let xdg_data = tmp.path().join("xdg-data");
    let xdg_config = tmp.path().join("xdg-config");
    let bin = env!("CARGO_BIN_EXE_mbta-wiki");

    // 1. Pure XDG fallback (no --wiki-dir, no MBTA_WIKI_DIR, no MBTA_VAULT_DIR)
    let out_w = Command::new(bin)
        .env_remove("MBTA_WIKI_DIR")
        .env_remove("MBTA_VAULT_DIR")
        .env_remove("MBTA_WIKI_DB")
        .env_remove("MBTA_RAW_DIR")
        .env("XDG_DATA_HOME", &xdg_data)
        .env("XDG_CONFIG_HOME", &xdg_config)
        .args([
            "write",
            "--page",
            "projects/XdgTest",
            "--content",
            "# projects/XdgTest\n\n리눅스 XDG 기본 경로 테스트",
        ])
        .output()
        .unwrap();
    assert!(
        out_w.status.success(),
        "stderr: {}",
        String::from_utf8_lossy(&out_w.stderr)
    );
    assert!(xdg_data.join("mbta-wiki/wiki/projects/XdgTest.md").is_file());

    // 2. MBTA_VAULT_DIR env + read alias + lint --json
    let vault = tmp.path().join("vault");
    fs::create_dir_all(vault.join("wiki")).unwrap();
    let out_rec = Command::new(bin)
        .env_remove("MBTA_WIKI_DIR")
        .env_remove("MBTA_WIKI_DB")
        .env_remove("MBTA_RAW_DIR")
        .env("MBTA_VAULT_DIR", &vault)
        .env("XDG_CONFIG_HOME", &xdg_config)
        .args([
            "record",
            "--page",
            "projects/VaultApp",
            "--fact",
            "볼트 환경변수 연동 확인",
            "--source",
            "cli-test",
        ])
        .output()
        .unwrap();
    assert!(out_rec.status.success());
    assert!(vault.join("wiki/projects/VaultApp.md").is_file());

    let out_read = Command::new(bin)
        .env_remove("MBTA_WIKI_DIR")
        .env_remove("MBTA_WIKI_DB")
        .env_remove("MBTA_RAW_DIR")
        .env("MBTA_VAULT_DIR", &vault)
        .env("XDG_CONFIG_HOME", &xdg_config)
        .args(["read", "projects/VaultApp"])
        .output()
        .unwrap();
    assert!(out_read.status.success());
    assert!(String::from_utf8_lossy(&out_read.stdout).contains("볼트 환경변수 연동 확인"));

    let out_lint = Command::new(bin)
        .env_remove("MBTA_WIKI_DIR")
        .env_remove("MBTA_WIKI_DB")
        .env_remove("MBTA_RAW_DIR")
        .env("MBTA_VAULT_DIR", &vault)
        .env("XDG_CONFIG_HOME", &xdg_config)
        .args(["lint", "--json"])
        .output()
        .unwrap();
    assert!(out_lint.status.success());
    let lint_json: Value = serde_json::from_slice(&out_lint.stdout).unwrap();
    assert_eq!(lint_json["pages_checked"], 1);
    assert_eq!(lint_json["facts_checked"], 1);
}
