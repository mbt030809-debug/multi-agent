// Kotlin 시험을 Termux 에서 돌릴 수 없어, 화면·서비스의 연결 지점을 소스에서 확인
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const read = (file) => fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app', file), 'utf8');

test('답 이어받기를 확정하는 세 곳이 대기열을 이어 보낸다', () => {
  const screen = read('ui/MainScreen.kt');
  assert.ok(screen.includes('if (resolvedChecking) continueQueueAfterSettled(sessionId)'));
  assert.equal(screen.split('continueQueueAfterSettled(sess.id)').length - 1, 2);
});

test('시스템이 다시 만든 서비스는 foreground 를 걸기 전에 끝난다', () => {
  const service = read('service/AgentKeepAliveService.kt');
  const guard = service.indexOf('if (intent == null)');
  assert.ok(guard > 0 && guard < service.indexOf('startForeground(NOTIFICATION_ID'));
  assert.ok(!/return[^\n]*START_STICKY/.test(service));
});
