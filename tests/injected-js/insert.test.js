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
