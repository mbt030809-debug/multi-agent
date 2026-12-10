// 앱이 Termux 에서 실행하는 agy 리모트 스크립트를 가짜 agy 로 시험
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync, execSync } = require('node:child_process');

const BASH = execSync('command -v bash', { encoding: 'utf8' }).trim();
const SCRIPT = fs.readFileSync(path.join(__dirname, '../../app/src/main/assets/mbta-agy.sh'), 'utf8');

// 실제 agy 처럼: 인자를 기록하고, 실행 로그에 원격 연결·대화를 남기고(열어 둠), 주소를 찍음. 새 폴더에서는 신뢰 질문
function setup({ trustPrompt = false } = {}) {
  const home = fs.mkdtempSync(path.join(os.tmpdir(), 'mbta-agy-'));
  const logs = path.join(home, '.gemini/antigravity-cli/log');
  fs.mkdirSync(logs, { recursive: true });
  fs.mkdirSync(path.join(home, '.local/bin'), { recursive: true });
  fs.mkdirSync(path.join(home, 'prefix/bin'), { recursive: true });
  const body = `
echo "$*" >> "$HOME/calls"; pwd -P > "$HOME/cwd"
n=$(ls "$HOME/.gemini/antigravity-cli/log" | wc -l); id="aaaa000$n"
LOG="$HOME/.gemini/antigravity-cli/log/cli-$n.log"
conv=cafe000$n; case "$*" in *--resume*) conv=$(echo "$*" | sed -E 's/.*--resume ([^ ]+).*/\\1/');; esac
exec 3>>"$LOG"
echo "workspaceDirs=[$(pwd -P)] appDataDir=x" >&3
echo "[remote-control-$id-v2] Starting V2 remote control connection" >&3
echo "Starting conversation update stream for $conv" >&3
${trustPrompt ? 'echo "Do you trust the contents of this project?"; read -r _' : ''}
echo "/remote-control"; echo "Open https://antigravity.google.com/r/$id-v2 on another device to take"
while :; do sleep 1; done`;
  fs.writeFileSync(path.join(home, '.local/bin/agy'), `#!${BASH}\n${body}\n`, { mode: 0o755 });
  for (const tool of ['bash', 'env', 'mkdir', 'cksum', 'cut', 'cat', 'tr', 'grep', 'tail', 'head', 'setsid', 'nohup', 'sleep', 'rm', 'script', 'mkfifo', 'stty', 'sed', 'awk', 'ls', 'wc', 'readlink', 'kill', 'pwd']) {
    try { fs.symlinkSync(execSync(`type -P ${tool}`, { encoding: 'utf8', shell: BASH }).trim(), path.join(home, 'prefix/bin', tool)); } catch {}
  }
  const run = (...args) => spawnSync(BASH, ['-c', SCRIPT, 'mbta-agy', ...args], {
    env: { HOME: home, PREFIX: path.join(home, 'prefix'), PATH: path.join(home, 'prefix/bin'), LD_PRELOAD: process.env.LD_PRELOAD || '', MBTA_NO_WAKE_LOCK: '1', MBTA_RC_WAIT: '8' },
    encoding: 'utf8', timeout: 30000,
  });
  const calls = () => (fs.existsSync(path.join(home, 'calls')) ? fs.readFileSync(path.join(home, 'calls'), 'utf8').trim().split('\n') : []);
  // 켜 둔 agy 를 이 시험이 만든 것만 끔 (경로로 구분)
  const killAgy = () => {
    const state = path.join(home, '.cache/mbta-agy');
    for (const f of fs.existsSync(state) ? fs.readdirSync(state) : []) {
      if (!f.endsWith('.pid')) continue;
      const pid = Number(fs.readFileSync(path.join(state, f), 'utf8'));
      try { process.kill(-pid, 'SIGKILL'); } catch {}
      try { process.kill(pid, 'SIGKILL'); } catch {}
    }
    const out = spawnSync('pgrep', ['-f', path.join(home, '.local/bin/agy')], { encoding: 'utf8' }).stdout.split('\n').filter(Boolean);
    out.forEach(p => { try { process.kill(Number(p), 'SIGKILL'); } catch {} });
  };
  const stop = () => { killAgy(); fs.rmSync(home, { recursive: true, force: true }); };
  return { home, run, calls, stop, killAgy };
}
const URL_RE = /^https:\/\/antigravity\.google\.com\/r\/[0-9a-f-]+-v2$/;

test('폴더에서 agy 를 리모트 모드로 켜 주소만 출력하고, 켜져 있으면 다시 켜지 않음', () => {
  const s = setup();
  try {
    fs.mkdirSync(path.join(s.home, 'work'));
    const first = s.run('start', '~/work', 'default');
    assert.strictEqual(first.status, 0, first.stderr);
    assert.match(first.stdout.trim(), URL_RE);
    assert.strictEqual(s.run('start', '~/work', 'default').stdout.trim(), first.stdout.trim());
    assert.deepStrictEqual(s.calls(), ['--remote-control']);
    assert.strictEqual(fs.readFileSync(path.join(s.home, 'cwd'), 'utf8').trim(), fs.realpathSync(path.join(s.home, 'work')));
  } finally { s.stop(); }
});

test('권한 모드는 agy 옵션으로 바뀜', () => {
  const s = setup();
  try {
    fs.mkdirSync(path.join(s.home, 'work'));
    s.run('start', '~/work', 'acceptEdits');
    s.run('start', '~/work', 'bypassPermissions');
    assert.deepStrictEqual(s.calls(), ['--remote-control --mode accept-edits', '--remote-control --dangerously-skip-permissions']);
  } finally { s.stop(); }
});

test('새로 만든 폴더의 신뢰 질문만 넘기고, 원래 있던 폴더는 안내', () => {
  const s = setup({ trustPrompt: true });
  try {
    const made = s.run('start', '~/new dir', 'default');
    assert.strictEqual(made.status, 0, made.stderr);
    fs.mkdirSync(path.join(s.home, 'old'));
    const old = s.run('start', '~/old', 'default');
    assert.strictEqual(old.status, 17, old.stderr);
    assert.match(old.stderr, /신뢰를 승인/);
  } finally { s.stop(); }
});

test('꺼진 연결은 같은 폴더·대화로 다시 켜고 새 주소를 줌, 켜져 있으면 그대로', () => {
  const s = setup();
  try {
    fs.mkdirSync(path.join(s.home, 'work'));
    const url1 = s.run('start', '~/work', 'default').stdout.trim();
    assert.strictEqual(s.run('alive', url1).status, 0);
    assert.strictEqual(s.run('resume', url1, 'default').stdout.trim(), url1);
    s.killAgy();
    const dead = s.run('alive', url1);
    assert.strictEqual(dead.status, 21);
    const again = s.run('resume', url1, 'default');
    assert.strictEqual(again.status, 0, again.stderr);
    assert.match(again.stdout.trim(), URL_RE);
    assert.notStrictEqual(again.stdout.trim(), url1);
    assert.strictEqual(s.calls().at(-1), '--resume cafe0000 --remote-control');
    assert.strictEqual(fs.readFileSync(path.join(s.home, 'cwd'), 'utf8').trim(), fs.realpathSync(path.join(s.home, 'work')));
  } finally { s.stop(); }
});

test('기록이 없는 주소, 잘못된 주소·모드는 켜지 않고 알림', () => {
  const s = setup();
  try {
    assert.strictEqual(s.run('resume', 'https://antigravity.google.com/r/ffff-v2', 'default').status, 18);
    assert.strictEqual(s.run('resume', 'x; rm -rf /', 'default').status, 18);
    assert.strictEqual(s.run('start', '~/work', 'x; rm -rf /').status, 14);
    assert.deepStrictEqual(s.calls(), []);
  } finally { s.stop(); }
});
