# MbtA Wiki Desktop GUI (Tauri v2 · Linux & Windows)

`mbta-wiki-rs` 코어를 기반으로 PDF · PPTX · DOCX · MD · TXT 문서를 드래그 앤 드롭해 **Claude Code CLI(`claude -p`)**로 위키 사실 + 온톨로지 관계를 자동 추출하고, **미리보기·편집 후 반영**할 수 있는 크로스플랫폼 데스크톱 GUI 앱입니다.

## 바로 다운로드 (GUI + CLI/MCP 통합 번들)

설치판과 포터블 모두 `mbta-wiki-gui`와 `mbta-wiki` CLI/MCP 바이너리가 함께 포함되어 있습니다.

| 플랫폼 | 설치판 (추천) | 포터블 (압축 해제 후 바로 실행) |
| --- | --- | --- |
| **Windows (x64)** | [MbtA-Wiki-Windows-x64-setup.exe](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Windows-x64-setup.exe) | [MbtA-Wiki-Windows-x64-portable.zip](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Windows-x64-portable.zip) |
| **Linux (Ubuntu 22.04+ x64)** | [MbtA-Wiki-Linux-amd64.deb](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Linux-amd64.deb) | [MbtA-Wiki-Linux-x86_64-portable.tar.gz](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Linux-x86_64-portable.tar.gz) |
| **Linux 인트라넷·구형 X11 GUI (glibc 2.28 · 브라우저/WebKit 불필요)** | — | [MbtA-Wiki-Linux-x86_64-egui-glibc228.tar.gz](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Linux-x86_64-egui-glibc228.tar.gz) *(순수 Rust X11 네이티브 GUI + CLI/MCP)* |
| **Linux 서버/헤드리스 (glibc·X11 불필요)** | — | [MbtA-Wiki-Linux-x86_64-static.tar.gz](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Linux-x86_64-static.tar.gz) *(musl 정적 바이너리 + 내장 웹 GUI)* |

### 구형 리눅스·서버 (glibc 2.28 / libwebkit2gtk 미설치) 실행법
```bash
tar -xzf MbtA-Wiki-Linux-x86_64-static.tar.gz
./mbta-wiki serve   # 브라우저에서 http://127.0.0.1:8766 열기 (CLI/MCP와 동일 파일)
```

- **릴리즈 페이지**: [wiki-desktop-latest](https://github.com/mbt030809-debug/multi-agent/releases/tag/wiki-desktop-latest)

## GUI ↔ CLI / Claude Code MCP 자동 연계

1. **공통 설정 자동 공유**: GUI 설정 탭에서 `wiki/`, `raw/`, `wiki-index.db` 경로를 저장하면 `~/.config/mbta-wiki/config.json`에 기록됩니다. `mbta-wiki` CLI와 MCP 서버는 별도 플래그 없이도 이 설정을 자동으로 읽어 GUI와 같은 위키·온톨로지·RAG를 공유합니다.
2. **원클릭 Claude Code MCP 등록**: GUI 설정 탭에서 동봉된 `mbta-wiki` 바이너리를 자동 감지하며, **Claude Code에 원클릭 등록** 버튼으로 `claude mcp add -s user mbta-wiki -- "<경로>" mcp`를 즉시 실행하고 연결 상태를 확인할 수 있습니다.

## 주요 기능
- **문서 자동 파싱 (순수 Rust, 외부 의존성 없음)**: PDF, PPTX, DOCX, Markdown, TXT
- **Claude Code 연동 자동 정리**: 로컬 `claude` CLI로 핵심 요약·위키 사실(`f번호`)·온톨로지 관계(6종 술어) 추출
- **미리보기 & 편집 후 반영**: 체크박스·페이지·내용·관계를 확인·수정 후 `wiki/` 기록 + `raw/imports/` 원문 보관 + SQLite FTS5 자동 재색인
- **통합 검색 & 위키 탐색**: 3분기 라우터(`WIKI_ONLY` / `ONTOLOGY_WIKI` / `WIKI_THEN_RAG`) 및 파란색 온톨로지 관계 줄 렌더링
- **Claude Code MCP 원클릭 연계**: 동봉 `mbta-wiki` 자동 감지, 원클릭 등록, 연결 상태 확인 및 공유 설정 동기화

## 로컬 빌드 (Linux / Windows)

```bash
# 1) CLI/MCP 바이너리 빌드 후 GUI resources에 배치
cd mbta-wiki-rs && cargo build --release
cp target/release/mbta-wiki ../mbta-wiki-gui/src-tauri/resources/

# 2) Tauri GUI 빌드 (.deb / NSIS)
cd ../mbta-wiki-gui/src-tauri
npx --yes @tauri-apps/cli@2 build
```

> Linux(Ubuntu/Debian)에서는 `libwebkit2gtk-4.1-dev`, `libayatana-appindicator3-dev`, `librsvg2-dev`, `patchelf` 패키지가 필요합니다.
> GitHub Actions 워크플로(`.github/workflows/build-wiki-desktop.yml`)에서 Linux(`x86_64`)와 Windows(`x86_64`) 통합 번들을 자동 빌드하고 `wiki-desktop-latest` 릴리즈에 업로드합니다.
