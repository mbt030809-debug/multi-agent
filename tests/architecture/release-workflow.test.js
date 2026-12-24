// 커밋 메시지 같은 바깥 글이 CI 의 셸 명령으로 실행되지 않게 함
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const workflow = fs.readFileSync(path.join(__dirname, '../../.github/workflows/build-apk.yml'), 'utf8');

/** run 에 적힌 셸 명령만 모음 (한 줄과 `|` 블록) */
function runScripts(yml) {
  const out = [];
  const lines = yml.split('\n');
  for (let i = 0; i < lines.length; i++) {
    const m = lines[i].match(/^(\s*)(?:- )?run:\s*(.*)$/);
    if (!m) continue;
    const body = [m[2]];
    while (i + 1 < lines.length && (lines[i + 1].trim() === '' || lines[i + 1].match(/^\s*/)[0].length > m[1].length)) body.push(lines[++i]);
    out.push(body.join('\n'));
  }
  return out;
}

test('CI 의 run 에 ${{ }} 값을 직접 넣지 않는다', () => {
  const scripts = runScripts(workflow);
  assert.ok(scripts.length >= 4);
  for (const script of scripts) assert.ok(!script.includes('${{'), script);
});

test('릴리즈 설명은 env 로 받은 커밋 메시지를 따옴표로 감싸 쓴다', () => {
  assert.match(workflow, /^\s+RELEASE_NOTES: \$\{\{ github\.event\.head_commit\.message \}\}$/m);
  assert.ok(runScripts(workflow).some((script) => script.includes('--notes "$RELEASE_NOTES"')));
});
