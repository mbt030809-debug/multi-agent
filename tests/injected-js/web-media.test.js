// 이미지·미디어가 답 글에서 빠지지 않는지(ROW_TEXT_JS·CODE_LOG_JS) 가짜 DOM 으로 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

function el(tag, attrs = {}, ...children) {
  const node = {
    nodeType: 1, tagName: tag.toUpperCase(), shadowRoot: null,
    classList: { contains: c => (attrs.class || '').split(' ').includes(c) },
    getAttribute: n => (n in attrs ? String(attrs[n]) : null),
    childNodes: children.map(c => (typeof c === 'string' ? { nodeType: 3, nodeValue: c } : c)),
  };
  node.childNodes.forEach(c => { c.parentElement = node; });
  const all = () => node.childNodes.filter(c => c.nodeType === 1).flatMap(c => [c, ...c.querySelectorAll('*')]);
  const match = (c, s) => s === '*' || (s.startsWith('.') ? c.classList.contains(s.slice(1)) : c.tagName === s.toUpperCase());
  node.querySelectorAll = selector => all().filter(c => selector.split(',').some(s => match(c, s.trim())));
  node.querySelector = selector => node.querySelectorAll(selector)[0] || null;
  Object.defineProperty(node, 'textContent', { get: () => node.childNodes.map(c => (c.nodeType === 3 ? c.nodeValue : c.textContent)).join('') });
  return node;
}

function load(extra = {}) {
  const context = {
    window: { getComputedStyle: n => ({ display: ['SPAN', 'A', 'IMG', 'BUTTON'].includes(n.tagName) ? 'inline' : 'block', visibility: 'visible' }) },
    location: { href: 'https://chatgpt.com/c/1' },
    URL, setTimeout: (f, ms) => setTimeout(f, ms).unref(), ...extra,
  };
  vm.createContext(context);
  vm.runInContext(sharedScript('ROW_TEXT_JS'), context);
  return context;
}

const PNG = 'data:image/png;base64,' + 'A'.repeat(300);
const read = (node, context = load()) => context.rowText(el('div', {}, node));

test('이미지는 alt 와 주소를 마크다운으로 남김', () => {
  const text = read(el('p', {}, '결과', el('img', { src: 'https://x.test/a (1).png', alt: '고양이 [사진]' })));
  assert.strictEqual(text, '결과\n![고양이  사진](https://x.test/a%20%281%29.png)');
});

test('버튼 안의 생성 이미지는 남기고 버튼 글자는 뺌', () => {
  const text = read(el('div', {}, el('button', {}, '확대', el('img', { src: 'https://x.test/g.png', width: 512 }))));
  assert.strictEqual(text, '![](https://x.test/g.png)');
});

test('아이콘·파비콘·아바타는 답에 넣지 않음', () => {
  const text = read(el('p', {}, '본문',
    el('img', { src: 'https://x.test/i.png', width: 16 }),
    el('img', { src: 'https://x.test/favicon.ico' }),
    el('span', { 'aria-hidden': 'true' }, el('img', { src: 'https://x.test/h.png', width: 300 }))));
  assert.strictEqual(text, '본문');
});

test('지연 로딩 이미지는 data-src 주소를 씀', () => {
  const text = read(el('img', { src: 'data:image/gif;base64,R0', 'data-src': 'https://x.test/real.png', alt: '그림' }));
  assert.strictEqual(text, '![그림](https://x.test/real.png)');
});

test('이미지를 감싼 링크는 이미지와 링크를 함께 남김', () => {
  const link = el('a', { href: 'https://src.test/page' }, el('img', { src: 'https://x.test/a.png', alt: '출처' }));
  assert.strictEqual(read(el('p', {}, link)), '[![출처](https://x.test/a.png)](https://src.test/page)');
});

test('표 칸의 이미지가 빠지지 않음', () => {
  const table = el('table', {}, el('tr', {}, el('th', {}, '그림')), el('tr', {}, el('td', {}, el('img', { src: 'https://x.test/t.png', alt: '표' }))));
  assert.ok(read(table).includes('| ![표](https://x.test/t.png) |'));
});

test('동영상은 링크로, 옮길 수 없는 것은 안내 글로 남김', () => {
  assert.strictEqual(read(el('video', { src: 'https://x.test/v.mp4' })), '[▶ 동영상](https://x.test/v.mp4)');
  assert.strictEqual(read(el('video', { src: 'mediasource:1' })), '[⚠️ 표시하지 못한 요소: 동영상 — 웹에서 보기](https://chatgpt.com/c/1)');
  assert.strictEqual(read(el('iframe', { title: '지도' })), '[🧩 지도 — 웹에서 보기](https://chatgpt.com/c/1)');
  assert.strictEqual(read(el('immersive-entry-chip', {}, 'PMIC Migrator — 3단 간편 UI')), '[🧩 PMIC Migrator — 3단 간편 UI — 웹에서 보기](https://chatgpt.com/c/1)');
});

test('data 이미지는 같은 것이면 늘 같은 이름이라 완료 판정이 흔들리지 않음', () => {
  const context = load();
  const first = read(el('img', { src: PNG, alt: '생성' }), context);
  const second = read(el('img', { src: PNG, alt: '생성' }), context);
  assert.strictEqual(first, '![생성](mbta-media:m1)');
  assert.strictEqual(second, first);
});

test('답이 끝나면 data 이미지를 주소로 되돌려 넘김', () => {
  const context = load();
  const text = read(el('img', { src: PNG, alt: '생성' }), context);
  let done = null;
  context.inlineMedia(text, t => { done = t; });
  assert.strictEqual(done, `![생성](${PNG})`);
});

test('옮길 것이 없는 답은 바로 넘김', () => {
  let done = null;
  load().inlineMedia('글', t => { done = t; });
  assert.strictEqual(done, '글');
});

test('blob 이미지를 받지 못하면 실패 표시를 남김', async () => {
  const context = load({ fetch: () => Promise.reject(new Error('csp')) });
  const text = read(el('img', { src: 'blob:https://chatgpt.com/1' }), context);
  const done = await new Promise(resolve => context.inlineMedia(text, resolve));
  assert.strictEqual(done, '![](mbta-media:failed)');
});

test('해제된 blob 이미지라도 그려진 img 요소가 있으면 캔버스로 복구함', async () => {
  const fakeCanvas = {
    width: 0, height: 0,
    getContext: () => ({ drawImage: () => {} }),
    toDataURL: () => PNG,
  };
  const context = load({
    fetch: () => Promise.reject(new Error('revoked')),
    document: { createElement: () => fakeCanvas },
  });
  const img = el('img', { src: 'blob:https://gemini.google.com/revoked', alt: '시안' });
  img.complete = true;
  img.naturalWidth = 800;
  img.naturalHeight = 600;
  const text = read(img, context);
  const done = await new Promise(resolve => context.inlineMedia(text, resolve));
  assert.strictEqual(done, `![시안](${PNG})`);
});

test('페이지 안 첨부(blob 링크)는 파일 표시로 남김', () => {
  const text = read(el('p', {}, el('a', { href: 'blob:https://chatgpt.com/2', download: 'r.csv' }, '내려받기')));
  assert.strictEqual(text, '[📎 r.csv](mbta-media:m1)');
});

test('Claude Code 기록: 답의 이미지 블록을 남기고 도구 결과는 뺌', () => {
  const context = { window: {} };
  vm.createContext(context);
  vm.runInContext(sharedScript('CODE_LOG_JS'), context);
  const answer = context.codeLogItem({ type: 'assistant', message: { content: [
    { type: 'text', text: '그림' },
    { type: 'image', source: { type: 'url', url: 'https://x.test/a.png' } },
    { type: 'image', source: {} },
  ] } });
  assert.strictEqual(answer.content, '그림\n![이미지](https://x.test/a.png)\n[⚠️ 표시하지 못한 요소: image — 웹에서 보기]');
  assert.strictEqual(context.codeLogItem({ type: 'user', message: { content: [{ type: 'tool_result' }] } }), null);
});
