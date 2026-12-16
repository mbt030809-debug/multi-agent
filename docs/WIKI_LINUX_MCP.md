# MbtA Wiki Linux 포팅 & Claude Code MCP 연동 가이드

`mbta-wiki`는 마크다운(`wiki/`)을 SSOT(Single Source of Truth)로 유지하고 SQLite FTS5(trigram) 파생 인덱스·경량 온톨로지·`raw/` Scoped RAG를 제공하는 순수 Rust 단일 바이너리(CLI + stdio MCP 서버 + 내장 Web GUI)입니다.

---

## 1. 지원 환경 & 릴리즈 아티팩트 (`wiki-desktop-latest`)

GitHub Actions(`.github/workflows/build-wiki-desktop.yml`)가 Linux `x86_64` / `aarch64`와 Windows `x86_64` 번들을 자동 빌드해 `wiki-desktop-latest` 릴리즈에 게시합니다. 모든 Linux 번들에는 `install-wiki-mcp.sh`가 동봉됩니다.

| 용도 | Linux `x86_64` | Linux `aarch64` | 비고 |
| --- | --- | --- | --- |
| **서버·헤드리스 (추천)** | `MbtA-Wiki-Linux-x86_64-static.tar.gz` | `MbtA-Wiki-Linux-aarch64-static.tar.gz` | musl 정적 링크(glibc·X11 불필요), `mbta-wiki serve` 내장 웹 GUI |
| **CLI / MCP 경량** | `MbtA-Wiki-CLI-Linux-x86_64.tar.gz` | `MbtA-Wiki-CLI-Linux-aarch64.tar.gz` | `mbta-wiki` + `install-wiki-mcp.sh` |
| **구형 리눅스 X11 GUI** | `MbtA-Wiki-Linux-x86_64-egui-glibc228.tar.gz` | `MbtA-Wiki-Linux-aarch64-egui-glibc228.tar.gz` | `mbta-wiki-egui` (glibc 2.28, WebKit/브라우저 불필요) + `mbta-wiki` |
| **Ubuntu 22.04+ Tauri GUI** | `MbtA-Wiki-Linux-amd64.deb` / `MbtA-Wiki-Linux-x86_64-portable.tar.gz` | — | Tauri v2 데스크톱 앱 + `mbta-wiki` |

---

## 2. 1분 설치 & Claude Code MCP 연동 (`scripts/install-wiki-mcp.sh`)

> Termux에서는 `/usr/bin/env`가 없으므로 `bash scripts/install-wiki-mcp.sh ...`로 실행하세요. 일반 Linux에서는 `./scripts/install-wiki-mcp.sh`로 바로 실행할 수 있습니다.

### 기본 설치 + `claude mcp add` 자동 등록
```bash
# 저장소/릴리즈 번들에서 감지된 mbta-wiki를 ~/.local/bin/mbta-wiki에 설치하고 user scope 등록
bash scripts/install-wiki-mcp.sh
```

### 릴리즈 정적 바이너리 자동 다운로드 + `.mcp.json` 생성
```bash
# 현재 아키텍처(x86_64/aarch64) 정적 바이너리 다운로드 + claude mcp add + ./.mcp.json 생성
bash scripts/install-wiki-mcp.sh --download --mcp-json
```

### 로컬 소스 빌드 + 사용자 지정 경로
```bash
bash scripts/install-wiki-mcp.sh \
  --build \
  --wiki-dir ~/vault/wiki \
  --raw-dir ~/vault/raw \
  --db ~/.local/share/mbta/wiki-index.db \
  --scope project \
  --mcp-json ./.mcp.json
```

### Claude CLI 없이 프로젝트 `.mcp.json`만 생성
```bash
bash scripts/install-wiki-mcp.sh --no-claude --mcp-json ./.mcp.json
```

### 상태 점검 / 미리보기(드라이런)
```bash
bash scripts/install-wiki-mcp.sh --check
bash scripts/install-wiki-mcp.sh --dry-run --mcp-json
```

---

## 3. 수동 등록 및 공유 설정

### 공유 설정 파일 (`~/.config/mbta-wiki/config.json`)
`mbta-wiki`, `mbta-wiki-egui`, `mbta-wiki-gui`는 아래 설정 파일을 공통으로 읽습니다. 한 번 저장하면 별도 인자 없이 CLI·GUI·Claude Code MCP가 같은 위키와 DB를 공유합니다.

```json
{
  "wiki_dir": "/home/USER/.local/share/mbta/wiki",
  "raw_dir": "/home/USER/.local/share/mbta/raw",
  "db_path": "/home/USER/.local/share/mbta/wiki-index.db",
  "claude_model": ""
}
```
> Termux에서는 `~/storage/shared/MbtA-Vault/llm-wiki/{wiki,raw}`가 존재하면 `install-wiki-mcp.sh`가 해당 경로를 기본값으로 자동 설정합니다.

### `claude mcp add` 수동 등록
```bash
claude mcp add -s user mbta-wiki -- ~/.local/bin/mbta-wiki mcp
# 경로를 환경변수로 고정할 때:
claude mcp add -s user mbta-wiki \
  -e MBTA_WIKI_DIR=/path/to/wiki \
  -e MBTA_RAW_DIR=/path/to/raw \
  -e MBTA_WIKI_DB=/path/to/wiki-index.db \
  -- ~/.local/bin/mbta-wiki mcp
```

### 프로젝트 `.mcp.json` 수동 설정
```json
{
  "mcpServers": {
    "mbta-wiki": {
      "command": "/home/USER/.local/bin/mbta-wiki",
      "args": ["mcp"]
    }
  }
}
```

---

## 4. 제공 MCP 도구 (7종)

| 도구 | 설명 |
| --- | --- |
| `wiki_search(query, mode=auto\|wiki\|ontology\|rag, limit)` | 3분기 라우터 통합 검색 |
| `wiki_record(page, fact, source, replaces?, relation?)` | 위키 사실 기록 및 기존 사실 대체 종료 |
| `wiki_page(name)` | 페이지 전문 조회 (온톨로지 관계·역링크 포함) |
| `wiki_list()` | 전체 위키 페이지 목록 및 추론 클래스 |
| `wiki_edges(page?)` | 온톨로지 관계(edge) 조회 |
| `wiki_raw(query, limit?, pages?)` | `raw/` 읽기 전용 Scoped RAG 검색 (민감 파일 제외·마스킹) |
| `wiki_rebuild()` | SQLite FTS5 파생 인덱스 전체 재구축 |

---

## 5. 로컬 Linux 빌드 & CI 워크플로

- **CLI / MCP (`mbta-wiki-rs`)**: `rusqlite` `bundled` 피처 사용 — C 컴파일러(`gcc`/`clang`)만으로 빌드 가능.
  ```bash
  cd mbta-wiki-rs && cargo test && cargo build --release
  ```
- **X11/Wayland 네이티브 GUI (`mbta-wiki-egui`)**:
  - Ubuntu/Debian: `libx11-dev libxcb1-dev libxkbcommon-dev libwayland-dev libgl1-mesa-dev pkg-config`
  - AlmaLinux/RHEL: `libX11-devel libxcb-devel libxkbcommon-devel wayland-devel mesa-libGL-devel pkgconfig`
  ```bash
  cd mbta-wiki-egui && cargo test && cargo build --release
  ```
- **CI 워크플로**:
  - `.github/workflows/build-wiki-desktop.yml`: Linux `x86_64`/`aarch64` (CLI/MCP, musl static, egui glibc 2.28), Ubuntu Tauri, Windows Tauri 빌드 및 `wiki-desktop-latest` 릴리즈 업로드
  - `.github/workflows/build-linux.yml`: `mbta-linux` 클라이언트 `x86_64`/`aarch64` 빌드 및 아티팩트 업로드
