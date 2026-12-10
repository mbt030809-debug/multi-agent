// claude.ai/code 모양의 가짜 화면: 보낸 글이 대화에 올라가기 전에는 이전 답을 새 답으로 받지 않는지 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { automationScript } = require('./extract');

/**
 * delivers: 전송 버튼을 누르면 내 글이 대화에 올라감
 * renderAt: 이전 대화가 그려지는 시각 (늦게 그려지는 화면)
 */
function simulate({ prompt = '내 요청 다시수행', delivers = true, renderAt = 0, checkMs = 1000, watchAt = null }) {
  let now = 0, seq = 0, sentAt = null, clickedAt = null;
  const timers = new Map(), events = [];
  const addTimer = (f, ms, repeat) => { const id = ++seq; timers.set(id, { f, at: now + ms, ms, repeat }); return id; };
  const el = (text, extra = {}) => Object.assign({
    nodeType: 1, innerText: text, textContent: text, tagName: 'DIV', isContentEditable: false, children: [], childNodes: [{ nodeType: 3, nodeValue: text }],
    shadowRoot: null, parentElement: null, classList: { contains: () => false },
    getAttribute: () => null, getBoundingClientRect: () => ({ width: 100, height: 30, top: 10, bottom: 40, x: 0, y: 0 }),
    querySelector: () => null, querySelectorAll: () => [], closest: () => null, focus() {}, click() {}, dispatchEvent() {},
    compareDocumentPosition: () => 0, contains: () => false,
  }, extra);
  const row = (text, user) => {
    const r = el(text);
    r.userEl = user ? el(text) : null;
    r.querySelector = s => (user && s.includes('user-message') ? r.userEl : null);
    return r;
  };
  const oldRows = [row('잘하네', true), row('감사합니다! 다른 것도 시험해 볼까요?', false)];
  const newRows = [row(prompt, true), row('새 답', false)];
  const rows = () => (now < renderAt ? [] : oldRows).concat(sentAt !== null && now >= sentAt ? newRows : []);
  // 문서 순서: 마지막 내 글 뒤의 줄만 답
  const order = node => rows().findIndex(r => r === node || r.userEl === node);
  rows().concat(oldRows, newRows).forEach(r => { if (r.userEl) r.userEl.compareDocumentPosition = other => (order(other) > order(r.userEl) ? 4 : 2); });
  const editor = el('', { isContentEditable: true });
  const sendButton = el('', {
    disabled: false,
    getAttribute: a => (a === 'aria-label' ? '메시지 보내기' : null),
    click() { clickedAt = now; editor.innerText = ''; if (delivers) sentAt = now + 1500; },
  });
  const match = selector => {
    const s = selector.trim();
    if (s === '[data-testid="transcript-row"]') return rows();
    if (s === '[data-testid="user-message"]') return rows().map(r => r.userEl).filter(Boolean);
    if (s.startsWith('[data-testid="transcript-row"],')) return rows();
    if (s.includes('contenteditable') || s.includes('ProseMirror')) return [editor];
    if (s === 'button[aria-label="메시지 보내기"]') return [sendButton];
    return [];
  };
  const body = el('');
  const document = {
    body, activeElement: null,
    querySelector: s => match(s)[0] || null,
    querySelectorAll: s => (s === '*' ? [] : match(s)),
    execCommand: (command, _, value) => { if (command === 'insertText') editor.innerText = value; return true; },
  };
  class MutationObserver { observe() {} disconnect() {} }
  const record = type => (_, value, message) => events.push({ at: now, type, value, message });
  const getComputedStyle = () => ({ display: 'block', visibility: 'visible', opacity: '1' });
  const window = { getComputedStyle, MbtABridge: { onChunk: record('chunk'), onDone: record('done'), onError: record('error') } };
  class FakeDate extends Date { static now() { return now; } }
  const context = {
    window, document, MutationObserver, getComputedStyle, Date: FakeDate,
    location: { hostname: 'claude.ai', pathname: '/code/session_x' }, innerHeight: 700, innerWidth: 400,
    Node: { DOCUMENT_POSITION_FOLLOWING: 4 }, Event: class {}, InputEvent: class {}, KeyboardEvent: class {},
    setTimeout: (f, ms) => addTimer(f, ms, false), setInterval: (f, ms) => addTimer(f, ms, true),
    clearTimeout: id => timers.delete(id), clearInterval: id => timers.delete(id),
  };
  vm.createContext(context);
  vm.runInContext(automationScript({ kind: 'REMOTE_WEB', prompt, checkMs }), context);
  if (watchAt !== null) {
    // 안 보던 상태(긴 간격)에서 watchAt 에 보기 시작
    addTimer(() => window.__mbtaSetInterval(3000), watchAt, false);
  }
  while (now < 240000 && timers.size && !events.some(e => e.type !== 'chunk')) {
    const [id, t] = [...timers].reduce((a, b) => (b[1].at < a[1].at ? b : a));
    now = t.at;
    if (t.repeat) t.at = now + Math.max(t.ms, 1); else timers.delete(id);
    t.f();
  }
  return { events, last: events[events.length - 1], clickedAt };
}

test('Claude Code: 내 글이 올라간 뒤의 답만 받음', () => {
  const r = simulate({});
  assert.strictEqual(r.last.type, 'done');
  assert.strictEqual(r.last.value, '새 답');
  assert.ok(r.events.every(e => !String(e.value).includes('감사합니다')));
});

test('Claude Code: 이전 대화가 늦게 그려지면 다 그려진 뒤에 보냄', () => {
  const r = simulate({ renderAt: 6000 });
  assert.ok(r.clickedAt >= 6000, `${r.clickedAt}ms 에 전송`);
  assert.strictEqual(r.last.value, '새 답');
});

test('Claude Code: 글이 전달되지 않으면 이전 답 대신 전달 실패를 알림', () => {
  for (const renderAt of [0, 30000]) {
    const r = simulate({ delivers: false, renderAt });
    assert.strictEqual(r.last.type, 'error');
    assert.strictEqual(r.last.value, 'NOT_DELIVERED');
    assert.ok(r.last.message.includes('전송 진단'));
    assert.ok(!r.events.some(e => e.type === 'chunk' || e.type === 'done'));
  }
});

test('안 보다가 보기 시작하면 다음 차례를 기다리지 않고 바로 확인', () => {
  const r = simulate({ checkMs: 15000, watchAt: 8000 });
  assert.strictEqual(r.events[0].type, 'chunk');
  assert.strictEqual(r.events[0].at, 8000);
});

test('Claude Code: 낱자 한글·다른 문자·기호만 보낸 글도 전달된 것으로 확인', () => {
  for (const prompt of ['ㅎㅇㅎㅇ', 'ㅋㅋ', 'こんにちは', '继续', '??', '👍']) {
    const r = simulate({ prompt });
    assert.strictEqual(r.last.type, 'done', `${prompt}: ${r.last.value}`);
    assert.strictEqual(r.last.value, '새 답', prompt);
  }
});

test('Claude Code: 기호만 보낸 글도 전달되지 않으면 실패를 알림', () => {
  assert.strictEqual(simulate({ prompt: '??', delivers: false }).last.value, 'NOT_DELIVERED');
});
