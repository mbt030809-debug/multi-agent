// 웹 창을 닫거나 첨부할 때의 순서·판정 규칙 (Android 의존이라 JVM 시험이 어려운 부분을 소스에서 검사)
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const src = rel => fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app', rel), 'utf8');
// 선언부터 다음 같은 들여쓰기의 닫는 괄호까지
const body = (text, decl) => {
  const start = text.indexOf(decl);
  assert.ok(start >= 0, `${decl} 를 찾지 못함`);
  return text.slice(start, text.indexOf('\n    }', start));
};

test('/clear 는 웹 창을 닫기 전에 실행 중인 전송과 v2 작업을 멈춤', () => {
  const fn = body(src('ui/MainScreen.kt'), 'fun clearSessionMessages(');
  const release = fn.indexOf('releaseWebView(');
  assert.ok(release >= 0);
  for (const call of ['cancelSessionTask(session, conn, drainQueue = false)', 'cancelV2OpenTasks(']) {
    const at = fn.indexOf(call);
    assert.ok(at >= 0 && at < release, `${call} 가 releaseWebView 앞에 있어야 함`);
  }
});

test('releaseWebView 는 지운 요청의 onError 를 부름', () => {
  assert.match(body(src('webview/HeadlessWebBridge.kt'), 'override fun releaseWebView('), /\.onError\(/);
});

test('첨부는 이벤트를 보냈다는 것만으로 성공이 아님', () => {
  const fn = body(src('webview/HeadlessWebBridge.kt'), 'suspend fun attachFileToWebInputSuspend(');
  assert.doesNotMatch(fn, /return firstRes == "paste_drop_sent"|return true\s*\}\s*\}\s*pendingAutoUploadUris/);
  assert.match(fn, /attachSucceeded\(firstRes, previewShown = false, chooserTookFile = chooserTookFile\)/);
});
