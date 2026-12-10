use serde_json::Value;
use std::io::{BufRead, BufReader, Write};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc, Mutex};

pub const ASK_SYSTEM_PROMPT: &str = r#"사용자에게 선택지를 받아야 할 때만 답변 맨 끝에 아래 형식을 붙이세요 (단순 설명이나 파일 안내는 생략):
<<ASK>>{"question":"질문 내용","multiSelect":false,"options":["선택1","선택2"]}<</ASK>>"#;

#[derive(Debug, Clone)]
pub struct ClaudeTurnRequest {
    pub session_id: String,
    pub claude_bin: String,
    pub prompt: String,
    pub cwd: String,
    pub model: String,
    pub effort: String,
    pub permission_mode: String,
    pub skip_permissions: bool,
    pub cli_session_id: String,
    pub extra_system_prompt: String,
}

#[derive(Debug, Clone)]
pub enum ClaudeEvent {
    Started {
        session_id: String,
    },
    Progress {
        session_id: String,
        status_line: String,
        partial_text: Option<String>,
    },
    Finished {
        session_id: String,
        response: String,
        cli_session_id: String,
        input_tokens: u64,
        output_tokens: u64,
        model: String,
        tool_logs: Vec<String>,
    },
    Failed {
        session_id: String,
        error: String,
        cancelled: bool,
    },
}

#[derive(Clone)]
pub struct CancelHandle {
    cancelled: Arc<AtomicBool>,
    child: Arc<Mutex<Option<Child>>>,
}

impl CancelHandle {
    pub fn new() -> Self {
        Self {
            cancelled: Arc::new(AtomicBool::new(false)),
            child: Arc::new(Mutex::new(None)),
        }
    }

    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
        if let Ok(mut guard) = self.child.lock() {
            if let Some(child) = guard.as_mut() {
                let _ = child.kill();
            }
        }
    }

    pub fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::SeqCst)
    }
}

/// `~`를 홈 디렉토리로 확장
pub fn expand_tilde(raw: &str) -> String {
    let t = raw.trim();
    if t == "~" {
        return dirs::home_dir()
            .map(|p| p.to_string_lossy().to_string())
            .unwrap_or_else(|| t.to_string());
    }
    if let Some(rest) = t.strip_prefix("~/") {
        if let Some(home) = dirs::home_dir() {
            return home.join(rest).to_string_lossy().to_string();
        }
    }
    t.to_string()
}

/// 설정된 경로(`~` 확장 포함) → PATH → 리눅스 표준 설치 경로 순으로 `claude` 바이너리를 찾는다.
pub fn resolve_claude_binary(configured: &str) -> String {
    let expanded = expand_tilde(configured);
    if !expanded.is_empty() && expanded != "claude" {
        if std::path::Path::new(&expanded).is_file() {
            return expanded;
        }
    }
    // 1. PATH에서 실행 가능한지 먼저 확인
    if Command::new("claude").arg("--version").output().map(|o| o.status.success()).unwrap_or(false) {
        return "claude".to_string();
    }
    // 2. 리눅스 표준 설치 위치 자동 탐색
    let mut candidates = vec![
        "/usr/local/bin/claude".to_string(),
        "/usr/bin/claude".to_string(),
    ];
    if let Some(home) = dirs::home_dir() {
        candidates.insert(0, home.join(".local/bin/claude").to_string_lossy().to_string());
        candidates.push(home.join(".npm-global/bin/claude").to_string_lossy().to_string());
        candidates.push(home.join(".claude/local/claude").to_string_lossy().to_string());
    }
    for cand in candidates {
        if std::path::Path::new(&cand).is_file() {
            return cand;
        }
    }
    if expanded.is_empty() {
        "claude".to_string()
    } else {
        expanded
    }
}

/// 리눅스 시스템에 `claude` CLI가 설치되어 있는지 확인한다.
pub fn check_claude_cli(bin: &str) -> Result<String, String> {
    let binary = resolve_claude_binary(bin);
    let out = Command::new(&binary)
        .arg("--version")
        .output()
        .map_err(|e| format!("'{}' 실행 실패: {} (설정에서 찾아보기로 claude 파일을 선택하세요)", binary, e))?;
    if out.status.success() {
        let ver = String::from_utf8_lossy(&out.stdout).trim().to_string();
        Ok(format!("{} [{}]", ver, binary))
    } else {
        Err(String::from_utf8_lossy(&out.stderr).trim().to_string())
    }
}

/// 지정된 `claude` CLI 경로가 유효할 때만 로컬 Claude 설정/기록/CLI에서 실제 모델 목록을 읽어온다.
/// 연결되지 않았으면 빈 목록을 반환한다 (임의 모델 표시 금지).
pub fn discover_claude_models(bin: &str) -> Vec<String> {
    if check_claude_cli(bin).is_err() {
        return Vec::new();
    }
    let mut models: Vec<String> = Vec::new();
    let mut push_unique = |m: String| {
        let trimmed = m.trim().to_string();
        if !trimmed.is_empty() && !models.contains(&trimmed) {
            models.push(trimmed);
        }
    };

    if let Some(home) = dirs::home_dir() {
        // 1. ~/.claude/settings.json 에서 설정된 모델 읽기
        let settings_path = home.join(".claude").join("settings.json");
        if let Ok(raw) = std::fs::read_to_string(&settings_path) {
            if let Ok(v) = serde_json::from_str::<Value>(&raw) {
                if let Some(m) = v.get("model").and_then(|x| x.as_str()) {
                    push_unique(m.to_string());
                }
                if let Some(arr) = v.get("availableModels").and_then(|x| x.as_array()) {
                    for item in arr {
                        if let Some(s) = item.as_str() {
                            push_unique(s.to_string());
                        }
                    }
                }
            }
        }

        // 2. ~/.claude/projects/**/*.jsonl 최근 파일에서 실제 사용된 모델명 읽기
        let proj_root = home.join(".claude").join("projects");
        if let Ok(projs) = std::fs::read_dir(&proj_root) {
            let mut scanned_files = 0usize;
            for p in projs.flatten() {
                if !p.path().is_dir() {
                    continue;
                }
                if let Ok(files) = std::fs::read_dir(p.path()) {
                    for f in files.flatten() {
                        if scanned_files >= 25 {
                            break;
                        }
                        let fp = f.path();
                        if fp.extension().and_then(|e| e.to_str()) != Some("jsonl") {
                            continue;
                        }
                        scanned_files += 1;
                        if let Ok(content) = std::fs::read_to_string(&fp) {
                            for line in content.lines().rev().take(40) {
                                if let Ok(v) = serde_json::from_str::<Value>(line) {
                                    if let Some(m) = v
                                        .get("message")
                                        .and_then(|msg| msg.get("model"))
                                        .and_then(|x| x.as_str())
                                    {
                                        push_unique(m.to_string());
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 3. `claude --help` 출력에서 별칭(sonnet/opus/haiku) 지원 확인
    let binary = resolve_claude_binary(bin);
    if let Ok(out) = Command::new(&binary).arg("--help").output() {
        let help = String::from_utf8_lossy(&out.stdout).to_lowercase();
        for alias in ["sonnet", "opus", "haiku"] {
            if help.contains(alias) {
                push_unique(alias.to_string());
            }
        }
    }

    models
}

#[derive(Debug, Clone)]
pub struct PermissionRequest {
    pub id: String,
    pub session_id: String,
    pub tool: String,
    pub detail: String,
}

/// 답을 기다리는 권한 요청. 실행 스레드가 넣고 화면이 답한다.
static PERMISSIONS: Mutex<Vec<(PermissionRequest, mpsc::Sender<bool>)>> = Mutex::new(Vec::new());

pub fn pending_permission() -> Option<PermissionRequest> {
    PERMISSIONS.lock().ok()?.first().map(|(r, _)| r.clone())
}

pub fn answer_permission(id: &str, allow: bool) {
    if let Ok(mut list) = PERMISSIONS.lock() {
        if let Some(pos) = list.iter().position(|(r, _)| r.id == id) {
            let (_, tx) = list.remove(pos);
            let _ = tx.send(allow);
        }
    }
}

/// 사용자가 답하거나 작업이 중지될 때까지 기다린다.
fn wait_permission(req: PermissionRequest, cancel: &CancelHandle) -> bool {
    let (tx, rx) = mpsc::channel();
    let id = req.id.clone();
    if let Ok(mut list) = PERMISSIONS.lock() {
        list.push((req, tx));
    }
    loop {
        match rx.recv_timeout(std::time::Duration::from_millis(200)) {
            Ok(allow) => return allow,
            Err(mpsc::RecvTimeoutError::Timeout) if !cancel.is_cancelled() => {}
            _ => break,
        }
    }
    answer_permission(&id, false);
    false
}

/// `can_use_tool` 요청에 돌려줄 응답 줄
fn control_response(request_id: &str, input: &Value, allow: bool, deny_message: &str) -> Value {
    let body = if allow {
        serde_json::json!({"behavior": "allow", "updatedInput": input})
    } else {
        serde_json::json!({"behavior": "deny", "message": deny_message})
    };
    serde_json::json!({"type": "control_response",
        "response": {"subtype": "success", "request_id": request_id, "response": body}})
}

/// claude 가 result 를 오류로 보고했음을 알리는 표시 (도구 로그에 넣었다가 화면에서 뺀다)
pub const RESULT_ERROR_MARK: &str = "[result is_error]";

/// 동기식 실행 (오케스트레이션 서브에이전트 등에서 재사용)
pub fn run_claude_blocking(
    req: &ClaudeTurnRequest,
    cancel: &CancelHandle,
    mut on_progress: impl FnMut(&str, Option<&str>),
) -> Result<(String, String, u64, u64, String, Vec<String>), String> {
    let binary = resolve_claude_binary(&req.claude_bin);

    let sys_prompt = if req.extra_system_prompt.trim().is_empty() {
        ASK_SYSTEM_PROMPT.to_string()
    } else {
        format!("{}\n\n{}", ASK_SYSTEM_PROMPT, req.extra_system_prompt.trim())
    };

    let mut cmd = Command::new(binary);
    cmd.arg("-p");
    // 권한 요청을 주고받으려면 입력도 stream-json 이어야 한다.
    cmd.args(["--input-format", "stream-json", "--permission-prompt-tool", "stdio"]);
    cmd.args(["--output-format", "stream-json", "--verbose"]);
    cmd.args(["--append-system-prompt", &sys_prompt]);

    if !req.model.trim().is_empty() {
        cmd.args(["--model", req.model.trim()]);
    }
    let effort = req.effort.trim().to_lowercase();
    if matches!(effort.as_str(), "low" | "medium" | "high" | "max") {
        cmd.args(["--effort", &effort]);
    }
    if req.skip_permissions {
        cmd.arg("--dangerously-skip-permissions");
    } else if matches!(
        req.permission_mode.trim(),
        "plan" | "acceptEdits" | "auto" | "default" | "bypassPermissions" | "dontAsk"
    ) {
        cmd.args(["--permission-mode", req.permission_mode.trim()]);
    }
    if !req.cli_session_id.trim().is_empty() {
        cmd.args(["--resume", req.cli_session_id.trim()]);
    }
    let cwd_expanded = expand_tilde(&req.cwd);
    if !cwd_expanded.is_empty() && std::path::Path::new(&cwd_expanded).is_dir() {
        cmd.current_dir(&cwd_expanded);
    }

    cmd.stdin(Stdio::piped());
    cmd.stdout(Stdio::piped());
    cmd.stderr(Stdio::piped());

    let mut child = cmd
        .spawn()
        .map_err(|e| format!("claude 프로세스를 시작하지 못했습니다: {}", e))?;

    let mut stdin = child.stdin.take();
    if let Some(pipe) = stdin.as_mut() {
        let user = serde_json::json!({"type": "user", "message": {"role": "user", "content": req.prompt}});
        let _ = writeln!(pipe, "{}", user);
    }

    let stdout = child
        .stdout
        .take()
        .ok_or_else(|| "claude stdout 연결 실패".to_string())?;
    let stderr = child.stderr.take();

    {
        if let Ok(mut guard) = cancel.child.lock() {
            *guard = Some(child);
        }
    }

    let stderr_handle = std::thread::spawn(move || {
        let mut buf = String::new();
        if let Some(err) = stderr {
            let mut reader = BufReader::new(err);
            let _ = std::io::Read::read_to_string(&mut reader, &mut buf);
        }
        buf
    });

    let mut final_result_text = String::new();
    let mut accumulated_text = String::new();
    let mut new_cli_sid = req.cli_session_id.clone();
    let mut input_tokens: u64 = 0;
    let mut output_tokens: u64 = 0;
    let mut served_model = String::new();
    let mut captured_ask: Option<Value> = None;
    let mut tool_logs: Vec<String> = Vec::new();

    let reader = BufReader::new(stdout);
    for line_res in reader.lines() {
        if cancel.is_cancelled() {
            break;
        }
        let Ok(line) = line_res else { break };
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        let Ok(v) = serde_json::from_str::<Value>(trimmed) else {
            continue;
        };

        let event_type = v.get("type").and_then(|t| t.as_str()).unwrap_or("");
        match event_type {
            "system" => {
                if let Some(sid) = v.get("session_id").and_then(|s| s.as_str()) {
                    if !sid.is_empty() {
                        new_cli_sid = sid.to_string();
                    }
                }
                on_progress("Claude Code 세션 연결됨...", None);
            }
            "assistant" => {
                if let Some(msg) = v.get("message") {
                    if let Some(m) = msg.get("model").and_then(|x| x.as_str()) {
                        served_model = m.to_string();
                    }
                    if let Some(arr) = msg.get("content").and_then(|c| c.as_array()) {
                        for block in arr {
                            let btype = block.get("type").and_then(|t| t.as_str()).unwrap_or("");
                            if btype == "text" {
                                if let Some(t) = block.get("text").and_then(|x| x.as_str()) {
                                    if !t.is_empty() {
                                        accumulated_text = t.to_string();
                                        on_progress("답변 생성 중...", Some(&accumulated_text));
                                    }
                                }
                            } else if btype == "tool_use" {
                                let name = block
                                    .get("name")
                                    .and_then(|n| n.as_str())
                                    .unwrap_or("tool");
                                if name == "AskUserQuestion" {
                                    if let Some(inp) = block.get("input") {
                                        captured_ask = Some(inp.clone());
                                    }
                                }
                                let summary = block
                                    .get("input")
                                    .and_then(|inp| {
                                        inp.get("command")
                                            .or_else(|| inp.get("file_path"))
                                            .or_else(|| inp.get("path"))
                                            .or_else(|| inp.get("pattern"))
                                            .and_then(|x| x.as_str())
                                    })
                                    .unwrap_or("");
                                let log_entry = if summary.is_empty() {
                                    name.to_string()
                                } else {
                                    let short: String = summary.chars().take(72).collect();
                                    format!("{}: {}", name, short)
                                };
                                tool_logs.push(log_entry);
                                on_progress(&format!("도구 실행 중: {}", name), None);
                            }
                        }
                    }
                }
            }
            "control_request" => {
                let request_id = v.get("request_id").and_then(|x| x.as_str()).unwrap_or("");
                let request = v.get("request").cloned().unwrap_or(Value::Null);
                let reply = if request.get("subtype").and_then(|x| x.as_str()) == Some("can_use_tool") {
                    let tool = request.get("tool_name").and_then(|x| x.as_str()).unwrap_or("tool");
                    let input = request.get("input").cloned().unwrap_or(Value::Null);
                    if tool == "AskUserQuestion" {
                        // 질문은 화면의 질문 카드로 받는다.
                        control_response(request_id, &input, false, "질문은 사용자에게 전달했습니다. 답을 기다리세요.")
                    } else {
                        on_progress(&format!("권한 확인 대기: {}", tool), None);
                        let detail = ["command", "file_path", "path", "url"]
                            .iter()
                            .find_map(|k| input.get(*k).and_then(|x| x.as_str()))
                            .map(str::to_string)
                            .unwrap_or_else(|| input.to_string());
                        let allow = wait_permission(
                            PermissionRequest {
                                id: request_id.to_string(),
                                session_id: req.session_id.clone(),
                                tool: tool.to_string(),
                                detail,
                            },
                            cancel,
                        );
                        control_response(request_id, &input, allow, "사용자가 거부했습니다.")
                    }
                } else {
                    serde_json::json!({"type": "control_response",
                        "response": {"subtype": "error", "request_id": request_id, "error": "unsupported"}})
                };
                if let Some(pipe) = stdin.as_mut() {
                    let _ = writeln!(pipe, "{}", reply);
                }
            }
            "result" => {
                stdin = None; // 입력을 닫아야 claude 가 종료한다
                if v.get("is_error").and_then(|x| x.as_bool()) == Some(true) {
                    tool_logs.push(RESULT_ERROR_MARK.to_string());
                }
                if let Some(sid) = v.get("session_id").and_then(|s| s.as_str()) {
                    if !sid.is_empty() {
                        new_cli_sid = sid.to_string();
                    }
                }
                if let Some(res) = v.get("result").and_then(|r| r.as_str()) {
                    final_result_text = res.to_string();
                }
                if let Some(usage) = v.get("usage") {
                    let inp = usage.get("input_tokens").and_then(|x| x.as_u64()).unwrap_or(0);
                    let cache_read = usage
                        .get("cache_read_input_tokens")
                        .and_then(|x| x.as_u64())
                        .unwrap_or(0);
                    let cache_create = usage
                        .get("cache_creation_input_tokens")
                        .and_then(|x| x.as_u64())
                        .unwrap_or(0);
                    input_tokens = inp + cache_read + cache_create;
                    output_tokens = usage
                        .get("output_tokens")
                        .and_then(|x| x.as_u64())
                        .unwrap_or(0);
                }
                if let Some(mu) = v.get("modelUsage").and_then(|x| x.as_object()) {
                    if let Some((k, _)) = mu.iter().next() {
                        served_model = k.clone();
                    }
                }
            }
            _ => {}
        }
    }

    let status = {
        let mut guard = cancel.child.lock().unwrap();
        guard.take().and_then(|mut c| c.wait().ok())
    };
    let stderr_text = stderr_handle.join().unwrap_or_default();

    if cancel.is_cancelled() {
        return Err("사용자에 의해 중지되었습니다.".to_string());
    }

    let success = status.map(|s| s.success()).unwrap_or(false);
    let mut response = if !final_result_text.trim().is_empty() {
        final_result_text
    } else {
        accumulated_text
    };

    if !success && response.trim().is_empty() {
        let msg = if !stderr_text.trim().is_empty() {
            stderr_text.trim().to_string()
        } else {
            "claude CLI가 오류 코드로 종료되었습니다. (`claude login` 상태를 확인해 주세요)".to_string()
        };
        return Err(msg);
    }

    if let Some(ask) = captured_ask {
        if !response.contains("<<ASK>>") {
            if let Ok(ask_json) = serde_json::to_string(&ask) {
                response = format!("{}\n\n<<ASK>>{}<</ASK>>", response.trim_end(), ask_json);
            }
        }
    }

    Ok((
        response,
        new_cli_sid,
        input_tokens,
        output_tokens,
        served_model,
        tool_logs,
    ))
}

/// 백그라운드 스레드에서 Claude Code 한 턴을 실행하고 이벤트를 mpsc 채널로 보낸다.
/// GUI 속도 저하를 막기 위해 스트리밍 중 리페인트는 최소 33ms(~30fps) 간격으로 스로틀링한다.
pub fn spawn_claude_turn(
    req: ClaudeTurnRequest,
    tx: mpsc::Sender<ClaudeEvent>,
    ctx: egui::Context,
) -> CancelHandle {
    let cancel = CancelHandle::new();
    let cancel_bg = cancel.clone();

    std::thread::spawn(move || {
        let _ = tx.send(ClaudeEvent::Started {
            session_id: req.session_id.clone(),
        });
        ctx.request_repaint();

        let sid = req.session_id.clone();
        let tx_prog = tx.clone();
        let ctx_prog = ctx.clone();
        let mut last_repaint = std::time::Instant::now()
            .checked_sub(std::time::Duration::from_millis(50))
            .unwrap_or_else(std::time::Instant::now);

        match run_claude_blocking(&req, &cancel_bg, |status, partial| {
            let _ = tx_prog.send(ClaudeEvent::Progress {
                session_id: sid.clone(),
                status_line: status.to_string(),
                partial_text: partial.map(|s| s.to_string()),
            });
            if last_repaint.elapsed() >= std::time::Duration::from_millis(33) {
                last_repaint = std::time::Instant::now();
                ctx_prog.request_repaint();
            }
        }) {
            Ok((response, cli_session_id, input_tokens, output_tokens, model, tool_logs)) => {
                let _ = tx.send(ClaudeEvent::Finished {
                    session_id: req.session_id,
                    response,
                    cli_session_id,
                    input_tokens,
                    output_tokens,
                    model,
                    tool_logs,
                });
            }
            Err(error) => {
                let _ = tx.send(ClaudeEvent::Failed {
                    session_id: req.session_id,
                    error,
                    cancelled: cancel_bg.is_cancelled(),
                });
            }
        }
        ctx.request_repaint();
    });

    cancel
}

/// 백그라운드에서 Claude CLI 설치 여부와 실제 모델 목록을 비동기 조회한다 (GUI 블로킹 0ms).
pub fn spawn_cli_probe(
    bin: String,
    tx: mpsc::Sender<(Result<String, String>, Vec<String>)>,
    ctx: egui::Context,
) {
    std::thread::spawn(move || {
        let status = check_claude_cli(&bin);
        let models = if status.is_ok() {
            discover_claude_models(&bin)
        } else {
            Vec::new()
        };
        let _ = tx.send((status, models));
        ctx.request_repaint();
    });
}
