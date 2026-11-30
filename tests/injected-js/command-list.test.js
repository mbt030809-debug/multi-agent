// readCommandMenu 의 주입 스크립트: 메뉴 이름만 읽고, 넣은 / 는 지우며, 작성 중인 글은 건드리지 않음
const fs = require('fs');
const path = require('path');
const assert = require('assert');
const { sharedScript } = require('./extract');

const src = fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app/webview/HeadlessWebBridge.kt'), 'utf8');
let js = /fun readCommandMenu[\s\S]*?val js = """([\s\S]*?)"""/.exec(src)[1];
for (const n of ['DEEP_QUERY_JS', 'WAIT_JS']) js = js.split('$' + n).join(sharedScript(n));
js = js.split('$quotedReq').join('"r"');

function run(draft, lateMs, query = '') {
  return new Promise((resolve) => {
    let late = false;
    if (lateMs) setTimeout(() => { late = true; }, lateMs);
    const box = { innerText: draft, focus() {}, getClientRects: () => [1] };
    const items = ['model', '/pony-tail\nLazy mode', '새 항목'].map((t) => ({ innerText: t }));
    global.window = { MbtABridge: { onChunk: (_, p) => resolve({ names: JSON.parse(p), text: box.innerText }) } };
    global.document = {
      querySelectorAll: (s) => s === '*' ? [] : s.includes('menuitem') ? (box.innerText === '/' + query ? items.concat(late ? [{ innerText: 'late-skill' }] : []) : []) : [box],
      execCommand: (cmd, _, v) => { if (cmd === 'insertText') box.innerText += v; if (cmd === 'delete') box.innerText = ''; },
    };
    new Function(js.split('$quotedQuery').join(JSON.stringify(query)))();
  });
}

(async () => {
  assert.deepStrictEqual(await run(''), { names: ['model', 'pony-tail'], text: '' });
  // 스킬이 늦게 붙어도 읽음
  assert.deepStrictEqual((await run('', 500)).names, ['model', 'pony-tail', 'late-skill']);
  // 검색어를 넣어 읽고, 넣은 글을 모두 지움
  assert.deepStrictEqual(await run('', 0, 'pony'), { names: ['model', 'pony-tail'], text: '' });
  assert.deepStrictEqual(await run('작성 중'), { names: [], text: '작성 중' });
  console.log('command-list ok');
})().catch((e) => { console.error(e); process.exit(1); });
