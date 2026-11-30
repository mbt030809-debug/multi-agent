// 모델 목록 읽기·전환 스크립트 전체를 가짜 화면과 가짜 시계로 실행해 대기 방식을 시험
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

const SOURCE = fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app/webview/HeadlessWebBridge.kt'), 'utf8');

function functionScript(name, target) {
  const from = SOURCE.indexOf(`fun ${name}(`);
  const start = SOURCE.indexOf('val js = """', from) + 'val js = """'.length;
  let js = SOURCE.slice(start, SOURCE.indexOf('""".trimIndent()', start));
  for (const shared of ['PICKER_FIND_JS', 'MODEL_CONFIRM_JS', 'MODEL_MATCH_JS', 'MODEL_LIST_JS', 'WAIT_JS']) {
    js = js.split('$' + shared).join(sharedScript(shared));
  }
  js = js.split('$efforts').join(String(target === true));
  if (name === 'switchWebEffort') js = js.split('$arr').join(JSON.stringify([target]));
  // 화면 접근 함수는 가짜로 바꿈
  js = js.split('$DEEP_QUERY_JS').join('').split('$FULL_CLICK_JS').join('');
  return js.split('$quotedReq').join('"r"').split('$quoted').join(JSON.stringify(typeof target === 'string' ? target : ''));
}

/** pickerAt: 모델 버튼이 나타나는 시각, menuDelay: 누른 뒤 메뉴가 열리기까지 */
function run(script, { pickerAt = 0, menuDelay = 100, pickerText = 'Sonnet 5.5', items = ['Sonnet 5.5', 'Haiku 5.5'], earlyButton = null, dialogText = null }) {
  let now = 0, order = 0, open = false, result = null, doneAt = null;
  const timers = [];
  const setTimeout = (fn, ms) => timers.push({ at: now + (ms || 0), order: order++, fn });
  const element = (tagName, text, extra) => Object.assign({
    tagName, innerText: text, children: [], parentElement: null, contains: () => false,
    getAttribute: () => null, querySelectorAll: () => [],
  }, extra);
  const clicks = [];
  const picker = element('BUTTON', pickerText);
  const early = earlyButton && element('BUTTON', earlyButton);
  const options = items.map(text => element('DIV', text, { getAttribute: n => (n === 'role' ? 'menuitemradio' : null) }));
  let dialogOpen = false;
  const cancel = element('BUTTON', '취소', { click: () => { clicks.push('취소'); dialogOpen = false; } });
  const dialog = element('DIV', dialogText, { querySelectorAll: () => [cancel] });
  const queryAllDeep = selector => {
    if (selector.includes('[role="dialog"]')) return dialogOpen ? [dialog] : [];
    if (selector.includes('contenteditable') || selector.includes('alertdialog')) return [];
    if (selector.startsWith('button, [role="button"]')) return [early, now >= pickerAt ? picker : null].filter(Boolean);
    if (selector === '*') return [];
    return open ? options : [];
  };
  const context = {
    setTimeout, queryAllDeep, isShown: () => true, snapshotVisible: () => new Set(),
    fullClick: el => {
      clicks.push(el.innerText);
      if (el === picker) { if (open) open = false; else setTimeout(() => { open = true; }, menuDelay); }
      else if (options.includes(el)) {
        open = false;
        if (dialogText) dialogOpen = true; else picker.innerText = el.innerText;
      }
    },
    location: { pathname: '/app' }, document: { body: null, querySelector: () => null }, KeyboardEvent: function () {},
    window: { MbtABridge: { onChunk: (id, json) => { result = JSON.parse(json); doneAt = now; } } },
  };
  vm.createContext(context);
  vm.runInContext(script, context);
  while (timers.length && result === null) {
    timers.sort((a, b) => a.at - b.at || a.order - b.order);
    const timer = timers.shift();
    now = timer.at;
    timer.fn();
  }
  return { result, doneAt, clicks, open, dialogOpen };
}

test('목록: 바로 보이면 1초 안에 읽고 메뉴를 닫음', () => {
  const r = run(functionScript('listWebModels'), {});
  assert.deepStrictEqual(Array.from(r.result), ['Sonnet 5.5', 'Haiku 5.5']);
  assert.ok(r.doneAt <= 500, `${r.doneAt}ms`);
  assert.strictEqual(r.open, false);
});

test('목록: 모델 버튼이 5초 뒤에 나타나도 읽음', () => {
  const r = run(functionScript('listWebModels'), { pickerAt: 5000 });
  assert.strictEqual(r.result.length, 2);
  assert.ok(r.doneAt >= 5000 && r.doneAt <= 5600, `${r.doneAt}ms`);
});

test('목록: 버튼이 끝내 없으면 한도에서 빈 목록', () => {
  const r = run(functionScript('listWebModels'), { pickerAt: 1e9 });
  assert.deepStrictEqual(Array.from(r.result), []);
  assert.ok(r.doneAt <= 8200, `${r.doneAt}ms`);
});

test('목록: 모델 버튼보다 먼저 보이는 다른 Claude 버튼은 누르지 않음', () => {
  const r = run(functionScript('listWebModels'), { pickerAt: 600, earlyButton: 'Claude' });
  assert.strictEqual(r.result.length, 2);
  assert.ok(!r.clicks.includes('Claude'));
});

test('전환: 메뉴가 바로 열리면 2초 안에 끝남', () => {
  const r = run(functionScript('switchWebModel', 'haiku 5.5'), {});
  assert.strictEqual(r.result.clicked, 'haiku 5.5');
  assert.strictEqual(r.result.labelMatches, true);
  assert.ok(r.doneAt <= 1500, `${r.doneAt}ms`);
});

test('전환: 이미 선택된 항목이 아니어도 늦게 열리는 메뉴를 기다리고, 안 열리면 한 번만 다시 누름', () => {
  const slow = run(functionScript('switchWebModel', 'haiku 5.5'), { pickerAt: 1000, menuDelay: 900 });
  assert.strictEqual(slow.result.labelMatches, true);
  assert.strictEqual(slow.clicks.filter(t => t === 'Sonnet 5.5').length, 1);
});

test('전환: 모델 버튼이 없으면 nopicker', () => {
  const r = run(functionScript('switchWebModel', 'haiku 5.5'), { pickerAt: 1e9 });
  assert.strictEqual(r.result.error, 'nopicker');
  assert.ok(r.doneAt <= 3200, `${r.doneAt}ms`);
});

test('effort 목록: Haiku 화면에서도 메뉴의 effort 를 읽고 메뉴를 닫음', () => {
  const r = run(functionScript('listWebModels', true), { pickerText: 'Haiku 5.5', items: ['Haiku 5.5', '낮음', '중간\n추천', '높음'] });
  assert.deepStrictEqual(Array.from(r.result), ['낮음', '중간', '높음']);
  assert.strictEqual(r.open, false);
});

test('effort 전환: 고른 항목을 누르고 메뉴를 닫음', () => {
  const r = run(functionScript('switchWebEffort', '높음'), { pickerText: 'Haiku 5.5', items: ['낮음', '높음'] });
  assert.strictEqual(r.result.clicked, '높음');
  assert.ok(r.clicks.includes('높음'));
  assert.strictEqual(r.open, false);
});

test('effort 전환: 확인 창이 뜨면 취소해서 닫고 창의 글을 알려줌', () => {
  const r = run(functionScript('switchWebEffort', '높음'), { pickerText: 'Haiku 5.5', items: ['낮음', '높음'], dialogText: '설정을 바꿀까요?' });
  assert.strictEqual(r.result.error, 'dialog');
  assert.strictEqual(r.result.dialog, '설정을 바꿀까요?');
  assert.ok(!r.result.clicked);
  assert.strictEqual(r.dialogOpen, false);
});
