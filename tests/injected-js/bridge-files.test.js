// 브릿지가 앱의 파일 카드에 내려줄 수 있는 경로 규칙 (자격증명은 막고 agy 가 만든 이미지는 허용)
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const BRIDGE = path.join(__dirname, '../../scripts/mbta-bridge.py');

function allowed(home, files) {
  for (const f of files) {
    fs.mkdirSync(path.dirname(path.join(home, f)), { recursive: true });
    fs.writeFileSync(path.join(home, f), 'x');
  }
  const code = `
import importlib.util, json, os
spec = importlib.util.spec_from_file_location("bridge", ${JSON.stringify(BRIDGE)})
m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m)
print(json.dumps({f: bool(m.safe_download_path(os.path.join(os.environ["HOME"], f))) for f in ${JSON.stringify(files)}}))`;
  const r = spawnSync('python3', ['-I', '-c', code], { env: { HOME: home, PATH: process.env.PATH }, encoding: 'utf8' });
  assert.strictEqual(r.status, 0, r.stderr);
  return JSON.parse(r.stdout);
}

test('agy 가 만든 이미지(brain)는 허용하고, 그 안의 기록·로그와 다른 숨김 폴더는 막음', () => {
  const home = fs.mkdtempSync(path.join(os.tmpdir(), 'mbta-bridge-'));
  try {
    const brain = '.gemini/antigravity-cli/brain/c1';
    const result = allowed(home, [
      'work/out.png',
      `${brain}/chart.png`,
      `${brain}/sub/chart.png`,
      `${brain}/.user_uploaded/photo.jpg`,
      `${brain}/.system_generated/logs/media/step_1_media_0.png`,
      `${brain}/.system_generated/logs/steps.json`,
      `${brain}/.system_generated/other/x.png`,
      '.gemini/antigravity-cli/history.json',
      '.gemini/antigravity-cli/brain/x.png',
      '.claude/secret.json',
      '.ssh/key.txt',
    ]);
    assert.deepStrictEqual(result, {
      'work/out.png': true,
      [`${brain}/chart.png`]: true,
      [`${brain}/sub/chart.png`]: true,
      [`${brain}/.user_uploaded/photo.jpg`]: true,
      [`${brain}/.system_generated/logs/media/step_1_media_0.png`]: true,
      [`${brain}/.system_generated/logs/steps.json`]: false,
      [`${brain}/.system_generated/other/x.png`]: false,
      '.gemini/antigravity-cli/history.json': false,
      '.gemini/antigravity-cli/brain/x.png': false,
      '.claude/secret.json': false,
      '.ssh/key.txt': false,
    });
  } finally { fs.rmSync(home, { recursive: true, force: true }); }
});
