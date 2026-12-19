// 답변 글자 추출(ROW_TEXT_JS)을 실제 Claude 웹에서 확인한 구조를 본뜬 가짜 DOM 으로 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

function el(tag, { cls = [], attrs = {}, text, inline = false, display } = {}, ...children) {
  const node = {
    nodeType: 1, tagName: tag.toUpperCase(), shadowRoot: null, inline, display,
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
  const context = { window: { getComputedStyle: n => ({ display: n.display || (n.inline ? 'inline' : 'block'), visibility: 'visible' }) } };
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

// KaTeX 가 만드는 구조: 낭독용 MathML 과 화면용 글자 조각이 함께 있음
const m = (tag, ...kids) => el(tag, typeof kids[0] === 'string' ? { text: kids[0] } : {}, ...(typeof kids[0] === 'string' ? [] : kids));
const katex = (...row) => el('span', { cls: ['katex'], inline: true },
  el('span', { cls: ['katex-mathml'], inline: true }, m('math', m('semantics', m('mrow', ...row), m('annotation', 'TEX')))),
  el('span', { cls: ['katex-html'], inline: true }, el('span', { text: '조각' }), el('span', { text: '조각' })));
const rm = sub => m('msub', m('mtext', '1RM'), m('mn', sub));

test('수식: 화면용 조각 없이 첨자를 살려 한 줄로 읽음', () => {
  const f = katex(rm('0'), m('mo', '×'), m('mo', '('), m('mn', '1'), m('mo', '+'), m('mi', 'x'), m('mi', '/'), m('mn', '100'),
    m('msup', m('mo', ')'), m('mi', 'k')));
  const block = el('div', { cls: ['math-block'] }, el('span', { cls: ['katex-display'] }, f));
  const body = el('div', {}, el('p', { text: '공식' }), block, el('p', { text: '끝' }));
  assert.strictEqual(load().rowText(body), '공식\n\n1RM₀ × (1 + x/100)ᵏ\n\n끝');
});

test('수식: 문장 안의 수식은 줄을 나누지 않고, 분수·제곱근·음수를 읽음', () => {
  const f = katex(m('mi', 'y'), m('mo', '='), m('mo', '−'), m('mfrac', m('mrow', m('mi', 'a'), m('mo', '+'), m('mi', 'b')), m('mn', '2')),
    m('mo', '+'), m('msqrt', m('mi', 'x')), m('msup', m('mi', 'e'), m('mi', 'θ')));
  const body = el('p', {}, el('span', { text: '값 ', inline: true }), f, el('span', { text: ' 임', inline: true }));
  assert.strictEqual(load().rowText(el('div', {}, body)), '값 y = −(a + b)/2 + √xe^θ 임');
});

test('수식: data-math 가 있으면 LaTeX 원문을 넘기고, 따로 한 줄인 수식은 \\[ \\] 로 감쌈', () => {
  const inline = el('span', { cls: ['math-inline'], inline: true, attrs: { 'data-math': 'R_{보정}' } }, katex(m('mi', 'R')));
  const block = el('div', { cls: ['math-block'], attrs: { 'data-math': 'W = \\frac{a}{b}\n \\times U' } }, el('span', { cls: ['katex-display'] }, katex(m('mi', 'W'))));
  const body = el('div', {}, el('p', {}, el('span', { text: '횟수 ', inline: true }), inline), block);
  assert.strictEqual(load().rowText(body), '횟수 \\(R_{보정}\\)\n\n\\[W = \\frac{a}{b} \\times U\\]');
});

test('수식: data-math 가 없으면 KaTeX annotation 의 원문을 씀', () => {
  const tex = el('annotation', { text: 'x^2', attrs: { encoding: 'application/x-tex' } });
  const k = el('span', { cls: ['katex'], inline: true }, m('math', m('semantics', m('mi', 'x'), tex)));
  assert.strictEqual(load().rowText(el('div', {}, el('span', { cls: ['katex-display'] }, k))), '\\[x^2\\]');
});

test('표의 칸에 있는 수식의 | 는 칸 구분으로 바뀌지 않음', () => {
  const cell = el('td', {}, el('span', { inline: true, attrs: { 'data-math': '|x|' } }));
  cell.querySelector = () => cell;
  const table = el('table', {}, el('tr', {}, el('th', { text: '값' })), el('tr', {}, cell));
  assert.strictEqual(load().rowText(el('div', {}, table)), '| 값 |\n| --- |\n| \\(\\vert x\\vert \\) |');
});

test('ChatGPT·Gemini: 링크나 수식만 있는 답도 구조대로 읽음', () => {
  for (const selector of ['a[href]', '.katex', '[data-math]']) {
    const node = el('div', {}, el('p', {}, el('a', { text: '문서', inline: true, attrs: { href: 'https://a.com/x' } })));
    node.querySelector = s => (s.split(',').map(x => x.trim()).includes(selector) ? node : null);
    node.innerText = '문서';
    assert.strictEqual(load().plainReplyText(node), '[문서](https://a.com/x)');
  }
});

test('따로 한 줄인 수식이 목록 첫 줄·인용·제목에 있으면 문장 속 수식으로, 글 뒤에 있으면 그대로 넘김', () => {
  const block = () => el('div', { cls: ['math-block'], attrs: { 'data-math': 'a = b' } });
  const read = tree => load().rowText(el('div', {}, tree));
  assert.strictEqual(read(el('ul', {}, el('li', {}, block()))), '- \\(a = b\\)');
  assert.strictEqual(read(el('ul', {}, el('li', {}, block(), el('p', { text: '설명' })))), '- \\(a = b\\)\n\n설명');
  assert.strictEqual(read(el('ul', {}, el('li', {}, el('p', { text: '글' }), block()))), '- 글\n\n\\[a = b\\]');
  assert.strictEqual(read(el('blockquote', {}, block())), '> \\(a = b\\)');
  assert.strictEqual(read(el('h3', {}, block())), '### \\(a = b\\)');
});

test('Claude Code 웹: 진행 중인 단계 표시는 빼고, 끝난 단계는 이름을 한 번만 읽음 (실기기 구조)', () => {
  // 진행 중: 이름 + 반짝이 복제본 + 경과 시간 + 낭독 알림
  const step = (state, name, ...extra) => el('div', { attrs: { 'data-cds': 'TurnStatus', 'data-state': state } },
    el('div', { attrs: { role: 'group' } },
      el('span', {}, el('span', { text: name, inline: true }, el('span', { text: name, inline: true, attrs: { 'data-cds-shimmer-clone': '', 'aria-hidden': 'true' } }))),
      ...extra),
    el('span', { text: name, attrs: { role: 'status', 'aria-live': 'polite' } }));
  const row = (...c) => load().rowText(el('div', {}, el('p', { text: '확인하겠습니다.' }), ...c));
  assert.strictEqual(row(step('busy', '생각 중', el('span', { text: '11초' }))), '확인하겠습니다.');
  assert.strictEqual(row(step('done', '실행됨 명령 2개')), '확인하겠습니다.\n\n실행됨 명령 2개');
  // 같은 글 두 줄과 시간처럼 보이는 실제 답은 그대로
  assert.strictEqual(load().rowText(el('div', {}, ...['네', '네', '11초'].map(text => el('p', { text })))), '네\n\n네\n\n11초');
});

test('inline-flex 요소 뒤의 마침표가 다음 줄로 떨어지지 않음', () => {
  const chip = el('span', { text: '파일', display: 'inline-flex' });
  const p = el('p', { text: '첨부된 ' }, chip, { nodeType: 3, nodeValue: '.' });
  assert.strictEqual(load().rowText(el('div', {}, p)), '첨부된 파일.');
});

// 웹 AI 의 a2ui 코드 블록: 앱이 A2UI 로 그리려면 ```a2ui 펜스로 읽어야 함
const a2uiJson = '{"messages":[{"version":"1.0","createSurface":{"surfaceId":"s1"}}]}';

test('a2ui: code 의 language-a2ui 를 펜스 언어로 남김', () => {
  const pre = el('pre', {}, el('code', { cls: ['language-a2ui'], inline: true, text: a2uiJson }));
  assert.strictEqual(load().rowText(el('div', {}, pre)), '```a2ui\n' + a2uiJson + '\n```');
});

test('a2ui: 코드 블록 머리의 언어 이름(블록 안 첫 줄·블록 앞)을 펜스 언어로', () => {
  const inside = el('pre', {}, el('div', { text: 'a2ui' }, el('button', { text: 'Copy code' })), el('code', { inline: true, text: a2uiJson }));
  assert.strictEqual(load().rowText(el('div', {}, inside)), '```a2ui\n' + a2uiJson + '\n```');
  const before = el('div', {}, el('div', { text: 'a2ui' }), el('pre', {}, el('code', { inline: true, text: a2uiJson })));
  assert.strictEqual(load().rowText(before), '```a2ui\n' + a2uiJson + '\n```');
});

test('ChatGPT·Gemini: 코드 블록이 있으면 innerText 대신 펜스를 살려 읽음', () => {
  const body = el('div', {}, el('p', { text: '화면' }), el('pre', {}, el('code', { cls: ['language-a2ui'], inline: true, text: a2uiJson })));
  body.querySelector = s => body.querySelectorAll(s)[0] || null;
  body.innerText = '화면\na2ui\n' + a2uiJson;
  assert.strictEqual(load().plainReplyText(body), '화면\n\n```a2ui\n' + a2uiJson + '\n```');
});

test('코드 블록: 들여쓰기와 빈 줄을 그대로 두고 머리의 언어 이름은 펜스로 옮김', () => {
  const code = 'def greet(name):\n    if name:\n\n        return name';
  const body = el('div', {}, el('p', { text: '예제' }),
    el('div', {}, el('div', { text: 'Python' }), el('pre', {}, el('code', { inline: true, text: '\n' + code + '\n' }))),
    el('p', { text: '끝' }));
  assert.strictEqual(load().rowText(body), '예제\n\n```python\n' + code + '\n```\n\n끝');
});
