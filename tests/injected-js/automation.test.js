// 가상 시계와 최소한의 Gemini 모양 화면에서 전송·답변 읽기 스크립트를 실행 (실제 웹 페이지 검증은 아님)
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { automationScript } = require('./extract');

const PROMPT = 'hello world prompt';

function simulate({ checkMs, genStart = 2000, genEnd = 7300, initWindow = {} }) {
  let now = 0, seq = 0;
  const timers = new Map(), observers = [], events = [];
  const addTimer = (f, ms, repeat) => { const id = ++seq; timers.set(id, { f, at: now + ms, ms, repeat }); return id; };
  let reply = null, generating = false, sent = false, clicks = 0;
  const mutate = () => observers.forEach(o => o.on && o.cb([]));
  const el = (text, extra = {}) => Object.assign({
    innerText: text, textContent: text, tagName: 'DIV', isContentEditable: false, children: [], shadowRoot: null, parentElement: null,
    getAttribute: () => null, getBoundingClientRect: () => ({ width: 100, height: 30, top: 10, bottom: 40, x: 0, y: 0 }),
    querySelector: () => null, querySelectorAll: () => [], closest: () => null, focus() {}, click() {}, dispatchEvent() {},
    compareDocumentPosition: () => 4, contains: () => false,
  }, extra);
  const editor = el('', { isContentEditable: true });
  const sendButton = el('', {
    disabled: false,
    getAttribute: a => (a === 'aria-label' ? '메시지 보내기' : null),
    click() {
      clicks++; sent = true; editor.innerText = '';
      addTimer(() => { generating = true; reply = '부분'; mutate(); }, genStart);
      addTimer(() => { reply = '최종 답변'; generating = false; mutate(); }, genEnd);
    },
  });
  const match = selector => {
    const s = selector.trim(), out = [];
    if (s.includes('rich-textarea')) out.push(editor);
    if (s === 'button[aria-label="메시지 보내기"]') out.push(sendButton);
    if (s === 'message-content' && reply) out.push(el(reply));
    if (s.startsWith('user-query') && sent) out.push(el(PROMPT));
    if (s === 'button[aria-label]' && generating) out.push(el('', { getAttribute: a => (a === 'aria-label' ? '대답 생성 중지' : null) }));
    return out;
  };
  const body = el('');
  const bodyText = () => 'x'.repeat((reply || '').length + (generating ? 1 : 0));
  Object.defineProperty(body, 'textContent', { get: bodyText });
  Object.defineProperty(body, 'innerText', { get: bodyText });
  const document = {
    body, activeElement: null,
    querySelector: s => match(s)[0] || null,
    querySelectorAll: s => (s === '*' ? [] : match(s)),
    execCommand: (command, _, value) => { if (command === 'insertText') editor.innerText = value; return true; },
  };
  class MutationObserver {
    constructor(cb) { this.cb = cb; this.on = false; observers.push(this); }
    observe() { this.on = true; }
    disconnect() { this.on = false; }
  }
  const record = type => (_, value) => events.push({ at: now, type, value });
  const getComputedStyle = () => ({ display: 'block', visibility: 'visible', opacity: '1' });
  const window = { ...initWindow, getComputedStyle, MbtABridge: { onChunk: record('chunk'), onDone: record('done'), onError: record('error') } };
  class FakeDate extends Date { static now() { return now; } }
  const context = {
    window, document, MutationObserver, getComputedStyle, Date: FakeDate,
    location: { hostname: 'gemini.google.com', pathname: '/app' }, innerHeight: 700, innerWidth: 400,
    Node: { DOCUMENT_POSITION_FOLLOWING: 4 }, Event: class {}, InputEvent: class {}, KeyboardEvent: class {},
    setTimeout: (f, ms) => addTimer(f, ms, false), setInterval: (f, ms) => addTimer(f, ms, true),
    clearTimeout: id => timers.delete(id), clearInterval: id => timers.delete(id),
  };
  vm.createContext(context);
  vm.runInContext(automationScript({ prompt: PROMPT, checkMs }), context);
  while (now < 240000 && timers.size && !events.some(e => e.type !== 'chunk')) {
    const [id, t] = [...timers].reduce((a, b) => (b[1].at < a[1].at ? b : a));
    now = t.at;
    if (t.repeat) t.at = now + Math.max(t.ms, 1); else timers.delete(id);
    t.f();
  }
  return {
    last: events[events.length - 1], clicks,
    observersLeft: observers.filter(o => o.on).length, intervalHookLeft: Boolean(window.__mbtaSetInterval), window,
  };
}

function assertDone(result, text, latestMs) {
  assert.strictEqual(result.last.type, 'done');
  assert.strictEqual(result.last.value, text);
  assert.ok(result.last.at <= latestMs, `완료가 늦음: ${result.last.at}ms`);
  assert.strictEqual(result.observersLeft, 0);
  assert.strictEqual(result.intervalHookLeft, false);
}

test('보는 중(3초): 한 번 전송하고 생성 종료 직후 완료', () => {
  const r = simulate({ checkMs: 3000 });
  assert.strictEqual(r.clicks, 1);
  assertDone(r, '최종 답변', 12000);
});

test('안 보는 중(15초): 생성 종료는 확인 간격을 기다리지 않음', () => {
  assertDone(simulate({ checkMs: 15000 }), '최종 답변', 12000);
});

test('안 보는 중(15초): 긴 생성도 종료 직후 완료', () => {
  assertDone(simulate({ checkMs: 15000, genEnd: 20000 }), '최종 답변', 26000);
});

test('이전 요청의 끼워넣기가 남긴 붙잡기 표시는 새 요청의 완료를 막지 않고, 끝나면 요청 표시를 지움', () => {
  const r = simulate({ checkMs: 3000, initWindow: { __mbtaHoldUntil: 90 * 60 * 1000, __mbtaReqId: 'old', __mbtaAnchor: {} } });
  assertDone(r, '최종 답변', 12000);
  assert.strictEqual(r.window.__mbtaReqId, null);
  assert.strictEqual(r.window.__mbtaHoldUntil, 0);
  assert.strictEqual(r.window.__mbtaAnchor, null);
});
