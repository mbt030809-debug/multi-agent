// HeadlessWebBridge.kt 안의 주입 스크립트를 꺼내 Kotlin 치환 변수를 채움
const fs = require('fs');
const path = require('path');

const WEBVIEW_DIR = path.join(__dirname, '../../app/src/main/java/com/mbta/app/webview');

function readSources() {
  return ['HeadlessWebBridge.kt', 'WebScripts.kt', 'WebHistoryQueries.kt', 'WebQuestionActions.kt', 'WebAccountUsage.kt']
    .map(name => fs.readFileSync(path.join(WEBVIEW_DIR, name), 'utf8'))
    .join('\n');
}

function rawString(src, name) {
  const m = new RegExp(`(?:val ${name}\\b[^=]*=|fun ${name}\\([\\s\\S]*?return)\\s*"""([\\s\\S]*?)"""`).exec(src);
  if (!m) throw new Error(`스크립트를 찾을 수 없음: ${name}`);
  return m[1];
}

function automationScript({ kind = 'GEMINI_WEB', prompt, checkMs }) {
  const src = readSources();
  let js = rawString(src, 'buildAutomationJs');
  for (const name of ['DEEP_QUERY_JS', 'ROW_TEXT_JS', 'CODE_LOG_JS']) js = js.split('$' + name).join(rawString(src, name));
  js = js.split('$siteJs').join(siteScript());
  const values = {
    $quotedReqId: JSON.stringify('r1'), $quotedKind: JSON.stringify(kind), $quotedPrompt: JSON.stringify(prompt),
    $checkMs: String(checkMs),
  };
  for (const [k, v] of Object.entries(values)) js = js.split(k).join(v);
  const left = js.match(/\$[A-Za-z{]\w*/g);
  if (left) throw new Error(`채우지 못한 Kotlin 변수: ${[...new Set(left)].join(', ')}`);
  return js;
}

function insertScript({ kind, prompt }) {
  const src = readSources();
  let js = rawString(src, 'buildInsertJs').split('$DEEP_QUERY_JS').join(rawString(src, 'DEEP_QUERY_JS'));
  const values = { $quotedInsertId: JSON.stringify('i1'), $quotedInsertKind: JSON.stringify(kind), $quotedInsertText: JSON.stringify(prompt) };
  for (const [k, v] of Object.entries(values)) js = js.split(k).join(v);
  const left = js.match(/\$[A-Za-z{]\w*/g);
  if (left) throw new Error(`채우지 못한 Kotlin 변수: ${[...new Set(left)].join(', ')}`);
  return js;
}

function siteScript() {
  return fs.readFileSync(path.join(__dirname, '../../app/src/main/assets/web-sites.js'), 'utf8');
}

function sharedScript(name) {
  return rawString(readSources(), name);
}

module.exports = { automationScript, insertScript, sharedScript, siteScript };
