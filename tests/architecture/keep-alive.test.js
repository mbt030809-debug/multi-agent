// MainScreen·서비스는 Termux 에서 시험할 수 없어, 서비스를 켜고 끄는 연결 지점을 소스에서 확인
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const read = (file) => fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app', file), 'utf8');

test('서비스를 켜고 끄는 판단은 화면 다시 그리기를 거치지 않는다', () => {
  const screen = read('ui/MainScreen.kt');
  const flow = screen.match(/snapshotFlow \{([\s\S]*?)\}\.collect \{ keepAliveGate\.check\(\) \}/);
  assert.ok(flow, 'snapshotFlow 로 KeepAliveGate 를 부른다');
  for (const state of ['orchV2Tick', 'idleCompactingNow', 'chatState.sendingMap', 'chatState.webQuestionMap', 'CliPtyBridge.waitingForUser()']) {
    assert.ok(flow[1].includes(state), state);
  }
  assert.equal(screen.split('AgentKeepAliveService.stop(').length - 1, 1, '끄는 곳은 KeepAliveGate 의 turnOff 하나');
});

test('판단에 보내는 중·자동 압축·오케가 모두 들어간다', () => {
  const work = read('ui/MainScreen.kt').match(/service\.keepAliveWork\(([\s\S]*?)\n {16}\)/)[1];
  for (const part of ['chatState.sendingMap', 'idleCompactingNow', 'orchV2Engine.isActive()', 'orchV2Engine.isProgressing(']) {
    assert.ok(work.includes(part), part);
  }
});

test('wakelock 은 늘 상한 시간을 두고, 여러 번 잡아도 한 번에 풀린다', () => {
  const service = read('service/AgentKeepAliveService.kt');
  assert.ok(!/\.acquire\(\s*\)/.test(service));
  const hold = service.slice(service.indexOf('fun holdWakeLock'), service.indexOf('fun dropWakeLock'));
  assert.ok(hold.includes('setReferenceCounted(false)'));
  assert.ok(hold.includes('acquire(WAKE_LOCK_LIMIT_MS)'));
});

test('시스템이 화면만 없애도 서비스를 정리한다', () => {
  const activity = read('MainActivity.kt');
  const destroy = activity.slice(activity.indexOf('override fun onDestroy()'));
  assert.ok(!destroy.slice(0, destroy.indexOf('AgentKeepAliveService.stop')).includes('if (isFinishing)'));
});
