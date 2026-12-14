# MbtA Wiki Desktop GUI (Tauri v2 · Linux & Windows)

`mbta-wiki-rs` 코어를 기반으로 PDF · PPTX · DOCX · MD · TXT 문서를 드래그 앤 드롭해 **Claude Code CLI(`claude -p`)**로 위키 사실 + 온톨로지 관계를 자동 추출하고, **미리보기·편집 후 반영**할 수 있는 크로스플랫폼 데스크톱 GUI 앱입니다.

## 주요 기능
- **문서 자동 파싱 (순수 Rust, 외부 의존성 없음)**: PDF, PPTX, DOCX, Markdown, TXT
- **Claude Code 연동 자동 정리**: 로컬 `claude` CLI로 핵심 요약·위키 사실(`f번호`)·온톨로지 관계(6종 술어) 추출
- **미리보기 & 편집 후 반영**: 체크박스·페이지·내용·관계를 확인·수정 후 `wiki/` 기록 + `raw/imports/` 원문 보관 + SQLite FTS5 자동 재색인
- **통합 검색 & 위키 탐색**: 3분기 라우터(`WIKI_ONLY` / `ONTOLOGY_WIKI` / `WIKI_THEN_RAG`) 및 파란색 온톨로지 관계 줄 렌더링
- **Claude Code MCP 연동 안내**: 설정 탭에서 OS에 맞는 `claude mcp add` 명령어 원클릭 복사

## 로컬 빌드 (Linux / Windows)

```bash
# Tauri CLI 설치 (1회)
cargo install tauri-cli --version "^2"

# 앱 빌드 (Linux: .deb / .AppImage, Windows: .exe / NSIS)
cd mbta-wiki-gui/src-tauri
cargo tauri build
```

> Linux(Ubuntu/Debian)에서는 `libwebkit2gtk-4.1-dev`, `libappindicator3-dev`, `librsvg2-dev`, `patchelf` 패키지가 필요합니다.
> GitHub Actions 워크플로(`.github/workflows/build-wiki-desktop.yml`)에서 Linux(`x86_64`)와 Windows(`x86_64`) 바이너리·설치파일을 자동 빌드합니다.
