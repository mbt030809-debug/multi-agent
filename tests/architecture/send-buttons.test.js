// Kotlin 시험을 Termux 에서 돌릴 수 없어, 폴더 메인창의 보내기 버튼 2개 연결을 소스에서 확인
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const read = (file) => fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app', file), 'utf8');

test('폴더 메인 입력바는 오케 보내기와 빠르게 보내기를 함께 둔다', () => {
  const pane = read('ui/SessionPane.kt');
  assert.ok(pane.includes('contentDescription = "오케 보내기"'));
  assert.ok(pane.includes('"빠르게 보내기"'));
  assert.ok(pane.includes('submitInput(if (session.isFolderMain) onSendDirect else onSendMessage)'));
  assert.ok(pane.includes('submitAskAnswer(onSendDirect)'));
});

test('빠르게 보내기는 오케를 거치지 않는 sendDirect 로 이어진다', () => {
  assert.ok(read('ui/MainScreen.kt').includes('chatRunner.sendDirect(targetSess, targetConn, text)'));
  const runner = read('chat/ChatRunner.kt');
  assert.ok(runner.includes('afterQueue = true, directMain = true'));
  assert.match(runner, /if \(!directMain\) \{\s*env\.orchV2\(\)/);
});
