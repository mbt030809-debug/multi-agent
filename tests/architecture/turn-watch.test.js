// 턴을 지켜보는 루프는 실제 PTY 가 있어야 돌므로, 이어 읽기와 화면 재사용의 연결 지점을 소스에서 확인
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const source = fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app/terminal/CliPtyBridge.kt'), 'utf8');
const start = source.indexOf('val screens = ScreenWatch(');
const loop = source.slice(source.indexOf('while (managed.session.isRunning) {', start), source.indexOf('if (cancelled()) {\n                    withContext', start));

test('확인 간격은 0.25초 그대로다', () => {
  assert.match(loop, /^while \(managed\.session\.isRunning\) \{\s*delay\(250\)/);
});

test('지켜보는 동안에는 기록을 처음부터 다시 읽지 않는다', () => {
  assert.ok(!/linesAfter\(|parseTurnLines\(|parseTurn\(|parseTranscriptTurn\(|backgroundState\(/.test(loop));
  assert.equal(loop.split('tail.read(').length - 1, 4);
  // 이어 읽는 상태는 턴마다 새로 만들어 다른 세션이나 다음 턴으로 넘어가지 않음
  // (예외 하나: 턴이 끝난 뒤 백그라운드 작업을 지켜보는 것은 CLI 를 켠 동안 이어 읽음)
  assert.equal(source.split('TranscriptTail(').length - 1, 2);
  assert.equal(source.split('val follow = TranscriptTail(kind)').length - 1, 1);
  assert.ok(source.slice(start, start + 400).includes('val tail = TranscriptTail(managed.kind)'));
});

test('마지막 답은 기록을 처음부터 다시 읽어 만든다', () => {
  const end = source.slice(source.indexOf('val finalLines = linesAfter(file, offset)', start));
  assert.ok(end.slice(0, 300).includes('turn = parseTurnLines(managed.kind, finalLines)'));
});

test('화면은 바뀐 횟수를 먼저 읽고 꺼낸다', () => {
  assert.ok(!/visibleScreenLines|CliTuiParser\./.test(loop));
  assert.ok(loop.includes('screens.at(managed.screenChanges.get())'));
  const changed = source.slice(source.indexOf('override fun onTextChanged'), source.indexOf('override fun onTitleChanged'));
  assert.ok(changed.includes('screenChanges.incrementAndGet()'));
});

test('화면이 그대로여도 시간에 달린 판정은 확인할 때마다 한다', () => {
  // 화면·기록이 그대로라는 이유로 확인을 건너뛰는 continue 가 없어야 함 (답 전달, 질문, 선택 창, 백그라운드 대기뿐)
  assert.equal((loop.match(/\bcontinue\b/g) || []).length, 4);
  const order = [
    'backgroundWait.nextCheck(background)', 'wait.screen(managed.lastUpdateMs, now)', 'managed.questionReply',
    'detectAgyConversationForPrompt(', 'screens.at(',
    // 취소·한도 초과는 질문·선택 창보다 먼저 봄: 뒤에 두면 창이 떠 있는 동안 취소되지 않아 오케 워커가 자리를 비우지 않음
    'wait.cancelSettled(cancelled(), now)', 'screen.agyQuotaMenu', 'val question = turn.question', 'val midOverlay = screen.overlay',
    'backgroundWait.waiting(background, now)', 'wait.next(now,',
  ].map((part) => loop.indexOf(part));
  assert.ok(order.every((at) => at >= 0), String(order));
  assert.deepEqual(order, [...order].sort((a, b) => a - b));
});
