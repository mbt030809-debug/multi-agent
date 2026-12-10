// 앱이 Termux 에서 실행하는 서버 시작 스크립트를 가짜 claude 로 시험
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn, spawnSync, execSync } = require('node:child_process');

// Termux 에는 /usr/bin/env 가 없음. 첫 줄 경로가 틀리면 PATH 의 진짜 claude 가 실행되므로 실제 bash 경로를 씀
const BASH = execSync('command -v bash', { encoding: 'utf8' }).trim();

const SCRIPT = fs.readFileSync(path.join(__dirname, '../../app/src/main/assets/mbta-rc.sh'), 'utf8');
const URL = 'https://claude.ai/code?environment=env_TEST123';

function setup(claudeBody) {
  const home = fs.mkdtempSync(path.join(os.tmpdir(), 'mbta-rc-'));
  fs.mkdirSync(path.join(home, '.local/bin'), { recursive: true });
  fs.mkdirSync(path.join(home, 'work dir'));
  fs.writeFileSync(path.join(home, '.local/bin/claude'),
    `#!${BASH}\necho "$*" >> "$HOME/calls"\n${claudeBody}\n`, { mode: 0o755 });
  // 진짜 claude 가 있는 폴더는 PATH 에서 빼고, 스크립트가 쓰는 PREFIX 도 가짜 폴더로 바꿈
  fs.mkdirSync(path.join(home, 'prefix/bin'), { recursive: true });
  const tools = ['bash', 'env', 'mkdir', 'cksum', 'cut', 'cat', 'tr', 'grep', 'tail', 'setsid', 'nohup', 'sleep', 'basename', 'rm', 'rmdir', 'node', 'sed', 'script', 'mkfifo', 'stty'];
  for (const tool of tools) {
    fs.symlinkSync(execSync(`type -P ${tool}`, { encoding: 'utf8', shell: BASH }).trim(), path.join(home, 'prefix/bin', tool));
  }
  const run = (dir = '~/work dir', mode = 'default') => spawnSync(BASH, ['-c', SCRIPT, 'mbta-rc', dir, mode], {
    env: { HOME: home, PREFIX: path.join(home, 'prefix'), PATH: path.join(home, 'prefix/bin'), LD_PRELOAD: process.env.LD_PRELOAD || '', MBTA_NO_WAKE_LOCK: '1', MBTA_RC_WAIT: '6' },
    encoding: 'utf8', timeout: 20000,
  });
  const calls = () => fs.readFileSync(path.join(home, 'calls'), 'utf8').trim().split('\n');
  const stop = () => {
    const state = path.join(home, '.cache/mbta-rc');
    for (const f of fs.existsSync(state) ? fs.readdirSync(state) : []) {
      if (f.endsWith('.pid')) { try { process.kill(Number(fs.readFileSync(path.join(state, f), 'utf8'))); } catch {} }
    }
    fs.rmSync(home, { recursive: true, force: true });
  };
  return { home, run, calls, stop };
}

// 실제 서버처럼 주소를 찍고 계속 실행 (명령줄에 remote-control 이 남도록 exec 를 쓰지 않음)
const SERVER = `printf '\\033[32mConnected\\033[0m\\nContinue coding at ${URL}\\n'\nwhile :; do sleep 1; done`;

test('서버를 켜서 주소만 출력하고, 켜져 있으면 다시 켜지 않음', () => {
  const s = setup(SERVER);
  try {
    const first = s.run();
    assert.strictEqual(first.status, 0, first.stderr);
    assert.strictEqual(first.stdout.trim(), URL);
    assert.strictEqual(s.run().stdout.trim(), URL);
    assert.strictEqual(s.calls().length, 1);
    assert.match(s.calls()[0], /^remote-control --name 폰-work dir --permission-mode default --no-create-session-in-dir$/);
  } finally { s.stop(); }
});

test('권한 모드가 다르면 따로 켬', () => {
  const s = setup(SERVER);
  try {
    s.run('~/work dir', 'default');
    s.run('~/work dir', 'bypassPermissions');
    assert.strictEqual(s.calls().length, 2);
  } finally { s.stop(); }
});

test('같은 폴더를 다른 서버가 쓰면 기다리지 않고 알림', () => {
  const s = setup('echo "Error: This folder is already served by a terminal server. Stop it first."\nsleep 30');
  try {
    const result = s.run();
    assert.strictEqual(result.status, 15, result.stderr);
    assert.match(result.stderr, /이미 다른 리모트 서버/);
  } finally { s.stop(); }
});

test('열 수 없는 폴더, 모르는 권한 모드, 바로 종료되는 서버는 실패로 알림', () => {
  const s = setup('echo "Error: not logged in"; exit 1');
  try {
    fs.writeFileSync(path.join(s.home, 'file'), '');
    assert.strictEqual(s.run('~/file').status, 10);
    assert.strictEqual(s.run('~/file/sub').status, 10);
    assert.strictEqual(s.run('~/work dir', 'x; rm -rf /').status, 14);
    const died = s.run();
    assert.strictEqual(died.status, 12);
    assert.match(died.stderr, /not logged in/);
    assert.strictEqual(died.stdout, '');
  } finally { s.stop(); }
});

const SID = 'session_01Resume';
const SESSION_URL = `https://claude.ai/code/${SID}`;
const resume = (s, sid = SID) => s.run('--resume', sid);
const record = (home, file, value) => {
  fs.mkdirSync(path.dirname(path.join(home, file)), { recursive: true });
  fs.writeFileSync(path.join(home, file), value);
};
// 재연결은 서버가 실행된 폴더도 확인해야 해서 claude 가 pwd 를 남김
const RESUMED = `pwd -P > "$HOME/cwd"\necho Connected\nwhile :; do sleep 1; done`;

test('끊긴 세션은 기록의 작업 폴더와 마지막 권한 모드로 이어서 실행하고, 켜져 있으면 다시 켜지 않음', () => {
  const s = setup(RESUMED);
  try {
    const dir = path.join(s.home, 'work dir');
    record(s.home, '.claude/sessions/1.json', JSON.stringify({ bridgeSessionId: SID, sessionId: 'local1', cwd: dir }));
    record(s.home, '.claude/projects/p/local1.jsonl', '{"permissionMode":"default"}\n{"permissionMode":"acceptEdits"}\n');
    const result = resume(s);
    assert.strictEqual(result.status, 0, result.stderr);
    assert.strictEqual(result.stdout.trim(), SESSION_URL);
    assert.strictEqual(fs.readFileSync(path.join(s.home, 'cwd'), 'utf8').trim(), fs.realpathSync(dir));
    assert.strictEqual(resume(s).stdout.trim(), SESSION_URL);
    assert.deepStrictEqual(s.calls(), [`remote-control --session-id ${SID} --permission-mode acceptEdits`]);
  } finally { s.stop(); }
});

test('세션 목록 파일이 지워져도 대화 기록에서 작업 폴더를 찾음', () => {
  const s = setup(RESUMED);
  try {
    record(s.home, '.claude/projects/p/local2.jsonl',
      `{"type":"bridge-session","bridgeSessionId":"cse_01Resume"}\n{"cwd":${JSON.stringify(path.join(s.home, 'work dir'))},"permissionMode":"strange"}\n`);
    const result = resume(s);
    assert.strictEqual(result.status, 0, result.stderr);
    assert.match(s.calls()[0], /--permission-mode default$/);
  } finally { s.stop(); }
});

test('기록이 없는 세션, 잘못된 ID, 지워진 작업 폴더는 서버를 켜지 않고 알림', () => {
  const s = setup(RESUMED);
  try {
    assert.strictEqual(resume(s).status, 18);
    assert.strictEqual(resume(s, 'x; rm -rf /').status, 18);
    record(s.home, '.claude/projects/p/bridge-pointer.json', JSON.stringify({ sessionId: SID, dir: path.join(s.home, 'gone') }));
    assert.strictEqual(resume(s).status, 10);
    assert.strictEqual(fs.existsSync(path.join(s.home, 'gone')), false);
    assert.strictEqual(fs.existsSync(path.join(s.home, 'calls')), false);
  } finally { s.stop(); }
});

// 터미널 대화: 실제 claude 처럼 실행 목록을 남기고, 화면 제어 문자가 섞인 '리모트가 켜졌다' 줄을 찍음
const CHAT = `pwd -P > "$HOME/cwd"
printf '{"bridgeSessionId":"${SID}"}' > "$HOME/.claude/sessions/$$.json"
printf '/remote-control\\033[1Cis\\033[1Cactive ${SESSION_URL}\\n'
while :; do sleep 1; done`;
const chatRecord = (s) => record(s.home, '.claude/projects/p/0a1b-2c3d.jsonl',
  `{"type":"bridge-session","bridgeSessionId":"cse_01Resume"}\n{"entrypoint":"cli","cwd":${JSON.stringify(path.join(s.home, 'work dir'))},"permissionMode":"bypassPermissions"}\n`);

test('터미널에서 켠 세션은 가상 터미널에서 그 대화를 --resume 으로 열고, 켜져 있으면 다시 켜지 않음', () => {
  const s = setup(CHAT);
  try {
    fs.mkdirSync(path.join(s.home, '.claude/sessions'), { recursive: true });
    chatRecord(s);
    const result = resume(s);
    assert.strictEqual(result.status, 0, result.stderr);
    assert.strictEqual(result.stdout.trim(), SESSION_URL);
    assert.strictEqual(resume(s).stdout.trim(), SESSION_URL);
    assert.deepStrictEqual(s.calls(), ['--resume 0a1b-2c3d --remote-control --permission-mode bypassPermissions']);
  } finally { s.stop(); }
});

test('다른 터미널에서 실행 중인 대화는 하나 더 열지 않음', () => {
  const s = setup(CHAT);
  const other = spawn(BASH, ['-c', 'while :; do sleep 1; done', 'claude'], { stdio: 'ignore' });
  try {
    chatRecord(s);
    record(s.home, `.claude/sessions/${other.pid}.json`, JSON.stringify({ bridgeSessionId: SID }));
    const result = resume(s);
    assert.strictEqual(result.status, 19, result.stderr);
    assert.strictEqual(fs.existsSync(path.join(s.home, 'calls')), false);
  } finally { other.kill('SIGKILL'); s.stop(); }
});

const config = (home) => JSON.parse(fs.readFileSync(path.join(home, '.claude.json'), 'utf8'));

test('없는 폴더는 만들고 그 폴더만 신뢰로 기록하며 다른 설정은 유지', () => {
  const s = setup(SERVER);
  try {
    fs.writeFileSync(path.join(s.home, '.claude.json'), JSON.stringify({ theme: 'dark', projects: { '/other': { hasTrustDialogAccepted: false } } }), { mode: 0o600 });
    const result = s.run('~/new/inner dir');
    assert.strictEqual(result.status, 0, result.stderr);
    const made = fs.realpathSync(path.join(s.home, 'new/inner dir'));
    assert.deepStrictEqual(config(s.home), {
      theme: 'dark',
      projects: { '/other': { hasTrustDialogAccepted: false }, [made]: { hasTrustDialogAccepted: true } },
    });
    assert.strictEqual(fs.statSync(path.join(s.home, '.claude.json')).mode & 0o777, 0o600);
  } finally { s.stop(); }
});

test('원래 있던 폴더는 신뢰 설정을 바꾸지 않고, 신뢰 전이면 안내', () => {
  const s = setup('echo "Error: Workspace not trusted. Please run claude first."\nsleep 30');
  try {
    const result = s.run('~/work dir');
    assert.strictEqual(result.status, 17, result.stderr);
    assert.match(result.stderr, /신뢰를 승인/);
    assert.strictEqual(fs.existsSync(path.join(s.home, '.claude.json')), false);
  } finally { s.stop(); }
});

test('설정 파일이 깨져 있으면 덮어쓰지 않고, 만든 폴더를 지움', () => {
  const s = setup(SERVER);
  try {
    fs.writeFileSync(path.join(s.home, '.claude.json'), '{broken');
    assert.strictEqual(s.run('~/fresh').status, 16);
    assert.strictEqual(fs.readFileSync(path.join(s.home, '.claude.json'), 'utf8'), '{broken');
    assert.strictEqual(fs.existsSync(path.join(s.home, 'fresh')), false);
  } finally { s.stop(); }
});

test('앱이 복사해 주는 설정 명령은 여러 번 실행해도 설정 줄이 하나', () => {
  const source = fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app/util/TermuxRemote.kt'), 'utf8');
  const command = source.match(/const val SETUP_COMMAND = """(.*)"""/)[1];
  const home = fs.mkdtempSync(path.join(os.tmpdir(), 'mbta-setup-'));
  try {
    fs.mkdirSync(path.join(home, '.termux'));
    const file = path.join(home, '.termux/termux.properties');
    fs.writeFileSync(file, '# allow-external-apps = true');
    for (let i = 0; i < 2; i++) {
      const result = spawnSync(BASH, ['-c', `termux-reload-settings() { :; }\n${command}`], { env: { ...process.env, HOME: home }, encoding: 'utf8' });
      assert.strictEqual(result.status, 0, result.stderr);
      assert.match(result.stdout, /MbtA 설정 완료/);
    }
    assert.strictEqual(fs.readFileSync(file, 'utf8'), '# allow-external-apps = true\nallow-external-apps = true\n');
  } finally { fs.rmSync(home, { recursive: true, force: true }); }
});
