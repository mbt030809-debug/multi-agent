// wiki-connect 그래프 뷰(ui/WikiGraphView.kt 안의 웹 페이지)를 가짜 force-graph 에서 실행해 선택·열기·강조·크기 대응을 확인.
// 그리기·힘 배치·확대·끌기는 force-graph 라이브러리(assets/force-graph.min.js)가 하므로 여기서는 우리 글만 시험한다.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const ROOT = path.join(__dirname, '../..');
const SRC = fs.readFileSync(path.join(ROOT, 'app/src/main/java/com/mbta/app/ui/WikiGraphView.kt'), 'utf8');
const SCRIPT = SRC.slice(SRC.lastIndexOf('<script>') + 8, SRC.lastIndexOf('</script>'));

function load(data, size) {
  const opened = [];
  const cfg = {};
  const calls = [];
  const builder = new Proxy({}, {
    get: (t, k) => (...a) => {
      if (k === 'd3Force') return { distance() {}, strength() {} };
      cfg[k] = a.length === 1 ? a[0] : a;
      calls.push([k, a]);
      return builder;
    },
  });
  const factory = () => (el) => builder;
  const winHandlers = {};
  const elHandlers = {};
  const buttons = {};
  const tip = { textContent: '', addEventListener() {} };
  const el = { clientWidth: 0, clientHeight: 0, addEventListener: (n, f) => { elHandlers[n] = f; } };
  const win = { innerWidth: size === 0 ? 0 : 300, innerHeight: size === 0 ? 0 : 300, addEventListener: (n, f) => { winHandlers[n] = f; }, Android: { open: (id) => opened.push(id) } };
  const sandbox = {
    window: win, Android: win.Android, Math, Object, Array, JSON,
    ForceGraph: factory,
    document: { getElementById: (id) => (id === 'g' ? el : (id === 't' ? tip : { addEventListener(n, f) { buttons[id] = f; } })) },
  };
  vm.createContext(sandbox);
  vm.runInContext(SCRIPT.replace('__DATA__', JSON.stringify(data)), sandbox);
  return { cfg, calls, tip, opened, buttons, win, winHandlers, elHandlers, nodes: cfg.graphData.nodes, links: cfg.graphData.links };
}

const data = {
  nodes: [
    { id: 'a', title: '배터리 절전', project: 'MbtA', degree: 2, center: true },
    { id: 'b', title: '화면 회전', project: 'MbtA', degree: 1 },
    { id: 'c', title: '무관한 노트', project: 'comic', degree: 0 },
  ],
  links: [
    { source: 'a', target: 'b', score: 5, rel: 'link' },
    { source: 'a', target: 'zzz', score: 1, rel: 'link' },
  ],
};

function fakeCtx() {
  const log = [];
  return new Proxy({ log }, {
    get: (t, k) => (k in t ? t[k] : (...a) => { log.push([k, a]); }),
    set: (t, k, v) => { t[k] = v; return true; },
  });
}

test('없는 노드를 가리키는 링크는 걸러낸다 (force-graph 가 던지지 않게)', () => {
  const g = load(data, 300);
  assert.strictEqual(g.links.length, 1);
  assert.strictEqual(g.nodes.length, 3);
});

test('노드를 한 번 누르면 선택, 같은 노드를 다시 누르면 노트 열기', () => {
  const g = load(data, 300);
  g.cfg.onNodeClick(g.nodes[0]);
  assert.deepStrictEqual(g.opened, []);
  assert.match(g.tip.textContent, /배터리 절전/);
  g.cfg.onNodeClick(g.nodes[1]);   // 다른 노드: 선택만 바뀜
  assert.deepStrictEqual(g.opened, []);
  g.cfg.onNodeClick(g.nodes[1]);
  assert.deepStrictEqual(g.opened, ['b']);
});

test('빈 곳을 누르면 선택이 풀린다', () => {
  const g = load(data, 300);
  g.cfg.onNodeClick(g.nodes[0]);
  g.cfg.onBackgroundClick();
  assert.strictEqual(g.tip.textContent, '');
  g.cfg.onNodeClick(g.nodes[0]);   // 풀린 뒤 다시 누르면 열지 않고 선택
  assert.deepStrictEqual(g.opened, []);
});

test('선택하면 이웃만 밝고 나머지는 흐리다, 이웃 링크만 강조', () => {
  const g = load(data, 300);
  g.cfg.onNodeClick(g.nodes[0]);
  const a = g.nodes[0], b = g.nodes[1], c = g.nodes[2];
  const draw = (n) => { const ctx = fakeCtx(); let alpha; Object.defineProperty(ctx, 'globalAlpha', { set: (v) => { alpha = alpha === undefined ? v : alpha; }, get: () => 1 }); g.cfg.nodeCanvasObject(Object.assign(n, { x: 0, y: 0 }), ctx, 1); return alpha; };
  assert.strictEqual(draw(a), 1);
  assert.strictEqual(draw(b), 1);
  assert.ok(draw(c) < 0.5);
  assert.match(g.cfg.linkColor({ source: 'a', target: 'b' }), /255,213,74/);
  assert.match(g.cfg.linkColor({ source: 'b', target: 'c' }), /0\.06/);
});

test('노드·링크 그리기와 눌림 영역이 예외 없이 동작한다', () => {
  const g = load(data, 300);
  for (const n of g.nodes) {
    Object.assign(n, { x: 10, y: 20 });
    g.cfg.nodeCanvasObject(n, fakeCtx(), 2.5);
    g.cfg.nodePointerAreaPaint(n, '#123456', fakeCtx());
  }
  assert.ok(g.cfg.linkWidth({ score: 99 }) <= 2.6);
});

test('점 이름은 확대 정도와 선택 여부에 상관없이 항상 그린다', () => {
  const g = load(data, 300);
  const n = g.nodes[0]; Object.assign(n, { x: 10, y: 20 });
  for (const k of [0.3, 1, 4]) {
    const ctx = fakeCtx(); g.cfg.nodeCanvasObject(n, ctx, k);
    assert.ok(ctx.log.some(([name, a]) => name === 'fillText' && a[0].startsWith(n.title.slice(0, 5))), `k=${k}`);
  }
});

test('창 크기가 0 으로 시작해도 크기 1 이상으로 만들고, 정해지면 다시 맞춘다', () => {
  const g = load(data, 0);
  assert.ok(g.cfg.width >= 1 && g.cfg.height >= 1);
  g.win.innerWidth = 320; g.win.innerHeight = 280;
  g.calls.length = 0;
  g.winHandlers.resize();
  assert.ok(g.calls.some(([k, a]) => k === 'width' && a[0] === 320));
  assert.ok(g.calls.some(([k]) => k === 'zoomToFit'));
});

test('손으로 만진 뒤에는 자동 맞춤이 화면을 되돌리지 않는다', () => {
  const g = load(data, 300);
  g.calls.length = 0;
  g.cfg.onEngineStop();
  assert.ok(g.calls.some(([k]) => k === 'zoomToFit'));
  g.elHandlers.pointerdown({ clientX: 10, clientY: 10 });
  g.elHandlers.pointerup();
  g.calls.length = 0;
  g.cfg.onEngineStop();
  assert.ok(g.calls.some(([k]) => k === 'zoomToFit'), '눌렀다 뗀 것만으로는 맞춤을 막지 않음');
  g.elHandlers.pointerdown({ clientX: 10, clientY: 10 });
  g.elHandlers.pointermove({ clientX: 60, clientY: 10 });
  g.calls.length = 0;
  g.cfg.onEngineStop();
  g.winHandlers.resize();
  assert.ok(!g.calls.some(([k]) => k === 'zoomToFit'));
});

test('노드가 없어도 예외 없이 뜬다', () => {
  const g = load({ nodes: [], links: [] }, 300);
  assert.strictEqual(g.nodes.length, 0);
});
