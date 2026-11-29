// 2026-11-29 실제 웹 모델 메뉴에서 읽은 항목 글자로 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

const context = {};
vm.createContext(context);
vm.runInContext(sharedScript('MODEL_MATCH_JS'), context);

const gemini = ['자동 모드\n사용자의 요구에 맞게 조정', '일상생활 지원\n4 Hydrogen', '심층 분석\n4 Neon\n신규', '코드 및 복잡한 작업\n4 카본'];
const claude = ['Opus 5.5\n복잡한 작업과 일상 업무를 위해', 'Sonnet 5.5\n간단한 작업에 가장 효율적', 'Haiku 5.5\n가장 빠른 답변'];
const matches = (target, items) => items.filter(i => context.modelMatcher(target)(i));

test('Gemini 웹: 메뉴에 없는 회사 이름 때문에 놓치지 않음', () => {
  assert.deepStrictEqual(matches('Gemini Neon', gemini), [gemini[2]]);
  assert.deepStrictEqual(matches('Gemini Hydrogen', gemini), [gemini[1]]);
});

test('메뉴에 없는 모델은 아무것도 고르지 않음', () => {
  assert.deepStrictEqual(matches('Gemini 2.5 Flash', gemini), []);
  assert.deepStrictEqual(matches('gemini', gemini), []);
});

test('Claude 웹: 짧은 이름으로 해당 항목만 고름', () => {
  for (const [name, i] of [['opus', 0], ['sonnet', 1], ['haiku', 2]]) assert.deepStrictEqual(matches(name, claude), [claude[i]]);
});

test('Gemini 웹: 자동은 자동 모드 항목만 고름', () => {
  assert.deepStrictEqual(matches('자동', gemini), [gemini[0]]);
});
