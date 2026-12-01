// 웹의 작업 중 상태(ACTIVITY_JS)를 실기기에서 본 구조를 본뜬 가짜 DOM 으로 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript, siteScript } = require('./extract');

const el = (attrs = {}, extra = {}) => ({ getAttribute: n => attrs[n] ?? null, closest: () => null, textContent: '', ...extra });

function activity({ line, busy = [], buttons = [], host = line ? 'claude.ai' : 'gemini.google.com' }) {
  const context = {
    location: { hostname: host, pathname: line ? '/code/session_1' : '/app/1' },
    document: { querySelector: () => line || null },
    queryAllDeep: sel => sel.includes('TurnStatus') ? busy : sel.startsWith('button[aria-label^=') ? buttons.filter(b => /^(백그라운드에서 실행|Run in background): /.test(b.getAttribute('aria-label'))) : buttons,
  };
  vm.createContext(context);
  vm.runInContext(siteScript() + sharedScript('ACTIVITY_JS'), context);
  const out = context.webActivity();
  return out ? JSON.parse(out) : null;
}

test('Claude Code 웹: 작업 중이면 실행 중인 작업 수·이름·시간, 진행 줄 안의 표시는 세지 않음', () => {
  const inLine = el({}, { closest: () => ({}) });
  const task = el({}, { textContent: 'Run tests Run tests 1분 6초 실행 중' });
  const run = el({ 'aria-label': '백그라운드에서 실행: Run tests' });
  assert.deepStrictEqual(activity({ line: el({ 'data-turn-working': 'true' }), busy: [task, inLine], buttons: [run] }),
    { tasks: 1, name: 'Run tests', elapsed: '1분 6초' });
});

test('Claude Code 웹: 진행 줄이 작업 중이 아니면 다른 중지 버튼이 있어도 표시하지 않음', () => {
  assert.strictEqual(activity({ line: el({ 'data-turn-working': 'false' }), buttons: [el({ 'aria-label': '응답 중지' })] }), null);
});

test('Gemini: 대답 생성 중지 버튼이 있을 때만 작업 중', () => {
  assert.deepStrictEqual(activity({ buttons: [el({ 'aria-label': '대답 생성 중지' })] }), { tasks: 0, name: '', elapsed: '' });
  assert.strictEqual(activity({ buttons: [el({ 'aria-label': '보내기' })] }), null);
});
