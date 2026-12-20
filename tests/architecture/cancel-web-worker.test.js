// Kotlin 시험을 Termux 에서 돌릴 수 없어, 워커 취소 연결을 소스에서 확인
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const read = (file) => fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app', file), 'utf8');

test('웹 연결을 쓴 워커를 취소하면 웹 생성도 멈춘다', () => {
  const engine = read('orch/v2/OrchV2Engine.kt');
  const worker = engine.slice(engine.indexOf('class GatewayWorkerPort'), engine.indexOf('class GatewayApprovedRunner'));
  assert.ok(worker.includes('running[taskId] = conn'));
  assert.match(worker, /c\.usesHiddenWebBridge\(\)\) \{\s*gateway\.cancelWebRequest\(webSessionKey\(c\.id, workerSessionId\(folderId, taskId\)\)\)/);
});
