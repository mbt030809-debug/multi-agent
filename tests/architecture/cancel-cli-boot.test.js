// Kotlin 시험을 Termux 에서 돌릴 수 없어, 워커 취소 연결을 소스에서 확인
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const read = (file) => fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app', file), 'utf8');

test('CLI 턴은 boot 전에 취소 표를 받고, 입력 직전에 확인한다', () => {
  const pty = read('terminal/CliPtyBridge.kt');
  const begin = pty.indexOf('cancels.begin(sessionId)');
  assert.ok(begin >= 0 && begin < pty.indexOf('booted = boot('));
  assert.match(pty, /if \(cancelled\(\)\) \{[^}]*return@withLock cancelledResult\s*\}\s*typePrompt\(managed\.session, trimmedPrompt\)/);
});

test('PTY 가 없을 때의 취소도 기억한다', () => {
  const pty = read('terminal/CliPtyBridge.kt');
  assert.match(pty, /val pending = cancels\.cancel\(sessionId\)\s*val managed = ptys\[sessionId\] \?: return pending/);
  assert.ok(!pty.includes('managed.cancelled'));
});
