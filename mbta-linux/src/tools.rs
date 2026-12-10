//! 4순위 도구: Git diff·커밋·푸시·CI, 사용 한도, 전역 지침·스킬, 파일 참조, 업데이트 확인, 알림.
//! 안드로이드는 브리지(scripts/mbta-bridge.py)가 하던 일을 리눅스에서는 앱이 직접 한다.
use regex::Regex;
use serde_json::Value;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

// ───────── Git ─────────

#[derive(Debug, Clone, Default)]
pub struct GitPanel {
    pub is_git: bool,
    pub branch: String,
    pub files: Vec<String>,
    pub diff: String,
    pub ci: String,
    pub error: String,
}

fn git(dir: &str, args: &[&str]) -> Option<std::process::Output> {
    Command::new("git").arg("-C").arg(dir).args(args).output().ok()
}

/// 브랜치·변경 파일·diff(3만 자)·최근 CI 한 건 (gh 가 없으면 CI 는 비움)
pub fn git_panel(dir: &str) -> GitPanel {
    let mut p = GitPanel::default();
    if dir.trim().is_empty() || !Path::new(dir).is_dir() {
        p.error = format!("디렉토리를 찾을 수 없습니다: {}", dir);
        return p;
    }
    match git(dir, &["rev-parse", "--abbrev-ref", "HEAD"]) {
        Some(o) if o.status.success() => p.branch = String::from_utf8_lossy(&o.stdout).trim().to_string(),
        Some(_) => {
            p.error = "Git 저장소가 아닙니다.".into();
            return p;
        }
        None => {
            p.error = "git 을 실행할 수 없습니다.".into();
            return p;
        }
    }
    p.is_git = true;
    if let Some(o) = git(dir, &["status", "--short"]) {
        p.files = String::from_utf8_lossy(&o.stdout).lines().filter(|l| !l.trim().is_empty()).map(String::from).collect();
    }
    if let Some(o) = git(dir, &["diff"]) {
        p.diff = String::from_utf8_lossy(&o.stdout).chars().take(30000).collect();
    }
    if let Ok(o) = Command::new("gh")
        .args(["run", "list", "--limit", "1", "--json", "status,conclusion,displayTitle"])
        .current_dir(dir)
        .env_remove("GITHUB_TOKEN")
        .output()
    {
        if o.status.success() {
            p.ci = parse_ci(&String::from_utf8_lossy(&o.stdout));
        }
    }
    p
}

pub fn parse_ci(json: &str) -> String {
    let Ok(Value::Array(runs)) = serde_json::from_str::<Value>(json) else { return String::new() };
    let Some(r) = runs.first() else { return String::new() };
    let s = |k: &str| r.get(k).and_then(|v| v.as_str()).unwrap_or("").to_string();
    let st = if s("conclusion").is_empty() { s("status") } else { s("conclusion") };
    format!("{}: {}", st, s("displayTitle"))
}

/// git add -A && git commit
pub fn git_commit(dir: &str, message: &str) -> (bool, String) {
    let msg = if message.trim().is_empty() { "chore: update via MbtA" } else { message.trim() };
    let add = git(dir, &["add", "-A"]);
    let Some(c) = git(dir, &["commit", "-m", msg]) else { return (false, "git 을 실행할 수 없습니다.".into()) };
    let ok = add.map(|a| a.status.success()).unwrap_or(false) && c.status.success();
    (ok, format!("{}{}", String::from_utf8_lossy(&c.stdout), String::from_utf8_lossy(&c.stderr)).trim().to_string())
}

pub fn git_push(dir: &str) -> (bool, String) {
    match Command::new("git").arg("-C").arg(dir).arg("push").env_remove("GITHUB_TOKEN").output() {
        Ok(o) => (o.status.success(), format!("{}{}", String::from_utf8_lossy(&o.stdout), String::from_utf8_lossy(&o.stderr)).trim().to_string()),
        Err(e) => (false, e.to_string()),
    }
}

pub fn diff_feedback_prompt(feedback: &str, diff: &str) -> String {
    format!(
        "아래 Git Diff를 검토하고 피드백을 반영해줘.\n\n[피드백]\n{}\n\n```diff\n{}\n```",
        feedback.trim(),
        diff.chars().take(6000).collect::<String>()
    )
}

// ───────── 사용 한도 ─────────

#[derive(Debug, Clone, Default, PartialEq)]
pub struct Quota {
    /// 남은 비율 (100 - 사용률)
    pub five_left: Option<u8>,
    pub week_left: Option<u8>,
    pub five_reset_ms: i64,
    pub week_reset_ms: i64,
    pub error: String,
}

impl Quota {
    pub fn label(&self) -> String {
        let mut parts = Vec::new();
        if let Some(v) = self.five_left {
            parts.push(format!("5시간 {}%", v));
        }
        if let Some(v) = self.week_left {
            parts.push(format!("주간 {}%", v));
        }
        parts.join(" · ")
    }
}

fn iso_ms(v: Option<&Value>) -> i64 {
    v.and_then(|x| x.as_str())
        .and_then(|s| chrono::DateTime::parse_from_rfc3339(s).ok())
        .map(|d| d.timestamp_millis())
        .unwrap_or(0)
}

/// Claude 구독 사용량 API 응답 → 남은 비율·초기화 시각
pub fn parse_quota(json: &str) -> Quota {
    let Ok(v) = serde_json::from_str::<Value>(json) else {
        return Quota { error: "응답을 읽지 못했습니다.".into(), ..Default::default() };
    };
    if let Some(e) = v.get("error") {
        let msg = e.get("message").and_then(|m| m.as_str()).map(String::from).unwrap_or_else(|| e.to_string());
        return Quota { error: msg, ..Default::default() };
    }
    let left = |k: &str| {
        v.get(k)
            .and_then(|o| o.get("utilization"))
            .and_then(|u| u.as_f64())
            .map(|u| (100.0 - u).round().clamp(0.0, 100.0) as u8)
    };
    Quota {
        five_left: left("five_hour"),
        week_left: left("seven_day"),
        five_reset_ms: iso_ms(v.get("five_hour").and_then(|o| o.get("resets_at"))),
        week_reset_ms: iso_ms(v.get("seven_day").and_then(|o| o.get("resets_at"))),
        error: String::new(),
    }
}

/// ~/.claude/.credentials.json 의 로그인 토큰으로 사용량을 읽는다 (토큰은 명령줄에 싣지 않고 표준입력으로 넘김)
pub fn fetch_quota(home: &Path) -> Quota {
    let err = |e: &str| Quota { error: e.to_string(), ..Default::default() };
    let Ok(raw) = std::fs::read_to_string(home.join(".claude/.credentials.json")) else {
        return err("Claude 로그인 정보가 없습니다(~/.claude/.credentials.json).");
    };
    let Ok(creds) = serde_json::from_str::<Value>(&raw) else { return err("로그인 정보를 읽지 못했습니다.") };
    let tok = creds
        .get("claudeAiOauth")
        .and_then(|o| o.get("accessToken"))
        .or_else(|| creds.get("accessToken"))
        .and_then(|t| t.as_str())
        .unwrap_or("");
    if tok.is_empty() {
        return err("로그인 토큰이 없습니다.");
    }
    let child = Command::new("curl")
        .args(["-s", "-m", "10", "-H", "@-", "-H", "anthropic-beta: oauth-2025-04-20", "https://api.anthropic.com/api/oauth/usage"])
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn();
    let Ok(mut child) = child else { return err("curl 을 실행할 수 없습니다.") };
    if let Some(mut si) = child.stdin.take() {
        let _ = writeln!(si, "Authorization: Bearer {}", tok);
    }
    match child.wait_with_output() {
        Ok(o) if o.status.success() => parse_quota(&String::from_utf8_lossy(&o.stdout)),
        _ => err("사용량을 불러오지 못했습니다(네트워크)."),
    }
}

/// "2시간 15분 후 · 17:30" (모르면 빈 글)
pub fn format_reset(reset_ms: i64, now_ms: i64) -> String {
    use chrono::TimeZone;
    if reset_ms <= 0 {
        return String::new();
    }
    if reset_ms <= now_ms {
        return "곧 초기화".into();
    }
    let total_min = (reset_ms - now_ms) / 60_000;
    let (d, h, m) = (total_min / 1440, (total_min % 1440) / 60, total_min % 60);
    let left = if d > 0 {
        if h > 0 { format!("{}일 {}시간", d, h) } else { format!("{}일", d) }
    } else if h > 0 {
        if m > 0 { format!("{}시간 {}분", h, m) } else { format!("{}시간", h) }
    } else {
        format!("{}분", m)
    };
    let fmt = if reset_ms - now_ms >= 20 * 3_600_000 { "%-m/%-d %H:%M" } else { "%H:%M" };
    let clock = chrono::Local.timestamp_millis_opt(reset_ms).single().map(|t| t.format(fmt).to_string()).unwrap_or_default();
    format!("{} 후 · {}", left, clock)
}

// ───────── 전역 지침 ─────────

const GEMINI_FRONT: &str = "---\ntrigger: always_on\ndescription: 전역 작업 규칙 (CLAUDE.md·GEMINI.md 통합)\n---\n\n";

fn strip_front(text: &str) -> &str {
    if let Some(rest) = text.strip_prefix("---\n").or_else(|| text.strip_prefix("---\r\n")) {
        if let Some(end) = rest.find("\n---") {
            let after = &rest[end + 4..];
            return after.trim_start_matches(['\r', '\n']);
        }
    }
    text
}

fn rule_paths(home: &Path) -> (PathBuf, PathBuf) {
    (home.join(".claude/CLAUDE.md"), home.join(".gemini/GEMINI.md"))
}

/// CLAUDE.md·GEMINI.md 중 최근에 고친 쪽 → (본문, 읽은 파일)
pub fn read_global_rules(home: &Path) -> (String, String) {
    let (c, g) = rule_paths(home);
    let newest = [c, g]
        .into_iter()
        .filter(|p| p.is_file())
        .max_by_key(|p| std::fs::metadata(p).and_then(|m| m.modified()).ok());
    match newest {
        Some(p) => (
            strip_front(&std::fs::read_to_string(&p).unwrap_or_default()).trim().to_string(),
            p.to_string_lossy().to_string(),
        ),
        None => (String::new(), String::new()),
    }
}

/// CLAUDE.md 에 저장. GEMINI.md 는 ~/.gemini 가 있을 때만 같은 본문으로 맞춤
pub fn write_global_rules(home: &Path, body: &str) -> Result<Vec<String>, String> {
    let body = strip_front(body).trim();
    let (c, g) = rule_paths(home);
    let mut written = Vec::new();
    std::fs::create_dir_all(c.parent().unwrap()).map_err(|e| e.to_string())?;
    std::fs::write(&c, if body.is_empty() { String::new() } else { format!("{}\n", body) }).map_err(|e| e.to_string())?;
    written.push(c.to_string_lossy().to_string());
    if g.parent().map(|d| d.is_dir()).unwrap_or(false) {
        std::fs::write(&g, if body.is_empty() { String::new() } else { format!("{}{}\n", GEMINI_FRONT, body) }).map_err(|e| e.to_string())?;
        written.push(g.to_string_lossy().to_string());
    }
    Ok(written)
}

// ───────── 스킬 ─────────

#[derive(Debug, Clone, Default, PartialEq)]
pub struct Skill {
    pub name: String,
    pub description: String,
    pub content: String,
}

fn skill_dirs(home: &Path) -> (PathBuf, PathBuf) {
    (home.join(".claude/skills"), home.join(".gemini/config/skills"))
}

pub fn sanitize_skill_name(raw: &str) -> String {
    let s = raw.trim().trim_start_matches('/');
    if s.is_empty() || s.contains("..") || s.contains('/') || s.contains('\\') {
        return String::new();
    }
    let re = Regex::new(r"[^a-zA-Z0-9가-힣_-]+").unwrap();
    let s = re.replace_all(s, "-").trim_matches('-').to_string();
    if [".trash", "synced"].contains(&s.as_str()) { String::new() } else { s }
}

fn front_description(text: &str) -> String {
    let Some(rest) = text.strip_prefix("---") else { return String::new() };
    let head = rest.split("\n---").next().unwrap_or("");
    head.lines()
        .find_map(|l| l.trim().strip_prefix("description:"))
        .map(|d| {
            let d = d.trim();
            for q in ['"', '\''] {
                if d.len() >= 2 && d.starts_with(q) && d.ends_with(q) {
                    return d[1..d.len() - 1].to_string();
                }
            }
            d.to_string()
        })
        .unwrap_or_default()
}

/// ~/.claude/skills 원본 + ~/.gemini/config/skills 링크 (이름 중복 제거, 이름순)
pub fn list_skills(home: &Path) -> Vec<Skill> {
    let (p, l) = skill_dirs(home);
    let mut out: Vec<Skill> = Vec::new();
    for base in [p, l] {
        let Ok(rd) = std::fs::read_dir(&base) else { continue };
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().to_string();
            if name.starts_with('.') || name == "synced" || out.iter().any(|s| s.name == name) {
                continue;
            }
            let Ok(content) = std::fs::read_to_string(e.path().join("SKILL.md")) else { continue };
            out.push(Skill { description: front_description(&content), name, content });
        }
    }
    out.sort_by(|a, b| a.name.cmp(&b.name));
    out
}

/// ~/.claude/skills/<이름>/SKILL.md 저장 (머리말 없으면 붙임). ~/.gemini 가 있으면 링크도 건다
pub fn save_skill(home: &Path, name: &str, description: &str, content: &str) -> Result<String, String> {
    let safe = sanitize_skill_name(name);
    if safe.is_empty() {
        return Err("스킬 이름이 올바르지 않습니다 (영문·숫자·한글·-·_)".into());
    }
    let (p, l) = skill_dirs(home);
    let mut body = content.trim().to_string();
    if !body.starts_with("---") {
        let desc = description.replace('"', "'").replace('\n', " ");
        body = format!("---\nname: {}\ndescription: \"{}\"\n---\n\n{}", safe, desc.trim(), body);
    }
    let dir = p.join(&safe);
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    std::fs::write(dir.join("SKILL.md"), format!("{}\n", body)).map_err(|e| e.to_string())?;
    if home.join(".gemini").is_dir() {
        let _ = std::fs::create_dir_all(&l);
        let link = l.join(&safe);
        if std::fs::symlink_metadata(&link).is_err() {
            #[cfg(unix)]
            let _ = std::os::unix::fs::symlink(&dir, &link);
        }
    }
    Ok(safe)
}

/// 스킬을 지우지 않고 ~/.trash 로 옮김. 링크는 끊기만 함
pub fn trash_skill(home: &Path, name: &str) -> Result<String, String> {
    let safe = sanitize_skill_name(name);
    if safe.is_empty() {
        return Err("스킬 이름이 올바르지 않습니다".into());
    }
    let (p, l) = skill_dirs(home);
    let trash = home.join(".trash");
    std::fs::create_dir_all(&trash).map_err(|e| e.to_string())?;
    let ts = chrono::Local::now().format("%Y%m%d_%H%M%S");
    let mut moved = false;
    let link = l.join(&safe);
    if let Ok(m) = std::fs::symlink_metadata(&link) {
        if m.file_type().is_symlink() {
            std::fs::remove_file(&link).map_err(|e| e.to_string())?;
        } else {
            std::fs::rename(&link, trash.join(format!("skill-gemini-{}-{}", safe, ts))).map_err(|e| e.to_string())?;
        }
        moved = true;
    }
    let src = p.join(&safe);
    if std::fs::symlink_metadata(&src).is_ok() {
        let dest = trash.join(format!("skill-{}-{}", safe, ts));
        std::fs::rename(&src, &dest).map_err(|e| e.to_string())?;
        moved = true;
        return Ok(dest.to_string_lossy().to_string());
    }
    if moved { Ok(String::new()) } else { Err("스킬을 찾을 수 없습니다".into()) }
}

// ───────── 파일 참조 ─────────

#[derive(Debug, Clone, PartialEq)]
pub struct FileRef {
    pub name: String,
    pub url: Option<String>,
    pub path: Option<String>,
}

const FILE_EXTS: &str = "apk|zip|pdf|png|jpe?g|gif|webp|mp4|mp3|csv|xlsx?|docx?|pptx?|tar|gz|7z|html?|txt|md|json|log|appimage|deb";

fn is_localhost(url: &str) -> bool {
    let u = url.to_ascii_lowercase();
    u.starts_with("http://127.0.0.1:") || u.starts_with("http://localhost:")
}

/// 답변에서 열거나 내려받을 파일(링크·로컬 경로)을 최대 6개 찾는다.
/// 같은 파일이 ~ 경로·절대 경로·localhost 주소로 겹치면 하나만 (안드로이드 test177)
pub fn extract_file_refs(text: &str, home: &str) -> Vec<FileRef> {
    if text.trim().is_empty() {
        return Vec::new();
    }
    let fence = Regex::new(r"(?s)```.*?```").unwrap();
    let no_code = fence.replace_all(text, " ");
    let ext_end = Regex::new(&format!(r"(?i)\.(?:{})$", FILE_EXTS)).unwrap();
    let md_link = Regex::new(r"\[([^\]\n]+)\]\((https?://[^)\s]+)\)").unwrap();
    let file_link = Regex::new(r"\[([^\]\n]+)\]\(file://(/[^)\s]+)\)").unwrap();
    let plain_url = Regex::new(&format!(r#"(?i)https?://[^\s)\]>"']+?\.(?:{})(?:\?[^\s)\]>"']*)?(?:[\s)\]>"',;]|$)"#, FILE_EXTS)).unwrap();
    let local = Regex::new(&format!(r"(?im)(?:^|[\s(`'\x22])((?:~|/)(?:/?[\w.\-가-힣()+]+)+\.(?:{}))\b", FILE_EXTS)).unwrap();

    let mut out: Vec<(String, FileRef)> = Vec::new();
    let mut local_names: Vec<String> = Vec::new();
    let mut localhost_names: Vec<String> = Vec::new();
    let canon = |p: &str| -> String {
        let p = p.trim();
        match p.strip_prefix("~/") {
            Some(rest) => format!("{}/{}", home.trim_end_matches('/'), rest),
            None => p.to_string(),
        }
    };
    let add_local = |path: &str, out: &mut Vec<(String, FileRef)>, local_names: &mut Vec<String>, localhost_names: &Vec<String>| {
        let c = canon(path);
        let name = c.rsplit('/').next().unwrap_or(&c).to_string();
        let key = name.to_lowercase();
        if localhost_names.contains(&key) {
            return;
        }
        let k = format!("path:{}", c);
        if !out.iter().any(|(x, _)| x == &k) {
            out.push((k, FileRef { name, url: None, path: Some(c) }));
            local_names.push(key);
        }
    };
    let add_url = |url: &str, label: &str, out: &mut Vec<(String, FileRef)>, local_names: &Vec<String>, localhost_names: &mut Vec<String>| {
        let last = url.split('?').next().unwrap_or(url).rsplit('/').next().unwrap_or("").to_string();
        let key = last.to_lowercase();
        if is_localhost(url) && local_names.contains(&key) {
            return;
        }
        let k = format!("url:{}", url);
        if !out.iter().any(|(x, _)| x == &k) {
            out.push((k, FileRef { name: if label.is_empty() { last } else { label.to_string() }, url: Some(url.to_string()), path: None }));
            if is_localhost(url) {
                localhost_names.push(key);
            }
        }
    };
    // 리눅스에는 브리지 파일 서버가 없으므로 같은 파일이면 localhost 주소보다 로컬 경로를 남긴다
    for m in file_link.captures_iter(&no_code) {
        let p = m[2].replace("%20", " ");
        if ext_end.is_match(&p) {
            add_local(&p, &mut out, &mut local_names, &localhost_names);
        }
    }
    // 주소 안의 경로를 로컬 파일로 잡지 않게 주소 부분은 뺀다
    let urls_removed = Regex::new(r"[a-zA-Z]+://\S+").unwrap().replace_all(&no_code, " ");
    for m in local.captures_iter(&urls_removed) {
        add_local(&m[1], &mut out, &mut local_names, &localhost_names);
    }
    for m in md_link.captures_iter(&no_code) {
        let (label, url) = (m[1].trim_start_matches('📎').trim().to_string(), m[2].to_string());
        let base = url.split('?').next().unwrap_or(&url);
        if ext_end.is_match(base) || ext_end.is_match(&label) || url.contains("/download") || url.contains("/files/") {
            add_url(&url, &label, &mut out, &local_names, &mut localhost_names);
        }
    }
    for m in plain_url.find_iter(&no_code) {
        let u = m.as_str().trim_end_matches([' ', '\n', '\t', ')', ']', '>', '"', '\'', ',', ';']);
        add_url(u, "", &mut out, &local_names, &mut localhost_names);
    }
    out.into_iter().map(|(_, r)| r).take(6).collect()
}

/// 내려받을 위치: ~/Downloads (없으면 홈). 같은 이름이 있으면 (1), (2)… 를 붙여 덮어쓰지 않는다
pub fn download_target(dir: &Path, name: &str) -> PathBuf {
    let first = dir.join(name);
    if !first.exists() {
        return first;
    }
    let (stem, ext) = match name.rfind('.') {
        Some(i) if i > 0 => (&name[..i], &name[i..]),
        _ => (name, ""),
    };
    (1..).map(|n| dir.join(format!("{} ({}){}", stem, n, ext))).find(|p| !p.exists()).unwrap()
}

pub fn download(url: &str, dest: &Path) -> Result<(), String> {
    let o = Command::new("curl").args(["-sfL", "-m", "300", "-o"]).arg(dest).arg(url).output().map_err(|e| e.to_string())?;
    if o.status.success() { Ok(()) } else { Err(format!("내려받기 실패 (curl {})", o.status.code().unwrap_or(-1))) }
}

pub fn open_external(target: &str) {
    let _ = Command::new("xdg-open").arg(target).stdout(Stdio::null()).stderr(Stdio::null()).spawn();
}

// ───────── 업데이트 확인 ─────────

pub const RELEASE_API: &str = "https://api.github.com/repos/mbt030809-debug/bt-harness/releases/latest";

#[derive(Debug, Clone, PartialEq)]
pub struct Release {
    pub version: String,
    pub assets: Vec<(String, String)>,
}

pub fn parse_release(json: &str) -> Option<Release> {
    let v: Value = serde_json::from_str(json).ok()?;
    let tag = v.get("tag_name")?.as_str()?.trim_start_matches('v').to_string();
    let assets = v
        .get("assets")
        .and_then(|a| a.as_array())
        .map(|a| {
            a.iter()
                .filter_map(|x| Some((x.get("name")?.as_str()?.to_string(), x.get("browser_download_url")?.as_str()?.to_string())))
                .collect()
        })
        .unwrap_or_default();
    Some(Release { version: tag, assets })
}

fn ver_parts(v: &str) -> (Vec<u64>, bool) {
    let (num, pre) = match v.split_once('-') {
        Some((n, _)) => (n, true),
        None => (v, false),
    };
    (num.split('.').map(|x| x.parse().unwrap_or(0)).collect(), pre)
}

/// 숫자가 같으면 정식판이 -test 판보다 새 것 (안드로이드 VersionCompare 와 같음)
pub fn is_newer(latest: &str, current: &str) -> bool {
    let (a, ap) = ver_parts(latest);
    let (b, bp) = ver_parts(current);
    let n = a.len().max(b.len());
    for i in 0..n {
        let (x, y) = (a.get(i).copied().unwrap_or(0), b.get(i).copied().unwrap_or(0));
        if x != y {
            return x > y;
        }
    }
    !ap && bp
}

pub fn fetch_release() -> Result<Release, String> {
    let o = Command::new("curl")
        .args(["-s", "-m", "15", "-H", "Accept: application/vnd.github+json", RELEASE_API])
        .output()
        .map_err(|e| e.to_string())?;
    parse_release(&String::from_utf8_lossy(&o.stdout)).ok_or_else(|| "릴리즈 정보를 읽지 못했습니다.".into())
}

pub fn asset_for_arch(rel: &Release) -> Option<(String, String)> {
    let arch = if cfg!(target_arch = "aarch64") { "aarch64" } else { "x86_64" };
    rel.assets.iter().find(|(n, _)| n.contains(arch)).cloned()
}

// ───────── 알림 ─────────

/// 데스크톱 알림 (notify-send 가 없으면 조용히 넘어감)
pub fn notify(title: &str, body: &str) {
    let body: String = body.chars().take(120).collect();
    let _ = Command::new("notify-send")
        .args(["-a", "MbtA", title, &body])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn();
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("bh-tools-{}-{}", name, uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn quota_parses_left_and_reset() {
        let q = parse_quota(r#"{"five_hour":{"utilization":23.4,"resets_at":"2026-12-10T05:00:00+00:00"},"seven_day":{"utilization":61,"resets_at":null}}"#);
        assert_eq!(q.five_left, Some(77));
        assert_eq!(q.week_left, Some(39));
        assert!(q.five_reset_ms > 0 && q.week_reset_ms == 0);
        assert_eq!(q.label(), "5시간 77% · 주간 39%");
        assert!(!parse_quota(r#"{"error":{"message":"rate"}}"#).error.is_empty());
        assert_eq!(format_reset(0, 5), "");
        assert_eq!(format_reset(5, 10), "곧 초기화");
        assert!(format_reset(10 + 135 * 60_000, 10).starts_with("2시간 15분 후"));
    }

    #[test]
    fn rules_round_trip_and_gemini_only_if_present() {
        let h = tmp("rules");
        assert_eq!(read_global_rules(&h).0, "");
        let w = write_global_rules(&h, "# 규칙\n- 하나").unwrap();
        assert_eq!(w.len(), 1);
        assert_eq!(read_global_rules(&h).0, "# 규칙\n- 하나");
        std::fs::create_dir_all(h.join(".gemini")).unwrap();
        let w = write_global_rules(&h, "---\na: b\n---\n\n둘").unwrap();
        assert_eq!(w.len(), 2);
        assert!(std::fs::read_to_string(h.join(".gemini/GEMINI.md")).unwrap().starts_with("---\ntrigger"));
        assert_eq!(read_global_rules(&h).0, "둘");
    }

    #[test]
    fn skills_save_list_and_trash() {
        let h = tmp("skills");
        assert!(save_skill(&h, "../x", "", "a").is_err());
        assert_eq!(save_skill(&h, "/my skill", "설명 \"하나\"", "본문").unwrap(), "my-skill");
        let list = list_skills(&h);
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].description, "설명 '하나'");
        let dest = trash_skill(&h, "my-skill").unwrap();
        assert!(Path::new(&dest).join("SKILL.md").is_file());
        assert!(list_skills(&h).is_empty());
    }

    #[test]
    fn file_refs_dedupe_home_absolute_and_localhost() {
        let home = "/home/u";
        let t = "저장: ~/Downloads/a.png 그리고 /home/u/Downloads/a.png\n[a.png](http://127.0.0.1:8765/f/a.png)\n보고서 https://x.io/r.pdf, 코드 ```/home/u/skip.txt```";
        let refs = extract_file_refs(t, home);
        assert_eq!(refs.len(), 2, "{:?}", refs);
        assert_eq!(refs.iter().filter(|r| r.name == "a.png").count(), 1);
        let only_paths = extract_file_refs("~/Downloads/a.png 와 /home/u/Downloads/a.png", home);
        assert_eq!(only_paths, vec![FileRef { name: "a.png".into(), url: None, path: Some("/home/u/Downloads/a.png".into()) }]);
        assert!(refs.iter().any(|r| r.url.as_deref() == Some("https://x.io/r.pdf")));
        assert!(extract_file_refs("그냥 글", home).is_empty());
    }

    #[test]
    fn download_target_never_overwrites() {
        let d = tmp("dl");
        assert_eq!(download_target(&d, "a.txt"), d.join("a.txt"));
        std::fs::write(d.join("a.txt"), "x").unwrap();
        assert_eq!(download_target(&d, "a.txt"), d.join("a (1).txt"));
    }

    #[test]
    fn versions_and_release() {
        assert!(is_newer("0.3.5", "0.3.4"));
        assert!(!is_newer("0.3.4", "0.3.4"));
        assert!(is_newer("0.3.4", "0.3.4-test1"));
        assert!(!is_newer("0.3.4-test1", "0.3.4"));
        assert!(is_newer("0.10.0", "0.9.9"));
        let r = parse_release(r#"{"tag_name":"v0.3.5","assets":[{"name":"bh-aarch64","browser_download_url":"https://u/a"},{"name":"bh-x86_64","browser_download_url":"https://u/b"}]}"#).unwrap();
        assert_eq!(r.version, "0.3.5");
        assert!(asset_for_arch(&r).is_some());
        assert_eq!(parse_ci(r#"[{"status":"completed","conclusion":"success","displayTitle":"t"}]"#), "success: t");
        assert!(diff_feedback_prompt("고쳐", "+a").contains("```diff\n+a"));
    }
}
