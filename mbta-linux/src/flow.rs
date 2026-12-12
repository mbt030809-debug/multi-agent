//! 폴더 오케스트레이션의 프로젝트 흐름 차트·배분 계획 (안드로이드 FlowChart·FlowPatchParser·FolderOrchestrator 이식)
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

pub const FLOW_MAX_STEPS: usize = 12;
pub const FLOW_TITLE_MAX: usize = 24;

pub const FLOW_RUNNING: &str = "running";
pub const FLOW_DONE: &str = "done";
pub const FLOW_FAILED: &str = "failed";
pub const FLOW_STOPPED: &str = "stopped";
/// 서브 세션이 사용자 질문으로 멈춰 답을 기다림 (완료 아님, 확인 필요로 표시)
pub const FLOW_ASKING: &str = "asking";

pub const CANCELLED: &str = "⛔ 작업이 취소되었습니다.";
pub const REPLACED: &str = "↪ 새 메시지로 대체되었습니다.";
pub const INTERRUPTED: &str = "⛔ 앱이 다시 시작되어 작업이 중단되었습니다.";
pub const WORKER_BUSY: &str = "⚠️ 이 서브는 다른 작업에 응답 중이라 이번 배분을 보내지 않았습니다(서브 사용 중).";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FlowStatus {
    Waiting,
    Running,
    Done,
    Attention,
}

/// 단계에 맡긴 지시 하나. 세션마다 최신 것만 남김
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct FlowTask {
    pub session_id: String,
    pub summary: String,
    #[serde(default = "running")]
    pub status: String,
    #[serde(default)]
    pub run_id: String,
}

fn running() -> String {
    FLOW_RUNNING.to_string()
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct FlowStep {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub after: Vec<String>,
    #[serde(default)]
    pub tasks: Vec<FlowTask>,
    /// 차트를 처음 만들 때 이미 끝나 있던 단계
    #[serde(default)]
    pub done_at_start: bool,
    /// 이 단계가 마지막으로 바뀐 시각(ms). 0 이면 모름
    #[serde(default)]
    pub updated_at: i64,
}

impl FlowStep {
    pub fn status(&self) -> FlowStatus {
        if self.tasks.iter().any(|t| t.status == FLOW_RUNNING) {
            FlowStatus::Running
        } else if self.tasks.iter().any(|t| t.status != FLOW_DONE) {
            FlowStatus::Attention
        } else if !self.tasks.is_empty() || self.done_at_start {
            FlowStatus::Done
        } else {
            FlowStatus::Waiting
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct FlowNewStep {
    pub id: String,
    pub title: String,
    pub after: Vec<String>,
    pub done: bool,
}

/// 메인 AI 가 보내는 바꿀 것. 삭제는 없음
#[derive(Debug, Clone, Default, PartialEq)]
pub struct FlowPatch {
    pub add: Vec<FlowNewStep>,
    pub rename: Vec<(String, String)>,
    pub link: Vec<(String, Vec<String>)>,
}

impl FlowPatch {
    pub fn is_empty(&self) -> bool {
        self.add.is_empty() && self.rename.is_empty() && self.link.is_empty()
    }
}

fn unfinished(t: &FlowTask) -> bool {
    t.status == FLOW_FAILED || t.status == FLOW_STOPPED || t.status == FLOW_ASKING
}

fn stale(t: &FlowTask, run_id: &str) -> bool {
    run_id != t.run_id && unfinished(t)
}

pub fn now_ms() -> i64 {
    chrono::Utc::now().timestamp_millis()
}

fn take_chars(s: &str, n: usize) -> String {
    s.chars().take(n).collect()
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct FlowChart {
    #[serde(default)]
    pub steps: Vec<FlowStep>,
    #[serde(default)]
    pub updated_at: i64,
}

impl FlowChart {
    /// 단계 내용이 실제로 바뀐 때만 수정 시각을 찍음 (바뀐 단계에만)
    fn stamped(&self, mut next: FlowChart, now: i64) -> FlowChart {
        if next.steps == self.steps {
            return self.clone();
        }
        for s in next.steps.iter_mut() {
            if self.steps.iter().find(|o| o.id == s.id) != Some(s) {
                s.updated_at = now;
            }
        }
        next.updated_at = now;
        next
    }

    pub fn step(&self, id: &str) -> Option<&FlowStep> {
        self.steps.iter().find(|s| s.id == id)
    }

    fn change(&self, id: &str, f: impl Fn(&mut FlowStep)) -> FlowChart {
        let mut c = self.clone();
        for s in c.steps.iter_mut().filter(|s| s.id == id) {
            f(s);
        }
        c
    }

    fn map_tasks(&self, f: impl Fn(&mut FlowStep)) -> FlowChart {
        let mut c = self.clone();
        for s in c.steps.iter_mut() {
            f(s);
        }
        c
    }

    /// 잘못된 항목(중복·없는 id, 순환, 개수 초과)은 그 항목만 무시
    pub fn apply(&self, patch: &FlowPatch, now: i64) -> FlowChart {
        let first = self.steps.is_empty();
        let mut chart = self.clone();
        let mut added = Vec::new();
        for n in &patch.add {
            let id = n.id.trim().to_string();
            let title = take_chars(n.title.trim(), FLOW_TITLE_MAX);
            if id.is_empty() || title.is_empty() || chart.steps.len() >= FLOW_MAX_STEPS || chart.step(&id).is_some() {
                continue;
            }
            chart.steps.push(FlowStep {
                id: id.clone(),
                title,
                after: Vec::new(),
                tasks: Vec::new(),
                done_at_start: first && n.done,
                updated_at: 0,
            });
            added.push((id, n.after.clone()));
        }
        for (id, after) in added.iter().chain(patch.link.iter()) {
            chart = chart.connect(id, after);
        }
        for (id, title) in &patch.rename {
            chart = chart.rename_raw(id, title);
        }
        self.stamped(chart, now)
    }

    /// 앞 단계를 더함 (있던 연결은 지우지 않음)
    fn connect(&self, id: &str, after: &[String]) -> FlowChart {
        let mut chart = self.clone();
        for from in after {
            let Some(target) = chart.step(id) else { continue };
            if from == id || chart.step(from).is_none() || target.after.contains(from) || chart.reaches(id, from) {
                continue;
            }
            chart = chart.change(id, |s| s.after.push(from.clone()));
        }
        chart
    }

    /// [from] 을 지나 [to] 로 이어지는지 (순환 검사)
    fn reaches(&self, from: &str, to: &str) -> bool {
        let mut seen = std::collections::HashSet::new();
        let mut stack = vec![from.to_string()];
        while let Some(cur) = stack.pop() {
            for s in self.steps.iter().filter(|s| s.after.contains(&cur)) {
                if s.id == to {
                    return true;
                }
                if seen.insert(s.id.clone()) {
                    stack.push(s.id.clone());
                }
            }
        }
        false
    }

    fn rename_raw(&self, id: &str, title: &str) -> FlowChart {
        let clean = take_chars(title.trim(), FLOW_TITLE_MAX);
        if clean.is_empty() {
            self.clone()
        } else {
            self.change(id, |s| s.title = clean.clone())
        }
    }

    pub fn rename(&self, id: &str, title: &str, now: i64) -> FlowChart {
        self.stamped(self.rename_raw(id, title), now)
    }

    /// 지운 단계의 앞 단계를 뒤 단계가 이어받아 흐름이 끊기지 않게 함
    pub fn delete(&self, id: &str, now: i64) -> FlowChart {
        let Some(gone) = self.step(id).cloned() else { return self.clone() };
        let mut c = self.clone();
        c.steps.retain(|s| s.id != id);
        for s in c.steps.iter_mut().filter(|s| s.after.iter().any(|a| a == id)) {
            s.after.retain(|a| a != id);
            for a in &gone.after {
                if !s.after.contains(a) {
                    s.after.push(a.clone());
                }
            }
        }
        self.stamped(c, now)
    }

    /// 단계에 지시를 붙임. 같은 세션의 이전 지시와 이전 실행의 실패·중단 기록은 정리
    pub fn assign(&self, step_id: &str, session_id: &str, summary: &str, run_id: &str, now: i64) -> FlowChart {
        let next = self.map_tasks(|s| {
            if s.id == step_id {
                s.tasks.retain(|t| t.session_id != session_id && !stale(t, run_id));
                s.tasks.push(FlowTask {
                    session_id: session_id.to_string(),
                    summary: take_chars(summary.trim(), 60),
                    status: FLOW_RUNNING.to_string(),
                    run_id: run_id.to_string(),
                });
                s.done_at_start = false;
            } else {
                s.tasks.retain(|t| !(t.session_id == session_id && stale(t, run_id)));
            }
        });
        self.stamped(next, now)
    }

    /// 지시 하나의 결과를 적음. 성공하면 그 단계의 이전 실행에서 남은 실패·중단 기록도 정리
    pub fn finish(&self, step_id: &str, session_id: &str, run_id: &str, status: &str, now: i64) -> FlowChart {
        let next = self.change(step_id, |s| {
            for t in s.tasks.iter_mut().filter(|t| t.session_id == session_id && t.run_id == run_id) {
                t.status = status.to_string();
            }
            if status == FLOW_DONE {
                s.tasks.retain(|t| !stale(t, run_id));
            }
        });
        self.stamped(next, now)
    }

    /// 질문으로 멈춘 세션들
    pub fn asking_sessions(&self) -> Vec<String> {
        self.tasks_with(|t| t.status == FLOW_ASKING)
    }

    /// 진행 중·질문 대기인 세션들 (폴더 정지 대상)
    pub fn active_sessions(&self) -> Vec<String> {
        self.tasks_with(|t| t.status == FLOW_RUNNING || t.status == FLOW_ASKING)
    }

    fn tasks_with(&self, f: impl Fn(&FlowTask) -> bool) -> Vec<String> {
        let mut v: Vec<String> = Vec::new();
        for t in self.steps.iter().flat_map(|s| s.tasks.iter()).filter(|t| f(t)) {
            if !v.contains(&t.session_id) {
                v.push(t.session_id.clone());
            }
        }
        v
    }

    /// 질문에 답을 보냄: 그 세션의 질문 대기 기록을 진행 중으로
    pub fn resume_asking(&self, session_id: &str, now: i64) -> FlowChart {
        self.stamped(
            self.map_tasks(|s| {
                for t in s.tasks.iter_mut().filter(|t| t.session_id == session_id && t.status == FLOW_ASKING) {
                    t.status = FLOW_RUNNING.to_string();
                }
            }),
            now,
        )
    }

    /// 답을 보낸 뒤 끝난 세션의 진행 중 기록을 결과로. 성공하면 그 단계의 다른 실행 기록도 정리
    pub fn settle_session(&self, session_id: &str, status: &str, now: i64) -> FlowChart {
        self.stamped(
            self.map_tasks(|s| {
                let runs: Vec<String> = s
                    .tasks
                    .iter()
                    .filter(|t| t.session_id == session_id && t.status == FLOW_RUNNING)
                    .map(|t| t.run_id.clone())
                    .collect();
                if runs.is_empty() {
                    return;
                }
                for t in s.tasks.iter_mut().filter(|t| t.session_id == session_id && t.status == FLOW_RUNNING) {
                    t.status = status.to_string();
                }
                if status == FLOW_DONE {
                    s.tasks.retain(|t| !(unfinished(t) && !runs.contains(&t.run_id)));
                }
            }),
            now,
        )
    }

    /// 새 지시가 오면 낡은 질문 대기를 정리
    pub fn clear_asking(&self, now: i64) -> FlowChart {
        self.stamped(self.map_tasks(|s| s.tasks.retain(|t| t.status != FLOW_ASKING)), now)
    }

    /// '확인 완료': 실패·중단·질문으로 남은 기록만 지움
    pub fn clear_attention(&self, step_id: &str, now: i64) -> FlowChart {
        self.stamped(self.change(step_id, |s| s.tasks.retain(|t| !unfinished(t))), now)
    }

    /// 실행 중으로 남은 지시를 중단으로. [run_id] 가 비면 전부
    pub fn stop_running(&self, run_id: &str, now: i64) -> FlowChart {
        self.stamped(
            self.map_tasks(|s| {
                for t in s.tasks.iter_mut().filter(|t| t.status == FLOW_RUNNING && (run_id.is_empty() || t.run_id == run_id)) {
                    t.status = FLOW_STOPPED.to_string();
                }
            }),
            now,
        )
    }

    /// 폴더 정지: [ids] 세션의 진행 중·질문 대기 기록을 중단으로
    pub fn stop_sessions(&self, ids: &[String], now: i64) -> FlowChart {
        self.stamped(
            self.map_tasks(|s| {
                for t in s.tasks.iter_mut().filter(|t| {
                    ids.contains(&t.session_id) && (t.status == FLOW_RUNNING || t.status == FLOW_ASKING)
                }) {
                    t.status = FLOW_STOPPED.to_string();
                }
            }),
            now,
        )
    }

    /// 화면에 놓을 세로 칸 묶음: 앞 단계보다 오른쪽
    pub fn columns(&self) -> Vec<Vec<FlowStep>> {
        let mut depth: std::collections::HashMap<String, usize> = std::collections::HashMap::new();
        fn depth_of(c: &FlowChart, s: &FlowStep, path: &mut Vec<String>, memo: &mut std::collections::HashMap<String, usize>) -> usize {
            if let Some(d) = memo.get(&s.id) {
                return *d;
            }
            path.push(s.id.clone());
            let mut d = 0;
            for a in &s.after {
                if path.contains(a) {
                    continue;
                }
                if let Some(p) = c.step(a) {
                    d = d.max(depth_of(c, p, path, memo) + 1);
                }
            }
            path.pop();
            memo.insert(s.id.clone(), d);
            d
        }
        let mut cols: std::collections::BTreeMap<usize, Vec<FlowStep>> = std::collections::BTreeMap::new();
        for s in &self.steps {
            let d = depth_of(self, s, &mut Vec::new(), &mut depth);
            cols.entry(d).or_default().push(s.clone());
        }
        cols.into_values().collect()
    }
}

/// 폴더 메인에게 보내는 프로젝트 흐름 안내
pub fn flow_prompt(chart: Option<&FlowChart>) -> String {
    let mut p = String::from("[프로젝트 흐름 차트]\n");
    let steps = chart.map(|c| c.steps.as_slice()).unwrap_or(&[]);
    if steps.is_empty() {
        p.push_str("아직 없습니다. 프로젝트 전체를 큰 단계 4~8개로 만들어 chart.add 에 넣으세요. 이미 끝난 단계는 \"done\":true 를 붙이세요.\n");
    } else {
        for s in steps {
            let status = match s.status() {
                FlowStatus::Waiting => "대기",
                FlowStatus::Running => "진행",
                FlowStatus::Done => "완료",
                FlowStatus::Attention => "확인 필요",
            };
            p.push_str(&format!("- id: {} | {} | {}", s.id, s.title, status));
            if !s.after.is_empty() {
                p.push_str(&format!(" | 앞 단계: {}", s.after.join(",")));
            }
            p.push('\n');
        }
        p.push_str("바뀌는 것만 보내세요. 단계는 지울 수 없습니다.\n");
    }
    p.push_str("단계는 기능·목표 같은 큰 단위이며 파일 하나 고치는 세부 작업은 단계가 아닙니다. 전체 최대 12개.\n");
    p.push_str("각 assignment 에는 해당하는 단계의 id 를 \"stepId\" 로 넣으세요.\n");
    p.push_str("\"chart\" 형식: {\"add\":[{\"id\":\"s1\",\"title\":\"단계 이름\",\"after\":[]}],\"rename\":[{\"id\":\"s1\",\"title\":\"새 이름\"}],\"link\":[{\"id\":\"s2\",\"after\":[\"s1\"]}]}");
    p
}

/// 답에서 첫 `{` ~ 마지막 `}` 를 JSON 으로 읽음
fn json_object(raw: &str) -> Option<Value> {
    let s = raw.find('{')?;
    let e = raw.rfind('}')?;
    if e <= s {
        return None;
    }
    serde_json::from_str::<Value>(&raw[s..=e]).ok().filter(|v| v.is_object())
}

fn strings(v: Option<&Value>) -> Vec<String> {
    v.and_then(|v| v.as_array())
        .map(|a| a.iter().filter_map(|x| x.as_str()).map(|x| x.trim().to_string()).filter(|x| !x.is_empty()).collect())
        .unwrap_or_default()
}

fn str_of(v: &Value, k: &str) -> String {
    v.get(k).and_then(|x| x.as_str()).unwrap_or("").trim().to_string()
}

/// "chart" 가 없거나 깨졌으면 빈 변경
pub fn parse_flow_patch(raw: &str) -> FlowPatch {
    let Some(chart) = json_object(raw).and_then(|o| o.get("chart").cloned()) else {
        return FlowPatch::default();
    };
    let objs = |k: &str| chart.get(k).and_then(|a| a.as_array()).cloned().unwrap_or_default();
    FlowPatch {
        add: objs("add")
            .iter()
            .map(|o| FlowNewStep {
                id: str_of(o, "id"),
                title: str_of(o, "title"),
                after: strings(o.get("after")),
                done: o.get("done").and_then(|d| d.as_bool()).unwrap_or(false),
            })
            .collect(),
        rename: objs("rename").iter().map(|o| (str_of(o, "id"), str_of(o, "title"))).collect(),
        link: objs("link").iter().map(|o| (str_of(o, "id"), strings(o.get("after")))).collect(),
    }
}

/// 배분 카드의 항목 하나
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct FolderPlanItem {
    #[serde(rename = "sessionId")]
    pub session_id: String,
    pub title: String,
    pub role: String,
    pub task: String,
    /// pending, running, done, error, cancelled
    #[serde(default = "pending")]
    pub status: String,
    #[serde(rename = "stepId", default)]
    pub step_id: String,
}

fn pending() -> String {
    "pending".to_string()
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct FolderPlanView {
    /// countdown, running, done, cancelled
    pub state: String,
    pub summary: String,
    pub items: Vec<FolderPlanItem>,
}

const PLAN_OPEN: &str = "<<FOLDER_PLAN>>";
const PLAN_CLOSE: &str = "<</FOLDER_PLAN>>";

pub fn encode_plan(view: &FolderPlanView) -> String {
    format!("{}{}{}", PLAN_OPEN, serde_json::to_string(view).unwrap_or_default(), PLAN_CLOSE)
}

/// 말풍선 글에서 배분 카드를 꺼냄 → (카드, 나머지 글)
pub fn extract_plan(text: &str) -> (Option<FolderPlanView>, String) {
    let Some(a) = text.find(PLAN_OPEN) else { return (None, text.to_string()) };
    let Some(rel) = text[a..].find(PLAN_CLOSE) else { return (None, text.to_string()) };
    let b = a + rel;
    let plan = serde_json::from_str(&text[a + PLAN_OPEN.len()..b]).ok();
    let rest = format!("{}{}", &text[..a], &text[b + PLAN_CLOSE.len()..]);
    (plan, rest.trim().to_string())
}

pub struct ParsedPlan {
    pub summary: String,
    pub direct_answer: String,
    pub items: Vec<FolderPlanItem>,
}

/// 메인 AI 의 배분 JSON. (세션 id, 이름, 역할) 목록에 있는 세션만 받음
pub fn parse_plan(raw: &str, workers: &[(String, String, String)]) -> Option<ParsedPlan> {
    let obj = json_object(raw.trim())?;
    let items: Vec<FolderPlanItem> = obj
        .get("assignments")
        .and_then(|a| a.as_array())
        .cloned()
        .unwrap_or_default()
        .iter()
        .filter_map(|it| {
            let sid = str_of(it, "sessionId");
            let (id, title, role) = workers.iter().find(|w| w.0 == sid)?;
            let task = str_of(it, "task");
            if task.is_empty() {
                return None;
            }
            let r = str_of(it, "role");
            Some(FolderPlanItem {
                session_id: id.clone(),
                title: title.clone(),
                role: if !r.is_empty() { r } else if !role.is_empty() { role.clone() } else { "담당".to_string() },
                task,
                status: pending(),
                step_id: str_of(it, "stepId"),
            })
        })
        .collect();
    Some(ParsedPlan {
        summary: str_of(&obj, "summary"),
        direct_answer: str_of(&obj, "directAnswer"),
        items: merge_same_worker(items),
    })
}

/// 같은 서브에 두 번 배분하면 한 번에 이어 보냄. 단계는 앞 항목 것
pub fn merge_same_worker(items: Vec<FolderPlanItem>) -> Vec<FolderPlanItem> {
    let mut out: Vec<FolderPlanItem> = Vec::new();
    for it in items {
        if let Some(prev) = out.iter_mut().find(|p| p.session_id == it.session_id) {
            prev.task = format!("{}\n\n{}", prev.task, it.task);
        } else {
            out.push(it);
        }
    }
    out
}

/// 배분 지시 프롬프트
pub fn plan_prompt(work_dir: &str, team: &str, instruction: &str, chart: Option<&FlowChart>) -> String {
    let mut p = format!("당신은 작업 폴더({})의 메인 오케스트레이터입니다.\n", work_dir);
    p.push_str("아래 팀 세션 목록을 보고 사용자 지시를 각 세션의 역할에 맞게 배분하세요.\n");
    p.push_str("필요한 세션에만 배분하고, JSON 객체 하나만 출력하세요(설명·마크다운 금지).\n\n");
    p.push_str(&format!("[팀 세션 목록]\n{}\n\n[사용자 지시]\n{}\n\n", team, instruction));
    p.push_str(&flow_prompt(chart));
    p.push_str("\n\n[출력 JSON 형식]\n");
    p.push_str(&json!({"summary":"전체 작업 요약(1줄)","assignments":[{"sessionId":"세션ID","role":"담당역할","task":"해당 세션에 전달할 구체적 작업 지시","stepId":"단계id"}],"chart":{"add":[],"rename":[],"link":[]},"directAnswer":"하위 세션 배분 없이 직접 답할 경우에만 작성, 아니면 빈 문자열"}).to_string());
    p
}

/// 직전 지시가 정지·대체로 중단됐으면 이번 지시와 함께 알림
pub fn with_previous_notice(prev_user: Option<&str>, tail_stopped: bool, text: &str) -> String {
    match prev_user {
        Some(prev) if tail_stopped => format!(
            "[참고] 직전 지시는 사용자가 정지하거나 새 메시지로 대체해 중단됐습니다(일부 팀원은 이미 일부 작업을 했을 수 있음). 현재 상태를 확인하고 이번 지시에 반영하세요.\n직전 지시: {}\n\n이번 지시: {}",
            take_chars(prev.trim(), 300),
            text
        ),
        _ => text.to_string(),
    }
}

/// 진행 중이던 카드를 닫음: 카드·항목을 취소로, 진행 문구를 안내로 바꿈
pub fn close_folder(content: &str, notice: &str) -> String {
    let (plan, rest) = extract_plan(content);
    let kept: Vec<&str> = rest
        .split("\n\n")
        .filter(|p| {
            let t = p.trim_start();
            !(t.starts_with("⏳") || t.starts_with("🔄"))
        })
        .collect();
    let mut body = kept.join("\n\n");
    if !body.is_empty() {
        body.push_str("\n\n");
    }
    body.push_str(notice);
    match plan {
        Some(mut v) => {
            if v.state == "countdown" || v.state == "running" {
                v.state = "cancelled".to_string();
            }
            for it in v.items.iter_mut().filter(|i| i.status == "pending" || i.status == "running") {
                it.status = "cancelled".to_string();
            }
            format!("{}\n\n{}", encode_plan(&v), body)
        }
        None => body,
    }
}

/// 앱이 꺼지며 끝나지 못한 폴더 카드인지 (진행 상태는 저장되지 않으므로 다시 켜면 닫는다)
pub fn is_open_card(content: &str) -> bool {
    match extract_plan(content).0 {
        Some(v) => v.state == "countdown" || v.state == "running",
        None => content.starts_with("⏳ 폴더 팀원"),
    }
}

/// 흐름 차트 날짜 표시 (MM-dd HH:mm, 모르면 빈 글)
pub fn format_flow_time(ms: i64) -> String {
    use chrono::TimeZone;
    if ms <= 0 {
        return String::new();
    }
    chrono::Local
        .timestamp_millis_opt(ms)
        .single()
        .map(|t| t.format("%m-%d %H:%M").to_string())
        .unwrap_or_default()
}

/// 질문으로 멈춘 서브의 결과 앞에 붙이는 안내
pub const ASKED_PREFIX: &str = "❓ 서브 세션이 사용자 질문으로 멈췄습니다(사용자 답 필요, 완료 아님).\n";

/// 서브 지시 끝에 붙는 판정 지침 (안드로이드 서브 지시와 같은 뜻)
pub const SUB_VERDICT_RULE: &str = "작업이 끝나면 마지막 줄에 `[결과] 완료|막힘|실패 — 한 줄 요약`을 적어 주세요. \
맡은 일을 다 했으면 완료다. 이 환경에서 확인할 수 없는 것(컴파일·CI·폰 확인)은 막힘이 아니라 완료로 쓰고 본문에 적는다. \
막힘은 사용자 결정이나 외부 조치 없이는 다음 일을 못 할 때만, 실패는 시도했지만 안 됐을 때만 쓴다. \
git commit·push·태그, 릴리즈, 빌드는 하지 않는다. 사용자에게 꼭 물어야 하면 \
<<ASK>>{\"question\":\"질문\",\"options\":[\"선택1\",\"선택2\"]}<</ASK>> 형식으로 묻는다.";

/// 서브에 보낼 지시문 (화면에는 원래 작업만 보이고, 판정 지침은 서브에만 전달)
pub fn sub_instruction(task: &str) -> String {
    format!("{}\n\n{}", task.trim(), SUB_VERDICT_RULE)
}

/// 서브 한 턴이 끝났을 때의 흐름 상태·단계 상태·본문.
/// 끝줄 `[결과]` 가 막힘·실패면 완료로 두지 않고 실패로 본다.
pub fn settle_outcome(flow_status: &str, text: &str) -> (String, &'static str, String) {
    match flow_status {
        FLOW_DONE => {
            let verdict = crate::orch::parse_verdict(text).0;
            if verdict == "막힘" || verdict == "실패" {
                (FLOW_FAILED.to_string(), "error", text.to_string())
            } else if text.trim().is_empty() {
                (FLOW_DONE.to_string(), "done", "(응답 없음)".to_string())
            } else {
                (FLOW_DONE.to_string(), "done", text.to_string())
            }
        }
        FLOW_ASKING => (FLOW_ASKING.to_string(), "done", format!("{}{}", ASKED_PREFIX, text)),
        FLOW_STOPPED => (FLOW_STOPPED.to_string(), "cancelled", "중단되었습니다.".to_string()),
        other => (other.to_string(), "error", text.to_string()),
    }
}

/// 취합해도 되는지: 아직 도는 서브와 답을 기다리는 질문이 모두 없어야 한다
pub fn ready_to_summarize(pending: usize, asking: usize) -> bool {
    pending == 0 && asking == 0
}

/// 라운드의 모든 서브가 실패했는지 (결과가 하나도 없으면 false)
pub fn round_all_failed(failed: &[bool]) -> bool {
    !failed.is_empty() && failed.iter().all(|f| *f)
}

#[cfg(test)]
mod tests {
    #[test]
    fn open_cards_are_closed_after_restart() {
        use super::*;
        let item = FolderPlanItem { session_id: "w".into(), title: "w".into(), role: "r".into(), task: "t".into(), status: "running".into(), step_id: String::new() };
        let card = format!("{}\n\n🔄 팀 세션이 작업 중입니다...", encode_plan(&FolderPlanView { state: "running".into(), summary: String::new(), items: vec![item] }));
        assert!(is_open_card(&card));
        assert!(is_open_card("⏳ 폴더 팀원(2개)에게 작업을 배분하는 중..."));
        let closed = close_folder(&card, INTERRUPTED);
        assert!(!is_open_card(&closed));
        assert!(closed.ends_with(INTERRUPTED) && !closed.contains("🔄"));
        assert!(!is_open_card("종합 보고"));
    }

    use super::*;

    fn patch_of(raw: &str) -> FlowPatch {
        parse_flow_patch(raw)
    }

    #[test]
    fn patch_adds_links_and_ignores_bad_items() {
        let raw = r#"설명 {"chart":{"add":[{"id":"s1","title":"설계","done":true},{"id":"s2","title":"구현","after":["s1"]},{"id":"s1","title":"중복"},{"id":"s3","title":"시험","after":["s2","없음"]}],"link":[{"id":"s1","after":["s3"]}],"rename":[{"id":"s2","title":"구현하기"}]}}"#;
        let c = FlowChart::default().apply(&patch_of(raw), 100);
        assert_eq!(c.steps.len(), 3);
        assert_eq!(c.step("s2").unwrap().title, "구현하기");
        assert_eq!(c.step("s3").unwrap().after, vec!["s2"]);
        // 순환(s1 ← s3)은 무시
        assert!(c.step("s1").unwrap().after.is_empty());
        assert_eq!(c.step("s1").unwrap().status(), FlowStatus::Done);
        assert_eq!(c.columns().iter().map(|col| col.len()).collect::<Vec<_>>(), vec![1, 1, 1]);
        assert!(c.steps.iter().all(|s| s.updated_at == 100));
        // 같은 변경이면 그대로
        assert_eq!(c.apply(&patch_of(raw), 200), c);
    }

    #[test]
    fn task_lifecycle_and_stops() {
        let c = FlowChart::default().apply(&patch_of(r#"{"chart":{"add":[{"id":"a","title":"A"},{"id":"b","title":"B"}]}}"#), 1);
        let c = c.assign("a", "w1", "일", "run1", 2).assign("b", "w2", "일2", "run1", 2);
        assert_eq!(c.step("a").unwrap().status(), FlowStatus::Running);
        let c = c.finish("a", "w1", "run1", FLOW_ASKING, 3);
        assert_eq!(c.step("a").unwrap().status(), FlowStatus::Attention);
        assert_eq!(c.asking_sessions(), vec!["w1"]);
        let c = c.resume_asking("w1", 4);
        assert_eq!(c.step("a").unwrap().status(), FlowStatus::Running);
        let c = c.settle_session("w1", FLOW_DONE, 5);
        assert_eq!(c.step("a").unwrap().status(), FlowStatus::Done);
        assert_eq!(c.active_sessions(), vec!["w2"]);
        let c = c.stop_sessions(&["w2".to_string()], 6);
        assert_eq!(c.step("b").unwrap().status(), FlowStatus::Attention);
        // 새 실행의 같은 세션 지시는 낡은 중단 기록을 지움
        let c2 = c.assign("a", "w2", "새 일", "run2", 7);
        assert!(c2.step("b").unwrap().tasks.is_empty());
        let c3 = c.clear_attention("b", 8);
        assert_eq!(c3.step("b").unwrap().status(), FlowStatus::Waiting);
        let d = c.delete("a", 9);
        assert!(d.step("a").is_none());
    }

    #[test]
    fn plan_parse_merge_and_card_close() {
        let workers = vec![("w1".to_string(), "front".to_string(), "UI".to_string()), ("w2".to_string(), "back".to_string(), String::new())];
        let raw = "```json\n{\"summary\":\"나눔\",\"assignments\":[{\"sessionId\":\"w1\",\"task\":\"화면\",\"stepId\":\"s1\"},{\"sessionId\":\"w1\",\"task\":\"버튼\"},{\"sessionId\":\"x\",\"task\":\"무시\"},{\"sessionId\":\"w2\",\"task\":\"\"}],\"directAnswer\":\"\"}\n```";
        let p = parse_plan(raw, &workers).unwrap();
        assert_eq!(p.items.len(), 1);
        assert_eq!(p.items[0].task, "화면\n\n버튼");
        assert_eq!(p.items[0].role, "UI");
        assert_eq!(p.items[0].step_id, "s1");
        assert!(parse_plan("JSON 아님", &workers).is_none());

        let view = FolderPlanView { state: "running".into(), summary: "나눔".into(), items: p.items };
        let text = format!("{}\n\n🔄 팀 세션이 작업 중입니다...", encode_plan(&view));
        let (back, rest) = extract_plan(&text);
        assert_eq!(back.as_ref(), Some(&view));
        assert!(rest.starts_with("🔄"));
        let closed = close_folder(&text, CANCELLED);
        let (v, rest) = extract_plan(&closed);
        let v = v.unwrap();
        assert_eq!(v.state, "cancelled");
        assert_eq!(v.items[0].status, "cancelled");
        assert_eq!(rest, CANCELLED);
    }

    #[test]
    fn previous_stop_is_mentioned() {
        assert_eq!(with_previous_notice(Some("이전"), false, "이번"), "이번");
        let t = with_previous_notice(Some("이전"), true, "이번");
        assert!(t.contains("직전 지시: 이전") && t.ends_with("이번 지시: 이번"));
        assert!(plan_prompt("/p", "- a", "지시", None).contains("chart.add"));
    }

    #[test]
    fn settle_outcome_treats_blocked_verdict_as_failed() {
        let (st, plan, _) = settle_outcome(FLOW_DONE, "시도함\n[결과] 막힘 — 권한 없음");
        assert_eq!((st.as_str(), plan), (FLOW_FAILED, "error"));
        let (st, plan, body) = settle_outcome(FLOW_DONE, "끝\n[결과] 완료 — 테스트 통과");
        assert_eq!((st.as_str(), plan, body.contains("완료")), (FLOW_DONE, "done", true));
        let (st, plan, body) = settle_outcome(FLOW_DONE, "  ");
        assert_eq!((st.as_str(), plan, body.as_str()), (FLOW_DONE, "done", "(응답 없음)"));
    }

    #[test]
    fn settle_outcome_keeps_asking_and_stopped_apart() {
        let (st, plan, body) = settle_outcome(FLOW_ASKING, "어느 파일?");
        assert_eq!((st.as_str(), plan), (FLOW_ASKING, "done"));
        assert!(body.starts_with(ASKED_PREFIX) && body.ends_with("어느 파일?"));
        let (st, plan, _) = settle_outcome(FLOW_STOPPED, "");
        assert_eq!((st.as_str(), plan), (FLOW_STOPPED, "cancelled"));
        let (st, plan, _) = settle_outcome(FLOW_FAILED, "오류");
        assert_eq!((st.as_str(), plan), (FLOW_FAILED, "error"));
    }

    #[test]
    fn summarize_waits_for_pending_and_questions() {
        assert!(ready_to_summarize(0, 0));
        assert!(!ready_to_summarize(0, 1), "질문 답 대기 중이면 취합 보류");
        assert!(!ready_to_summarize(1, 0));
    }

    #[test]
    fn round_stops_only_when_every_sub_failed() {
        assert!(!round_all_failed(&[]));
        assert!(round_all_failed(&[true, true]));
        assert!(!round_all_failed(&[true, false]));
    }

    #[test]
    fn sub_instruction_carries_verdict_rule_and_task() {
        let s = sub_instruction("  버튼 색 바꾸기 ");
        assert!(s.starts_with("버튼 색 바꾸기"));
        assert!(s.contains("[결과] 완료|막힘|실패"));
        assert!(s.contains("git commit·push·태그"));
    }
}
