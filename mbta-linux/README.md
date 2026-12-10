# MbtA Linux (Rust / Claude Code 전용)

MbtA Android 앱의 멀티 세션·화면 분할·오케스트레이션·세션 전달·대기열·질문창(`<<ASK>>`) 기능을 그대로 포팅한 **Linux `x86_64` 네이티브 Rust GUI(`eframe`/`egui`)** 단일 실행 파일입니다.

## 주요 특징

- **Claude Code 전용 자동 실행**: 별도 브릿지나 터미널을 띄워둘 필요 없이, 세션에서 메시지를 보내면 `claude -p --output-format stream-json --verbose`를 자동 실행하고 `--resume <session_id>`로 대화를 이어갑니다.
- **데스크톱 모드(펼침) ↔ 모바일 모드(닫힘) 전환 버튼**: 좌측 사이드바(펼침)와 상단 탭 바(닫힘)를 버튼 또는 `Ctrl+M`으로 즉시 전환합니다.
- **MbtA 핵심 기능 포팅**:
  - 멀티 세션·폴더 자동 묶음·순서 이동·단일/좌우/상하 화면 분할
  - 기존 `~/.claude/projects/` CLI 세션 불러오기
  - 대기열(Queue)·중지·재시도·슬래시 명령(`/clear`, `/cost`, `/compact`, `/plan`, `/review`)
  - 질문창(`<<ASK>>` / `AskUserQuestion` / 권한 확인) 선택지 패널
  - 세션 전달(Handoff: 전문/요약, `imp_` 복사본 표시)
  - 오케스트레이션(`[[SUBAGENTS]]...[[/SUBAGENTS]]`, wave 실행, `[결과]` 판정)
  - Git 상태 조회 및 워크트리 생성/전환, 통합 검색, 토큰 사용량 대시보드
  - MbtA Catppuccin Mocha(다크) / Latte(라이트) 테마 & 시스템 한글 폰트 자동 로드

## 실행 방법 (Linux x86_64)

1. `claude` CLI가 설치·로그인(`claude login`)되어 있어야 합니다.
2. 실행 권한 부여 후 실행:
   ```bash
   chmod +x mbta-linux
   ./mbta-linux
   ```
3. 한글 폰트가 보이지 않으면 `sudo apt install fonts-noto-cjk` 또는 앱 설정에서 커스텀 `.ttf`/`.ttc` 경로를 지정하세요.
