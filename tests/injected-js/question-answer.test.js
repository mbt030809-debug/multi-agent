// Claude Code 웹 질문 카드의 해석과 답하기를 함께 시험.
// 가짜 화면은 2026-12-01 실기기에서 저장한 단일 선택 카드 구조를 본뜸. 복수 선택 표시와 '기타' 입력칸은 추정.
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

/** 필요한 선택자만 지원하는 작은 가짜 요소: 태그, .class, [속성] 과 쉼표 */
function el(tag, attrs = {}, ...kids) {
  const node = {
    tagName: tag.toUpperCase(), attrs: { ...attrs }, parentElement: null, disabled: false,
    children: kids.filter(k => typeof k !== 'string'),
    get textContent() { return kids.map(k => (typeof k === 'string' ? k : k.textContent)).join(''); },
    getAttribute: name => (name in node.attrs ? node.attrs[name] : null),
    matches(selector) {
      return selector.split(',').some(one => {
        const m = /^\s*([a-z]*)((?:\.[\w-]+|\[[\w-]+(?:="[^"]*")?\])*)\s*$/i.exec(one);
        if (!m) return false;
        if (m[1] && m[1].toUpperCase() !== node.tagName) return false;
        return (m[2].match(/\.[\w-]+|\[[^\]]+\]/g) || []).every(part => {
          if (part[0] === '.') return (node.attrs.class || '').split(' ').includes(part.slice(1));
          const [name, value] = part.slice(1, -1).split('=');
          return name in node.attrs && (value === undefined || node.attrs[name] === value.replace(/"/g, ''));
        });
      });
    },
    querySelectorAll(selector) {
      return node.children.flatMap(c => (c.matches(selector) ? [c] : []).concat(c.querySelectorAll(selector)));
    },
    querySelector: selector => node.querySelectorAll(selector)[0] || null,
    closest(selector) { return node.matches(selector) ? node : node.parentElement && node.parentElement.closest(selector); },
    focus() {},
    dispatchEvent() {},
  };
  node.children.forEach(c => { c.parentElement = node; });
  return node;
}

/**
 * questions: [{ question, labels, multi, selected }]
 * advanceOnClick: 단일 선택에서 누르자마자 다음 질문으로 넘어감
 */
function screen(questions, { advanceOnClick = false, submitWorks = true, hasInput = true } = {}) {
  let index = 0, card = null;
  const log = [], sent = [];
  const queue = [];
  let result = null;

  function render() {
    const q = questions[index];
    if (!q) { card = null; return; }
    const chosen = new Set(q.selected || []);
    let otherOn = false, typed = '';
    const buttons = [];
    const submit = el('button', {}, index < questions.length - 1 ? '다음' : '제출', 'Ctrl⏎Enter');
    const input = el('input', { type: 'text' });
    Object.defineProperty(input, 'value', { set(v) { typed = v; refresh(); }, get: () => typed });
    const answers = el('div', { class: 'epitaxy-question-answers' });
    function refresh() {
      buttons.forEach((b, i) => { b.attrs['aria-pressed'] = String(i === q.labels.length ? otherOn : chosen.has(i)); });
      submit.disabled = !(chosen.size || (otherOn && typed));
      if (otherOn && hasInput && !answers.children.includes(input)) { answers.children.push(input); input.parentElement = answers; }
    }
    function press(i) {
      const other = i === q.labels.length;
      log.push(other ? '기타' : `선택 ${q.labels[i]}`);
      if (q.multi) {
        if (other) otherOn = !otherOn; else if (chosen.has(i)) chosen.delete(i); else chosen.add(i);
      } else {
        chosen.clear(); otherOn = other; if (!other) chosen.add(i);
        if (advanceOnClick && !other) { sent.push([q.labels[i]]); index++; render(); return; }
      }
      refresh();
    }
    q.labels.concat(null).forEach((label, i) => {
      const mark = el('span', { class: q.multi ? 'epitaxy-checkbox-mark' : 'epitaxy-radio-mark' });
      const attrs = { 'data-question-answer': '', 'aria-pressed': 'false' };
      const button = label === null
        ? el('button', { ...attrs, 'aria-label': '기타' })
        // 실제 카드처럼 설명 칸에 이름이 한 번 더 있음
        : el('button', attrs, mark, el('div', {}, el('div', {}, label), el('div', {}, label)));
      button.press = () => press(i);
      buttons.push(button);
      answers.children.push(label === null ? el('div', {}, button, mark) : button);
      answers.children[answers.children.length - 1].parentElement = answers;
    });
    const skip = el('button', {}, '건너뛰기');
    submit.press = () => {
      log.push('제출');
      if (!submitWorks) return;
      sent.push([...chosen].map(i => q.labels[i]).concat(otherOn ? [typed] : []));
      index++; render();
    };
    card = el('div', { 'data-approval-card-root': '', 'aria-label': q.question },
      answers, el('button', { 'aria-label': '다음 질문 표시' }), skip, submit);
    refresh();
  }
  render();

  const context = {
    queryAllDeep: selector => (card ? card.querySelectorAll(selector) : []),
    fullClick: target => target.press(),
    report: r => { result = r; },
    setTimeout: f => queue.push(f),
    HTMLTextAreaElement: function () {}, HTMLInputElement: function () {},
    Event: function () {}, document: {},
  };
  context.HTMLInputElement.prototype = {};
  Object.defineProperty(context.HTMLInputElement.prototype, 'value', { set(v) { this.value = v; } });
  vm.createContext(context);
  vm.runInContext(sharedScript('QUESTION_CARD_JS') + sharedScript('ANSWER_FLOW_JS'), context);
  return {
    read: () => context.questionCard(),
    answer(question, idxs, text = '') {
      result = null; log.length = 0;
      context.runAnswer(question, idxs, text);
      for (let i = 0; queue.length && i < 100; i++) queue.shift()();
      return { status: result && result.status, log: [...log] };
    },
    sent,
  };
}

const fruit = { question: '좋아하는 과일은?', labels: ['사과', '바나나'] };
const color = { question: '색을 모두 골라줘', labels: ['빨강', '파랑', '초록'], multi: true };

test('질문·선택지·선택 상태를 읽고 radio 표시가 있으면 단일 선택', () => {
  const card = screen([{ ...fruit, selected: [0] }]).read();
  assert.strictEqual(card.question, '좋아하는 과일은?');
  assert.strictEqual(card.multiSelect, false);
  assert.deepStrictEqual([...card.options.map(o => [o.label, o.description, o.selected])], [['사과', '', true], ['바나나', '', false]].map(x => x));
  assert.strictEqual(screen([color]).read().multiSelect, true);
});

test('복수 선택은 고른 것을 모두 선택해 보냄', () => {
  const s = screen([color]);
  assert.deepStrictEqual(s.answer(color.question, [0, 2]), { status: 'ok', log: ['선택 빨강', '선택 초록', '제출'] });
  assert.deepStrictEqual(s.sent, [['빨강', '초록']]);
});

test('이미 선택된 것은 다시 누르지 않고, 고르지 않은 선택은 해제', () => {
  const s = screen([{ ...color, selected: [0, 1] }]);
  assert.deepStrictEqual(s.answer(color.question, [0, 2]), { status: 'ok', log: ['선택 파랑', '선택 초록', '제출'] });
  assert.deepStrictEqual(s.sent, [['빨강', '초록']]);
});

test('웹에 이미 고른 상태 그대로면 바로 제출', () => {
  const s = screen([{ ...fruit, selected: [0] }]);
  assert.deepStrictEqual(s.answer(fruit.question, [0]), { status: 'ok', log: ['제출'] });
});

test('단일 선택에 두 개를 보내면 아무것도 누르지 않음', () => {
  assert.deepStrictEqual(screen([fruit]).answer(fruit.question, [0, 1]), { status: 'single', log: [] });
  assert.deepStrictEqual(screen([fruit]).answer(fruit.question, [0], '직접'), { status: 'single', log: [] });
});

test('사용자가 본 질문과 다르면 아무것도 누르지 않음', () => {
  assert.deepStrictEqual(screen([color]).answer(fruit.question, [0]), { status: 'mismatch', log: [] });
});

test('질문 2개는 차례로 답하며 앞의 답이 다음 질문을 누르지 않음', () => {
  const s = screen([fruit, color]);
  assert.strictEqual(s.answer(fruit.question, [1]).status, 'ok');
  assert.strictEqual(s.read().question, color.question);
  assert.strictEqual(s.answer(color.question, [1]).status, 'ok');
  assert.deepStrictEqual(s.sent, [['바나나'], ['파랑']]);
});

test('누르자마자 넘어가면 다음 질문의 제출은 누르지 않음', () => {
  const s = screen([fruit, color], { advanceOnClick: true });
  assert.deepStrictEqual(s.answer(fruit.question, [0]), { status: 'ok', log: ['선택 사과'] });
  assert.deepStrictEqual(s.sent, [['사과']]);
});

test('직접 입력은 기타를 고른 뒤 입력해 보냄', () => {
  const single = screen([{ ...fruit, selected: [0] }]);
  assert.deepStrictEqual(single.answer(fruit.question, [], '포도'), { status: 'ok', log: ['기타', '제출'] });
  assert.deepStrictEqual(single.sent, [['포도']]);
  const multi = screen([color]);
  assert.strictEqual(multi.answer(color.question, [1], '보라').status, 'ok');
  assert.deepStrictEqual(multi.sent, [['파랑', '보라']]);
});

test('제출해도 그대로거나 입력칸이 없으면 성공으로 알리지 않음', () => {
  assert.strictEqual(screen([fruit], { submitWorks: false }).answer(fruit.question, [0]).status, 'stuck');
  assert.strictEqual(screen([fruit], { hasInput: false }).answer(fruit.question, [], '포도').status, 'noinput');
});
