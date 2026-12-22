// Kotlin 시험을 Termux 에서 돌릴 수 없어, 웹·터미널 제외 오케 통합과 보내기 버튼 2개·대기 중 보드 숨김을 소스에서 확인
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const read = (file) => fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app', file), 'utf8');

test('웹·터미널 제외 모든 세션의 입력바는 오케 보내기와 빠르게 보내기를 함께 둔다', () => {
  const conn = read('model/Connections.kt');
  assert.match(conn, /fun AiConnection\.supportsOrch\(\):\s*Boolean\s*=\s*!usesHiddenWebBridge\(\)\s*&&\s*kind\s*!=\s*ConnectionKind\.TERMUX_CLI/);
  const pane = read('ui/SessionPane.kt');
  assert.ok(pane.includes('val canOrch = connection?.supportsOrch() == true'));
  assert.ok(pane.includes('contentDescription = "오케 보내기"'));
  assert.ok(pane.includes('"빠르게 보내기"'));
  assert.ok(pane.includes('submitInput(if (canOrch) onSendDirect else onSendMessage)'));
  assert.ok(pane.includes('submitAskAnswer(onSendOrch)'));
  assert.ok(pane.includes('submitAskAnswer(onSendDirect)'));
});

test('빠르게 보내기는 오케를 거치지 않는 sendDirect 로, 오케 보내기는 supportsOrch 검사 후 v2 로 이어진다', () => {
  const main = read('ui/MainScreen.kt');
  assert.ok(main.includes('chatRunner.sendDirect(targetSess, targetConn, text)'));
  assert.ok(main.includes('onSendOrch = { text ->'));
  const runner = read('chat/ChatRunner.kt');
  assert.ok(runner.includes('afterQueue = true, directMain = true'));
  assert.match(runner, /if \(!directMain\) \{\s*env\.orchV2\(\)\?\.let \{ v2 -> if \(conn\.supportsOrch\(\) && v2\.accepts\(session\)\)/);
});

test('오케 현황 보드는 대기 중(열린 레인 없음 && 메인 비활성)일 때 숨긴다', () => {
  const board = read('ui/OrchV2BoardPanel.kt');
  assert.match(board, /internal fun shouldShowOrchBoard\(board: OrchV2BoardUi\): Boolean =\s*board\.lanes\.isNotEmpty\(\) \|\| board\.mainBusy/);
  assert.ok(board.includes('if (!shouldShowOrchBoard(board)) return'));
  const main = read('ui/MainScreen.kt');
  assert.ok(main.includes('if (shouldShowOrchBoard(v2Board))'));
  assert.ok(main.includes('else if (targetConn == null || targetConn.supportsOrch())'));
  assert.ok(main.includes('OrchRoleModelPickerDialog('));
});

test('오케 정지는 유휴 일반 PTY 를 취소하지 않고, sendNow 는 비활성 오케로 오라우팅하지 않는다', () => {
  const main = read('ui/MainScreen.kt');
  assert.ok(main.includes('if (targetConn != null && directBusy)'));
  assert.ok(main.includes('directMain = !(targetConn.supportsOrch() && isV2Active(targetSess))'));
  const runner = read('chat/ChatRunner.kt');
  assert.ok(runner.includes('fun sendNow(session: AgentSession, conn: AiConnection, textRaw: String, directMain: Boolean = true)'));
  const bridge = read('terminal/CliPtyBridge.kt');
  assert.ok(bridge.includes('if (!pending && !managed.busy) return false'));
  assert.match(bridge, /if \(cancelled\(\)\) \{\s*withContext\(Dispatchers\.Main\) \{ statusMap\[sessionId\] = "TUI 대기" \}/);
  assert.ok(bridge.includes('if (!cancels.hasOtherActive(sessionId)) clearTurnMark(sessionId)'));
  assert.ok(bridge.includes('if (ptys[sessionId]?.busy != true) clearTurnMark(sessionId)'));
});

test('오케 라우터·워커 모델 설정은 세션별로 저장·조회한다', () => {
  const main = read('ui/MainScreen.kt');
  assert.ok(main.includes('AppPrefs.getEffectiveOrchV2Slot(context, target.id, com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROUTER)'));
  assert.ok(main.includes('AppPrefs.getEffectiveOrchV2Slot(context, target.id, com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROLE_IMPL)'));
  assert.ok(main.includes('AppPrefs.setSessionOrchV2Slot('));
  assert.ok(main.includes('AppPrefs.clearSessionOrchV2Overrides(context, session.id)'));
  assert.ok(main.includes('AppPrefs.getEffectiveOrchV2Slot(\n                    context,\n                    folderSessionId,\n                    com.mbta.app.data.AppPrefs.ORCH_V2_SLOT_ROUTER'));
});
