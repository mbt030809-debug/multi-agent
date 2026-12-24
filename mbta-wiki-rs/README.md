# mbta-wiki-rs (`mbta-wiki`)

MbtA 위키·경량 온톨로지·Scoped RAG(`raw/` 읽기 전용) 기능을 독립 리눅스용 Rust 바이너리로 포팅한 크레이트입니다.
마크다운(`wiki/`)을 SSOT(Single Source of Truth)로 유지하며, 파생 SQLite FTS5(trigram) 인덱스와 Claude Code용 **stdio JSON-RPC 2.0 MCP 서버 + CLI**를 단일 바이너리(`mbta-wiki`)로 제공합니다.

## 주요 특징

- **마크다운 SSOT 100% 호환**: 기존 Python `scripts/mbta_wiki/` 포맷과 동일
  - 사실 줄: `- [f1] 내용 | 출처: 출처 | YYYY-MM-DD~`
  - 대체 종료: `- [f1] ~~내용~~ | 출처: 출처 | YYYY-MM-DD~YYYY-MM-DD | 대체: f2`
  - 온톨로지 관계: `| 관계: predicate -> [[target]]`
  - `index.md` / `log.md` 자동 동기화, `flock` 파일 잠금 + 원자적 쓰기
- **경량 온톨로지**: Class 6종(`Project`, `Feature`, `Component`, `Decision`, `Bug`, `Rule`), Predicate 6종(`depends_on`, `part_of`, `caused_by`, `fixes`, `supersedes`, `constrained_by`)
- **규칙 기반 3분기 라우터** (LLM 호출 0): `WIKI_ONLY`, `ONTOLOGY_WIKI`, `WIKI_THEN_RAG`
- **파생 SQLite 인덱스 (`rusqlite` bundled + FTS5 trigram)**: 별도 시스템 `libsqlite3` 설치 불필요, 3글자 이상 FTS5 / 2글자 이하 LIKE / 한국어 조사 1글자 제거 폴백
- **`raw/` 읽기 전용 Scoped RAG**: 민감 파일(`.env`, `*.key`, `*_key*`, `*token*`, `*secret*`, `.hidden` 등) 자동 제외 및 토큰/API 키 `[REDACTED]` 마스킹

## 리눅스 빌드 및 설치

```bash
cd ~/MbtA/mbta-wiki-rs
cargo build --release

# PATH에 설치 (예: ~/.local/bin)
install -Dm755 target/release/mbta-wiki ~/.local/bin/mbta-wiki
```

> `rusqlite`의 `bundled` 피처를 사용하므로 C 컴파일러(`gcc` 또는 `clang`)만 있으면 시스템 SQLite 버전과 무관하게 FTS5 trigram이 포함되어 빌드됩니다.

## 경로 설정 (환경 변수 / CLI 옵션)

우선순위: **CLI 인자 / 개별 환경변수 > `MBTA_VAULT_DIR` > `$XDG_CONFIG_HOME/mbta-wiki/config.json` > Linux XDG 기본 경로(`$XDG_DATA_HOME/mbta-wiki`)**

| 옵션 | 환경 변수 | 기본값 | 설명 |
|---|---|---|---|
| `--vault-dir` | `MBTA_VAULT_DIR` | — | Vault 루트 디렉터리 (`wiki/`, `raw/`, `wiki-index.db` 자동 해석) |
| `--wiki-dir` | `MBTA_WIKI_DIR` | `$XDG_DATA_HOME/mbta-wiki/wiki` (`~/.local/share/mbta-wiki/wiki`) | 마크다운 위키 루트 디렉터리 |
| `--db` | `MBTA_WIKI_DB` | `$XDG_DATA_HOME/mbta-wiki/wiki-index.db` | 파생 SQLite 인덱스 파일 경로 |
| `--raw-dir` | `MBTA_RAW_DIR` | `<wiki-dir 부모>/raw` | 읽기 전용 원문 디렉터리 (선택) |

> 기존 `~/.local/share/mbta/wiki`가 이미 존재하고 `~/.local/share/mbta-wiki`가 없으면 기존 경로로 자동 호환 폴백합니다.

> CLI, MCP, `serve`, 데스크톱 GUI 는 같은 위키에 대해 `<wiki-dir>/.wiki.lock` 하나로 쓰기를 잠급니다. 빌드에는 Rust 1.89 이상이 필요합니다.

### `serve` 의 접근 제한

`/api/` 는 내장 화면이 보낸 JSON 요청만 받습니다. `Host` 는 `localhost`, IP 주소, `--host` 로 준 값만 허용합니다. 서버 이름으로 접속하려면 `--host <이름>` 으로 켜세요. 경로 인자나 환경 변수로 켜면 그 경로만 쓰고, 화면에서 설정을 저장할 수 없습니다.

## Claude Code 연동

### 방법 1: `claude mcp add` 명령으로 등록

```bash
claude mcp add mbta-wiki \
  -e MBTA_WIKI_DIR=/path/to/llm-wiki/wiki \
  -e MBTA_WIKI_DB=/path/to/wiki-index.db \
  -- ~/.local/bin/mbta-wiki mcp
```

또는 CLI 플래그로 직접 전달:

```bash
claude mcp add mbta-wiki -- \
  ~/.local/bin/mbta-wiki --wiki-dir /path/to/llm-wiki/wiki --db /path/to/wiki-index.db mcp
```

### 방법 2: 프로젝트 `.mcp.json` 설정

```json
{
  "mcpServers": {
    "mbta-wiki": {
      "command": "/home/USER/.local/bin/mbta-wiki",
      "args": [
        "--wiki-dir", "/home/USER/llm-wiki/wiki",
        "--db", "/home/USER/.local/share/mbta/wiki-index.db",
        "mcp"
      ]
    }
  }
}
```

### 제공 MCP 도구 (10종)

- `wiki_search(query, mode=auto|wiki|ontology|rag, limit)` — 3분기 라우터 검색
- `wiki_read(name|page)` / `wiki_page(name)` — 페이지 전문 읽기 (관계·역링크 포함)
- `wiki_write(page, content, mode=overwrite|append, summary?)` — 마크다운 페이지 작성/덧붙이기 (`index.md`/`log.md`·FTS5 자동 동기화)
- `wiki_record(page, fact, source, replaces?, relation?)` — 사실 한 줄 기록 및 기존 사실 종료
- `wiki_list()` — 전체 페이지 목록 및 추론 Class
- `wiki_edges(page?)` — 온톨로지 관계(edge) 조회
- `wiki_raw(query, limit?, pages?)` — `raw/` 읽기 전용 Scoped RAG 검색
- `wiki_lint()` — 위키 정합성 검사 (중복 사실 ID, 깨진 대체 참조, 깨진 링크, 미해결 온톨로지 엣지, `index.md` 누락, 고아/빈 페이지)
- `wiki_rebuild()` — SQLite FTS5 파생 인덱스 전체 재구축

## CLI 사용 예시

```bash
# 기본 실행(인자 없음) 또는 mcp 서브커맨드: stdio MCP 서버 구동
mbta-wiki
mbta-wiki mcp

# 사실 기록
mbta-wiki --wiki-dir ./wiki --db ./index.db record \
  --page projects/MbtA \
  --fact "FTS5 trigram 인덱스를 사용한다" \
  --source "src/index.rs" \
  --predicate depends_on --target concepts/sqlite

# 검색 (auto / wiki / ontology / rag)
mbta-wiki --wiki-dir ./wiki --db ./index.db search "FTS5" --mode auto --limit 10

# 페이지 읽기 / 작성 / 목록 / 관계 / raw 검색 / 정합성 점검 / 재구축
mbta-wiki --wiki-dir ./wiki --db ./index.db read projects/MbtA
mbta-wiki --wiki-dir ./wiki --db ./index.db write --page concepts/guide --content "# Guide\n내용"
mbta-wiki --wiki-dir ./wiki --db ./index.db list
mbta-wiki --wiki-dir ./wiki --db ./index.db edges projects/MbtA
mbta-wiki --wiki-dir ./wiki --db ./index.db raw "배치 설정" --limit 5
mbta-wiki --wiki-dir ./wiki --db ./index.db lint
mbta-wiki --wiki-dir ./wiki --db ./index.db rebuild
```

## 테스트

```bash
cargo test
node --test ../mbta-wiki-gui/tests/app.test.js   # 화면(app.js)
```
