// 웹 답 완료(onDone)는 화면 스레드 밖에서 시작하므로, 거기서 읽는 맵은 동시에 바뀌어도 안전해야 함
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const src = fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app/webview/HeadlessWebBridge.kt'), 'utf8');

test('onDone 이 화면 스레드로 넘어가기 전에 읽는 맵은 ConcurrentHashMap 이다', () => {
  const start = src.indexOf('fun onDone(requestId: String, rawText: String)');
  const end = src.indexOf('mainHandler.post', start);
  assert.ok(start > 0 && end > start);
  const offMain = src.slice(start, end);
  const maps = [...src.matchAll(/^    (?:private |internal )?val (\w+)(?::[^=]+)? = (mutable(?:Map|Set|List)Of|java\.util\.concurrent\.ConcurrentHashMap|ArrayDeque)\b/gm)];
  const used = maps.filter(m => new RegExp(`\\b${m[1]}\\b`).test(offMain));
  assert.deepStrictEqual(used.map(m => m[1]).sort(), ['activeReqByKey', 'lastPageUrls', 'sleptUrls']);
  for (const m of used) assert.strictEqual(m[2], 'java.util.concurrent.ConcurrentHashMap', m[1]);
});
