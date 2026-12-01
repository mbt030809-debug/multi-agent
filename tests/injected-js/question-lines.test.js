// 질문 카드의 글줄 정리: 선택 표시(아이콘 글꼴·낱자 한자)가 선택지나 질문으로 읽히지 않는지 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

function lines(innerText) {
  const context = {};
  vm.createContext(context);
  vm.runInContext(sharedScript('CARD_LINES_JS'), context);
  return [...context.lns({ innerText })];
}

test('아이콘 글꼴 글자와 낱자 한자 줄은 뺌', () => {
  assert.deepStrictEqual(lines('\n빨강'), ['빨강']);
  assert.deepStrictEqual(lines('字\n  파랑 \n\n설명'), ['파랑', '설명']);
  assert.deepStrictEqual(lines(''), []);
});

test('두 글자 이상의 한자와 보통 글은 그대로 둠', () => {
  assert.deepStrictEqual(lines('漢字\nA\n1'), ['漢字', 'A', '1']);
});
