# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

MbtA 는 여러 AI(Claude·ChatGPT·Gemini 웹, API, Termux CLI, Remote Control)를 한 화면의 세션으로 다루는 Android 앱입니다 (Kotlin, Jetpack Compose, 단일 모듈 `app/`). 주석·UI 문구·테스트 이름·커밋 메시지는 한국어로 씁니다.

## 명령

```bash
# JS 시험 (Termux 에서 바로 실행됨): 주입 스크립트 모의 시험 + 계층 규칙
node --test tests/injected-js/*.test.js tests/architecture/*.test.js
node --test tests/injected-js/delivery.test.js                      # 파일 하나
node --test --test-name-pattern='<이름>' tests/injected-js/*.test.js  # 시험 하나
```

Kotlin 빌드와 단위 테스트는 CI 에서 합니다. Termux 에는 `gradle` 이 없고 저장소에 `gradlew` 도 없습니다. Gradle 이 있는 환경(JDK 17, Gradle 8.10.2)에서는 다음과 같습니다. 별도 lint 설정은 없습니다.

```bash
gradle testDebugUnitTest
gradle testDebugUnitTest --tests 'com.mbta.app.orch.v2.OrchRuntimePhase3Test'
gradle assembleRelease
```

CI(`.github/workflows/build-apk.yml`)는 `main` 푸시와 수동 실행에서만 돕니다. PR 에서는 자동으로 돌지 않습니다.

```bash
gh workflow run build-apk.yml --ref <브랜치>     # JS 시험 → 단위 테스트 → 릴리즈 APK
gh run watch <run-id> --exit-status
gh run download <run-id> -n MbtA-release-apk -D _work/apk-<버전>
```

## 버전과 배포

- 버전은 `app/build.gradle.kts` 의 `versionCode`·`versionName` 입니다. 시험판은 `0.8.70-test38` 형식이고, 빌드마다 `versionCode` 를 올리며 커밋 제목 끝에 `, <versionName> (<versionCode>)` 를 붙입니다.
- `main` 에 푸시하면 CI 가 `v<versionName>` GitHub 릴리즈를 만듭니다. **같은 버전의 릴리즈가 있으면 APK 를 덮어씁니다.** 앱 내 업데이트(`util/AppUpdater.kt`, `VersionCompare.kt`)가 이 릴리즈를 읽으며, 숫자가 같으면 정식판을 `-test` 판보다 새 버전으로 봅니다.
- 릴리즈 APK 도 저장소의 `app/debug.keystore` 로 서명합니다. R8 축소가 켜져 있습니다(`app/proguard-rules.pro`).
- `README.md` 의 기능 설명은 예전 상태입니다. 현재 기준으로 삼지 마세요.

## 화면 변경

- 사용자가 시키지 않은 화면 변경(크기·배치·문구·색, AI 에게 주는 표시 관련 지시)은 하지 않습니다. 다른 문제를 고치다 필요해지면 바꿀 값을 "전 → 후" 로 보여 주고 먼저 묻습니다.
- 승인받은 변경에 값을 덧붙이지 않습니다. 덧붙일 것이 있으면 따로 묻습니다.
- 질문은 대화 안의 A2UI 카드로만 보입니다(`chat/LiveQuestion.kt`). 따로 뜨는 질문창은 없앴고 다시 만들지 않습니다. `tests/architecture/question-panel.test.js` 가 고정합니다.

## 작업 기록

[docs/WORKLOG.md](docs/WORKLOG.md) 에 현재 상태, 남은 일, 날짜별 기록이 있습니다. 작업을 시작할 때 읽고, 작업을 마치면 같은 커밋에서 갱신합니다. 인수인계 문서를 따로 만들지 않습니다. 폰에서 확인하지 않은 것은 확인했다고 적지 않습니다.

## 구조

**[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 가 역할별 담당 파일 표입니다.** 새 기능 전에 이 표에서 담당 위치를 찾아 확장하고, 역할을 옮기면 같은 커밋에서 표를 고칩니다. 정리(리팩터링) 커밋은 동작을 바꾸지 않으며, 옮긴 단계에서 예전 코드를 지웁니다. 표의 "목표" 열은 아직 없는 위치일 수 있습니다.

의존 방향은 `ui → chat·orch → agent → web·network → model` 이고, `tests/architecture/boundaries.test.js` 가 일부를 검사합니다. `ui` 는 AI 전송·모델 전환·진행 확인·`saveSessions` 를 직접 부르지 않고, `chat` 은 `android.*` 를 import 하지 않습니다.

메시지 한 건의 흐름:

1. `ui/MainScreen.kt` 가 `SessionRepository`, `ChatRunState`, `AgentGateway` 를 만들고 `ChatEnv` 를 구현합니다.
2. 일반 대화는 `chat/ChatRunner`(대기열·중지·재시도·알림), 폴더 메인 세션의 글은 `chat/v2/OrchV2Entry` → `orch/v2/OrchV2Engine`·`OrchRuntime` 이 처리합니다(규칙·라우터 분류 → 워커 실행 → 기계 게이트 → 직렬 머지 → 메인 보고).
3. 모든 AI 요청은 `AgentGateway.ask(AgentRequest)` 를 지납니다. 연결 종류에 따라 `WebPort`(숨은 WebView) 또는 `DirectPort`(API·CLI)로 갑니다. 실제 구현은 `agent/AppAgentPorts.kt` 이고, 단위 테스트는 이 인터페이스들(`WebPort`, `DirectPort`, `ChatEnv`, `SessionStorage`)을 가짜로 바꿔 씁니다.

상태에서 주의할 점:

- `ChatRunner` 는 화면을 다시 그릴 때마다 새로 만들어집니다. 전송 사이에 이어져야 하는 값은 `ChatRunState` 에 둡니다.
- `SessionRepository` 는 화면 수명(`remember`)입니다. 앱 수명으로 올리기 전에 클래스 주석의 중단 복구 문제를 먼저 해결해야 합니다. 상태 변경은 `update`/`updateSession`(저장함)과 `*Unsaved`(저장 안 함)를 구분합니다.
- 웹 창(WebView)의 키는 `webSessionKey(connId, sessionId)` = `연결ID#세션ID` 입니다. 화면 분할이 있으므로 동작 대상은 "선택된 세션"이 아니라 해당 창의 세션이어야 합니다.

### 웹 자동화 (`webview/HeadlessWebBridge.kt`)

숨은 WebView 에 JavaScript 를 주입해 전송, 답변 읽기, 모델·effort 전환, 목록 읽기를 합니다.

- JS 는 Kotlin raw string 안에 있고, `tests/injected-js/extract.js` 가 소스에서 정규식으로 꺼내 가짜 DOM 에서 실행합니다. 주입 스크립트의 함수·상수 이름을 바꾸거나 `$` 치환 변수를 새로 넣으면 `extract.js` 도 고쳐야 합니다.
- 모의 시험은 AI 사이트의 화면 변경을 잡지 못합니다. 웹 연결을 바꾸면 실기기에서도 확인합니다. 앱은 WebView 원격 디버깅을 켜 두므로 adb 연결 후 CDP 로 DOM 을 볼 수 있습니다.
- 사이트별 선택자가 전송 스크립트와 `fetchWebSessionMessages` 에 따로 있어, 선택자를 고칠 때는 양쪽을 확인합니다.

### CLI 실행

앱이 내장 터미널의 CLI 를 직접 실행합니다(`terminal/DirectCliClient.kt`, `CliPtyBridge.kt`). Termux 브리지 서버(`mbta-bridge.py`)는 삭제했습니다. 연결 설정의 `127.0.0.1:8765` 주소는 로컬 CLI 를 뜻하는 구분값입니다. 위키는 `scripts/mbta_wiki_cli.py` 를 앱 자산에 담아 python 으로 실행하며, 시험은 `python3 -m unittest discover -s tests/bridge` 입니다.

## 작업 폴더

`_work/`(git 제외)에는 내려받은 시험 APK 와 예전 세션의 임시 파일이 있습니다. 소스가 아닙니다.
