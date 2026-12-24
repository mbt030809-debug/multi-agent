// 뒤에 있는 Gemini 창: 페이지 타이머가 늦거나 멈춰도 전송이 끝까지 가고, 같은 글이 두 번 나가지 않는지 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { automationScript } = require('./extract');

/**
 * clickWorks: 누르면 입력창이 비워짐 / postsAfter: 누른 뒤 내 글이 올라가는 시간 (null 이면 안 올라감)
 * enterWorks: Enter 를 보내면 입력창이 비워지고 글이 나감 / kind·host: 웹 AI 종류와 주소
 * enabled: 전송 버튼 활성 / frozenAfter: 이 시각 뒤에는 페이지 타이머가 돌지 않음 / turnsFound: 내 글 선택자가 맞는지
 */
function simulate({ prompt = '내 요청', clickWorks = true, postsAfter = 1500, enabled = true, frozenAfter = Infinity, turnsFound = true,
  enterWorks = false, kind = 'GEMINI_WEB', host = 'gemini.google.com' } = {}) {
  let now = 0, seq = 0, postAt = null;
  const timers = new Map(), events = [], clicks = [], enters = [];
  const addTimer = (f, ms, repeat) => { const id = ++seq; timers.set(id, { f, at: now + ms, ms, repeat }); return id; };
  const el = (text, extra = {}) => Object.assign({
    nodeType: 1, innerText: text, textContent: text, tagName: 'DIV', isContentEditable: false, children: [], childNodes: [{ nodeType: 3, nodeValue: text }],
    shadowRoot: null, parentElement: null, classList: { contains: () => false },
    getAttribute: () => null, getBoundingClientRect: () => ({ width: 100, height: 30, top: 10, bottom: 40, x: 0, y: 0 }),
    querySelector: () => null, querySelectorAll: () => [], closest: () => null, focus() {}, click() {}, dispatchEvent() {},
    compareDocumentPosition: () => 0, contains: () => false,
  }, extra);
  const userQuery = el(prompt, { tagName: 'USER-QUERY' });
  const posted = () => turnsFound && postAt !== null && now >= postAt;
  const editor = el('', {
    isContentEditable: true,
    dispatchEvent(e) {
      if (e.type !== 'keydown' || e.key !== 'Enter') return;
      enters.push(now);
      if (enterWorks) editor.innerText = '';
    },
  });
  const sendButton = el('', {
    disabled: !enabled,
    getAttribute: a => (a === 'aria-label' ? '메시지 보내기' : null),
    click() {
      clicks.push(now);
      if (!clickWorks) return;
      editor.innerText = '';
      if (postsAfter !== null) postAt = now + postsAfter;
    },
  });
  const match = selector => {
    const s = selector.trim();
    if (s === 'user-query, model-response') return posted() ? [userQuery] : [];
    if (s.includes('contenteditable') || s.includes('ql-editor')) return [editor];
    if (s === 'button[aria-label="메시지 보내기"]') return [sendButton];
    return [];
  };
  const body = el('');
  const document = {
    body, activeElement: null, visibilityState: 'hidden',
    querySelector: s => match(s)[0] || null,
    querySelectorAll: s => (s === '*' ? [] : match(s)),
    execCommand: (command, _, value) => {
      if (command === 'insertText') editor.innerText = value;
      if (command === 'delete') editor.innerText = '';
      return true;
    },
  };
  class MutationObserver { observe() {} disconnect() {} }
  const record = type => (_, value, message) => events.push({ at: now, type, value, message });
  const getComputedStyle = () => ({ display: 'block', visibility: 'visible', opacity: '1' });
  const window = { getComputedStyle, MbtABridge: { onChunk: record('chunk'), onDone: record('done'), onError: record('error') } };
  class FakeDate extends Date { static now() { return now; } }
  const context = {
    window, document, MutationObserver, getComputedStyle, Date: FakeDate,
    location: { hostname: host, pathname: '/app' }, innerHeight: 700, innerWidth: 400,
    Node: { DOCUMENT_POSITION_FOLLOWING: 4 }, Event: class {}, InputEvent: class {}, KeyboardEvent: class { constructor(type, init) { Object.assign(this, init, { type }); } },
    setTimeout: (f, ms) => addTimer(f, ms, false), setInterval: (f, ms) => addTimer(f, ms, true),
    clearTimeout: id => timers.delete(id), clearInterval: id => timers.delete(id),
  };
  vm.createContext(context);
  vm.runInContext(automationScript({ kind, prompt, checkMs: 1000 }), context);

  const ended = () => events.some(e => e.type !== 'chunk');
  /** until 까지 페이지 타이머를 돌림 (frozenAfter 뒤에는 돌지 않음) */
  const run = until => {
    while (timers.size && !ended()) {
      const [id, t] = [...timers].reduce((a, b) => (b[1].at < a[1].at ? b : a));
      if (t.at > Math.min(until, frozenAfter)) break;
      now = Math.max(now, t.at);
      if (t.repeat) t.at = now + Math.max(t.ms, 1); else timers.delete(id);
      t.f();
    }
    now = Math.max(now, until);
  };
  /** 타이머 없이 시간만 건너뜀 */
  const skip = ms => { now += ms; };
  const step = () => window.__mbtaStep && window.__mbtaStep('r1');
  return { run, skip, step, window, events, clicks, enters, editor, last: () => events[events.length - 1], now: () => now };
}

test('타이머를 31초 건너뛰어도 조용히 포기하지 않음', () => {
  const s = simulate({ enabled: false });
  s.run(500);
  s.skip(31000);
  s.run(200000);
  assert.strictEqual(s.last().type, 'error');
  assert.strictEqual(s.last().value, 'NOT_SENT');
  assert.strictEqual(s.editor.innerText, '');
});

test('페이지 타이머가 멈춰도 네이티브의 확인만으로 눌러 보냄', () => {
  // 입력창 대기 타이머 한 번만 돌았던 상황
  const s2 = simulate({ frozenAfter: 400 });
  s2.run(400);
  assert.strictEqual(s2.clicks.length, 0);
  s2.skip(1500);
  s2.step();
  assert.strictEqual(s2.clicks.length, 1);
  s2.skip(2000);
  const state = s2.step();
  assert.strictEqual(state.confirmed, true);
  assert.strictEqual(state.clicked, true);
  assert.strictEqual(state.vis, 'hidden');
  assert.strictEqual(s2.clicks.length, 1);
});

test('클릭이 무시되면 NOT_DELIVERED 가 나고 입력창을 비움', () => {
  const s = simulate({ clickWorks: false });
  s.run(200000);
  assert.strictEqual(s.last().type, 'error');
  assert.strictEqual(s.last().value, 'NOT_DELIVERED');
  assert.strictEqual(s.editor.innerText, '');
});

test('클릭이 성공하면 한 번만 누름', () => {
  const s = simulate({});
  s.run(30000);
  for (let i = 0; i < 10; i++) { s.skip(1500); s.step(); }
  assert.strictEqual(s.clicks.length, 1);
});

test('입력창이 비고 내 글이 늦게 올라가도 다시 누르지 않고, 올라가기 전에는 확인으로 보지 않음', () => {
  const s = simulate({ postsAfter: 20000 });
  s.run(5000);
  assert.strictEqual(s.step().confirmed, false);
  s.run(30000);
  assert.strictEqual(s.step().confirmed, true);
  assert.strictEqual(s.clicks.length, 1);
  assert.ok(!s.events.some(e => e.type === 'error'));
});

test('내 글 칸을 못 찾는 화면은 글이 입력창을 떠났으면 오류로 끝내지 않음', () => {
  const s = simulate({ turnsFound: false });
  s.run(60000);
  assert.ok(!s.events.some(e => e.value === 'NOT_DELIVERED'));
  assert.strictEqual(s.step().confirmed, true);
});

test('지울 때는 이번에 보낸 글만 지움', () => {
  const mine = simulate({ enabled: false });
  mine.run(1000);
  assert.strictEqual(mine.window.__mbtaClearDraft(), true);
  assert.strictEqual(mine.editor.innerText, '');
  const theirs = simulate({ enabled: false });
  theirs.run(1000);
  theirs.editor.innerText = '사용자가 웹에서 쓰던 글';
  assert.strictEqual(theirs.window.__mbtaClearDraft(), false);
  assert.strictEqual(theirs.editor.innerText, '사용자가 웹에서 쓰던 글');
});

// 사이트 규칙이 내 글 칸을 못 찾고 보내기 버튼도 쓸 수 없어 Enter 로 보내는 화면
const enterOnly = { kind: 'CHATGPT_WEB', host: 'chatgpt.com', enabled: false, turnsFound: false };

test('Enter 로 보내 입력창이 비면 답이 늦어도 보낸 것으로 봄', () => {
  const s = simulate({ ...enterOnly, enterWorks: true });
  s.run(60000);
  const state = s.step();
  assert.strictEqual(s.clicks.length, 0);
  assert.strictEqual(s.enters.length, 1);
  assert.strictEqual(state.entered, true);
  assert.strictEqual(state.clicked, false);
  assert.strictEqual(state.confirmed, true);
  assert.ok(!s.events.some(e => e.type === 'error'));
});

test('Enter 가 무시되면 확인으로 보지 않고 NOT_SENT 로 끝냄', () => {
  const s = simulate(enterOnly);
  s.run(20000);
  assert.ok(s.enters.length > 0);
  assert.strictEqual(s.step().confirmed, false);
  s.run(200000);
  assert.strictEqual(s.last().type, 'error');
  assert.strictEqual(s.last().value, 'NOT_SENT');
});

test('Enter 를 보내기 전에 입력창이 비면 확인으로 보지 않음', () => {
  const s = simulate(enterOnly);
  s.run(1000);
  s.editor.innerText = '';
  s.run(60000);
  assert.strictEqual(s.enters.length, 0);
  assert.strictEqual(s.step().confirmed, false);
});
