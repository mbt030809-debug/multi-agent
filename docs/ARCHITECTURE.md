# MbtA 구조와 역할

새 기능을 만들기 전에 이 표에서 담당 위치를 찾고, 이미 있으면 그곳을 확장합니다. 같은 역할을 다른 파일에 다시 만들지 않습니다.
역할이 옮겨지면 같은 커밋에서 이 표를 고칩니다.

경로 기준: `app/src/main/java/com/mbta/app/`

## 지금 담당 위치 → 옮겨갈 곳

| 역할 | 지금 | 목표 | 단계 |
|---|---|---|---|
| AI에게 보내고 답 받기 (일반·오케 메인·서브·비교) | `agent/AgentGateway.kt` — 모든 요청의 한 통로. 앱 연결은 `agent/AppAgentPorts.kt` | 유지 | 2 완료 |
| API·CLI 브리지 통신 | `network/AiApiClient.kt`, `network/GitBridgeClient.kt` | 유지 (메시지 전송은 `agent` 만 호출. 사용량·대화 목록·Git 은 화면이 아직 직접 호출) | 3 |
| OpenCode 로컬 브릿지 | 브릿지 `/opencode`(`opencode run --format json`, 세션·모델·대화·목록), 앱 구분 `model/Connections.kt` 의 `bridgeKind()`/`autoDetectConnection`, 전송 `network/AiApiClient.kt` `sendRemoteControl`, 선택지 `ui/SettingsScreen.kt` | 유지 | - |
| 질문 카드 확인, CLI 진행 확인, 모델·effort 전환 | `agent/AgentGateway.kt` | 유지 | 2 완료 |
| 질문 표시·진행 줄·대화 주소 판정 (순수 함수) | `agent/WebText.kt` | 유지 | 2 완료 |
| 중단된 작업의 진행 표시 정리 | `model/InterruptedMessages.kt` | 유지 | - |
| 컨텍스트 압축 (세션 하나·폴더 팀 전체·오케 종료 뒤 자동) | 실행 `chat/SessionCompactor.kt`, 판정·요약 글 `chat/ContextCompaction.kt` | 유지 | - |
| 일반 대화의 대기열·중지·재시도·알림 | `chat/ChatRunner.kt` (화면 연결은 `ui/MainScreen.kt` 의 `ChatEnv`) | 유지 | 3-2 완료 |
| 오케를 앱에 연결 | `orch/OrchEnv.kt` (구현은 `ui/MainScreen.kt` 의 `orchEnv`) | 유지 | - |
| 폴더 오케 (배분·동시 실행·취합) | `orch/FolderOrchestrator.kt` (화면 연결은 `ui/MainScreen.kt`) | 유지 | - |
| 오케 라운드 반복 | `FolderOrchestrator.run(round, presetPlan)`: 취합 답이 배분 JSON 이면(`planHasAssignments`) 다음 라운드 자동 실행(최대 `MAX_ROUNDS`=5). 질문 대기 서브·대기열이 있으면 멈춤. 서브가 `<<ASK>>` 질문으로 멈추면 그 라운드 취합을 미루고 끝난 결과를 `ChatRunState.deferredRounds`(`DeferredRound`, 메인 한 개에 라운드별로 여러 개)에 보관. 새 지시가 와도 보관분·흐름도의 질문 대기는 지우지 않고 독립 라운드로 실행하며, 질문 대기 서브에 새 일을 주면 예전 보관분에서 그 서브는 `SUPERSEDED_RESULT`(대체됨)로 정리해 따로 취합(`supersedeDeferred`, 메인이 바쁘면 그 라운드가 끝날 때 `resumeReadyDeferred`), 대기 서브가 모두 답해 끝나면(`MainScreen.trackSubAnswer` → `settleDeferred`) 보관분과 합쳐 `subAnsweredNote(merged)` 로 메인이 한 번 취합(`run` 의 `carried`). 한 라운드의 서브가 모두 실패하면 다음 배분 없이 원인 보고만. 보관분이 없을 때 질문 답을 받은 서브가 완료·막힘·실패로 끝나면 `subAnsweredNote` 를 `FolderOrchestrator.handSubResultToMain` 이 메인 큐에 넣고 메인이 쉬고 진행·질문 대기 서브가 없을 때 보냄(아니면 라운드 끝이나 다음 서브 끝에 차례로) | 유지 | - |
| 배분 형식 오류·서브 재시도·판정 | `FolderOrchestrator.run`: 배분 JSON 을 못 읽으면(`planFormatError`) 또는 배분 대상이 하나도 맞지 않으면 최대 `MAX_PLAN_REWRITES`=2 번 다시 요청. 웹이 아닌 서브가 빈 답+오류면 1번 재시도. 서브 지시 끝에 `SUB_VERDICT_RULE`, 답의 `subVerdict` 가 막힘·실패면 오류 표시. API 서브는 `fetchGlobalRules` 를 `systemPrompt` 로 받음 | 유지 | - |
| 빌드·커밋은 메인만 | 서브 요청에 `AgentRequest.noShip`(폴더 오케 워커는 항상, 일반 대화는 `model.isOrchSub`) → `AiApiClient` 가 `no_ship` 을 보냄 → `scripts/mbta-bridge.py` 가 Claude CLI 에 `--disallowedTools`(`NO_SHIP_TOOLS`)와 규칙 글(`NO_SHIP_RULE`)을, agy·OpenCode 에는 규칙 글만 붙임 | 유지 | - |
| 흐름도 단계의 담당 표시 (회사 마크) | 순수 함수 `ui/FlowLayout.kt` `flowOwner`(담당 서브의 연결, 없어진 세션은 `Closed`), 그림 `ui/FlowChartPanel.kt` `FlowNode`(`ProviderMarkIcon`). 폴더 서브 → 연결 표는 `MainScreen` `FolderFlow` | 유지 | - |
| 세션 AI 바꾸기 (머리줄 마크) | 창 `ui/FolderMainPickerDialog.kt` 재사용, 적용 `MainScreen` `changeSessionAi`(폴더 메인 AI 선택도 같이 씀). 웹·CLI 로 바꾸면 `AgentSession.carryTranscript` → 다음 전송에 `chat/HandoffText.kt` `carryBlock` 원문(일반 `ChatRunner`, 오케 메인·서브 `FolderOrchestrator`), 답을 받으면 끔 | 유지 | - |
| 오케 서브 화면 입력 잠금·서브 커밋 금지 판정 | 순수 함수 `model/OrchMigration.kt` `isOrchMain`·`isOrchSub` 하나를 입력 잠금(`SessionPane(chatLocked)`·`MainScreen`)과 `noShip`(`ChatRunner`)과 화면 `isFolderOrch` 가 같이 씀. 메인 AI 를 고르지 않은 폴더는 일반 폴더 | 유지 | - |
| 상단 세션 목록 위치(선택된 카드 보이기·순서가 바뀌어도 자리 고정) | 순수 함수 `ui/TabScroll.kt`(`selectedNavKey`·`tabCardFullyVisible`·`scrollTargetForSelected`·`pinnedScrollAfterReorder`), 화면 연결 `MainScreen` 상단 줄(`LaunchedEffect`+`SideEffect`). 키에 세션 상태를 넣지 않음 | 유지 | - |
| 서브 [결과] 줄의 뜻·한도 초과 표시 | `FolderOrchestrator.VERDICT_MEANING`(서브 지시 `SUB_VERDICT_RULE`)과 `scripts/mbta-bridge.py` `NO_SHIP_RULE` 이 같은 문장(`tests/bridge/test_no_ship_rule.py` 가 확인), 한도 초과 판정 `model/FailureKind.kt` `LIMIT_WAIT`·`limitResetOf`, 글 `limitNotice`·`limitSourceOf`(카드 항목 `limit`=⏳) | 유지 | - |
| 폴더 메인의 배분 JSON 답을 사용자에게 보일 글로 | 순수 함수 `chat/MainReplyText.kt` `readablePlanReply`·`mainReplyForDisplay`(직접 답 → summary, JSON 원문은 안 보임). 쓰는 곳: `FolderOrchestrator.run`(계획 단계 대안·취합 보고), `ChatRunner.reattach`(`folderMainReattachText`). 웹·CLI 기록 맞추기(`RemoteMerge.appliesTo`)는 폴더 메인에 적용하지 않음 | 유지 | - |
| 취소를 삼키지 않는 비동기 호출 감싸기 | `chat/SafeSuspend.kt` `suspendRunCatching`(`runCatching` 과 같되 CancellationException 은 다시 던짐). 오케·채팅의 설정·규칙·위키 호출에 씀 | 유지 | - |
| 앱을 켠 직후 여는 창(폴더 메인창 복원) | 순수 함수 `ui/FolderTabSync.kt` `startupFolderKey`(저장된 폴더 키가 오케면 그 메인창, 아니면 세션 화면에 실제로 보일 세션(저장된 선택, 없거나 안 보이면 첫 세션)이 오케 폴더의 메인·서브면 그 메인창). 저장 `data/WorkspaceStore.kt` `loadActiveFolderKey`·`saveActiveFolderKey`, 화면 `MainScreen` 의 `activeFolderKey` 초기값과 저장 효과 | 유지 | - |
| 알림을 눌렀을 때 여는 창 | 순수 함수 `ui/FolderTabSync.kt` `notificationFolderKey`(폴더 메인·오케 서브 알림은 그 폴더 메인창, 버튼 답은 그 세션으로 보냄), 화면 `MainScreen.applyNotificationAction`. 다시 만들어진 화면은 예전 알림 인텐트를 다시 처리하지 않음(`MainActivity.onCreate`) | 유지 | - |
| 멈춤·중단 안내 문구 판정 | `model/InterruptedMessages.kt` `stoppedNotices`·`isStoppedNotice`(재전송 판정 `FolderOrchestrator.restoredTaskStatus`·`retryVerdict` 가 같이 씀) | 유지 | - |
| 작업 중 표시(폴더 묶음·흐름도) | 폴더 묶음 마크 `ui/SessionBadgeKind.kt` `folderGroupKinds`(작업 중이 있으면 새 결과 초록 안 올림), 묶음 입력에 메인 포함 `MainScreen` `FolderStatusBadge(… + 메인이 작업 중이면)`. 흐름도 표시용 `model/FlowChart.kt` `withWorkingOwners`(지금 응답 중인 서브가 맡은 단계를 진행으로, 저장 기록은 그대로) | 유지 | - |
| 한도 초과 자동 재개 | 리셋 시각 해석 순수 함수 `model/LimitReset.kt` `limitResumeAt`(약어 시간대·요일·지난 시각 다음 날·여유 90초, 해석 못 하면 null). 서브는 흐름도 기록 `FlowTask.resumeAt`, 메인 계획·취합은 세션 `limitResumeAt·limitResumeText·limitResumeTries`. 점검은 `FolderOrchestrator.reconcileRunning` 이 부르는 `resumeLimited`(서브는 `retrySteps`(auto·limitResume) 경로, 메인은 원래 지시 재실행). 재개 횟수 `MAX_LIMIT_RESUMES`=3, 사용자 새 지시·정지 시 취소. 앱이 켜져 있을 때만 동작 | 유지 | - |
| 흐름도 낡은 실패 정리 | `model/FlowChart.kt` `FlowStep.status`(최신 실행이 모두 끝나면 앞선 실행 기록은 셈하지 않음)·`withoutSupersededFailures`·`tidiedSupersededFailures`(앱 시작 때 `SessionRepository.restore`, 토스트 `MainScreen`), 실패 뒤 끝난 답 확인 `orch/FolderOrchestrator.kt` `finishedAfterDispatch`(주기 점검 `tidyFinishedFailures`) | 유지 | - |
| 상태 표시 용어표 | `docs/STATUS_TERMS.md` (세션 마크·흐름도·진행 문구·알림 줄의 모양·뜻·사용자가 할 일, 용어 통일 제안) | 유지 | - |
| 세션 마크 종류 판정 (진행·오류·질문·완료 새 결과·쉼) | 순수 함수 `ui/SessionBadgeKind.kt` `sessionBadgeKind` 를 세션 마크와 폴더 묶음 마크가 같이 씀. 끝난 답을 '새 결과'로 남길지는 `ChatEnv`·`OrchEnv` 의 `isSessionInView`(그 세션을 보고 있고 앱이 켜져 있고 폴더 본문이 아님) | 유지 | - |
| 실패 단계 다시 보내기 | 터치(작은 보기·확대 창 `FlowChartPanel.tapStep`) → `FolderOrchestrator.retrySteps`. 보내기 전 `retryVerdict`: 단계에 기록된 실행(`FlowTask.runId`)의 배분 글(id `dispatchMessageId(runId, 서브)`)이 서브의 마지막 배분이고 그 뒤 일을 마치지 않았을 때만 같은 지시를 보냄(이미 끝났으면 단계를 완료로 고치고, 새 지시를 받았거나 판단할 수 없으면 이유만 알림). 메인이 일하는 중이거나 보낼 글 큐에 일이 있으면 끊지 않고 **기존 큐**(`queuedPrompts`) 뒤에 표식 글(`chat/RetryQueue.kt`)로 줄 섬(같은 단계 한 번만, 사용자의 새 글은 항상 그 앞, 순서가 오면 `run` 이 다시 검증하고 그 사이 새 지시를 받았거나 완료됐으면 뺌) | 유지 | - |
| 앱 재시작 뒤 이어받기 | `InterruptedMessages.keepRereadableRunning`(이어받는 서브의 '진행' 기록을 중단으로 안 바꿈, `SessionRepository.restore` 가 부름), 끝나면 `FolderOrchestrator.reconcileRunning`(`MainScreen` 이 4초마다 부름)이 서브의 마지막 글(`restoredTaskStatus`)로 단계 상태를 맞추고 메인에 결과를 넘겨 취합. 서브의 '배분된 작업을 실행 중' 줄도 재시작 때 닫힘(`progressStarts`) | 유지 | - |
| 응답 중인 서브를 기다렸다 보냄 | `FolderOrchestrator` 워커: 서브가 다른 일로 응답 중이면 끝날 때까지(`BUSY_WAIT_MS` 30분) 기다린 뒤 보내고 취합. 시간이 넘으면 예전처럼 `WORKER_BUSY` 로 건너뜀 | 유지 | - |
| 사용자 조치 없는 실패 자동 재시도 | 판정 `model/FailureKind.kt` `classifyFailure`(사용자 조치 필요가 우선, 애매하면 사용자 조치), 화면은 세션이 열렸다는 신호만(`MainScreen` → `FolderOrchestrator.onSessionOpened`), 대상 고르기 `autoRetryStepIds`, 단계당 한 번 표시 `FlowStep.autoRetried`, 연결 확인 `OrchEnv.isOnline` | 유지 | - |
| 한 단계 = 한 서브 | `FlowChart.assign`(단계 담당 1명으로 교체), 계획 단계에서 `stepOwners` 로 기존 담당에게 몰아줌, 흐름도 탭은 `flowStepOwner` 로 선택 창 없이 바로 이동 | 유지 | - |
| 세션 오케 → 폴더 오케 옮기기 | `model/OrchMigration.kt`(`migrateSessionOrch`, `subSessionFrom`), 앱 시작 시 `MainScreen` 에서 1회. 새 세션 창·세션 화면의 오케 버튼도 폴더 오케로 감. 예전 세션 오케 실행기(`OrchRunner`·`Conductor`)는 삭제됨 | 유지 | - |
| 서브 자동 생성 (메인 계획의 `newWorkers`) | 해석 `FolderOrchestrator.parseNewWorkers`, 지정 AI(`ai`) 찾기 `model/Connections.kt` `findConnectionByName`, AI·모델 선택 통로 `OrchEnv.pickNewWorkerModels`, 선택 창 `ui/FolderMainPickerDialog.kt` `WorkerModelPickerDialogs`(요청 줄 `MainScreen.workerPicks`) | 유지 | - |
| 폴더/오케 구분 (메인 있으면 오케) | 판정 `ui/FolderTabSync.kt` `isFolderOrch`, 아이콘·메인 없는 메인창 `ui/FolderMainPending.kt` | 유지 | - |
| 폴더 탭 펼침 ↔ 본문 세션 맞추기 (오케 폴더는 펼치지 않음, 서브는 흐름도에서 엶) | `ui/FolderTabSync.kt`(`folderBodyTarget`, `syncedExpandedFolder`, `visibleExpandedFolder`), 서브 화면 '← 메인'·질문 바로가기 `ui/FolderMainPending.kt`, 화면 연결은 `ui/MainScreen.kt` 의 `showFolderBody`·`clickFolder` | 유지 | - |
| 폴더 정지 범위 | `FolderOrchestrator.cancelFolder` → 순수 함수 `folderCancelTargets`(이번 오케 참여 서브 ∪ 흐름 차트에서 진행 중·질문 대기인 서브). 같은 폴더의 무관한 세션은 멈추지 않음. 이미 응답 중인 서브에는 배분하지 않고 메인 취합에 알림(`WORKER_BUSY`) | 유지 | - |
| 세션 삭제 정리 | `ui/MainScreen.kt` `deleteSession` 이 실행 중이면 `ChatRunner.cancelSessionTask` 후 `ChatRunState.forgetSession`(작업 취소·세션별 상태 비움) | 유지 | - |
| 예상 밖 예외 | `ChatRunner`(일반 전송)·`FolderOrchestrator.run` 실행 코루틴이 취소는 다시 던지고 그 밖의 예외는 잡아 전송 중 표시를 풀고 `internalErrorText`(예외 종류 이름만, 메시지 미포함) 오류를 남김 | 유지 | - |
| 프로젝트 흐름 차트 (폴더당 1개) | 데이터·상태·변경 규칙 `model/FlowChart.kt`, 메인 AI 안내·답 읽기 `orch/FlowPatchParser.kt`, 화면 `ui/FlowChartPanel.kt`(작은 보기[제목 1줄 + 담당 서브 마크 줄 노드. 확대 창은 같은 나무 배치를 원래 크기·제목 3줄·날짜 줄로 그림, 폭·높이 상한 160dp 안에 아래 한도 없이 배율로 줄여 맞춤, 스크롤 없음]·두 손가락 확대 창·차트·단계별 수정 날짜·흰 연결선), 손그림 방식 나무 배치(`flowTreeLayout`: 첫 갈래는 같은 줄, 나머지는 아래 빈 줄)·연결선 경로(`flowRoutes`: 선마다 틈 통로 배정, 노드에서 간격 유지, 다른 관계 선분 비공유)·노드 높이·맞춤 배율·날짜 서식 계산 `ui/FlowLayout.kt`, 저장은 폴더 메인 세션 | 유지 | - |
| 세션 전달 (요약 → 다른 세션에 전달, 원래 대화 유지) | `chat/HandoffRunner.kt`, `chat/HandoffText.kt`, 창은 새 세션 창 + `ui/TransferUi.kt` | 유지 | - |
| 웹·CLI 에서 다시 읽은 대화를 앱 대화에 반영 | `chat/RemoteMerge.kt`, 읽는 시점은 `ui/MainScreen.kt` | 유지 | - |
| 가벼운 위키 (주제별 md, 사실마다 출처·시작일, 바뀐 사실은 종료일로 남김, `[[페이지]]` 연결·역링크. Claude CLI 호출에 MCP 도구로 항상 붙음, 기록 뒤 git 커밋·푸시) | `scripts/mbta-bridge.py` 의 `wiki_record`·`wiki_search`·`wiki_read`·`wiki_page`·`wiki_git_sync`·`--wiki-mcp`·`/wiki/*` 경로, 폴더 `MbtA-Vault/wiki/`(`MBTA_WIKI` 로 바꿈) | 유지 | - |
| 도구 없는 AI 의 위키 읽기·쓰기 (`[[WIKI: 검색어]]`·`[[WIKI+ 페이지 \| 사실 \| 출처]]` 표식) | `chat/WikiLookup.kt`, `ChatRunner` 의 `handleWiki`·안내 글, `ChatEnv.wikiOn`·`wikiSearch`·`wikiRecord`, `GitBridgeClient.wiki*` | 유지 | `WikiLookupTest`, `ChatRunnerTest` |
| 위키 화면 (읽기 전용: 검색·목록·페이지·연결 이동) | `ui/WikiDialog.kt`, 설정 데이터 · 사용량 칸 | 유지 | - |
| 세션 변경·저장 | `data/SessionRepository.kt` (화면은 이 저장소만 호출, 대입·저장 지점 이동 완료) | 유지 | 3-1 완료 |
| 웹 창 생성·휴면·확인 간격 | `webview/HeadlessWebBridge.kt`, `webview/IdleWebViewPolicy.kt` | `web/pool` | 4 |
| 웹 전송·답변 읽기 스크립트 | `webview/WebScripts.kt` (`buildAutomationJs`, `buildInsertJs`, 주입 상수) + `assets/web-sites.js` | 유지 | 4 일부 완료 |
| AI 웹별 대화 읽기·작업 중 판정·중지 버튼 | `assets/web-sites.js` 한 곳 (보내는 중·다시 읽기·작업 표시·중지·새로고침 보류가 같이 씀). 간격·완료·합치기 같은 공통 규칙은 두지 않음 | 유지 | 4 일부 |
| 그 밖의 사이트별 선택자 (입력창·보내기 버튼, ChatGPT·Claude 채팅의 보내는 중 답 칸) | 전송 스크립트 `buildAutomationJs` | `assets/web-sites.js` | 4 |
| 웹 대화 불러오기·계정·사용량·질문 카드 | `webview/WebHistoryQueries.kt`(대화·세션 목록·사이드바 진단), `webview/WebAccountUsage.kt`(사용량 3종·계정명·로그인), `webview/WebQuestionActions.kt`(질문 카드·동작 버튼) | 유지 | 4 완료 |
| 웹 글자 정리·추출 | `webview/WebTextCleaner.kt`, `HeadlessWebBridge.kt` 의 `ROW_TEXT_JS` (Claude·Claude Code 웹) | `web` | 4 |
| 연결·모델·effort 규칙 | `model/Connections.kt` | 유지 | - |
| 모델·effort 선택 화면 | `ui/common/ModelPicker.kt` (`SessionPane`·`LandscapeSidebar` 공통화, `NewSessionDialog.kt` 분리) | 유지 | 5 일부 완료 |
| 대화 화면 배치 | `ui/common/PaneHost.kt` (`MainScreen` 의 `SessionPane` 5곳 중복 통합) | 유지 | 5 완료 |
| 새 리모트 세션의 폰 서버 켜기 (Termux `RUN_COMMAND`) | `util/TermuxRemote.kt`, 실행 스크립트 `assets/mbta-rc.sh`, 설정 화면 `ui/PhoneRemoteOption.kt` | 유지 | - |
| 웹의 작업 중 상태 표시 | 읽기 `HeadlessWebBridge` 의 `ACTIVITY_JS`, 표시 `ui/WebActivityBar.kt`, 상태 `ChatRunState.webActivityMap` | 유지 | - |
| 웹의 질문 카드 | 상태는 `ChatRunState.webQuestionMap` 하나 (대화 글에 저장하지 않음). 보내는 중에는 `agent/AgentGateway`, 그 밖에는 `ui/MainScreen.kt` 의 1초 확인이 읽음. 카드가 있으면 새 글은 `chat/ChatRunner` 가 대기열에 보관. 닫는 것은 사용자의 답·`건너뛰기`뿐 | 유지 | - |
| 폴더 하위 세션의 질문 | 웹 카드는 워커가 `FolderOrchestrator` 에서 `webQuestionMap` 에 올리고(보내기 전 남은 카드는 답할 때까지 대기), CLI·API `<<ASK>>` 는 흐름 차트 `FLOW_ASKING`. 어느 것을 폴더 메인창에 보일지는 `chat/WorkerQuestionPick.kt`(이번 오케 참여 서브·차트 질문 대기만 통과, 메인 자신의 질문이 있으면 그 뒤로 미룸. 웹 질문도 차트에 질문 대기로 표시. 답 속 질문 표식 읽기 `askJsonOf`), 메인창에는 바로가기(`SubQuestionBar`)만 보이고 답은 그 서브 화면에서 함(CLI 는 `MainScreen.trackSubAnswer` 가 흐름도 단계 상태를 맞춤).  |
| 입력창 위 알림 줄의 모양 (연결 끊김·답변 멈춤·질문·권한) | `ui/NoticeBar.kt` — 새 알림 줄도 이것을 씀 | 유지 | - |
| Antigravity(agy) 리모트 켜기·`재실행`·켜짐 확인 | `assets/mbta-agy.sh` (Claude Code 는 `mbta-rc.sh`), 호출은 `util/TermuxRemote.kt` | 유지 | - |
| 로컬 브릿지 켜기 (`브릿지 꺼짐` 줄의 `켜기`) | `assets/mbta-bridge.sh`, `ui/ReconnectBar.kt` 의 `BridgeBar` | 유지 | - |
| 브릿지 업데이트 (설정 Termux 브릿지 줄의 받기 버튼: 원격 main 받기·다시 켜기·실패 시 되돌림) | `assets/mbta-bridge.sh` 의 `update`, `util/TermuxRemote.updateBridge`, 원격 버전 `util/AppUpdater.fetchLatestBridgeVersion`, `ui/SettingsScreen.kt` | 유지 | `tests/bridge/test_restart_script.py` |
| 끊긴 리모트 세션의 `재실행` (같은 폴더·대화로 다시 연결) | 끊김 확인·버튼 `ui/ReconnectBar.kt`, 실행은 `util/TermuxRemote.kt` + `assets/mbta-rc.sh --resume` | 유지 | - |
| 백그라운드 서비스·알림·업데이트 | `service/`, `util/` | 유지 | - |
| 개발자 · adb 진단 (상태 덤프·사건 로그·시험 명령, 설정에서 켬, 기본 꺼짐) | `debug/` 패키지(진입 `DebugHook.install` 한 곳). 본 코드와 잇는 얇은 창구는 `util/AppEvents.kt`(사건 알림), `util/AppClock.kt`(시계 주입), `ui/AppProbe.kt`(화면이 내놓는 읽기·동작 창구). Termux 실행기 `scripts/adb_selftest.py`. 설명 `docs/ADB_TEST.md` | 유지 | - |
| 오케 v2 작업 상태·이벤트 기록·재생·행동 검사 (순수) | `model/orch2/TaskState.kt`, `OrchEvent.kt`, `Transition.kt`, `Replay.kt`, `ActionCheck.kt` | 유지 | S2 (화면 연결 없음) |
| 오케 v2 메시지 분류 규칙·배분 순서·보류 (순수) | `chat/v2/RouteRules.kt` | 유지 | S3 (화면 연결 없음) |
| 오케 v2 라우터 (호출·답 읽기·제한 시간) | `orch/v2/Router.kt`, `orch/v2/RouterProbe.kt`, `orch/v2/BridgeRouterBackend.kt` (브리지 `/claude`, haiku) | 유지 (백엔드만 바꿔 끼움) | S3 (화면 연결 없음) |
| adb 측정 `route_probe` (라우터 지연·준수율) | `debug/RouteProbeCommand.kt` (debug 패키지 안에서만 씀), 기기 쪽 `scripts/adb_selftest.py` 8번(`--only 8` 로만) | 측정 뒤 유지 또는 제거 | S1 |
| 오케 v2 런타임 (한 폴더: 배분·워커 실행·메인 호출·재시도·재생 복구) | `orch/v2/OrchRuntime.kt` (저장은 `data/OrchStore.kt` 인터페이스) | 유지 | S4–S6 |
| 오케 v2 워커·메인 프로토콜 (워커 브리프·보고 읽기, 메인 입력·교체 조건) | `orch/v2/WorkerProtocol.kt`, `orch/v2/MainProtocol.kt` | 유지 | S4–S5 |
| 오케 v2 엔진 (폴더 메인마다 런타임, AgentGateway 연결 창구) | `orch/v2/OrchV2Engine.kt` | 유지 | S4 |
| 오케 v2 진입점 (인터페이스·화면 창구) | `chat/v2/OrchV2Entry.kt`, 분기 `chat/ChatRunner.kt` `send` 한 줄, `chat/ChatEnv.kt` `orchV2()`, 엔진 생성 `ui/MainScreen.kt` | 유지 | S4 |
| 오케 v2 저장소 (폴더별 events.jsonl·inbox·tasks·memory·chat) | `data/OrchStore.kt` | 유지 | S4 |
| 오케 v2 전체 허용 스위치 (기본 꺼짐) | `data/AppPrefs.kt` `isOrchV2Allowed`, 설정 `개발자 · adb 진단` 구역 | 유지 | S4 |
| 오케 v2 폴더별 켜기 (기본 꺼짐) | `model/ProjectSession.kt` `AgentSession.orchV2`, adb `v2-on`·`v2-off`·`v2-status` (`debug/DebugCommands.kt`) | 유지 | S4 |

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
- `GitBridgeClient`·`AiApiClient` 를 화면이 직접 부르는 곳(워크트리·모델 목록·사용량)은 전송 경로가 아니므로 이번 계획에서 제외하고, 단계 1~3 이 끝난 뒤 `ui` 용 얇은 창구를 따로 정합니다.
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
