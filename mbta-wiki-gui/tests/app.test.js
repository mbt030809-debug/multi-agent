// app.js 화면 흐름 시험. 실행: node --test mbta-wiki-gui/tests/app.test.js
// 브라우저 없이 필요한 DOM 만 흉내 냄.
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const SOURCE = fs.readFileSync(path.join(__dirname, "../ui/app.js"), "utf8");

class FakeElement {
  constructor() {
    this.children = [];
    this.listeners = {};
    this.dataset = {};
    this.style = {};
    this.attrs = {};
    this.value = "";
    this.textContent = "";
    this.checked = false;
    this.html = "";
    const names = new Set();
    this.classList = {
      add: (n) => names.add(n),
      remove: (n) => names.delete(n),
      contains: (n) => names.has(n),
      toggle: (n, on) => (on ? names.add(n) : names.delete(n)),
    };
  }
  set innerHTML(v) {
    this.html = v;
    this.children = [];
  }
  get innerHTML() {
    return this.html;
  }
  addEventListener(type, fn) {
    (this.listeners[type] ||= []).push(fn);
  }
  emit(type, ev = {}) {
    for (const fn of this.listeners[type] || []) fn(ev);
  }
  appendChild(el) {
    this.children.push(el);
  }
  setAttribute(k, v) {
    this.attrs[k] = v;
  }
  querySelectorAll() {
    return [];
  }
  querySelector() {
    return new FakeElement();
  }
  setPointerCapture() {}
  getBoundingClientRect() {
    return { left: 0, top: 0, width: 920, height: 540 };
  }
}

const settle = async () => {
  for (let i = 0; i < 30; i++) await new Promise((r) => setImmediate(r));
};

async function startApp({ usedClaude = true, commitResult = {} } = {}) {
  const els = new Map();
  const el = (id) => {
    if (!els.has(id)) els.set(id, new FakeElement());
    return els.get(id);
  };
  const commits = [];
  let drop;
  const handlers = {
    get_config: () => ({ wiki_dir: "w", raw_dir: "r", db_path: "d", claude_model: "" }),
    check_claude_cli: () => ({ available: true, version: "1" }),
    get_mcp_status: () => ({}),
    parse_document: ({ path: p }) => ({
      title: p.replace(/\.md$/, ""),
      format: "md",
      source_path: p,
      markdown: "본문",
      units: 1,
      char_count: 2,
      warnings: [],
    }),
    extract_document_with_claude: ({ doc }) => ({
      document: doc,
      summary: "",
      suggested_page: "concepts/x",
      facts: [],
      used_claude: usedClaude,
      warning: null,
    }),
    commit_ingest_preview: ({ req }) => {
      commits.push(req);
      return { recorded_ids: ["x"], errors: [], warnings: [], duplicate_count: 0, ...commitResult };
    },
    wiki_graph: () => ({
      nodes: [
        { id: "projects/A", class: "Project", active_facts: 1 },
        { id: "concepts/B", class: "Rule", active_facts: 1 },
      ],
      edges: [],
    }),
    wiki_page: ({ name }) => ({ name, class: "Project", facts: [], backlinks: [] }),
  };
  const window = {
    __TAURI__: {
      core: { invoke: async (cmd, args) => handlers[cmd](args) },
      webview: {
        getCurrentWebview: () => ({
          onDragDropEvent: async (fn) => {
            drop = (paths) => fn({ payload: { type: "drop", paths } });
          },
        }),
      },
    },
  };
  const document = {
    getElementById: el,
    querySelectorAll: () => [],
    createElement: () => new FakeElement(),
    createElementNS: () => new FakeElement(),
  };
  vm.runInNewContext(SOURCE, { window, document, console, setTimeout, navigator: { userAgent: "" } });
  await settle();
  return {
    el,
    commits,
    drop: async (paths, autoSave) => {
      el("ingest-auto-save").checked = autoSave;
      drop(paths);
      await settle();
    },
  };
}

test("자동 저장 뒤에도 반영하지 않은 미리보기가 남는다", async () => {
  const app = await startApp();
  await app.drop(["p1.md", "p2.md"], false);
  assert.equal(app.el("doc-title").textContent, "p1");
  assert.equal(app.commits.length, 0);

  await app.drop(["new.md"], true);
  assert.deepEqual(app.commits.map((r) => r.document.title), ["new"]);
  assert.equal(app.el("doc-title").textContent, "p1");
  assert.match(app.el("btn-next-preview").textContent, /1개 남음/);

  app.el("btn-next-preview").emit("click");
  assert.equal(app.el("doc-title").textContent, "p2");
});

test("미리보기가 없으면 자동 저장한 마지막 문서를 보여 준다", async () => {
  // 이미 넣은 문서도 저장이 끝난 것이므로 다음 묶음으로 넘기지 않음
  const app = await startApp({ commitResult: { already_imported: true, recorded_ids: [] } });
  await app.drop(["a.md", "b.md"], true);
  assert.equal(app.el("doc-title").textContent, "b");
  await app.drop(["c.md"], true);
  assert.equal(app.el("doc-title").textContent, "c");
});

test("로컬 초안인지를 저장 요청에 적는다", async () => {
  for (const usedClaude of [true, false]) {
    const app = await startApp({ usedClaude });
    await app.drop(["a.md"], true);
    assert.equal(app.commits[0].used_claude, usedClaude);
    app.el("btn-commit-ingest").emit("click");
    await settle();
    assert.equal(app.commits[1].used_claude, usedClaude);
  }
});

test("관계도 노드를 계속 끌 수 있고, 움직이지 않은 클릭은 노드를 고른다", async () => {
  const app = await startApp();
  app.el("graph-show-wikilinks").checked = true;
  app.el("btn-refresh-graph").emit("click");
  await settle();
  const svg = app.el("graph-svg");
  // 첫 자식은 defs, 그다음이 노드 묶음
  const circle = (i) => svg.children[1 + i].children[0].attrs;

  svg.children[1].emit("pointerdown", { pointerId: 1 });
  svg.emit("pointermove", { clientX: 200, clientY: 100 });
  svg.emit("pointermove", { clientX: 300, clientY: 150 });
  assert.deepEqual([circle(0).cx, circle(0).cy], [300, 150]);
  svg.emit("pointerup");
  svg.emit("pointermove", { clientX: 400, clientY: 200 });
  assert.equal(circle(0).cx, 300, "놓은 뒤에는 움직이지 않음");
  assert.equal(circle(0).stroke, "#0f172a", "끌기는 고르기가 아님");

  svg.children[2].emit("pointerdown", { pointerId: 1 });
  svg.emit("pointerup");
  await settle();
  assert.equal(circle(1).stroke, "#ffffff");
  assert.match(app.el("graph-node-detail").innerHTML, /concepts\/B/);
});
