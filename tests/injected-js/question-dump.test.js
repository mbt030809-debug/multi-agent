// 질문 카드 진단 덤프: 구조·속성·아이콘 글자를 남기고 대화 영역은 포함하지 않는지 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

const textNode = value => ({ nodeType: 3, nodeValue: value });
function el(tag, attrs, ...childNodes) {
  const node = {
    nodeType: 1, tagName: tag.toUpperCase(), childNodes, parentElement: null, hasTranscript: false,
    attributes: Object.entries(attrs).map(([name, value]) => ({ name, value })),
    get textContent() { return childNodes.map(c => (c.nodeType === 3 ? c.nodeValue : c.textContent)).join(''); },
    querySelector() { return this.hasTranscript ? {} : null; },
  };
  childNodes.forEach(c => { c.parentElement = node; });
  return node;
}

function dump(buttons) {
  const context = { queryAllDeep: () => buttons };
  vm.createContext(context);
  vm.runInContext(sharedScript('CARD_DUMP_JS'), context);
  return context.dumpQuestionCard();
}

test('카드의 속성과 아이콘 글자를 남기고 대화가 있는 바깥 영역은 빼놓음', () => {
  const option = el('button', { type: 'button', 'aria-pressed': 'true', style: 'x' }, textNode(''), textNode('빨강'));
  const skip = el('button', {}, textNode('건너뛰기'));
  const card = el('div', { 'data-testid': 'q' }, textNode('색은?'), option, skip);
  const page = el('main', {}, textNode('대화 내용'), card);
  page.hasTranscript = true;

  const result = dump([skip]);

  assert.ok(result.startsWith('div data-testid=q\n "색은?"\n button type=button aria-pressed=true\n  "{U+E001}"\n  "빨강"'), result);
  assert.ok(!result.includes('대화 내용') && !result.includes('style'));
});

test('질문 카드가 없으면 빈 글', () => {
  assert.strictEqual(dump([]), '');
});
