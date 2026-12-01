// 질문 카드에 답하는 순서를 가짜 카드로 시험 (실제 claude.ai 화면 구조는 확인하지 않음)
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

/**
 * advanceOnClick: 선택지를 누르면 바로 다음 질문으로 넘어감
 * submitWorks: 제출 버튼을 누르면 카드가 넘어감
 */
function run({ idxs = [], text = '', advanceOnClick = false, submitWorks = true, hasInput = true } = {}) {
  const queue = [], log = [];
  let question = '첫 질문', renders = 0, otherOpen = false, result = null;
  const context = {
    // 부를 때마다 새로 그려진 카드를 돌려줌: 이전에 읽은 카드를 누르면 실패
    findCard() {
      const id = ++renders;
      return { id, question, card: {}, opts: ['가', '나'].map(label => ({ label })) };
    },
    clickOption(card, i) {
      assert.strictEqual(card.id, renders, '다시 읽지 않은 카드를 누름');
      log.push(`선택 ${i}`);
      if (advanceOnClick) question = '둘째 질문';
    },
    findSubmit: () => ({ submit: true }),
    fullClick() { log.push('제출'); if (submitWorks) question = '둘째 질문'; },
    findInput: () => (hasInput && otherOpen ? {} : null),
    openOther() { otherOpen = true; log.push('기타'); return true; },
    setInput: (_, value) => log.push(`입력 ${value}`),
    pressEnter: () => log.push('Enter'),
    outline: () => [],
    report: r => { result = r; },
    setTimeout: f => queue.push(f),
  };
  vm.createContext(context);
  vm.runInContext(sharedScript('ANSWER_FLOW_JS'), context);
  context.runAnswer(idxs, text);
  for (let i = 0; queue.length && i < 100; i++) queue.shift()();
  return { status: result && result.status, log };
}

test('두 개를 고르면 누를 때마다 카드를 다시 읽고 한 번 제출', () => {
  assert.deepStrictEqual(run({ idxs: [0, 1] }), { status: 'ok', log: ['선택 0', '선택 1', '제출'] });
});

test('선택만으로 다음 질문으로 넘어가면 다음 질문의 제출은 누르지 않음', () => {
  assert.deepStrictEqual(run({ idxs: [1], advanceOnClick: true }), { status: 'ok', log: ['선택 1'] });
});

test('두 개를 골랐는데 첫 선택에서 넘어가면 성공으로 알리지 않음', () => {
  assert.deepStrictEqual(run({ idxs: [0, 1], advanceOnClick: true }), { status: 'changed', log: ['선택 0'] });
});

test('제출해도 카드가 그대로면 성공으로 알리지 않음', () => {
  assert.strictEqual(run({ idxs: [0], submitWorks: false }).status, 'stuck');
});

test('직접 입력은 기타를 연 뒤 입력하고 제출', () => {
  assert.deepStrictEqual(run({ text: '다른 답' }), { status: 'ok', log: ['기타', '입력 다른 답', '제출'] });
});

test('입력칸이 끝내 없으면 한 번만 기타를 누르고 실패로 끝남', () => {
  assert.deepStrictEqual(run({ text: '다른 답', hasInput: false }), { status: 'noinput', log: ['기타'] });
});
