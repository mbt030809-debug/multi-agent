// 2026-11-29 실제 웹 모델 메뉴에서 읽은 항목 글자로 시험 (앱에는 모델 이름을 저장하지 않음)
const test = require('node:test');
const assert = require('node:assert');
const vm = require('node:vm');
const { sharedScript } = require('./extract');

const context = {};
vm.createContext(context);
vm.runInContext(sharedScript('MODEL_LIST_JS'), context);
const names = items => Array.from(context.modelNames(items));
const items = (...texts) => texts.map(text => ({ text, testId: '' }));

test('Gemini: 설명 아래 줄의 모델 이름을 읽고 업그레이드 안내 항목은 뺌', () => {
  const menu = items('자동 모드\n사용자의 요구에 맞게 조정', '일상생활 지원\n4 Hydrogen', '심층 분석\n4 Neon\n신규');
  menu.push({ text: '코드 및 복잡한 작업\n4 카본', testId: 'bard-mode-option-upsell_MODE_CATEGORY_ULTRA' });
  assert.deepStrictEqual(names(menu), ['자동 모드', '4 Hydrogen', '4 Neon']);
});

test('Claude: 같은 메뉴의 effort 항목은 모델로 읽지 않음', () => {
  const menu = items('Opus 5.5\n복잡한 작업과 일상 업무를 위해', 'Sonnet 5.5\n간단한 작업에 가장 효율적', 'Haiku 5.5\n가장 빠른 답변',
    '낮음', '중간\n추천', '높음', '엑스트라', '최대\n5× 이상 사용량');
  assert.deepStrictEqual(names(menu), ['Opus 5.5', 'Sonnet 5.5', 'Haiku 5.5']);
});

test('처음 보는 새 모델도 그대로 읽음', () => {
  assert.deepStrictEqual(names(items('Mythos 9\n새 모델', '심층 분석\n5 Argon', 'Mythos 9\n중복')), ['Mythos 9', '5 Argon']);
});

test('메뉴 닫기: Claude Code 화면에는 Escape 를 보내지 않음', () => {
  for (const [path, stillOpen, expected, expectedClicks] of [['/code/session_1', true, 0, 1], ['/app', true, 1, 1], ['/app', false, 0, 0]]) {
    let escapes = 0, clicks = 0;
    const ctx = {
      location: { pathname: path }, fullClick: () => clicks++, setTimeout: f => f(),
      KeyboardEvent: function () {}, document: { body: null, querySelector: () => ({ dispatchEvent: () => escapes++ }) },
    };
    vm.createContext(ctx);
    vm.runInContext(sharedScript('MODEL_LIST_JS'), ctx);
    ctx.closeModelMenu({}, () => stillOpen);
    assert.deepStrictEqual([clicks, escapes], [expectedClicks, expected], path);
  }
});

test('effort: 모델 메뉴에 함께 있는 항목을 웹에 보이는 글자로 읽음', () => {
  const menu = items('Haiku 5.5\n가장 빠른 답변', '낮음', '중간\n추천', '중간 추천', '높음', '엑스트라', '최대\n5× 이상 사용량', '추가 모델');
  assert.deepStrictEqual(Array.from(context.effortNames(menu)), ['낮음', '중간', '높음', '엑스트라', '최대']);
  assert.deepStrictEqual(Array.from(context.effortNames(items('Low', 'Extra high', 'Max'))), ['Low', 'Extra high', 'Max']);
});

test('effort: Gemini 의 사고 수준 항목은 설명 줄과 선택 표시 아이콘을 빼고 읽음', () => {
  const menu = items('일상생활 지원\n4 Hydrogen', '사고 수준', 'check\n낮음\n속도 및 효율성', '보통\n균형 잡힌 깊이', '높음\n매우 철저함');
  assert.deepStrictEqual(Array.from(context.effortNames(menu)), ['낮음', '보통', '높음']);
});

test('effort 펼침: 접힌 사고 수준 줄만 누르고, 펼쳐져 있으면 누르지 않음', () => {
  for (const [expanded, expectedClicks] of [['false', 1], [null, 1], ['true', 0]]) {
    const row = { innerText: '사고 수준\nexpand_more', getAttribute: () => expanded };
    let clicks = 0;
    const ctx = { queryAllDeep: () => [row], isShown: () => true, fullClick: () => clicks++ };
    vm.createContext(ctx);
    vm.runInContext(sharedScript('MODEL_LIST_JS'), ctx);
    ctx.openEffortSubmenu(new Set());
    assert.strictEqual(clicks, expectedClicks, String(expanded));
  }
});
