// Kotlin 시험을 Termux 에서 돌릴 수 없어, 세션 삭제·비우기의 오케 취소 조건을 소스에서 확인
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const src = fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app/ui/MainScreen.kt'), 'utf8');

for (const name of ['deleteSession', 'clearSessionMessages']) {
  test(`${name} 는 모든 세션에서 재시도 대기만 있어도 cancelV2OpenTasks 한다`, () => {
    const start = src.indexOf(`fun ${name}(session: AgentSession)`);
    assert.ok(start >= 0);
    const body = src.slice(start, src.indexOf('forgetSession', start));
    assert.ok(body.includes('cancelV2OpenTasks(session.id)'));
  });
}

test('deleteSession 은 전체 취소 뒤에 오케 기록을 잊고, 엔진에 CLI 기록 삭제를 넘긴다', () => {
  const start = src.indexOf('fun deleteSession(session: AgentSession)');
  const body = src.slice(start, src.indexOf('fun clearSessionMessages', start));
  const cancel = body.indexOf('cancelV2OpenTasks(session.id)');
  const forget = body.indexOf('orchV2Engine.forget(session.id)');
  assert.ok(cancel >= 0 && forget > cancel);
  assert.match(src, /OrchV2Engine\(.*forgetCli = com\.mbta\.app\.terminal\.CliPtyBridge::forgetOrchSessions\)/);
});

test('오케 기록은 세션을 지울 때만 지운다 (앱 시작 때 청소하지 않음)', () => {
  assert.equal(src.match(/orchV2Engine\.forget\(/g).length, 1);
});
