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

const item = (...kids) => el('li', {}, ...kids);

test('번호 목록: 브라우저가 그리는 번호를 글자로 붙임 (1번/2번 선택지)', () => {
  const m = claudeMessage(el('div', { cls: ['standard-markdown'] },
    el('p', { text: '1번이나 2번으로 알려주세요.' }),
    el('ol', {}, item(el('strong', { text: '먼저 설치', inline: true })), item(el('p', { text: '바로 다음 작업' })))));
  assert.strictEqual(load().replyText(m), '1번이나 2번으로 알려주세요.\n\n1. **먼저 설치**\n2. 바로 다음 작업');
});

test('번호 목록: 시작 번호와 항목의 value 를 따름', () => {
  const ol = el('ol', { attrs: { start: '3' } }, item(el('span', { text: '셋', inline: true })), el('li', { attrs: { value: '7' }, text: '일곱' }), el('li', { text: '여덟' }));
  assert.strictEqual(load().rowText(el('div', {}, ol)), '3. 셋\n7. 일곱\n8. 여덟');
});

test('글머리 목록은 - 로 읽음', () => {
  const ul = el('ul', {}, el('li', { text: '가' }), el('li', { text: '나' }));
  assert.strictEqual(load().rowText(el('div', {}, ul)), '- 가\n- 나');
});

test('ChatGPT·Gemini: 목록이 있으면 구조를 살리고, 없으면 innerText 그대로', () => {
  const withList = el('div', {}, el('ol', {}, el('li', { text: '예' }), el('li', { text: '아니요' })));
  withList.querySelector = s => withList.querySelectorAll(s)[0] || null;
  withList.innerText = '예\n아니요';
  assert.strictEqual(load().plainReplyText(withList), '1. 예\n2. 아니요');
  const plain = el('div', {});
  plain.querySelector = () => null;
  plain.innerText = ' 그대로 ';
  assert.strictEqual(load().plainReplyText(plain), '그대로');
});

test('하위 목록은 들여쓰고 번호 목록과 섞어도 순서를 유지', () => {
  const inner = el('ol', {}, el('li', { text: '안' }));
  const ul = el('ul', {}, el('li', { text: '밖' }, inner), el('li', { text: '다음' }));
  assert.strictEqual(load().rowText(el('div', {}, ul)), '- 밖\n  1. 안\n- 다음');
});

test('제목·굵은 글씨·인라인 코드·링크·인용·구분선을 마크다운으로 남김', () => {
  const body = el('div', {},
    el('h2', { text: '제목' }),
    el('p', {}, el('span', { text: '앞 ', inline: true }), el('strong', { text: '굵게', inline: true }),
      el('span', { text: ' ', inline: true }), el('code', { text: 'a.kt', inline: true }),
      el('span', { text: ' ', inline: true }), el('a', { text: '문서', inline: true, attrs: { href: 'https://a.com/x' } })),
    el('blockquote', {}, el('p', { text: '인용' })),
    el('hr', {}));
  assert.strictEqual(load().rowText(body), '## 제목\n\n앞 **굵게** `a.kt` [문서](https://a.com/x)\n\n> 인용\n\n---');
});

test('코드 블록 안에는 기호를 붙이지 않음', () => {
  const pre = el('pre', {}, el('code', { inline: true }, el('b', { text: 'x = 1', inline: true })));
  assert.strictEqual(load().rowText(el('div', {}, pre)), '```\nx = 1\n```');
});
