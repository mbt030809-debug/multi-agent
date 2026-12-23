// 질문창 양식은 사용자가 정한 모양. 사용자가 바꾸라고 하지 않았는데 바뀌면 여기서 실패함 (CLAUDE.md "화면 변경")
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const read = (file) => fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app', file), 'utf8');

test('질문창의 크기와 문구가 정해진 양식과 같다', () => {
  const pane = read('ui/SessionPane.kt');
  const start = pane.indexOf('val questionPanelOpen =');
  const panel = pane.slice(start, pane.indexOf('// 입력칸의 글과 첨부를 deliver 로 보냄', start));
  assert.ok(start > 0 && panel.length > 1000);
  assert.deepStrictEqual(panel.match(/heightIn\(max = \d+\.dp\)/g), ['heightIn(max = 300.dp)', 'heightIn(max = 80.dp)']);
  for (const text of ['📋 AI 질문 답변', '선택지 (복수 선택 가능)', '선택지 (하나만 선택)', '✎ 기타 (직접 입력)', '건너뛰기', '답변 전송']) {
    assert.ok(panel.includes(text), text);
  }
});

test('앱이 CLI 에게 질문 문구의 모양을 지시하지 않는다', () => {
  assert.ok(!/QUESTION_SYSTEM_PROMPT|AskUserQuestion 을 쓸 때/.test(read('terminal/CliPtyBridge.kt')));
});

test('질문창에서 보낸 웹·CLI 답은 내 말풍선으로 남는다', () => {
  assert.strictEqual((read('ui/SessionPane.kt').match(/onQuestionAnswered\(/g) || []).length, 2);
  assert.ok(read('ui/MainScreen.kt').includes('chatRunner.recordQuestionAnswer(targetSess.id, answer)'));
});
