# MbtA (Multi-Agent Android App)

여러 AI 서비스(API, 웹 계정, 로컬 CLI 브릿지, Termux 리모트)를 하나의 Android 앱에서 멀티 세션·화면 분할·오케스트레이션으로 함께 사용하는 멀티 에이전트 앱입니다.

- **플랫폼**: Android (`minSdk 26`, `targetSdk 35`, Kotlin + Jetpack Compose)
- **현재 버전**: `0.8.72-test275` (`versionCode 402`, 최신 정식판은 [GitHub Releases](https://github.com/mbt030809-debug/multi-agent/releases) 참고)

## MbtA Wiki 데스크톱 다운로드 (Windows · Linux — GUI + CLI/MCP 통합)

문서(PDF·PPTX·DOCX·MD·TXT) 자동 파싱 · Claude Code 추출 미리보기 · LLM Wiki + 온톨로지 + Scoped RAG 데스크톱 앱(`mbta-wiki-gui`)과 Claude Code MCP 서버(`mbta-wiki`)가 한 세트로 동봉되어 있습니다.

| 플랫폼 | 설치판 (추천) | 포터블 (압축 해제 후 바로 실행) |
| --- | --- | --- |
| **Windows (x64)** | [MbtA-Wiki-Windows-x64-setup.exe](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Windows-x64-setup.exe) | [MbtA-Wiki-Windows-x64-portable.zip](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Windows-x64-portable.zip) |
| **Linux (Ubuntu 22.04+ x64)** | [MbtA-Wiki-Linux-amd64.deb](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Linux-amd64.deb) | [MbtA-Wiki-Linux-x86_64-portable.tar.gz](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Linux-x86_64-portable.tar.gz) |
| **Linux 인트라넷·구형 X11 GUI (glibc 2.28 · 브라우저/WebKit 불필요)** | — | [MbtA-Wiki-Linux-x86_64-egui-glibc228.tar.gz](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Linux-x86_64-egui-glibc228.tar.gz) *(순수 Rust X11 네이티브 GUI + CLI/MCP)* |
| **Linux 서버/헤드리스 (glibc·X11 불필요)** | — | [MbtA-Wiki-Linux-x86_64-static.tar.gz](https://github.com/mbt030809-debug/multi-agent/releases/download/wiki-desktop-latest/MbtA-Wiki-Linux-x86_64-static.tar.gz) *(musl 정적 바이너리 + 내장 웹 GUI)* |

- **구형 리눅스·서버 실행법 (`glibc` / `libwebkit2gtk` 불필요)**:
  ```bash
  tar -xzf MbtA-Wiki-Linux-x86_64-static.tar.gz
  ./mbta-wiki serve   # 브라우저에서 http://127.0.0.1:8766 접속 (원격 서버는 ssh -L 8766:127.0.0.1:8766)
  ```

- **전체 릴리즈 페이지**: [wiki-desktop-latest](https://github.com/mbt030809-debug/multi-agent/releases/tag/wiki-desktop-latest)
- **GUI ↔ CLI/MCP 자동 연계**:
  1. 앱 실행 후 **설정 탭**에서 Vault(`wiki/`, `raw/`) · 인덱스 DB(`wiki-index.db`) 경로를 저장하면 공유 설정(`~/.config/mbta-wiki/config.json`)에 기록되어 `mbta-wiki` CLI와 MCP 서버가 자동으로 같은 경로를 사용합니다.
  2. 설정 탭의 **Claude Code에 원클릭 등록** 버튼을 누르면 동봉된 `mbta-wiki` 바이너리가 Claude Code MCP(`mbta-wiki`)로 바로 등록됩니다.

## 주요 기능

### 멀티 AI 연결
- **API 연결**: Claude API, OpenAI(ChatGPT) API, Gemini API 직접 호출
- **숨은 웹뷰 원격 연결**: Claude, ChatGPT, Gemini, Claude Code 웹(`claude.ai/code`) 및 Remote 웹 세션을 세션별 독립 WebView로 연결해 네이티브 채팅 UI로 사용 (실시간 갱신, 작업 중 상태 표시, 모델·effort 전환, Claude Code 웹 기록 API 읽기)
- **로컬 브릿지 (`127.0.0.1:8765`, `scripts/mbta-bridge.py`)**: Termux의 Claude Code(`/claude`), Antigravity CLI(`/agy`), OpenCode(`/opencode`), 셸 명령 연동, 세션별 대화 이어가기(`--resume`), 슬래시 명령·스킬 목록(`/commands`), 사용량 조회(`/quota`), 앱 내 `브릿지 꺼짐` 알림에서 자동 시작·버전 갱신
- **Termux 리모트 (`claude remote-control` / `agy --remote-control`)**: 새 세션의 `이 폰에서 실행`으로 Termux에서 리모트 서버를 자동 기동하고, 끊긴 세션은 `재실행`으로 같은 폴더·대화에 다시 연결

### 세션 관리 & 멀티 에이전트
- **멀티 세션 & 화면 분할**: 탭 드래그 순서 변경, 단일/분할 화면, 프로젝트 단위 세션 관리
- **오케스트레이션**: 메인 에이전트가 서브 에이전트를 지휘·반복 실행 (`orch/Conductor.kt`)
- **세션 전달 (Handoff)**: 원래 대화를 유지한 채 열린 세션이나 새 세션으로 전문 또는 요약 전달. 받는 세션 화면에는 이전 대화를 말풍선 복사본으로 표시(AI 재전송 제외)하고 연쇄 전달 시 중첩 헤더를 정리
- **대기열 (Queue)**: AI 응답 중이거나 웹 질문 카드 대기 중 보낸 메시지를 대기열에 보관했다가 완료 후 자동 전송

### 대화 UI & 렌더링
- **선택지 패널 & 질문 카드**: 웹 질문 카드·선택지·권한 승인 요청을 입력창 위 패널로 표시(`✎ 기타` 선택 시에만 키보드 표시), 연결 끊김·답변 멈춤·질문·권한 알림을 `NoticeBar`로 통일
- **수식·A2UI·파일 카드**: LaTeX 수식 렌더링(`jlatexmath-android`), 다이어그램·흐름도·비교는 A2UI(`a2ui` 코드 블록 → Card/List/VegaChart 등 네이티브 화면), `file://` 링크 및 로컬 브릿지 생성 이미지·파일 카드 표시

### 안정성 & 진단
- **크래시 리포트**: JVM 예외로 앱이 종료되면 오류 기록을 저장해 다음 실행 시 오류 화면에 표시하고 다운로드 폴더에 `mbta-crash.txt`로 저장. CI 빌드 시 R8 `mapping.txt` 아티팩트를 함께 업로드

## 프로젝트 구조

상세한 모듈 역할과 계층 규칙은 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)에 정리되어 있습니다.

```text
ui → chat · orch → agent → web · network → model
```

- `app/src/main/java/com/mbta/app/`
  - `agent/`: AI 요청 단일 진입점(`AgentGateway.kt`), 앱 포트, 텍스트/진행 판정
  - `chat/`: 대기열·중지·재시도(`ChatRunner.kt`), 세션 전달(`HandoffRunner.kt`), 원격 대화 병합(`RemoteMerge.kt`)
  - `orch/`: 오케스트레이션 지휘 규칙(`Conductor.kt`, `ConductorProtocol.kt`)
  - `data/`: 세션 저장소(`SessionRepository.kt`)
  - `network/`: API·로컬 브릿지·Git 브릿지 클라이언트
  - `webview/`: 숨은 WebView 풀·자동화·텍스트 정리(`HeadlessWebBridge.kt` 등)
  - `model/`: 연결·모델·effort·세션 모델(`Connections.kt` 등)
  - `ui/`: Compose 화면(`MainScreen.kt`, `SessionPane.kt`, `NoticeBar.kt`, `MathText.kt` 등)
  - `service/`, `util/`: 백그라운드 서비스, Termux 리모트 실행(`TermuxRemote.kt`), 크래시 리포트(`CrashReport.kt`)
- `app/src/main/assets/`: 웹 사이트별 읽기/중지 스크립트(`web-sites.js`), Termux 실행 스크립트(`mbta-rc.sh`, `mbta-agy.sh`, `mbta-bridge.sh`)
- `scripts/mbta-bridge.py`: Termux 로컬 브릿지 서버 (`127.0.0.1:8765`)
- `tests/`: 주입 JS 모의 시험(`tests/injected-js/`) 및 계층 규칙 검사(`tests/architecture/`)

## 실행 · 빌드 · 테스트

### Termux 로컬 브릿지 & 리모트 준비
1. **로컬 브릿지 실행** (앱의 `브릿지 꺼짐` → `켜기`로도 자동 실행 가능):
   ```bash
   python3 ~/MbtA/scripts/mbta-bridge.py
   ```
2. **Termux 리모트 실행 권한** (`이 폰에서 실행` / `재실행` 사용 시 1회 설정):
   - `~/.termux/termux.properties`에 `allow-external-apps = true` 추가 후 `termux-reload-settings`
   - Android 앱 권한에서 MbtA의 Termux 명령 실행 권한 허용

### 테스트
```bash
# 웹 주입 스크립트 및 아키텍처 계층 규칙 검사
node --test tests/injected-js/*.test.js tests/architecture/*.test.js

# Android Kotlin 단위 테스트
gradle testDebugUnitTest
```

### APK 빌드 및 다운로드
- **로컬 빌드** (JDK 17, Gradle 8.10.2):
  ```bash
  gradle assembleRelease
  ```
- **GitHub Actions / Releases**: **Build MbtA APK** 워크플로우에서 `MbtA-release-apk`와 `MbtA-mapping` 아티팩트를 생성하며, `main` 브랜치 푸시 시 GitHub Releases에 `MbtA-v<versionName>.apk`가 자동 배포됩니다.

## 관련 문서
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): 코드 구조와 계층 규칙
- [docs/WORKLOG.md](docs/WORKLOG.md): 변경 이력 및 확인 상태
- [docs/AI_DISPLAY.md](docs/AI_DISPLAY.md): AI별 표시 차이 및 제약 정리
