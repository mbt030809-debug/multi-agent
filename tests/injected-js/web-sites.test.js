// AI 웹별 읽기 규칙(web-sites.js)을 실기기에서 본 구조를 본뜬 가짜 DOM 으로 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { siteScript } = require('./extract');

const el = (tag, text, parts = {}, attrs = {}) => ({
  tagName: tag.toUpperCase(), innerText: text, className: '',
  getAttribute: n => attrs[n] ?? null,
  querySelector: s => (parts[s] || [])[0] || null,
  querySelectorAll: s => parts[s] || [],
  closest: s => (attrs.inside === s ? {} : null),
});

function site(host, path, dom) {
  const context = {
    location: { hostname: host, pathname: path },
    document: { querySelector: s => (dom[s] || [])[0] || null },
    queryAllDeep: s => dom[s] || [],
    plainReplyText: n => n.innerText, rowText: n => n.innerText, replyText: n => n.innerText, needsRowText: () => false,
  };
  vm.createContext(context);
  vm.runInContext(siteScript(), context);
  return context.mbtaSite('');
}
const read = s => JSON.parse(JSON.stringify(s.messages()));

test('Gemini: 낭독용 제목을 빼고 내 글을 한 번만, 답은 생각 과정을 뺀 본문만', () => {
  const user = el('user-query', 'You said 앱에서 날짜\n\n앱에서 날짜', { '.query-text-line': [el('p', '앱에서 날짜')] });
  const thought = el('message-content', '생각 요약', {}, { inside: 'spark-thinking-steps' });
  const answer = el('message-content', '고쳤습니다');
  const done = el('model-response', '생각 요약 Gemini의 응답 고쳤습니다 Files', { 'message-content': [thought, answer] });
  const thinking = el('model-response', '사고하는 중… 빌드했습니다 Files', { 'message-content': [] });
  assert.deepStrictEqual(read(site('gemini.google.com', '/app/1', { 'user-query, model-response': [user, done, user, thinking] })), [
    { role: 'user', content: '앱에서 날짜' },
    { role: 'assistant', content: '고쳤습니다' },
    { role: 'user', content: '앱에서 날짜' },
  ]);
  const s = site('gemini.google.com', '/app/1', { 'message-content': [thought, answer] });
  assert.strictEqual(s.replyNodes().map(n => n.innerText).join('|'), '고쳤습니다');
});

test('Claude Code: 대화 줄을 읽고 나뉜 답은 합침', () => {
  const mine = el('div', '질문', { '[data-testid="user-message"]': [el('div', '질문')] });
  const rows = [mine, el('div', '앞 답'), el('div', '뒤 답')];
  assert.deepStrictEqual(read(site('claude.ai', '/code/session_1', { '[data-testid="transcript-row"]': rows })), [
    { role: 'user', content: '질문' }, { role: 'assistant', content: '앞 답\n\n뒤 답' },
  ]);
});

test('Claude Code: 작업 중은 진행 줄의 상태, 중지는 이름이 정확한 버튼', () => {
  const named = n => el('button', '', {}, { 'aria-label': n });
  const line = v => el('div', '', {}, { 'data-turn-working': v });
  const buttons = [named('백그라운드에서 실행: stop server'), named('중지')];
  const busy = site('claude.ai', '/code/session_1', { '[data-testid="code-working-line"]': [line('true')], 'button[aria-label]': buttons });
  assert.strictEqual(busy.working(), true);
  assert.strictEqual(busy.stopButton(), buttons[1]);
  const idle = site('claude.ai', '/code/session_1', { '[data-testid="code-working-line"]': [line('false')], 'button[aria-label]': buttons });
  assert.strictEqual(idle.working(), false);
});

test('ChatGPT: 새 구조에서 내 글·답을 읽고, 작업 중은 턴 상태, 중지는 이름이 정확한 버튼', () => {
  const mine = el('div', '내가 한 말: Reply', { '[data-thread-reading-passage]': [el('div', 'Reply with MANGO')] }, { 'data-user-message-bubble': 'true' });
  const answer = el('div', 'MANGO', {}, { 'data-response-body': 'x' });
  const dom = { '[data-user-message-bubble="true"], [data-response-body]': [mine, answer], 'button[aria-label]': [] };
  assert.deepStrictEqual(read(site('chatgpt.com', '/c/1', dom)), [
    { role: 'user', content: 'Reply with MANGO' }, { role: 'assistant', content: 'MANGO' },
  ]);
  assert.strictEqual(site('chatgpt.com', '/c/1', dom).working(), false);
  const stop = el('button', '', {}, { 'aria-label': '중지' });
  const busy = site('chatgpt.com', '/c/1', { ...dom, '[data-talvt-turn-state="in_progress"]': [el('div', '')] });
  assert.strictEqual(busy.working(), true);
  assert.strictEqual(site('chatgpt.com', '/c/1', { ...dom, 'button[aria-label]': [stop] }).stopButton(), stop);
});

test('Claude 채팅: 답은 assistant-message, 생성 중은 data-is-streaming, 중지는 응답 중지', () => {
  const mine = el('div', '질문', {}, { 'data-testid': 'user-message' });
  const answer = el('div', '답', {}, { 'data-testid': 'assistant-message' });
  const shape = '[data-testid="user-message"], [data-testid="assistant-message"]';
  const stop = el('button', '', {}, { 'aria-label': '응답 중지' });
  const dom = { [shape]: [mine, answer], 'button[aria-label]': [stop], '[data-is-streaming="true"]': [el('div', '')] };
  assert.deepStrictEqual(read(site('claude.ai', '/chat/1', dom)), [{ role: 'user', content: '질문' }, { role: 'assistant', content: '답' }]);
  assert.strictEqual(site('claude.ai', '/chat/1', dom).working(), true);
  assert.strictEqual(site('claude.ai', '/chat/1', { [shape]: [mine, answer], 'button[aria-label]': [] }).working(), false);
});

test('ChatGPT·Claude 채팅: 새 구조가 없으면 예전 규칙으로 읽음', () => {
  const old = el('div', '예전 답', {}, { 'data-message-author-role': 'assistant' });
  const dom = { '[data-message-author-role="user"], [data-message-author-role="assistant"]': [old] };
  assert.deepStrictEqual(read(site('chatgpt.com', '/c/1', dom)), [{ role: 'assistant', content: '예전 답' }]);
});

test('ChatGPT: 빈 화면에서 만든 규칙도 새 구조가 생기면 작업 중으로 판정', () => {
  const dom = {};
  const s = site('chatgpt.com', '/', dom);
  assert.strictEqual(s.working(), false);
  assert.strictEqual(s.replyNodes(), null);
  const answer = el('div', 'MANGO', {}, { 'data-response-body': 'x' });
  dom['[data-user-message-bubble="true"], [data-response-body]'] = [answer];
  dom['[data-response-body]'] = [answer];
  dom['[data-talvt-turn-state="in_progress"]'] = [el('div', '')];
  assert.strictEqual(s.working(), true);
  assert.strictEqual(s.replyNodes()[0], answer);
  assert.deepStrictEqual(read(s), [{ role: 'assistant', content: 'MANGO' }]);
});

test('Claude 채팅: 빈 화면에서 만든 규칙도 새 구조가 생기면 답 칸과 작업 중을 읽음', () => {
  const dom = {};
  const s = site('claude.ai', '/new', dom);
  assert.strictEqual(s.working(), false);
  assert.strictEqual(s.replyNodes(), null);
  const answer = el('div', '답', {}, { 'data-testid': 'assistant-message' });
  dom['[data-testid="user-message"], [data-testid="assistant-message"]'] = [answer];
  dom['[data-testid="assistant-message"]'] = [answer];
  dom['button[aria-label]'] = [el('button', '', {}, { 'aria-label': '응답 중지' })];
  assert.strictEqual(s.working(), true);
  assert.strictEqual(s.replyNodes()[0], answer);
  assert.strictEqual(s.replyText(answer), '답');
});
