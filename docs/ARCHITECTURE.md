# MbtA 구조와 역할

새 기능을 만들기 전에 이 표에서 담당 위치를 찾고, 이미 있으면 그곳을 확장합니다. 같은 역할을 다른 파일에 다시 만들지 않습니다.
역할이 옮겨지면 같은 커밋에서 이 표를 고칩니다.

경로 기준: `app/src/main/java/com/mbta/app/`

## 지금 담당 위치 → 옮겨갈 곳

| 역할 | 지금 | 목표 | 단계 |
|---|---|---|---|
| AI에게 보내고 답 받기 (일반·오케 메인·서브·비교) | `agent/AgentGateway.kt` — 모든 요청의 한 통로. 앱 연결은 `agent/AppAgentPorts.kt` | 유지 | 2 완료 |
| API·CLI 브리지 통신 | `network/AiApiClient.kt`, `network/GitBridgeClient.kt` | 유지 (메시지 전송은 `agent` 만 호출. 사용량·대화 목록·Git 은 화면이 아직 직접 호출) | 3 |
| 질문 카드 확인, CLI 진행 확인, 모델·effort 전환 | `agent/AgentGateway.kt` | 유지 | 2 완료 |
| 질문 표시·진행 줄·대화 주소 판정 (순수 함수) | `agent/WebText.kt` | 유지 | 2 완료 |
| 중단된 작업의 진행 표시 정리 | `chat/InterruptedMessages.kt` | 유지 | - |
| 일반 대화의 대기열·중지·재시도·알림 | `chat/ChatRunner.kt` (화면 연결은 `ui/MainScreen.kt` 의 `ChatEnv`) | 유지 | 3-2 완료 |
| 오케 지휘 규칙·반복 | `orch/Conductor.kt`, `orch/ConductorProtocol.kt` | 유지 | - |
| 오케를 앱에 연결 (서브 대화·상태) | `ui/MainScreen.kt` | `orch/OrchRunner` | 3 |
| 세션 전달 (요약 → 다른 세션에 전달, 원래 대화 유지) | `chat/HandoffRunner.kt`, `chat/HandoffText.kt`, 창은 새 세션 창 + `ui/TransferUi.kt` | 유지 | - |
| 웹·CLI 에서 다시 읽은 대화를 앱 대화에 반영 | `chat/RemoteMerge.kt`, 읽는 시점은 `ui/MainScreen.kt` | 유지 | - |
| wiki-connect (작업 노트 위키: 이력·`[[링크]]`·백링크·부분 검색·태그·마크다운 파일·색인·관련 노트·이웃 그래프) | 저장·검색·내보내기는 `scripts/mbta-bridge.py` (`record_knowledge`·`_index_note`·`_related`·`get_wiki_note`·`export_wiki_note`·`build_knowledge_mermaid`), 화면은 `ui/KnowledgeDialog.kt`, 통신은 `network/GitBridgeClient.kt`, 그래프 화면은 `ui/WikiGraphView.kt`(+ `assets/force-graph.min.js`), AI 가 필요할 때 조회하는 방법은 도구(Claude Code 는 브릿지 `--wiki-mcp` MCP 서버, API 3종은 `network/WikiTools.kt` + `AiApiClient` 도구 루프)와 표식(웹·agy: `chat/WikiLookup.kt`·`chat/ChatRunner.kt`(`startWikiLookup`)), 지휘 메인에 붙이는 곳은 `ui/MainScreen.kt`, 브리지 쪽은 `wiki_context`·`build_knowledge_graph` | 유지 | - |
| 작업 지식 'AI 심화 정리' 자동 실행 주기 (수동·작업 끝날 때마다·N시간마다) | `network/KnowledgeRefineScheduler.kt` (설정은 `data/AppPrefs.kt`, 화면은 `ui/SettingsScreen.kt`, 호출은 `ui/MainScreen.kt`) | 유지 | - |
| 세션 변경·저장 | `data/SessionRepository.kt` (화면은 이 저장소만 호출, 대입·저장 지점 이동 완료) | 유지 | 3-1 완료 |
| 웹 창 생성·휴면·확인 간격 | `webview/HeadlessWebBridge.kt`, `webview/IdleWebViewPolicy.kt` | `web/pool` | 4 |
| 웹 전송·답변 읽기 스크립트 | `webview/HeadlessWebBridge.kt` (`buildAutomationJs`) | `web/automation` + `assets/*.js` | 4 |
| AI 웹별 대화 읽기·작업 중 판정·중지 버튼 | `assets/web-sites.js` 한 곳 (보내는 중·다시 읽기·작업 표시·중지·새로고침 보류가 같이 씀). 간격·완료·합치기 같은 공통 규칙은 두지 않음 | 유지 | 4 일부 |
| 그 밖의 사이트별 선택자 (입력창·보내기 버튼, ChatGPT·Claude 채팅의 보내는 중 답 칸) | 전송 스크립트 `buildAutomationJs` | `assets/web-sites.js` | 4 |
| 웹 대화 불러오기·계정·사용량·질문 카드 | `webview/HeadlessWebBridge.kt` (Claude Code 웹 대화는 `CODE_LOG_JS` 가 기록 API 로 읽음) | `web/history`, `web/account`, `web/question` | 4 |
| 웹 글자 정리·추출 | `webview/WebTextCleaner.kt`, `HeadlessWebBridge.kt` 의 `ROW_TEXT_JS` (Claude·Claude Code 웹) | `web` | 4 |
| 연결·모델·effort 규칙 | `model/Connections.kt` | 유지 | - |
| 모델·effort 선택 화면 | `SessionPane`, `LandscapeSidebar`, `NewSessionDialog`, `SubAgentEditor` — **중복** | `ui/common/ModelPicker` | 5 |
| 대화 화면 배치 | `MainScreen` 의 `SessionPane(...)` 호출 5곳 — **중복** | `ui/common/PaneHost` | 5 |
| 새 리모트 세션의 폰 서버 켜기 (Termux `RUN_COMMAND`) | `util/TermuxRemote.kt`, 실행 스크립트 `assets/mbta-rc.sh`, 설정 화면 `ui/PhoneRemoteOption.kt` | 유지 | - |
| 웹의 작업 중 상태 표시 | 읽기 `HeadlessWebBridge` 의 `ACTIVITY_JS`, 표시 `ui/WebActivityBar.kt`, 상태 `ChatRunState.webActivityMap` | 유지 | - |
| 웹의 질문 카드 | 상태는 `ChatRunState.webQuestionMap` 하나 (대화 글에 저장하지 않음). 보내는 중에는 `agent/AgentGateway`, 그 밖에는 `ui/MainScreen.kt` 의 1초 확인이 읽음. 카드가 있으면 새 글은 `chat/ChatRunner` 가 대기열에 보관. 닫는 것은 사용자의 답·`건너뛰기`뿐 | 유지 | - |
| 입력창 위 알림 줄의 모양 (연결 끊김·답변 멈춤·질문·권한) | `ui/NoticeBar.kt` — 새 알림 줄도 이것을 씀 | 유지 | - |
| Antigravity(agy) 리모트 켜기·`재실행`·켜짐 확인 | `assets/mbta-agy.sh` (Claude Code 는 `mbta-rc.sh`), 호출은 `util/TermuxRemote.kt` | 유지 | - |
| 로컬 브릿지 켜기 (`브릿지 꺼짐` 줄의 `켜기`) | `assets/mbta-bridge.sh`, `ui/ReconnectBar.kt` 의 `BridgeBar` | 유지 | - |
| 끊긴 리모트 세션의 `재실행` (같은 폴더·대화로 다시 연결) | 끊김 확인·버튼 `ui/ReconnectBar.kt`, 실행은 `util/TermuxRemote.kt` + `assets/mbta-rc.sh --resume` | 유지 | - |
| 백그라운드 서비스·알림·업데이트 | `service/`, `util/` | 유지 | - |

## 의존 방향

`ui → chat·orch → agent → web·network → model`

- 아래 계층은 위 계층을 참조하지 않습니다.
- `ui` 는 전송·전환·진행 확인 함수를 직접 부르지 않고 `AgentGateway` 를 씁니다. `tests/architecture/` 가 CI에서 검사합니다.
- `model` 은 `data`·`network` 이하 어디도, `data`·`network`·`webview` 는 `agent`·`chat`·`orch`·`ui` 를 참조하지 않습니다(같은 시험이 검사). `InterruptedMessages` 는 `data` 가 쓰므로 `model` 에 있습니다.

## 웹 브리지 경계 정리 계획 (화면이 `HeadlessWebBridge` 를 직접 부르는 곳: 48 → 23)

현재 `ui`(주로 `MainScreen.kt`, `SessionPane.kt`)가 웹 브리지 메서드를 직접 부르는 곳을 `tests/architecture/boundaries.test.js` 가 23 이하로 묶어 늘지 않게 하고, 줄이면 숫자도 같이 낮춥니다. 단계마다 동작은 바꾸지 않고, 옮긴 단계에서 예전 호출을 지웁니다.

| 단계 | 대상 | 옮길 곳 |
|---|---|---|
| 1 (완료) | 읽기 전용 조회는 `model/WebQueries` 인터페이스(`HeadlessWebBridge.queries`)로 모음. 화면은 `headlessWebBridge.queries.x()` 로만 부름. `ExternalSessionItem` 도 `model` 로 옮김. 아래는 옮긴 목록: `currentUrl`, `fetchWebSessionMessages`, `refreshAndFetchSessions`, `readWebActivity`, `fetch*UsagePercent`, `fetchWebAccountName`, `listWebCommands`, `modelDisplayName`, `stalledSeconds`, `checkLoginStatus` | `model/WebQueries` (3단계에서 화면 인자 타입을 `WebQueries` + `WebHost` 로 바꿈) |
| 2 (완료) | 진행 중 요청 조작 5종(`cancelActiveRequest`, `insertWhileAnswering`, `answerWebQuestion`, `clickWebActionButton`, `attachFileToWebInputSuspend`)을 `WebPort` → `AgentGateway` 로 옮기고 화면 호출 7곳을 `gateway.*` 로 교체 | `AgentGateway` (화면은 `gateway` 를 거침) |
| 3 | 창 수명: `getOrCreateWebView`, `attachToHiddenHost`, `bindHiddenHost`, `releaseWebView`, `onWebViewDropped`, `setViewState`, `prewake`, `navigateIfNeeded`, `goBack`, `reload`, `flushCookies`, `restartStallClocks`, `setFastCheck`, `onNeedLogin` | `web/pool` 로 옮긴 뒤 화면은 `WebHost` 한 곳만 앎 (화면 쪽 `AndroidView` 연결은 남음) |
| 4 | 진단: `dumpDomDiagnostics`, `dumpSidebarDiagnostics`, `getLogsText` | `AgentGateway.diagnostics()` |

- 순서는 1 → 2 → 3 입니다. 4 는 아무 때나 해도 됩니다.
- `GitBridgeClient`·`AiApiClient` 를 화면이 직접 부르는 곳(위키·워크트리·모델 목록·사용량)은 전송 경로가 아니므로 이번 계획에서 제외하고, 단계 1~3 이 끝난 뒤 `ui` 용 얇은 창구를 따로 정합니다.
- 단계마다 가짜 `WebPort` 로 `AgentGatewayTest`·`ChatRunnerTest` 를 먼저 쓰고, 실기기에서 전송·중지·질문 카드·세션 불러오기를 확인합니다.

## 정리 규칙

- 정리 커밋은 동작을 바꾸지 않습니다. 버그 수정과 새 기능은 별도 커밋입니다.
- 새 경로로 옮기면 같은 단계에서 예전 코드를 지웁니다.

## 자동 검사

| 검사 | 위치 | 실행 |
|---|---|---|
| Kotlin 단위 테스트 | `app/src/test/` | CI `gradle testDebugUnitTest` |
| 주입 스크립트 모의 시험 | `tests/injected-js/` | `node --test tests/injected-js/*.test.js` |
| 계층 규칙 | `tests/architecture/` | `node --test tests/architecture/*.test.js` |

모의 시험은 실제 AI 웹 페이지의 변경을 잡지 못합니다. 웹 연결을 바꾸면 실기기에서도 확인합니다.
