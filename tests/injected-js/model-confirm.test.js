// Claude Code 웹에서 확인한 모델 변경 확인창(alertdialog) 구조를 본뜬 가짜 화면으로 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

function load(text) {
  const clicked = [];
  const buttons = ['취소', '모델 변경'].map(t => ({ innerText: t, disabled: false, click: () => clicked.push(t) }));
  const dialog = text && { innerText: text, querySelectorAll: () => buttons };
  const context = { queryAllDeep: () => (dialog ? [dialog] : []) };
  vm.createContext(context);
  vm.runInContext(sharedScript('MODEL_CONFIRM_JS'), context);
  return { context, clicked };
}

const asking = '모델을 변경하시겠습니까?\n이 세션은 Sonnet 5.5 모델에 캐시되어 있습니다. Haiku 5.5 모델로 전환하면 사용량이 더 많이 소모됩니다.\n다시 묻지 않기 취소 모델 변경';

test('고른 모델의 확인창이면 모델 변경을 누름', () => {
  const { context, clicked } = load(asking);
  assert.strictEqual(context.confirmModelChange('haiku'), true);
  assert.deepStrictEqual(clicked, ['모델 변경']);
});

test('다른 모델의 확인창이나 관계없는 확인창은 누르지 않음', () => {
  for (const [text, target] of [[asking, 'opus'], ['세션을 삭제하시겠습니까? haiku', 'haiku'], [null, 'haiku']]) {
    const { context, clicked } = load(text);
    assert.strictEqual(context.confirmModelChange(target), false);
    assert.deepStrictEqual(clicked, []);
  }
});

test('남아 있던 확인창은 취소로 닫음', () => {
  const { context, clicked } = load(asking);
  context.dismissModelConfirm();
  assert.deepStrictEqual(clicked, ['취소']);
});
