// docs/ARCHITECTURE.md 의 의존 방향을 지키는지 검사
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const ROOT = path.join(__dirname, '../../app/src/main/java/com/mbta/app');

function sources(dir) {
  return fs.readdirSync(path.join(ROOT, dir), { recursive: true })
    .filter(name => name.endsWith('.kt'))
    .map(name => ({ name: `${dir}/${name}`, lines: fs.readFileSync(path.join(ROOT, dir, name), 'utf8').split('\n') }));
}

function violations(dir, pattern) {
  return sources(dir).flatMap(f => f.lines
    .map((line, i) => ({ line, at: `${f.name}:${i + 1}` }))
    .filter(x => !x.line.trim().startsWith('//') && !x.line.trim().startsWith('*') && pattern.test(x.line))
    .map(x => `${x.at}  ${x.line.trim()}`));
}

test('화면은 AI 전송·모델 전환·진행 확인을 직접 부르지 않고 AgentGateway 를 씀', () => {
  const direct = /AiApiClient\.send\(|\bsendPrompt(Suspend)?\(|\bswitchWeb(Model|Effort)\(|\breadWebQuestion\(|\bfetchProgress\(/;
  assert.deepStrictEqual(violations('ui', direct), []);
});

test('화면은 세션 저장을 직접 부르지 않고 SessionRepository 를 씀', () => {
  assert.deepStrictEqual(violations('ui', /\bsaveSessions\(/), []);
});

test('agent·orch·chat·model 은 화면을 참조하지 않음', () => {
  for (const dir of ['agent', 'orch', 'chat', 'model']) {
    assert.deepStrictEqual(violations(dir, /com\.mbta\.app\.ui\./), [], dir);
  }
});

test('chat 은 안드로이드 위젯·컨텍스트를 import 하지 않음 (화면·기기 기능은 ChatEnv 로 받음)', () => {
  assert.deepStrictEqual(violations('chat', /^\s*import\s+android\./), []);
});

test('화면 함수 안의 forEach 에서 return@forEach 로 건너뛰지 않음 (건너뛴 뒤에 기억 칸이 늘면 화면을 다시 그릴 때 ClassCastException 으로 앱이 죽음)', () => {
  // 2026-12-02: FileRefCards 의 `if (!exists) return@forEach` 뒤의 rememberCoroutineScope() 때문에 앱이 열리지 않았음. 카드마다 함수로 나눠 그 안에서 return 함
  const source = fs.readFileSync(path.join(ROOT, 'ui/SessionPane.kt'), 'utf8');
  assert.ok(!source.includes('return@forEach'), 'SessionPane.kt 에 return@forEach 가 있음');
});

test('아래 계층은 위 계층을 참조하지 않음 (model < data·network < agent < chat·orch < ui)', () => {
  const upper = {
    model: /com\.mbta\.app\.(ui|chat|orch|agent|network|data|webview)\./,
    data: /com\.mbta\.app\.(ui|chat|orch|agent)\./,
    network: /com\.mbta\.app\.(ui|chat|orch|agent)\./,
    webview: /com\.mbta\.app\.(ui|chat|orch|agent)\./,
  };
  for (const [dir, pattern] of Object.entries(upper)) {
    assert.deepStrictEqual(violations(dir, pattern), [], dir);
  }
});

test('화면이 웹 브리지를 직접 부르는 곳은 늘리지 않음 (줄이는 중: docs/ARCHITECTURE.md 웹 브리지 경계 정리)', () => {
  // 2026-12-06 기준 직접 호출 수(1~4단계 완료). 화면은 WebQueries·WebHost·AgentGateway 만 씀
  const BASELINE = 0;
  const direct = violations('ui', /\b(headlessWebBridge|webBridge)\??\.(?!queries\b)\w+/);  // .queries 는 읽기 조회 창구(WebQueries)
  assert.ok(direct.length <= BASELINE, `화면의 웹 브리지 직접 호출 ${direct.length}곳 (기준 ${BASELINE})\n${direct.join('\n')}`);
});

test('debug 패키지는 앱 시작 지점(MainActivity)에서만 import 되고, 그 밖의 본 코드는 debug 를 참조하지 않음', () => {
  const pattern = /com\.mbta\.app\.debug\./;
  const allowed = ['MainActivity.kt'];
  const hits = [];
  const walk = (dir) => fs.readdirSync(path.join(ROOT, dir), { recursive: true })
    .filter(n => n.endsWith('.kt')).map(n => `${dir}${dir ? '/' : ''}${n}`);
  for (const name of walk('')) {
    if (name.startsWith('debug/') || allowed.includes(name)) continue;
    fs.readFileSync(path.join(ROOT, name), 'utf8').split('\n').forEach((line, i) => {
      if (!line.trim().startsWith('//') && !line.trim().startsWith('*') && pattern.test(line)) hits.push(`${name}:${i + 1}`);
    });
  }
  assert.deepStrictEqual(hits, []);
  const main = fs.readFileSync(path.join(ROOT, 'MainActivity.kt'), 'utf8');
  assert.strictEqual((main.match(/com\.mbta\.app\.debug\./g) || []).length, 1, 'MainActivity 는 DebugHook.install 한 줄만');
});

test('debug 패키지는 저장·전송 경로를 직접 부르지 않고 읽기 창구(AppProbe)·시험 세션 변경만 씀', () => {
  const direct = /AiApiClient\.send\(|\bsaveSessions\(|GitBridgeClient\.|HeadlessWebBridge/;
  assert.deepStrictEqual(violations('debug', direct), []);
});

test('본 코드의 이벤트 알림은 AppEvents.emit 한 줄 진입점만 쓰고 debug 의 로그를 직접 부르지 않음', () => {
  for (const dir of ['orch', 'chat', 'ui', 'model']) {
    assert.deepStrictEqual(violations(dir, /\bDebugLog\b|\bDebugHook\b/), [], dir);
  }
});

test('chat·orch·model 은 AppProbe(화면 창구)를 쓰지 않음', () => {
  for (const dir of ['chat', 'orch', 'model']) {
    assert.deepStrictEqual(violations(dir, /\bAppProbe\b/), [], dir);
  }
});

// 오케 v2 (docs/ORCH_V2.md): S1–S3 은 순수 코드만. 기존 흐름에서 부르지 않음 (S4 에서 기능 플래그로 연결)
test('오케 v2 순수 계층(model/orch2)은 안드로이드·화면·저장 계층을 참조하지 않음', () => {
  assert.deepStrictEqual(violations('model/orch2', /^\s*import\s+android\.|com\.mbta\.app\.(ui|chat|orch|agent|network|data|webview)\./), []);
});
test('오케 v2 라우터 규칙(chat/v2)은 안드로이드·화면을 참조하지 않음', () => {
  assert.deepStrictEqual(violations('chat/v2', /^\s*import\s+android\.|com\.mbta\.app\.ui\./), []);
});
test('오케 v2 라우터(orch/v2)는 화면·기존 흐름 오케스트레이터를 참조하지 않음', () => {
  assert.deepStrictEqual(violations('orch/v2', /com\.mbta\.app\.ui\.|\bFolderOrchestrator\b|\bChatRunner\b/), []);
});
test('오케 v2 패키지는 정해진 연결 지점에서만 import 됨 (ChatEnv 진입점, 화면의 엔진 생성, 저장 인터페이스, debug 진단)', () => {
  const v2 = /com\.mbta\.app\.(model\.orch2|chat\.v2|orch\.v2)\b/;
  const allowed = [
    'chat/ChatEnv.kt',            // 진입점 인터페이스 (기본 null)
    'ui/MainScreen.kt',           // 엔진 생성과 화면 창구 (생성 지점은 이 파일 한 곳)
    'data/OrchStore.kt',          // 저장 인터페이스가 이벤트 타입을 씀
    'debug/RouteProbeCommand.kt', // adb 라우터 측정
    'debug/DebugCommands.kt',     // adb v2-on·v2-off·v2-status
  ];
  const hits = [];
  const walk = fs.readdirSync(ROOT, { recursive: true }).filter(n => n.endsWith('.kt'));
  for (const name of walk) {
    const rel = name.split(path.sep).join('/');
    if (/^(model\/orch2|chat\/v2|orch\/v2)\//.test(rel) || allowed.includes(rel)) continue;
    fs.readFileSync(path.join(ROOT, rel), 'utf8').split('\n').forEach((line, i) => {
      if (!line.trim().startsWith('//') && !line.trim().startsWith('*') && v2.test(line)) hits.push(`${rel}:${i + 1}`);
    });
  }
  assert.deepStrictEqual(hits, []);
});
test('채팅 발송의 오케 v2 분기는 ChatRunner 에 한 곳뿐이고 v2 를 직접 참조하지 않음', () => {
  const src = fs.readFileSync(path.join(ROOT, 'chat/ChatRunner.kt'), 'utf8');
  assert.strictEqual((src.match(/env\.orchV2\(\)/g) || []).length, 1);
  assert.deepStrictEqual(violations('chat', /com\.mbta\.app\.(orch\.v2|model\.orch2)\b/).filter(x => !x.startsWith('chat/v2/')), []);
});
