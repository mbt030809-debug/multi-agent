// wiki-connect 그래프 뷰(ui/WikiGraphView.kt 안의 웹 페이지)를 가짜 캔버스에서 실행해 누르기·끌기·확대를 확인
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const SRC = fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app/ui/WikiGraphView.kt'), 'utf8');
const SCRIPT = SRC.slice(SRC.indexOf('<script>') + 8, SRC.indexOf('</script>'));

function load(data, size) {
  const handlers = {};
  const opened = [];
  const rafs = [];
  const drawn = [];
  const ctx = new Proxy({}, {
    get: (t, k) => (k in t ? t[k] : (...a) => { if (k === 'fillText') drawn.push(a[0]); }),
    set: (t, k, v) => { t[k] = v; return true; },
  });
  const canvas = { getContext: () => ctx, style: {}, addEventListener: (n, f) => { handlers[n] = f; }, setPointerCapture() {} };
  const tip = { textContent: '' };
  const winHandlers = {};
  const win = { innerWidth: size === 0 ? 0 : 300, innerHeight: size === 0 ? 0 : 300, devicePixelRatio: 1, addEventListener: (n, f) => { winHandlers[n] = f; }, Android: { open: (id) => opened.push(id) } };
  const sandbox = {
    window: win, Android: win.Android, Math, Object, Array, JSON,
    document: { getElementById: (id) => (id === 'c' ? canvas : tip) },
    requestAnimationFrame: (f) => rafs.push(f),
  };
  vm.createContext(sandbox);
  vm.runInContext(SCRIPT.replace('__DATA__', JSON.stringify(data)), sandbox);
  const frames = () => { for (let i = 0; i < 400 && rafs.length; i++) rafs.shift()(); };
  const pos = (id) => { const n = sandbox.nodes.find((x) => x.id === id); return { x: n.x * sandbox.view.k + sandbox.view.x, y: n.y * sandbox.view.k + sandbox.view.y }; };
  const ev = (type, id, x, y) => handlers[type]({ pointerId: id, clientX: x, clientY: y });
  return { win, winHandlers, sandbox, handlers, opened, tip, drawn, frames, pos, ev };
}

const DATA = {
  nodes: [
    { id: 'a', title: '배터리 절전', project: 'MbtA', degree: 2, center: true },
    { id: 'b', title: '화면 회전', project: 'MbtA', degree: 1, center: false },
    { id: 'c', title: '웹 자동화', project: 'other', degree: 1, center: false },
  ],
  links: [{ source: 'a', target: 'b', score: 6, rel: '관련 6' }, { source: 'a', target: 'c', score: 3, rel: '관련 3' }],
};

test('노드를 한 번 누르면 이웃이 강조되고 제목이 보이며, 한 번 더 누르면 노트가 열린다', () => {
  const g = load(DATA);
  g.frames();
  let p = g.pos('b');
  g.ev('pointerdown', 1, p.x, p.y); g.ev('pointerup', 1, p.x, p.y);
  assert.equal(g.sandbox.selected.id, 'b');
  assert.match(g.tip.textContent, /화면 회전.*한 번 더 누르면 열기/);
  assert.deepEqual(g.opened, []);
  p = g.pos('b');
  g.ev('pointerdown', 1, p.x, p.y); g.ev('pointerup', 1, p.x, p.y);
  assert.deepEqual(g.opened, ['b']);
});

test('빈 곳을 누르면 선택이 풀린다', () => {
  const g = load(DATA);
  g.frames();
  const p = g.pos('a');
  g.ev('pointerdown', 1, p.x, p.y); g.ev('pointerup', 1, p.x, p.y);
  assert.equal(g.sandbox.selected.id, 'a');
  g.ev('pointerdown', 1, 2, 2); g.ev('pointerup', 1, 2, 2);
  assert.equal(g.sandbox.selected, null);
  assert.equal(g.tip.textContent, '');
});

test('노드를 끌면 노드가 움직이고 노트는 열리지 않는다', () => {
  const g = load(DATA);
  g.frames();
  const before = g.pos('c');
  g.ev('pointerdown', 1, before.x, before.y);
  g.ev('pointermove', 1, before.x + 60, before.y + 40);
  g.ev('pointerup', 1, before.x + 60, before.y + 40);
  const node = g.sandbox.nodes.find((n) => n.id === 'c');
  assert.ok(node.x > (before.x - g.sandbox.view.x) / g.sandbox.view.k + 30);
  assert.deepEqual(g.opened, []);
});

test('빈 곳을 끌면 화면이 이동하고, 두 손가락으로 벌리면 확대된다', () => {
  const g = load(DATA);
  g.frames();
  const x0 = g.sandbox.view.x;
  g.ev('pointerdown', 1, 5, 5); g.ev('pointermove', 1, 45, 25); g.ev('pointerup', 1, 45, 25);
  assert.equal(g.sandbox.view.x, x0 + 40);
  const k0 = g.sandbox.view.k;
  g.ev('pointerdown', 1, 100, 150); g.ev('pointerdown', 2, 200, 150);
  g.ev('pointermove', 2, 300, 150);
  assert.ok(g.sandbox.view.k > k0 * 1.5);
  g.ev('pointerup', 2, 300, 150); g.ev('pointerup', 1, 100, 150);
});

test('연결이 많은 노드가 더 크고, 프로젝트마다 다른 색을 쓴다', () => {
  const g = load(DATA);
  const [a, b, c] = ['a', 'b', 'c'].map((id) => g.sandbox.nodes.find((n) => n.id === id));
  assert.ok(a.r > b.r);
  assert.equal(b.r, c.r);
  assert.notEqual(g.sandbox.color(b), g.sandbox.color(c));
  assert.equal(g.sandbox.color(a), '#ffffff'); // 중심 노트
});

test('노드가 없으면 안내 글을 그린다', () => {
  const g = load({ nodes: [], links: [] });
  assert.ok(g.drawn.some((t) => t.includes('연결이 없습니다')));
});

test('힘 배치가 끝나면 노드가 겹치지 않고 화면 안에 모인다', () => {
  const many = { nodes: [], links: [] };
  for (let i = 0; i < 30; i++) many.nodes.push({ id: 'n' + i, title: 't' + i, project: 'p' + (i % 3), degree: 1, center: false });
  for (let i = 1; i < 30; i++) many.links.push({ source: 'n' + (i % 6), target: 'n' + i, score: 3, rel: '관련 3' });
  many.nodes.forEach((n) => { n.degree = many.links.filter((l) => l.source === n.id || l.target === n.id).length; });
  const g = load(many);
  g.frames();
  const ns = g.sandbox.nodes;
  assert.ok(ns.every((n) => Number.isFinite(n.x) && Number.isFinite(n.y)));
  assert.ok(ns.every((n) => { const p = g.pos(n.id); return p.x > 0 && p.x < 300 && p.y > 0 && p.y < 300; }), '모든 노드가 화면 안에 보임');
  let minD = 1e9;
  for (let i = 0; i < ns.length; i++) for (let j = i + 1; j < ns.length; j++) minD = Math.min(minD, Math.hypot(ns[i].x - ns[j].x, ns[i].y - ns[j].y));
  assert.ok(minD > 3, 'min distance ' + minD);
});

test('웹 창 크기가 0 일 때 시작해도 크기가 정해지면 노드가 화면 안에 보인다', () => {
  const g = load(DATA, 0);
  g.frames();
  g.win.innerWidth = 300; g.win.innerHeight = 300;
  g.winHandlers.resize();
  g.frames();
  for (const n of g.sandbox.nodes) {
    const p = g.pos(n.id);
    assert.ok(p.x > 0 && p.x < 300 && p.y > 0 && p.y < 300, n.id + ' 가 화면 밖: ' + JSON.stringify(p));
  }
});

test('손으로 움직인 뒤에는 자동 맞춤이 화면을 되돌리지 않는다', () => {
  const g = load(DATA);
  g.frames();
  g.ev('pointerdown', 1, 5, 5); g.ev('pointermove', 1, 55, 5); g.ev('pointerup', 1, 55, 5);
  const x = g.sandbox.view.x;
  g.frames();
  assert.equal(g.sandbox.view.x, x);
});
