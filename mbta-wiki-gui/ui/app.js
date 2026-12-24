(() => {
  const tauriInvoke = window.__TAURI__?.core?.invoke;
  const dialogOpen = window.__TAURI__?.dialog?.open;
  const getCurrentWebview = window.__TAURI__?.webview?.getCurrentWebview;
  const isTauri = Boolean(tauriInvoke);

  // Tauri 환경에서는 IPC invoke, `mbta-wiki serve` 브라우저 환경에서는 HTTP POST /api/<cmd> 사용
  async function invoke(cmd, args = {}) {
    if (tauriInvoke) {
      return tauriInvoke(cmd, args);
    }
    const resp = await fetch(`/api/${encodeURIComponent(cmd)}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(args ?? {}),
    });
    const data = await resp.json().catch(() => ({}));
    if (!resp.ok) {
      throw new Error(data.error || `HTTP ${resp.status}`);
    }
    return data;
  }

  function fileToBase64(file) {
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => {
        const res = String(reader.result || "");
        const idx = res.indexOf(",");
        resolve(idx >= 0 ? res.slice(idx + 1) : res);
      };
      reader.onerror = () => reject(reader.error || new Error("파일 읽기 실패"));
      reader.readAsDataURL(file);
    });
  }

  let currentPreview = null;
  let currentConfig = null;

  const $ = (id) => document.getElementById(id);

  function showStatus(msg, kind = "") {
    const el = $("ingest-status");
    el.textContent = msg;
    el.className = "status-banner " + kind;
    el.classList.remove("hidden");
  }

  function escapeHtml(s) {
    return String(s ?? "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  // Tab navigation
  document.querySelectorAll(".nav-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      document.querySelectorAll(".nav-btn").forEach((b) => b.classList.remove("active"));
      document.querySelectorAll(".tab").forEach((t) => t.classList.remove("active"));
      btn.classList.add("active");
      const tab = btn.dataset.tab;
      $("tab-" + tab).classList.add("active");
      if (tab === "wiki") loadWikiList();
      if (tab === "graph") loadGraph();
      if (tab === "settings") refreshMcpSnippet();
    });
  });

  async function init() {
    currentConfig = await invoke("get_config");
    $("cfg-wiki-dir").value = currentConfig.wiki_dir;
    $("cfg-raw-dir").value = currentConfig.raw_dir;
    $("cfg-db-path").value = currentConfig.db_path;
    $("cfg-claude-model").value = currentConfig.claude_model || "";
    refreshMcpSnippet();

    try {
      const status = await invoke("check_claude_cli");
      const pill = $("claude-pill");
      if (status.available) {
        pill.textContent = `Claude CLI 연결됨 (${status.version || status.binary})`;
        pill.className = "pill pill-ok";
      } else {
        pill.textContent = "Claude CLI 미설치 (로컬 초안 가능)";
        pill.className = "pill pill-warn";
      }
    } catch {
      $("claude-pill").textContent = "Claude CLI 확인 실패";
    }

    // Native Tauri v2 file drag & drop OR browser HTML5 drag & drop
    const dropzone = $("dropzone");
    if (isTauri && getCurrentWebview) {
      try {
        await getCurrentWebview().onDragDropEvent((event) => {
          const payload = event.payload;
          if (payload.type === "over" || payload.type === "enter") {
            dropzone.classList.add("dragover");
          } else if (payload.type === "leave") {
            dropzone.classList.remove("dragover");
          } else if (payload.type === "drop") {
            dropzone.classList.remove("dragover");
            enqueueDocuments(payload.paths || []);
          }
        });
      } catch (e) {
        console.warn("dragDrop listener error:", e);
      }
    } else if (dropzone) {
      dropzone.addEventListener("dragover", (e) => {
        e.preventDefault();
        dropzone.classList.add("dragover");
      });
      dropzone.addEventListener("dragleave", () => {
        dropzone.classList.remove("dragover");
      });
      dropzone.addEventListener("drop", (e) => {
        e.preventDefault();
        dropzone.classList.remove("dragover");
        enqueueDocuments(Array.from(e.dataTransfer?.files || []));
      });
    }
  }

  // 자동 저장을 끈 채 여러 파일을 넣으면 미리보기를 차례로 보여 줌
  let pendingPreviews = [];
  let ingestQueue = Promise.resolve();

  const fileName = (item) =>
    typeof item === "string" ? item.split(/[\\/]/).pop() : item.name;

  function addResult(name, message, kind) {
    const li = document.createElement("li");
    li.className = "status-banner " + kind;
    li.textContent = `${name}: ${message}`;
    $("ingest-results").appendChild(li);
  }

  function describeCommit(res, preview) {
    const parts = [];
    if (res.already_imported) {
      parts.push("이미 넣은 문서라 사실을 다시 쓰지 않음");
    } else {
      parts.push(`위키 ${res.recorded_ids.length}건 기록`);
      if (res.duplicate_count) parts.push(`같은 사실 ${res.duplicate_count}건 건너뜀`);
    }
    if (res.errors.length) parts.push(`오류 ${res.errors.length}건: ${res.errors[0]}`);
    const notes = [
      ...(res.warnings || []),
      ...(preview.document.warnings || []),
      ...(preview.warning ? [preview.warning] : []),
    ];
    const kind = res.errors.length ? "err" : notes.length ? "warn" : "ok";
    return { message: [...parts, ...notes].join(" · "), kind };
  }

  async function commitPreview(preview, allowReimport) {
    try {
      const res = await invoke("commit_ingest_preview", {
        req: {
          document: preview.document,
          facts: preview.facts,
          save_raw: $("opt-save-raw") ? $("opt-save-raw").checked : true,
          rebuild_index: $("opt-rebuild") ? $("opt-rebuild").checked : true,
          allow_reimport: allowReimport,
          used_claude: preview.used_claude,
        },
      });
      // 반영한 미리보기를 고쳐 다시 누르면 새 사실을 더할 수 있음
      if (!res.already_imported) preview.committed = true;
      if (graphData) loadGraph();
      return describeCommit(res, preview);
    } catch (e) {
      return { message: `반영 실패: ${e}`, kind: "err" };
    }
  }

  async function commitCurrentPreview() {
    if (!currentPreview) return;
    const preview = currentPreview;
    const btn = $("btn-commit-ingest");
    if (btn) btn.disabled = true;
    showStatus("위키 기록 · raw/ 저장 · SQLite FTS5 인덱스 재색인 중...", "");
    const out = await commitPreview(preview, Boolean(preview.committed));
    showStatus(out.message, out.kind);
    addResult(`${preview.document.title}.${preview.document.format}`, out.message, out.kind);
    if (btn) btn.disabled = false;
    if (out.kind !== "err" && pendingPreviews.length) showNextPreview();
  }

  function showNextPreview() {
    currentPreview = pendingPreviews.shift() || null;
    $("btn-next-preview").classList.toggle("hidden", pendingPreviews.length === 0);
    $("btn-next-preview").textContent = `다음 파일 (${pendingPreviews.length}개 남음)`;
    if (currentPreview) renderPreview(currentPreview);
  }

  async function parseAndExtract(item) {
    let path = item;
    if (typeof item !== "string") {
      const up = await invoke("upload_document", {
        filename: item.name,
        data_base64: await fileToBase64(item),
      });
      path = up.path;
    }
    const doc = await invoke("parse_document", { path });
    return invoke("extract_document_with_claude", {
      doc,
      model: $("ingest-model").value || null,
      useClaude: $("ingest-use-claude").checked,
    });
  }

  let queuedBatches = 0;

  async function processDocuments(items, autoSave) {
    // 아직 반영하지 않은 미리보기는 버리지 않음
    const carried = [currentPreview, ...pendingPreviews].filter(
      (p) => p && !p.committed && !p.autoSaved
    );
    $("preview-panel").classList.add("hidden");
    currentPreview = null;
    pendingPreviews = [];
    $("btn-next-preview").classList.add("hidden");

    const previews = [];
    let failed = 0;
    for (const [i, item] of items.entries()) {
      const name = fileName(item);
      showStatus(`(${i + 1}/${items.length}) 처리 중: ${name}`, "");
      try {
        const preview = await parseAndExtract(item);
        if (autoSave) {
          const out = await commitPreview(preview, false);
          addResult(name, out.message, out.kind);
          if (out.kind === "err") failed += 1;
          else preview.autoSaved = true;
          previews.push(preview);
        } else {
          const notes = [...(preview.document.warnings || []), ...(preview.warning ? [preview.warning] : [])];
          addResult(name, ["추출 완료(아직 저장 안 함)", ...notes].join(" · "), notes.length ? "warn" : "ok");
          previews.push(preview);
        }
      } catch (e) {
        failed += 1;
        addResult(name, `실패: ${e}`, "err");
      }
    }

    if (autoSave && !carried.length) {
      // 마지막 문서를 미리보기로 남겨 사실을 고쳐 다시 반영할 수 있게 함
      currentPreview = previews.pop() || null;
      if (currentPreview) renderPreview(currentPreview);
    } else {
      // 자동 저장한 문서는 이미 반영했으므로 앞서 보던 미리보기로 돌아감
      pendingPreviews = autoSave ? carried : [...carried, ...previews];
      showNextPreview();
    }
    const summary = `파일 ${items.length}개 중 성공 ${items.length - failed}개 · 실패 ${failed}개`;
    showStatus(
      autoSave ? summary : `${summary}. 미리보기를 확인한 뒤 반영 버튼을 눌러주세요.`,
      failed === items.length ? "err" : failed ? "warn" : "ok"
    );
  }

  // 처리 중에 더 놓은 파일도 순서대로 처리함
  function enqueueDocuments(items, autoSaveOverride = null) {
    if (!items.length) return;
    const autoSave =
      autoSaveOverride !== null ? autoSaveOverride : Boolean($("ingest-auto-save")?.checked);
    if (queuedBatches === 0) $("ingest-results").innerHTML = "";
    queuedBatches += 1;
    ingestQueue = ingestQueue
      .then(() => processDocuments(items, autoSave))
      .catch((e) => showStatus(`문서 처리 오류: ${e}`, "err"))
      .finally(() => {
        queuedBatches -= 1;
      });
  }

  function renderPreview(preview) {
    const doc = preview.document;
    $("doc-title").textContent = doc.title;
    $("doc-meta").textContent = `${doc.source_path} · ${doc.units} 단위 · ${doc.char_count.toLocaleString()}자`;
    $("doc-format-badge").textContent = doc.format.toUpperCase();
    $("claude-used-badge").textContent = preview.used_claude ? "Claude 추출" : "로컬 초안";
    $("doc-summary").textContent = preview.summary || "(요약 없음)";
    $("doc-raw-preview").textContent = doc.markdown.slice(0, 12000);

    renderFactsEditor();
    $("preview-panel").classList.remove("hidden");
  }

  function renderFactsEditor() {
    const container = $("facts-editor");
    container.innerHTML = "";
    const facts = currentPreview?.facts || [];
    if (facts.length === 0) {
      container.innerHTML = `<div class="muted">추출된 사실이 없습니다. '+ 행 추가'로 직접 입력하거나 raw/ 원문만 저장할 수 있습니다.</div>`;
      return;
    }

    facts.forEach((f, idx) => {
      const row = document.createElement("div");
      row.className = "fact-row";
      row.innerHTML = `
        <input type="checkbox" ${f.selected ? "checked" : ""} data-k="selected" />
        <input class="input" type="text" value="${escapeHtml(f.page)}" placeholder="projects/이름" data-k="page" />
        <input class="input" type="text" value="${escapeHtml(f.fact)}" placeholder="핵심 사실 한 줄" data-k="fact" />
        <input class="input" type="text" value="${escapeHtml(f.relation || "")}" placeholder="예: part_of -> projects/MbtA" data-k="relation" />
        <button class="fact-del" title="삭제">×</button>
      `;
      row.querySelectorAll("input").forEach((inp) => {
        inp.addEventListener("input", () => {
          const k = inp.dataset.k;
          if (k === "selected") f.selected = inp.checked;
          else if (k === "relation") f.relation = inp.value.trim() || null;
          else f[k] = inp.value;
        });
      });
      row.querySelector(".fact-del").addEventListener("click", () => {
        currentPreview.facts.splice(idx, 1);
        renderFactsEditor();
      });
      container.appendChild(row);
    });
  }

  async function pickDocumentFile(autoSaveOverride) {
    if (dialogOpen) {
      const selected = await dialogOpen({
        multiple: true,
        filters: [{ name: "문서 파일", extensions: ["pdf", "pptx", "docx", "md", "markdown", "txt"] }],
      });
      const paths = Array.isArray(selected) ? selected : selected ? [selected] : [];
      enqueueDocuments(paths, autoSaveOverride);
      return;
    }
    const input = document.createElement("input");
    input.type = "file";
    input.multiple = true;
    input.accept = ".pdf,.pptx,.docx,.md,.markdown,.txt";
    input.onchange = () => {
      enqueueDocuments(Array.from(input.files || []), autoSaveOverride);
    };
    input.click();
  }

  $("btn-pick-auto-save")?.addEventListener("click", () => pickDocumentFile(true));
  $("btn-pick-file")?.addEventListener("click", () => pickDocumentFile(false));

  $("btn-add-fact").addEventListener("click", () => {
    if (!currentPreview) return;
    currentPreview.facts.push({
      page: currentPreview.suggested_page || "concepts/note",
      fact: "",
      source: `${currentPreview.document.title}.${currentPreview.document.format}`,
      relation: null,
      selected: true,
    });
    renderFactsEditor();
  });

  $("btn-commit-ingest").addEventListener("click", () => commitCurrentPreview(""));
  $("btn-next-preview").addEventListener("click", showNextPreview);

  // Search tab
  async function runSearch() {
    const query = $("search-input").value.trim();
    if (!query) return;
    const mode = $("search-mode").value;
    try {
      const res = await invoke("wiki_search", { query, mode, limit: 20 });
      const routeBar = $("search-route-bar");
      routeBar.textContent = `라우팅 경로: [${res.route}] · 위키 ${res.hits.length}건 · 관계 ${res.edges.length}건 · raw 원문 ${res.raw_hits.length}건`;
      routeBar.classList.remove("hidden");

      const box = $("search-results");
      box.innerHTML = "";
      res.hits.forEach((h) => {
        const card = document.createElement("div");
        card.className = "result-card";
        card.innerHTML = `<div class="result-title">${escapeHtml(h.page)}</div><div>${escapeHtml(h.line)}</div>`;
        box.appendChild(card);
      });
      if (res.edges.length > 0) {
        const card = document.createElement("div");
        card.className = "result-card";
        card.innerHTML = `<div class="result-title">온톨로지 관계 (${res.edges.length})</div>` +
          res.edges.map((e) => `<div class="rel-line">${escapeHtml(e.src_page)} --${escapeHtml(e.predicate)}--> ${escapeHtml(e.dst_page)} (${escapeHtml(e.status)})</div>`).join("");
        box.appendChild(card);
      }
      res.raw_hits.forEach((r) => {
        const card = document.createElement("div");
        card.className = "result-card";
        card.innerHTML = `<div class="result-title">[RAW] ${escapeHtml(r.rel_path)} #${r.chunk_idx}</div><div>${escapeHtml(r.snippet)}</div>`;
        box.appendChild(card);
      });
      if (!res.hits.length && !res.edges.length && !res.raw_hits.length) {
        box.innerHTML = `<div class="muted">검색 결과가 없습니다.</div>`;
      }
    } catch (e) {
      $("search-results").innerHTML = `<div class="status-banner err">검색 오류: ${escapeHtml(e)}</div>`;
    }
  }

  $("btn-search").addEventListener("click", runSearch);
  $("search-input").addEventListener("keydown", (e) => { if (e.key === "Enter") runSearch(); });

  // Wiki tab
  async function loadWikiList() {
    try {
      const items = await invoke("wiki_list");
      const list = $("wiki-list");
      list.innerHTML = "";
      if (!items.length) {
        list.innerHTML = `<div class="muted">위키 페이지가 아직 없습니다. 문서를 넣어 첫 페이지를 만들어보세요.</div>`;
        return;
      }
      items.forEach((item) => {
        const div = document.createElement("div");
        div.className = "wiki-item";
        div.innerHTML = `
          <div class="wiki-item-name">${escapeHtml(item.name)}</div>
          <div class="wiki-item-meta">${escapeHtml(item.class)} · 활성 ${item.active_facts} · 종료 ${item.ended_facts}</div>
        `;
        div.addEventListener("click", () => {
          list.querySelectorAll(".wiki-item").forEach((el) => el.classList.remove("active"));
          div.classList.add("active");
          loadWikiPage(item.name);
        });
        list.appendChild(div);
      });
    } catch (e) {
      $("wiki-list").innerHTML = `<div class="muted">목록 오류: ${escapeHtml(e)}</div>`;
    }
  }

  async function loadWikiPage(name) {
    try {
      const p = await invoke("wiki_page", { name });
      const detail = $("wiki-detail");
      const factsHtml = p.facts.map((f) => `
        <div class="result-card" style="margin-bottom:8px;">
          <div class="${f.end ? "ended-fact" : ""}"><b>[${escapeHtml(f.id)}]</b> ${escapeHtml(f.text)}</div>
          <div class="muted" style="margin-top:4px;">출처: ${escapeHtml(f.source)} · ${escapeHtml(f.start)}${f.end ? " ~ " + escapeHtml(f.end) : ""}</div>
          ${f.relation ? `<div class="rel-line">관계: ${escapeHtml(f.relation)}</div>` : ""}
        </div>
      `).join("");
      const backlinksHtml = p.backlinks.length
        ? `<div class="muted" style="margin-top:10px;">역링크: ${p.backlinks.map(escapeHtml).join(", ")}</div>`
        : "";
      detail.innerHTML = `
        <div class="card-row">
          <h2>${escapeHtml(p.name)}</h2>
          <span class="badge badge-accent">${escapeHtml(p.class)}</span>
        </div>
        ${factsHtml || '<div class="muted">기록된 사실이 없습니다.</div>'}
        ${backlinksHtml}
      `;
    } catch (e) {
      $("wiki-detail").innerHTML = `<div class="status-banner err">${escapeHtml(e)}</div>`;
    }
  }

  $("btn-refresh-wiki").addEventListener("click", loadWikiList);

  // Settings & MCP
  function renderMcpStatus(st) {
    if (!st) return;
    $("mcp-cfg-path").textContent = st.config_path || "~/.config/mbta-wiki/config.json";
    $("mcp-bin-path").textContent = st.binary_path || "감지되지 않음 (GUI와 같은 폴더 또는 PATH에 mbta-wiki 배치)";
    $("mcp-cmd-box").textContent = st.command || "";
    const banner = $("mcp-status-banner");
    banner.textContent = st.message || "";
    banner.className = "status-banner " + (st.registered ? "ok" : st.binary_path ? "warn" : "err");
    banner.classList.remove("hidden");
  }

  async function refreshMcpSnippet() {
    if (!invoke) return;
    try {
      const st = await invoke("get_mcp_status");
      renderMcpStatus(st);
    } catch (e) {
      const w = $("cfg-wiki-dir").value.trim() || "/path/to/wiki";
      const r = $("cfg-raw-dir").value.trim() || "/path/to/raw";
      const d = $("cfg-db-path").value.trim() || "/path/to/wiki-index.db";
      const isWin = navigator.userAgent.includes("Windows");
      const bin = isWin ? "mbta-wiki.exe" : "mbta-wiki";
      $("mcp-cmd-box").textContent =
        `claude mcp add -s user mbta-wiki -- ${bin} --wiki-dir "${w}" --raw-dir "${r}" --db "${d}" mcp`;
    }
  }

  $("btn-save-cfg").addEventListener("click", async () => {
    const cfg = {
      wiki_dir: $("cfg-wiki-dir").value.trim(),
      raw_dir: $("cfg-raw-dir").value.trim(),
      db_path: $("cfg-db-path").value.trim(),
      claude_model: $("cfg-claude-model").value.trim(),
    };
    try {
      currentConfig = await invoke("save_config", { cfg });
      $("cfg-saved-msg").textContent = "저장되었습니다 (CLI/MCP와 자동 공유).";
      refreshMcpSnippet();
    } catch (e) {
      $("cfg-saved-msg").textContent = `저장 실패: ${e}`;
    }
  });

  $("btn-register-mcp").addEventListener("click", async () => {
    const btn = $("btn-register-mcp");
    btn.disabled = true;
    btn.textContent = "등록 중...";
    try {
      const res = await invoke("register_claude_mcp");
      renderMcpStatus(res.status);
      const banner = $("mcp-status-banner");
      banner.textContent = res.message;
      banner.className = "status-banner " + (res.ok ? "ok" : "err");
      banner.classList.remove("hidden");
    } catch (e) {
      const banner = $("mcp-status-banner");
      banner.textContent = `등록 오류: ${e}`;
      banner.className = "status-banner err";
      banner.classList.remove("hidden");
    } finally {
      btn.disabled = false;
      btn.textContent = "Claude Code에 원클릭 등록";
    }
  });

  $("btn-check-mcp").addEventListener("click", refreshMcpSnippet);

  $("btn-copy-mcp").addEventListener("click", async () => {
    await navigator.clipboard.writeText($("mcp-cmd-box").textContent);
    $("btn-copy-mcp").textContent = "복사됨!";
    setTimeout(() => ($("btn-copy-mcp").textContent = "명령어 복사"), 1500);
  });

  $("btn-quick-rebuild").addEventListener("click", async () => {
    const btn = $("btn-quick-rebuild");
    btn.disabled = true;
    btn.textContent = "재색인 중...";
    try {
      const s = await invoke("wiki_rebuild");
      btn.textContent = `완료 (${s.wiki_chunks}/${s.raw_chunks})`;
      setTimeout(() => (btn.textContent = "인덱스 재색인"), 2200);
    } catch {
      btn.textContent = "재색인 실패";
    } finally {
      btn.disabled = false;
    }
  });

  // Full Relation Graph (Force-Directed SVG)
  let graphData = null;
  let graphPositions = new Map();
  let selectedGraphNode = null;
  let draggedNode = null;
  let dragMoved = false;

  const CLASS_COLORS = {
    Project: "#38bdf8",
    Rule: "#f59e0b",
    Component: "#a78bfa",
    Decision: "#34d399",
    Incident: "#f87171",
    Person: "#fb7185",
  };

  function computeGraphLayout(nodes, edges, W = 920, H = 540) {
    const pos = new Map();
    const n = nodes.length || 1;
    const cx = W / 2;
    const cy = H / 2;
    const rad = Math.min(W, H) * 0.36;
    nodes.forEach((node, i) => {
      const angle = (2 * Math.PI * i) / n - Math.PI / 2;
      pos.set(node.id, {
        x: cx + rad * Math.cos(angle),
        y: cy + rad * Math.sin(angle),
        vx: 0,
        vy: 0,
      });
    });

    for (let iter = 0; iter < 110; iter++) {
      // Repulsion
      for (let i = 0; i < nodes.length; i++) {
        for (let j = i + 1; j < nodes.length; j++) {
          const a = pos.get(nodes[i].id);
          const b = pos.get(nodes[j].id);
          let dx = a.x - b.x;
          let dy = a.y - b.y;
          const dist2 = dx * dx + dy * dy + 25;
          const dist = Math.sqrt(dist2);
          const force = 5200 / dist2;
          const fx = (dx / dist) * force;
          const fy = (dy / dist) * force;
          a.vx += fx;
          a.vy += fy;
          b.vx -= fx;
          b.vy -= fy;
        }
      }
      // Spring attraction along edges
      edges.forEach((e) => {
        const a = pos.get(e.src);
        const b = pos.get(e.dst);
        if (!a || !b) return;
        const dx = b.x - a.x;
        const dy = b.y - a.y;
        const dist = Math.sqrt(dx * dx + dy * dy) || 1;
        const ideal = e.kind === "ontology" ? 135 : 165;
        const f = (dist - ideal) * 0.035;
        const fx = (dx / dist) * f;
        const fy = (dy / dist) * f;
        a.vx += fx;
        a.vy += fy;
        b.vx -= fx;
        b.vy -= fy;
      });
      // Center gravity & damping
      pos.forEach((p) => {
        p.vx = (p.vx + (cx - p.x) * 0.008) * 0.82;
        p.vy = (p.vy + (cy - p.y) * 0.008) * 0.82;
        p.x = Math.max(58, Math.min(W - 58, p.x + p.vx));
        p.y = Math.max(40, Math.min(H - 40, p.y + p.vy));
      });
    }
    return pos;
  }

  async function selectGraphNode(nodeId) {
    selectedGraphNode = nodeId;
    renderGraph();
    const box = $("graph-node-detail");
    if (!box || !graphData) return;
    const rels = graphData.edges.filter((e) => e.src === nodeId || e.dst === nodeId);
    const relHtml = rels.length
      ? rels
          .map(
            (e) =>
              `<div class="${e.kind === "ontology" ? "edge-pill" : "muted"}" style="margin:4px 0;font-size:12px;">${escapeHtml(
                e.src
              )} --[${escapeHtml(e.predicate)}]--> ${escapeHtml(e.dst)}</div>`
          )
          .join("")
      : `<div class="muted">연결된 관계가 없습니다.</div>`;

    box.innerHTML = `<h3>${escapeHtml(nodeId)}</h3><div style="margin:8px 0;"><strong>연결 관계 (${rels.length})</strong>${relHtml}</div><div class="muted">상세 사실 불러오는 중...</div>`;
    try {
      const p = await invoke("wiki_page", { name: nodeId });
      const factsHtml = (p.facts || [])
        .filter((f) => !f.end)
        .slice(0, 12)
        .map(
          (f) =>
            `<div style="padding:6px 0;border-bottom:1px solid var(--border);font-size:12px;"><strong>${escapeHtml(
              f.id
            )}</strong> ${escapeHtml(f.text)}</div>`
        )
        .join("");
      box.innerHTML = `
        <h3>${escapeHtml(p.name)} <span class="badge">${escapeHtml(p.class)}</span></h3>
        <div style="margin:8px 0;"><strong>연결 관계 (${rels.length})</strong>${relHtml}</div>
        <div style="margin-top:10px;"><strong>활성 사실 (${(p.facts || []).filter((f) => !f.end).length})</strong>${
          factsHtml || '<div class="muted">활성 사실 없음</div>'
        }</div>
      `;
    } catch {
      box.innerHTML = `<h3>${escapeHtml(nodeId)} <span class="badge">미작성</span></h3><div style="margin:8px 0;"><strong>연결 관계 (${rels.length})</strong>${relHtml}</div>`;
    }
  }

  function renderGraph() {
    const svg = $("graph-svg");
    if (!svg || !graphData) return;
    const showLinks = $("graph-show-wikilinks") ? $("graph-show-wikilinks").checked : true;
    const visibleEdges = graphData.edges.filter((e) => showLinks || e.kind === "ontology");
    const ontCount = graphData.edges.filter((e) => e.kind === "ontology").length;
    const linkCount = graphData.edges.length - ontCount;
    const stats = $("graph-stats");
    if (stats) {
      stats.textContent = `노드 ${graphData.nodes.length}개 · 온톨로지 관계 ${ontCount}건 · 일반 위키링크 ${linkCount}건`;
    }

    const ns = "http://www.w3.org/2000/svg";
    svg.innerHTML = "";

    const defs = document.createElementNS(ns, "defs");
    defs.innerHTML = `
      <marker id="arrow-ont" viewBox="0 0 10 10" refX="22" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
        <path d="M 0 0 L 10 5 L 0 10 z" fill="#38bdf8"></path>
      </marker>
      <marker id="arrow-link" viewBox="0 0 10 10" refX="22" refY="5" markerWidth="5" markerHeight="5" orient="auto-start-reverse">
        <path d="M 0 0 L 10 5 L 0 10 z" fill="#64748b"></path>
      </marker>
    `;
    svg.appendChild(defs);

    // Draw edges
    visibleEdges.forEach((e) => {
      const a = graphPositions.get(e.src);
      const b = graphPositions.get(e.dst);
      if (!a || !b) return;
      const isOnt = e.kind === "ontology";
      const isFocus = selectedGraphNode && (e.src === selectedGraphNode || e.dst === selectedGraphNode);
      const line = document.createElementNS(ns, "line");
      line.setAttribute("x1", a.x);
      line.setAttribute("y1", a.y);
      line.setAttribute("x2", b.x);
      line.setAttribute("y2", b.y);
      line.setAttribute("stroke", isOnt ? "#38bdf8" : "#64748b");
      line.setAttribute("stroke-width", isFocus ? "2.6" : isOnt ? "1.8" : "1.1");
      line.setAttribute("stroke-opacity", selectedGraphNode && !isFocus ? "0.22" : isOnt ? "0.9" : "0.55");
      if (!isOnt) line.setAttribute("stroke-dasharray", "4 4");
      line.setAttribute("marker-end", isOnt ? "url(#arrow-ont)" : "url(#arrow-link)");
      svg.appendChild(line);

      if (isOnt) {
        const lbl = document.createElementNS(ns, "text");
        lbl.setAttribute("x", (a.x + b.x) / 2);
        lbl.setAttribute("y", (a.y + b.y) / 2 - 4);
        lbl.setAttribute("fill", "#7dd3fc");
        lbl.setAttribute("font-size", "10");
        lbl.setAttribute("text-anchor", "middle");
        lbl.setAttribute("opacity", selectedGraphNode && !isFocus ? "0.25" : "0.95");
        lbl.textContent = e.predicate;
        svg.appendChild(lbl);
      }
    });

    // Draw nodes
    graphData.nodes.forEach((node) => {
      const p = graphPositions.get(node.id);
      if (!p) return;
      const g = document.createElementNS(ns, "g");
      g.style.cursor = "grab";
      const isSel = selectedGraphNode === node.id;
      const fill = node.missing ? "#94a3b8" : CLASS_COLORS[node.class] || "#a78bfa";
      const r = Math.min(22, 11 + Math.sqrt(node.active_facts || 0) * 2.5);

      const circle = document.createElementNS(ns, "circle");
      circle.setAttribute("cx", p.x);
      circle.setAttribute("cy", p.y);
      circle.setAttribute("r", isSel ? r + 3 : r);
      circle.setAttribute("fill", fill);
      circle.setAttribute("stroke", isSel ? "#ffffff" : "#0f172a");
      circle.setAttribute("stroke-width", isSel ? "3" : "1.8");
      g.appendChild(circle);

      const text = document.createElementNS(ns, "text");
      text.setAttribute("x", p.x);
      text.setAttribute("y", p.y + r + 13);
      text.setAttribute("fill", isSel ? "#ffffff" : "#e2e8f0");
      text.setAttribute("font-size", isSel ? "12" : "11");
      text.setAttribute("font-weight", isSel ? "700" : "500");
      text.setAttribute("text-anchor", "middle");
      text.textContent = node.id.split("/").pop();
      g.appendChild(text);

      // Drag + click support (pointer events work on mouse & Android touch)
      g.addEventListener("pointerdown", (ev) => {
        draggedNode = node.id;
        dragMoved = false;
        svg.setPointerCapture(ev.pointerId);
      });

      svg.appendChild(g);
    });
  }

  // 그림을 다시 그리면 노드 요소가 지워지므로, 이동과 놓기는 지워지지 않는 svg 에서 받음
  $("graph-svg")?.addEventListener("pointermove", (ev) => {
    const p = draggedNode !== null && graphPositions.get(draggedNode);
    if (!p) return;
    dragMoved = true;
    const rect = $("graph-svg").getBoundingClientRect();
    const sx = ((ev.clientX - rect.left) / rect.width) * 920;
    const sy = ((ev.clientY - rect.top) / rect.height) * 540;
    p.x = Math.max(30, Math.min(890, sx));
    p.y = Math.max(25, Math.min(515, sy));
    renderGraph();
  });
  $("graph-svg")?.addEventListener("pointerup", () => {
    const id = draggedNode;
    draggedNode = null;
    if (id !== null && !dragMoved) selectGraphNode(id);
  });
  $("graph-svg")?.addEventListener("pointercancel", () => {
    draggedNode = null;
  });

  async function loadGraph(relayout = false) {
    try {
      graphData = await invoke("wiki_graph");
      if (relayout || graphPositions.size === 0) {
        graphPositions = computeGraphLayout(graphData.nodes, graphData.edges);
      } else {
        // Ensure new nodes have positions
        const fresh = computeGraphLayout(graphData.nodes, graphData.edges);
        graphData.nodes.forEach((n) => {
          if (!graphPositions.has(n.id)) graphPositions.set(n.id, fresh.get(n.id));
        });
      }
      renderGraph();
    } catch (e) {
      if ($("graph-stats")) $("graph-stats").textContent = `관계도 로드 실패: ${e}`;
    }
  }

  $("btn-refresh-graph")?.addEventListener("click", () => loadGraph(false));
  $("btn-relayout-graph")?.addEventListener("click", () => loadGraph(true));
  $("graph-show-wikilinks")?.addEventListener("change", () => renderGraph());

  init();
})();
