# MbtA 구조와 역할

새 기능을 만들기 전에 이 표에서 담당 위치를 찾고, 이미 있으면 그곳을 확장합니다. 같은 역할을 다른 파일에 다시 만들지 않습니다.
역할이 옮겨지면 같은 커밋에서 이 표를 고칩니다.

경로 기준: `app/src/main/java/com/mbta/app/`

## 지금 담당 위치 → 옮겨갈 곳

| 역할 | 지금 | 목표 | 단계 |
|---|---|---|---|
| AI에게 보내고 답 받기 (일반·오케 메인·서브·비교) | `agent/AgentGateway.kt` — 모든 요청의 한 통로. 앱 연결은 `agent/AppAgentPorts.kt` | 유지 | 2 완료 |
| API·CLI 브리지 통신 | `network/AiApiClient.kt`, `network/WorkspaceClient.kt` | 유지 (메시지 전송은 `agent` 만 호출. 사용량·대화 목록·Git 은 화면이 아직 직접 호출) | 3 |
| OpenCode 로컬 브릿지 | 브릿지 `/opencode`(`opencode run --format json`, 세션·모델·대화·목록), 앱 구분 `model/Connections.kt` 의 `bridgeKind()`/`autoDetectConnection`, 전송 `network/AiApiClient.kt` `sendRemoteControl`, 선택지 `ui/SettingsScreen.kt` | 유지 | - |
| 질문 카드 확인, CLI 진행 확인, 모델·effort 전환 | `agent/AgentGateway.kt` | 유지 | 2 완료 |
| 작업 중 시간·토큰, 끝난 답의 걸린 시간 | 재기 `agent/AgentGateway.kt` (`work`), 오케 합계 `orch/v2/OrchRuntime.kt` (`roundWork`), 글 만들기 `model/WorkStat.kt`, 1초마다 읽기 `ui/common/WorkMeter.kt` | 유지 | - |
| 사용 한도 초과 | 문구·리셋 시각 `model/FailureKind.kt`·`model/LimitReset.kt`, agy 한도 화면 `terminal/AgyQuota.kt`, 워커를 멈추고 알리기 `orch/v2/OrchRuntime.kt` (`stopOnLimit`) | 유지 | - |
| 질문 표시·진행 줄·대화 주소 판정 (순수 함수) | `agent/WebText.kt` | 유지 | 2 완료 |
| 중단된 작업의 진행 표시 정리 | `model/InterruptedMessages.kt` | 유지 | - |
| 컨텍스트 압축 (세션 하나·폴더 팀 전체·오케 종료 뒤 자동) | 실행 `chat/SessionCompactor.kt`, 판정·요약 글 `chat/ContextCompaction.kt`, 쉬는 세션의 실제 크기 `service/IdleContextSizes.kt`·`terminal/CliContextSize.kt` | 유지 | `CliContextSizeTest`, `ContextCompactionTest`, `SessionCompactorTest` |
| 세션의 역할과 이름을 대화 내용에 맞춰 정하기 | 판정·다듬기 `chat/SessionNaming.kt` 순수 함수, 부르는 때 `chat/ChatRunner.kt`(`maybeAutoAssignRole`, `nameUntitledSessions`), 제목 읽기 `terminal/ConversationTitles.kt`(CLI)·`WebQueries.pageTitle`(웹) | 유지 | `SessionNamingTest`, `ConversationTitlesTest`, `ChatRunnerTest` |
| 답이 오면 알림 문구·긴급도 판정 (일반 대화와 오케 v2 메인 답이 같이 씀) | `chat/AnswerNotice.kt` `answerNotice` (v2 연결은 `ui/MainScreen.kt` `orchV2Host.appendAssistant`·`noticeError`) | 유지 | - |
| 일반 대화의 대기열·중지·재시도·알림 | `chat/ChatRunner.kt` (화면 연결은 `ui/MainScreen.kt` 의 `ChatEnv`) | 유지 | 3-2 완료 |
| 빌드·커밋은 메인만 | 오케 v2 워커 요청에 `AgentRequest.noShip`(항상 켬) → `terminal/CliPtyBridge.kt` 가 Claude CLI 에 `--disallowedTools`(`NO_SHIP_TOOLS`)를, `noShipTextRule` 이 켜진 요청에만 규칙 글을 붙임(v2 는 JSON 출력이라 끔) | 유지 | - |
| 세션 AI 바꾸기 (머리줄 마크) | 창 `ui/FolderMainPickerDialog.kt` 재사용, 적용 `MainScreen` `changeSessionAi`(폴더 메인 AI 선택도 같이 씀). 웹·CLI 로 바꾸면 `AgentSession.carryTranscript` → 다음 전송에 `chat/HandoffText.kt` `carryBlock` 원문(일반 `ChatRunner`), 답을 받으면 끔 | 유지 | - |
| 상단 세션 목록 위치(선택된 카드 보이기·순서가 바뀌어도 자리 고정) | 순수 함수 `ui/TabScroll.kt`(`selectedNavKey`·`tabCardFullyVisible`·`scrollTargetForSelected`·`pinnedScrollAfterReorder`), 화면 연결 `MainScreen` 상단 줄(`LaunchedEffect`+`SideEffect`). 키에 세션 상태를 넣지 않음 | 유지 | - |
| 취소를 삼키지 않는 비동기 호출 감싸기 | `chat/SafeSuspend.kt` `suspendRunCatching`(`runCatching` 과 같되 CancellationException 은 다시 던짐). 오케·채팅의 설정·규칙·위키 호출에 씀 | 유지 | - |
| 앱을 켠 직후 여는 창(폴더 메인창 복원) | 순수 함수 `ui/FolderTabSync.kt` `startupFolderKey`(저장된 폴더 키나 저장된 선택(메인 자신)이 오케 메인이면 그 메인창, 아니면 세션 화면). 저장 `data/WorkspaceStore.kt` `loadActiveFolderKey`·`saveActiveFolderKey`, 화면 `MainScreen` 의 `activeFolderKey` 초기값과 저장 효과 | 유지 | - |
| 알림을 눌렀을 때 여는 창 | 순수 함수 `ui/FolderTabSync.kt` `notificationFolderKey`(폴더 메인 알림만 그 폴더 메인창, 그 밖은 그 세션, 버튼 답은 그 세션으로 보냄), 화면 `MainScreen.applyNotificationAction`. 다시 만들어진 화면은 예전 알림 인텐트를 다시 처리하지 않음(`MainActivity.onCreate`) | 유지 | - |
| 멈춤·중단 안내 문구 판정 | `model/InterruptedMessages.kt` `stoppedNotices`·`isStoppedNotice` | 유지 | - |
| 작업 중 표시(폴더 묶음) | 폴더 묶음 마크 `ui/SessionBadgeKind.kt` `folderGroupKinds`(작업 중이 있으면 새 결과 초록 안 올림), 묶음 입력에 메인 포함 `MainScreen` `FolderStatusBadge(… + 메인이 작업 중이면)`. 오케 폴더 탭은 `SessionStatusBadge.kt` `OrchFolderStatusBadge`, 보드 표시는 `ui/OrchV2BoardPanel.kt` | 유지 | - |
| 한도 초과 문구 판정·리셋 시각 | 판정 `model/FailureKind.kt`(`limitNoticeOf`·`LIMIT_WAIT`), 리셋 시각 해석 순수 함수 `model/LimitReset.kt` `limitResumeAt`(약어 시간대·요일·지난 시각 다음 날·여유 90초, 해석 못 하면 null). 자동 재개는 지금 없음 | 유지 | - |
| 상태 표시 용어표 | `docs/STATUS_TERMS.md` (세션 마크·흐름도·진행 문구·알림 줄의 모양·뜻·사용자가 할 일, 용어 통일 제안) | 유지 | - |
| 세션 마크 종류 판정 (진행·오류·질문·완료 새 결과·쉼) | 순수 함수 `ui/SessionBadgeKind.kt` `sessionBadgeKind` 를 세션 마크와 폴더 묶음 마크가 같이 씀. 끝난 답을 '새 결과'로 남길지는 `ChatEnv` 의 `isSessionInView`(그 세션을 보고 있고 앱이 켜져 있고 폴더 본문이 아님) | 유지 | - |
| 실패 종류 판정 | `model/FailureKind.kt` `classifyFailure`(사용자 조치 필요가 우선, 애매하면 사용자 조치). | 유지 | - |
| 폴더/오케 구분 (메인 있으면 오케) | 판정 `ui/FolderTabSync.kt` `isFolderOrch`, 아이콘·메인 없는 메인창 `ui/FolderMainPending.kt` | 유지 | - |
| 폴더 탭 펼침 ↔ 본문 세션 맞추기 (세션은 같은 폴더여도 합치지 않음. 오케 폴더는 메인창 카드만 따로 둠: `model/ProjectSession.kt` `groupSessionsByFolder`) | `ui/FolderTabSync.kt`(`folderBodyTarget`, `syncedExpandedFolder`, `visibleExpandedFolder`), 질문 바로가기 `ui/FolderMainPending.kt`, 화면 연결은 `ui/MainScreen.kt` 의 `showFolderBody`·`clickFolder` | 유지 | - |
| 세션 삭제 정리 | `ui/MainScreen.kt` `deleteSession` 이 실행 중이면 `ChatRunner.cancelSessionTask` 후 `ChatRunState.forgetSession`(작업 취소·세션별 상태 비움). 폴더 메인이면 v2 열린 작업도 `cancelAll` 한 뒤 `OrchV2Engine.forget` 이 취소가 끝나기를 기다려(`OrchRuntime.closeAndSettle`) `files/orch/<세션 id>` 를 지우고, `CliPtyBridge.forgetOrchSessions` 가 그 세션의 `orch2-…` 연결 기록을 지움(이름 전체가 맞는 것만). 앱 시작 때 옛 기록을 청소하지는 않음 | 유지 | - |
| 예상 밖 예외 | `ChatRunner`(일반 전송) 실행 코루틴이 취소는 다시 던지고 그 밖의 예외는 잡아 전송 중 표시를 풀고 `internalErrorText`(예외 종류 이름만, 메시지 미포함) 오류를 남김 | 유지 | - |
| 세션 전달 (요약 → 다른 세션에 전달, 원래 대화 유지) | `chat/HandoffRunner.kt`, `chat/HandoffText.kt`, 창은 새 세션 창 + `ui/TransferUi.kt` | 유지 | - |
| 웹·CLI 에서 다시 읽은 대화를 앱 대화에 반영 | `chat/RemoteMerge.kt`, 읽는 시점은 `ui/MainScreen.kt`(`pollSession`). CLI 기록 읽기는 `terminal/LocalWorkspaceOps.kt`, 주기 확인에서 바뀌지 않은 기록을 건너뛰는 판단은 `terminal/TranscriptPoll.kt` | 유지 | `RemoteMergeTest`, `TranscriptPollTest`, `idle-battery.test.js` |
| 답이 끝난 뒤 백그라운드 작업을 기다려 이어진 답을 알림 (앱이 뒤에 있어도) | 기다림 판단 `terminal/BackgroundFollow.kt`, Claude 작업 세기 `terminal/ClaudeBackground.kt`, 파일 신호와 시작·끝 `terminal/CliPtyBridge.kt`(`followBackground`), 대화 반영·알림 `ui/MainScreen.kt`(`showFollowUp`), 앱 살려 두기 `service/KeepAliveGate.kt` | 유지 | `BackgroundFollowTest`, `KeepAliveGateTest`, `keep-alive.test.js` |
| 가벼운 위키 (주제별 md, 사실마다 출처·시작일, 바뀐 사실은 종료일로 남김, `[[페이지]]` 연결·역링크. Claude CLI 호출에 MCP 도구로 항상 붙음, 기록 뒤 git 커밋·푸시) | `scripts/mbta_wiki_cli.py` 의 `wiki_record`·`wiki_search`·`wiki_read`·`wiki_page`·`wiki_git_sync`·`--wiki-mcp`·`/wiki/*` 경로, 폴더 `MbtA-Vault/wiki/`(`MBTA_WIKI` 로 바꿈) | 유지 | - |
| 위키 git 동기화와 두 기기 기록 합치기 (커밋·rebase·푸시, `log.md`·`index.md` 는 union 병합, 같은 페이지의 새 사실은 번호를 다시 붙임. 합칠 수 없으면 rebase 를 취소하고 로컬 커밋을 남김) | `scripts/mbta_wiki/gitsync.py`(동기화·시간 제한), `scripts/mbta_wiki/gitmerge.py`(사실 페이지 합치기) | 유지 | - |
| 도구 없는 AI 의 위키 읽기·쓰기 (`[[WIKI: 검색어]]`·`[[WIKI+ 페이지 \| 사실 \| 출처]]` 표식) | `chat/WikiLookup.kt`, `ChatRunner` 의 `handleWiki`·안내 글, `ChatEnv.wikiOn`·`wikiSearch`·`wikiRecord`, `WorkspaceClient.wiki*` | 유지 | `WikiLookupTest`, `ChatRunnerTest` |
| 위키 화면 (읽기 전용: 검색·목록·페이지·연결 이동) | `ui/WikiDialog.kt`, 설정 데이터 · 사용량 칸 | 유지 | - |
| 스케줄러 (예약 작업 저장·AlarmManager 알람·백그라운드 실행·관리 화면) | 모델 `model/ScheduledTask.kt`, 저장 `data/ScheduleStore.kt`, 실행 `service/TaskScheduler.kt`·`TaskAlarmReceiver.kt`·`AgentKeepAliveService.kt`, 화면 `ui/SchedulerDialog.kt`(설정 자주 쓰는 도구) | 유지 | `ScheduleCalculatorTest` |
| 훅 관리 (Claude `settings.json`·Antigravity `hooks.json` 조회·편집·활성 전환) | 모델 `model/HookConfig.kt`, 입출력 `terminal/LocalHooksOps.kt`, 브리지 `network/WorkspaceClient.kt`, 화면 `ui/HooksDialog.kt`(설정 자주 쓰는 도구) | 유지 | `LocalHooksOpsTest` |
| 세션 변경·저장 | `data/SessionRepository.kt` (화면은 이 저장소만 호출, 대입·저장 지점 이동 완료) | 유지 | 3-1 완료 |
| 웹 창 생성·휴면·확인 간격 | `webview/HeadlessWebBridge.kt`, `webview/IdleWebViewPolicy.kt` | `web/pool` | 4 |
| 웹 전송의 네이티브 시간 제한(확인 60초, 무응답 5분)과 페이지 상태 확인 | `webview/SendWatchdog.kt`(판정), `HeadlessWebBridge.kt`(감시 실행), `WebScripts.kt` 의 `__mbtaStep` | 유지 | - |
| 웹 전송·답변 읽기 스크립트 | `webview/WebScripts.kt` (`buildAutomationJs`, `buildInsertJs`, 주입 상수) + `assets/web-sites.js` | 유지 | 4 일부 완료 |
| AI 웹별 대화 읽기·작업 중 판정·중지 버튼 | `assets/web-sites.js` 한 곳 (보내는 중·다시 읽기·작업 표시·중지·새로고침 보류가 같이 씀). 간격·완료·합치기 같은 공통 규칙은 두지 않음 | 유지 | 4 일부 |
| 그 밖의 사이트별 선택자 (입력창·보내기 버튼, ChatGPT·Claude 채팅의 보내는 중 답 칸) | 전송 스크립트 `buildAutomationJs` | `assets/web-sites.js` | 4 |
| 웹 대화 불러오기·계정·사용량·질문 카드 | `webview/WebHistoryQueries.kt`(대화·세션 목록·사이드바 진단), `webview/WebAccountUsage.kt`(사용량 3종·계정명·로그인), `webview/WebQuestionActions.kt`(질문 카드·동작 버튼) | 유지 | 4 완료 |
| 웹 글자 정리·추출 | `webview/WebTextCleaner.kt`, `HeadlessWebBridge.kt` 의 `ROW_TEXT_JS` (Claude·Claude Code 웹) | `web` | 4 |
| 웹 답의 이미지·미디어 표현 규칙 (web-media-v1: 이미지 `![alt](ref)`, 영상·음성 `[▶ 제목](url)`, 아티팩트·위젯 `[🧩 …](url)`, 못 옮긴 것 `[⚠️ …](url)`) | `model/WebMedia.kt` 순수 함수. `webview`·`network` 는 `chat` 을 import 할 수 없어 공용 규칙을 `model` 에 둠. 꺼내기 `webview/WebScripts.kt`, 다시 읽기 `webview/WebHistoryQueries.kt`, 보관 `network/WebMediaStore.kt`(`files/web_media`), 표시 `chat/Markdown.kt`·`ui/MarkdownText.kt`·`ui/InlineImage.kt`·`ui/A2UiBlock.kt` | 유지 | `WebMediaTest`, `WebMediaStoreTest`, `web-media.test.js` |
| AI 답의 파일 카드 (기기 파일은 [열기], 링크는 [다운로드] 뒤 [열기]) | 카드 `ui/SessionPane.kt` `FileRefCard`, 저장·열기 주소 `network/FileDownloader.kt`, 열어도 되는 파일 `network/LocalFileRules.kt`, 받은 기록 `network/SavedDownloads.kt`(`mbta_downloads`) | 유지 | `LocalFileRulesTest`, `SavedDownloadsTest` |
| A2UI 카드의 질문 여러 개 (모두 고른 뒤 [보내기] 로 한 번에 보냄) | 질문 구분·고르기·보낼 글 `chat/A2UiQuestions.kt` 순수 함수, 표시 `ui/A2UiBlock.kt` | 유지 | `A2UiQuestionsTest` |
| 대화 글의 줄 간격·자간 | 계산 `model/TextSpacing.kt` 순수 함수, 저장 `data/AppPrefs.kt`(`chatSpacingFlow`), 입히기 `ui/ChatSpacing.kt` → `ui/MarkdownText.kt`·`ui/SessionPane.kt`, 설정 `ui/SettingsScreen.kt` | 유지 | `TextSpacingTest` |
| A2UI 함수·입력 검사·날짜 (공식 v1.0 기본 목록) | 계산 `chat/A2UiFunctions.kt`·`chat/A2UiDates.kt` 순수 함수, 읽기 `chat/A2UiParser.kt`, 표시 `ui/A2UiBlock.kt`·`ui/A2UiInputs.kt`·`ui/A2UiIcons.kt` | 유지 | `A2UiFunctionsTest` |
| A2UI 공식 업데이트 확인 (매주 예약 작업이 부름) | `scripts/a2ui_watch.py`, 기준 `docs/a2ui-baseline.json` | 유지 | `tests/bridge/test_a2ui_watch.py` |
| HTML·SVG 코드 블록 미리보기 (앱 안의 격리 WebView, `file://` 막음) | 창 `ui/HtmlPreviewDialog.kt`, 여는 곳 `ui/SessionPane.kt`, 판정·감싸기 `model/WebMedia.kt` `isPreviewableHtml`·`wrapHtmlForPreview` | 유지 | - |
| 연결·모델·effort 규칙 | `model/Connections.kt` | 유지 | - |
| 모델·effort 선택 화면 | `ui/common/ModelPicker.kt` (`SessionPane`·`LandscapeSidebar` 공통화, `NewSessionDialog.kt` 분리) | 유지 | 5 일부 완료 |
| 내장 네이티브 터미널 (`applicationId=com.termux`, `targetSdk=28`, 공식 bootstrap 자동 설치, 멀티 탭, `/sdcard` 접근, 파일·사진 첨부) | `terminal/TerminalBootstrap.kt`, `terminal/TerminalManager.kt`(세션·클립보드·`.mbta-uploads` 파일 첨부), 화면 `ui/TerminalScreen.kt` (상단바·사이드바 `>_` 버튼, 하단 키 바 맨 왼쪽 파일첨부 버튼) | 유지 | `TerminalManagerTest` |
| 브릿지 없는 직접 CLI 실행 (Claude Code · OpenCode · Antigravity · Bash) | `terminal/DirectCliClient.kt`, `terminal/AgyStreamParser.kt`(`agy` 인터랙티브 인자·모델 정규화·`transcript.jsonl` 파싱·프롬프트 매칭), 연결 `network/AiApiClient.kt`·`WorkspaceClient.kt`·`ui/TerminalScreen.kt` 원클릭 설치/실행 바 | 유지 | `DirectCliClientTest`, `AgyStreamParserTest` |
| CLI 대화 PTY·이어가기, Claude·Antigravity 대화 기록(`.jsonl`) 읽기, 화면 메뉴 판독 | `terminal/CliPtyBridge.kt`, `ClaudeTranscript.kt`, `AgyStreamParser.kt`, `CliTuiParser.kt`. 턴을 지켜보는 동안에는 `TranscriptTail.kt` 가 새로 붙은 줄만 읽고(앞부분이 바뀌면 처음부터), `TurnWait.kt` 가 화면 해석 재사용(`ScreenWatch`)과 시간에 달린 판정을 맡음 | 유지 | `ClaudeTranscriptTest`, `AgyStreamParserTest`, `CliTuiParserTest`, `TranscriptTailTest`(기준 `FullParse`), `TurnWaitTest`, `turn-watch.test.js` |
| 웹의 작업 중 상태 표시 | 읽기 `HeadlessWebBridge` 의 `ACTIVITY_JS`, 표시 `ui/WebActivityBar.kt`, 상태 `ChatRunState.webActivityMap` | 유지 | - |
| 웹의 질문 카드 | 상태는 `ChatRunState.webQuestionMap` 하나 (대화 글에 저장하지 않음). 보내는 중에는 `agent/AgentGateway`, 그 밖에는 `ui/MainScreen.kt` 의 1초 확인이 읽음. 카드가 있으면 새 글은 `chat/ChatRunner` 가 대기열에 보관. 닫는 것은 사용자의 답·`건너뛰기`뿐. 보이는 것은 아래 줄 | 유지 | - |
| 답을 기다리는 질문을 대화 안에 보이기 (웹·CLI 의 질문, 권한 확인) | 판정·A2UI 카드·답 꺼내기 `chat/LiveQuestion.kt` 순수 함수, 질문 읽기 `chat/QuickReplies.kt`, 대화 맨 아래에 그리고 답을 전함 `ui/SessionPane.kt`(`live_question`), 연결 `ui/A2UiBlock.kt`(`A2UiLive`). 답에 실린 <<ASK>>·A2UI 질문은 그 말풍선 안의 카드로 답함. 따로 뜨는 질문창은 없음 | 유지 | `LiveQuestionTest`, `question-panel.test.js` |
| 입력창 위 알림 줄의 모양 (연결 끊김·답변 멈춤·질문·권한) | `ui/NoticeBar.kt` — 새 알림 줄도 이것을 씀 | 유지 | - |
| 백그라운드 서비스·알림·업데이트 | `service/`(작업이 있는 동안 서비스와 wakelock 을 켜고 끄는 판단은 `KeepAliveGate.kt`, 실행은 `AgentKeepAliveService.kt`), `util/` | 유지 | `KeepAliveGateTest`, `KeepAliveStopTest`, `keep-alive.test.js` |
| 개발자 · adb 진단 (상태 덤프·사건 로그·시험 명령, 설정에서 켬, 기본 꺼짐) | `debug/` 패키지(진입 `DebugHook.install` 한 곳). 본 코드와 잇는 얇은 창구는 `util/AppEvents.kt`(사건 알림·최근 200줄 버퍼), `util/AppClock.kt`(시계 주입), `ui/AppProbe.kt`(화면이 내놓는 읽기·보고·동작 창구). 무-adb 앱 내 세션 간 보고·디버깅은 `debug/LocalIpcServer.kt`(127.0.0.1 Bearer 토큰 IPC, `~/.mbta/ipc.json` 0600) + `scripts/mbta_ctl.py`(`~/.local/bin/mbta-ctl`) + 설정 `ui/SessionDebugDialog.kt`. Termux adb 실행기 `scripts/adb_selftest.py`. 설명 `docs/ADB_TEST.md` | 유지 | - |
| 오케 v2 작업 상태·이벤트 기록·재생·행동 검사 (순수) | `model/orch2/TaskState.kt`, `OrchEvent.kt`, `Transition.kt`, `Replay.kt`, `ActionCheck.kt` | 유지 | S2 (화면 연결 없음) |
| 오케 v2 메시지 분류 규칙·배분 순서·보류 (순수) | `chat/v2/RouteRules.kt` | 유지 | S3 (화면 연결 없음) |
| 오케 v2 라우터 (호출·답 읽기·제한 시간) | `orch/v2/Router.kt`, `orch/v2/BridgeRouterBackend.kt` (브리지 `/claude`, haiku) | 유지 (백엔드만 바꿔 끼움) | S3 (화면 연결 없음) |
| 오케 v2 런타임 (한 폴더: 배분·워커 실행·메인 호출·재시도·재생 복구) | `orch/v2/OrchRuntime.kt` (저장은 `data/OrchStore.kt` 인터페이스) | 유지 | S4–S6 |
| 오케 v2 창구 인터페이스·공통 타입 (워커·메인·승인 실행 포트, TurnResult, 일시 지연 오류 판별) | `orch/v2/OrchPorts.kt` | 유지 | S4 |
| 오케 v2 명령 장부 (명령별 작업 연결, 결과 보고 보류 판정, 종합 안내 문구. 순수 함수) | `orch/v2/OrchLedger.kt`, 자료형 `model/orch2/OrchRequest.kt` (저장은 `TaskMeta` 의 메인 기록) | 유지 | - |
| 오케 v2 보드 읽기 (화면 스냅샷·상태 줄·진단 덤프, 상태를 바꾸지 않는 순수 함수) | `orch/v2/OrchBoardView.kt` | 유지 | S4 |
| 오케 v2 AI 지시문·프로토콜 (워커·메인·승인 실행자 시스템 지시, 워커 브리프·보고 읽기, 형식 오류 이유 안내, 메인 입력·교체 조건) | `orch/v2/WorkerProtocol.kt`, `orch/v2/MainProtocol.kt` | 유지 | S4–S5 |
| 오케 v2 엔진 (폴더 메인마다 런타임, AgentGateway 연결 창구, 승인된 단계 실행 `GatewayApprovedRunner`) | `orch/v2/OrchV2Engine.kt` | 유지 | S4 |
| 오케 v2 진입점 (인터페이스·화면 창구) | `chat/v2/OrchV2Entry.kt`, 분기 `chat/ChatRunner.kt` `send` 한 줄, `chat/ChatEnv.kt` `orchV2()`, 엔진 생성 `ui/MainScreen.kt` | 유지 | S4 |
| 오케 v2 저장소 (폴더별 events.jsonl·inbox·tasks·memory·chat·pending_main 못 보낸 메인 줄) | `data/OrchStore.kt` | 유지 | S4 |
| 오케 v2 2-Track·계약·레인·머지 순수 규칙 | `model/orch2/TrackPolicy.kt`(FAST/FULL 기계 판정), `ContractRegistry.kt`(계약 해시·변경 요청 횟수), `LaneScheduler.kt`(파일·공유 자원 충돌 시 직렬), `MergeQueueState.kt` | 유지 | Phase 1 |
| 오케 v2 기계 게이트·직렬 머지 | `orch/v2/MechanicalGate.kt`(`/git/diff-names` 로 scope 이탈 검사, `.mbta/` 등 로컬 경로 제외, 형제 레인 scope 제외), `orch/v2/SerialMergeRunner.kt`(rebase → 통합 테스트 → merge, 충돌 시 원 워커 반려) | 유지 | Phase 2·4 |
| 오케 v2 화면 (상단 보드·상세 시트) | `ui/OrchV2BoardPanel.kt`(좌우 분할 컴팩트 보드), 스냅샷 DTO `chat/v2/OrchV2Entry.kt`(`OrchV2BoardSnapshot`), 연결 `ui/MainScreen.kt` `orchV2Host` | 유지 | - |
| 오케 v2 워커 모델 (트랙·역할별, 기본은 폴더 메인 따름) | `data/AppPrefs.kt` `ORCH_V2_SLOT_*`, 해석 `MainScreen` `orchV2Host.resolveWorkerConnection`, 설정 `ui/SettingsScreen.kt` | 유지 | - |

## 의존 방향

`ui → chat·orch → agent → web·network → model`

- 아래 계층은 위 계층을 참조하지 않습니다.
- `ui` 는 전송·전환·진행 확인 함수를 직접 부르지 않고 `AgentGateway` 를 씁니다. `tests/architecture/` 가 CI에서 검사합니다.
- `model` 은 `data`·`network` 이하 어디도, `data`·`network`·`webview` 는 `agent`·`chat`·`orch`·`ui` 를 참조하지 않습니다(같은 시험이 검사). `InterruptedMessages` 는 `data` 가 쓰므로 `model` 에 있습니다.

## 웹 브리지 경계 정리 계획 (화면이 `HeadlessWebBridge` 를 직접 부르는 곳: 48 → 0, 완료)

화면(`ui`)은 `HeadlessWebBridge` 메서드를 직접 부르지 않고 `WebQueries`(읽기 조회), `WebHost`(창 수명·표시), `AgentGateway`(전송·조작·진단)만 사용합니다. `tests/architecture/boundaries.test.js` 가 직접 호출 0곳을 강제합니다.

| 단계 | 대상 | 옮길 곳 |
|---|---|---|
| 1 (완료) | 읽기 전용 조회는 `model/WebQueries` 인터페이스(`HeadlessWebBridge.queries`)로 모음. `ExternalSessionItem` 도 `model` 로 옮김. `fetchCodeSessionOffline` 포함 | `model/WebQueries` |
| 2 (완료) | 진행 중 요청 조작(`cancelActiveRequest`, `insertWhileAnswering`, `answerWebQuestion`, `skipWebQuestion`, `clickWebActionButton`, `attachFileToWebInputSuspend`)을 `WebPort` → `AgentGateway` 로 옮김 | `AgentGateway` |
| 3 (완료) | 창 수명 14종(`getOrCreateWebView`, `attachToHiddenHost`, `bindHiddenHost`, `releaseWebView`, `onWebViewDropped`, `setViewState`, `prewake`, `navigateIfNeeded`, `goBack`, `reload`, `flushCookies`, `restartStallClocks`, `setFastCheck`, `onNeedLogin`)을 `webview/WebHost` 인터페이스로 분리하고 하위 화면 인자에서 `HeadlessWebBridge` 제거 | `webview/WebHost` |
| 4 (완료) | 진단 3종(`dumpDomDiagnostics`, `dumpSidebarDiagnostics`, `getLogsText`)을 `WebDiagnostics` 인터페이스로 묶고 `AgentGateway.diagnostics()` 로 노출 | `AgentGateway.diagnostics()` |

- 순서는 1 → 2 → 3 입니다. 4 는 아무 때나 해도 됩니다.
- `WorkspaceClient`·`AiApiClient` 를 화면이 직접 부르는 곳(워크트리·모델 목록·사용량)은 전송 경로가 아니므로 이번 계획에서 제외하고, 단계 1~3 이 끝난 뒤 `ui` 용 얇은 창구를 따로 정합니다.
- 단계마다 가짜 `WebPort` 로 `AgentGatewayTest`·`ChatRunnerTest` 를 먼저 쓰고, 실기기에서 전송·중지·질문 카드·세션 불러오기를 확인합니다.

## 정리 규칙

- 정리 커밋은 동작을 바꾸지 않습니다. 버그 수정과 새 기능은 별도 커밋입니다.
- 새 경로로 옮기면 같은 단계에서 예전 코드를 지웁니다.

## 자동 검사

| 검사 | 위치 | 실행 |
|---|---|---|
| Kotlin 단위 테스트 | `app/src/test/` | CI `gradle testDebugUnitTest` |
| 주입 스크립트 모의 시험 | `tests/injected-js/` | `node --test tests/injected-js/*.test.js` |
| 계층 규칙 (debug 패키지 격리 포함) | `tests/architecture/` | `node --test tests/architecture/*.test.js` |
| adb 실행기 비교 로직 | `tests/selftest/` | `python3 -m unittest discover -s tests/selftest` |

모의 시험은 실제 AI 웹 페이지의 변경을 잡지 못합니다. 웹 연결을 바꾸면 실기기에서도 확인합니다.
