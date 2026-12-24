// 화면(Compose) 코드는 단위 시험으로 돌릴 수 없어, 쉬는 세션의 기록 확인과 움직이는 표시의 연결을 소스에서 확인
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const read = (p) => fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app', p), 'utf8');
const main = read('ui/MainScreen.kt');
const between = (s, from, to) => {
  const a = s.indexOf(from);
  const b = s.indexOf(to, a);
  assert.ok(a >= 0 && b > a, from);
  return s.slice(a, b);
};

test('보고 있는 CLI 세션은 기록이 바뀌었을 때만 읽는다', () => {
  const poll = between(main, 'suspend fun pollSession(', '// 대기열이 있는 웹 세션은');
  assert.ok(poll.includes('pollTranscript(sess, bridgeKind, effectiveCliId, conn.name)'));
  assert.ok(!/fetchSessionMessages\(|fetchLocalSessionMessages\(/.test(poll));
  // '답 이어받는 중' 확인은 기록을 건너뛰어도 매번 돎
  const after = poll.slice(poll.indexOf('pollTranscript('));
  assert.ok(after.includes('InterruptedMessages.isChecking(lastCli)') && after.includes('chatRunner.reattach(afterCli, conn)'));
});

test('폴더 메인은 읽기 전에 거르고, 반영한 뒤에만 읽음으로 남긴다', () => {
  const fn = between(main, 'suspend fun pollTranscript(', 'val lastRefreshAtMap');
  const order = ['RemoteMerge.appliesTo(sess)', 'transcriptPoll.fetch(', 'applyFetched(sess.id, fetched.messages)', 'if (after != null) transcriptPoll.settled(']
    .map((s) => fn.indexOf(s));
  assert.ok(order.every((i, n) => i >= 0 && (n === 0 || i > order[n - 1])), String(order));
  const apply = between(main, 'fun applyFetched(', 'val transcriptPoll');
  for (const guard of ['sendingMap[sessionId] == true', 'isV2Active(latest)', '!RemoteMerge.appliesTo(latest)']) {
    assert.ok(apply.includes(`if (${guard}) return null`), guard);
  }
});

test('확인 주기는 1.5초와 4초다', () => {
  assert.ok(main.includes('if (active) 1500L else 4000L'));
});

test('움직이는 값은 그리기 단계에서만 읽는다', () => {
  const dots = between(read('ui/SessionPane.kt'), 'private fun WavingDotsIndicator(', '@Composable\nprivate fun ChatBubble(');
  assert.equal(dots.split('anim.value').length - 1, 1);
  // 전의 offset 과 같게 정수 px 로 맞추고, 크기 다음·배경 앞에 둠
  assert.match(dots, /\.size\(5\.dp\)\s*(\/\/.*\s*)?\.graphicsLayer \{ translationY = anim\.value\.dp\.roundToPx\(\)\.toFloat\(\) \}\s*\.background\(/);

  const badge = read('ui/SessionStatusBadge.kt');
  assert.equal(badge.split('rot.value').length - 1, 1);
  assert.ok(badge.includes('Modifier.graphicsLayer { rotationZ = -rot.value }'));
  assert.ok(!/val rot by/.test(badge));
});
