// 응답 중 끼워넣기 스크립트: 중지 버튼은 누르지 않고, 웹이 받지 않으면 입력창을 비우고 실패를 알림
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { insertScript } = require('./extract');

function simulate({ button = null, extra = null, enterSends = false, firstSent = true }) {
  let now = 0, seq = 0;
  const timers = new Map(), clicked = [];
  const el = extra => Object.assign({
    nodeType: 1, innerText: '', textContent: '', tagName: 'DIV', children: [], childNodes: [], shadowRoot: null,
    getAttribute: () => null, getBoundingClientRect: () => ({ width: 100, height: 30 }), focus() {}, click() {}, dispatchEvent() {},
  }, extra);
  const editor = el({ dispatchEvent(e) { if (enterSends && e.type === 'keydown') editor.innerText = ''; } });
  const sendButton = button && el({
    getAttribute: a => (a === 'aria-label' ? button.label : null),
    click() { clicked.push(button.label); if (button.sends) editor.innerText = ''; },
  });
  const extraButton = extra && el({
    getAttribute: a => (a === 'aria-label' ? extra : null),
    click() { clicked.push(extra); },
  });
  // button[aria-label="x"] 는 이름이 같을 때, *="x" 는 이름에 들어 있을 때만
  const byLabel = (s, b) => {
    const m = /aria-label(\*?)="([^"]+)"/.exec(s);
    const label = b && b.getAttribute('aria-label');
    return !!(m && label && (m[1] ? label.toLowerCase().includes(m[2].toLowerCase()) : label === m[2]));
  };
  const match = s => {
    if (s.includes('contenteditable')) return [editor];
    if (extraButton) return [extraButton, sendButton].filter(b => byLabel(s, b));
    if (sendButton && s.includes('send')) return [sendButton];
    if (sendButton && (s.includes('보내기') || s.includes('전송'))) return [sendButton];
    return [];
  };
  const document = {
    body: el({}), querySelector: s => match(s)[0] || null, querySelectorAll: s => (s === '*' ? [] : match(s)),
    execCommand: (command, _, value) => { editor.innerText = command === 'insertText' ? value : ''; return true; },
  };
  const window = { getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1' }), __mbtaReqId: 'r1', __mbtaSentReqId: firstSent ? 'r1' : null };
  class FakeDate extends Date { static now() { return now; } }
  const context = {
    window, document, Date: FakeDate, Event: class {}, InputEvent: class {},
    KeyboardEvent: class { constructor(type) { this.type = type; } },
    setTimeout: (f, ms) => { timers.set(++seq, { f, at: now + ms }); return seq; },
  };
  vm.createContext(context);
  vm.runInContext(insertScript({ kind: 'CHATGPT_WEB', prompt: '추가 요청' }), context);
  while (!window.__mbtaInsert.result && timers.size && now < 60000) {
    const [id, t] = [...timers].reduce((a, b) => (b[1].at < a[1].at ? b : a));
    now = t.at;
    timers.delete(id);
    t.f();
  }
  return { result: window.__mbtaInsert.result, clicked, left: editor.innerText, hold: window.__mbtaHoldUntil, now };
}

test('전송 버튼이 있으면 눌러서 보내고, 웹이 이어받을 동안 감시를 붙잡음', () => {
  const r = simulate({ button: { label: 'Send message', sends: true } });
  assert.strictEqual(r.result, 'OK');
  assert.strictEqual(r.left, '');
  assert.ok(r.hold > r.now);
});

test('전송 자리가 중지 버튼이면 누르지 않고 입력창을 비움', () => {
  const r = simulate({ button: { label: 'Stop sending', sends: true } });
  assert.strictEqual(r.result, 'REFUSED');
  assert.deepStrictEqual(r.clicked, []);
  assert.strictEqual(r.left, '');
  assert.strictEqual(r.hold, 0);
});

test('버튼이 없어도 Enter 를 받는 웹은 보냄', () => {
  assert.strictEqual(simulate({ enterSends: true }).result, 'OK');
});

test('처음 보낸 글이 아직 나가지 않았으면 입력창을 건드리지 않음', () => {
  const r = simulate({ firstSent: false, button: { label: 'Send message', sends: true } });
  assert.strictEqual(r.result, 'NOT_READY');
  assert.deepStrictEqual(r.clicked, []);
});

test('claude.ai/code: 추가 전송 옵션이 아니라 보내기를 누름', () => {
  const r = simulate({ button: { label: '보내기', sends: true }, extra: '추가 전송 옵션' });
  assert.deepStrictEqual(r.clicked, ['보내기']);
  assert.strictEqual(r.result, 'OK');
});

test('claude.ai/code: 글이 대기 중이면 QUEUED, 대화에 올라간 뒤에 OK', () => {
  let now = 0, seq = 0;
  const timers = new Map(), results = [], anchors = [];
  const node = extra => Object.assign({ nodeType: 1, innerText: '', children: [], shadowRoot: null, tagName: 'DIV',
    getAttribute: () => null, getBoundingClientRect: () => ({ width: 100, height: 30 }), focus() {}, dispatchEvent() {} }, extra);
  const editor = node({});
  const first = node({ innerText: 'first question' });
  const users = [first];
  const send = node({ getAttribute: a => (a === 'aria-label' ? '보내기' : null), click() { editor.innerText = ''; } });
  const match = s => s.includes('contenteditable') ? [editor] : s.includes('user-message') ? users.slice()
    : s === 'button[aria-label="보내기"]' ? [send] : [];
  const checks = [];
  const window = { getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1' }), __mbtaReqId: 'r1', __mbtaSentReqId: 'r1' };
  window.__mbtaCheck = () => checks.push({ at: now, anchor: window.__mbtaAnchor });
  class FakeDate extends Date { static now() { return now; } }
  const context = { window, Date: FakeDate, Event: class {}, InputEvent: class {}, KeyboardEvent: class {},
    location: { pathname: '/code/session_x' },
    document: { body: node({}), querySelector: s => match(s)[0] || null, querySelectorAll: s => (s === '*' ? [] : match(s)),
      execCommand: (c, _, v) => { editor.innerText = c === 'insertText' ? v : ''; return true; } },
    setTimeout: (f, ms) => { timers.set(++seq, { f, at: now + ms }); return seq; } };
  vm.createContext(context);
  vm.runInContext(insertScript({ kind: 'REMOTE_WEB', prompt: 'Keep going' }), context);
  let okAt = null;
  while (timers.size && now < 200000) {
    const [id, t] = [...timers].reduce((a, b) => (b[1].at < a[1].at ? b : a));
    now = t.at; timers.delete(id);
    // 90초 뒤에야 웹이 내 글을 대화에 올림
    if (now >= 90000 && users.length === 1) users.push(node({ innerText: 'Keep going' }));
    t.f();
    const r = window.__mbtaInsert.result;
    if (results[results.length - 1] !== r) results.push(r);
    if (r === 'OK' && okAt === null) { okAt = now; anchors.push(window.__mbtaAnchor); }
  }
  assert.deepStrictEqual(results.filter(Boolean), ['QUEUED', 'OK']);
  assert.ok(okAt >= 90000);
  // OK 를 알리는 순간까지는 앞의 답을 읽고, 그 뒤에 새 글로 넘어감
  assert.strictEqual(anchors[0], first);
  assert.strictEqual(checks[0].anchor, first);
  assert.strictEqual(window.__mbtaAnchor, null);
});

// claude.ai/code 에서 끼워넣은 글이 대화에 끝내 올라가지 않는 경우. onTick(now, window) 으로 웹 상태를 바꿈
function simulateNeverShown({ until, onTick = () => {} }) {
  let now = 0, seq = 0;
  const timers = new Map(), holds = [];
  const node = extra => Object.assign({ nodeType: 1, innerText: '', children: [], shadowRoot: null, tagName: 'DIV',
    getAttribute: () => null, getBoundingClientRect: () => ({ width: 100, height: 30 }), focus() {}, dispatchEvent() {} }, extra);
  const editor = node({});
  const users = [node({ innerText: 'first question' })];
  const send = node({ getAttribute: a => (a === 'aria-label' ? '보내기' : null), click() { editor.innerText = ''; } });
  const match = s => s.includes('contenteditable') ? [editor] : s.includes('user-message') ? users.slice()
    : s === 'button[aria-label="보내기"]' ? [send] : [];
  const window = { getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1' }), __mbtaReqId: 'r1', __mbtaSentReqId: 'r1' };
  class FakeDate extends Date { static now() { return now; } }
  const context = { window, Date: FakeDate, Event: class {}, InputEvent: class {}, KeyboardEvent: class {},
    location: { pathname: '/code/session_x' },
    document: { body: node({}), querySelector: s => match(s)[0] || null, querySelectorAll: s => (s === '*' ? [] : match(s)),
      execCommand: (c, _, v) => { editor.innerText = c === 'insertText' ? v : ''; return true; } },
    setTimeout: (f, ms) => { timers.set(++seq, { f, at: now + ms }); return seq; } };
  vm.createContext(context);
  vm.runInContext(insertScript({ kind: 'REMOTE_WEB', prompt: 'Keep going' }), context);
  while (timers.size && now < until) {
    const [id, t] = [...timers].reduce((a, b) => (b[1].at < a[1].at ? b : a));
    now = t.at; timers.delete(id);
    onTick(now, window);
    t.f();
    holds.push({ at: now, hold: window.__mbtaHoldUntil });
  }
  return { window, holds, timersLeft: timers.size };
}

test('claude.ai/code: 글이 끝내 안 올라가도 웹이 멈춘 뒤 2분 넘게 감시를 붙잡지 않음', () => {
  const r = simulateNeverShown({ until: 600000 });
  assert.strictEqual(r.window.__mbtaInsert.result, 'QUEUED');
  assert.ok(r.window.__mbtaHoldUntil <= 120000, `붙잡는 시간이 끝없이 늘어남: ${r.window.__mbtaHoldUntil}`);
});

test('claude.ai/code: 웹이 일하는 동안은 붙잡고, 멈춘 뒤 2분까지만', () => {
  // 웹이 5분 동안 일함 (자동화 감시가 일하는 시각을 남김)
  const r = simulateNeverShown({ until: 900000, onTick: (now, w) => { if (now <= 300000) w.__mbtaWorkingAt = now; } });
  assert.ok(r.holds.some(h => h.at > 250000 && h.hold > 290000));
  assert.ok(r.window.__mbtaHoldUntil <= 300000 + 120000, `멈춘 뒤에도 계속 붙잡음: ${r.window.__mbtaHoldUntil}`);
});

test('claude.ai/code: 요청이 끝나면 대기를 멈추고 전달로 알리며, 다음 요청의 감시는 건드리지 않음', () => {
  const r = simulateNeverShown({ until: 600000, onTick: (now, w) => {
    // 30초에 요청이 끝나고(자동화가 표시를 지움) 40초에 새 요청이 시작됨
    if (now >= 30000 && w.__mbtaReqId === 'r1') { w.__mbtaReqId = null; w.__mbtaHoldUntil = 0; }
    if (now >= 40000 && w.__mbtaReqId === null) { w.__mbtaReqId = 'r2'; w.__mbtaHoldUntil = 0; }
  } });
  assert.strictEqual(r.window.__mbtaInsert.result, 'OK');
  assert.strictEqual(r.window.__mbtaHoldUntil, 0);
  assert.strictEqual(r.timersLeft, 0);
});
