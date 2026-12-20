// Kotlin 시험을 Termux 에서 돌릴 수 없어, 답변 중 AI·모델 바꾸기 연결을 소스에서 확인
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const read = (file) => fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app', file), 'utf8');

test('답변 중에도 알림 없이 AI 를 바꿀 수 있다', () => {
  const screen = read('ui/MainScreen.kt');
  assert.ok(!screen.includes('답변이 끝난 뒤 바꿔'));
  assert.match(screen, /onChangeAi = \{\s*aiPickerSessionId = targetSess\.id/);
});

test('진행 중인 전송의 AI 를 기록하고, 다음 글은 새로 고른 AI 로 보낸다', () => {
  const runner = read('chat/ChatRunner.kt');
  assert.ok(runner.includes('RunningSend(it, targetConn, session.connectionId)'));
  assert.ok(runner.includes('sendInternal(latest, selectedConn(sessionId, conn), next'));
  assert.ok(runner.includes('val running = runningConn(session.id, cancelledJob, conn)'));
});

test('오케 메인은 매 턴 지금 고른 모델을 쓴다', () => {
  const engine = read('orch/v2/OrchV2Engine.kt');
  assert.ok(engine.includes('modelWithEffort(session.selectedModel, session.selectedEffort'));
  assert.ok(engine.includes('val base = host.mainConnection(folderId) ?: conn'));
});
