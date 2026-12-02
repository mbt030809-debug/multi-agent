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
