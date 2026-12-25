// 질문은 대화 안의 A2UI 카드로만 보임 (사용자 결정, 2026-12-25). 따로 뜨는 질문창을 다시 만들지 않음
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const app = path.join(__dirname, '../../app/src/main/java/com/mbta/app');
const read = (file) => fs.readFileSync(path.join(app, file), 'utf8');

test('질문은 대화 목록 안의 A2UI 카드 하나로 보인다', () => {
  const pane = read('ui/SessionPane.kt');
  const list = pane.slice(pane.indexOf('LazyColumn(\n                state = listState'));
  const card = list.indexOf('item(key = "live_question")');
  assert.ok(card > 0 && card < list.indexOf('items(session.messages.asReversed()'));
  assert.ok(list.slice(card, card + 1200).includes('A2UiBlock('));
  for (const old of ['📋 AI 질문 답변', '선택지 (하나만 선택)', '✎ 기타 (직접 입력)', 'questionPanelOpen', 'sheetFrac']) assert.ok(!pane.includes(old), old);
});

test('질문이 떠 있어도 입력창을 가리지 않는다', () => {
  assert.ok(!/if \(![a-zA-Z]*[qQ]uestion[a-zA-Z]*\) \{\s*androidx\.compose\.runtime\.CompositionLocalProvider/.test(read('ui/SessionPane.kt')));
});

test('앱이 CLI 에게 질문 문구의 모양을 지시하지 않는다', () => {
  assert.ok(!/QUESTION_SYSTEM_PROMPT|AskUserQuestion 을 쓸 때/.test(read('terminal/CliPtyBridge.kt')));
});

test('질문 카드에서 보낸 웹·CLI 답은 내 말풍선으로 남는다', () => {
  assert.strictEqual((read('ui/SessionPane.kt').match(/onQuestionAnswered\(/g) || []).length, 2);
  assert.ok(read('ui/MainScreen.kt').includes('chatRunner.recordQuestionAnswer(targetSess.id, answer)'));
});
