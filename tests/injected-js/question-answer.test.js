// 질문 카드에 답하는 순서를 가짜 카드로 시험 (실제 claude.ai 화면 구조는 확인하지 않음)
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

/**
 * 2026-12-01 실기기 진단 로그의 카드를 본뜸: 선택하면 그 버튼의 이름을 더는 읽을 수 없어
 * 카드를 다시 해석하면 선택지가 빠지고 질문 글에 섞임. 제출은 선택·입력 전에는 비활성.
 * advanceOnClick: 선택지를 누르면 바로 다음 질문으로 넘어감
 * submitWorks: 제출 버튼을 누르면 카드가 넘어감
 */
function run({ idxs = [], text = '', advanceOnClick = false, submitWorks = true, hasInput = true } = {}) {
  const queue = [], log = [], selected = new Set();
  let question = '첫 질문', otherOpen = false, typed = false, result = null;
  const labels = ['빨강', '파랑', '초록'];
  const card = { isConnected: true, get textContent() { return question + labels.join('') + '건너뛰기제출'; } };
  const options = labels.map((label, i) => ({ label, el: { isConnected: true, i } }));
  const context = {
    findCard() {
      const opts = options.filter((_, i) => !selected.has(i));
      return { card, opts, question: [question, ...[...selected].map(i => labels[i])].join(' ') };
    },
    clickOption(el) {
      selected.add(el.i);
      log.push(`선택 ${el.i}`);
      if (advanceOnClick) question = '둘째 질문';
    },
    hasSkipButton: () => true,
    findSubmit: () => (selected.size || typed ? {} : null),
    fullClick() { log.push('제출'); if (submitWorks) question = '둘째 질문'; },
    findInput: () => (hasInput && otherOpen ? {} : null),
    openOther() { otherOpen = true; log.push('기타'); return true; },
    setInput: (_, value) => { typed = true; log.push(`입력 ${value}`); },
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

test('선택한 버튼의 이름이 사라져도 나머지를 마저 고르고 한 번 제출', () => {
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

test('선택과 직접 입력을 함께 보내면 선택지를 누른 뒤 기타에 입력한 글만 넣음', () => {
  assert.deepStrictEqual(run({ idxs: [0, 2], text: '추가' }), { status: 'ok', log: ['선택 0', '선택 2', '기타', '입력 추가', '제출'] });
});

test('입력칸이 끝내 없으면 한 번만 기타를 누르고 실패로 끝남', () => {
  assert.deepStrictEqual(run({ text: '다른 답', hasInput: false }), { status: 'noinput', log: ['기타'] });
});
