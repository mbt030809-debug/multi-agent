// 답변 글자 추출(ROW_TEXT_JS)을 실제 Claude 웹에서 확인한 구조를 본뜬 가짜 DOM 으로 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

function el(tag, { cls = [], attrs = {}, text, inline = false } = {}, ...children) {
  const node = {
    nodeType: 1, tagName: tag.toUpperCase(), shadowRoot: null, inline,
    classList: { contains: c => cls.includes(c) },
    getAttribute: n => (n in attrs ? attrs[n] : null),
    childNodes: text === undefined ? children : [{ nodeType: 3, nodeValue: text }, ...children],
  };
  node.childNodes.forEach(c => { c.parentElement = node; });
  const all = () => node.childNodes.filter(c => c.nodeType === 1).flatMap(c => [c, ...c.querySelectorAll('*')]);
  node.querySelectorAll = selector => all().filter(c => selector.split(',').some(s => {
    s = s.trim();
    return s === '*' || (s.startsWith('.') ? c.classList.contains(s.slice(1)) : c.tagName === s.toUpperCase());
  }));
  Object.defineProperty(node, 'textContent', { get: () => node.childNodes.map(c => (c.nodeType === 3 ? c.nodeValue : c.textContent)).join('') });
  return node;
}

function load() {
  const context = { window: { getComputedStyle: n => ({ display: n.inline ? 'inline' : 'block', visibility: 'visible' }) } };
  vm.createContext(context);
  vm.runInContext(sharedScript('ROW_TEXT_JS'), context);
  return context;
}

const claudeMessage = (...body) => el('div', {},
  el('h3', { cls: ['sr-only'], text: 'Claude 응답: 17 + 25 = 42' }),
  el('div', {}, el('div', { text: 'Comparing candidate headline options.' }), ...body),
  el('div', { attrs: { 'data-testid': 'message-actions' } }, el('button', { text: '복사' }), el('time', { text: '7시간 전' })));

test('Claude: 낭독용 제목·진행 문구·버튼 없이 본문만 읽음', () => {
  const m = claudeMessage(el('div', { cls: ['standard-markdown'] }, el('p', { text: '17 + 25 = 42' })));
  assert.strictEqual(load().replyText(m), '17 + 25 = 42');
});

test('Claude: 표는 열을 구분해서 읽음', () => {
  const row = (tag, ...cells) => el('tr', {}, ...cells.map(text => el(tag, { text })));
  const table = el('table', {}, row('th', '원문', '단어 수'), row('td', 'Sip and Unwind', '3'));
  const m = claudeMessage(el('div', { cls: ['standard-markdown'] }, el('p', { text: '결과' }), el('div', {}, table)));
  assert.strictEqual(load().replyText(m), '결과\n\n| 원문 | 단어 수 |\n| --- | --- |\n| Sip and Unwind | 3 |');
});

test('Claude: 본문 영역을 찾지 못하면 메시지 전체에서 낭독용 제목과 버튼을 빼고 읽음', () => {
  const m = claudeMessage(el('p', { text: '본문' }));
  const text = load().replyText(m);
  assert.ok(text.includes('본문'));
  assert.ok(!text.includes('Claude 응답') && !text.includes('복사'));
});

test('Claude: 본문이 나오기 전 생성 중에는 진행 문구를 답으로 보지 않음', () => {
  const m = el('div', { attrs: { 'data-is-streaming': 'true' } }, el('div', { text: '생각하는 중' }));
  assert.strictEqual(load().replyText(m), '');
});
