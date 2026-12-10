// MainActivity 는 한 번에 하나만 살아 있어야 함.
// 인스턴스가 겹치면 SessionRepository·ChatRunner·HeadlessWebBridge 가 인스턴스마다 따로 생겨
// 옛 인스턴스가 받은 답(알림 포함)이 지금 보는 화면에 없는 문제가 생김 (docs/WORKLOG.md 2026-12-05)
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const manifest = fs.readFileSync(path.join(__dirname, '../../app/src/main/AndroidManifest.xml'), 'utf8');

test('MainActivity 는 singleTask 로 인스턴스가 겹치지 않음', () => {
  const tag = /<activity\b[^>]*android:name="\.MainActivity"[^>]*>/.exec(manifest);
  assert.ok(tag, 'MainActivity 선언을 찾지 못함');
  assert.match(tag[0], /android:launchMode="singleTask"/);
});

test('MainActivity 는 알림 탭을 새 인스턴스 없이 onNewIntent 로 받음', () => {
  const src = fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app/MainActivity.kt'), 'utf8');
  assert.match(src, /override fun onNewIntent\([^)]*\)\s*\{[^}]*handleNotificationIntent\(intent\)/s);
});
