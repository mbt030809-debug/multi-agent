// Claude Code 웹 대화 기록(CODE_LOG_JS)을 실제 기록 API 응답 모양으로 시험
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

const SID = 'session_01Abc';

function load(pages, path = '/code/' + SID) {
  const calls = [];
  const context = {
    location: { pathname: path },
    document: { cookie: 'a=1; lastActiveOrg=12345678-1234-1234-1234-123456789abc' },
    performance: { getEntriesByType: () => [] },
    window: {},
    fetch: (url, opts) => {
      calls.push({ url, opts });
      const page = pages.shift() || { data: [], has_more: false };
      return Promise.resolve({ ok: page.status === undefined, status: page.status || 200, json: () => Promise.resolve(page) });
    },
  };
  context.window = context;
  vm.createContext(context);
  vm.runInContext(sharedScript('CODE_LOG_JS'), context);
  context.calls = calls;
  return context;
}

const read = ctx => new Promise(done => ctx.codeLog(SID, (list, changed) => done({ list: list && JSON.parse(JSON.stringify(list)), changed })));

let n = 0;
const ev = (type, content, extra = {}) => ({ uuid: 'u' + n++, type, message: { role: type, content }, parent_tool_use_id: null, ...extra });
const text = t => ({ type: 'text', text: t });

test('사람이 보낸 글과 답의 글만 남기고, 도구로 나뉜 답은 하나로 합침', async () => {
  const events = [
    { uuid: 'x0', type: 'env_manager_log', data: {} },
    ev('user', '리프레쉬 1초마다 맞아?', { client_platform: 'web_claude_ai' }),
    ev('assistant', [text('코드와 폰에서 확인합니다.')]),
    ev('assistant', [{ type: 'tool_use', id: 't1', name: 'Bash', input: {} }]),
    ev('user', [{ type: 'tool_result', tool_use_id: 't1', content: '출력' }]),
    ev('user', [text('스킬 안내')], { isSynthetic: true }),
    ev('assistant', [text('하위 작업의 글')], { parent_tool_use_id: 't1' }),
    { uuid: 'x1', type: 'system', subtype: 'task_notification' },
    ev('assistant', [text('맞습니다. 1초마다였습니다.')]),
    ev('user', [text('[Request interrupted by user]')]),
    ev('user', [{ type: 'image' }, text('이거 비교해봐')]),
  ];
  const ctx = load([{ data: events, has_more: false, last_id: 'last' }]);
  const { list, changed } = await read(ctx);
  assert.deepStrictEqual(list, [
    { role: 'user', content: '리프레쉬 1초마다 맞아?' },
    { role: 'assistant', content: '코드와 폰에서 확인합니다.\n\n맞습니다. 1초마다였습니다.' },
    { role: 'user', content: '이거 비교해봐' },
  ]);
  assert.strictEqual(changed, true);
  const h = ctx.calls[0].opts.headers;
  assert.strictEqual(h['x-organization-uuid'], '12345678-1234-1234-1234-123456789abc');
  assert.match(ctx.calls[0].url, /^\/v1\/sessions\/session_01Abc\/events\?limit=500$/);
});

test('여러 쪽은 끝까지 받고, 다음에는 지난번 뒤의 기록만 받음', async () => {
  const ctx = load([
    { data: [ev('user', '질문')], has_more: true, last_id: 'p1' },
    { data: [ev('assistant', [text('답 앞')])], has_more: false, last_id: 'p2' },
    { data: [ev('assistant', [text('답 뒤')])], has_more: false, last_id: 'p3' },
    { data: [], has_more: false },
  ]);
  assert.deepStrictEqual((await read(ctx)).list, [{ role: 'user', content: '질문' }, { role: 'assistant', content: '답 앞' }]);
  assert.match(ctx.calls[1].url, /after_id=p1$/);
  const second = await read(ctx);
  assert.match(ctx.calls[2].url, /after_id=p2$/);
  assert.deepStrictEqual(second.list, [{ role: 'user', content: '질문' }, { role: 'assistant', content: '답 앞\n\n답 뒤' }]);
  // 새 기록이 없으면 changed=false
  assert.strictEqual((await read(ctx)).changed, false);
});

test('열린 화면이 다른 세션이거나 기록을 못 읽으면 null', async () => {
  assert.strictEqual((await read(load([], '/code/session_other'))).list, null);
  assert.strictEqual((await read(load([{ status: 404 }]))).list, null);
});

test('세션의 연결 상태를 읽어 끊김·연결됨·알 수 없음을 구분', async () => {
  const offline = ctx => new Promise(done => ctx.codeOffline(SID, done));
  const ctx = load([{ connection_status: 'disconnected' }, { connection_status: 'connected' }, {}, { status: 404 }, { session_status: 'archived' }]);
  assert.strictEqual(await offline(ctx), true);
  assert.strictEqual(await offline(ctx), false);
  assert.strictEqual(await offline(ctx), null);
  assert.strictEqual(await offline(ctx), null);
  assert.strictEqual(await offline(ctx), true);
  assert.strictEqual(ctx.calls[0].url, '/v1/sessions/' + SID);
});
