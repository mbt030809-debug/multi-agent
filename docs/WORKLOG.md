# MbtA 작업 기록

작업 내용은 이 파일에 기록합니다. 코드 구조는 [ARCHITECTURE.md](ARCHITECTURE.md)를 봅니다.

- **현재 상태·남은 일:** 항상 최신 내용으로 고쳐 씁니다. 끝난 항목은 지웁니다.
- **작업 기록:** 최신 날짜를 위에 추가합니다. 폰에서 확인한 것과 확인하지 못한 것을 구분합니다.
- 날짜는 한국 시간입니다.

## 2026-12-26 (0.8.72-test424, 551 — 55분 자동 컴팩트가 CLI 의 실제 크기를 봄)

- 증상: mbta 세션이 약 957K 토큰까지 찼고 2시간을 쉬었는데 자동으로 압축되지 않음(설정은 켜짐, 기준 50K).
- 원인: 크기를 화면의 글자 수 ÷ 3 으로만 셈. AI 가 읽은 파일과 명령 결과가 빠져 약 21K 로 계산됨. 다른 세션도 모두 기준 아래로 계산됨.
- CLI 가 기록에 남긴 마지막 사용량으로 판정함(`terminal/CliContextSize.kt`, `service/IdleContextSizes.kt`). 기록이 없는 연결(웹·API)과 오케 메인은 전처럼 글자 수로 추정. 기준 값과 화면의 `대화 XXK` 표시는 바꾸지 않음.
- 답은 끝났지만 백그라운드 작업의 결과를 기다리는 세션은 압축하지 않음.
- 알람만으로 켜진 프로세스에서 CLI 실행이 준비되지 않던 것도 고침(`IdleCompactRunner`). 그대로면 요약이 실패하고 글을 잘라 내는 압축이 됨.
- 확인: 로컬 Kotlin 시험 617개, JS 122개, 구조 시험 59개 통과. 화면 코드의 전체 컴파일과 폰 실행 확인은 못 함.
- test423 폰 확인: 설치 뒤 "세션 10" → "Threads shared post" 로 바뀜, 비정상 종료 기록 없음.

## 2026-12-25 (0.8.72-test423, 550 — 세션 이름을 대화 내용에 맞춰 자동으로 붙임)

- 요청: "세션 10" 같은 이름이 그대로 남음. 클로드처럼 세션의 역할이 이름이 되게.
- 첫 답이 끝나면 기본 이름("세션 N")을 그 대화의 제목으로 바꿈(`chat/SessionNaming.kt`). 앱을 켤 때도 기본 이름으로 남은 세션을 찾아 바꿈.
- 제목은 AI 가 스스로 붙인 것을 씀: Claude CLI 는 대화 기록의 `ai-title`, Antigravity 는 `conversation_summaries.db`, 웹은 페이지 제목. API 연결은 전처럼 짧은 요약을 AI 에 맡김.
- 제목이 없으면 처음 요청(인사와 주소만 있는 글은 건너뜀)에서 만든 이름을 쓰다가, 제목이 생기면 한 번 바꿈.
- 사용자가 지은 이름은 바꾸지 않음. 앱이 붙인 이름은 `autoTitle` 에 적어 구별함.
- 역할도 같은 제목으로 정함(전에는 첫 글 앞 14자라 "ㅎㅇ", "https://github" 같은 것이 들어감). 있던 자동 역할은 다음 답 뒤에 새로 정해짐. 역할과 이름이 같으면 이름 옆의 역할 표시는 비어 있음.
- 확인: 로컬 Kotlin 시험 611개, 구조 시험 59개 통과. 화면 코드의 전체 컴파일과 폰 실행 확인은 못 함. 웹의 페이지 제목이 사이트마다 대화 제목인지는 확인 안 함.

## 2026-12-25 (0.8.72-test422, 549 — 질문을 A2UI 카드로 통일, 질문창 삭제)

- 요청: 질문이 대화 안의 A2UI 카드와 입력창 위의 질문창으로 나뉘어 있음. A2UI 로 통일하고 질문창은 삭제.
- 웹 AI 의 질문, CLI 의 질문(AskUserQuestion), 권한 확인이 대화 맨 아래에 A2UI 카드로 나옴(`chat/LiveQuestion.kt`). 새 질문이 오면 대화가 맨 아래로 내려감.
- 달라진 것
  - CLI 의 질문이 여러 개면 한 개씩 넘기지 않고 카드 하나에 모두 보임. 모두 답해야 [답변 보내기] 를 누를 수 있음.
  - 질문이 떠 있어도 입력창을 가리지 않음. 그때 보낸 글은 전처럼 대기열에 들어감.
  - 'A2UI 렌더링' 을 꺼도 질문 카드는 보임.
  - 질문을 '무시' 하는 기능과 그 목록(`QuestionDismissals`)은 없앰. 웹·CLI 의 질문에는 [건너뛰기] 가 있음.
- 웹 답은 질문 글이 화면과 글자까지 같아야 받는데, 추가 질문 안내가 제목에 붙던 것을 따로 뗌.
- 그대로 둔 것: CLI 의 방향키 선택 메뉴(`/config`, 도구 승인 등)는 질문이 아니라 화면 조작이라 전의 카드로 나옴.
- `tests/architecture/question-panel.test.js` 는 질문창을 다시 만들지 않게 지키는 시험으로 바꿈. CLAUDE.md 의 질문창 줄도 고침.
- 확인: 로컬 Kotlin 시험 601개, JS·구조 시험 181개 통과. CI 빌드 성공(run 51788625692). 폰 확인 안 함.

## 2026-12-25 (0.8.72-test421, 548 — 위키 검색의 중복 결과와 "재연결" 오작동)

- 같은 문서를 여러 번 넣으면 원문 검색 결과가 사본으로 채워지던 것: `WikiIndex.search_raw` 가 같은 글은 경로가 앞선 하나만 돌려줌. 색인에는 사본을 그대로 두므로 파일 하나가 지워져도 남은 사본에서 찾음.
- "자동 재연결" 을 찾으면 "연결" 때문에 관계를 묻는 말로 보고 관련 없는 관계를 붙이던 것: `router._has_ontology_intent` 가 "재연결" 을 빼고 봄. "재연결 원인" 처럼 다른 관계 낱말이 있으면 전과 같음.
- 둘 다 `mbta-wiki-rs`(리눅스용)에는 아직 넣지 않음.
- 확인: 위키 시험 119개, 주입 스크립트 시험 122개, 구조 시험 58개 통과. APK 빌드와 폰 확인은 안 함.

## 2026-12-25 (0.8.72-test420, 547 — 문장 사이 간격 통일)

- 요청: 한 문장이 접힌 줄 사이와 다른 문장 사이의 간격을 같게.
- 문단·목록 항목이 이어질 때 그 사이의 빈칸(5dp × 줄 간격)을 없앰(`Markdown.flows`). 제목·인용·표·구분선·이미지·수식의 앞뒤에는 빈칸을 그대로 둠. A2UI 카드 안의 글은 바꾸지 않음.
- 확인: 로컬 Kotlin 시험 603개, 구조 시험 58개 통과. CI 빌드 성공(run 51749301978). 폰 확인 안 함.

## 2026-12-25 (0.8.72-test419, 546 — 글자 크기에 맞는 줄 간격·자간, 정지 버튼)

- 줄 간격·자간이 글자 확대를 따르지 않던 것: 두 손가락으로 글자를 바꿔도 줄 높이 24sp·자간 0.5sp 가 그대로였음. 이제 줄 높이, 자간, 문단 사이 빈칸이 모두 확대에 비례함. 코드 상자, A2UI 카드, 접힌 로그, 첨부 목록의 글도 확대에는 비례함(줄 간격 설정은 따르지 않음).
- 문단·목록 항목 사이의 빈칸(5dp)이 줄 간격 설정을 따르지 않아, 줄을 좁히면 문장 사이만 벌어져 보이던 것: 같은 비율로 바뀜.
- 원래 크기(확대 1)에서 100%·0 은 전과 같음. 확대가 1 이 아니면 100% 에서도 전과 다름.
- 정지 버튼이 CLI 대화를 멈추지 못하던 것: `ChatRunner.cancelSessionTask` 가 전송 작업을 먼저 취소해, CLI 에는 멈출 턴이 없는 것으로 보여 Ctrl+C 가 가지 않음(같은 순서를 300번 돌려 7번만 감). 정지를 먼저 보내도록 순서를 바꿈. 오케의 취소는 전부터 이 순서였음.
- 확인: 로컬 Kotlin 시험 602개, 구조 시험 58개 통과. CI 빌드 성공(run 51717832196). 폰 확인 안 함.

## 2026-12-25 (0.8.72-test418, 545 — 대화 글의 줄 간격·자간 설정)

- 요청: 설정의 "화면 · 대화 표시" 에 줄 간격과 자간.
- "세션 정렬" 아래에 막대 2개: 줄 간격 60~160%(10% 단위), 자간 -8~+8(한 단계 0.1sp). 기본 100%·0 은 원래 모양(줄 높이 24sp, 자간 0.5sp)과 같음. 바꾸면 열린 대화에 바로 반영됨.
- 적용: 내 글, AI 답의 본문·제목·목록·인용·표, CLI 출력 글. 코드 상자, A2UI 카드, 접힌 작업 로그, 메뉴에는 적용하지 않음.
- 글자를 확대한 채 줄을 좁혀도 겹치지 않게 줄 높이를 글자 크기의 1.15배 아래로 줄이지 않음(`model/TextSpacing.kt`).
- 확인: 로컬 Kotlin 시험 599개, 구조 시험 58개 통과. CI 빌드 성공(run 51713195220). 폰 확인 안 함.

## 2026-12-25 (0.8.72-test417, 544 — A2UI v1.0 에서 빠진 기능, 매주 업데이트 확인)

- 요청: 일주일에 한 번 A2UI 업데이트를 확인하고 추가된 부분을 넣기. 첫 확인으로 공식 v1.0(`dcc9f1820f6d`)과 비교해 빠진 것을 넣음.
- 넣은 것
  - 함수(`{"@call": …}`): formatString·formatNumber·formatCurrency·formatDate·pluralize, required·regex·length·numeric·email, and·or·not, 목록 순번 `@index` (`chat/A2UiFunctions.kt`)
  - 입력 검사 `@checks`: 어긋난 버튼은 누를 수 없고 이유를 보임. 입력칸은 손댄 뒤에 이유를 보임
  - 새 표기의 링크 버튼(`"@call": "openUrl"`)이 눌리지 않던 것. 링크는 http·https·mailto·tel 만 엶
  - 속성: TextField `placeholder`, Slider `steps`, Video `posterUrl`, ChoicePicker `displayStyle: checkbox`·`filterable`, DateTimeInput `enableDate`·`enableTime`·`min`·`max`(폰의 고르는 창), List `direction: horizontal`, `weight`, `spaceEvenly`, Image `icon`·`smallFeature`·`header`, 아이콘 이름 59개와 `svgPath`, `@accessibility.label`, `event.userMessage`, `updateDataModel` 의 null 로 지우기
- 이미 나오던 카드의 기본 모양은 바꾸지 않음. 규격의 기본값과 다른 것: ChoicePicker 는 `displayStyle` 이 없으면 전처럼 칩, Image 는 `variant` 가 없으면 전처럼 폭에 맞춤.
- 규격과 다르게 한 것: 계산할 수 없는 검사(모르는 함수, 쓸 수 없는 정규식)는 건너뜀. 정규식의 안전 검사는 규격보다 단순함.
- 넣지 않은 것: `foundation` 목록(알파, 호환되지 않는 변경 예고), AI 와 앱이 함수를 주고받는 메시지(`callRendererFunction` 등), 목록 섞어 쓰기(`@catalogId`).
- AI 에게 주는 A2UI 안내 글은 바꾸지 않음(새 기능을 알려 주지 않았음).
- 매주 확인: 앱의 예약 작업 "주간 A2UI 업데이트 확인"(월 10:00, claude). `scripts/a2ui_watch.py check` 가 기준 `docs/a2ui-baseline.json` 과 비교하고, 바뀌었으면 AI 가 넣고 시험함. 커밋·푸시는 하지 않음.
- 확인: 로컬 Kotlin 시험 596개, 확인 스크립트 시험 5개 통과. 공식 예시 43개를 모두 읽음. CI 빌드 성공(run 51711035801).
- 폰 확인(12-25, test420, 시험 카드에서 온 값으로 봄): 이름 입력, 날짜·시간 고르기(ISO 8601 로 옴), 슬라이더, 체크박스 모양 여러 개 고르기, 조건을 채운 뒤 보내기, `userMessage` 가 작동함. 가로 목록·아이콘·안내 글의 모양과 링크 버튼은 확인 안 함.

## 2026-12-25 (0.8.72-test416, 543 — 앱이 뒤에 있을 때 백그라운드 작업 뒤의 답)

- 증상: 답이 끝난 뒤 CLI 의 백그라운드 작업(빌드 기다리기 등)이 끝나 이어서 쓴 답이, 앱이 뒤에 있으면 앱에 들어오지 않고 알림도 없음.
- 원인: 기록 주기 확인(`pollViewed`)이 앱이 앞에 있을 때만 돎. 앱을 살려 두는 서비스도 첫 답에서 꺼지고, Claude 의 백그라운드 작업은 세지 않아 보고 있지 않은 CLI 는 5분 뒤 슬립으로 끊길 수 있었음.
- 수정
  - 답이 끝났을 때 백그라운드 작업이 남았으면 기록 파일의 변경 신호(`FileObserver`)를 받음. 이어진 답이 끝날 때마다 대화에 넣고 알림을 보냄(앱이 앞에 있으면 알림 없음). 판단은 `terminal/BackgroundFollow.kt`, 연결은 `CliPtyBridge.followBackground`.
  - Claude 의 백그라운드 작업(명령·서브에이전트·감시)을 기록에서 셈(`terminal/ClaudeBackground.kt`). agy 는 있던 판정을 씀.
  - 지켜보는 동안 서비스와 wakelock 을 유지하고, 그 CLI 를 슬립시키지 않음. 기록이 90분 동안 그대로면 그만둠(끝나지 않는 개발 서버 등).
- 제한: 폴더 메인·오케·예약 작업은 지켜보지 않음. 앱을 밀어서 닫으면 지켜보기도 끝남. 화면의 '작업 중' 표시는 바꾸지 않음.
- 확인: 로컬 Kotlin 시험(terminal·service 를 더 넣음) 584개, JS·구조 시험 180개 통과. 폰에 있는 실제 Claude 기록 80개에서 작업이 남은 답 21개 모두 이어진 답을 찾음. CI 빌드 성공(run 51702684840).
- 폰 확인(12-25, test416, 저장된 기록·logcat 으로 봄): 앱이 앞에 있을 때 백그라운드 작업 뒤의 답이 3초 만에 앱에 저장됨. 
- 폰 확인(12-25, test418): 앱을 5분 넘게 뒤에 둔 채, 백그라운드 작업 뒤의 답이 2초 만에 저장되고 완료 알림이 나감. 끝난 뒤 고정 알림이 사라지는지는 확인 안 함.

## 2026-12-25 (0.8.72-test415, 542 — 한도 오판, 압축한 뒤 옛 기록을 다시 읽던 문제)

- test412~414 를 검토하다 찾음.
- 워커 CLI 가 죽은 것을 사용 한도 초과로 오판(test413 에서 생김)
  - 증상: 재시도 없이 실패로 끝나고 "사용 한도 때문에 멈췄습니다" 라는 틀린 안내가 나올 수 있음. 코드와 판정식으로 확인함(폰에서 겪은 기록은 없음).
  - 원인: CLI 종료 오류에는 쓰던 답과 마지막 작업 5줄이 붙음. `usageLimitOf` 가 그 안의 "한도"·"사용량"·"quota" 를 봄.
  - 수정: CLI 종료 오류(`InterruptedMessages.CLI_DIED`)는 한도로 판정하지 않고 재시도함.
- 압축한 뒤 앱을 다시 켜면 내부 요약 요청과 요약 답이 대화에 말풍선으로 들어옴(12-21 부터)
  - 원인: 압축은 세션의 CLI 대화 ID 를 비우는데, 새로고침이 저장된 옛 ID 로 압축 전 기록을 읽고 그 ID 를 세션에 다시 적음.
  - 영향: 다음 글에 요약이 두 번 붙음. Claude 는 그 뒤 기록 확인이 옛 파일을 봄. agy 는 세션의 ID 를 먼저 쓰므로 압축 전 대화로 돌아갈 수 있음(코드로 확인, 폰에서 겪은 기록은 없음).
  - 수정: 압축·비우기 뒤 새 대화로 답을 받기 전에는 CLI 기록을 읽지 않음(`RemoteMerge.cliIdToRead`). Claude 는 실제로 이어 쓰는 저장된 ID 를 먼저 읽음. 압축 요청과 그 답은 기록에서 가져올 때 뺌. 압축 뒤 첫 글의 답을 앱을 다시 켜고 이어받아도 새 대화가 시작된 것으로 침.
  - 이미 들어온 말풍선은 지우지 않음.
- 자리가 어긋난 설명 주석을 바로잡음(`OrchRuntime`, `OrchV2Entry`).
- 남겨 둔 것: 오케의 걸린 시간에는 앱이 꺼져 있던 시간도 들어감.
- 확인: 로컬 Kotlin 시험 510개(orch 126, chat 220, model 108, agent 22, terminal 34), JS·구조 시험 179개 통과. CI 빌드 성공(run 51695026256).
- 폰 확인(12-25, 저장된 기록·logcat 으로 봄): 옛 CLI ID 가 남은 세션이 앱을 켤 때 새 기록을 읽어, 빠졌던 백그라운드 뒤의 답이 들어옴. 바뀐 답의 토큰·시간도 남음. 압축한 뒤 앱을 다시 켜는 경우와 한도 오판은 확인 안 함.
- 새로 찾음(위 항목에서 고침): 앱이 뒤에 있으면 백그라운드 작업 뒤에 이어진 Claude 답을 읽지 않고 알림도 없음. 주기 확인(`pollViewed`)이 앱이 앞에 있을 때만 돌기 때문. 앱으로 돌아오면 새로고침이 읽음(돌아온 뒤와 앞에 둔 채로 나오는지는 확인 안 함).

## 2026-12-25 (0.8.72-test414, 541 — 끝난 답의 토큰·시간이 사라지던 문제)

- 증상: 폰의 CLI 대화에서 끝난 답 아래에 토큰·걸린 시간이 안 나옴(test412·413 의 이 대화 답이 모두 0).
- 원인: `RemoteMerge` 가 앱의 답을 CLI 기록의 글로 바꿀 때(중간 설명이 붙어 글이 다르면 바꿈), 글이 똑같은 답만 토큰을 남김.
- 수정: 바꾸는 답에도 있던 토큰·걸린 시간을 옮김. 이미 0 으로 바뀐 답은 되살릴 수 없음. 백그라운드 알림 뒤에 이어진 답의 토큰은 더하지 않음.
- 확인: 로컬 Kotlin 시험 506개, JS·구조 시험 179개 통과. CI 빌드 성공(run 51684277135).
- 폰 확인(12-25, 저장된 기록으로 봄): 일반 CLI 대화의 끝난 답에 토큰과 걸린 시간(3분 24초)이 저장됨. 다른 세션에 갔다 온 뒤에도 남는지는 확인 안 함.

## 2026-12-25 (0.8.72-test413, 540 — 오케 워커가 사용 한도에 걸리면 끝없이 멈추던 문제)

- 증상: 보드의 워커 2개가 11분 넘게 "대기". 말풍선은 "워커 실행 중".
- 원인: 워커 AI(Antigravity)가 주간 한도에 걸려 `Quota limit reached` 선택 창을 띄움. 앱은 이 창을 사용자 선택 대기로 보고 시간 제한 없이 기다림(처음 걸린 때부터 앱을 다시 켤 때까지 약 1시간 50분). 메인이 그 작업들을 취소해도, 기다리는 반복문이 선택 창을 취소보다 먼저 봐서 끝나지 않음. 워커 자리 3개가 비지 않아 새 작업이 시작되지 못함.
- 수정
  - 취소: `CliPtyBridge` 가 질문·선택 창보다 취소를 먼저 봄. 남은 창은 Esc 로 닫음. 일반 대화에도 적용됨. 순서는 구조 시험이 고정함(예전 순서를 고정하던 시험을 고침).
  - 한도 초과: 오케가 쓰는 agy 에 한도 창이나 문구가 보이면 Esc 로 닫고 오류로 끝냄(`terminal/AgyQuota.kt`). 업그레이드·크레딧 항목은 고르지 않음. 워커는 재시도 없이 바로 실패가 되고, 이유와 풀리는 시각을 대화에 한 번 알림(`OrchRuntime.stopOnLimit`). 리셋 시각이 있는 다른 AI 의 한도 문구도 같음. 리셋 시각이 없는 짧은 속도 제한은 전처럼 재시도함.
  - 그 밖의 선택 창이 워커에 5초 넘게 떠 있으면 대화에 알림. 대화에서 바로 고를 수는 없음.
  - 문구: 일하는 작업이 모두 대기 중이면 "워커 실행 중: …" → "워커 대기 중: …".
- 일반 대화의 agy 한도 창은 전처럼 선택 카드로 나옴(사용자가 고를 수 있음).
- 확인: agy 1.6.4 를 따로 띄워 실제 한도 화면을 받아 시험에 넣음. 로컬 Kotlin 시험 505개(orch 125, chat 216, model 108, agent 22, terminal 34), JS·구조 시험 179개 통과. CI 빌드 성공(run 51637744737).
- 폰 확인(12-25, test413, 저장된 기록으로 봄): 멈춰 있던 t6·t7 이 함께 실행되어 끝까지 마침, 오케의 마지막 답에 합계 토큰과 시간(42분 17초)이 저장됨. 워커 취소, 한도 안내, "워커 대기 중" 문구는 확인 안 함.

## 2026-12-25 (0.8.72-test412, 539 — 작업 중 시간·토큰 표시)

- 요청: 몇 분째 일하고 토큰을 얼마나 만드는지 보이게. 오케 워커도.
- 표시 ("3분 12초 · 출력 8.4K")
  - 일반 대화: 작업 중 상태 문구 뒤.
  - 오케: 작업 중 말풍선에 메인과 워커의 합계, 보드의 일하는 워커 줄마다 그 워커의 값. 한 줄에 안 들어가면 제목 아래로 내려감.
  - 끝난 답: 토큰 뒤에 걸린 시간. 오케의 마지막 답에도 합계 토큰과 시간이 나옴.
- 재는 곳은 `AgentGateway` 하나(`work(sessionId)`). 토큰은 `CliPtyBridge.liveOutputTokens` 가 이미 읽은 대화 기록의 값을 돌려줌(새로 읽는 파일 없음). 화면은 `ui/common/WorkMeter.kt` 가 앱이 앞에 있고 그 표시가 보일 때만 1초마다 읽음.
- 오케 합계는 `OrchRuntime` 이 명령을 받은 때부터 마지막 답까지 셈. 사용자 답만 기다린 시간은 세지 않음. 승인된 단계 실행과 라우터의 토큰은 합계에 없음.
- 제한
  - 토큰은 AI 가 한 단계를 끝낼 때마다 늘어남(글자마다 아님). 웹·API 는 작업 중에 시간만 나옴.
  - 앱이 꺼진 사이 끝난 답은 언제 끝났는지 몰라 시간을 적지 않음. Claude Code 가 스스로 띄운 서브에이전트의 토큰은 세지 않음.
- 함께 고침: CLI 가 질문을 한 뒤 이어서 답하면, 끝난 답의 토큰에 질문 전 토큰이 빠지던 것.
- 확인: 로컬 Kotlin 시험 466개(orch 122, chat 216, model 106, agent 22), JS·구조 시험 179개 통과. 첫 CI 는 `AiReply` 에 값이 빠져 컴파일 실패, 고친 뒤 성공(run 51631513828). 폰 확인 안 함.

## 2026-12-25 (0.8.72-test411, 538 — 질문이 여러 개인 A2UI 카드)

- 증상: 질문이 여러 개인 카드에서 버튼 하나를 누르면 바로 전송되고 카드가 잠겨, 나머지 질문에 답할 수 없음.
- 원인: `A2UiBlock` 이 카드 하나를 답 하나로 보고, 어느 버튼이든 누르면 보낸 뒤 모든 보내기 버튼을 끔.
- 수정
  - 선택지가 2개 이상인 질문이 두 개 이상이면 버튼은 고르기만 함. 고른 버튼만 채워서 보이고, 다시 누르면 취소됨. 모두 고르면 카드 아래의 [보내기] 가 켜지고, 답을 질문과 함께 글 하나로 보냄.
  - 버튼이 하나뿐인 항목은 고르지 않아도 됨. 링크 열기 버튼은 전처럼 바로 열림.
  - 질문이 하나인 카드(선택지마다 상자가 따로 있는 카드 포함)는 전처럼 누르면 바로 보냄. 탭·창 안에 보내기 버튼이 있는 카드도 전과 같음.
  - 질문 구분은 `chat/A2UiQuestions.kt`. 나눔선과, 버튼 뒤에 나오는 글을 질문의 경계로 봄.
- 확인: 폰에 저장된 카드 26개로 구분 결과를 봄(질문 하나인 카드 16개는 그대로, 여러 개인 카드만 바뀜). `A2UiQuestionsTest` 7개를 포함한 카드 관련 Kotlin 시험 33개, JS·구조 시험 179개 통과. CI 빌드 성공(run 51610516378).
- 폰 확인(12-25, test411): 질문 2개짜리 시험 카드에서 고른 답 2개가 질문과 함께 글 하나로 전송됨.

## 2026-12-24 (0.8.72-test410, 537 — 배터리 절약)

결과와 새 APK 확인 절차: `~/mbta/debug-reports/battery-fix-2026-12-24.md`. 번호는 사용자에게 보인 것입니다. 조사는 `battery-check-2026-12-24.md`, 수정 전 측정은 `battery-measure-2026-12-24.md` 입니다.

- 1묶음(`f264358`)
  - 9번: 작업이 끝나면 앱이 뒤에 있어도 약 5초 뒤 포그라운드 서비스와 wakelock 을 끔. 판단을 화면 그리기에서 `service/KeepAliveGate.kt` 로 옮김. 작업 중에는 10분마다 95분 상한을 다시 셈.
- 2묶음(`4efdf2c`)
  - 2번: 작업 중에 대화 기록은 새로 붙은 줄만 해석함(`terminal/TranscriptTail.kt`). 마지막 답은 전처럼 처음부터 다시 읽음. 예전 해석과 같은지 비교하는 시험을 먼저 만듦.
  - 3번: 터미널 화면은 바뀌었을 때만 해석함(`terminal/TurnWait.kt`). 시간에 달린 판정은 전처럼 0.25초마다 함.
- 3묶음
  - 1번: 보고 있는 CLI 세션의 기록이 그대로면 주기 확인에서 다시 읽지 않음(`terminal/TranscriptPoll.kt`). 파일의 경로·크기·수정 시각, 앱의 대화, 연결 이름을 봄. 읽기나 반영에 실패하면 다음 확인에서 다시 읽음. 확인 주기(1.5초·4초)는 그대로임.
  - 4번: 진행 점과 회전 표시의 움직이는 값을 그릴 때만 읽음. 모양·위치·속도는 바꾸지 않음.
- 고치지 않음: 5번(접근성 이벤트)은 보류, 6~8번은 사용자가 고르지 않음.
- 확인: JS·구조 시험 179개, 로컬 Kotlin 시험 611개를 통과했습니다. `ui/MainScreen.kt`·`ui/SessionPane.kt`·`MainActivity.kt` 전체 컴파일은 CI 에서 확인해야 합니다. 폰에서의 동작과 배터리 절약량은 아직 확인하지 않았습니다.
- 남은 일: CI 결과 확인, 폰 확인, 배터리 전후 비교.

## 2026-12-24 (0.8.72-test409, 536 — 파일 카드의 열기·다운로드 버튼)

- 증상: 폰에 이미 있는 파일도 [다운로드] 부터 나오고, 누를 때마다 Download 폴더에 `(1)`, `(2)` 복사본이 쌓임. 받은 링크도 앱을 다시 켜면 [다운로드] 로 돌아감.
- 원인: `FileRefCard` 가 기기 파일도 링크처럼 다시 저장했고, 받은 상태를 화면 기억에만 둠.
- 수정
  - 기기 파일: [열기] 만 나옴. 복사하지 않고 `FileProvider` 주소로 그 파일을 바로 엶. `LocalFileRules` 를 통과한 파일만 열고, 여는 앱에 그 파일의 읽기만 허락함(`file_paths.xml` 에 홈·`web_media`·공용 저장소 추가).
  - 링크: 받기 전 [다운로드], 받은 뒤 [열기] 만 나옴([다시 받기] 없앰). 받은 위치를 `mbta_downloads` 에 최대 300개 남김. 주소는 해시로만 남김. 파일이 지워졌으면 [다운로드] 로 돌아감.
  - 기기 파일을 여는 앱이 없으면 "여는 앱 없음" 만 보임(Download 에 저장하지 않으므로 "Download 폴더 확인" 을 뺌).
- 낮은 버전의 APK 표시는 사용자가 빼라고 해서 넣지 않음.
- 확인: JS·구조 시험 166개, `SavedDownloadsTest`·`LocalFileRulesTest` 4개 통과. CI 빌드 성공(run 51558565317).
- 폰 기록(12-24 23:38): 18:55 에 test409 를 설치한 뒤 MbtA 가 요청한 설치 4건(21:02~21:50)이 모두 성공했고, Download 에 새 `(1)` 복사본이 없음. 설치 요청이 카드의 [열기] 에서 나온 것인지는 기록으로 구분되지 않음. 링크 카드는 확인하지 않음.
- 폰 확인(12-24 23:47, test410): Download 의 APK·txt 카드에 [열기] 만 나옴. 두 카드 모두 [열기] 로 열림(사용자가 직접 눌러 확인).
- 남은 것(예전부터 있던 제한): `/data/user/0/com.termux/…` 로 적은 경로는 카드가 되지 않음. `localFilePathRegex` 가 `~`, `/storage`, `/sdcard`, `/data/data/com.termux` 만 봄.
- test406 설치 실패(18:35)의 원인을 설치 기록으로 확인함: `-25 Downgrade detected`. test407 위에 test406 을 설치하려 한 것.

## 2026-12-24 (0.8.72-test408, 535 — 앱 점검에서 찾은 것 수정, 오케 대기열)

결과와 새 APK 확인 절차: `~/mbta/debug-reports/app-check-fix-2026-12-24.md`, `oke-queue-fix-2026-12-24.md`. 번호는 `app-check-2026-12-24.md` 의 것입니다.

- 1묶음(`55260be`)
  - C2: 대기열의 오케 표시를 세션에 함께 저장함. 앱을 다시 켜도 오케 글은 오케로 나감.
  - C3: CI 가 커밋 메시지를 환경 변수로 받음. 메시지 속 글이 명령으로 실행되지 않음.
  - C1: 함께 돌린 Antigravity 워커의 답이 섞이지 않게 글 전체를 비교함. 느슨한 일치는 없앰.
- 2묶음(`b182abc`)
  - C8: 웹 답 완료 처리가 읽는 두 맵을 `ConcurrentHashMap` 으로 바꿈.
  - C9: agy 백그라운드 대기를 작업마다 셈. 시간 초과 문구를 따로 둠.
  - C7: 진단 `v2-status` 가 줄 목록을 `payload` 로 보내 잘리지 않음.
  - C10: Enter 로 보낸 웹 글도 전송 확인으로 봄.
- 오케 대기열(`752ad19`): 메인이 답을 쓰는 동안 보낸 오케 글은 대기 큐에서 기다림. 메인이 쉬면 워커가 도는 중이어도 바로 나감. 이것으로 C11 도 풀림. C5(오케 실행 중의 일반 글 바로 보내기)는 그대로 둠.
- 3묶음
  - C6: 세션을 지우면 그 세션의 `files/orch/<id>` 폴더와 `orch2-…` CLI 연결 기록도 지움. 오케 취소가 끝난 뒤에 지우고, 늦게 끝난 워커가 폴더를 다시 만들지 않음. 이름 전체가 맞는 것만 지우고, 빈 id 면 아무것도 지우지 않음.
  - 이미 남아 있던 기록은 지우지 않음. 앱 시작 때 청소하는 코드도 없음. 목록은 결과 파일에 있음.
  - C12: 아래 test389~401 기록과 ARCHITECTURE 의 빠진 담당 파일을 채움.
  - P3(저장소 밖): `mbta-phone-check` 의 `check.sh` 가 adb 로 답한 포트에만 연결함.
- C4(데스크톱 위키의 개인 키 가리기): 아래 위키 수정(test407)에 들어 있음(`mbta-wiki-rs/src/raw.rs`, 커밋 `d33bd0b`). 시험은 `mbta-wiki-rs/src/ingest.rs` 와 `mbta-wiki-rs/tests/file_import.rs` 에 있음. 위키 구현을 하나로 합치는 일은 하지 않음.
- 병합(`b45bd3e`): 먼저 배포된 위키 수정(test407)과 합침. test407 릴리즈에는 위의 수정이 없음.
- 확인: 병합한 코드에서 JS·구조 시험 166개, Python 시험 128개(위키 113, 진단 도구 15), 로컬 Kotlin 시험 345개를 통과했습니다. Rust 시험은 폰에서 돌리지 못했습니다. `ui/MainScreen.kt` 컴파일은 CI 에서 확인해야 합니다. 폰에서는 아직 확인하지 않았습니다.

## 2026-12-24 (폰·데스크톱 위키 점검 결함 수정, 0.8.72-test407 (534))

- 비밀값(`raw.py`, `raw.rs`): JSON, `비밀번호`·`암호`, JWT, 주소 안의 비밀번호를 가립니다. 폰과 데스크톱의 기준이 같습니다.
- 폰 검색(`index.py`, `router.py`, `scope.py`): 두 글자 조사와 CP949 원문을 찾습니다. 모든 낱말이 맞는 원문이 없으면 일부만 맞는 원문을 찾습니다. 끝난 관계는 나오지 않습니다. 앱을 갱신한 뒤 첫 검색에서 색인을 한 번 새로 만듭니다.
- 폰 기록(`store.py`): 이름 끝의 `.md` 를 뗍니다. 너무 긴 이름은 거절합니다. 중단된 기록의 index 링크를 복구합니다.
- 문서 넣기(`WikiIngest.kt`): 실제로 저장된 사실 수를 세어 보입니다. Claude 에는 비밀값을 가린 UTF-8 사본을 줍니다. 글자 형식을 모르는 문서는 Claude 에 주지 않습니다. PDF 는 가릴 수 없어서, 비밀값 패턴이 보이면 저장을 거절합니다.
- 데스크톱(`mbta-wiki-rs`, `mbta-wiki-gui`, `mbta-wiki-egui`): 모든 프로그램이 잠금 파일 하나를 함께 쓰고, 윈도우에서도 잠급니다. 내장 웹은 다른 출처의 요청을 403 으로 막습니다. Claude 에 보내는 본문을 가리고 도구를 끕니다. 로컬 초안은 "이미 넣음"으로 적지 않습니다. UTF-8 이 아닌 페이지는 읽되 덮어쓰지 않습니다.
- 확인: 폰에서 Python 시험 113개 통과. 브랜치 커밋 eb8915c 의 CI 성공: APK run 51548863940(JS 시험 158개, Kotlin 단위 시험, 릴리즈 빌드), 데스크톱 run 51548845993(Rust 시험 리눅스 2종·윈도우 각 45개, egui 각 2개, app.js 4개).
- 남은 한계: PDF 의 그림이나 글꼴 번호로 적힌 비밀값은 찾지 못합니다. 데스크톱은 `키보드에서` 같은 두 글자 조사 검색을 못 찾을 수 있습니다. egui Wayland 끌어다 놓기는 고치지 않았습니다.
- 데스크톱을 갱신한 뒤 할 일: Claude Code 를 다시 시작하고 "인덱스 재색인"을 한 번 합니다. 서버 이름으로 `serve` 에 접속하려면 `--host <이름>` 을 줍니다.
- 남은 일: main 의 CI 빌드, 폰 확인(문서 넣기 화면, 실제 기록과 자동 push), PC 확인. 폰에서는 아직 확인하지 않았습니다.

## 2026-12-23 (결함 F1·F3·F2 수정, 0.8.72-test406 (533))

- F1: `open-folder` 가 그 폴더의 세션을 엽니다. 열 세션이 없으면 실패합니다.
- F3: Gemini 웹 전송에 네이티브 시간 제한을 넣었습니다(`SendWatchdog`). 연결을 바꾸면 진행 중인 웹 요청을 취소합니다. 뒤에 있는 창에서 멈추는 직접 원인은 추정입니다.
- F2: 끝나면 CLI 를 닫는 agy 세션은 백그라운드 작업이 끝날 때까지 기다립니다(최대 30분). 끊기면 실패로 보고합니다.
- 확인: JS·구조 시험 158개, 순수 Kotlin 시험 일부를 로컬에서 통과했습니다. 앱 컴파일과 전체 단위 시험은 CI 에서 해야 합니다.
- CI(run 51346702573) 성공. 12-24 11:27 폰 설치 확인.
- 남은 일: 폰에서 F1·F2·F3 동작 확인(절차는 `~/mbta/debug-reports/defects-f1-f3-fix-2026-12-23.md`).

## 2026-12-23 (0.8.72-test405, 532 — 처음 여는 폴더의 신뢰 창)

- 처음 여는 폴더에서 첫 글이 "Trust this folder?" 화면과 함께 실패하던 문제 수정(`CliPtyBridge.pickMenuOption`, `CliTuiParser.stepsToOption`). 원인: 창이 막 떴을 때 보낸 방향키를 CLI 가 버리는데, 앱은 선택을 확인하지 않고 70ms 뒤 Enter 를 눌러 기본값 "No, exit" 를 골랐음. 실제 CLI 로 재현함(창이 뜬 뒤 0·0.07초는 무시, 0.3초는 됨).
- 이제 한 칸씩 옮기고 화면에서 "Yes" 가 선택된 것을 두 번 본 뒤에만 Enter 를 누름. 5초 안에 못 고르면 Enter 없이 선택 카드를 보임. 오케 워커의 권한 동의 창도 같은 함수를 씀.
- 확인: 화면 파서 시험 20개(새 시험 1개), JS 시험 151개, 방향키를 버리거나 늦게 처리하는 가짜 터미널 7가지 통과. `CliPtyBridge.kt` 전체 컴파일과 폰 확인은 아직 안 함.
- 폰 확인(12-24 23:42, test410): 처음 여는 임시 폴더 두 곳에서 일반 CLI 세션이 꺼지지 않고 시작됨. 신뢰 창이 자동으로 승인됨. 오케 워커의 권한 동의 창은 확인하지 않음.

## 2026-12-23 (0.8.72-test404, 531 — 오케 답 모으기, 질문 답 말풍선, 질문창 양식 복원, 묻힌 CLI 답 보이기)

- 오케 답 모으기(`OrchRuntime.kt`, `OrchLedger.kt`, `MainProtocol.kt`): 사용자 명령마다 번호와 맡은 작업을 장부에 저장함. 작업이 남아 있으면 결과 보고와 메인의 답을 보관하고, 모두 끝나면 명령별로 한 번에 답함. 질문·승인 요청은 바로 보임. 장부와 보관한 답은 앱을 다시 켜도 남음. 전체 취소는 둘 다 비움.
- 접수 알림 한 줄("접수: 작업 N개 시작"), 보드와 상태 줄에 "N개 중 M개 완료"(작업이 2개 이상일 때).
- 질문창에서 보낸 웹·CLI 답을 내 말풍선으로 남김(`ChatRunner.recordQuestionAnswer`, id `qa_`). 재시도는 이 말풍선이 아니라 원래 요청을 다시 보냄. 웹 기록에 없는 답도 `RemoteMerge` 가 자리를 지킴.
- 질문창을 test380 이전으로 되돌림: 질문 칸 180dp → 80dp, CLI 에 주던 "설명을 2~3문장 넣어라" 지시 삭제. 높이는 test380 때 승인 없이 바꾼 값이었음.
- 지시 없이도 질문 앞의 답이 보이게 함(`ClaudeTranscript.kt`): 저장된 질문 9건 중 3건은 글 뒤에 도구를 더 써서 글이 접힌 로그로 들어갔음. 질문이 나오면 긴 글(여러 줄 또는 200자 이상)과 질문에 가장 가까운 글을 말풍선 본문으로 되돌림. 바로 앞의 설명이 생각 기록에만 있으면 그 글을 보임. 답한 뒤와 앱을 다시 켠 뒤에도 본문에 남음.
- 다시 바뀌지 않게 `CLAUDE.md` "화면 변경" 규칙과 `tests/architecture/question-panel.test.js` 추가.
- 확인: JS 시험 151개, Python 시험 107개, 로컬 Kotlin 시험 407개(orch·chat·model, 안드로이드 부분은 대역) 통과. CLI 기록 읽기 시험 10개 통과. 저장된 실제 질문 9건을 다시 읽어 7건에서 본문이 나옴(나머지 2건은 AI 가 앞에 쓴 글이 없음). 커밋 55051f3, CI(run 51320451185) 성공.
- 폰 확인(test404): 질문 앞의 글이 도구 기록에서 본문으로 올라오고 답한 뒤에도 남음, 질문 답이 내 말풍선으로 남음, 순서가 맞음. 오케 답 모으기: 명령 3개(작업 3개와 단순 질문 1개)에 접수 줄 3개가 뜨고, 작업이 21:11:56·21:12:01·21:12:04 에 끝난 뒤 21:12:16 에 답 하나로 옴. 못 한 것: 질문 칸 높이, 진행 수 문구, 워커 질문(오케가 쉬는 동안 진단 `send` 는 일반 대화로 감).

## 2026-12-23 (0.8.72-test403, versionCode 530 — 폰 위키 결함 수정과 원문 검색 연결)

- UTF-8: 깨진 페이지가 있어도 검색·목록·읽기가 동작하고 파일 이름을 알림. 깨진 파일에는 쓰지 않음.
- git 동기화(`gitsync.py`, `gitmerge.py`): log.md·index.md 는 union 병합, 같은 페이지의 새 사실은 번호를 다시 붙임. 합칠 수 없으면 rebase 를 취소하고 로컬 커밋을 남김. 결과 문구는 실제 성공·실패.
- 원문 보존: 문서 넣기·웹 답 저장의 원문을 비밀값을 가려 `raw/imports/` 에 남기고 출처로 씀.
- 검색: 앱과 MCP 검색에 원문 검색·관계 라우터를 연결. 원문 제목·예전 색인의 비밀값을 가림.
- 색인 기준: `raw/imports/` 는 데스크톱과 같게 실제 비밀 파일 이름만 뺌. 원문은 자르기 전에 전체를 가리고 개인 키 블록도 가림.
- 데스크톱의 `wiki/.imported-docs` 는 동기화 때 union 병합.
- 확인: Python 시험 92개 통과. Kotlin 시험은 폰에 gradle 이 없어 미실행. CI 빌드와 폰 확인은 아직 안 함.

## 2026-12-23 (0.8.72-test402, versionCode 529 — 위키 결함 3건 수정)

- 검색(`scripts/mbta_wiki/index.py`): 검색이 0건일 때 조사를 떼고 사실과 본문을 다시 찾음. 3글자 낱말은 끝 글자가 조사(을·를·은·는·이·가·의·에)일 때만 뗌.
- 기록(`scripts/mbta_wiki/store.py`): 페이지 이름이나 관계 대상에 비밀값 패턴이 있으면 아무것도 쓰기 전에 거절함.
- 마스킹(`scripts/mbta_wiki/raw.py`): `glpat-`(GitLab)·`xox?-`(Slack)·`hf_`(Hugging Face) 토큰을 가림.
- 확인: 로컬 위키 시험 73개 통과, CI 빌드와 폰 확인은 아직 안 함.

## 2026-12-22~23 (0.8.72-test389~401 — 웹 이미지·미디어, HTML 미리보기, 대기열 줄 세우기. 커밋을 보고 12-24 에 채움)

- 웹 답의 이미지·미디어(web-media-v1, `1576cd8`, test399 `1d052be`): 웹 답에서 사라지던 이미지·영상·음성·위젯을 정해진 글자 형식으로 옮기고 채팅 안에 이미지를 그림. 규칙은 `model/WebMedia.kt`, 보관은 `network/WebMediaStore.kt`. 주소가 끊긴 blob 이미지는 canvas 로 되살림.
- Canvas 카드(test400 `7e11cd0`, test401 `49cf01d`): Gemini Canvas 에 웹에서 열기 버튼을 보이고, 앱 안의 웹 창에서 엶.
- HTML 미리보기(test401 `49cf01d`): html·svg 코드 블록을 격리된 창에서 봄(`ui/HtmlPreviewDialog.kt`).
- 대기열(test398 `786b867`, `bf5516d`): 오케 글과 일반 글이 서로 끝나기를 기다리게 함. 오케 글의 조건은 test408 에서 다시 바뀜.
- 작업 토큰 예산(test398 `786b867`): 200만 → 1,000만(`DEFAULT_TASK_BUDGET_TOKENS`).
- 그 밖(커밋 제목 기준): 유휴 PTY 취소·승인 재요청 수정(test389~391), 세션별 라우터·워커 모델(test392), 메인의 git 직접 실행(test393), CLI 자동 업데이트 설정(test394), Claude CLI 모델 목록(test395), Antigravity effort 분리(test396), A2UI 밀도 설정(test397).

## 2026-12-22 (0.8.72-test388, versionCode 515 — 번역 오케 A2UI 우회·세션 오염 수정 및 무-adb 세션 간 보고·디버깅 추가)

- `번역` 세션 기록 버그 수정(`OrchV2Engine.kt`, `MainScreen.kt`, `SessionPane.kt`):
  - 오케 작업이 모두 닫힌 뒤(`isV2Active == false`) 오케가 만든 A2UI 카드 버튼을 누르면 `sendAuto`가 `sendDirect`로 보내 플래너를 건너뛰고 `start_task` JSON이 채팅 원문으로 노출되던 문제 수정 (오케 메시지 ID `orch_msg_` 표식 및 기존 이력 카드 판별을 통해 오케 A2UI 카드는 항상 `onSendOrch`로 전달)
  - 오케 메인(`GatewayMainPort`)의 CLI PTY 세션 ID를 `folderId`에서 `orch2-main-$folderId`로 분리해 일반 빠른 채팅(`sendDirect`)이 플래너 JSON 모드에 오염되지 않도록 격리
- 무-adb 앱 내 세션 간 보고·디버깅 추가(`LocalIpcServer.kt`, `DebugHook.kt`, `DebugCommands.kt`, `AppProbe.kt`, `AppEvents.kt`, `scripts/mbta_ctl.py`, `SessionDebugDialog.kt`, `SettingsScreen.kt`, `build.gradle.kts`, `DebugCommandsTest.kt`):
  - 앱 시작 시 `127.0.0.1` 임의 포트 로컬 IPC 서버 자동 가동(`~/.mbta/ipc.json` 0600, 32바이트 Bearer 토큰, `Origin` 차단) 및 `~/.local/bin/mbta-ctl` 자동 설치
  - `sessions`, `read`, `report`, `send`, `pty-status`, `v2-board`, `web-logs`, `log`, `crash-log`, `open` 명령으로 adb 없이 세션 간 자유로운 조회·보고·디버깅 지원
  - 설정 `자주 쓰는 도구`에 `세션 진단` 대화상자(`SessionDebugDialog`) 추가
- 확인: 로컬 시험 및 `mbta_ctl.py` 구문 검사 통과, CI 빌드 진행 중

## 2026-12-22 (0.8.72-test387, versionCode 514 — AgyStreamParser 일반 도구 출력 백그라운드 오탐 수정)

- `AgyStreamParser.kt`, `AgyStreamParserTest.kt`:
  - 원인: `read_file` 같은 일반 도구 출력 본문 안에 테스트 문자열(`Tool is running as a background task with task id: ...`)이 있으면 백그라운드 실행 작업으로 오인해 끝난 탭이 계속 돌고 `🔄 백그라운드 실행 중: read_file(...)`이 남음
  - 고침: `pendingToolCalls`에 도구명을 함께 기록해 `run_command`·`schedule`·`run_workflow`(동기 종료 `Command exited with code` 제외)의 줄 시작(`(?m)^`)에서만 백그라운드 작업을 감지하고, 서브에이전트 감지는 `invoke_subagent`로 한정
- 확인: 로컬 시험 통과, CI 빌드 진행 중

## 2026-12-22 (0.8.72-test386, versionCode 513 — 오케 완료 후 실행 중 표시·채팅 갱신·병렬 데몬 크론 스피닝 수정)

- 오케 상단 보드 조기 완료 표시 수정(`OrchV2BoardPanel.kt`, `OrchBoardView.kt`, `OrchV2BoardPanelTest.kt`):
  - 원인: 모든 워커 레인이 `DONE`이 된 뒤 메인이 최종 요약을 작성 중(`mainBusy=true`)인데도 `resolveS2Mode`가 `ALL_DONE`(`✓ 완료`)을 반환함
  - 고침: `S2Mode.SUMMARIZING`(`답변 정리 중` · `최종 답변 작성 중…`)을 분리해 `mainBusy=false`일 때만 `✓ 완료`로 전환
- 채팅창 실시간 상태·스크롤 갱신(`MainScreen.kt`, `SessionPane.kt`):
  - 오케 동작 중 `lastIsAssistant=true`여도 채팅 하단에 현재 단계 스피너(`워커 실행 중`·`머지 진행 중`·`최종 답변 작성 중`)를 표시하고 옛 완료 말풍선의 점 3개(`• • •`) 제거
  - `appendAssistant` 직후 `orchV2Tick` 갱신 및 `SessionPane` 자동 스크롤 키에 `messages.lastOrNull()?.id` 추가
- 병렬 데몬 크론 영구 스피닝 수정(`AgyStreamParser.kt`, `AgyStreamParserTest.kt`):
  - `lastToolWasDaemon` 단일 변수를 FIFO 큐(`pendingToolCalls`)로 교체해 병렬 `schedule(IsDaemon=true)` + `run_command` 호출 시 데몬 크론이 `runningBgTasks`에 남지 않도록 수정
- 확인: 로컬 아키텍처·JS 시험 132/132 및 Python 셀프테스트 15/15 통과, CI 빌드 진행 중
- 폰 확인(13:0x, 설치본 versionCode 513): taobao 오케 워커 t1·t2(08:08~08:19, test385 이전)는 모든 실행이 토큰 0 `process_failed`. 지금 taobao 폴더에서 `claude --dangerously-skip-permissions` 직접 실행 시 동의 창 없이 시작함(확인함). 새 버전에서 오케 워커 실제 재실행은 못 함

## 2026-12-22 (0.8.72-test385, versionCode 512 — agy 응답 유실·Claude 워커 동의 차단 해결 및 설정 스케줄러·훅 추가)

- `agy` 응답 유실·무한 재시도 근본 수정(`AgyStreamParser.kt`, `CliPtyBridge.kt`, `LocalWorkspaceOps.kt`, `AgyStreamParserTest.kt`):
  - 원인 1: `agy`의 `transcript.jsonl`(요약본)은 2.4KB를 넘는 긴 `USER_INPUT` 중간을 `<truncated N bytes>`로 자르며(실측 11,662B → 4,120B), `matchesUserPrompt`가 중간 본문 일치와 길이 비율을 검사해 오케 v2 메인 프롬프트 매칭이 100% 실패하고 답 완성 뒤에도 유실·무한 재시도됨. 긴 `PLANNER_RESPONSE.content`도 요약본에서 잘림(11건 확인)
  - 원인 2: `agy` 새 대화 초기화 후 `USER_INPUT` 기록까지 실측 7.5~12.0초가 걸리는데 `NO_RECORD_WAIT_MS`(10초)가 짧아 기록 생성 전 조기 중단됨
  - 고침: 원문이 유지되는 `transcript_full.jsonl`을 우선 읽고 없을 때만 `transcript.jsonl`로 폴백. 요약본만 있는 경우에도 `<truncated N bytes>` 앞·뒤 경계와 복원 UTF-8 바이트 길이를 대조하도록 보강. `NO_RECORD_WAIT_MS` 15초, `agy` 새 대화 대기 `AGY_NEW_CONV_WAIT_MS` 35초로 확대
- 오케 v2 Claude 워커 실행 오류 수정(`CliPtyBridge.kt`, `OrchRuntime.kt`):
  - 원인: `~/.claude.json`에 `bypassPermissionsModeAccepted`가 없으면 백그라운드 워커가 권한 건너뛰기 동의 창에서 멈춰 0토큰으로 실패했고, `OrchRuntime`이 `turn.error`를 버리고 `"워커 실행 오류"`만 보고함
  - 고침: UI가 없는 백그라운드 워커·내부 호출(`noShip || isOneOff`)에서 권한 건너뛰기 동의 창이 뜨면 자동 수락(`Yes, I accept`)하고, 실패 시 실제 오류 사유(`turn.error`)를 함께 보고
- 설정 자주 쓰는 도구에 스케줄러·훅 추가(`SettingsScreen.kt`, `SchedulerDialog.kt`, `HooksDialog.kt`, `ScheduledTask.kt`, `HookConfig.kt`, `ScheduleStore.kt`, `TaskScheduler.kt`, `TaskAlarmReceiver.kt`, `AgentKeepAliveService.kt`, `LocalHooksOps.kt`, `WorkspaceClient.kt`, `MainActivity.kt`, `AndroidManifest.xml`, `ARCHITECTURE.md`, `ScheduleCalculatorTest.kt`, `LocalHooksOpsTest.kt`):
  - AlarmManager 기반 예약 작업(매일·매주·시간 간격·1회 / AI 프롬프트·셸 명령 / 즉시 실행·결과 보기) 추가
  - Claude(`~/.claude/settings.json` + 비활성 분리 보관)와 Antigravity(`~/.gemini/config/hooks.json`) 통합 훅 관리 추가
- 확인: 로컬 아키텍처·JS 시험 132/132 및 Python 셀프테스트 15/15 통과, CI 빌드 진행 중

## 2026-12-22 (0.8.72-test384, versionCode 511 — 키보드 열림 시 내장 터미널 재정렬 방지 및 UI 불필요 설명 정리, CI 대기)

- 키보드 재정렬 방지(`TerminalScreen.kt`, `TerminalManager.kt`, `TerminalManagerTest.kt`, `build.gradle.kts`):
  - 원인: `MainScreen.kt`의 `.imePadding()`이 키보드 열림·애니메이션 중 `TerminalView` 높이를 줄여 `onSizeChanged()` → PTY `rows` 변경(`SIGWINCH`)이 발생하고 셸·TUI가 화면을 다시 그림
  - 고침: `TerminalScreen` 본문에 `Layout` + `clipToBounds`를 적용해 가로 폭이 같을 때는 키보드 열림·닫힘과 무관하게 `TerminalView` 측정 높이를 기준 전체 높이(`stableTerminalHeightPx`)로 고정해 `SIGWINCH`·재정렬 차단. 가시 높이가 줄어들면 커서 위치(`emulator.cursorRow` + 하단 4줄 여유)를 기준으로 `TerminalView.translationY`(`imeShiftPx`)만 이동
- UI 불필요 설명 정리(`SettingsScreen.kt`, `FolderMainPickerDialog.kt`, `NewSessionDialog.kt`, `ExistingSessionDialog.kt`, `SessionPane.kt`, `WikiDialog.kt`, `OrchV2BoardPanel.kt`, `TerminalScreen.kt`):
  - 설정 화면 섹션·스위치·오케 모델·스마트 추가의 중복 부가 설명과 다이얼로그·위키·오케 보드·터미널 설치 화면의 장황한 안내 문구 제거·단축
- 확인: 로컬 시험 통과, CI 빌드·단위 시험 및 폰 설치 확인 진행 예정

## 2026-12-21 (0.8.72-test383, versionCode 510 — 내장 터미널 D2Coding 폰트·글자 크기 저장·탭 닫기 확인 팝업·mRenderer null 방어, `c636f2f`, CI 성공 · 폰 확인함)

- 변경(`build.gradle.kts`, `TerminalScreen.kt`, `TerminalManager.kt`, `AppPrefs.kt`, `TerminalManagerTest.kt`, `MainScreen.kt`, `assets/fonts/D2Coding.ttf`):
  - 내장 터미널 기본 글꼴을 시스템 `DroidSansMono` 대신 `D2Coding` v1.4.0(OFL)으로 교체하고 `~/.termux/font.ttf` 커스텀 폰트 우선 로드 지원 추가
  - `8dc24ed`에서 `setTypeface()`를 `applyTextSize()`보다 먼저 호출해 `TerminalView.mRenderer`가 `null`일 때 NPE가 나던 순서를 `applyTextSize()` → `mRenderer != null` 확인 후 `setTypeface()`로 수정하고, `update`에서도 `view.mRenderer == null` 방어 추가(`origin/main` `5021bf7` 반영)
  - `versionCode` `509`(`0.8.72-test382`)보다 높도록 `510`(`0.8.72-test383`)으로 상향
  - 내장 터미널 기본 글자 크기를 `12sp`로 조정하고 핀치 줌 크기를 `AppPrefs`에 저장해 유지
  - 내장 터미널 탭 `×`를 누를 때 `AlertDialog("터미널 닫기")` 확인 팝업을 띄우고, 앱 세션 `×`에서 내장 터미널(`TERMUX_CLI`) 세션을 닫을 때 백그라운드 유지 안내 문구로 보완
- 확인함: CI(`50826573716`) 성공, 폰 설치(`base.apk` sha256 `75cce8e2...` 일치, `lastUpdateTime=2026-12-21 23:55:38`, 설치 이후 크래시·ANR 0건), `adb_selftest.py` 기능 시나리오 19/19 통과(시나리오 5는 직전 `8dc24ed`의 23:29 과거 크래시 로그만 탐지), 내장 터미널 진입 NPE 해소 (`debug-reports/t-install-c636f2f.md`)
- 확인 못 함: `~/.termux/font.ttf` 커스텀 폰트 교체, 핀치 줌 글자 크기 재시작 복원, 터미널 탭 `×` 확인 팝업 육안 조작

## 2026-12-21 (0.8.72-test382, versionCode 509)

- `ui/TerminalScreen.kt`: `TerminalView.setTypeface(Typeface.MONOSPACE)` 호출 시 `mRenderer == null`로 발생하던 `NullPointerException` 크래시 수정 (`setTextSize`가 이미 `Typeface.MONOSPACE`로 렌더러를 생성하므로 중복 `setTypeface` 호출 제거 + `update` 시 `mRenderer` null 방어).

## 2026-12-21 (내장 터미널 위로 스크롤 불가 수정, `93c5de7`, CI 성공 · 폰 확인함)

- 원인 1: `TerminalScreen.kt`의 `AndroidView.update`가 세션 변경 여부와 무관하게 매 재구성마다 `view.onScreenUpdated()`를 호출해 Termux `TerminalView`가 `mTopRow = 0`으로 맨 아래로 되돌림
- 원인 2: `agy`·`claude` TUI처럼 스피너·상태 줄이 계속 갱신되는 화면에서도 `TerminalManager.onTextChanged`가 `onScreenUpdated()`를 직접 호출해 위로 올려 읽던 스크롤을 맨 아래로 끌어내림
- 고침(`TerminalScreen.kt`, `TerminalManager.kt`, `TerminalManagerTest.kt`):
  - `AndroidView.update`는 `view.currentSession !== activeSession`일 때만 `attachSession`·`onScreenUpdated()`를 실행하고, `TerminalView` 터치 드래그 시 부모 컨테이너가 가로채지 않도록 `requestDisallowInterceptTouchEvent` 적용
  - `TerminalManager.preservedTopRow` 및 `updateViewPreservingScroll`을 추가해 `topRow == 0`일 때만 자동 스크롤하고, `topRow < 0`으로 위로 올려둔 상태에서는 새로 밀려난 줄 수(`scrollCounter`)만큼 보정해 읽던 줄을 유지 (`TRANSCRIPT_ROWS`도 4000줄로 확대, 키 입력·보조키 전송 시에만 맨 아래로 복귀)
- 확인함: CI(`50813175881`) 성공, 로컬 시험(JS·경계 132/132, bridge 51/51, selftest 15/15) 통과, 폰 설치(`base.apk` sha256 `0eeb230d...` 일치, `lastUpdateTime=2026-12-21 22:52:23`, 크래시·ANR 0건) 후 내장 터미널 위로 스크롤 정상 유지 직접 확인 (`debug-reports/t-install-93c5de7.md`)
- 확인 못 함: `main` 병합

## 2026-12-21 (오케 예산 후속 복구·TurnMark 경쟁 수정 및 구형 폴더 UI·adb_selftest 정리, `311f992`, CI 성공 · 폰 확인함)

- 고침(`Transition.kt`, `OrchRuntime.kt`, `CliPtyBridge.kt`, `TaskStateTest.kt`, `OrchRuntimeTest.kt`):
  - **예산 소진 후 후속 요청 복구:** `Transition.kt`에서 `DONE`·`FAILED` 작업에 `InboxAppended`가 들어올 때 `spentTokens >= budgetTokens`이면 새 예산 한 몫(`DEFAULT_TASK_BUDGET_TOKENS`)을 추가 부여. `OrchRuntime.prepareTurnLocked`에서 예산 상한으로 `Spend(0L)` 실패 전이 시 메인 알림 큐(`[작업 실패] <id>: 예산 상한에 닿음`)도 즉시 적재하도록 보완
  - **오케 턴·직접 전송 `TurnMark` 경쟁 수정:** `CliPtyBridge.sendTurn`에서 `turn:<sessionId>` 초기화 시점을 `managed.mutex.withLock` 내부로 이동해 대기 중인 직접 전송이 진행 중인 오케 턴 기록을 먼저 지우지 않도록 방지
- 정리(`MainScreen.kt`, `LandscapeSidebar.kt`, `scripts/adb_selftest.py`, `tests/selftest/test_adb_selftest.py`):
  - **구형 폴더 메인 UI 잔재 제거:** `MainScreen.kt`·`LandscapeSidebar.kt`에서 미사용 `activeFolderKey`·`expandedFolderKey`·`FolderGroup` 렌더링·하위 폴더 트레이를 제거하고, `orchV2Host.answerReady`가 항상 `false`인 `folderMainInView` 대신 `!(isAppForegroundState && activeSessionId == folderSessionId)`를 쓰도록 수정해 보고 있는 세션에 완료 `✓` 배지가 잘못 뜨던 버그도 함께 해소
  - **`adb_selftest.py` 현행화:** `adb devices` 자동 탐색 및 `mbta-phone-check/check.sh` 폴백 추가, `session_of` 제목 매칭으로 `adbtest-main`/`adbtest-sub1` 앞 8자 충돌 해결, 삭제된 오케 v1(`flow`/`limit-inject`/`tidy-run`)·`8765` 브리지 검사를 `v2-status`·세션 전환/정리·접근성 `8766` 검사로 교체
- 확인함: CI(`50813175881`) 단위 시험·APK 통과, 로컬 시험(JS·경계 132/132, bridge 51/51, selftest 15/15) 통과, 폰 설치 후 `python3 scripts/adb_selftest.py` 6개 시나리오 20/20 통과(실패 0, 건너뜀 0) 및 덤프 정상·크래시·ANR 0건 확인 (`debug-reports/t-install-93c5de7.md`)
- 확인 못 함: `main` 병합, 예산 상한 소진 후 후속 요청 및 `TurnMark` 동시 경쟁 실기기 재현

## 2026-12-21 (백그라운드 동기화·자동 슬립·오케 통합 결함 수정 및 실기기 근본 검증 완료, `f2c388c`..`24412f2`, CI 성공 · 폰 확인함)

- 배경: 2026-12-21 오후 작업(`657746f..7769a2d`) 점검에서 확인된 결함 7건(`f2c388c`)과 실기기 검증 중 추가 발견한 근본 원인 3건(`7896fc8`·`e7881c7`·`24412f2`)을 연속 수정·CI 빌드·실기기 검증
- 고침(`ProgressText.kt`, `RemoteMerge.kt`, `LocalWorkspaceOps.kt`, `CliPtyBridge.kt`, `AgyStreamParser.kt`, `MainActivity.kt`, `MainScreen.kt`, `SessionPane.kt`, `SessionStatusBadge.kt`):
  - **완료 답 진행 중 오판 수정 (`f2c388c`):** `isBackgroundProgressMessage`를 `model/ProgressText.kt`로 공통화해 토큰이 없고 본문 없이 `⏳ 작업 진행 로그:`로 시작하는 진행 전용 말풍선만 작업 중으로 판정 (`SessionStatusBadge`·`SessionPane`·`MainScreen` 3곳 통일)
  - **`RemoteMerge` 완료 메타 보존 (`f2c388c`):** 본문 비교 시 완료된 로컬 답 뒤의 `\n\n⏳ 작업 진행 로그:`를 제외하고, 교체 시에도 본문이 같은 완료 로컬 말풍선은 기존 `id`·작업 로그·토큰·모델명을 유지해 A2UI 잠금·질문 무시·작업 로그 증발 방지
  - **Claude 오케 플래너 턴 필터 (`f2c388c`):** `LocalWorkspaceOps.fetchLocalSessionMessages`에서도 `너는 폴더 메인(오케 v2 플래너)이다.` 및 `[위키 조회 결과` 턴을 건너뛰어 오케 종료 후 로그 동기화 시 JSON 원문 오염 방지
  - **백그라운드 작업 슬립 보호 (`f2c388c`·`7896fc8`):** `CliPtyBridge.ManagedPty.hasActiveBackgroundTasks`를 턴 종료 시점에 즉시 갱신하고 `sleepIdleSessions`·`onTrimMemory`가 백그라운드 실행 중·오케 활성 세션을 폴링 전에도 보호
  - **비활성 탭 백그라운드 자동 폴링·완료 배지(`✓`)·공백 유지 (`e7881c7`·`24412f2`):** `MainScreen.pollViewed`가 백그라운드 작업 중인 비활성 CLI 탭도 1.5초 주기로 함께 폴링하고, `applyFetched`가 비활성 탭의 새 완료 답에 `unreadDoneSessions`(`DONE_NEW`)을 설정. `AgyStreamParser`에 `awaitingBgWakeupReply`를 추가해 `SYSTEM_MESSAGE`(태스크 완료)와 후속 `PLANNER_RESPONSE` 사이 2~5초 공백 동안 조기 완료·폴링 중단을 방지
  - **세로 탭 오케 배지 & AI 전환 `savedCliId` 정리 (`f2c388c`):** 세로 상단 탭·폴더 서브 탭에 `isV2Busy`·`hasV2Question`·`hasActiveBackgroundTasks` 반영, `CliPtyBridge.savedCliId` `kind` 일치 확인 및 `changeSessionAi` 연결 변경 시 이전 브리지 저장 ID 정리
  - **`runningBgTasks` 정리 보강 (`f2c388c`):** 데몬(`IsDaemon: true`) 제외, ID 끝 구두점 정리, `manage_task(kill)`·`manage_subagents(kill/kill_all)`·종료 메시지 해제 처리 및 `CliPtyBridge` 질문 닫힘 파서 통일
- 확인함: CI 4회 연속 성공(`50791002994`·`50798569941`·`50802278862`·`50805727297`, 단위 시험·JS·경계·APK 전부 통과). 실기기 설치(`24412f2`, `base.apk` sha256 `1c6350e0...` 일치, `lastUpdateTime=2026-12-21 22:04:26`, 크래시·ANR 0건) 후 확인:
  - Antigravity(`run_command(pwd)`)·Claude Code(`Bash(pwd)`) 완료 답 `badge=IDLE` 전이 및 12초 폴링·탭 전환 후 ID·토큰(`20992`/`83060`)·`⏳ 작업 진행 로그:` 100% 보존, 세션 키 격리 (`debug-reports/t-install-f2c388c.md`)
  - 비활성 탭(`adbtest-sub1`) 백그라운드 태스크(`sleep 20 && echo BG-DONE-FINAL`) 자동 폴링(`badge=WORKING`, `🔄 백그라운드 실행 중:`) → `TRIM_MEMORY_RUNNING_LOW` 생존(`2→2`, `foreground=False` 폴링 전 포함) → `SYSTEM_MESSAGE` 공백 유지(`🔄 백그라운드 결과 확인 중...`, `badge=WORKING`) → 비활성 탭 `BG-DONE-FINAL 완료` 자동 동기화 및 `badge=DONE_NEW(✓)` → 탭 진입 시 `IDLE` 복귀 (`debug-reports/t-install-24412f2.md`)
- 확인 못 함: `main` 병합, 세로 화면 오케 v2 실행 중 탭 배지 및 A2UI 카드 텍스트 길게 눌러 선택·복사 육안 조작

## 2026-12-21 (Antigravity CLI 를 인터랙티브 TUI + `transcript.jsonl` 구조화 읽기 방식으로 전환, 버전 그대로)

- 배경: `agy` 가 비대화형 `stream-json`(print 모드)으로 실행되면서 `/resume` 등 TUI 전용 슬래시 명령이 차단됨(`print mode has no conversation picker`)
- 변경(`CliPtyBridge.kt`, `DirectCliClient.kt`, `AgyStreamParser.kt`, `CliTuiParser.kt`, `SessionPane.kt`, `AgyStreamParserTest.kt`, `CliTuiParserTest.kt`, `docs/ARCHITECTURE.md`):
  - `agy` 를 다시 `CliPtyBridge` 백그라운드 인터랙티브 TUI(PTY)로 상주 실행(`ensureRunning`·`syncSlashPrefix` 복구, `DirectCliClient.runAgyStream` 제거)
  - TUI 화면 긁기 대신 Claude 와 동일하게 `~/.gemini/antigravity-cli/brain/<id>/.system_generated/logs/transcript.jsonl` 에서 원문 답변·토큰·도구 로그·완료 여부를 읽어 스크롤백 밀림·120컬럼 줄바꿈 깨짐 방지
  - 새 `agy` 대화 시작·`/resume` 으로 다른 대화 전환·동시 세션에서도 `USER_INPUT`(`<USER_REQUEST>`) 매칭으로 활성 `conversationId` 를 자동 추적·저장(`savedAgySession`·`TurnMark("agy:<id>")`)
  - `CliTuiParser` 에 `agy` 의 `> ` 커서·`/` 자동완성 드롭다운 분리·`/resume` 비동기 로딩 대기(`isOverlayLoading`)·페이지 표시/Effort 슬라이더 경계 처리 추가
- 확인: JS·경계(131/131)·bridge(51/51) 로컬 시험 통과, 실기기 `agy` TUI(PTY) `/resume`·`/model`·`/`·`--conversation`·브래킷 페이스트·`transcript.jsonl` 실시간 기록 동작 검증 완료. Kotlin 컴파일(CI 필요)·앱 재설치 폰 확인 없음

## 2026-12-21 (내장 터미널 하단 키 바에 SHIFT·ENTER 추가 및 붙여넣기 버튼 제거, 버전 그대로)

- 변경(`TerminalScreen.kt`, `TerminalManager.kt`, `TerminalManagerTest.kt`): 하단 보조 키 바에서 `붙여넣기` 버튼을 제거(터미널 길게 누르기 붙여넣기는 유지)하고 `SHIFT`(토글)와 `ENTER` 버튼을 추가 (`[📎] | ESC | TAB | CTRL | ALT | SHIFT | ← | ↓ | ↑ | → | ENTER`)
- 조합 키 지원(`extraKeySequence`, `readShiftKey`): `SHIFT+TAB`(`\u001B[Z`), `SHIFT+ENTER`(`\n` 줄바꿈), `ALT+ENTER`(`\u001B\r`), `SHIFT/ALT/CTRL+방향키`(`\u001B[1;mod[A-D]`), 소프트 키보드 1회성 `SHIFT` 입력 지원
- 확인: JS·경계(131/131)·bridge(51/51) 로컬 시험 통과, Kotlin 컴파일(`TerminalManagerTest` 포함, CI 필요)·폰 확인 없음

## 2026-12-21 (Antigravity `auto` 권한 모드에서 `--dangerously-skip-permissions` 제거 및 로컬 스마트 가드 적용, 버전 그대로)

- 고침(`AgyStreamParser.kt`, `CliPtyBridge.kt`, `AgyStreamParserTest.kt`): Antigravity 연결의 `permissionMode == "auto"` 가 `--dangerously-skip-permissions` 를 자동으로 붙이던 것을 `--mode accept-edits` 로 변경 (`skipPermissions` 빨간 방패 또는 `bypassPermissions` 에서만 `--dangerously-skip-permissions` 유지)
- 환경(저장소 밖): `~/.local/bin/ai_auto_guard.py` + `~/.gemini/config/hooks.json` + `~/.claude/settings.json` `PreToolUse` 가드(작업폴더 내부 무확인, 외부 쓰기만 확인, 파괴·비밀 차단) 및 `~/.local/bin/mbta-auto-trust.py` + `~/.bashrc`·`~/.profile` 폴더 신뢰 자동 등록 적용
- 확인: 가드 단위 시험(`test_ai_auto_guard.py` 8/8)·JS/경계(131/131)·bridge(51/51) 통과, 실제 `claude -p` 및 `agy --output-format stream-json --mode accept-edits`에서 `$(ps -ef | wc -l)` 복합 명령이 `PreToolUse` 가드로 경고·팝업 없이 자동 실행됨 확인. Kotlin 컴파일(CI 필요)·앱 재설치 폰 확인 없음

## 2026-12-21 (내장 터미널 상단·하단 바 정리 및 채팅 입력창 여백 축소, 버전 그대로)

- 삭제(`TerminalScreen.kt`): 터미널 상단 바의 `/sdcard` 바로가기·`A-`·`A+` 버튼(핀치 줌은 유지)과 하단 보조 키 바의 `Ctrl+C`·`/`·`-`·`|`·`~` 버튼 제거
- 여백 축소(`TerminalScreen.kt`, `SessionPane.kt`): Material3 기본 48dp 최소 터치 영역 확장(`LocalMinimumInteractiveComponentSize`)을 해제하고 상하 패딩을 줄여 터미널 상단 탭 바·하단 보조 키 바와 채팅 목록-입력창 사이 여백을 축소
- 확인: JS·경계·bridge 로컬 시험 통과, Kotlin 컴파일(CI 필요)·폰 확인 없음

## 2026-12-20 (내장 터미널 하단 키 바 맨 왼쪽 파일·사진 첨부 버튼 추가, 버전 그대로)

- 기능: 내장 터미널(`TerminalScreen.kt`, `Termux 터미널` 세션 및 `>_` 화면 공통) 하단 보조 키 바 맨 왼쪽(`ESC` 앞 고정)에 파일첨부(`📎`) 버튼을 추가
- 동작: 사진·파일을 하나 또는 여러 개 고르면 `~/.mbta-uploads` 에 안전한 파일명(공백·셸 메타문자 제거, MIME 확장자 보정)으로 복사하고 절대 경로를 현재 터미널 입력에 바로 넣음. 클립보드에 이미지 URI 가 있을 때 `붙여넣기` 도 같은 경로로 자동 저장·입력 지원 (`TerminalManager.kt`)
- 확인: `TerminalManagerTest` 추가. JS·경계·bridge 로컬 통과, CI 빌드 확인 예정, 폰 확인 없음

## 2026-12-20 (오케 메인 Antigravity 전환 시 세션 ID 불일치·작업 폴더 폴백 수정, 22e9b1e, CI 성공 · 폰 확인함)

- 원인 1: Claude→Antigravity 로 전환한 폴더 메인(`mbta 메인창`)의 `tasks/_main.json` 에 예전 Claude 세션 ID(`3be64033-...`)가 남아 있을 때, `DirectCliClient.runAgyStream` 이 `agyBrainDir` 존재 여부를 확인하지 않고 그대로 `--conversation` 으로 넘겨 `conversation not found` 오류로 즉시 실패
- 원인 2: `OrchV2Engine.turn` 이 `newConversation=false` 일 때 `cwd=""` 를 넘겨, 아직 `savedAgySession` 이 없는 폴더 메인에서 작업 폴더(`~/mbta`) 대신 홈(`~`)으로 실행됨
- 고침: `AgyStreamParser.resolveResumeId` 를 추가해 `agyBrainDir` 에 실제로 존재하는 ID만 `--conversation` 으로 이어가도록 방어. `OrchV2Engine.turn` 이 항상 `session.effectiveWorkDir()` 를 넘기고 `DirectCliClient.runAgyStream` 도 `savedSession` 폴더 폴백을 지원
- 확인함: `22e9b1e` 로 `fix/orch-debug` 푸시, CI(run `50641962014`) 성공(`AgyStreamParserTest.resolveResumeId_*` 포함 전체 단위 시험·JS·APK 통과). 폰 설치(`MbtA-22e9b1e.apk`, sha256 일치, 크래시·ANR 없음) 후 실제 `mbta 메인창`(옛 Claude ID `3be64033-...` 잔존 상태)에서 오류 없이 `~/mbta` 경로·`stream-json` 실행·`MainReply` 파싱·새 `agy` 대화 저장 확인
- 확인 못 함: `main` 병합, 오케 워커 실행→게이트→머지 전체 라운드, `agy` 컨텍스트 압축 재현, 앱 재시작 중 `reattach`/`recoverTurn`

## 2026-12-20 (Antigravity CLI 구조화 전환·TUI 안전망·모델명/목록·WIKI+ 멀티라인 수정, 5fd0453·3d3ff43, main 병합·CI 성공 · 폰 확인함)

- 원인 1: `agy` 가 대화 기록 파일 대신 VT100 스크롤백(2000줄)의 0번 줄 단순 prefix 비교(`CliTuiParser.extractTurnReply`)에 의존해, 링 버퍼 밀림이나 TUI 리렌더링 시 과거 대화 전체가 답변으로 들어오고 120컬럼 강제 줄바꿈으로 A2UI·`[[WIKI+ ...]]` 가 깨짐
- 원인 2: `agy` 는 `cliSessionId` 가 비어 650ms 완료 대기 + 미수신 차단 누락(`recorded == false`) 상태이고, `BRAILLE_SPINNERS`·`isActiveWorkingLine` 에 7점 스피너(`⣾⣽⣻⢿⡿⣟⣯⣷`)와 `esc to cancel` 이 빠져 대용량 붙여넣기·압축·장기 작업 중 조기 종료됨. 이때 `takeLast(60)` 폴백이 `Antigravity CLI` 시작 로고를 저장하거나 다음 턴에 이전 답이 합쳐짐
- 원인 3: "Agy 로컬" 프리셋(`SettingsScreen.kt`)이 잘못된 모델명 `"Gemini 4 Neon (Medium)"` 을 저장해 매 턴 경고 후 `Gemini Neon (High)` 로 폴백되고, `Connections.kt` 모델 목록에도 `gemini-helium-*`·`gemini-pro-orchestrator-neon` 등이 누락됨
- 고침 (근본): `agy` 실행을 PTY 화면 긁기에서 `agy --output-format stream-json` + stdin + `--conversation` 기반으로 전환(`terminal/AgyStreamParser.kt`, `DirectCliClient.kt`). 유휴 `agy` PTY 선기동을 막고, 독립 실행 스코프 + `transcript.jsonl` 파싱으로 백그라운드 완료 알림(`watchTurn`)·이어받기(`reattach`/`recoverTurn`) 지원. `AgyStreamParser.normalizeModel` 로 기존 저장된 표시명/오타 모델명도 실제 CLI ID로 보정
- 고침 (안전망·모델·위키): `CliTuiParser` 에 꼬리 앵커 탐색(`findDeltaLines`)·`takeLast(60)` 제거·`>`·`›`·7점 브라유 스피너·`esc to cancel`·Antigravity 배너 필터 추가. `SettingsScreen.kt` 프리셋 모델을 `gemini-4-neon-medium` 으로 고치고 `Connections.kt` 모델 목록 갱신. `WikiLookup.records` 가 여러 줄 `[[WIKI+ ...]]` 블록도 파싱하도록 개선
- 확인함: `5fd0453` 으로 `fix/orch-debug` 푸시, CI(run `50636620415`) 성공(`AgyStreamParserTest`·`CliTuiParserTest`·`WikiLookupTest` 포함 전체 단위 시험·JS·APK 통과). 폰 설치(`MbtA-5fd0453.apk`, sha256 일치, 크래시·ANR 없음) 후 임시 Antigravity 세션에서 유휴 PTY 미기동, `"Gemini 4 Neon (Medium)"` → `gemini-4-neon-medium` 자동 정규화, `stream-json` 1·2차 턴 정상 응답·토큰 기록·````a2ui` 코드 펜스 원문 보존·`--conversation` 대화 이어가기·도구 실행 `⏳ 작업 진행 로그` 분리 저장, 24.7KB 대용량 프롬프트, 멀티라인 `[[WIKI+ projects/MbtA | ...]]` 위키 기록(`[f54]`), `/clear` 초기화, `gemini-helium-medium` 응답, 실제 `transcript.jsonl` ↔ `parseTranscriptTurn` 구조 일치 확인
- 확인 못 함·남은 버그: 오케 메인창 실제 라운드(Claude→Antigravity 전환 시 `_main.json` 의 예전 Claude 세션 ID로 `--conversation` 호출 오류 및 `cwd=""` 홈 폴백 버그 2건 발견, 후속 수정 필요), `agy` 컨텍스트 압축 재현, 앱 재시작 중 `reattach`/`recoverTurn`

## 2026-12-20 (CLI 가 signal 9 로 죽고 '완료'로 보이던 문제, ec5eb67, CI 성공)

- 원인 1: `gh` 를 실행할 때마다 `dbus-daemon` 이 1개씩 남음(폰에서 재현). 20개 넘게 쌓여 안드로이드 자식 프로세스 한도(32)를 넘고 `Trimming phantom processes` 로 CLI 가 죽음(logcat)
- 원인 2: 답이 끝나기 전에 CLI 가 죽어도 남은 화면 글을 답으로 저장
- 고침: 앱 터미널 환경에 `DBUS_SESSION_BUS_ADDRESS=disabled:`. 끝나기 전에 죽으면 오류와 '다시 시도'로 표시
- 폰 설정(코드 아님): `settings put global settings_enable_monitor_phantom_procs false` (되돌리기: `settings delete global settings_enable_monitor_phantom_procs`), `~/.claude/settings.json` 의 env 에 같은 DBUS 값
- 확인: ec5eb67 로 fix/orch-debug 에 푸시, CI(run 50627004323) 성공. main 미병합, 폰 확인 없음

## 2026-12-20 (끝난 답에 '앱이 다시 시작되어 작업이 중단되었습니다'가 붙던 문제, ec5eb67, CI 성공)

- 원인: 끝난 CLI 답에도 '⏳ 작업 진행 로그' 가 붙는데, 화면을 다시 만들 때 이 문구를 진행 중으로 봄. 경고를 붙이면서 작업 로그도 지움
- 고침: 토큰 수가 있는(답을 다 받은) 글은 중단으로 바꾸지 않음. 이미 붙은 경고는 화면을 다시 만들 때 지움 (지워진 작업 로그는 되살리지 못함)
- 확인: 폰에 저장된 대화에서 경고가 붙은 답 10개 모두 토큰 수가 있음. ec5eb67 로 fix/orch-debug 에 푸시, CI(run 50627004323) 성공. main 미병합, 폰 확인 없음

## 2026-12-20 (빨간 방패를 켜면 오케 승인 단계도 자동 승인, a86869b, CI 성공)

- 폴더 메인의 빨간 방패가 켜져 있으면 워커의 승인 단계를 묻지 않고 실행. 켜는 순간 대기 중인 단계도 실행
- 작업 하나에 자동 승인은 5번까지. 넘으면 사용자에게 물음
- 승인 실행기에 워커가 적은 단계 설명을 넘김 (전에는 단계 이름만 받아 두 번 승인하는 일이 있었음)
- 확인: a86869b 로 fix/orch-debug 에 푸시, CI(run 50616409551) 성공. main 미병합, 폰 동작 미확인

## 2026-12-20 (새 세션의 'Git Worktree 분리' 스위치 삭제, Kotlin 컴파일 못 함)

- 새 세션 창에서 스위치와 자동 워크트리 생성을 삭제. 워크트리는 사용자가 채팅으로 명령할 때만 만듦
- 워크트리를 이미 쓰는 세션의 동작은 그대로
- 확인: 코드 검색만. Kotlin 컴파일(CI 필요)·폰 확인 없음

## 2026-12-20 (웹에서 답한 뒤에도 앱에 ? 가 남던 문제, 버전 그대로, Kotlin 컴파일 못 함)

- 원인: 숨은 웹 질문 카드를 다시 읽는 곳이 보고 있는 Remote (계정) 세션뿐이었고, 앱의 허용 버튼도 카드를 닫지 않음
- 고침: 다른 웹 연결과 안 보는 세션의 ? 도 다시 확인. 허용·거부를 누르면 카드를 닫음. 성공 알림 팝업은 없앰
- CI(run 50575494182) 컴파일 오류 고침: `RunningSend.sessionConnId` 를 `String?` 로
- 확인: node 시험 131개 통과. Kotlin 컴파일(CI 필요)·폰 확인 없음

## 2026-12-20 (안 고친 버그 중 오케 메인 4건: 6·9·10·11, 버전 그대로, Kotlin 컴파일 못 함)

- 6: 메인 답 형식 재요청이 통신 오류면 글을 버리던 것을 고침(첫 호출과 같은 보류·재시도). 워커 형식 재요청의 일시 오류도 실패로 세지 않음
- 9: 승인 단계 실행 중에 앱이 꺼지면 다시 시작할 때 '결과 확인 불가' 를 알림과 작업 inbox 에 남김. 단계는 자동으로 다시 실행하지 않음
- 10: '메인 연결이 없음' 같은 설정 오류를 일시 지연으로 보지 않고 한 번 알림. 보낸 글은 보관하고 재시도
- 11: 폴더 메인을 지우거나 비울 때 늘 오케를 취소 (재시도 대기만 있어도)
- 확인: node 시험 131개·selftest 13개 통과. `OrchRuntimeTest` 에 더한 시험 5개는 CI 에서 확인 필요. 폰 확인 없음
- 5·8 은 다른 워커 담당

## 2026-12-20 (답변 중 AI·모델 바꾸기, 버전 그대로, Kotlin 컴파일 못 함)

- "답변이 끝난 뒤 바꿔 주세요" 알림을 없앰. 답변 중에도 AI·모델을 바꾸고, 바꾼 값은 다음 글부터 적용
- 진행 중인 답·정지는 옛 AI 를 씀. 옛 답이 새 설정에 대화 주소·CLI ID 를 덮어쓰지 않음
- 오케 메인이 고른 모델·effort 를 쓰지 않던 것을 고침
- 남은 제한: 답변 중에 AI 종류를 바꾸고 앱이 꺼지면 그 답을 다시 받지 못할 수 있음

## 2026-12-20 (fix/orch-debug 커밋·CI, 버전 그대로, 병합·설치 안 함)

- 아래 2026-12-20 의 "커밋 전" 항목 6개(디버깅 수정: 웹·CLI·대기열·오케, 세션 합치기 제거, 보내기 버튼 2개 복구)를 한 번에 커밋함. 버그별 표는 `~/mbta/debug-reports/final-report.md`
- 세션 합치기 제거에 빠져 있던 `TabScrollTest` 기대값을 고침
- `scripts/adb_selftest.py` 의 앱 패키지 이름을 `com.termux` 로 고침
- CI 1차(커밋 2cc37aa, run 50567420303): 컴파일 통과, 단위 시험 522개 중 1개 실패. `FolderGroupTest` 의 기대값이 메인창 카드 위치를 잘못 적어 고침
- CI 2차(커밋 ae45723, run 50567904956): 성공. JS·구조 시험, Kotlin 단위 시험, 릴리즈 APK 빌드 통과. APK 는 CI 산출물 `MbtA-release-apk` 에만 있고 GitHub 릴리즈는 만들지 않음
- 병합·설치 안 함. 폰에서는 확인하지 않음

## 2026-12-20 (폴더 메인창 보내기 버튼 2개 복구, 버전 그대로, 커밋 전, Kotlin 컴파일 못 함)

- test314(e863433)에서 버튼 하나로 합치며 없앤 '빠르게 보내기'(`sendDirect`)를 사용자 요청으로 되살림. 입력한 글이 있으면 '오케 보내기'·'빠르게 보내기'가 함께 보임. 질문 답의 '전송'도 직접 보냄
- 예전에는 대기열에 들어간 직접 전송 글이 꺼낼 때 오케로 갔음. 이제 직접 보냄
- 남음: 메인 AI 의 오케 턴과 직접 전송이 같은 세션에서 겹칠 때의 동작 확인
- 확인: Kotlin 컴파일·단위 시험(CI 필요)·폰 확인 없음

## 2026-12-20 (fix/orch-debug 웹 자동화 수정, 커밋 전, CI·폰 확인 전)

- 첨부에 실패해도 성공으로 처리하던 것, 답변 중 /clear 를 하면 전송이 끝나지 않던 것, 새 대화가 예전 화면 규칙에 고정되던 것 수정. 근거는 `~/mbta/debug-reports/final-report.md`.

## 2026-12-20 (같은 폴더 세션 합치기 제거, 버전 그대로, 커밋 전, Kotlin 컴파일 못 함)

- 오케 폴더의 세션을 "이름 (N)" 묶음으로 합치지 않음. 세션마다 카드가 있고, 메인창은 "이름 오케" 카드로 엶
- 알림·앱 시작은 그 세션을 엶(메인 자신일 때만 메인창). 서브 화면 '← 메인' 줄을 없앰
- 저장 형식은 그대로. 이미 저장된 세션은 업데이트 뒤 따로 보임
- 남음: 늘 비게 된 폴더 펼침 코드(`expandedGroup` 탭 줄, `visibleExpandedFolder`, `syncedExpandedFolder`, `folderBodyTarget`) 정리
- 확인: Kotlin 컴파일·단위 시험(CI 필요)·폰 확인 없음

## 2026-12-20 (대기열·알림·서비스 결함 4건 수정, 버전 그대로, 커밋 전, Kotlin 컴파일 못 함)

- '답 이어받는 중'이 새로고침·폴링에서 확정되면 기다리던 대기열을 이어 보냄
- 시스템이 다시 만든 빈 서비스는 바로 끝남. 화면 작업이 끝나도 자동 압축은 끊지 않음
- 정지 뒤 대기열은 CLI 중지가 끝난 다음에 보냄
- 확인: JS·경계 121, selftest 13 통과. Kotlin 컴파일·단위 시험(CI 필요)·폰 확인 없음

## 2026-12-20 (CLI 실행·대화 기록 결함 4건 수정, 버전 그대로, 커밋 전, Kotlin 컴파일 못 함)

- 불러온 Claude 대화에 글을 보내면 `--resume` 으로 이어감. 세션의 작업 폴더는 기록의 `cwd` 를 씀. 수정 전에 이미 불러온 세션에는 적용되지 않음
- 화면을 다시 만든 뒤 CLI 가 답하는 중이면 끝까지 지켜봄(진행·질문 포함). 그동안 선행 실행은 CLI 를 바꾸지 않음
- 불러온 기록에서 CLI 내부 글을 빼고, 한 턴의 답은 말풍선 하나로 합침
- 되받은 오케 답에는 작업 로그를 붙이지 않음(`turn:<id>` 에 toolLog 저장)
- 확인: JS·경계 119, selftest 13 통과. Kotlin 컴파일·단위 시험(CI 필요)·폰 확인 없음

## 2026-12-20 (오케 v2 결함 5건 수정, 버전 그대로, 커밋 전, Kotlin 컴파일 못 함)

- git 저장소가 아닌 폴더: scope 검사를 건너뜀(시작 때 저장소였다가 사라지면 반려). 커밋 없는 저장소는 빈 트리 기준. scope 가 없으면 diff 를 조회하지 않음
- 예산 상한에 닿은 턴의 보고도 메인에 전함(상태는 failed, 게이트·머지 안 함)
- 워커·승인 실행의 CLI 세션 이름에 폴더 id 를 넣음. 설치 때 실행 중이던 작업은 이어받기에 실패하고 재시도할 수 있음
- 오케 호출에 `cliSessionId` 를 돌려줌. 메인 교체는 `newConversation` 으로 새 대화를 시작하고, 실패한 턴의 줄은 다시 보냄. 일반 대화에는 채우지 않음
- 첫 실행 때 이미 있던 변경(파일 해시)은 scope 이탈로 보지 않음
- 확인: JS·경계 119, selftest 13 통과. Kotlin 컴파일·단위 시험(CI 필요)·폰 확인 없음
- 남음: 예산 실패 뒤 후속 글은 여전히 바로 실패함

## 2026-12-20 (test380 폰 확인)

- 확인함: 카드 버튼 잠금 기록, 웹에 글 그대로 전송, 웹 코드 블록 들여쓰기, 긴 질문 글이 질문 칸에 모두 보임, 파일 카드 내려받기, 앱을 닫은 뒤(`am stack remove`) CLI 완료 알림.
- 확인 못 함: 웹 답 위키 자동 저장 결과, `!` 표시. Gemini 웹(Neon 모드) 답이 약 5분 걸리는 원인.

## 2026-12-20 (0.8.72-test381, versionCode 508, 폰 확인 전)

- CLI 가 글을 받지 못했는데 터미널 화면(시작 로고·이전 대화)이 답으로 저장되던 문제 수정. 화면이 잠잠해진 뒤에 보내고, 입력칸에 남으면 엔터를 다시 누르고, 그래도 대화 기록에 없으면 "다시 보내 주세요" 를 보임.

## 2026-12-20 (0.8.72-test380, versionCode 507, 폰 확인 전)

- 질문 앞 설명이 화면에 안 보일 수 있어(대화 기록에 답 본문이 아니라 생각 기록으로만 남은 사례), CLI 를 켤 때 설명을 질문 문구에 넣으라는 안내를 덧붙임. 질문창의 질문 칸 높이 80dp → 180dp.

## 2026-12-20 (0.8.72-test379, versionCode 506, 폰 확인 전)

- 카드의 보내기 버튼은 한 번 누르면 잠기고 앱을 다시 켜도 유지. 같은 버튼 글은 대기열에 겹쳐 넣지 않음(설치 뒤 같은 지시가 저절로 다시 가던 문제).

## 2026-12-20 (0.8.72-test378, versionCode 505, 폰 확인 전)

- 웹 답의 코드 블록에서 들여쓰기가 사라지고 언어 이름이 블록 밖에 붙던 문제 수정(Gemini 웹 실제 답에서 확인).

## 2026-12-20 (0.8.72-test377, versionCode 504, 폰 확인 전)

- 질문 앞의 설명을 작업 진행 로그가 아니라 본문에 보임.
- 최근 앱에서 밀어 닫아도 CLI 답이 끝나거나 선택을 기다리면 알림(`AgentKeepAliveService` 가 지켜봄). 웹·API 는 화면과 함께 끝남.

## 2026-12-20 (0.8.72-test376, versionCode 503, 폰 확인 전)

- 백그라운드 서비스를 켜자마자 끄면 앱이 죽던 문제 수정(폰 로그 12-19 23:28, 12-20 00:03).

## 2026-12-19 (0.8.72-test375, versionCode 502, 폰 확인 전)

- 정리(동작 변화 없음): 꺼져 있던 폰 원격 기능(`TermuxRemote`, `PhoneRemoteOption`, `mbta-rc.sh`·`mbta-agy.sh`)과 부르는 곳이 없던 함수(예전 1회 실행 CLI 코드 포함) 삭제, `GitBridgeClient` → `WorkspaceClient`.

## 2026-12-19 (0.8.72-test374, versionCode 501, 폰 확인 전)

- 탭·폴더의 `!` 를 사용량 조회 값의 5시간·주간 한도 소진일 때만 띄움. 답 오류·오케 실패로는 띄우지 않음.

## 2026-12-19 (0.8.72-test373, versionCode 500, 폰 확인 전)

- 채팅의 기기 파일 카드(미리보기·다운로드)를 브리지 대신 앱이 직접 읽음. 홈·공용 저장소 아래의 산출물 확장자만 열고 숨김 파일·폴더는 막음(`network/LocalFileRules.kt`).

## 2026-12-19 (0.8.72-test372, versionCode 499, 폰 확인 전)

- Termux 브리지 서버(`scripts/mbta-bridge.py`, 시험, `assets/mbta-bridge.sh`)와 앱의 브리지 HTTP 경로, 호출되지 않던 `ui/ReconnectBar.kt` 를 삭제.
- 남음: 폰 원격(`TermuxRemote`·`PhoneRemoteOption`)은 유지. 채팅의 로컬 파일 카드(`FileDownloader.bridgeUrl`)는 아직 브리지 주소를 써서 동작하지 않음.

## 2026-12-19 (0.8.72-test371, versionCode 498, 폰 확인 전)

- A2UI 템플릿 목록(`children: {componentId, path}`) 지원, 목록 항목에 값을 쓸 때 다른 항목이 사라지지 않게 함.

## 2026-12-19 (0.8.72-test370, versionCode 497, 폰 확인 전)

A2UI 점검에서 고친 것: 데이터 경로 없는 입력칸에 글이 안 써짐, 여러 줄 메시지가 이어 붙으면 형식 오류, createSurface 의 dataModel 무시, 링크 열기 버튼 무반응, Row 안 글이 안 접히고 탭·차트가 깨짐, 버튼 안에 글이 겹겹이면 동작 이름이 보임, Modal 을 버튼으로 열면 안 열림, 빈 선택도 "전송됨" 표시. 남음: 데이터 목록을 반복해 그리는 템플릿 목록은 미지원.

## 2026-12-19 (0.8.72-test369, versionCode 496, 폰 확인 전)

- 웹 AI 에는 내가 쓴 글 그대로 보냄 (A2UI 안내·프로젝트 컨텍스트·위키 안내를 붙이지 않음).
- Claude CLI 에는 A2UI 안내를 켤 때 한 번만 지시(`--append-system-prompt`).
- 웹 답 자동 저장: 200자 이상 답에서 남길 사실만 Claude 가 위키에 저장(설정에서 끔, 기본 켜짐·Haiku).

## 2026-12-19 (0.8.72-test368, versionCode 495, 폰 확인함)

폰에서 확인: 위키 화면 목록, 문서 저장(MD, Haiku), CLI 의 위키 검색 도구, 폴더 신뢰 자동 허용을 끈 상태의 카드·입력 막기·승인 후 해제.

- 설정의 "문서 저장" 을 브리지 대신 Claude CLI 한 번 실행으로 바꿈(`terminal/WikiIngest.kt`, PDF·MD·TXT 는 CLI 가 읽고 DOCX·PPTX 는 글자를 뽑아 넘김). 원문 보관·검색(RAG)은 없앰.
- 문서 저장에 쓸 모델을 설정에서 고름.

## 2026-12-19 (0.8.72-test367, versionCode 494, 폰 확인 전)

- wiki 를 브리지 없이 동작하게 함: `scripts/mbta_wiki_cli.py`(브리지에서 분리)를 앱 자산에 담아 내장 터미널의 python 으로 실행(`terminal/WikiLocal.kt`). Claude CLI 에는 MCP 도구로 연결. python 이 필요함(`pkg install python`).
- 남음: 웹 답 자동 저장, 문서 저장(`wikiIngest`, 아직 브리지 필요), 브리지 삭제.

## 2026-12-19 (0.8.72-test366, versionCode 493, 폰 확인 전)

- 설정에 "폴더 신뢰 자동 허용"(기본 켜짐) 추가. 끄면 신뢰 카드를 띄우고 승인 전에는 입력창을 막음 (오케 워커·내부 호출은 늘 자동 승인).
- 자동 승인한 뒤에도 신뢰 카드가 남던 문제 수정.

## 2026-12-19 (0.8.72-test365, versionCode 492, 폰 확인 전)

- `chat/A2UiParser.kt`: `createSurface` 안에 `components` 를 넣은 카드가 "형식 오류" 로 뜨던 문제 수정 (오케 승인 카드에서 발견).

## 2026-12-19 (0.8.72-test364, versionCode 491, 폰 확인함)

폰에서 확인: 마크다운 저장, 앱 업데이트·effort 변경 뒤 대화 이어짐, 질문 패널 답·건너뛰기, 권한 동의 카드, 답 중 앱을 닫았다 열어 답 복구(다시 열기 전에 답이 끝난 경우), 오케 워커가 파일을 만들고 커밋은 차단.

남은 것: 최근 앱에서 밀어 닫으면 완료 알림이 안 옴(그대로 두기로 함). 질문 앞의 설명이 작업 진행 로그에 들어감. 질문 답이 CLI 에 붙여넣은 글로 전달됨. 답을 쓰는 중에 다시 여는 경우는 확인 안 함.

- CLI 의 질문(AskUserQuestion)을 메뉴 카드 대신 질문 패널로 띄움 — 질문은 대화 기록에서 읽고, 답은 Esc 로 질문창을 닫은 뒤 글로 보냄.
- 권한 건너뛰기 동의 창 카드에 제목을 붙임. 동의는 사용자가 한 번 직접 눌러야 함.
- 답 본문의 `Thinking…`·`esc to interrupt` 문구를 작업 중으로 읽어 "보내는 중" 이 남던 문제 수정.

## 2026-12-19 (0.8.72-test363, versionCode 490, 폰 확인 전)

- `terminal/CliPtyBridge.kt`, `DirectCliClient.kt`: 오케 워커의 커밋·푸시 차단(noShip)이 터미널 실행에 전달되지 않던 문제 수정 — Claude 는 `--disallowedTools`(`git -C … commit` 형태 포함), 그 밖의 CLI 는 글로 알림.
- `terminal/ClaudeTranscript.kt`(새 파일): Claude 의 답·도구 호출·완료를 화면 글자가 아니라 대화 기록(`.jsonl`)에서 읽음. `--session-id`/`--resume` 으로 설정을 바꾸거나 앱을 다시 켜도 대화를 이어 감. `ClaudeTranscriptTest` 추가.
- `network/AiApiClient.kt`: 앱을 다시 켠 뒤 빈 글을 CLI 에 보내던 문제 수정 — 기록에 남은 답만 가져옴.
- 답을 만드는 중이거나 선택 창이 떠 있으면 PTY 를 끊거나 취소 키를 보내지 않음. 워커·내부 호출의 PTY 는 끝나면 닫음. 세션 삭제·대화 비우기는 이어갈 대화도 지움.

## 2026-12-19 (0.8.72-test362, versionCode 489, CI·폰 확인 전)

- `ui/SessionPane.kt`: CLI 답의 주소 카드에 조사(`…/device에`)가 붙던 문제 수정 — 영문·숫자 뒤에 바로 붙은 한글은 주소에서 뗌. `FileRefTest` 시험 1개 추가.

## 2026-12-19 (0.8.72-test361, versionCode 488, CI·폰 확인 전)

- `terminal/CliTuiParser.kt`: 번호를 매긴 대화 글(내 글·AI 답)이 `CLI 메뉴` 카드로 뜨고 누르면 동작하지 않던 문제 수정 — 대화 입력창이 화면에 있으면 메뉴로 판정하지 않음. `CliTuiParserTest` 시험 3개 추가.

## 2026-12-19 (0.8.72-test360, versionCode 487)

- `terminal/CliPtyBridge.kt`: Claude Code CLI 시작 시 홈 폴더·새 폴더 신뢰 프롬프트(`This is your home folder... / Yes, I trust this folder`)가 떠서 `No, exit`에 걸리거나 오케스트레이터 메인 답 형식 오류로 진행이 막히던 문제를 `Yes, I trust this folder` 자동 선택·통과 처리로 수정.

## 2026-12-19 (0.8.72-test359, versionCode 486)

- `ui/FolderMainPickerDialog.kt`, `ui/SettingsScreen.kt`, `ui/MainScreen.kt`, `data/AppPrefs.kt`: 오케스트레이터 역할·트랙별 모델 선택에 Effort 선택을 추가하고, `SettingsScreen`의 중복 워커 모델 UI를 `AiModelPickerBody` 한 곳으로 통일.
- `ui/SessionPane.kt`, `ui/A2UiBlock.kt`: URL 카드의 삼성인터넷 `I` 버튼(`ActionSquareBadge("I")`)을 유지·복구하고, CLI/웹 진행 로그·SYSTEM·USER 메시지까지 URL 카드를 확장(최대 10개)하며 행 전체 클릭 및 A2UI 링크도 삼성인터넷(`com.sec.android.app.sbrowser`)으로 열리도록 통합.
- `agent/AgentGateway.kt`, `chat/QuickReplies.kt`, `webview/WebQuestionActions.kt`, `ui/SessionPane.kt`: Gemini/Claude/ChatGPT 웹의 권한 승인 카드(허용·자동 허용·항상 허용·거부 등)를 `readWebQuestion` + `questionWatch`로 감지해 앱 내 승인 버튼으로 표시하고, 빨간 방패 자동허용 시 아이콘 텍스트 제거 + `fullClick`으로 실제 클릭되도록 수정.

## 2026-12-19 (0.8.72-test358, versionCode 485)

- `model/Connections.kt`, `ui/NewSessionDialog.kt`, `ui/SettingsScreen.kt`, `ui/FolderMainPickerDialog.kt`: AI 연결 표시 이름을 `AI이름 (WEB, 계정이름)` / `AI이름 (CLI)` / `AI이름 (API)` 양식으로 설정·세션 추가·AI 바꾸기 전체 통일하고, 각 AI 이름 앞에 `ProviderMarkIcon` 마크를 추가.
- `ui/SessionPane.kt`, `ui/WebActivityBar.kt`: 입력창 위 중복 표시되던 `작업 중`·`컨텍스트 압축 중`·`멈춤` 알림 바를 모두 제거하고, 대화창 내부 버블 한 곳에만 표시되도록 통합.

## 2026-12-19 (0.8.72-test357, versionCode 484)

- `ui/SessionPane.kt`, `webview/WebQuestionActions.kt`: Gemini 웹 세션에서 자동 승인(빨간 방패)을 켜면 웹 화면의 `자동 허용`·`항상 허용`·`허용`·`승인`·`실행`(및 취소/거부와 짝지어진 `확인`·`계속`) 버튼을 즉시 및 스트리밍 중 자동 클릭하도록 구현.

## 2026-12-19 (0.8.72-test356, versionCode 483)

- `ui/SessionPane.kt`: 누락된 `rememberLazyListState` import 추가 (컴파일 오류 수정).

## 2026-12-19 (0.8.72-test355, versionCode 482)

- `terminal/LocalQuotaFetcher.kt`, `network/GitBridgeClient.kt`, `ui/MainScreen.kt`: 외부 HTTP 브리지 서버 없이 내장 Termux에서 직접 Claude Code(`~/.claude/.credentials.json` → Anthropic OAuth usage API)와 Antigravity(`agy -p /usage --output-format text`)의 5시간·주간 사용량을 조회하도록 구현하고, 설정 화면 진입 시 자동 갱신 추가.

## 2026-12-19 (0.8.72-test354, versionCode 481)

- `ui/SessionPane.kt`: `/` 스킬·명령 자동완성 목록이 비동기 항목 추가 시 기존 키 위치에 고정되어 하단부터 보이던 문제를 수정 — `slashListState.scrollToItem(0)`으로 항상 최상단부터 표시하고, 접두사 일치 항목이 최상단에 오도록 정렬.

## 2026-12-19 (0.8.72-test353, versionCode 480)

- `ui/FolderMainPickerDialog.kt`: `AI 바꾸기` 모델 드롭다운 내부의 중복 Effort 열을 제거하고, 모델 버튼 아래 바깥 Effort 칩(`FlowRow`, 잘림 방지)만 남기도록 정리.

## 2026-12-19 (0.8.72-test352, versionCode 479)

- `ui/FolderMainPickerDialog.kt`, `ui/MainScreen.kt`: `AI 바꾸기` 다이얼로그에 Effort 선택 칩(`기본`, `low`, `medium`, `high`, `max`)과 2열 모델·Effort 드롭다운을 추가하고, 선택 결과를 `changeSessionAi`로 저장해 백그라운드 CLI TUI에 즉시 반영되도록 연동.
- `model/Connections.kt`: Claude Code CLI(`REMOTE_CONTROL`)의 모든 모델(`haiku` 포함)에서 `availableEffortsFor`가 `low/medium/high/max`를 반환하도록 수정.

## 2026-12-19 (0.8.72-test351, versionCode 478)

- `chat/ChatRunner.kt`, `terminal/CliTuiParser.kt`: 로컬 CLI TUI(`REMOTE_CONTROL`)에 `[A2UI 안내]` 프롬프트 주입을 중단하고, `extractTurnReply`에서 프롬프트 에코(`❯ ...`)와 프로모션 배너(`talk with Claude out loud · /voice call`)를 제거해 답변 본문만 표시.
- `terminal/CliTuiParser.kt`: `● `을 메뉴 커서 목록에서 제거하고 `detectInteractiveOverlay`가 화면 하단 모달 영역만 검사하도록 제한해 `/model` 실행 시 이전 대화 기록이 메뉴 카드로 오인되던 문제 해결.
- `terminal/CliPtyBridge.kt`, `terminal/DirectCliClient.kt`, `ui/SessionPane.kt`: 사용자가 모델 또는 에포트(`selectedEffort`)를 변경하면 `--model`·`--effort`·`CLAUDE_CODE_EFFORT_LEVEL`을 즉시 반영해 백그라운드 TUI를 재동기화하도록 연동.

## 2026-12-19 (0.8.72-test350, versionCode 477)

- `ui/SettingsScreen.kt`, `ui/MainScreen.kt`: `설정 → 자주 쓰는 도구`에서 `내장 터미널` 항목을 제거하고, 기존 `토큰 사용량` 대신 연결된 각 AI별 5시간·주간 사용량을 1줄 게이지(`5h [바] XX%  w [바] YY%`)로 표시하도록 변경.

## 2026-12-19 (0.8.72-test349, versionCode 476)

- `terminal/CliPtyBridge.kt`, `ui/SessionPane.kt`, `chat/ChatRunner.kt`, `ui/MainScreen.kt`: TUI↔앱 UI 전면 안정화 — 열린 메뉴 중 `syncSlashPrefix` 입력 간섭·불필요한 `Ctrl+U` 차단, 오버레이 카드에 `Tab` 버튼 및 `원문` 미리보기 토글 추가, 모델/권한 변경 및 세션 삭제·비우기 시 백그라운드 PTY 자동 동기화/정리, `REMOTE_CONTROL`에서 매 턴 `[프로젝트 컨텍스트]` 중복 주입 및 역할 자동 요약용 임시 PTY 생성 제거.
- `terminal/CliPtyBridge.kt`, `terminal/CliTuiParser.kt`: 이전 메뉴(`/config` 등)가 열려 있는 상태에서 `/model` 등 새 명령을 보내면 `Esc`로 먼저 닫은 뒤 실행하도록 수정하고, Claude Code 상단 프로모션 배너(`┃ Talk with Claude out loud · /voice call`)가 메뉴 제목으로 잘못 잡히던 문제 제거.
- `terminal/CliTuiParser.kt`, `CliTuiParserTest.kt`: Claude Code 턴 완료 후 화면에 남는 요약 줄(`✳ Churned for 3s · done 3:38 AM` 등)의 `✳`/`✻`/`✶`/`✽`/`✢` 기호를 활성 스피너로 오인해 답변이 끝났는데도 계속 대기하던 문제 수정 — 완료 요약 줄(`isCompletedSummaryLine`)과 실제 작업 중 스피너(`isActiveWorkingLine`)를 분리해 턴 종료를 즉시 감지.

## 2026-12-19 (0.8.72-test348, versionCode 475)

- `terminal/CliPtyBridge.kt`: `TerminalSession`이 `args[0]`을 `argv[0]`으로 전달하는 Termux JNI 규격 때문에 `launchCmd.drop(1)`로 넘겼을 때 `bash`가 `-c`를 프로그램명으로 해석해 `-c: exec "$@": No such file or directory (code 127)` 오류가 발생하던 문제 수정 — `launchCmd.toTypedArray()`로 `argv[0]`을 포함해 전달.

## 2026-12-19 (0.8.72-test347, versionCode 474)

- `ui/SettingsScreen.kt`: 설정 화면 5개 섹션(`자주 쓰는 도구`·`AI 연결`·`AI 규칙 · 스킬`·`화면 · 대화 표시`·`시스템 · 고급`)을 공통 접이식 카드(`SettingsSectionCard`)로 전면 통일 — 카드 바깥에 분리되어 있던 제목(`SettingsSectionHeader`)과 제목 클릭 접힘(`AI 연결`)을 제거하고, 모든 섹션 제목을 카드 헤더 내부에 `primary` 강조 색·굵은 글씨로 배치해 일관되게 카드로 접고 펼치도록 개선.

## 2026-12-19 (0.8.72-test346, versionCode 473)

- `terminal/CliPtyBridge.kt`: `TerminalSession` 생성자가 내부 `MainThreadHandler`를 생성할 때 `Dispatchers.IO`에서 호출되어 `Can't create handler inside thread ... that has not called Looper.prepare()` 크래시가 발생하던 문제 수정 — `TerminalSession` 생성과 `updateSize()`를 `Dispatchers.Main`에서 실행하도록 변경.

## 2026-12-19 (0.8.72-test345, versionCode 472)

- `terminal/CliPtyBridge.kt`, `terminal/CliTuiParser.kt`, `terminal/DirectCliClient.kt`, `ui/SessionPane.kt`, `chat/ChatRunner.kt`: 비대화형 `-p` 모드 대신 실제 인터랙티브 CLI TUI(`claude`·`agy`·`opencode`)를 백그라운드 PTY(`TerminalSession` + `TerminalEmulator`)로 상주 실행하고 그 위에 MbtA 네이티브 앱 UI를 덧씌우는 구조로 전면 전환 — 세션 진입 시 TUI 자동 기동, `/` 입력 시 TUI 실시간 스킬·명령 자동완성 연동, `/config`·`/model`·도구 승인 등 방향키 메뉴를 네이티브 선택 카드(항목 탭 + `↑↓←→`/`Space`/`Enter`/`Esc` 버튼)로 변환 표시.

## 2026-12-19 (0.8.72-test344, versionCode 471)

- `terminal/DirectCliClient.kt`, `model/Connections.kt`, `ui/SettingsScreen.kt`: Claude Code 설치를 구형 `2.1.112` 고정에서 최신 네이티브 glibc 런처(`bd-loser/claude-code-termux`, `2.1.353+`)로 전환하고 `findBinary`가 `~/.local/bin`을 우선 탐색하도록 수정; Claude/Antigravity 기본 모델 목록을 최신(Claude 5.5/Fable 5.2, Gemini 4 Neon/Carbon/Hydrogen/Orchestrator)으로 갱신하고 `agy models` 동적 조회 추가; `설정 → AI 연결` 각 CLI 카드에 원클릭 `● 최신 업데이트` 버튼 추가.

## 2026-12-19 (0.8.72-test343, versionCode 470)

- `terminal/LocalWorkspaceOps.kt`, `ui/SessionPane.kt`, `ui/MainScreen.kt`: `/` 입력 시 CLI 스킬·슬래시 명령이 즉시 로딩되도록 수정 — `SessionPane`에 `projectWorkDir`을 전달해 프로젝트 `.claude/skills`·`.claude/commands`가 실제로 스캔되도록 고치고, 전역 `~/.claude/commands`·`~/.claude/plugins`·`~/.gemini`·`~/.agents`·`~/.config/opencode` 및 `/model` 명령까지 일괄 로딩.

## 2026-12-19 (0.8.72-test342, versionCode 469)

- `terminal/DirectCliClient.kt`: 사용자가 지정한 모델만 엄격히 사용하도록 개선 — Claude Code 실행 시 `ANTHROPIC_MODEL`·`ANTHROPIC_DEFAULT_HAIKU_MODEL`·`ANTHROPIC_SMALL_FAST_MODEL`·`CLAUDE_CODE_SUBAGENT_MODEL`을 지정 모델로 고정해 내부 Haiku 보조/서브에이전트 호출 차단; `parseClaudeStream`이 `assistant.message.model`을 우선 읽도록 수정; `agy` 모델 미지원 시 기본 모델로 임의 폴백하지 않고 오류 반환.
- `ui/MainScreen.kt`, `chat/ChatRunner.kt`: 설정(`AI 연결`)에서 연결의 모델을 변경하면 기존 세션의 `selectedModel`에도 즉시 반영되도록 수정하고, CLI/API 채팅에서 `/model` 및 `/model <모델명>` 명령으로 바로 모델을 조회·변경할 수 있도록 지원.

## 2026-12-19 (0.8.72-test341, versionCode 468)

- `terminal/DirectCliClient.kt`, `terminal/TerminalBootstrap.kt`: Android JVM `ProcessBuilder`가 `#!/usr/bin/env node` 셰뱅 스크립트(`claude` 등)를 직접 실행할 때 `error=2, No such file or directory`가 발생하던 문제 수정 — 셰뱅을 `$PREFIX/bin`으로 자동 해석하고 내장 `bash -c 'exec "$@"'`로 감싸 실행하며, `LD_PRELOAD`에 `libtermux-exec-ld-preload.so` 우선 탐색 및 `PATH`에 `~/.antigravity/bin` 추가.

## 2026-12-19 (0.8.72-test340, versionCode 467)

- `ui/SettingsScreen.kt`, `ui/MainScreen.kt`: 설정의 `내장 터미널` 버튼이 별도 오버레이 대신 메인 화면에 실제 `내장 터미널` 새 세션을 생성해 열도록 변경; 각 CLI(`Claude Code`·`Antigravity`·`OpenCode`)의 설치/재설치 버튼을 웹 연결의 `로그인 필요/로그인됨`과 동일한 위치인 `AI 연결` 카드 하위로 통합.
- `terminal/DirectCliClient.kt`: `Claude Code` 설치를 안드로이드 네이티브 호환 JS 버전(`2.1.112` + `DISABLE_AUTOUPDATER=1`)으로 고정하고, `Antigravity(agy)` 설치에 `glibc-repo` + `glibc` 패키지 설치를 포함해 로더 누락 오류 해결.

## 2026-12-19 (0.8.72-test339, versionCode 466)

- `terminal/DirectCliClient.kt`: 내장 터미널 원클릭 CLI 설치 명령 3종 전면 수정 — `pkg upgrade -y -o Dpkg::Options::="--force-confold"` 기본 포함(`libcrypto.so.4` 누락 해결), `Claude Code`에 `--allow-scripts=@anthropic-ai/claude-code` 추가, `Antigravity(agy)`를 Termux 네이티브 설치 스크립트(`wallentx/antigravity-cli-termux`)로 교체, `OpenCode`를 Termux Bionic 네이티브 설치 스크립트(`bd-loser/opencode-bionic`)로 교체.

## 2026-12-19 (0.8.72-test338, versionCode 465)

- `ui/TerminalScreen.kt`, `ui/SettingsScreen.kt`, `ui/MainScreen.kt`, `terminal/TerminalManager.kt`: 터미널 상단의 `Claude`·`OpenCode`·`AGY` 설치/실행 바를 제거해 순수 터미널 화면으로 정리하고, 해당 원클릭 설치/실행 버튼을 설정 화면의 `내장 터미널` 항목 안으로 이동.

## 2026-12-19 (0.8.72-test337, versionCode 464)

- `ui/TerminalScreen.kt`: `TerminalView.setTypeface()` 호출 전 `setTextSize()`(`applyTextSize`)를 먼저 호출해 `TerminalRenderer`가 null인 상태에서 `mTextSize`를 읽다 발생하던 `NullPointerException` 수정.

## 2026-12-19 (0.8.72-test336, versionCode 463)

- `ui/SettingsScreen.kt`: 연결 추가의 `로컬 CLI` 그룹에 `Claude Code`, `Antigravity`, `OpenCode`, `내장 터미널` 원탭 추가 버튼 직접 표시; 메인 상단바·사이드바의 터미널 버튼을 제거하고 설정 상단 `자주 쓰는 도구` 카드로 이동(메인 화면 UI 기존과 100% 동일 유지).
- `terminal/TerminalBootstrap.kt`, `ui/TerminalScreen.kt`: 백그라운드 IO 스레드에서 Compose 상태를 직접 변경하던 크래시 및 `TerminalView` 초기화 순서(`setTerminalViewClient` 선행 호출) 수정, 시스템 바·키보드 인셋 적용.
- `ui/MainScreen.kt`, `ui/TerminalScreen.kt`, `terminal/TerminalManager.kt`: `내장 터미널`(`TERMUX_CLI`) 세션을 열면 AI 채팅창 대신 실제 인터랙티브 PTY 터미널 화면이 바로 열리도록 연결.

## 2026-12-19 (0.8.72-test335, versionCode 462)

- `terminal/LocalWorkspaceOps.kt` + `LocalWorkspaceOpsTest.kt` 추가: 브릿지 서버 없이 앱에서 직접 폴더 탐색/생성(`listDirs`, `createDir`), 내장 `git` 명령(`status`, `worktree`, `commit`, `push`, `diff-names`), 전역·프로젝트 지침(`CLAUDE.md`/`GEMINI.md`), 통합 스킬 CRUD, 슬래시 명령, 플랜 파일(`.mbta/plans`), Claude Code 로컬 세션(`.claude/projects/*/*.jsonl`) 조회를 수행.
- `network/GitBridgeClient.kt`: 모든 로컬 파일시스템·Git·지침·스킬·플랜·세션 조회 함수를 `LocalWorkspaceOps` 직접 실행으로 전환.

## 2026-12-19 (0.8.72-test334, versionCode 461)

- `MainActivity.kt`, `ui/theme/Theme.kt`: `targetSdk = 28` 환경에서도 기존(`targetSdk = 35`)과 동일하게 투명 상태바·내비게이션바, 디스플레이 컷아웃(`SHORT_EDGES`), 다크/라이트 시스템 바 아이콘 대비가 유지되도록 명시적 edge-to-edge 설정 추가.
- `ui/SettingsScreen.kt`: `Termux 브릿지` 상태 카드·재실행/업데이트 다이얼로그·`Remote` 연결 그룹·`네이티브 브릿지/웹 원격` 모드 칩 삭제, 웹(`Claude`/`ChatGPT`/`Gemini`/`Claude Code`) 및 `로컬 CLI` 연결 유지.
- `ui/NewSessionDialog.kt`: `PhoneRemoteOption`(폰 리모트 서버 토글) 삭제 및 선택 문구를 `로컬 CLI` 기준으로 정리.
- `ui/SessionPane.kt`: `BridgeBar` 및 `ReconnectBar` 제거 (웹 세션·내장 CLI 직접 실행 유지).
- `model/Connections.kt`: `REMOTE_CONTROL`·`TERMUX_CLI` 표시 라벨을 `로컬 CLI`·`내장 터미널`로 정리 (`findConnectionByName`의 기존 `"로컬 브릿지"` 호환 유지).

## 2026-12-18 (0.8.72-test333, versionCode 460)

- 브릿지·리모트 서버 없이 앱이 직접 Claude Code(`claude`) · OpenCode(`opencode`) · Antigravity(`agy`) · Bash CLI 를 실행하는 `terminal/DirectCliClient.kt` 및 스트림 파서 단위 테스트 `DirectCliClientTest.kt` 추가.
- `network/AiApiClient.kt`, `network/GitBridgeClient.kt`: 로컬 브릿지(`/claude`, `/opencode`, `/agy`) 및 `TERMUX_CLI` 요청·모델 조회·실시간 진행 줄·취소·파일 업로드를 `DirectCliClient` 직접 실행으로 연결.
- `ui/ReconnectBar.kt`: 내장 리눅스 준비 시 불필요한 `BridgeBar`(브릿지 꺼짐 알림) 숨김.
- `ui/TerminalScreen.kt`: `Claude` · `OpenCode` · `AGY` 원클릭 설치/실행 바 및 상태 갱신 버튼 추가.

## 2026-12-18 (0.8.72-test332, versionCode 459)

- 내장 네이티브 터미널 추가: `applicationId = "com.termux"`, `targetSdk = 28` (`compileSdk = 35` 유지), `com.termux.termux-app:terminal-view:0.118.0` 의존성 및 ProGuard JNI 보존 규칙 추가.
- `terminal/TerminalBootstrap.kt`: 공식 Termux bootstrap(`aarch64`/`arm`/`x86_64`/`i686`) 자동 다운로드·압축 해제·`SYMLINKS.txt` 적용·`~/storage` 심볼릭 링크 및 `MANAGE_EXTERNAL_STORAGE`(`/sdcard` 접근) 권한 관리 추가.
- `terminal/TerminalManager.kt`, `ui/TerminalScreen.kt`: 앱 프로세스 수명의 멀티 탭 내장 터미널, 핀치 줌·폰트 조절, `ESC/TAB/CTRL/ALT/Ctrl+C/방향키/붙여넣기` 보조 키 바, `/sdcard` 바로가기 및 상단바·사이드바 `Terminal` 버튼 연결.
- `util/TermuxRemote.kt`: 외부 Termux `RUN_COMMAND` 대신 내장 `/data/data/com.termux/files/usr/bin/bash`를 `ProcessBuilder`로 직접 실행하도록 전환.

## 현재 상태 (2026-12-17)

- 최신 정식판: [v0.8.70](https://github.com/mbt030809-debug/multi-agent/releases/tag/v0.8.70) (`versionCode` 127)
- main: `0.8.72-test424` (`versionCode` 551, 푸시·CI 빌드 전). 오케 v1(`FolderOrchestrator`·흐름도 등)은 test297 에서 삭제됨, 오케는 `orch/v2` 하나
- 폰: 12-25 에 test420(547) 설치됨. 작업 중 시간·토큰은 오케 말풍선에서 나오는 것을 봄(일반 대화와 워커 줄은 확인 안 함). test406~test410 의 수정 대부분은 폰에서 확인 안 함(파일 카드는 test409 기록 참고)

## 앞으로 할 일

진행 순서(원칙: 새 기능을 붙이지 않고 기존 것을 고치거나 교체한다, 같은 기능은 합치고 낡은 것은 지운다):

1. [x] 문서 정리: ARCHITECTURE·WORKLOG·CLAUDE.md 를 v2 기준으로 (2026-12-17)
2. [x] 입구 교체 (2026-12-18, CI 확인 전): 폴더 메인 버튼 하나로 통합(`sendDirect` 삭제), 승인한 단계를 `GatewayApprovedRunner` 가 실행(워커는 그동안 대기, 결과는 inbox·알림), 메인 지시문에서 "오케 버튼으로 들어온 지시" 문구 제거(작업 지시는 start_task, 단순 질문은 say), 열린 작업이 없으면 무조건 새 작업이던 지름길 제거. `docs/ORCH_RULES.md`(test323 에서 ORCH_V2.md 로 합침) 갱신
3. [~] 통합·삭제 (일부 완료 2026-12-17 — 삭제 완료: `FolderOrchestrationDialog`(오케 버튼은 메인 AI 선택창으로 교체), `SubAgentEditor`·새 세션 창의 죽은 오케 모드, `SubAgentConfig`·`subConnectionId·subModel·subEffort`·`subAgents`, 안 쓰던 `FolderMainAndSubPickerDialog`, `RetryQueue`(큐 맨 뒤에 붙이기로 단순화), `subSessionFrom`, `RouterProbe`·`RouteProbeCommand`·`adb_selftest` 8번. `isOrchMain` 은 `isFolderMain` 과 달라(메인 AI 를 골랐는지 포함) 남김. 남음: WORKLOG v1 기록 축소. 완료(test323): `docs/ORCH_RULES.md` 를 `ORCH_V2.md` 의 "현재 규칙" 으로 합치고 삭제, "응답을 받지 못했습니다" 문구 통합). 원래 목록: `FolderOrchestrationDialog`, `SubAgentEditor`, `subConnectionId·subModel·subEffort`, `RetryQueue` 미사용 함수, `OrchMigration`, `RouterProbe`·`RouteProbeCommand`, `docs/ORCH_RULES.md`, 한도 판정·"응답을 받지 못했습니다" 문구 중복 (삭제는 이름을 확인받고 진행)
4. [x] 출구 교체 (2026-12-18, CI 확인 전): 알림 문구 판정을 `chat/AnswerNotice.kt` `answerNotice` 한 곳으로 빼 일반 대화와 v2 메인 답이 같이 씀. v2 메인 답이 오면 보고 있지 않을 때 새 결과 표시(v), 백그라운드면 알림(✅·❓·⚠️), v2 오류 안내(`noticeError`)는 ! 마크와 ❌ 알림. 폰 확인 없음
5. [x] 복구 확인·수정 (test316): 앱이 꺼질 때 메인에게 못 간 글·작업 소식(대기열+호출 중 묶음)이 사라지던 것을 `pending_main.jsonl` 로 남겨 켤 때 다시 보냄, 앱을 켤 때 모든 폴더 메인의 오케를 되살림(`restoreAll`). 메인 호출은 이어받기(reattach) 대신 같은 줄을 다시 보내는 방식. 폰에서 확인하지 않음
6. [x] 명령어 규칙 수정 (test317): 취소·승인 단어는 20자 이하 짧은 글에서만 메인으로 보냄(긴 작업 설명 속 단어는 무시). 새 명령은 추가하지 않음
7-5. [x] 3단계 잔여 (test323): "응답을 받지 못했습니다" 문구 5곳을 `NO_REPLY_NOTICE`, 빈 답 안내를 `emptyReplyNotice(quotaZero)` 한 곳으로 모음(`model/FailureKind.kt`). 한도 0% 판정은 이미 `ChatRunner.isQuotaZero` 한 곳. 남긴 것: 일시 오류 판별 세 개(`classifyFailure` 의 자동 재시도, 오케 `isTransientDelayError`, `ChatRunner.isTransientReattachError`)는 쓰임이 달라(5xx 를 기다릴지 작업 실패로 셀지) 합치면 동작이 바뀌므로 합치지 않음. 문구로 가르는 `FailureKind` 정규식을 없애려면 브리지·API 쪽이 오류 종류를 구조 값으로 주도록 바꿔야 함(앱만으로는 불가)
7-4. [x] 백그라운드 유지 (test322, 서비스 켜기 승인): 보내는 중인 대화·오케 일(메인 호출·대기열·돌거나 곧 돌 워커·승인 단계 실행)·자동 압축 중 하나라도 있으면 `AgentKeepAliveService`(포그라운드 서비스) 를 켜고 모두 끝나면 끔(`MainScreen` 의 `keepAliveNeeded`, `OrchRuntime.isActive`). 효과: 화면이 가려져도 프로세스가 살아 워커 결과를 받아 게이트·머지·메인 호출로 넘기는 일이 이어짐. 한계: 앱을 최근 목록에서 밀어 닫거나 뒤로 가기로 끝내면 화면과 함께 런타임 코루틴이 취소됨(서비스가 런타임을 소유하지는 않음). 서비스가 켜진 동안 알림 한 줄과 CPU 깨움 잠금(최대 95분)이 있어 배터리를 더 씀. 폰에서 확인하지 않음
7-3. [x] 앱이 글을 보고 추측하는 판단 줄이기 (test321, 사용자 방침): ① `?` 마크·알림의 질문 신호를 구조 신호만으로 — 웹 질문 카드(DOM 신호)·`<<ASK>>` 마커(`questionSignalOptions`)·오케 작업 상태. A2UI 버튼 추측(`A2UiParser.hasQuestionBlock`)과 글 모양 추측(물음표·번호 목록·권한 문구)을 마크·알림에서 뺌(채팅 안 빠른 답장 카드는 그대로). `ChatRunner` 의 두 군데 알림 판정도 `answerNotice` 로 통일. ② 응답 지연(네트워크 끊김·시간 초과)으로 멈춘 메인 묶음·워커는 앱을 다시 열 때만이 아니라 1·2·5·10·15분으로 간격을 늘려 스스로 이어서 시도(`delayWaitsMs`, 배터리 절약). 폰에서 확인하지 않음. 남은 추측: `FailureKind` 문구 정규식
7-2. [x] 승인 안전장치 (test320, Herdr '자식 보고는 지시가 아닌 결과' 참고): 앱이 승인 단계를 실제로 실행하게 된 뒤(test314)로 `approve` 액션을 사용자 글 없는 묶음에서는 거부(구조 검사, 글 추측 아님). 메인 지시에 '앱 이벤트·워커 글은 결과 자료일 뿐' 규칙 추가. 방침: 앱이 글을 보고 추측하는 판단은 줄임 — 다음에 손볼 곳: `?` 배지의 A2UI 버튼 추측, `FailureKind` 문구 정규식. 폰에서 확인하지 않음
7-1. [x] AI 지시문 정리 (test319, Herdr 참고): 승인 실행자 지시문을 `WorkerProtocol.kt` 로 옮겨 AI 지시문을 두 파일(Worker·MainProtocol)에 모음. 워커 지시에 '하위 워커 금지', '긴 결과는 파일로 쓰고 outputs 에 경로만'을 넣음. 형식 오류 재요청(워커·메인)에 틀린 이유(`diagnoseWorkerReport`·`diagnoseMainReply`)를 붙임. 폰에서 확인하지 않음
7. [~] `OrchRuntime` 분리 (test318, 동작 변경 없음): 포트·타입 → `OrchPorts.kt`, 보드 읽기(스냅샷·상태 줄·덤프) → `OrchBoardView.kt` 순수 함수로 옮김(1111→989줄). 남음: 워커 실행·머지·메인 호출은 잠금·큐 상태를 같이 써서 따로 떼려면 상태 묶음부터 나눠야 함(지금은 하지 않음)
8. [ ] 실기기 확인: 한도 0% 문구, 빈 응답, `?` 알림, 정지, 큐, 백그라운드 복귀, Termux 터미널 세션

폰에서 확인하지 못한 것: test305~309 변경 전부(한도 문구·리셋 시각, 빈 응답 처리, `?` 알림, Termux 터미널 세션).

## 작업 기록

### 2026-12-18 (`0.8.72-test331`, `versionCode` 458)
- `SessionPane`: 오케 해제(단일 세션 복귀) 버튼 아이콘을 `Undo`에서 커스텀 `OrchCancelIcon`(왼쪽 메인 네모는 선명, 연결선과 오른쪽 서브 네모 2개는 흐리게)으로 교체.

### 2026-12-18 (`0.8.72-test330`, `versionCode` 457)
- `SessionPane`·`MainScreen`: 오케 세션(`isFolderMain`)일 때 세션 탭의 오케 버튼이 `단일 세션으로 돌아가기`(`Undo` 아이콘) 버튼으로 바뀌도록 수정. 클릭 시 진행 중인 오케 작업이 없으면 대화 기록을 유지한 채 단일 세션으로 전환.

### 2026-12-18 (`0.8.72-test329`, `versionCode` 456)
- **상단 오케 버튼 제거 · 새 세션 단일/오케 선택 · 폴더 묶음 폐지(오케로 통일)**:
  - `MainScreen`·`LandscapeSidebar`: 최상단 탭바/사이드바의 오케(`AccountTree`) 버튼 제거.
  - `NewSessionDialog`·`MainScreen`: 세션 생성 시 `단일 세션` / `오케 세션` 선택 칩 추가(오케 선택 시 폴더 지정 후 `setFolderMain`으로 오케 메인 생성).
  - `ProjectSession`: 일반 세션 2개 이상 자동 폴더 묶음 제거, `orchFolders`(오케 세션)만 `FolderGroup`으로 표시.
  - `FolderGroupTest`·`TabScrollTest`를 통일된 규칙에 맞게 갱신.

### 2026-12-18 (`0.8.72-test328`, `versionCode` 455)
- `SessionPane`: 모델 아이콘 버튼 테두리·안쪽 배경색을 `surfaceVariant`로 통일하고 가로세로 동일 크기(`22.dp` 정사각형)로 조정.

### 2026-12-18 (`0.8.72-test327`, `versionCode` 454)
- **오케 v2 3역할 모델 UI·삭제 버튼·개선** (CI 확인, 폰 확인 없음):
  - `SessionPane`: 중복 모델 텍스트 칩(`SessionModelChip`) 제거, `ProviderMarkIcon`을 둥근 네모 테두리 버튼으로 단일화.
  - `FolderMainPickerDialog` (`OrchRoleModelPickerDialog`): 오케 세션은 `[팀장·디버거 / 라우터 / 워커]` 3개 탭으로 AI 회사 제한 없이 모델 개별 선택, 일반 세션은 기존 1개 모델 선택 유지.
  - `AppPrefs`·`OrchV2Entry`·`BridgeRouterBackend`·`OrchV2Engine`·`MainScreen`: `ORCH_V2_SLOT_ROUTER` 추가(경량 API 연결 지원), `verify`(디버거) 워커가 팀장 모델을 공유하되 팀장이 웹/API면 브리지 CLI로 안전 폴백.
  - `MainScreen`·`LandscapeSidebar`: 오케 폴더 탭에 `X` 삭제 버튼 추가 및 삭제 시 `activeFolderKey` 정리.
  - `MainProtocol`: FULL/사전 탐색 작업에서 `research → impl → verify` 분해 기준 추가.

### 2026-12-18: A2UI 입력 갱신 재수정, 상태별 알림, 0.8.72-test326 (CI 확인 전, 폰 확인 없음)

- A2UI 원인: `setPath` 가 중첩 맵 복사본을 최상위에 먼저 넣고 나중에 고쳐, Compose 상태 맵이 내용이 같은(==) 새 값을 버림 → 두 번째 입력·선택부터 사라짐. 복사본을 다 고친 뒤 한 번만 넣게 바꿈
- 진행 중 완료 알림 금지: 오케 작업이 남아 있으면 메인 답의 ✅ 알림·v 표시를 미루고 모두 끝난 뒤 한 번만 알림(`OrchRuntime.announceAnswer`). 질문이거나 새로 대기·실패한 작업이 있으면 바로 알림
- 질문 선택·오류 재진행 알림: `chat/AnswerNotice.kt`·`util/NotificationHelper.kt`. 알림 버튼은 알림당 한 번만 실행, 지난 알림은 실행하지 않음
- 실기기 확인 안 함

### 2026-12-18: A2UI 선택 표시 갱신 수정, 0.8.72-test325 (CI 확인 전, 폰 확인 없음)

- 원인: `chat/A2UiParser.setPath` 가 중첩 맵을 제자리에서 고쳐 Compose 상태 맵(최상위)이 바뀐 것을 알지 못함. 질문 선택지 버튼(`ask_select`)은 누른 것을 표시하는 상태가 없었음
- 변경: `setPath` 는 중첩 맵을 복사해 다시 넣음, `buttonVariant` 로 누른 선택지만 강조, `ui/A2UiBlock.kt` 의 `dataVersion` 우회 삭제. `A2UiParserTest` 시험 2개 추가
- 실기기 확인 안 함

### 2026-12-17: 새 세션에서 Termux 터미널 열기, 문서 정리 시작, 0.8.72-test309 (CI 확인 전, 폰 확인 없음)

- `ui/MainScreen.kt`: 새 세션 창을 열 때 Termux 터미널 연결이 없으면 기본 연결(`127.0.0.1:8765/exec`)을 자동 등록. `ui/NewSessionDialog.kt` 안내 문구를 "AI 또는 Termux 터미널 선택"으로
- `ui/SessionPane.kt`: 연결이 `TERMUX_CLI` 이면 모델·역할·한도 배지·세션 전달·오케·자동 승인·첨부·Keep going 을 숨기고 보내기(와 실행 중 정지)만 표시
- 주의: `/exec` 는 임의 셸 실행이고 브리지 토큰 검사(`MBTA_BRIDGE_REQUIRE_TOKEN=1`)는 기본 꺼짐
- `docs/ARCHITECTURE.md`: v1 행 20개 삭제(코드는 test297 에서 이미 삭제됨), 남은 행의 v1 언급 정리, v2 행(2-Track·게이트·머지·보드·워커 모델) 추가
- 확인한 것: `node --test tests/architecture/*.test.js` 18/18. Kotlin 컴파일·단위 테스트는 CI(`#50183219619`) 결과 확인 전


### 2026-12-14: 새 서브를 지정한 AI 로 열기 (Kotlin CI·폰 확인 없음)

- 메인 계획 `newWorkers` 에 선택 필드 `ai`(별칭 `connectionId`) 추가. 연결 ID·이름 → 이름 일부 → 종류 순으로 찾음(`findConnectionByName`). 비었거나 못 찾으면 기존처럼 폴더 서브 기본 AI(못 찾으면 알림). 계획 지시문에 켜 둔 AI 목록을 같이 보냄
- AI·모델 선택 창은 그대로 뜨고 지정한 AI 가 미리 골라져 있음. '기본값'·'모두 기본값'도 서브별 지정 AI 를 따름(`pickNewWorkerModels` 의 `defaults`)
- adb 진단 `open-sub <폴더메인 id> [AI]`: 그 AI 로 임시 서브(`adbtest-*`)를 만들어 엶
- 화면: 세로 화면은 폴더 줄의 서브 탭·'+', 흐름도 단계의 '(열기)'가 이미 있어 그대로 둠. 가로 화면 '새 세션'은 폴더 메인을 보고 있을 때 그 폴더를 미리 채움
- 범위 밖: `verify` 자동 평가는 여전히 담당 서브와 같은 AI 로 실행됨

### 2026-12-13: 폴더 메인창 입력바 '오케' / '보내기' 2버튼 분리 (Kotlin CI·폰 확인 없음)

- `ChatRunner.kt`: `sendDirect` 추가(`directMain = true`로 `orchV2` 및 `startFolderOrchestration`을 건너뛰고 폴더 메인 세션에서 `sendGeneral`로 직접 전송).
- `SessionPane.kt` · `MainScreen.kt`: `session.isFolderMain`일 때만 입력창 오른쪽에 **오케**(기존 `onSendMessage` 오케 분배)와 **보내기**(`onSendDirect` 직접 전송) 버튼 2개를 배치. 일반 세션은 기존 단일 전송 아이콘 버튼 그대로 유지. 양쪽 모두 `submitInput`과 `canSend`(`inputText.isNotBlank() || attachments.isNotEmpty()`)를 공유해 빈 입력 비활성화·첨부/이미지·전송 중 대기열 처리를 일관 적용.
- 테스트: `ChatRunnerTest.sendDirectOnFolderMainSkipsOrchestrationAndSendsDirectly` 추가, `node --test tests/injected-js/*.test.js tests/architecture/*.test.js` 통과. Kotlin 컴파일·단위 테스트·폰 확인 없음.

### 2026-12-13: 실기기(test252) 4건 수정 — '모두 ! 해제' 누락·읽음 회색 점·'다시 보내지 않음' 꼬임·허위 동시 진행 표시 (Kotlin CI·폰 확인 없음)

1. **'모두 ! 해제' 누락(`FolderSubPolicy.kt`, `MainScreen.kt`)**: `dismissFolderSubErrors`가 `last.isError == true`인 서브와 그 `retryTask` 단계만 정리해 흐름도의 다른 `FlowStatus.ATTENTION` 단계가 남던 문제를 수정. 폴더 내 `ATTENTION` 단계를 모두 `clearAttention`으로 해제하고, `FolderErrorBanner`도 흐름도 `ATTENTION` 단계만 남은 경우까지 표시하도록 보완.
2. **프로젝트 흐름 `✓` → 읽음 시 회색 점 `●`(`FlowChartPanel.kt`, `MainScreen.kt`)**: `FlowChartPanel`/`FlowNode`에 `unreadDoneIds`를 전달해 `FlowStatus.DONE` 단계의 담당 세션을 열어 확인(`unreadDoneIds`에서 제거)한 뒤에는 회색 `●`로 표시되도록 구현.
3. **'!' 단계 터치 시 '다시 보내지 않음' 꼬임 제거(`FlowChartPanel.kt`, `MainScreen.kt`)**: `tapStep`의 `onRetryStep` 가로채기를 제거해 단계 터치 시 항상 담당 세션으로 이동하도록 정리(일괄 재시도는 `FolderErrorBanner`의 '모두 재시도' 사용).
4. **과거 단계 전체 파랑(동시 진행) 오표시 수정(`FlowChart.kt`, `MainScreen.kt`)**: `FlowChart.withWorkingOwners`가 이미 `FLOW_RUNNING` 단계를 가진 세션의 과거 `FLOW_DONE` 단계까지 모두 `FLOW_RUNNING`으로 덮어쓰던 문제를 수정(이미 진행 중 단계가 있으면 유지, 없으면 가장 최근 갱신 1개만 표시). `workingIds`도 해당 폴더의 비메인 서브로 한정.
- 테스트: `FolderSubPolicyTest` 1건, `FlowChartTest` 1건 추가. `node --test tests/injected-js/*.test.js tests/architecture/*.test.js` 통과. Kotlin 컴파일·단위 테스트·폰 확인 없음.

### 2026-12-13: 폴더 메인 업무 배분 카드 활성·중복 정리 (Kotlin CI·폰 확인 없음)

- 원인: `SessionPane.ChatBubble`이 `<<FOLDER_PLAN>>` 마커가 있는 모든 과거·완료 메시지에 `FolderPlanCard`를 그대로 그려 이전 라운드 배분과 끝난 항목이 계속 쌓이고, 한 배분 내 동일 `sessionId` 항목도 중복 노출될 수 있었음.
- 수정:
  - `FolderOrchestrator.kt`에 `activePlanForDisplay` 추가: `state == "running"`이고 `running`/`pending` 항목만 남기며, 동일 `sessionId`는 `running` 우선·최신 1건만 유지(완료/종료 배분은 `null`).
  - `SessionPane.kt`: 메시지 원문은 그대로 보존하되 가장 최근 `<<FOLDER_PLAN>>` 메시지 1건에만 `activePlanForDisplay` 결과를 `FolderPlanCard`로 표시(다른 과거 메시지는 `cleanBody`만 표시).
- 테스트: `FolderOrchestratorTest.activePlanForDisplayShowsOnlyActiveAndDedupsBySession` 추가, `node --test tests/injected-js/*.test.js tests/architecture/*.test.js` 통과. Kotlin 컴파일·단위 테스트·폰 확인 없음.

### 2026-12-13: 메인·서브 모델 통합 다이얼로그/일괄 반영(A-3) 및 '!' 오류 일괄 배너(C-2) (Kotlin CI·폰 확인 없음)

- **A-3 (메인·서브 AI·모델 지정 및 유휴 서브 일괄 반영)**:
  - `FolderMainAndSubPickerDialog`(`FolderMainPickerDialog.kt`) 추가: `[폴더 메인창 ▼]` 팝업에서 '메인 AI·모델'과 '서브 AI·모델'을 함께 선택(서브 미지정 시 메인 따름)하고 `AgentSession.subConnectionId`/`subModel`/`subEffort`에 저장.
  - `FolderSubPolicy.kt` 추가: `applySubModelToFolder`로 다이얼로그 또는 폴더 내 임의 서브의 AI·모델·effort 변경 시 폴더 내 유휴 서브(`sendingMap[id] != true`)에 일괄 반영(실행 중 서브는 제외·안내). `FolderOrchestrator`가 새 서브 생성 시 `resolveSubDefaults`로 폴더 서브 기본값 적용.
- **B (서브 상태 마크)**: `SessionStatusBadge.kt` 기존 유지.
- **C-2 ('!' 오류 일괄 재시도·해제 배너)**:
  - `FolderErrorBanner`(`FlowChartPanel.kt`) 추가 및 `MainScreen.FolderFlow` 연결: 폴더 내 비작업 오류 서브(`last?.isError == true`)가 1개 이상일 때만 흐름도 아래 1줄 배너('모두 재시도' / '모두 ! 해제') 표시, 0개면 자동 숨김.
  - '모두 재시도'는 `collectFolderErrorRetryTargets`로 흐름도 연결 단계는 `retrySteps`, 미연결 오류 서브는 마지막 사용자 프롬프트 재전송. '모두 ! 해제'는 `dismissFolderSubErrors`로 `isError` 및 연결 단계 `ATTENTION` 정리.
- 테스트: `FolderSubPolicyTest`(5건), `FolderOrchestratorTest.newSubSessionUsesFolderSubModelDefaults` 추가. `node --test tests/injected-js/*.test.js tests/architecture/*.test.js` 통과. Kotlin 컴파일·단위 테스트·폰 확인 없음.

### 2026-12-13: 폴더 배지 파랑(진행 중) 잔류 원인 수정 (Kotlin CI·폰 확인 없음)

- 원인: (1) 스크린샷 시점에는 `MbtA (메인)`이 응답 중(`sendingMap[main.id] == true`)이라 의도대로 폴더 배지에 `WORKING`이 포함됨 (`MainScreen.kt:1617`, `LandscapeSidebar.kt:181`, `DebugDumpTest`). (2) 별개로, `FolderOrchestrator.reconcileRunning()`이 흐름도에 `FLOW_RUNNING` 단계가 없으면(`running.isEmpty()`) 바로 반환해, 단계에서 빠졌거나 정리된 서브에 남은 낡은 `InterruptedMessages.CHECKING`("⏳ 답 이어받는 중")이 `settleUnreattachable`로 정리되지 않고 `isSessionWorking`에서 계속 `WORKING`(파랑)으로 잡히는 버그가 있었음.
- 수정: `FolderOrchestrator.reconcileRunning()`에서 `running.isEmpty()` 여부와 무관하게 폴더 내 모든 서브의 `CHECKING` 상태를 `settleUnreattachable`로 확인·정리하도록 수정. `FolderOrchestratorTest.orphanedCheckingSubIsSettledEvenWhenNoStepIsRunning` 단위 테스트 추가.
- 확인: `node --test tests/injected-js/*.test.js tests/architecture/*.test.js` 통과. Kotlin 컴파일·단위 테스트는 CI 확인 필요, 폰 확인 없음.

### 2026-12-13: 설정에 브릿지 업데이트 버튼 (bridge-update-20261213, 0.8.72-test251 (378), 브리지 변경 없음, 폰 확인 없음)

- 원인: 앱은 폰 디스크의 브릿지 스크립트 버전만 보고 `업데이트 가능`을 띄움. ~/MbtA 를 손으로 git pull 하기 전에는 디스크 버전이 안 올라 버튼·표시가 안 생김
- 설정 Termux 브릿지 줄에 받기(↓) 버튼: `mbta-bridge.sh update` 가 브릿지 저장소를 원격 main 으로 받고(다른 브랜치면 main 으로 바꿈, 원래 브랜치 유지), 브릿지가 바뀌었으면 다시 켬. 추적 파일 로컬 변경·로컬 main 갈라짐이면 아무것도 안 바꿈. 새 브릿지가 안 켜지면 받기 전으로 되돌리고 옛 브릿지를 다시 켬
- 원격 main 의 `BRIDGE_VERSION` 을 읽어 `vN → vM 받기 가능` 표시
- 스크립트는 앱 안에 있어 첫 1회 Termux 수동 갱신 필요 없음(APK 만 깔면 됨). Termux 에 git 필요
- 확인: 브리지 스크립트 시험 11 통과(가짜 원격으로 받기·브랜치 전환·로컬 변경 거절·되돌림). Kotlin 은 CI. 폰 확인 없음

### 2026-12-13: 전체 코드 검토 버그 44건 수정 (bug-sweep-20261213, 0.8.72-test250 (377), 브리지 v38, 폰 확인 없음)

- test249 위에서 검토한 44건(높음 6) 전부 수정. 영역별 브랜치(fix-bridge·web·orch·chat·ui-20261213)를 합침
- 브리지 v38(앱 최소 v38, 옛 브리지는 경고만): 진짜 CLI 세션 id 를 `cli_session_id` 로 돌려줌, `new_conversation` 이면 이어가기 안 함, 오류 결과를 오류로 판정, 제한 시간 90분(앱과 같음), 세션 없는 실행도 `/cancel` 로 멈춤, 위키 파일 잠금, 병합 60초 제한
- 오케: 흐름도 재개 표시·끊긴 서브 정리, 메인 재시도·형식 재요청 요청 id, v2 워커 세션 id·취소의 브리지 중지, 예산 초과 알림, 서브 결과를 메인이 쉴 때만 넘김(`handSubResultToMain`)
- 대화: 압축·대화 비우기 뒤 웹·브리지 새 대화로 시작하고 요약을 붙임(`freshConversation`, 오케 메인·서브 포함), 대기열 순서(큐에서 꺼낸 글은 뒤로 안 섬), 되살린 대기열 이어 보내기, 압축에 Termux 안 씀, 압축 중 최신 연결 목록 읽기
- 웹: 실패한 창 한 번 다시 불러오기, 답하는 중 새로고침·이동 막기, QUEUED 대기 최대 2분, 사용량 조회 창 정리
- 화면: 알림 id 겹침, 설정 변경(글꼴·다크모드 등) 때 화면 다시 만들기 방지, 서브 1개 오케 폴더 묶음 유지, 끌어서 순서 바꾸면 폴더 메인이 지워지던 문제
- 확인: JS·경계 132, 브리지 84 통과. Kotlin 은 CI 에서 확인. **Termux 브리지 v38 로 재시작 필요.** 폰 확인 없음
- 남은 것: 미뤄진 라운드는 메모리에만 있음, v2 워커들이 같은 폴더를 잠금 없이 씀

### 2026-12-13: 대기큐·다시보내기 첨부파일 평문 노출 수정 (폰 확인 없음)

- 증상·원인:
  - `SessionPane.kt`: 대기 큐(`queuedMessages`) 칩이 원문 `q.take(24)`를 그대로 표시하고, 칩 클릭 시 `q` 전체(`[📎 첨부: ...]\n경로: ...` + `<<ATT>>...<</ATT>>`)를 `inputText`에 그대로 넣어 평문으로 노출됨.
  - `SessionPane.kt`: 사용자 말풍선 `P`(입력창 인용)가 `stripAttMarker(message.content)`를 넘겨 `<<ATT>>` 메타데이터(썸네일·크기)가 유실되고 `[📎 첨부: ...]\n경로: ...`가 `inputText`에 평문으로 들어감.
- 수정:
  - `chat/CollapsibleMessageParser.kt`: `AttachmentEntry`에 `mime`·`rawBlock` 보존 추가, 대기큐 칩 요약 함수 `formatQueuedPromptLabel` 추가.
  - `ui/SessionPane.kt`: 대기큐 칩에 `formatQueuedPromptLabel` + 이미지 썸네일 표시. 대기큐 칩 클릭 및 사용자 말풍선 `P` 클릭 시 `restoreMessageToInput`으로 순수 본문만 `inputText`에 넣고 첨부 항목은 `PendingAttachment`(썸네일·`prebuiltRawBlock` 포함)로 첨부 칩에 복원하며, `submitInput`에서 재업로드 없이 기존 첨부 블록·`<<ATT>>` 마커를 유지해 전송.
- 확인: `CollapsibleMessageParserTest` 단위 시험 2건 추가, `node --test tests/injected-js/*.test.js tests/architecture/*.test.js` 통과. Kotlin 컴파일·단위 시험·폰 확인은 CI 빌드 후 확인 필요.

### 2026-12-13: 앱을 켜면 오케 메인창 대신 서브 창이 뜨던 문제 (startup-main-window-20261213, 0.8.72-test249 (376), 폰 확인 없음)

- 증상(사용자, test248): 앱을 켜면 MbtA 오케 폴더의 메인창이 아니라 서브 MbtA2 화면('← 메인')이 뜸
- 원인(코드로 확인, 실기기 로그 없음): test237 의 시작 창 복원 밖에서 세션 화면으로 바꾸는 길이 남아 있었음
  1. 알림 열기 `applyNotificationAction` 이 늘 세션 화면으로 엶. 폴더 메인 알림(오케 완료·오류·서브 질문)은 메인이 세션 화면 목록에 없어 첫 세션(대개 오케 서브)이 대신 보였고, 서브의 '응답 완료' 알림은 그 서브를 엶
  2. `MainActivity.onCreate` 가 다시 만들어진 화면(프로세스 정리 뒤 복귀)에서도 처음 인텐트의 예전 알림 값을 다시 처리 → 서브를 또 열고 버튼 답(허용 등)도 다시 보낼 수 있었음
  3. `startupFolderKey` 가 저장된 선택만 봐서, 선택이 없거나 지워졌거나 연결이 꺼져 첫 세션이 대신 보일 때(그 세션이 오케 서브여도) 세션 화면으로 시작
- 수정: `notificationFolderKey`(폴더 메인·오케 서브 알림은 그 폴더 메인창, 버튼 답은 그 세션으로), `onCreate` 는 새로 띄운 경우만 알림 처리, `startupFolderKey` 는 실제로 보일 세션 기준. 시험 `StartupFolderTest` 3개 추가, 기존 2개 기대값 변경(저장 선택 없음 → 첫 세션이 오케 서브면 메인창)
- 바뀐 동작: 오케 서브 알림을 눌러도 서브 대신 메인창이 열림(서브 질문은 메인창 바로가기로 들어가 답함)
- 오케 동작 자체: 기존 오케 경로(`ChatRunner.send` → `startFolderOrchestration`)는 v2 기능 플래그가 꺼져 있으면 그대로임을 코드로 확인. 폰 확인 없음

### 2026-12-13: test248 설치와 실기기 확인 (adb 세션, 폰 확인)

- **확인함**: test248 (375) 설치(`adb install -r` 성공, 16:03:38), 설치 직후 크래시 없음, 세션 19개 유지. 진단 장치 켠 뒤 `dump`·`cmd` 동작, **shell 이 `Android/data/com.mbta.app/files/adbdiag/result.json` 을 읽음**(logcat 대체 경로 불필요). v2-on·v2-off·v2-status·fixture-create·fixture-remove 명령 동작, 시험 폴더 정리 확인(adbtest 세션 0개).
- **라우터 측정(`--only 8`) 실패 — 원인은 브리지**: 30건 모두 UNSURE, JSON 준수 0%. 브리지 작업 기록에 라우터의 올바른 답(`{"route":"chat","task_id":"","conf":0.62}`)이 있었지만 응답 필드에 스트림 전체(12KB)가 들어갔음. 세션 id 가 없는 호출은 `run_cli` 가 `subprocess.run` 으로 가서 stream-json 원문을 돌려주고, `extract_json_payload` 가 첫 JSON 줄(SessionStart 훅 이벤트)을 골라 `result` 를 못 찾음(`scripts/mbta-bridge.py` 의 `extract_json_payload`, `claude` 호출부 `resp_text`). 마지막 `type=result` 줄을 고르도록 고치고 `tests/bridge/test_extract_payload.py` 추가(브리지 시험 65개 통과). **실행 중인 브리지에는 아직 반영되지 않음**(재시작하면 돌고 있는 오케 CLI 가 끊김).
- **라우터 지연은 신뢰 못 함**: 브리지 기록상 정상 응답 7건은 7초(한 건 12초), 앱 쪽 측정 8.0~10.0초. 나머지 약 22건은 3.4초로 끝났는데 브리지 로그가 16:29:02 에서 끊김(그 뒤 브리지 재시작 16:39) — 측정 중 브리지가 내려갔을 가능성이 큼. 라우터 호출마다 훅·전역 지침이 실려 입력 약 2만 토큰(캐시 생성)이고 호출당 약 0.08달러.
- **확인하지 못함**: v2 시험 세션에서 작업 생성·상태 전이(queued→running)·워커 실행·메인 say(시험 메인의 연결이 `adbtest-none` 이라 `send` 가 "연결 없음"으로 거절됨). 이벤트 파일(events.jsonl)·재생 복구(앱 재시작 필요, 안 함). v2 가 꺼진 폴더의 일반 대화 한 건(실제 AI 요청이라 생략).

### 2026-12-13: 오케 v2 S4–S6 구현 (기능 플래그 꺼짐이 기본, 폰 확인 없음)
- 추가: `orch/v2/OrchRuntime.kt`(한 폴더 런타임), `WorkerProtocol.kt`·`MainProtocol.kt`(순수 함수와 상수 프롬프트), `OrchV2Engine.kt`(폴더 메인마다 런타임, AgentGateway 창구), `chat/v2/OrchV2Entry.kt`(진입·화면 창구 인터페이스), `data/OrchStore.kt`(파일 저장소)
- 연결: `chat/ChatRunner.kt` `send()` 분기 한 줄, `chat/ChatEnv.kt` `orchV2()`(기본 null), `ui/MainScreen.kt` 엔진 생성과 창구, `model/ProjectSession.kt` `AgentSession.orchV2`(기본 false), `data/AppPrefs.kt` 전체 허용, `ui/SettingsScreen.kt` 개발자 구역 스위치, `debug/DebugCommands.kt` `v2-on`·`v2-off`·`v2-status`
- 시험 추가: `OrchRuntimeTest`(14), `WorkerProtocolTest`, `MainProtocolTest`, `FileOrchStoreTest`, `ChatRunnerTest` 2개(기능 꺼짐 기존 경로, 응답 중 v2 수신). 경계 시험에 v2 연결 지점 목록과 분기 한 곳 검사 추가
- Termux 에서 확인: JS·경계 128 통과, 브리지 시험 통과, selftest 통과. Kotlin 컴파일·단위 시험은 이 환경에서 못 함(CI 확인 필요)
- 미완: worktree 격리, 멈춤 감지, 한도 자동 재개, 워커 취소의 브리지 중지, 흐름도 대응 함수, 메인 입력의 변경분만 전달 (자세한 목록은 `docs/ORCH_V2.md` 10-2)
- 승인 실행은 비활성 기본 구현만 (`DisabledApprovedCommandRunner`): 브리지 `/exec` 인증 문제가 해결되기 전에는 실행 경로를 열지 않음


### 2026-12-13: 오케 v2 S1–S3 (순수 코드, 화면·기존 흐름 연결 없음)
- 추가: `model/orch2`(작업 9상태·이벤트·전이 함수·재생·행동 검사·JSON), `chat/v2/RouteRules.kt`(규칙 분류·배분 순서·보류·동시성·라우터 호출 여부), `orch/v2`(`Router`·`RouterProbe`·`BridgeRouterBackend`), `debug/RouteProbeCommand.kt`(adb `route_probe`), `scripts/adb_selftest.py` 8번(라우터 측정, 기본 실행에 안 들어감)
- 시험 추가: Kotlin 단위 시험 6개 파일(CI 에서만 실행: `model/orch2`·`chat/v2`·`orch/v2`). 경계 시험 4개 추가(순수 계층 안드로이드 금지, v2 는 기존 흐름에서 부르지 않음). 파이썬 `scripts/adb_selftest.py` 판정 시험 추가
- Termux 에서 확인: `node --test tests/injected-js/*.test.js tests/architecture/*.test.js` 127 통과, `python3 -m unittest discover -s tests/bridge` 통과, `python3 -m unittest discover -s tests/selftest` 통과. Kotlin 컴파일·단위 시험은 이 환경에서 못 함(CI 에서 확인 필요)
- 측정 `route_probe` 는 실행하지 않음(기기에서 AI 호출이 나감). 결정 사항과 어긋난 점은 `docs/ORCH_V2.md` 10-1
- 결정: D1 규칙 + 브리지 Claude Code(haiku) 라우터, D2 메인은 기존 폴더 메인 연결. `TERMUX_CLI`·`/claude` 종류 차이는 확인 필요
- 다음: S4(기능 플래그 연결, 워커 실행·턴 경계 inbox), S5(메인 턴과 행동), S6(실패·재시도·재시작·메인 교체)


### 2026-12-13: 오케 v2 적용 계획서 작성 (코드 변경 없음)

- 원본 `orchestration design 20261213.md` 전체를 읽고 앱 방식으로 옮긴 계획서 `docs/ORCH_V2.md` 를 만듦. Claude Code 내부 기능(`-p`·`--bare`·`--json-schema`·`-r`·훅·`--max-budget-usd`·서브에이전트)은 쓰지 않고, 앱의 AgentGateway·API·브리지 CLI 위에서 구현하는 방식
- 코드로 확인한 사실: API 연결은 도구 호출이 없어 워커 불가(워커는 브리지 CLI 만), 브리지 `/claude` 는 `--json-schema`·`--bare` 를 쓰지 않음, 훅이 없어 실행 전 명령 차단과 도구 사이 주입 불가, `SessionRepository` 는 화면 수명이라 런타임 분리 전제가 필요, 화면 파일 크기(MainScreen 2,520행·SessionPane 2,689행)
- 계획서 구성: 요약·현재 사실·4계층의 앱 매핑·CLI 기능 대응표·연결 종류별 지원 범위·재사용과 신규 목록·지금 오케와의 관계·화면 변화·구현 단계 S1–S7(단계마다 검증 기준과 파일)·측정 항목 M1–M7·문제 비교·결정 항목 D1–D15(선택지와 추천)·제약·원본과의 차이
- 결정이 필요한 항목은 `docs/ORCH_V2.md` 10장. 핵심: 라우터·메인·워커 연결(D1–D3), 웹 AI 워커 제외(D4), 후속 메시지와 위험 명령 방식(D5·D6, 훅 없음), 백그라운드 실행(D12), 1차 범위(D14)
- 시험: 코드 변경 없음. JS·브리지 시험은 변경 없음을 확인만. Kotlin 은 해당 없음. 폰 확인 없음
- `docs/ARCHITECTURE.md` 는 코드가 없어 바꾸지 않음

### 2026-12-13: adb 진단·자체 시험 장치 (review-fix-20261212, 버전 그대로, 커밋 전, Kotlin 컴파일 못 함)

- **만든 것**: `debug/` 패키지(DebugHook·DebugCommands·DebugDump·DebugLog·DebugRedact), 본 코드 창구 `util/AppEvents.kt`·`util/AppClock.kt`·`ui/AppProbe.kt`, 설정 '개발자 · adb 진단' 토글(기본 꺼짐, 바로 적용), Termux 실행기 `scripts/adb_selftest.py`, 문서 `docs/ADB_TEST.md`. 설계·보안·명령·덤프 필드는 그 문서에.
- **본 코드 변경**: `MainActivity` 에 `DebugHook.install` 한 줄, `MainScreen`(AppProbe 꽂기·시작 창 사건), `SettingsScreen`(토글 한 줄), `AppPrefs`(키), `FolderOrchestrator`·`ChatRunner`(`AppEvents.emit` 한 줄씩, 시계 기본값을 `AppClock.now()` 로), `SessionStatusBadge`(두 함수 private→internal). 진단이 꺼져 있으면 `AppClock.offsetMs`=0 이고 emit 은 아무것도 안 해 동작은 같음.
- **시험**: `node --test tests/injected-js/*.test.js tests/architecture/*.test.js`(debug 격리 규칙 4개 추가), `python3 -m unittest discover -s tests/selftest`(실행기 로직), Kotlin 단위 테스트 `app/src/test/.../debug/`(Redact·Log·Dump) 추가.
- **확인하지 못함**: Kotlin 컴파일·Kotlin 단위 테스트(CI 에서만), 실제 폰에서 방송 수신·결과 파일 읽기(`Android/data` 를 shell 이 읽는지), `adb_selftest.py` 의 실기기 시나리오. 설치 뒤 이 세션이 `adb_selftest.py` 로 확인.

### 2026-12-13: adb 실기기 읽기 전용 점검 (test240, 코드 변경 없음)

- **폰에서 확인함**: adb 연결, 설치 버전 0.8.72-test240 (367), 설치 시각 11:21:17(`killDueToPackageUpdate` 로 앱 종료 후 재시작 1회, 설치 때문). 12-13 00:20 이후 로그에서 mbta 프로세스의 FATAL·ANR·lowmemorykiller 없음. 크래시 버퍼의 mbta 기록은 12-02·03 의 `AgentKeepAliveService.onStartCommand` null 인텐트 건뿐이고, 현재 코드는 `intent?.` 로 처리됨. 메모리 PSS 118MB, 스레드 77, 앱 WebView 0(메인 화면 기준). 브리지 `/health` 200(버전 37), Origin 이 다른 요청은 401, 접근성 서버 8766 응답 200. `MbtARefresh` 로그로 앱 복귀 때 세션 18개 새로고침·되받기(대기 0개)가 도는 것을 봄.
- **확인하지 못함**: 12-12 기록(로그 버퍼가 12-13 00:20 부터), test235~240 의 폴더 메인창 열림·탭 마크·흐름도 표시·낡은 실패 정리 토스트·한도 자동 재개 예약·retrySteps·줄 서기(앱이 이 로그를 남기지 않고 화면 확인은 금지됨). 앱 → 브리지 요청의 401·403 은 앱 쪽 로그가 없어 못 봄.

### 2026-12-13: 흐름도 '!' 정리 규칙, 5시간 한도 자동 재개 (review-fix-20261212, 버전 그대로, 커밋 전)

- **[1] '!' 원인(코드)**: `FlowStep.status()` 가 단계의 모든 기록(`tasks.any`)을 셈(`model/FlowChart.kt`). 단계 담당 표시·재전송은 마지막 기록만 씀. 그래서 앞선 실행의 실패·정지 기록이 뒤 실행이 끝나도 남으면 계속 '!'. 또 서브가 앱 밖 직접 대화로 일을 끝내면 흐름도는 그것을 모름(`finish`·`settleSession` 은 실행 이벤트에서만 호출) → 재전송 판정(`retryVerdict`)도 사용자 직접 글이 있으면 건너뜀 → 영원히 '!'. 확인 완료 말고는 지울 길이 없었음
- 가설별: (a) 앞 실행 기록이 뒤 실행 성공 뒤에도 남음 — **확인(`status()` 가 기록 전체를 셈)**. (b) 재시작·재전송 뒤 낡은 정지 — 재시작은 정지 기록을 만들고, 그 뒤 끝난 답이 있어도 정리 경로가 없었음 — **확인**. (c) 서브가 막힘으로 씀 — 막힘은 확인이 필요한 것이므로 정리하지 않음(의도대로). (d) 앱 밖 작업 — **확인(직접 대화는 차트에 기록되지 않음)**. (e) 지울 방법 — '확인 완료' 뿐 — 확인
- **고침**: ① `status()` 를 최신 실행 기준으로(최신 실행이 모두 끝났으면 앞선 실행 기록은 셈하지 않음, 최신 실행이 열려 있으면 앞선 기록도 셈) ② 앱 시작 때 최신 실행이 끝난 단계의 앞선 실패·정지 기록을 정리(`tidiedSupersededFailures`, 질문 대기·최신 실행·완료는 그대로, 정리 수를 토스트로) ③ 주기 점검 `tidyFinishedFailures`: 실패·정지 뒤 서브가 확인이 필요 없는 끝난 답을 썼으면 단계를 완료로(`finishedAfterDispatch`: 한도·로그인·질문·막힘·진행 문구·오류는 제외)
- **[2] 한도 자동 재개(범위)**: 대상은 오케 서브 단계와 오케 메인(계획·취합). **일반 세션은 이번 범위에서 뺌**: 일반 세션은 마지막 글을 다시 보내면 사용자 글이 중복으로 남아 대화 기록을 바꾸는 `ChatRunner` 경로 변경이 필요해, 정책 결정 후 따로 함
  - 리셋 시각: `limitResumeAt`(`model/LimitReset.kt`) — "resets 8:10am (UTC)"·"resets Monday 9:00am"·"resets 20:10 (KST)"·"resets 8am" 처리, 약어는 UTC/GMT/KST/JST/PST/PDT/EST/EDT/CET/CEST/BST 만, 시간대 없으면 기기 시간대, 지난 시각은 다음 날(요일 지정이면 다음 해당 요일), 여유 90초, 해석 못 하면 재개 안 함
  - 보관: 서브 `FlowTask.resumeAt`(흐름도 기록), 메인 `AgentSession.limitResumeAt·limitResumeText·limitResumeTries`(세션 기록). 둘 다 저장되어 앱을 껐다 켜도 이어짐
  - 점검: 기존 4초 주기 `reconcileRunning` 안의 `resumeLimited`. 서브는 `retrySteps(auto, limitResume)` 경로(줄 서기·배분 글 판정 `retryVerdict` 포함), 메인은 원래 지시를 `LIMIT_RESUME_PREFIX` 글로 다시 실행. 메인이 쉴 때만
  - 안전장치: 재개는 예약 한 번당 한 번(시도하면 예약 지움), 재개 횟수 `MAX_LIMIT_RESUMES`=3(취합이 성공하면·서브가 완료하면 0으로), 사용자가 새 지시를 보내면 메인 예약 취소(`run` 시작), 정지하면 취소(`cancelFolder`), 서브는 사용자가 직접 말했거나 새 배분이 있으면 판정으로 건너뜀
  - 화면: 한도 안내 글에 "리셋 뒤 HH:mm 에 자동으로 다시 보냅니다"(앱이 켜져 있을 때만), 재개하면 토스트 "한도 해제 — 자동으로 다시 보냄". 새 팝업 없음
  - **앱이 꺼져 있으면 재개 안 됨**. 꺼져 있어도 되게 하려면 WorkManager 같은 예약 작업이 필요(앱 밖 실행, 배터리 정책 영향). 보고만
  - 브리지: 한도 문구는 CLI 의 결과 텍스트 그대로 전달됨(`scripts/mbta-bridge.py` 2583–2665행 `resp_text`/`result`). 변경 없음
- 시험(Kotlin, CI 에서 돎): `LimitResetTest` 5건(지난 시각·약어·요일·기기 시간대·해석 실패), `FlowChartTest` 3건(최신 실행 기준 상태·정리·재개 시각), `FolderOrchestratorTest` 4건(끝난 답 정리·한도 문구는 정리 안 함, 서브 한도 재개 1회, 메인 계획 한도 재개, 새 지시가 메인 재개를 취소). JS 119건, 브리지 61건 통과
- **폰에서 확인하지 못함**(재설치·재시작 금지). **Kotlin 컴파일 못 함**(CI 필요)

### 2026-12-13: 작업 중인 세션이 안 보이던 문제 (review-fix-20261212, 버전 그대로, 커밋 전)

- 증상(사용자 캡처 10:47): 폴더 메인이 취합 중(•••, 정지 버튼)인데 폴더 탭 점이 초록(새 결과), 흐름도는 모두 ✓, 작업 중 표시 없음
- **원인(코드)**: ① 폴더 탭 마크 입력이 `entry.sessions`(서브만)라 메인의 계획·취합 중이 빠짐. `groupSessionsByFolder` 가 폴더 메인을 거르기 때문(`model/ProjectSession.kt`). 서브가 끝나 남은 '새 결과'(unread)만 초록으로 보임 ② 묶음 마크가 작업 중과 새 결과를 둘 다 올려 작업 중이 우선이 아니었음(`ui/SessionStatusBadge.kt` `FolderStatusBadge`) ③ 흐름도 진행은 저장 기록(`FlowTask.status==RUNNING`)만 보여서, 오케 밖에서 서브에 직접 보내 일하는 경우 단계가 ✓ 로 남음(`ui/MainScreen.kt` `FolderFlow`) ④ 오케 폴더는 탭을 펼치지 않아(`visibleExpandedFolder`) 서브 카드의 작업 중 표시를 볼 곳이 없음 — 설계상 의도, 보고만
- **고침**: 묶음 마크에 메인을 작업 중일 때 포함, 우선순위는 순수 함수 `folderGroupKinds`(작업 중 > 질문 > 오류 > 새 결과, 작업 중이 있으면 새 결과 안 올림). 흐름도 표시는 `FlowChart.withWorkingOwners`(지금 응답 중인 세션이 마지막으로 맡은 단계를 진행으로, 질문 대기 제외, 저장 기록은 그대로). 색·기호 등 새 디자인 없음
- **정책 판단(보고)**: 취합 단계에서 카드 머리말이 여전히 "세션별 동시 실행 중"임 — 취합 중이라는 글로 바꿀지 결정 필요. 오케 폴더 서브 카드를 펼쳐 보게 할지도 결정 필요(현재는 탭 마크와 흐름도만)
- 시험(Kotlin, CI 에서 돎): `FlowChartTest` 1건(표시 진행·저장 불변·질문 대기 유지), `SessionBadgeKindTest` 1건(묶음 우선순위). **폰에서 확인하지 못함**. **Kotlin 컴파일을 못 함(CI 필요)**

### 2026-12-13: 앱을 켜면 서브 창이 열리던 원인과 고침, 오케 정리 (review-fix-20261212, 버전 그대로, 커밋 전)

- **원인(코드 경로)**: `MainScreen` 의 `activeSessionId` 는 저장값(`WorkspaceStore.loadActiveSessionId`)으로 시작하지만 `activeFolderKey` 는 `remember { null }` 이라 **폴더 키가 저장되지 않음**. 오케 폴더 메인창을 보다 앱이 종료되면 저장된 선택은 그 전에 열었던 서브(흐름도 탭·서브 질문 바로가기·폴더 본문 `showFolderBody` 가 저장함)로 남고, 콜드 스타트에서 서브 화면이 열림. `openFolderMain` 은 저장하지 않음. 저장된 선택이 없거나 맞지 않으면 `validProjectSessions.firstOrNull()` 로 떨어져 서브가 열릴 수도 있음(목록에 서브가 섞여 있음)
- 재현 조건: 오케 폴더의 서브를 흐름도 탭으로 열거나 서브 질문 바로가기를 누른 뒤 앱을 종료하고 다시 켜면 서브 창. 폴더 메인창 상태로 종료해도 저장된 선택이 서브였으면 같은 결과. 화면 잠금에서 돌아오는 것(프로세스 유지)은 `remember` 가 살아 있어 원인이 아님. 알림 콜드 스타트는 `applyNotificationAction` 이 나중에 서브를 열어 의도대로 서브
- **고침**: 폴더 키를 저장(`activeFolderKey` 변경마다 저장 효과). 콜드 스타트 때 `startupFolderKey` 가 저장된 폴더 키(오케 폴더일 때) 또는 저장된 선택이 오케 폴더의 서브·메인이면 그 메인창을 연다. 알림 처리는 실행 뒤에 돌아 서브 의도를 지킴
- **정책 판단(보고)**: 서브를 일부러 열어 둔 채 나간 경우도 시작은 메인창으로 감. 서브를 그대로 복원하려면 "마지막으로 본 창 종류"를 따로 저장해야 함 — 결정 필요
- **정리(동작 불변)**: 멈춤 안내 문구 목록이 `FolderOrchestrator` 에 따로 있던 것을 `InterruptedMessages.stoppedNotices`·`isStoppedNotice` 로 옮김
- 시험(Kotlin, CI 에서 돎): `StartupFolderTest` 3건, `InterruptedMessagesTest` 1건. 나머지 검토 결과는 보고
- **폰에서 확인하지 못함**(재설치·재시작 금지). Kotlin 컴파일도 못 함(CI 필요)

### 2026-12-12: 전체 오류 검토 (main 합친 뒤, 버전 그대로, 커밋 전)

- 범위: 최근 변경 중심 — `FolderOrchestrator`(재전송 줄 서기·이어받기 `reconcileRunning`·보관 라운드·자동 재시도), `ChatRunner`, `RetryQueue`, `MainReplyText`, `ChatRunState`, `FailureKind`, `FlowChart`, `InterruptedMessages`, `SessionRepository`, `MainScreen` 의 새 LaunchedEffect, `TabScroll`, `SessionBadgeKind`, 브리지 `/exec`·업로드·경로 처리·토큰 검사. 빠짐: `webview` 주입 JS 전체, `agent`·`network` 나머지, `util`, `ui` 대부분, `tests/injected-js` 와 브리지 시험의 내용(통과 여부만 확인)
- **고친 것**
  1. `reconcileRunning`/`restoredTaskStatus`(`orch/FolderOrchestrator.kt` 1046행 부근): 실행 전에 앱이 꺼져 배분 글이 서브 대화에 없으면 서브의 마지막 글(예전 답)을 이번 실행의 결과로 보고 단계를 완료로 고쳐 메인에 넘겼음 → 배분 글이 없으면 정지로 봄. 진행 문구만 남은 답(`⏳ 배분된 작업을 실행 중...`)도 완료가 아니라 정지로 봄
  2. `reconcileRunning` 의 자동 결과 글이 사용자가 줄 세운 글을 앞지름(`sendNextQueued` 로 바로 보냄) → 사용자 글 뒤에 줄 세움(`queueWithUserPrompt`)
  3. 취소 삼킴: `orch`·`chat` 의 `runCatching { 중단 가능한 호출 }`(규칙·설정·카드 조회·위키) 가 CancellationException 을 삼켜 취소된 작업이 뒤의 상태 쓰기를 계속할 수 있었음 → `suspendRunCatching`(`chat/SafeSuspend.kt`)으로 바꿈
- **검토했지만 고치지 않은 것(결정 필요, 아래 보고)**: 브리지 `/exec` 가 `shell=True` 로 요청 본문의 명령을 실행하고 토큰 검사가 기본적으로 꺼져 있음(앱은 토큰을 보내지 않음) / `trackSubAnswer` 의 `while (sendingMap == true)` 에 시간 제한이 없음 / `FailureKind` 의 자동 재시도 문구가 넓음("connection", "network", "socket", "eof") / `MainScreen` 의 `runCatching { reconcileRunning() }` 이 오류를 조용히 버림 / `SessionRepository.update` 는 바뀐 것이 없어도 저장함
- 시험(Kotlin, CI 에서 돎): `FolderOrchestratorTest` 3건(배분 글 없는 옛 답 정지, 진행 문구 정지, 자동 결과가 사용자 글 뒤로), `SafeSuspendTest` 2건. JS 119건, 브리지 시험 61건 통과. **Kotlin 은 Termux 에서 컴파일하지 못함(CI 필요)**. **폰에서 확인하지 못함**

### 2026-12-12: 폴더 메인의 직접 답이 JSON 원문으로 보이던 문제 (버전 그대로, 커밋 전)

- 증상: 질문 카드 선택지("지금 바로 main에 합치는 PR 만들기")를 보냈더니 메인의 직접 답(assignments 비고 directAnswer 만 있음)이 directAnswer 글이 아니라 `{"summary":…` JSON 원문 한 덩어리로, 끝 `\n\n"}` 앞에서 질문 표식만 빠진 채 보임
- **확정한 것(코드·실험)**: ① 원문(~/.cache/bhtest/raw_directanswer_pr34.json)은 유효한 JSON 이고 `parsePlanJson`·`planFormatError`·`planHasAssignments` 경로(`FolderOrchestrator.kt` run, 계획 단계)는 이 입력에서 directAnswer 글을 보임(질문 표식은 JSON 이스케이프가 풀려 정상 형식이 됨) — 이 경로가 원인이 아님. 단위 시험으로 고정 ② 화면에 보인 모양(JSON 시작, 끝 `\n\n"}`, 표식만 사라짐)은 **JSON 원문이 말풍선 글이 되고** 표시 단계가 이스케이프된 표식(`<<ASK>>{\"question\"…}<</ASK>>`)을 정규식(`askMarkerRegex`)으로 지운 결과와 정확히 같음(파이썬으로 같은 정규식을 돌려 확인, 카드 JSON 은 `\"` 때문에 읽히지 않아 카드도 안 생김) ③ 원문이 그대로 메시지가 될 수 있는 코드 경로 셋을 찾음: (a) `ChatRunner.reattach`(`chat/ChatRunner.kt` 답 쓰는 곳 `reply.text` 그대로) — 메인이 CLI 에 계획을 묻는 중 앱이 종료·재시작되면 되받기가 그 JSON 을 그대로 씀. 설치로 앱이 자주 종료된 날과 맞음 (b) `MainScreen.applyFetched` → `RemoteMerge.merge` — 메인의 CLI 기록은 사용자 글 자리에 배분 요청 전문, 답 자리에 배분 JSON 원문이 있어, 열기·복귀 때 새로고침이 앱의 답(직접 답·카드·요약)을 기록의 답으로 바꿈(기록에서 읽은 답은 앱의 답과 다르면 교체하는 규칙) (c) `FolderOrchestrator` 취합 단계에서 메인이 JSON 으로 답하면 `finalAns` 를 그대로 보고로 씀 + 계획 단계 마지막 대안 `planRaw`
- **확정 못 한 것**: 이번 사건에서 a·b·c 중 실제로 어느 것이 일어났는지는 폰의 기록이 없어 구분하지 못함(셋 다 같은 모양을 만듦)
- 고침: 순수 함수 `chat/MainReplyText.kt`(`readablePlanReply`: 배분 JSON 이면 직접 답, 없으면 summary / `mainReplyForDisplay`). (a) `reattach` 가 폴더 메인이면 `folderMainReattachText` 로 직접 답만 보이고, 서브에게 나누려던 배분이 되받아지면 "서브에게 보내지 못했습니다, 다시 지시" 안내(JSON 안 보임) (b) 폴더 메인에는 웹·CLI 기록 맞추기를 적용하지 않음(`RemoteMerge.appliesTo`) (c) 취합 보고와 계획 단계 대안에 `mainReplyForDisplay` 적용. 읽을 수 없는 JSON 은 지금처럼 ❌ 오류 문구. 디렉트 답의 `<<ASK>>` 는 그대로 질문 카드가 됨
- 시험(Kotlin, CI 에서 돎): `MainReplyTextTest` 6건(원문 상수를 시험 안에 넣음: 이스케이프된 표식이 든 직접 답·표식 없는 직접 답·배분 있는 계획·JSON 이 아닌 글·되받기 글·기록 맞추기 제외·증상 재현), `FolderOrchestratorTest` 3건(원문 입력의 직접 답, 직접 답 변형, 취합 단계 JSON 답), `ChatRunnerTest` 1건(폴더 메인 되받기). 폰 확인 안 함

### 2026-12-12: 흐름도 '!' 원인(서브 막힘 판정)과 한도 초과 표시, 상단 세션 목록 위치 (버전 그대로, 커밋 전)

- **'!' 원인(코드·기록으로 확인)**: 흐름도 단계 상태 `ATTENTION`(`!`)은 실패·정지·질문 대기뿐 아니라 서브가 `[결과] 막힘` 으로 끝낸 것(`subVerdict`→`finalStatus="error"`→`FLOW_FAILED`, `FolderOrchestrator.kt` 워커 블록)도 포함. 서브에게 보낸 지시문 `SUB_VERDICT_RULE` 이 "다 못 했거나 확인하지 못한 것이 있으면 완료라고 쓰지 않는다" 라고 해서, 서브가 이 환경에서 못 하는 Kotlin 컴파일·CI·폰 확인을 이유로 막힘을 씀 → 일이 끝났는데도 단계가 `!`. 실제로 이번 서브 답들이 그렇게 끝남. ❌ 카드는 별개로 한도 초과 오류("You've hit your 5-hour limit · resets 8:10am (UTC)")가 오류 글 그대로 실패로 처리된 것(분류 없음 → 사용자 조치로만 취급, 리셋 시각 안내 없음)
- 고침: `VERDICT_MEANING` 한 문장(맡은 일을 다 했으면 완료, 이 환경에서 확인할 수 없는 Kotlin 컴파일·CI·폰 확인은 막힘이 아니라 완료+본문에 적기, 막힘=사용자 결정·외부 조치 없이는 진행 불가, 실패=시도했지만 안 됨)을 서브 지시 끝(`SUB_VERDICT_RULE`)과 브리지 `NO_SHIP_RULE` 에 같은 말로 넣고, 취합 지시문에도 "본문에 확인 못 함이 있어도 [결과] 완료면 완료" 추가. 한도 초과는 `FailureKind.LIMIT_WAIT`(사용자 조치도 자동 재시도도 아님)로 분류하고, 서브 결과 글을 "⏳ 사용 한도 초과 — 실패·막힘이 아닙니다. 리셋(…) 뒤에 이 단계를 터치해 다시 보내세요(앱이 자동으로 다시 보내지는 않습니다)"로 바꾸며(`limitNotice`, 리셋 시각 `limitResetOf`), 배분 카드 항목은 ⏳(`limit`), 통신 오류 자동 재시도는 하지 않음. 메인 계획·취합 오류도 같은 문구. 새 상태는 만들지 않고 기존 표시(`!`, ⏳)에 문구를 붙임. 한도 리셋 시각에 맞춘 자동 재개는 구현하지 않음(시간대·리셋 문구 해석이 필요해 대안으로 남김)
- **브리지 `scripts/mbta-bridge.py` 를 고쳤으므로 Termux 에서 브리지를 다시 시작해야 반영됨**(이번엔 하지 않음)
- **상단 세션 목록 위치**: 원인 = `MainScreen` 상단 `LazyRow` 의 `tabListState = rememberLazyListState()` 를 선택된 세션으로 움직이는 코드가 아무 데도 없음(`animateScrollToItem`·`scrollToItem` 없음, 유일한 `scrollToItem(0)` 은 대화 목록 `SessionPane`). 그래서 ① 화면 잠금을 풀고 돌아올 때: 사용자가 밀어 둔 위치가 그대로 남음 ② 접는 폰을 펼칠 때: `rememberLazyListState` 는 저장·복원되는 값이라 화면 폭이 바뀌어도 예전 순번·어긋남을 그대로 씀 ③ 앱을 새로 켤 때: 위치는 0 이지만 선택 세션이 오른쪽에 있으면 안 보임. 거기에 목록은 맨 앞에 보이던 카드(key)를 따라가므로 순서가 바뀌면(최근순 정렬·새 세션 삽입 등) 저절로 움직임. 달 모양 수정에서 넣은 `LaunchedEffect`(새 결과 표시 내림)는 `unreadDoneSessions` 만 건드려 정렬·스크롤과 무관하고 사용자 폰에는 아직 안 들어가 있어 이번 증상의 원인이 아님
- 고침: `ui/TabScroll.kt` 순수 함수(`selectedNavKey`·`tabCardFullyVisible`·`scrollTargetForSelected`·`pinnedScrollAfterReorder`). `MainScreen` 상단 줄: 선택 카드 key·앱이 켜짐·화면 폭·목록 유무가 바뀔 때만(세션 상태 아님) 첫 배치를 기다린 뒤 선택된 카드(폴더를 보면 그 폴더)가 통째로 보이는지 보고, 안 보일 때만 그 순번으로 스크롤(첫 카드면 맨 왼쪽). 순서가 바뀌어도 맨 앞에 보이던 카드가 따라 옮겨 가지 않게 같은 순번·어긋남으로 고정
- 시험(Kotlin, CI 에서 돎): `FailureKindTest`(한도 분류·리셋 시각), `FolderOrchestratorTest`(규칙 문장·한도 표시·`limitSourceOf`), `TabScrollTest` 4건. 브리지 `test_no_ship_rule.py` 2건(앱 상수와 같은 문장). **폰에서 확인한 것 없음**: MbtA 가 앞에 있지 않아 화면·UI 덤프를 못 봤고 재설치·조작 금지. 위 원인은 코드 근거이며 실제 스크롤 위치를 본 것이 아님

### 2026-12-12: 다시 보내기 순서 꼬임 수정 — 앱 재시작·줄 서기·오래된 지시 (버전 그대로, 커밋 전)

- **원인 확인(코드·logcat)**: 가설이 맞음. ① 12:52:45 와 12:54:52 에 `killDueToPackageUpdate`(설치로 앱 강제 종료, logcat) → `SessionRepository.restore`(`data/SessionRepository.kt:54`)가 모든 세션을 `InterruptedMessages.interrupt`(`model/InterruptedMessages.kt:46`)해, 메인 흐름도의 '진행' 기록을 전부 `stopRunning()` 으로 **정지** 처리(브리지에서 계속 도는 서브 일도 정지로 보임 → '확인 필요') ② 서브의 진행 줄 "⏳ 배분된 작업을 실행 중..." 은 `progressStarts` 에 없어 재시작 뒤에도 안 닫힘 ③ 12:54:58 의 '🔁 실패한 단계 다시 보냄'은 재시작 **6초 뒤**였고 사용자 터치가 아니라 세션이 열릴 때의 자동 재시도(`onSessionOpened`, `MainScreen` 의 `LaunchedEffect`)로 판단됨(터치였는지는 기록으로 구분 못 함) — 정지 기록이 낡았어도 `lastDispatchedTask` 가 서브의 **마지막** 배분 글(예전 Mermaid 제거 지시)을 그대로 다시 보냈고 기록된 실행과 같은 실행인지 확인하지 않았음 ④ 새 지시를 받은 서브는 reattach 중이라 `sendingMap` 이 true 여서 `WORKER_BUSY` 로 실패 처리 ⑤ 다시 보내기는 메인이 바쁘면 그냥 버려졌고(`BUSY`), 실행 글 "🔁 …"이 `run` 의 '직전 지시' 찾기에 걸려 새 지시에 "[참고] 직전 지시: 🔁 …"로 섞임
- 고침: 1) 다시 보내기는 메인이 일하는 중이거나 큐에 일이 있으면 **기존 큐 뒤에 표식 글로 줄 섬**(`chat/RetryQueue.kt`, 같은 단계 한 번만) — 끊거나 대체하지 않음 2) 사용자의 새 글은 `queueWithUserPrompt` 로 항상 표식 앞. 새 지시의 '직전 지시' 찾기가 앱 자동 글(`isAutoUserText`: 🔁·[자동]·이어받은 결과)을 건너뜀 3) 단계 기록의 실행과 서브 대화의 배분 글(id `disp_<실행>_<서브>`)이 같은 실행이고 마지막 배분이며 그 뒤 마치지 않았을 때만 보냄(`retryVerdict`). 이미 마쳤으면 단계를 완료로 고치고, 아니면 이유를 토스트(터치일 때만) 4) 줄 선 동안 그 단계가 새 지시를 받으면(`queueWithoutRetrySteps`) 또는 순서가 왔을 때 이미 완료·새 지시면 뺌 5) 재시작 때 이어받는 서브(`CHECKING`)의 '진행' 기록은 정지로 안 바꾸고(`keepRereadableRunning`), 끝나면 `reconcileRunning` 이 서브의 마지막 글로 단계 상태를 맞추고 메인에 결과를 넘겨 취합. 기존 되받기·새로고침(`refreshSessionFromRemote`)을 그대로 씀 6) 서브가 응답 중이면 `BUSY_WAIT_MS`(30분)까지 기다렸다 보내고 취합(`busyWaitMs`), 넘으면 예전처럼 건너뜀
- 못 한 것/한계: 예전 기록(이 판 이전에 만든 실행)은 배분 글 id 가 달라 `retryVerdict` 가 판단할 수 없다고 보고 다시 보내지 않음(터치해도 이유만 표시) / 웹 서브의 이어받기 결과 반영은 새로고침 속도에 달림 / 다시 보내던 메인 실행을 사용자가 '바로 보내기'로 끊으면 그 일은 사라지지 않고 정지 기록으로 남아 터치로 다시 보낼 수 있음(자동 재시도는 안 함) / 폰에서 확인하지 않음(재설치·재시작 금지 지시), logcat 으로는 설치 시각과 6초 간격만 확인
- 시험(Kotlin, CI 에서 돎): `FolderOrchestratorTest`(줄 서기·한 번만·새 지시 앞서기·큐에서 빠짐·낡은 기록 안 보냄·이미 끝난 일은 완료로·판정 8종·배분 글 id·서브 대기 후 전송·직전 지시 섞임·재시작 복원·이어받기 결과 취합), `RetryQueueTest` 4건, `InterruptedMessagesTest` 1건, `ChatRunnerTest` 1건. JS 119건 통과

### 2026-12-12: 달 모양 아이콘(완료 미확인) 원인과 수정, 상태 용어표 (버전 그대로, 커밋 전)

- 증상: 작업이 끝났는데 아직 안 열어 본 세션이 체크가 아니라 달로 보임. 달(`MoonMark`)은 "확인함·쉬는 중" 표시이고, 체크는 `unreadDoneSessions` 에 들어 있을 때만 그려짐 → 끝난 답이 '새 결과'로 기록되지 않는 경우가 원인
- 원인(코드로 확인): ① `ChatRunner`(전송·되받기 3곳)와 `FolderOrchestrator` 가 "지금 선택된 세션이 아닐 때만" 기록(`currentActiveSessionId() != id`). 선택된 세션이어도 **앱이 백그라운드이거나 폴더 본문(메인창)을 보는 중이면** 기록되지 않아 달이 됨 ② **오케 서브는 끝나도 한 번도 기록하지 않음**(메인만 기록) → 서브 카드가 항상 달 ③ 앱으로 돌아와도 그 세션을 보게 되었을 때 표시를 내리는 곳이 세션 선택 시점뿐
- 수정: `ChatEnv.isSessionInView`/`OrchEnv.isSessionInView`(그 세션이 선택돼 있고 앱이 켜져 있고 폴더 본문이 아님)로 판정을 바꿈. 서브가 끝나면(정지 제외) 보고 있지 않을 때 새 결과로 기록. 앱이 다시 켜져 그 세션이 보이면 표시를 내림(`MainScreen` LaunchedEffect). 종류 판정은 순수 함수 `sessionBadgeKind`(진행 > 오류 > 질문 > 새 결과 > 쉼)로 세션 마크와 폴더 묶음 마크가 같이 씀. 접근성 설명 "완료"→"완료(새 결과)", "대기"→"확인함·대기"
- 의도 유지: 열어 본 뒤에는 지금처럼 달(확인함)로 바뀜. 일반 체크로 남기자는 의견이면 결정 필요(아래)
- 시험(Kotlin, CI 에서 돎): `SessionBadgeKindTest` 2건, `ChatRunnerTest` 3건(안 보는 세션·보는 중·앱 백그라운드), `FolderOrchestratorTest` 1건(끝난 서브 새 결과·정지한 서브는 아님)
- **폰에서 확인한 것**: test231 설치(`adb install -r`, 성공)와 무선 디버깅 연결뿐. **재현은 못 함**: 가상 화면으로 앱을 띄우려 했으나 MbtA 가 폰 화면에서 사용 중이라(도구가 `--force` 허락을 요구) 사용자 허락 없이 화면을 뺏지 않으려고 중단. 그래서 달이 어떤 경로로 떴는지는 코드 근거로만 추정했고 캡처 증거는 없음. 폰 화면을 읽기 전용으로 한 번 찍은 파일은 사용자 개인 내용이 있어 `~/.trash/` 로 옮김
- 상태 용어표: `docs/STATUS_TERMS.md` 새로 작성(코드를 읽어 만든 것, 폰 확인 안 함). 같은 뜻 다른 이름·같은 이름 다른 뜻 목록과 통일 이름 제안 포함(코드는 안 바꿈)

### 2026-12-12: 오케 정책 1·5·6 마무리와 자동 재시도 (버전 그대로, 커밋 전)

- 정책 1(질문 대기 기록 유지): 새 지시·메인 전송이 와도 `deferredRounds` 와 흐름도 `FLOW_ASKING` 을 지우지 않음(`run` 의 `clearAsking`·보관분 삭제 제거). 보관분은 라운드별로 따로 두는 구조로 바꿈(`DeferredRound.id`·`mainId`, `deferredOf`·`removeDeferredOf`). **택한 방식**: 새 라운드가 질문 대기 서브에게 일을 주면(`supersedeDeferred`) 예전 보관분에서 그 서브를 "(새 지시로 대체됨)"으로 정리하고(흐름도의 그 서브 질문 대기 기록은 `assign` 이 새 지시로 바꿈), 예전 보관분이 준비되면 새 라운드 결과와 섞지 않고 따로 한 번 취합. 메인이 바빠 못 보낸 취합은 그 라운드가 끝날 때 오케가 이어서 보냄(`resumeReadyDeferred`). 폴더 정지는 보관분을 모두 버림
- 정책 5(실패 단계 터치로 다시 보내기): 작은 보기·확대 창에서 실패·정지 단계를 터치하면 `FolderOrchestrator.retrySteps` 가 서브의 마지막 `[메인 배분 · …]` 글(원래 지시 전문)을 같은 서브에 다시 보내고 메인 취합까지 이어 감. 질문 대기·진행·완료 단계의 터치(서브로 이동)와 길게 누르기 창은 그대로. 길게 누르기 창의 담당 서브 줄 '(열기)' 가 이미 서브 열기라 추가하지 않음. 메인이나 서브가 진행 중이면 보내지 않고(두 번 누름 방지), 원래 지시를 못 찾으면 보내지 않고 안내. 표시는 토스트 "서브 '이름' 에 다시 보냄" + 흐름도 진행 표시
- 정책 6(오케 판정 통일): `model.isOrchMain`·`isOrchSub` 순수 함수 하나(메인 AI 를 골랐거나 예전 대화가 있는 폴더 메인이 있는 폴더)를 입력창 잠금·서브 커밋 금지(`noShip`)·화면 `isFolderOrch` 가 같이 씀. 메인 AI 를 아직 안 고른 폴더는 일반 폴더(입력 잠금도 커밋 금지도 없음)
- B(자동 재시도): `classifyFailure`(`model/FailureKind.kt`)가 실패를 사용자 조치 필요/자동 재시도로 가름. 오케 폴더의 메인이나 서브 세션이 열리면(`MainScreen` 이 신호만 줌) `onSessionOpened` 가 자동 재시도 가능한 실패 단계를 같은 경로로 한 번 다시 보냄. 단계에 `autoRetried` 표시(영속, 완료되면 풀림·사용자가 터치로 다시 보내면 풀림)로 무한 반복 방지. 메인이 라운드 중·서브 응답 중·컴팩트 중·인터넷 없음(`OrchEnv.isOnline`)이면 안 보냄. 표시는 토스트 "자동으로 다시 보냄(서브 '이름')"만, 새 팝업 없음
- 시험(Kotlin, CI 에서 돎): `FolderOrchestratorTest`(새 지시가 보관·질문 대기 유지, 대체 후 따로 취합, 정지가 보관분 버림, 터치 재전송·중복 방지·원래 지시 없음·재시도 불가 상태, 자동 재시도 한 번·서브만·사용자 조치/오프라인/메인 바쁨/일반 폴더 건너뜀, `autoRetryStepIds`, `lastDispatchedTask`), `FailureKindTest` 3건, `FlowChartTest` 2건(`autoRetried`·`retryTask`), `OrchMigrationTest` 판정 통일 1건. JS 시험 통과. Kotlin 은 Termux 에서 컴파일·실행하지 못함(CI 필요), 폰 확인 안 함
- 알려진 한계: 로컬 브리지(같은 폰)만 쓰는 서브도 인터넷이 없으면 자동 재시도를 안 함 / 원래 지시는 서브 대화의 마지막 배분 글이라 서브에 여러 단계가 합쳐진 경우 합친 지시 전체를 다시 보냄 / 앱을 종료하면 메모리의 보관분은 사라짐(흐름도 질문 대기 기록은 남음)

### 2026-12-12: 오케 정책 3건 — 질문 대기 취합 보류, 전부 실패하면 멈춤, 막힘·실패도 메인에 알림 (버전 그대로, 커밋 전)

- 질문 대기 취합 보류(정책 2): 한 라운드에서 서브가 `<<ASK>>` 질문으로 멈추면(`ASKED_RESULT_PREFIX`) 메인 취합·다음 라운드를 돌리지 않고, 끝난 서브 결과를 `ChatRunState.deferredRounds`(`DeferredRound`: 라운드·원래 지시·카드·결과·실패·대기 서브)에 보관. 메인창에는 "서브 'X' 의 질문 답 대기 중" 줄만 보임(알림 포함). 사용자가 그 서브에서 답해 끝나면 `MainScreen.trackSubAnswer` 가 `settleDeferred` 로 합치고, 마지막 대기 서브가 끝났을 때만 자동 글(`DEFERRED_RESUME_PREFIX` 로 시작)로 메인을 불러 `run` 의 `carried` 경로가 보관분+새 결과를 한 번에 취합(서브에게 다시 보내지 않음). 서브가 또 질문하면 계속 대기. 새 지시·폴더 정지·세션 삭제는 보관분을 버리거나(삭제된 서브는 실패로 두고 이어 감) 정리. 웹에서 앞 질문 카드가 남아 보내지 못한 경우(`heldForQuestion`)는 답이 서브 채팅이 아니라 카드라 보류 대상이 아님(예전처럼 바로 보고)
- 전부 실패(정책 3): 한 라운드의 서브 결과가 모두 실패(오류·막힘·실패·정지)이고 질문 대기가 없으면 취합 요청에 "다음 배분 없이 원인 요약과 사용자 확인 필요만" 요구하고 다음 라운드로 넘어가지 않음(`allFailed`). 일부만 실패하면 그대로 계속
- 막힘·실패 알림(정책 4): 질문 답을 받은 서브가 막힘·실패로 끝나도 완료처럼 메인에 결과를 넘김(`subAnsweredNote(failed)`). 흐름도 표시는 실패 그대로
- 시험(Kotlin, CI 에서 돎): `FolderOrchestratorTest` 6건(질문 대기 시 취합 보류·보관, 마지막 대기 서브가 끝나면 한 번만 취합, 새 지시가 보관분을 버림, `settleDeferred`·세션 삭제, 전부 실패 시 정지, 일부 실패는 계속), `FolderTabSyncTest` 알림 글 1건. JS 119건 통과. 폰 확인 안 함
- 남은 위험: 대기 서브가 끝났을 때 메인이 다른 응답 중이면 자동 취합이 못 가고 보관분은 다음 사용자 지시에 버려짐 / 질문 대기 서브를 사용자가 끝내 안 답하면 취합은 영영 보류(새 지시로 풀림) / 앱을 완전히 종료하면 보관분(메모리)은 사라짐

### 2026-12-12: 폴더 오케 전체 점검·수정 (버전 그대로, 커밋 전)

- 범위: `FolderOrchestrator`·`FlowChart`·`FlowPatchParser`·`WorkerQuestionPick`·`MainScreen` 의 서브 질문 이어받기(`trackSubAnswer`)·`ChatRunner` 의 오케 분기·`SessionPane(chatLocked)`·메인/서브 프롬프트 전부. 계층 규칙(model→ui 역방향 import, ui 의 전송·저장 직접 호출, chat 의 android import)은 어긴 곳 없음, `ChatRunState` 에 둔 상태(`folderActiveWorkerIds`·`sendingMap`·`activeJobs`)는 라운드 사이에도 유지, 라운드 값(`round`·`presetPlan`)은 인자로 넘김
- 고침: ① 차트에 없는 단계 id(상한 12개 초과·오타)를 두 서브가 같이 쓰면 둘째 서브의 일이 첫째 서브로 넘어가던 것(`stepOwners` 규칙이 없는 단계에도 적용) → 차트(+이번 `chart.add`)에 없는 id 는 단계 없이 실행(`knownSteps`) ② 배분이 끝내 맞지 않으면(없는 sessionId·빈 task) 배분 JSON 원문을 답으로 보여 주던 것 → 오류 문구 ③ 안 쓰이는 `newWorkers` 정의로 빈 서브를 만들고 모델을 묻던 것 → 배분이 쓰는 키만(`usedNewWorkers`) ④ 서브 지시에 저장소 작업 금지·`<<ASK>>` 형식이 없었음(웹·API 서브는 브리지 규칙을 못 받음) → `SUB_GUARD_RULE` ⑤ 메인 지시 문구 모순("분배·취합만" ↔ "빌드·커밋은 당신이 직접") → 서브 작업이 모두 끝난 취합 단계에서만, 그리고 stepId 는 차트에 있는 id 여야 한다는 줄 추가 ⑥ 마지막 라운드(5)에 취합 요청이 한도 도달을 모름 → 알려 줌 ⑦ 질문 답 뒤 서브가 `[결과] 막힘|실패` 로 끝나도 흐름도에 완료로 보이던 것(오케 실행과 다름) → 실패 표시(`trackSubAnswer`)
- 시험(Kotlin, CI 에서 돎): `FolderOrchestratorTest` 6건(맞지 않는 배분은 오류, 없는 단계 id 가 가로채지 않음, 안 쓰이는 새 서브 안 만듦, `usedNewWorkers`, 서브 지시의 `SUB_GUARD_RULE`·`noShip`, 마지막 라운드 문구). JS 시험 119건 통과, Kotlin 은 Termux 에서 컴파일·실행하지 못함(CI 필요)
- 정책 결정 필요(고치지 않음): 질문 대기 중 사용자가 메인에 새 지시를 보내면 흐름도의 질문 대기 기록이 지워져 바로가기·자동 이어가기가 끊김 / 한 서브가 질문 대기인 채 다른 서브가 끝나면 취합이 그 서브 답을 못 받음 / 모든 서브가 실패해도 라운드를 계속 돎(최대 5) / 질문 대기 서브가 막힘·실패로 끝나면 메인에 자동 알림이 가지 않음(완료일 때만) / 서브 화면은 입력창이 없어 실패한 서브를 직접 재시도할 수 없음
- 사용자 지시문에 있던 `ConductorProtocol`·`OrchSubNumbers` 는 이미 삭제됨(test221·test227): 대상에서 제외

### 2026-12-12: 위키 화면·연결관계·모든 AI 읽고 쓰기·git 동기화 (브리지 v37, 0.8.72-test228, 355)
- 연결관계: 사실 안의 `[[페이지]]`(`[[페이지|별칭]]`·`[[페이지#제목]]` 포함)를 링크로 읽고, 가리키는 페이지를 역링크로 계산. `wiki_read` 끝에 역링크 줄. 기록 때 링크 안의 `|` 는 걷지 않음
- 앱용 경로: `GET /wiki/pages`·`/wiki/page?name=`·`/wiki/search?q=`, `POST /wiki/record`(출처 필수, 실패는 400)
- 모든 AI: Claude Code 는 MCP 도구 그대로. 웹·API·agy·OpenCode 는 글 표식 — 답 전체가 `[[WIKI: 검색어]]` 면 앱이 찾아 결과를 다음 글로 보냄(조회 결과 뒤에는 다시 조회 안 함), 답 안의 `[[WIKI+ 페이지 | 사실 | 출처]]`(끝에 `| f번호` 면 그 사실 종료) 줄은 앱이 기록하고 결과를 짧게 알림. 안내 글은 웹·브리지 세션은 앱을 켠 뒤 한 번, API 는 매번, 셸 명령·슬래시 명령·Claude Code 는 안 붙임. 일반 대화만 (오케 서브 제외)
- 앱 화면: 설정 > 데이터 · 사용량 > 위키 '열기'. 검색, 페이지 목록(사실·끝남 수), 페이지(끝난 사실은 회색 취소선·종료일·대체 id), 연결·역링크를 눌러 이동, 뒤로. 읽기 전용. 브리지가 꺼졌거나 v37 아래면 안내
- git 동기화: 기록 뒤 위키 폴더가 git 저장소 안이면 위키 폴더만 커밋(`위키: 페이지`), `origin` 이 있으면 뒤에서 푸시(거절되면 `pull --rebase` 뒤 한 번 더, 꼬이면 되돌림). 저장소가 아니면 아무것도 안 함(`git init` 안 함), `MBTA_WIKI_GIT=0` 이면 끔. 원격은 비공개 `mbta-wiki-vault`(예전 볼트 백업이 들어 있음) 로 사용자가 정함. 위키 내용은 이 공개 저장소에 넣지 않음
- 시험: `tests/bridge/test_wiki_lite.py` 17건(링크·역링크, 줄 나누기·목록, HTTP 경로, 저장소 아니면 안 건드림, 위키 폴더만 커밋·푸시, 원격이 앞서면 받아서 얹고 푸시, 원격 없으면 커밋만, `/health` v37), 브리지 시험 59건·JS 119건 통과. 앱 `WikiLookupTest` 3건·`ChatRunnerTest` 위키 2건 추가(CI 에서 돎). 폰·실제 원격 푸시는 확인하지 않음. 브리지 재시작 필요

### 2026-12-12: 흐름도 번호 → 회사 마크, 머리줄 마크로 AI 바꾸기 (0.8.72-test227, 354)

- 사용자 요청: 오케 카드의 1~5 번호를 모델 마크로(짧은 이름 없이 마크만), 한 단계는 한 서브만 맡으므로 중복 구분 없음. 이름 왼쪽(마크)을 누르면 AI 바꾸기, 오케·일반 세션 같음. 다른 AI 로 바꿀 때 앞 대화 원문 자동 첨부
- 흐름도 노드: 서브 번호 대신 담당 서브의 회사 마크(`FlowOwner`, `ProviderMarkIcon`). 없어진 세션은 "닫힌 세션" 그대로
- 폴더 카드(세로 카드 줄·가로 사이드바) 오른쪽 번호 삭제(왼쪽에 이미 마크). `OrchSubNumbers.kt`·`SubNumberBadge`·`OrchSubNumbersTest` 삭제
- 세션 머리줄: 마크를 누르면 AI(연결·모델) 바꾸기 창, 이름을 누르면 이름 수정(예전엔 둘 다 이름 수정). 답하는 중이면 안내만. 폴더 메인 AI 선택과 같은 `changeSessionAi`(연결이 바뀌면 웹 대화 주소·CLI 세션·effort 비움)
- 원문 첨부: 새 연결이 웹·CLI 브리지(`forgetsAppHistory`)이고 대화가 있으면 `carryTranscript` 켬. 다음 전송(일반·오케 메인·오케 서브) 앞에 `HandoffText.carryBlock` 원문을 붙이고 답을 받으면 끔(실패·질문 대기면 유지). API 는 앱이 기록을 늘 보내므로 안 붙임. @멘션·슬래시 명령엔 안 붙임
- 알려진 한계: 원문을 본문에 그대로 붙임(세션 전달의 6000자 초과 .txt 전환은 안 씀). 아주 긴 대화는 웹 글자 수 제한에 걸릴 수 있음
- 시험: `FlowLayoutTest` 마크 1건, `ChatRunnerTest` 원문 첨부 2건(Kotlin 은 CI), JS 시험 통과. 폰 확인 안 함

### 2026-12-12: 폴더 오케 효율 기능 되살림 (0.8.72-test226, 353)
- 예전 세션 오케(`OrchRunner`·`Conductor`)에만 있던 기능 중 효율에 도움 되는 것만 폴더 오케(`FolderOrchestrator`)로 옮김
- 형식 오류 재요청: 메인 배분 JSON 을 못 읽거나(`planFormatError`) 배분 대상이 하나도 맞지 않으면 이유와 함께 최대 2번(`MAX_PLAN_REWRITES`) 다시 요청. 그래도 못 읽으면 깨진 JSON 대신 오류로 표시. 라운드 취합의 깨진 배분도 다음 라운드로 넘겨 같은 재요청을 거침
- 통신 오류 재시도: CLI·API 서브가 아무 답 없이 오류면 2초 뒤 1번 다시 보냄. 웹은 같은 글이 두 번 올라갈 수 있어 뺌. 브리지는 같은 `requestId` 면 기존 작업에 다시 붙어 두 번 실행되지 않음
- 서브 판정 줄: 서브 지시 끝에 `[결과] 완료|막힘|실패 — 요약` 규칙(`SUB_VERDICT_RULE`). 막힘·실패면 카드·흐름도에 완료로 보이지 않음(`subVerdict`). 취합 요청도 이 줄을 보고 정하게 함
- API 서브 전역 규칙: 메인처럼 `fetchGlobalRules` 를 `systemPrompt` 로 받음 (웹·CLI 는 자기 설정에서 읽어 그대로)
- 정리: 새 세션 창의 안 쓰이던 '최대 지휘 반복'·'서브에게 맡기기' 칸(`OrchLimits`) 제거
- 넣지 않은 것: 서브 시간 제한·전체 예산(긴 빌드를 끊음), after 의존·실패 시 건너뛰기(라운드로 충분), 서브별 워크트리(합치기가 사용자 몫), 모델 불일치 경고
- 시험: `FolderOrchestratorTest` 9건 추가(깨진 JSON 재요청·없는 서브 재요청·2번 뒤 포기·통신 오류 1번 재시도·부분 답·두 번째 실패는 재시도 안 함·API 규칙·판정 줄·CLI 규칙 없음·판정 읽기). 폰에서 확인하지 않음

### 2026-12-12: 브리지에 가벼운 위키 다시 넣음 (브리지 v36, 0.8.72-test225, 352)
- 앤트로픽 Knowledge Wiki 규칙만 따옴: 주제마다 md 한 장(`~/storage/shared/MbtA-Vault/wiki/`, `MBTA_WIKI` 로 바꿈), 사실 한 줄 = `- [f3] 내용 | 출처: … | 시작일~`. 출처 없으면 기록 거부. 바뀐 사실은 지우지 않고 취소선·종료일·`대체: f4`
- Claude CLI(`/claude`) 호출에 MCP 도구 3개(`wiki_search`·`wiki_read`·`wiki_record`)를 항상 붙임(`--mcp-config` 로 브리지를 `--wiki-mcp` 로 띄움, 허용 목록에 넣어 권한 질문 없음). 앱 수정 없음
- 넣지 않은 것: SQLite, CLI 답 자동 기록, 정기 정리, HTTP 경로, 앱 화면. 예전 `knowledge.db`·`llm-wiki` 는 손대지도 읽지도 않음. `mbta-linux` 위키 보기에서 이 폴더를 지정하면 열림(md·`# 제목`·`[[링크]]` 형식)
- 시험: `tests/bridge/test_wiki_lite.py` 10건(출처 필수·종료일 보존·형식 깨는 글자·폴더 밖 차단·현재 사실 우선 검색·MCP 서버·claude 인자·`/health` v36), 브리지 시험 52건·JS 119건 통과(`test_idempotent_jobs` 의 재전송 시험은 main 에서도 5번 중 3번 실패하는 예전 흔들림). 임시 HOME 으로 브리지를 띄워 `/health` v36 확인. 실제 Claude CLI 가 도구를 부르는 것은 확인하지 않음. 브리지 재시작 필요. 폰에서 확인하지 않음

### 2026-12-11: test223 줄기에 main 의 정리·수정 합침 (브리지 v35, 0.8.72-test224, 351)
- 배경: `restructure-3-2` 가 test213~test223 을 따로 빌드했고, main 은 test212 시점에서 다시 들여와 test214·test215 를 만듦. 이름이 겹치고 versionCode 가 낮아(342 < 350) test223 이 깔린 폰에 main 판이 안 깔림. 이 판으로 두 줄기를 합치고 main 을 test223 줄기로 바꿈
- 폴더 오케: 배분 뒤 1초 카운트다운·'지금 실행' 버튼 제거, 바로 실행
- 위키: 앱의 RAG 힌트·API 위키 도구·위키 화면 제거, 브리지 위키 코드(지식 DB·볼트·LLM Wiki·`--wiki-mcp`·CLI/OpenCode 답 자동 기록) 제거. 볼트·`knowledge.db` 파일은 지우지 않음. 브리지 재시작 필요
- 브리지 번호: main·test223 이 34 를 다른 내용으로 썼으므로 35 로 올림
- 쓰지 않는 `_legacy-wiki-backup/` 폴더 삭제
- 앱 업데이트: 같은 0.8.72 안에서 test 번호를 비교하지 않아 새 시험판을 못 알아보던 문제 수정
- 폴더 오케 수정: 서브 하나만 정지해도 전체가 끝나던 것(중단으로 기록하고 취합), 웹 모델·effort 설정을 실행의 첫 요청에 적용, 같은 폴더 CLI 서브는 하나씩 실행, 폴더 작업 중 서브에 쌓인 글·예외 뒤 메인 대기열 이어 보내기
- 서브 대화 초기화·AI 변경 때 워크트리를 버리지 않음
- 이미 없던 것: 예전 지침 형식(`ConductorProtocol` 은 test221 에서 삭제), Mermaid(test213 에서 제거)

### 2026-12-10: OpenCode 로컬 브릿지 선택지 추가 (0.8.72-test223, 350)

- 브릿지 v34: `scripts/mbta-bridge.py` 에 `/opencode` 추가. `opencode run --format json` 으로 답변·세션ID·토큰을 읽고, `opencode:{mbta세션}` 으로 대화를 이어 감. `--session` 재개, `--title`(첫 요청), `--auto`(앱 권한 auto/skip), 큰 글은 표준입력, `cwd` 와 `PWD` 를 맞춰 프로젝트 폴더 유지
- 세션 목록·대화·모델: `opencode.db` 의 `session_v2`·`session_message` 를 읽고(스키마가 다르면 `opencode session list/export` 로 대체), 모델은 `opencode models` 에서 읽음. `/commands` 는 빈 목록, `/quota` 는 미지원 안내
- 앱: `bridgeKind()` 가 `/opencode` 를 `opencode` 로 구분, `autoDetectConnection`·기본 모델(CLI 기본값)·모델/effort 목록·`AiApiClient` 로컬 브릿지 판정에 반영. 설정의 `브릿지` 그룹과 로컬 브릿지 편집 창에 `OpenCode` 선택지 추가, 목록 아이콘 `OC`
- 대화 다시 읽기: 시스템 규칙을 사용자 글 앞에 붙이는 대신 `[MBTA_USER_PROMPT]` 구분자로 잘라 내 앱 말풍선에는 실제 요청만 표시. `/start_job` 결과에 OpenCode 실제 세션 ID 를 `cli_session_id` 로 따로 담아 앱이 저장·미리보기·다시 열기에 사용
- 시험: `tests/bridge/test_opencode.py` 6건, JS 128건 통과. `Connections.kt`+`OpenCodeBridgeTest` 는 로컬 `kotlinc` 로 컴파일해 4건 통과. 브릿지를 v34 로 재시작해 `/opencode` 새 대화·이어가기·세션 목록·대화·모델·쿼터·명령 응답과 앱과 같은 `/start_job`→`/job_status` 경로(`cli_session_id` 전달)를 curl 로 확인. **앱 APK 빌드·폰 화면 확인은 하지 않음**

### 2026-12-10: 오케 서브 화면 입력창 숨김, 흐름도·세션카드에 서브 번호 (0.8.72-test223, 350)

- 서브 화면(`SessionPane` `chatLocked`): 오케 폴더(`isFolderOrch`)의 메인이 아닌 세션은 채팅 입력란·보내기를 숨김. 질문이 있을 때만 기존 질문창이 뜨고 답은 그 서브로 바로 감(답 뒤 흐름도·메인 이어가기는 기존 `trackSubAnswer`). 메인·일반 세션은 그대로
- 서브 번호: `model/OrchSubNumbers.kt` `folderSubNumbers` 한 곳에서 계산(폴더 메인 제외, 만든 시각→id 순 1부터, 카드 끌어 옮기기와 무관하게 고정)
  - 흐름도 노드(작은 보기·확대 창)는 세션 이름 대신 번호만(`flowOwnerLabel`). 담당 세션이 없어졌으면 "닫힌 세션", 담당 없음은 표시 없음
  - 폴더 하위 세션카드(세로 카드 줄·가로 사이드바) 오른쪽 끝에 작은 번호(`SubNumberBadge`). 기존 제목·역할 표시는 그대로
- 시험: `OrchSubNumbersTest` 3건, `FlowLayoutTest` 번호 표시 1건(Kotlin 은 CI 에서), JS 128건 통과. 폰 확인 안 함
- 남은 확인: 오케 폴더는 A단계에서 카드 줄이 펼쳐지지 않아 카드 번호는 오케가 아닌 폴더에서만 보임. 단계 길게 누르기 창(`FlowStepDialog`)은 지금도 세션 이름을 보임

### 2026-12-10: 세션 화면의 예전 세션 오케 화면 정리 (0.8.72-test222, 349)

- `SessionPane`: 서브 연결 창(`showAttachOrchDialog`), 서브 실행 목록 줄, 서브 실행 상세 창(중지·재실행·워크트리 병합/삭제) 제거. 오케 버튼과 `/orchestrate` 는 폴더 오케만
- `MainScreen`: `attachOrchestrationToSession`, `resetSubConversations`, `subWebKey`·`releaseSubViews` 제거
- 모델의 예전 필드(`isOrchestration`·`subAgents`·`subagentRuns`)는 옛 데이터 옮기기(`migrateSessionOrch`)에 필요해 남김. 새 세션 창의 오케 만들기(`SubAgentEditor`)는 폴더 오케 생성으로 쓰여 남김. 폰 확인 안 함

### 2026-12-10: 오케 개편 D단계 — 빌드·커밋은 메인만, 예전 세션 오케 실행기 삭제 (0.8.72-test221, 348)

- 삭제(사용자 지목): `orch/OrchRunner.kt`, `orch/Conductor.kt`, `orch/ConductorProtocol.kt`, `ConductorTest.kt`. `OrchEnv` 는 `orch/OrchEnv.kt` 로(워크트리 함수 뺌), `modelMismatch` 는 `ChatRunner.kt` 로. `ChatEnv.startOrchestration` 과 ChatRunner 의 세션 오케 분기 제거
- 서브는 커밋·푸시·빌드 금지: 폴더 오케 워커 요청과 오케 폴더 서브의 일반 대화에 `noShip` → 브리지가 Claude CLI 에 `--disallowedTools`(git commit/push/tag, gh workflow/release, gradle) + 규칙 글, agy 는 규칙 글만(도구 차단 옵션 없음)
- 시험: 브리지 `test_wiki_mcp.py` no_ship 2건 통과(위키 시험 9건 실패는 변경 전에도 같음), `OrchMigrationTest` isOrchSub, `ChatRunnerTest` modelMismatch. **브리지는 Termux 에서 다시 시작해야 적용**. 폰 확인 안 함

### 2026-12-10: 오케 개편 C단계 — 라운드 자동 반복, 한 단계 한 서브, 세션 오케 옮기기 (0.8.72-test220, 347)

- 라운드: 메인 취합 답이 다음 배분 JSON 이면 자동으로 다음 라운드(최대 5). 질문 대기 서브가 있으면 멈추고, 사용자가 그 서브에서 답해 서브가 끝나면 메인에 결과를 보내 이어 감(`trackSubAnswer`, `subAnsweredNote`)
- 한 단계 = 한 서브(사용자 규칙): 같은 단계를 두 서브가 맡지 않음, 한 서브는 여러 단계 가능. `FlowChart.assign` 이 담당을 교체, 계획은 기존 담당에게 몰아줌. 흐름도 탭의 "어느 서브로" 선택 창 없앰
- 예전 세션 오케(세션 안 서브)는 앱 시작 시 폴더 오케로 옮김(폴더 메인 + 서브 세션, 대화 기록 유지). 새 세션 창·세션 화면 오케 버튼도 폴더 오케로
- 시험: `FolderOrchestratorTest` 라운드 2건, `OrchMigrationTest`, `FlowChartTest` 담당 1명. 폰 확인 안 함

### 2026-12-10: 오케 개편 B단계 — 메인 계획대로 서브 자동 생성, 만들기 전 AI·모델 선택 (0.8.72-test219, 346)

- 계획(`FolderOrchestrator`): 메인 지시문에 "명령·분배·취합만", "맞는 기존 서브 재사용이 기본, 없을 때만 `newWorkers`(최대 6개)", "비슷한 단계 여럿은 한 서브에게". 팀이 없어도 늘 계획을 받음(예전엔 메인 단독 답). `parseNewWorkers`
- 새 서브: 만들기 전에 `OrchEnv.pickNewWorkerModels` 로 서브마다 AI·모델 선택 창(기본 = 메인 연결·모델, 첫 창 '모두 기본값', 바깥 누름·'기본값' = 메인 것). 기다리는 동안 알림. 고른 뒤 폴더에 세션을 만들고 계획의 key 를 새 세션 id 로 바꿔 배분. 창은 `ui/FolderMainPickerDialog.kt` 의 `WorkerModelPickerDialogs`(메인 선택 창을 넓혀 재사용), 요청 줄은 `MainScreen.workerPicks`
- 한 서브 여러 단계: 같은 서브 배분을 합칠 때 다른 단계들을 `moreStepIds` 로 남겨 흐름도의 모든 단계에 그 서브를 표시
- 정리: 화면에서 쓰지 않게 된 `chat/WorkerQuestionAnswerer.kt`·`WorkerQuestionAnswererTest.kt` 삭제(사용자 지목). 아직 쓰는 `askJsonOf` 와 그 시험은 `WorkerQuestionPick` 으로 옮김
- 시험: `FolderOrchestratorTest` 4개 추가. 폰에서 확인하지 않음

### 2026-12-10: 오케 개편 A단계 — 탭 대신 흐름도로 서브 이동 (0.8.72-test218, 345)

- 개편 방향(사용자 결정): 채팅·명령은 메인창, 서브는 메인 계획에 따라 자동 생성(만들기 전 모델 선택, 기본 = 메인 모델, 첫 창에 '모두 기본값'), 기존 서브 재사용이 기본, 질문 답은 서브에서, 커밋·빌드는 메인만, 한 서브가 비슷한 단계 여럿 담당, 세션 오케·폴더 오케 통일(기존 세션 오케는 폴더로 옮기고 서브 워크트리는 없앰). 단계: A 화면 → B 서브 자동 생성·모델 선택 → C 통일·라운드 반복 → D 커밋·빌드 잠금
- A(이번): 오케 폴더는 상단 탭·가로 사이드바에서 펼치지 않음(서브 숨김, ▼ 없음, `visibleExpandedFolder`). 메인창 맨 위에 흐름도(세로 화면 포함). 서브 화면 맨 위 '← 메인' 줄
- 흐름도: 단계를 누르면 담당 서브로 이동(여럿이면 고르는 창, 대기 단계는 반응 없음, `flowStepSessions`), 길게 누르면 기존 단계 창. 확대 창도 같음
- 메인창 서브 질문 패널을 없애고 "? 서브 질문 대기 · 눌러서 답하기 →" 바로가기로. CLI 서브는 그 서브에서 답해도 흐름도 단계가 진행 → 결과로 바뀜(`trackSubAnswer`). `WorkerQuestionAnswerer.kt`(웹·CLI 답 전달 클래스)는 이제 화면에서 쓰지 않음(파일 삭제는 사용자 확인 필요)
- 시험: `FolderTabSyncTest`·`FlowLayoutTest` 추가. 폰에서 확인하지 않음

### 2026-12-10: 흐름 차트 작은 보기 노드를 제목 1줄 + 세션 줄로, 날짜는 확대 창에서만 (0.8.72-test217, 344)

- 작은 보기 노드: 제목 1줄(넘치면 …) + 상태 기호·첫 담당 세션 줄. 높이 56dp → 27dp, 최소 폭 64dp → 40dp (사용자 선택)
- 확대 창: 같은 나무 배치를 줄이지 않은 원래 크기(폭 72dp, 제목 3줄 + 날짜 줄)로 그림. 처음엔 화면 폭에 맞춘 배율, '원래대로'도 그 배율
- 계산값(354dp): 10단계(직렬6+병렬4) 0.99배 약 8.9sp, 분기 12단계 0.86배 약 7.8sp, 12단계 사슬 0.57배 약 5.2sp. 폰에서 확인하지 않음

### 2026-12-10: 흐름 차트를 손그림 방식 나무로, 칸에 맞춰 한도 없이 축소 (0.8.72-test216, 343)

- 배치(`ui/FlowLayout.kt` `flowTreeLayout`): 칸 = 깊이(왼→오). 앞 단계의 첫 뒤 단계는 같은 줄로 잇고, 나머지 갈래는 이어질 칸들이 빈 가장 위 아래 줄로 내려감. 합류 단계는 첫 앞 단계 줄을 따르고 나머지는 선만. 예전 줄바꿈(밴드)·한 열 최대 3개 쌓기 제거
- 맞춤(`flowPlan`): 폭·높이 상한(160dp, 머리 여백 4dp 포함) 안에 통째로 줄임. 최소 배율(0.75)·세로 스크롤 없음 (사용자 지시: "제한을 넘으면 그냥 계속 작아짐"). 확대 창은 같은 그림을 키움
- 계산값(354dp): 직렬6+가운데 병렬4(10단계) 7칸 4줄, 분기 여러 개 12단계 8칸 3줄, 12단계 사슬은 12칸 1줄이라 0.75배보다 작아짐. 시안 `~/storage/downloads/mbta-flowchart-tree.png`
- 시험: `FlowLayoutTest` 나무 배치·맞춤 시험 추가, 예전 줄바꿈·쌓기·최소 배율 시험 제거. 폰에서 확인하지 않음

### 2026-12-10: 폴더와 오케를 아이콘으로 구분, 메인 없는 폴더는 입력을 막고 눌러서 오케 시작 (0.8.72-test215, 342)
- 규칙(사용자 확정): 메인이 없는 폴더는 같은 폴더 세션 모음일 뿐 오케가 아님. 메인 AI 를 고르면 오케. 서브 질문 패널은 오케 메인창에서만
- 판정 `ui/FolderTabSync.kt` `isFolderOrch`(폴더 메인창 + 메인 AI 고름 또는 예전 대화 있음). 세로 탭·가로 사이드바 아이콘: 오케 `AccountTree`(강조색), 폴더는 기존 폴더 아이콘(`ui/FolderMainPending.kt` `FolderKindIcon`). 툴바의 폴더 오케스트레이션 버튼은 그대로
- 메인 없는 폴더 탭을 누르면 AI 선택 창이 바로 뜨지 않고 빈 메인창(제목만) + 막힌 입력창 'Tap to start orchestration'(`FolderMainPendingPane`). 누르면 기존 메인창 AI 선택 창 → 확인하면 오케로 바뀌고 평소 채팅창
- 시험: `FolderTabSyncTest.folderIsOrchOnlyWithChosenMain`. 폰에서 확인하지 않음

### 2026-12-10: 폴더 오케 컨텍스트 압축 자동화 + 팀 압축 버튼 (0.8.72-test214, 341)
- 압축 실행을 `ui/MainScreen.kt` 에서 `chat/SessionCompactor.kt` 로 옮김(화면이 AI 를 직접 부르던 곳 하나 정리). 진행 표시는 `ChatRunState.compactingSince`
- 자동: 폴더 오케가 끝나고 대기열이 비면, 압축 기준(2만4천 자)을 넘은 메인·팀 세션만 동시 2개씩 압축. 다음 오케가 압축 중인 팀원에게 배분하면 최대 3분 기다린 뒤 보냄
- 수동: 폴더 메인창 머리줄 `팀 압축` → 작업 중이 아닌 메인·팀 세션 전부 압축(길이 무관)
- 압축 중 들어온 글은 대기열에 두었다가 끝나면 이어 보냄. 폰 확인 전

### 2026-12-10: Mermaid 를 없애고 다이어그램은 A2UI 로 (0.8.72-test213, 340)
- 삭제(사용자 지목): `ui/MermaidBlock.kt`, `tests/injected-js/mermaid-page.test.js`. `SessionPane` 의 mermaid 분기를 지워 ```mermaid 블록은 일반 코드 블록으로 보임
- 프롬프트: 앱이 붙이는 `[A2UI 안내]`(`ChatRunner`)에 "다이어그램·흐름도도 Mermaid 대신 A2UI(Card/List/VegaChart 등)로" 를 더함. `ConductorProtocol`·`WebScripts`·`HeadlessWebBridge`·`AppPrefs`·`mbta-bridge.py` 에는 Mermaid·다이어그램을 그리라는 문구가 없어 그대로(agy 쪽 문구는 '이미지·산출물'로 Mermaid 언급 없음)
- 문서: README 의 Mermaid 렌더링 설명을 A2UI 로. ARCHITECTURE 표에는 MermaidBlock 행이 없었고, 위키 행의 없는 함수 `build_knowledge_mermaid` 언급만 지움
- 저장소 안 `mbta-linux/` 사본의 mermaid(`src/ui/mermaid.rs` 등)는 손대지 않음(bh 쪽은 리눅스포팅 세션 담당). 폰에서 확인하지 않음

### 2026-12-10: 웹 AI 답의 a2ui 블록도 A2UI 로 그림 (0.8.72-test212, 339)
- 원인: A2UI 안내는 웹 연결에도 이미 붙고 있었음(`ChatRunner` 의 `[A2UI 안내]`, 셸 연결만 제외). 웹 답을 읽을 때 코드 블록이 ` ``` ` 펜스만 남고 언어(a2ui)가 빠지거나(Claude 웹), ChatGPT·Gemini 는 목록 등이 없으면 innerText 로 읽어 펜스 자체가 없어져, 앱이 a2ui 블록으로 알아보지 못함
- 수정: 웹 답 읽기(`ROW_TEXT_JS`)가 `pre` 가 있으면 구조를 살려 읽고, `code.language-a2ui` 나 코드 블록 머리의 'a2ui' 이름을 ` ```a2ui ` 펜스로 남김. 렌더러는 언어가 비었거나 json 이어도 내용이 A2UI 메시지면 그림(`A2UiParser.isA2UiBlock`). ChatGPT·Gemini 의 다른 코드 블록도 이제 펜스가 붙은 코드 블록으로 보임
- 시험: `reply-text.test.js` 3건, `A2UiParserTest` 1건. 실제 웹 사이트의 코드 블록 DOM(언어 표시 위치)은 폰에서 확인하지 않음

### 2026-12-10: 펼친 폴더 탭과 본문 세션 어긋남, 경로 복사 칩에 조사가 붙던 문제 (0.8.72-test211, 338)
- 원인 1: 폴더 탭의 ▼(폴더 세션 보기)는 `expandedFolderKey` 만 바꾸고 본문(`activeSessionId`·`activeFolderKey`)은 그대로 둠. 폴더를 눌렀는데 메인창 AI 를 먼저 골라야 하면(선택창) 펼치기만 하고 본문은 그대로이며, 선택창을 닫으면 그대로 남음. 화면 회전 등으로 `activeFolderKey`(remember)만 사라져도 같은 어긋남
- 수정: 탭을 펼칠 때 본문이 다른 폴더면 그 폴더의 마지막으로 보던 세션(없으면 첫 세션)으로 바꿈(`ui/FolderTabSync.kt` `folderBodyTarget`). 본문이 바뀌면 펼친 탭을 본문이 속한 폴더로 맞춤(`syncedExpandedFolder`, 펼친 탭이 없으면 그대로). 화면만 바뀌고 실행 중 작업은 취소하지 않음. 가로 화면 사이드바의 폴더 펼침(목록 열기)은 그대로
- 원인 2: 답 아래 경로 복사 칩 정규식이 공백까지 이어 읽어 `/usr/local/bin/bh로` 처럼 조사가 붙음. 영문·숫자 바로 뒤에 붙은 한글과 끝 문장부호를 뗌(`cleanPathTail`, `extractCopyPaths`). 한글 폴더·파일 이름은 그대로. 본문 목록에 있는 경로가 아래 칩으로 다시 나오는 것은 원래 동작(본문 전체에서 경로를 모아 복사 버튼으로 보임, 최대 4개)
- 시험: `FolderTabSyncTest`, `FileRefTest` 추가분. 폰에서 확인하지 않음

### 2026-12-09: 하위 계층 점검 후속 — 로컬 서버 보호·시험 범위·정리 (0.8.72-test210, 337)
- `scripts/mbta-bridge.py`: `Origin` 이 붙은 요청(웹페이지)과 Host 가 127.0.0.1·localhost 가 아닌 요청(DNS 리바인딩)을 401 로 거부. 앱은 토큰을 보내지 않으므로 토큰 강제는 하지 않음. 시험 `tests/bridge/test_local_only.py`. 브리지 재시작 필요
- `service/MbtAAccessibilityService.kt`(8766): 같은 기준으로 웹페이지 요청 403
- `tests/injected-js/extract.js`: `WebHistoryQueries.kt`·`WebQuestionActions.kt`·`WebAccountUsage.kt` 도 읽음
- 모델 이름 확인용 `console.log` 제거, 브리지 주소를 `model/Connections.kt` 의 `LOCAL_BRIDGE_BASE` 하나로 모음(`AiApiClient` 의 주소 판별 문자열은 그대로)
- JS 콜백(`onChunk`/`onDone`)은 이미 `pending[requestId]` 일치 검사가 있어 그대로 둠. 기존 `tests/bridge/test_wiki*.py` 실패 9건은 이번 변경 전부터 있었음
- 폰 확인 전

### 2026-12-09: 코드 점검 추천 5건 수정 — 예외 처리·바쁜 서브·폴더 정지 범위·질문 보류·세션 삭제 (0.8.72-test209, 336)
- 예상 밖 예외: `ChatRunner` 일반 전송, `FolderOrchestrator.run`, `OrchRunner` 실행 코루틴이 `CancellationException` 외 예외도 잡아 전송 중 표시·`activeJobs`를 풀고 오류 말풍선을 남김. 문구는 `internalErrorText`(예외 종류 이름만)라 토큰·경로가 섞이지 않음. 화면의 `rememberCoroutineScope()` 는 SupervisorJob 이 아니어서(한 작업의 잡히지 않은 예외가 형제 작업을 취소하고 앱을 죽일 수 있음) 실행 코루틴 안에서 잡는 쪽으로 막음
- 바쁜 서브: 이미 응답 중(`sendingMap`)인 서브에는 배분 글을 보내지 않고 그 단계를 실패로, 메인 취합에 '서브 사용 중'(`WORKER_BUSY`)으로 알림(기다리지 않음). 같은 서브에 두 번 배분하면 지시를 합쳐 한 번만 보냄(`mergeSameWorker`, 단계는 앞 항목 것)
- 폴더 정지: 같은 폴더 전체가 아니라 이번 오케 참여 서브 ∪ 흐름 차트에서 진행 중·질문 대기인 서브만(`folderCancelTargets`). 그 서브들의 질문 카드 상태를 지우고 차트 기록을 중단으로(`FlowChart.stopSessions`). 실행이 끝나 참여 목록이 비었으면 차트 기준만 적용
- 질문 보류로 보내지 못한 경로에서도 `activeJobs` 를 지움(끝난 Job 이 남아 폴더 정지가 쉬는 세션에 중단 문구를 남기던 문제)
- 세션 삭제: 실행 중이면 먼저 멈추고(웹 창 중지·브릿지 취소·폴더 메인이면 오케 서브 정지) `ChatRunState.forgetSession` 으로 세션별 상태를 비움
- 시험: `FolderOrchestratorTest`(정지 대상·무관 세션 유지·바쁜 서브 건너뜀·예외 복구·중복 배분 합침), `ChatRunnerTest`(질문 보류 뒤 activeJobs 없음·예외 뒤 전송 해제·forgetSession). 폰에서 확인하지 않음

### 2026-12-09: 흐름 차트 선 겹침·제목 잘림·날짜 줄 개선 (0.8.72-test208, 335)
- 연결선(`flowRoutes`): 칸 사이 틈에 세로 통로 2줄(틈의 1/3·2/3), 줄 사이 틈에 가로 통로 2줄. 선마다 겹침이 가장 적은 통로를 골라, 서로 다른 관계(앞·뒤 단계가 모두 다름)의 선이 같은 선분을 쓰지 않음(한 앞 단계의 갈래·한 뒤 단계로의 합류만 겹침 허용). 가로로 길게 가는 선은 노드에서 `gapY/2`(4dp) 이상 띄운 틈으로만 지남. 위·아래에 선 길 여백(`flowPad`) 추가.
- 노드: 제목 3줄(`FLOW_TITLE_LINES`), 날짜 줄은 모든 노드에 확보(없으면 흐린 '-'), 아래 여백. 노드 높이 46→56dp, 행 간격 4→8dp, 줄 간격 8→12dp. 나뉜 열의 남은 단계도 가운데 정렬. 전체 제목은 단계 창에 이미 있음
- 확대 창에 상태 범례(○ 대기 ● 진행 ✓ 완료 ! 확인 필요, '?' 질문 대기 설명) 추가. 작은 보기에는 안 넣음
- 영향: 노드가 커져 배율이 줄어듦. 실제 8단계(354dp) 0.78배, 12단계 사슬 354dp 0.78배, 1+11병렬 0.8배. 폭 280dp 이하의 실제 8단계·1+11병렬 등은 최소 0.75배로도 상한을 넘어 스크롤이 남음(사용자 확인 대기). 폰에서 확인하지 않음

### 2026-12-09: 서브 질문 필터 보완 — 웹 질문도 차트에 '질문 대기', 메인 질문 우선 (0.8.72-test207, 334)
- 웹 서브가 질문 카드를 띄우면 흐름 차트 단계가 '질문 대기'(`askSession`), 답하면 진행(`resumeAsking`). 실행이 끝나 `folderActiveWorkerIds` 가 비어도 차트에 질문 대기로 남은 웹 서브의 카드는 메인창에 보임(조사 F).
- 메인 자신의 질문이 있으면 서브 질문은 뒤로 미룸(`questionForPanel`). 서브 질문은 패널 제목에 서브 이름 표시. 폰에서 확인하지 않음
- 남은 것: 질문 전용 알림(조사 E), 정지·큐 우선순위 규칙(승인 대기)

### 2026-12-09: 서브 질문 팝업을 없애고 메인창 질문 패널로 (0.8.72-test206, 333)
- `WorkerQuestionDialog` 팝업 삭제. 폴더 메인창의 입력창 위 질문 패널(`SessionPane`, 기존 선택지 패널 재사용)에 서브 질문을 보임('나중에'는 무시 버튼, 서브 세션 화면에서도 그대로 답할 수 있음). 답 경로는 그대로 `WorkerQuestionAnswerer`·`WorkerAskAnswerer`(메인 AI 를 거치지 않음).
- 오케 대상이 아닌 세션 질문이 뜨던 버그: 거르는 조건이 '같은 폴더'뿐이었음 → `pickWorkerQuestion`: 웹은 이번 오케 참여 서브(`folderActiveWorkerIds`)·전송 중·카드 있음, CLI·API 는 차트 '질문 대기'이면서 질문 시각이 단계 수정 시각 이하(오케 결과)일 때만. 폰에서 확인하지 않음

### 2026-12-09: 흐름 차트 확대 창을 작은 보기와 같은 그림으로 (0.8.72-test205, 332)
- 확대 창이 별도 상수(노드 100~150×72, 간격 28/8/14)로 배치를 새로 계산해 작은 보기와 모양이 달랐음 → `ZOOM` 상수·큰 노드 모양 삭제. 확대 창은 작은 보기가 잰 폭(`smallW`)을 그대로 받아 같은 `flowPlan`(배율·열·줄바꿈·좌표) 으로 그리고 `graphicsLayer` 로 0.6~4배만 키움. '원래대로' 는 배율 1.0(작은 보기와 같은 모양)로 복귀. 높이 상한 스크롤만 확대 창에서 뺌.
- 이전 확대 창(12단계, 360dp): 2열씩 4줄, 높이 약 650dp / 지금: 작은 보기와 같은 5열 1줄. 비교 그림은 다운로드 폴더 flowchart-*.png. 폰에서 확인하지 않음

### 2026-12-09: 흐름 차트 한 열 최대 3개 쌓기 (0.8.72-test204, 331)
- 같은 깊이(앞 단계 기준 열)에 병렬 단계가 4개 이상이면 3개씩 끊어 오른쪽 열로 보냄(`flowLayout` maxStack=3, 이후 열은 오른쪽으로 밀림). 단계 데이터·연결 관계는 그대로.
- 연결선은 `flowRoute` 순수 함수로 새 위치에 맞춰 다시 계산: 나뉜 열 사이는 행 사이 틈(길)으로 지나 노드를 가로지르지 않음. 나뉜 깊이가 있으면 위·아래에 `gapY/2` 길 여백(높이 +gapY). 배율·줄바꿈 계산은 나뉜 열 수 기준.
- 계산값(배율·줄 수·높이): 1+7병렬+끝(9단계) 354dp 이전 0.75+스크롤 260dp → 0.94배 1줄 141dp, 280dp 0.76배 2줄; 12단계(1+11병렬) 354dp 이전 410dp 스크롤 → 0.94배 141dp, 280dp 는 0.75배 2줄 190dp 로 스크롤 남음. 폰에서 확인하지 않음

### 2026-12-09: 흐름 차트를 높이 상한에 맞춰 비례 축소 (0.8.72-test203, 330)
- 작은 보기가 상한(160dp)을 넘으면 스크롤하던 것을, 노드 크기·간격·글자·연결선·날짜를 같은 배율로 줄여 상한 안에 맞춤(`flowFitScale`: 1.0 에서 0.01 씩 내려 가장 큰 배율, 줄어든 폭으로 줄 수 재계산). 이미 들어가면 1.0.
- 최소 배율 0.75(8sp 글자 → 6sp, 노드 높이 34.5dp). 단계는 최대 12개라 폭 약 200dp 이하(12단계)에서만 0.75 에 닿고, 160dp 급에서만 상한을 넘어 스크롤·머리글 '전체 보기' 유지. 확대 창·두 손가락 확대·단계 누르기 그대로
- 배율 예(계산값): 12단계 354dp 1.0, 280dp 0.93, 240dp 0.8, 200dp 0.75; 6단계 280dp 이상 1.0. 폰에서 확인하지 않음

### 2026-12-09: 밝은 테마에서만 흐름 차트 연결선을 어둡게 (0.8.72-test202, 329)
- 배경 밝기(`colorScheme.background.luminance()`)가 0.5 를 넘는 테마에서만 연결선을 테마 본문색(`onBackground`, 라이트 `#4C4F69`)으로, 어두운 테마는 그대로 흰색. `flowLineColor` 로 시험. 앱 `MbtATheme`(themeMode)가 정한 MaterialTheme 을 따라 앱 설정 변경이 바로 반영됨. 대비: `#4C4F69` 대 라이트 배경 `#EFF1F5` 7.06:1(임의색 `#333333` 은 11.2:1 이지만 새 색이라 기존 색 채택). 흰색 대 다크 배경 18.8:1. 폰에서 확인하지 않음

### 2026-12-09: 흐름 차트 단계별 수정 날짜·흰 연결선·높이 절반 (0.8.72-test200, 327)
- 수정 날짜: `FlowStep.updatedAt`(없는 예전 저장분은 0) 추가. 단계가 실제로 바뀐 때(추가·이름·연결·지시 배정·결과·확인 완료·중단)에 바뀐 단계에만 찍음. 노드 안에 `MM-dd HH:mm`(작은 보기 8sp, 확대 창 9sp), 0 이면 숨김. 머리글의 차트 전체 날짜는 요청이 없어 유지
- 연결선: 흰색, 굵기 1.2→1.5dp, 노드 사이 간격 6→12dp(확대 창 14→28dp). 밝은 테마(라이트·시스템 라이트)에서는 패널 배경이 밝아 흰 선이 거의 안 보임 → 제안만(차트 배경을 어둡게)
- 높이: 작은 보기 상한 320→160dp(정확히 절반). 노드는 폭에 맞춰 늘리지 않고(폭 64~72dp·높이 46dp·제목 2줄) 폭이 모자라면 줄을 나눔. 세로 354dp 기준 6단계 100dp(2줄), 12단계 154dp(3줄)로 상한 안. 280dp 같은 좁은 폭의 12단계는 208dp 라 상한을 넘어 세로 스크롤 + 머리글 '전체 보기'(확대 창은 상한 없이 전체 표시)
- 시험: `FlowLayoutTest`(간격 2배·상한 절반·6/12단계·좁은 폭·가로·1~2단계), `FlowChartTest`(단계별 시각). 화면은 폰·가상 화면에서 확인하지 않음 (글자 겹침·흰 선 가시성 미확인)

### 2026-12-09: CLI·API 서브 질문도 메인창에서 서브로 바로 답 (0.8.72-test199, 326)
- 감지(코드 확인): 폴더 워커의 답에 `<<ASK>>` 표식이 있으면 `FolderOrchestrator` 가 완료로 보지 않고 단계에 `asking`('? 질문 대기', 확인 필요)으로 기록하고, 질문은 서브 세션의 마지막 답 메시지에 그대로 남음(선택지 파싱은 `parseAskMarker`)
- 메인창 '서브 세션 질문' 창이 웹 카드뿐 아니라 이 질문도 띄움: 질문·선택지·직접 입력, 질문이 여러 개면 차례로 묻고 마지막에 모아 한 글로 보냄. 조건: 차트에 '질문 대기'로 남은 CLI·API 서브가 전송 중이 아닐 때(폴더 오케 실행이 끝난 뒤에도 가능)
- 답은 `WorkerAskAnswerer` 가 그 서브 세션 대화에 이어지는 사용자 글로 보냄(`ChatRunner.send`, 같은 세션 ID·브리지 세션). 메인 AI·메인 전송 상태·메인 대기열 미사용. 서브가 이미 다음 질문으로 넘어갔거나 바쁘거나 같은 서브에 처리 중인 답이 있으면 보내지 않음. 전송 즉시 질문 표시가 사라져 서브가 진행 중으로 보이고 차트는 '진행'으로, 서브가 끝나면 완료·질문 대기·오류(확인 필요)로 이어짐. 응답이 오류로 끝나면 같은 질문이 되살아나고 '답하지 못함 · 다시 시도'
- 새 폴더 지시를 보내면 낡은 '질문 대기'는 차트에서 정리됨(`FlowChart.clearAsking`). 메인 입력창으로 답하는 기존 경로는 그대로(메인이 처리)
- 사용자가 확인한 폴더 오케스트레이션 단계 '확인 필요'의 원인은 앱 저장소를 읽을 수 없어 확인하지 못함. 브리지 작업 기록상 서브 세션 `sess_9c838d3…` 의 마지막 답이 `<<ASK>>` 질문으로 끝났음(이 지시의 질문). 폰에서 확인하지 않음

### 2026-12-09: 서브 질문 답을 메인 AI 를 거치지 않고 바로 전달 (0.8.72-test198, 325)
- 경로 확인(코드): test195 의 메인창 '서브 세션 질문' 창은 이미 `gateway.answerWebQuestion(서브 웹 키)` 로 그 서브의 질문 카드에 직접 답하며 메인 AI·메인 큐를 쓰지 않음. 메인을 거치는 곳은 사용자가 메인 입력창에 답을 쳐 보낼 때(`ChatRunner.send` → `startFolderOrchestration` 이 새 지시로 취급해 메인을 한 번 돌림). 이 창은 웹 질문 카드에만 뜨므로 CLI·API 서브 질문이나 창을 '나중에'로 닫은 경우가 그 경로로 감(추정: 사용자가 겪은 지연의 원인)
- 수정: 답변 창의 전송을 `chat/WorkerQuestionAnswerer` 로 옮김. 보내는 즉시 서브의 질문 표시를 지워 서브가 진행 중(파란색)으로 보이고, 실패하면 같은 카드를 되살려 토스트 '답하지 못함 · 다시 시도'. 같은 서브에 처리 중인 답이 있으면 두 번째는 보내지 않음. 질문 제목 대조(`answerWebQuestion`)는 그대로. 흐름 차트 단계는 서브가 답을 기다리는 동안 이미 '진행'이라 변경 없음
- CLI·API 서브 질문(메인창 답변 창 없음)은 그대로: 그 세션 화면에서 답하거나 메인 입력창에 치면 메인이 처리함. 이쪽까지 바로 전달하려면 답변 창을 확장해야 함(사용자 결정 대기). 폰에서 확인하지 않음

### 2026-12-09: 흐름 차트 '전체가 다 보이게' 맞춤 보기·직접 확대 (0.8.72-test197, 324)
- test196 은 노드 최소 폭 64dp 라 칸이 일찍 줄바꿈되고 높이 170dp 상한에서 세로 스크롤이 생겨 전체가 안 보였음. 작은 보기를 최소 폭 50dp·높이 44dp(제목 최대 3줄 9sp)로 바꿔 세로 화면에서 6단계는 한 줄, 12단계는 두 줄(좁은 폭 280dp 는 세 줄)로 모두 표시. 높이 상한은 320dp 로 올리고, 넘을 때만 세로 스크롤 + 머리글 '확대'가 '전체 보기'로 바뀜
- 확대: 머리글 버튼은 그대로, 차트 위에 두 손가락을 대면 확대 창이 열림(이벤트를 가로채지 않는 `Initial` 패스 감시라 단계 누르기·스크롤·폴더 카드 줄의 가로 스크롤과 안 겹침). 두 번 눌러 확대는 단계 누르기와 겹쳐 넣지 않음
- 단계 1~2개는 한 줄·최대 130dp 폭, 가로 화면은 12단계도 한 줄(계산 시험). 접힘은 머리글만
- 계산은 `FlowLayoutTest`(6·12단계, 280·354·760dp, 1~2단계, 쌓인 단계)로 시험. 화면은 폰·가상 화면에서 확인하지 않음
- 차트 바로 위 폴더 트레이의 '+'(새 세션, 아이콘 16dp·버튼 26dp)는 차트와 별개라 그대로 둠. 줄일지는 사용자 결정 대기

### 2026-12-09: 흐름 차트 작게 보기·확대·최종 수정 날짜 (0.8.72-test196, 323)
- 기본 보기: 가로 스크롤 없이 폭에 맞춰 칸을 줄(밴드)로 나눠 12단계까지 모두 표시. 노드는 폭 64~110dp·높이 38dp(제목 9sp 2줄 + 상태 기호·첫 담당 세션 8sp). 다른 줄로 넘어가는 연결선은 오른쪽 틈→줄 사이 틈→목표 앞 틈으로 그림. 높이가 170dp 를 넘으면 세로 스크롤만
- 여백: 머리글 8/3dp, 차트 안쪽 2dp, 바깥 4/2dp(예전 8/4). 차트 안에 '+' 요소는 없었음(폴더 트레이의 새 세션 '+' 버튼은 차트와 별개라 그대로)
- 확대: 머리글의 '확대'를 누르면 전체 화면 창, 두 손가락 확대(0.6~4배)·이동, 한 손가락 이동, '원래대로'. 창 안에서도 단계를 누르면 기존 단계 창(지시 목록·세션 열기·이름 바꾸기·삭제·확인 완료). 가장 단순하고 기존 누르기·접기와 안 겹쳐서 고름
- 최종 수정 날짜: 머리글(`MM-dd HH:mm`)과 확대 창에 표시. 값이 0 인 예전 저장분은 숨김(다음 변경 때부터 표시). 모든 변경(배정·결과·중단·이름·삭제·확인 완료)이 `FlowChart` 메서드를 지나 단계가 실제로 바뀔 때만 시각을 찍음
- 계산은 `ui/FlowLayout.kt` 와 `FlowLayoutTest` 로 시험. 화면은 폰·가상 화면에서 확인하지 않음 (글자 크기·연결선 겹침 미확인)

### 2026-12-09: 폴더 하위 세션의 질문이 무시되던 문제 (0.8.72-test195, 322)
- 원인(코드 확인): 폴더 워커가 `AgentListener {}` 로 호출해 웹 질문 카드(`onQuestion`)를 버렸고, `pollSession` 은 전송 중 세션을 건너뛰어 카드가 어느 화면에도 안 떴음. 이전 지시 중단으로 카드가 남아 있으면 `askWeb` 이 `heldForQuestion`(오류 문구)으로 즉시 돌려보내 워커가 오류로 끝나고 취합으로 넘어감. CLI·API 질문(`<<ASK>>` 표식이 든 답)은 완료로 처리됨
- 수정: 워커가 웹 질문 카드를 `webQuestionMap` 에 올리고, 보내기 전에 남은 카드가 있으면 답할 때까지(최대 10분) 기다림. 폴더 메인창에 서브 세션 질문 답변 창(`WorkerQuestionDialog`, 웹 카드만) 추가 — 답은 그 세션 웹 대화로 가고 질문 제목을 대조해 중복 답을 막음
- 질문으로 멈춘 워커는 완료가 아닌 새 상태 `asking`(흐름 차트 '? 질문 대기', 확인 필요)로 기록. 새 지시·`확인 완료`로 풀림
- 아직 안 한 것: CLI·API 질문은 메인창에서 답하는 창 없음(그 세션 화면에서 답). 폰에서 확인하지 않음
- 이 버전에 test194 변경(큐 바로 보내기·확인 필요 정리)도 포함 (test194 빌드는 취소하고 합쳐 빌드)

### 2026-12-09: 큐 '바로 보내기' 한 번에 동작, 흐름 차트 '확인 필요' 풀기 (0.8.72-test194, 321)
- 큐 항목의 바로 보내기(`sendQueuedNow`·`sendNow` 경로): 멈춘 작업(오케 등)이 취소를 받으며 스스로 `sendingMap` 을 내리면 '사용자가 정지를 눌렀다'로 오인해 글을 큐 맨 앞에 되돌려 두 번 눌러야 했음 → `ChatRunState.stopCounts`(사용자 정지 횟수)로 판정. 일반 대화에서도 같은 원인인지는 추정(시험은 오케식 취소를 흉내 냄)
- `FlowChart.assign`: 같은 세션의 낡은 중단·실패 기록은 다른 단계·단계 없는 지시에서도 지움. `finish`(성공): 그 단계의 이전 실행 중단·실패 기록 정리. 같은 실행 안의 실패는 그대로 '확인 필요'
- 이미 저장된 '확인 필요'용으로 단계 창에 '확인 완료' 버튼 1개 추가(중단·실패 기록만 지움). 사용자가 승인한 이름 변경·삭제 외의 새 버튼이므로 보고에 밝힘
- `FlowChart.updatedAt`(수정 시각, 단계가 실제로 바뀔 때만 찍음) 모델·시험만 포함. 차트 화면 표시·축소·확대는 아직 미구현 (이어서 할 일)
- 폰에서 확인하지 않음. 정지·큐 우선순위 규칙 변경은 미승인이라 하지 않음

### 2026-12-09: 폴더 오케의 프로젝트 흐름 차트 (0.8.72-test192, 319)
- 폴더당 차트 1개(최대 12단계, 왼→오른쪽). 메인 AI 는 `chart` 의 add·rename·link 만 보내며 삭제 불가, 잘못된 항목은 무시. 직전 차트를 `prevFlowChart` 에 보관(되돌리기 버튼은 없음)
- 세로: 폴더의 세션 카드 줄 아래, 가로: 폴더 메인창 위. 접힘은 폴더별 저장. 단계를 누르면 지시 목록·세션 열기·이름 바꾸기·삭제
- 상태: 대기·진행·완료·확인 필요. 실행은 지금처럼 동시. 하위 세션 단독 작업은 반영하지 않음
- 폴더 오케를 취소·재시작해도 `진행 중` 표시가 남던 문제 수정
- 폰·가상 화면에서 화면 확인 안 함

### 2026-12-09: 폴더 하위 세션 카드의 역할 글자·여백 축소 (0.8.72-test191, 318)
- 시안 3안 확정: 역할 8sp·줄 높이 10sp(기존 9.5sp·기본 24sp), 역할이 있는 카드의 아래 여백 2dp(기존 4dp)
- 폰에서 확인하지 않음

### 2026-12-09: 메인창 AI 선택 창의 모델 버튼이 가려지던 문제 (0.8.72-test190, 317)
- 모델 버튼을 AI 목록 스크롤 밖에 고정. 모델을 안 골라 `시작`이 꺼진 이유가 보이게 `모델 선택 (필수)` 표시
- 폰에서 확인하지 않음

### 2026-12-09: 폴더 메인창 AI·모델 직접 선택 (0.8.72-test189, 316)
- 메인창을 처음 열 때(대화 없는 기존 자동 지정 메인 포함) `ui/FolderMainPickerDialog` 에서 AI·모델을 고름. 미리 선택해 두지 않음
- `폴더 메인창 ▾` 배지로 AI·모델 다시 선택. AI 를 바꾸면 웹 대화 주소·CLI 세션 id 를 비움. 모델 칩은 가로 화면 메인창에도 표시
- 폴더 오케스트레이션 창에서 만든 메인은 거기서 고른 AI 를 그대로 씀
- 폰에서 확인하지 않음

### 2026-12-09: 단독 세션을 고르면 폴더 접기 (0.8.72-test188, 315)
- 폴더와 같은 줄의 단독 세션을 고르면 펼친 폴더를 접음(세로·가로). 폴더 안 세션은 고르면 그대로 유지
- 폰에서 확인하지 않음

### 2026-12-09: 폴더 메인창 요약 행 제거·세션 탭 아래 역할·폴더 접힘 수정 (0.8.72-test187, 314)
- `FolderMainHeaderBanner`(`메인창 · N개 세션 · + 세션` 행과 칩 목록) 제거. 원래 폴더 세션 탭을 쓰고 이름 아래에 역할 표시(세로 화면)
- 폴더를 누르면 메인창 + 펼침, 메인창에서 다시 누르면 접음. 다른 세션을 골라도 접지 않음(▾ 는 그대로 접기/펼치기)
- 폰에서 확인하지 않음

### 2026-12-08: 폴더 열기·메인 대화창·시간순·자동 역할 수정 (0.8.71-test185, 312)
- 접힌 폴더를 누르면 펼치면서 메인을 열고, 다시 누르면 접음(세로·가로 공통, `clickFolder`)
- 메인이 없는 폴더(자동 묶음)를 누르면 빈 메인 세션을 만듦. 분배는 메인 세션에서만 동작
- 폴더 안 정렬은 설정을 따름(기존 동작). `RemoteMerge`: 새로고침이 있던 답을 바꿀 때 시각 유지
- 자동 역할: 마지막 한 번의 대화 대신 압축 요약·처음 요청·중간 요청으로 정함. 직접 고정하지 않은 기존 역할은 다음 답변 때 한 번 다시 만듦(`autoRoleVersion`). 웹·Termux CLI 는 첫 요청 앞 14자
- 폰에서 확인하지 않음

### 2026-12-08: 컨텍스트 압축 전 원문 보관 (0.8.71-test184, 311)
- `ui/MainScreen.kt` `compactSession`: 압축 전에 대화 원문을 브리지 `/upload`로 `~/mbta-uploads/<시각>_compact_<세션>.txt`에 저장. 저장 실패(브리지 꺼짐 등)면 압축하지 않고 안내
- `chat/ContextCompaction.withBackupPath`: 요약 말풍선 끝에 원문 경로 표시
- 폰에서 확인하지 않음

### 2026-12-10 — bh 실제 claude 확인 (v0.3.6, 코드 변경 없음)

- proot Ubuntu + Xvfb 에서 bh v0.3.6 을 실제 claude(haiku, Termux 의 claude 2.1.337)로 돌림. 설정·세션은 시험 폴더(XDG_CONFIG_HOME)에 두고 로그인은 실제 홈을 읽기만 함.
- `/compact`: AI 요약 성공 경로 확인 — "[컨텍스트 압축 완료 · 이전 메시지 2건 정리]" 머리말 + 최근 2건 유지, 원문은 `~/mbta-uploads/<시각>_compact_chat.txt` 에 저장.
- 폴더 메인창: 실제 계획 JSON 으로 흐름 차트 2단계 생성 → 서브 2개 실행 → 둘 다 완료 표시 → 메인 요약까지 확인.
- 사용 한도: 실제 usage API 로 "한도 74%" 칩 표시 확인.
- 확인 안 함: notify-send·xdg-open(proot 에 없음).
- 합치기 준비: 이 브랜치는 restructure-3-2 의 test175 에서 갈라짐(이 브랜치만 22개 = 리눅스만, restructure-3-2 만 44개). main 에 바로 합치면 안드로이드 코드가 test175 상태로 들어가므로 restructure-3-2 에 먼저 합치는 쪽을 권함. 충돌은 docs/WORKLOG.md 하나. `scripts/__pycache__/*.pyc` 가 이전 커밋에 들어가 있음.

### 2026-12-10 bh v0.3.6 (보류 항목 마무리)

- 압축: 안드로이드 ContextCompaction 처럼 요약 1건 + 최근 대화 2건을 남김(압축 요청 글은 빼고, System·가져온 글 제외). AI 요약이 오류·빈 답·실행 실패면 로컬 요약(한 줄 260자, 전체 3200자)으로 압축하고 대기열을 이어 보냄(v0.3.2 미수정 2건 해결). 중지하면 압축하지 않음. 대화 3개 이하면 '압축할 이전 대화가 부족합니다'.
- 파일 카드 이미지 미리보기: 로컬 png·jpg(이미지 크레이트가 gif·webp 미지원)와 이번에 내려받은 링크 이미지, 최대 280×240, 누르면 확대 창. 링크 이미지를 자동으로 받지는 않음(안드로이드는 바로 받아 보여 줌).
- 모바일 탭 끌어서 순서 바꾸기: 세션 탭은 제목 글자를, 폴더 탭은 탭 전체를 끌어 놓음(사이드바와 같은 `ReorderDrag`). 처음엔 탭 전체에 끌기를 걸어 제목 클릭이 막혀(회귀) 제목에서만 받게 고침.
- 이미 있음: 흐름 차트 축소·확대·단계 날짜(v0.3.4).
- 확인: CI 시험 45건, Xvfb + 가짜 claude(압축 요청에 오류 응답)로 로컬 요약 압축·최근 2건·대기열 이어 보내기·짧은 대화 거부, 이미지 썸네일·확대 창, 모바일 탭 끌기 2회·탭 클릭. 실제 claude 요약 성공 경로의 최근 2건 유지는 시험(단위)만.

### 2026-12-10 bh v0.3.5 (포팅 4순위: 도구·설정)

- 포팅: 안드로이드에서 브리지가 하던 일을 앱이 직접 함(`src/tools.rs`, 화면 `ui/tools_ui.rs`). Git 창에 변경 파일·색 diff(200줄)·최근 CI(`gh run list`)·커밋(`add -A`)·푸시(`GITHUB_TOKEN` 뺌)·Diff 수정 피드백 전송, 커밋·푸시 뒤 상태 다시 읽기, 결과는 3줄(전체는 마우스 올림).
- 사용 한도: `~/.claude/.credentials.json` 토큰으로 `/api/oauth/usage` 를 curl 로 읽음(토큰은 표준입력 머리글로), 5분마다. 헤더 `한도 N%` 칩 → 토큰 창에 5시간·주간 남음·초기화 시각(지난 초기화는 100%).
- 설정 › 도구: 전역 지침 창(CLAUDE.md·GEMINI.md 중 최신을 읽고 CLAUDE.md 에 저장, `~/.gemini` 가 있을 때만 GEMINI.md 동기화), 스킬 창(목록·새로·고치기·두 번 눌러 `~/.trash` 로, `~/.gemini` 있을 때만 링크), 답변 완료 알림(창이 비활성일 때 notify-send, 기본 켬), 업데이트 확인(bt-harness 최신 릴리즈, 숫자 같으면 정식판이 -test 보다 새것) → 내 아키텍처 파일을 `~/Downloads/<이름>-v<버전>` 에 실행 권한으로 내려받음(실행 중인 파일은 바꾸지 않음).
- 파일 카드(177): 답변 속 로컬 파일(있는 것만)·파일 링크 최대 6개, 로컬은 열기·폴더(xdg-open), 링크는 열기·내려받기(`~/Downloads`, 같은 이름이면 (1) 붙임). 같은 파일이 ~·절대 경로·localhost 주소로 겹치면 하나만이며, 리눅스엔 브리지 파일 서버가 없어 로컬 경로를 남김(안드로이드는 링크 우선).
- 해당 없음: 브리지 수정(183 등)·agy 모델 갱신·웹 새로고침 시각·A2UI 머리글 모양(179·180). 보류: 파일 카드 이미지 미리보기.
- 확인: CI 시험 44건, Xvfb + 가짜 curl 로 한도 칩·토큰 창, Git diff·피드백 전송·커밋·푸시 실패 표시·상태 갱신, 업데이트 확인·내려받기, 지침 저장, 스킬 새로 만들기·휴지통, 파일 카드·내려받기. 실제 사용량 API, 알림 표시(proot 에 notify-send 없음), xdg-open 열기는 미확인.

### 2026-12-09 bh v0.3.4 (포팅 3순위: 폴더 오케·흐름 차트·서브 질문)

- 포팅: 폴더 메인창(`is_folder_main` 숨은 세션, 폴더를 누르면 열림·메인창에서 다시 누르면 접힘·폴더 밖 세션 선택 시 접힘), 배분 계획(메인 Claude JSON)→배분 카드 1초 카운트다운·바로 실행→서브 동시 실행(`[메인 배분 · 역할]` 표시, 빈 역할이면 배분 역할 18자)→메인 취합. `src/flow.rs`(차트·배분 파싱), `ui/folder_run.rs`(실행 상태), `ui/flow_panel.rs`(차트·카드·창).
- 흐름 차트: 단계 칸 최대 3개, 최대 160px·0.75배까지 축소 후 스크롤, 단계별 날짜·차트 수정 시각, 칸을 건너뛰는 선은 아래 통로로 우회(선마다 5줄 통로), 확대 창(배율·원래대로·범례), 접기(저장), 단계 창(세션 열기·이름 바꾸기·확인 완료·두 번 눌러 삭제).
- 서브 질문: 차트에서 '질문 대기'이고 쉬는 서브의 마지막 질문을 메인창 입력 위에 띄우고, 답은 그 서브로 바로 보냄(답하면 차트에서 다시 진행 중). 메인 자신의 질문이 우선.
- 대기열·정지: 실행 중 지시는 대기열 → 실행 뒤 이어 보냄, 정지는 이번 오케 서브와 차트 진행 서브만, 바로 보내기는 '↪ 새 메시지로 대체되었습니다.'로 닫고 즉시 새 지시, 직전 지시가 중단됐으면 다음 배분에 알림, 바쁜 서브는 보내지 않고 취합에 알림, 세션 삭제 시 실행 정리, 앱을 다시 켜면 끝나지 못한 카드·차트 진행을 중단으로 닫음.
- 해당 없음: 모델 선택(189/190, Claude 전용이라 기존 모델 칩), 예외 복구(209) 중 안드로이드 코루틴 관련 부분.
- 확인: CI 시험 38건, Xvfb + 가짜 claude(fakeclaude5)로 배분·카운트다운·실행·취합, 서브 질문 패널→답→차트 재진행, 정지, 대기열 이어 보내기, 바로 보내기(대체), 직접 답, 재시작 복구, 단계 창·확인 완료, 확대 창, 차트 접기, 폴더 접힘 규칙. 실제 claude 로 배분 JSON 품질, '바쁜 서브' 화면, 세션 삭제 중 실행 정리 화면은 미확인.

### 2026-12-09 bh v0.3.3 (포팅 2순위: 세션·폴더)

- 목록 갱신: 안드로이드 test193~209 는 모두 폴더 오케·흐름 차트·서브 질문 → 3순위에 추가(193 대기열 이어 보내기·정지 알림, 194 큐 바로 보내기·확인 완료, 195·198·199·206·207 서브 질문 패널, 196~208 흐름 차트 축소·날짜·연결선·통로, 209 예외 복구·바쁜 서브 배분 방지·이번 오케 서브만 정지·세션 삭제 정리).
- 포팅: 세션 정렬(설정 맨 위, 기본 유저 자유)·핀 고정(헤더 압정·우클릭), 역할(헤더 `+ 역할`·우클릭 → 역할 창)·자동 역할(답변 뒤 별도 Claude 대화, 15초 넘으면 첫 요청 앞 14자, `AUTO_ROLE_VERSION`=1), 폴더 세션 탭 아래 역할(9px·줄 11px·아래 여백 3px), 폴더 상태 배지(나눈 원), 이 폴더에 새 세션(+), 새 세션 Worktree 분리(`~/.cache/mbta-worktrees/<이름>-<6자>`, 가지 `mbta/…`), 끌어서 순서 바꾸기(사이드바), 폴더 선택 창의 새 폴더.
- 이미 있음: Git 창의 Worktree 만들기·연결, 위아래 이동.
- 확인: CI 시험 32건(Worktree 시험은 CI 에 git 이 없으면 건너뜀), Xvfb + 가짜 claude 로 핀·정렬 3종·배지·역할 표시·자동 역할·+ 새 세션·Worktree 생성·드래그·새 폴더·모바일 탭 역할. 실제 claude 자동 역할, 역할 창 저장 화면, 모바일 탭 드래그(구현 안 함)는 미확인.

### 2026-12-09 bh v0.3.2 (v0.3.1 발견 3건 수정)

- 압축 맥락: `AgentSession.pending_context`(저장됨)에 요약·원문 경로를 두고 다음 전송 앞에 붙임(슬래시 명령은 뒤에). 전송 성공(오류 응답 아님) 시에만 비움 → 실패·중지·앱 종료 후에도 다음 전송에 다시 실림. 오케 응답의 오류 표시도 전달하도록 `orch.rs` 수정.
- `/` 입력: 입력칸 ID 고정 + 명령 목록 높이를 본문 예약에 반영. 원인은 목록이 끼며 자동 ID 가 바뀌어 포커스를 잃고 입력창이 화면 밖으로 밀린 것.
- 대기 메시지: 압축 성공 경로가 대기열을 건너뛰던 것을 수정.
- 확인: CI 시험 26건, Xvfb + 가짜 claude(대기 전송·종료/오류 후 재전송·재시작), 실제 claude(haiku)로 압축 후 맥락 포함 시에만 비밀 코드를 기억. bh 앱 화면에서 실제 claude 는 미확인(proot 에 claude 없음).
- 미수정: 요약 오류(is_error)로 압축이 취소되면 대기열이 자동 전송되지 않음(압축 성공만 범위). 안드로이드와 달리 압축 시 최근 2개를 남기지 않음.

### 2026-12-09 bh v0.3.1 (포팅 1순위: test178·181·182·184)

- `/compact`: 전에 `~/mbta-uploads/<시각>_compact_<제목>.txt` 저장(덮어쓰지 않음), 저장 실패·요약 오류·응답 중이면 압축하지 않음. 압축 요청은 오케를 거치지 않음.
- A2UI 자동 안내(기본 켜짐, `--append-system-prompt`. 안드로이드는 CLI 연결 제외·본문 앞에 붙이나 bh 는 CLI 전용이라 시스템 지시로 넣음), 깨진 JSON 복구, 원문 보기 설정(기본 꺼짐).
- 확인: CI 시험 23건, Xvfb + 가짜 claude 로 압축 성공·저장 실패·요약 오류, R 버튼 켬/끔, 복구, 설정 항목. 실제 claude·Termux:X11 은 미확인.
- 발견(미수정): ① `/` 입력 시 명령 목록이 뜨며 포커스가 빠져 뒤 글자가 안 들어감(항목 클릭 후 전송은 됨). ② 압축 후 `cli_session_id` 를 비우는데 요약을 새 Claude 대화에 보내지 않아 맥락이 이어지지 않음. ③ 안드로이드는 압축 후 최근 2개를 남기고 요약 실패 시 로컬 요약을 쓰나 bh 는 아님.

### 2026-12-09 bh 포팅 목록 갱신 (안드로이드 aeb8ebb..32dc5a4, test176~192) — 정리만, 구현 전

- 순위 1(작고 중요): 압축 전 원문 보관(184, bh `/compact` 는 대화를 지움), A2UI 자동 안내 기본 켜짐(178), A2UI 깨진 JSON 복구(181, `repairJsonClosures`), 원문 보기 설정 토글(182, bh 는 R 항상 표시).
- 순위 2(③ 세션·폴더): 정렬 방식·고정(176), 세션 역할·자동 역할(181·185)·탭 아래 표시(187·191: 8sp/10sp/2dp), 이 폴더에 새 세션, 새 Worktree 분리, 드래그 순서, 새 폴더, 폴더 상태 배지(161).
- 순위 3(폴더 오케, 순위 2의 역할이 먼저): 폴더 오케스트레이션(181), 폴더 메인창·모델 선택(185~190), 접힘 동작(187·188), 흐름 차트·중단 표시 수정(192).
- 순위 4(④ 도구·설정): Git diff·커밋·푸시·CI, 사용 한도, 전역 지침, 스킬, 알림, 업데이트 확인, 파일 참조 카드(177 중복 제거 포함).
- 해당 없음: 브리지 수정(2090da1·183), agy 모델 갱신(180), 웹 새로고침 시각 유지(185 일부), A2UI 머리글·JSON 토글 모양(179·180).
- 보류: 흐름 차트 전체 축소·확대, 여백 축소, 최종 수정 날짜(시안 단계, 확정 전 포팅 금지).
- 차이: 안드로이드는 화면 분할을 없앴으나(163) bh 는 유지.

### 2026-12-09 bh v0.3.0 (안드로이드 앱 대비 누락 기능 ①②)

- ① 삭제 확인, 권한 허용/거부(`--input-format stream-json --permission-prompt-tool stdio`, `can_use_tool`), 바로 보내기, 모델 직접 입력, 폴더 변경(바꾸면 `cli_session_id` 초기화). 폴더 변경은 세션 우클릭 "이름 변경" 안.
- ② A2UI 컴포넌트 보강, `{"messages":[...]}` 를 읽지 못하던 버그 수정, Mermaid 는 graph/flowchart 만, 수식은 유니코드 근사, 원문 보기(R).
- 확인: CI 시험, Xvfb + 가짜 claude 로 화면 동작, 실제 claude 2.1.337 로 허용/거부 프로토콜. bh 에서 실제 claude 로 대화하는 것과 Termux:X11 실화면은 미확인.
- 주의: 권한 모드 `acceptEdits`(기본값)는 작업 폴더 안의 touch·rm 같은 파일 명령을 묻지 않고 실행한다.
- 남은 것: ③ 세션·폴더·오케스트레이션, ④ Git·사용 한도·전역 지침·스킬·알림·업데이트 확인.

### 2026-12-09 bh v0.2.8·v0.2.9

- v0.2.8: 방패(자동 승인 토글) 제거. 새 세션 창의 체크박스로 선택하며, 설정의 기본값은 초기 체크 상태로만 쓴다. 만든 뒤에는 바꿀 수 없다.
- v0.2.9: 버튼 아이콘을 안드로이드 앱과 동일하게 (`mbta-linux/assets/icons/`: Material PNG(Apache 2.0) + 앱 drawable).
- 확인(Xvfb): 아이콘, 폴더 묶음, 체크 여부가 `skip_permissions` 에 저장됨. Termux:X11 실화면, 세션 전달·중지 버튼 표시는 미확인.

### 2026-12-08 bh(mbta-linux) v0.2.7 UI 점검

- 배포: `mbt030809-debug/bt-harness` 릴리즈 v0.2.7 (`mbta-linux/` 를 그대로 복사해 푸시하면 CI 빌드), Termux proot `/usr/local/bin/bh` 교체.
- 수정: 사이드바 폭 증가, 모델 칩 하단 고정, Esc 닫기, 창 가운데 열기, 위키 아이콘, 아이콘 모서리, 헤더 이중선, 빈 분할 창.
- 확인: proot Ubuntu 의 Xvfb(1240x800)에서 첫 화면·설정·위키·분할·Esc·사이드바 폭. 실제 Termux:X11 화면에서는 미확인.
- 미확인: 실제 로그인 상태의 응답·대기열·중지, 세션 전달, 오케스트레이션 실행, 모바일 모드(v0.2.7).
- 남은 점: 방패 아이콘은 한 번 누르면 확인 없이 자동 승인이 켜짐.


### 2026-12-07: 질문창 손잡이·무시 저장·여러 질문 합치기·알림 정리·브리지 시작 로그
- `ui/SessionPane.kt`: 질문창 맨 위 손잡이(드래그·탭으로 접기/열기), 높이가 손가락을 따라가고 채팅 위를 덮음(채팅은 안 움직임). `닫기`→`무시`
- `ui/QuestionDismissals.kt`(새): `무시`한 AI 메시지 id 를 저장해 탭 이동·재시작 후에도 질문창과 `?` 배지(`SessionStatusBadge`)가 다시 뜨지 않음(0.8.71-test155에서 폰 확인). 무시는 메시지 전체 단위
- `MainActivity.onResume`: 앱을 켜면 쌓인 알림 모두 지움
- `scripts/mbta-bridge.py`: `AskUserQuestion` 을 여러 번 부르면 질문을 합쳐 한 창에서 차례로 묻고 마지막에 한 번에 전송(폰 확인: 3개 질문 정상). 브리지 시작 시 `dispatch.log` 에 `BRIDGE-START` 한 줄(재시작 필요)
- 빌드는 GitHub CI(`~/.claude/CLAUDE.md` 5-1). 손잡이 드래그 느낌·알림 정리는 와이파이 연결 때 화면 확인 필요

### 2026-12-07: 세션·폴더 포커스를 파란 테두리 대신 밝은 면 대비로 전환 (0.8.71-test166, 293)
- `ui/MainScreen.kt`·`ui/LandscapeSidebar.kt`: 선택된 세션·폴더 및 연결 폴더 프레임의 파란(`primary`) 테두리를 제거하고 차분한 뉴트럴 테두리 + 밝은 면(`surfaceVariant`/`onSurface` 톤 대비)으로 강조

### 2026-12-07: 비선택 탭에서도 상태 배지(`?`·`!`·작업중·완료·분할 원) 밝기 100% 유지 (0.8.71-test165, 292)
- `ui/MainScreen.kt`·`ui/LandscapeSidebar.kt`: 카드 전체 `alpha` 대신 `SessionStatusBadge`·`FolderStatusBadge`를 제외한 아이콘·제목 영역만 어둡게(`0.52f`) 처리해 알림 상태가 뚜렷하게 보이도록 개선

### 2026-12-07: 폴더 펼침 시 상단 폴더 탭과 하위 세션 트레이가 하나로 이어지는 연결 폴더 프레임 구현 (0.8.71-test164, 291)
- `ui/MainScreen.kt`: 폴더 그룹을 펼쳤을 때 상단 폴더 탭의 하단 테두리를 열고, 바로 아래 하위 세션 영역을 같은 배경·테두리로 하나의 연속된 폴더 형태로 감싸 소속감 시각화

### 2026-12-07: 상단/하위 카드 크기 통일·비선택 탭 어둡게 처리·화면분할 기능 제거 (0.8.71-test163, 290)
- `ui/MainScreen.kt`·`ui/LandscapeSidebar.kt`: 최상단 탭(단독 세션·폴더 그룹) 카드 크기를 폴더 하위 카드 크기(`9dp`, `padding 8x4dp`, `11.5sp`, 48dp 강제 터치 여백 제거)로 통일하고 비선택 세션·폴더는 어둡게(`alpha 0.52f`) 처리
- `ui/MainScreen.kt`·`ui/SessionPane.kt`: 화면 분할 버튼 및 분할 모드 제거(단일 화면 고정)

### 2026-12-07: 탭 드래그앤드롭 복구(단독·폴더·하위 세션) 및 세션 이름·폴더 변경 기능 추가 (0.8.71-test162, 289)
- `model/ProjectSession.kt`·`ui/MainScreen.kt`: `navEntry.key` 기반 드래그 순서 변경(`reorderSessionsByNavKey`)으로 상단 단독 세션·폴더 그룹 및 폴더 하위 세션 드래그앤드롭 이동 복구 (+ `FolderGroupTest` 단위 테스트)
- `ui/SessionPane.kt`·`ui/MainScreen.kt`: 세션 이름 변경 다이얼로그에 작업 폴더 변경(`WorkDirField` + 기존 폴더 빠른 선택·`폴더 없음`) 추가, 변경 즉시 폴더 묶음 자동 재구성(해제·합류)

### 2026-12-07: 폴더 왼쪽 멀티컬러 분할 원 상태 배지·상단 `<>` 제거·화면분할 버튼 세션 상태바로 이동 (0.8.71-test161, 288)
- `ui/SessionStatusBadge.kt`: `FolderStatusBadge` 추가 — 대기(달)를 제외한 하위 세션 활성 상태 색상(파랑 작업중·노랑 `?`·빨강 `!`·초록 완료)을 1색 원 / 2색 반반원 / 3색 3등분원으로 폴더 왼쪽에 표시, 오른쪽 점 제거
- `ui/MainScreen.kt`·`ui/LandscapeSidebar.kt`·`ui/SessionPane.kt`: 상단 `<>` (Git·Diff·CI) 버튼 제거, 화면 분할 버튼을 세션 상태바의 `세션 전달` 옆으로 이동

### 2026-12-07: 폴더 선택 시 중복 강조 버그 수정 및 하위 세션 바 여백 8dp 축소 (0.8.71-test160, 287)
- `ui/MainScreen.kt`·`ui/LandscapeSidebar.kt`: 폴더 그룹 선택 시 내부 첫 세션으로 전환하고 `containsSelected` 기준으로만 강조해 단독 세션·폴더 2개 동시 선택 버그 수정
- `ui/MainScreen.kt`: 폴더 하위 세션 줄에서 Material3 최소 48dp 터치 여백을 제거하고 위아래 `4dp`씩(총 `8dp`)으로 슬림하게 축소

### 2026-12-07: 입력창 위 폴더 ON/OFF 칩 제거(항상 ON) 및 톤다운 네이비 폴더 벡터 아이콘 적용 (0.8.71-test159, 286)
- `ui/SessionPane.kt`: 입력창 위 `📁 경로 ON/OFF` 칩 제거(작업 폴더 컨텍스트 항상 자동 주입 유지)
- `res/drawable/ic_folder_navy.xml`·`ic_folder_open_navy.xml`, `ui/MainScreen.kt`·`ui/LandscapeSidebar.kt`: 노란 이모지(`📁`/`📂`)를 직접 제작한 톤다운 네이비 2톤 벡터 아이콘으로 교체

### 2026-12-07: 프로젝트 개념 제거·상단 1줄 통합·같은 폴더 자동 묶음·동시 비교 삭제 (0.8.71-test158, 285)
- `model/ProjectSession.kt`: `AgentSession` 에 `workDir` 추가 및 같은 폴더(2개 이상) 자동 묶음(`groupSessionsByFolder`, 1개 또는 폴더 미지정은 최상단 단독 유지) 구현 + `FolderGroupTest` 단위 테스트 추가
- `ui/MainScreen.kt`·`ui/LandscapeSidebar.kt`: 프로젝트 드롭다운·`ProjectEditorDialog`·동시 비교(`FanOutDialog.kt` 삭제) 제거, 세로 상단 바를 세션 탭 1줄로 올리고 폴더 그룹 칩(`📁 MbtA (N)`) 탭 시에만 아래 줄에 해당 폴더 세션 표시 (기존 프로젝트 세션 `workDir` 자동 이관)
- `ui/GlobalSearchDialog.kt`·`ui/SessionPane.kt`: 프로젝트 필터·공용 메모리 문구를 폴더 기준으로 정리

### 2026-12-07: 세션 상단 바에 사용자–AI 대화 기록 토큰 추정치(`대화 <토큰수>`) 표시 (0.8.71-test157, 284)
- `ui/SessionPane.kt`: API/CLI 사용 토큰 대신 이 세션의 사용자·AI 대화 기록 본문 기준 토큰 추정치(`대화 <토큰수>`)를 한도 배지 옆에 표시 (100K↑ 주황, 160K↑ 빨강, 탭 시 토큰 대시보드 열림)

### 2026-12-07: 세션 상단 바에 현재 컨텍스트 토큰 수(`ctx`) 상시 표시 (0.8.71-test156, 283)
- `ui/SessionPane.kt`: 기존에 한도 `%` 가 있으면 가려지던 현재 세션 컨텍스트 사용량(`sessionCtxTokens`)을 한도 배지 옆에 `ctx <토큰수>` 칩으로 항상 표시 (100K↑ 주황, 160K↑ 빨강, 탭 시 토큰 대시보드 열림)

### 2026-12-06: 통합 스킬 관리·중복 병합 및 모든 AI 스킬 자동 확장 (브리지 v32, 0.8.71-test148, 275)
- 중복 스킬 정리: `~/.gemini/config/skills/` 의 별도 복사본 `seed-design`(추가 자료 `assets·references·rules` 합침)·`impeccable` 을 `~/.trash/` 로 백업 이동하고 `~/.claude/skills/` 단일 원본으로 심볼릭 링크 통일
- 브리지(`scripts/mbta-bridge.py`, v32): `GET /global/skills` (전체·단건 조회), `POST /global/skills` (`~/.claude/skills/<name>/SKILL.md` 저장 + `~/.gemini/config/skills/<name>` 심볼릭 링크 동기화), `POST /global/skills/delete` (`~/.trash/` 안전 이동 + 링크 해제) 추가
- 설정 UI(`ui/SettingsScreen.kt`): 하단 기존 `커스텀 / 스킬` 섹션을 **통합 스킬 (모든 AI 공통)** 관리로 대체 (기존 앱 전용 커스텀 스킬 자동 이관, 목록·추가·편집·삭제 확인 다이얼로그 포함)
- 모든 AI 공통 적용(`ui/SessionPane.kt`, `chat/ChatRunner.kt`): API 3종·웹 AI 에서도 `/` 팝업에 통합 스킬 표시, `/<스킬명>` 전송 시 `SKILL.md` 본문 자동 확장 (CLI 는 네이티브 로더 유지)
- 시험: 브리지 단위 테스트(`test_agy_spill.py` +1), 경계 테스트 9건, Gradle `testDebugUnitTest`(`ChatRunnerTest` +1)·`assembleRelease` 로컬 빌드 통과. `test148` 설치·브리지 v32 재시작 후 실기기 확인 전

### 2026-12-06: 전역 지침 통합(CLAUDE.md·GEMINI.md) 및 모든 AI 자동 적용·설정 편집기 (브리지 v30, 0.8.71-test146, 273)
- 로컬 파일 통합: `~/.claude/CLAUDE.md` 와 `~/.gemini/GEMINI.md` (`~/.gemini/config/rules/global.md` 심볼릭 링크)를 1~14번 통합 규칙으로 동기화 (`GEMINI.md` 는 `trigger: always_on` frontmatter 유지)
- 브리지(`scripts/mbta-bridge.py`, v30): `GET /global/rules` (두 파일 중 최신 수정본 읽기 → AI 가 파일을 수정해도 즉시 반영), `POST /global/rules` (양쪽 파일 동시 동기화 저장) 추가
- 모든 AI 적용:
  - API 3종(`network/AiApiClient.kt`): `sendClaude`(`system`), `sendOpenAi`(`role: system`), `sendGemini`(`systemInstruction`)에 `systemPrompt` 전달
  - 웹 AI(`chat/ChatRunner.kt`): 세션 첫 일반 턴에 `[전역 지침]` 1회 주입 (슬래시 명령·이후 턴 제외), CLI 는 로컬 파일 자동 로드로 중복 생략
  - 오케스트레이션(`orch/OrchRunner.kt`): API 메인·서브 호출에도 전역 지침 `systemPrompt` 적용
- 설정 UI(`ui/SettingsScreen.kt`, `data/AppPrefs.kt`): `전역 지침 (모든 AI 공통)` 켜기/끄기 스위치 + `보기·편집` 실시간 동기화 다이얼로그 추가 (브리지 미연결 시 로컬 캐시 폴백)
- 시험: 브리지 단위 테스트 63건(`test_agy_spill.py` +1), 경계 테스트 9건, Gradle `testDebugUnitTest`(`ChatRunnerTest` +1)·`assembleRelease` 로컬 빌드 통과. `test146` 설치·브리지 v30 재시작 후 실기기 확인 전

### 2026-12-06: `HeadlessWebBridge.kt` 2차 역할별 분할 완료 (동작 변경 없음, APK 미빌드)
- `webview/HeadlessWebBridge.kt` 에서 3개 역할을 확장 함수 파일로 분리:
  - `webview/WebHistoryQueries.kt` (591줄): 대화·세션 목록·사이드바 진단·오프라인 상태
  - `webview/WebAccountUsage.kt` (324줄): 사용량 3종·계정명·로그인 상태
  - `webview/WebQuestionActions.kt` (205줄): 질문 카드 읽기/답변/건너뛰기·동작 버튼 클릭
- `HeadlessWebBridge.kt`: 최초 4,293줄 → 1차 2,676줄 → **1,755줄** (총 -2,538줄, -59%)
- `docs/ARCHITECTURE.md` 표 갱신(4단계 완료), JS·경계 126건 및 Gradle `testDebugUnitTest` 통과

### 2026-12-07: 질문창이 뜨면 채팅 입력창 숨김, 질문창의 제목·닫기·답변 전송을 아래로 (0.8.71-test145, 272)
- 요청(사용자): 질문창이 오면 채팅 입력창은 가리고, 상단의 `AI 질문`·`보내기` 줄은 질문창 하단에 위치
- `ui/SessionPane.kt`: `questionPanelOpen`(질문창이 열려 있음)일 때 입력창 `Row`(첨부·입력·전송)를 그리지 않음. 질문창 안의 제목 줄(`📋 AI 질문 답변`, `닫기`, `답변 전송`)을 `Column` 맨 아래로 이동(권한 확인 패널도 같은 위치)
- 시험: Gradle `compileDebugKotlin`·`assembleRelease` 로컬 빌드 통과. 단위 테스트는 이번에 돌리지 않음. 폰 확인 전
- 참고: 다른 에이전트의 미커밋 변경(`ChatRunner`·`MainScreen` 등)이 작업 폴더에 있는 상태에서 빌드함. 이 APK 에는 그 변경도 들어감

### 2026-12-06: 슬래시 스킬 로딩 단순화·즉시 스캔 및 WebView 간섭 제거 (브리지 v29, 0.8.71-test144, 271)
- 증상(사용자): 스킬이 있는데도 목록에 안 뜨고, 스킬 전송이 꼬이거나 강제되는 느낌
- 수정:
  - `scripts/mbta-bridge.py` (v29): `fetch_commands` 에서 10초 걸리던 `agy` 서브프로세스(`_tab_lines`)를 제거하고 순수 파일 시스템 스캔(<10ms) + 기본 CLI 명령(`/compact`, `/usage`, `/plan` 등) 즉시 반환, 프로젝트 `cwd` 하위 `.gemini/skills`·`.claude/skills`·`.claude/commands` 포함, 600초 캐시 제거
  - `network/GitBridgeClient.kt`·`ui/SessionPane.kt`: `/` 입력 중 숨은 WebView 입력창을 건드리던 `listWebCommands` 호출 제거, `cwd` 포함 브리지 조회로 통일, 실제 CLI 명령·스킬이 앱 내장 문장 템플릿(`/plan` 등)보다 우선하도록 정렬
- 시험: 브리지 단위 테스트 59건(`test_agy_spill.py` +1), 경계 테스트 9건, Gradle `testDebugUnitTest`·`assembleRelease` 로컬 빌드 통과. `test144` 설치·브리지 v29 재시작 후 실기기 확인 전

### 2026-12-06: 슬래시 스킬 중복 입력(`/compact/compact`) 및 접두사 오염 수정 (0.8.71-test143, 270)
- 증상(사용자): 스킬 선택 시 `/compact/compact`처럼 두 번 붙어 슬래시 명령으로 인식되지 않음
- 수정:
  - `ui/SessionPane.kt`: `BasicTextField` 를 `TextFieldValue` 로 전환해 코드로 입력값을 바꿀 때(스킬 선택·인용·초기화) IME 조합 버퍼(`composition = null`)를 비우고 커서를 끝으로 이동. `slashOpen` 에 `!inputText.contains(" ")` 추가
  - `chat/ChatRunner.kt`: `/` 로 시작하는 슬래시 명령은 `[프로젝트 컨텍스트]` 와 `[작업 위키 안내]` 접두사를 생략해 CLI·웹이 슬래시 명령을 그대로 인식하게 수정
- 시험: `ChatRunnerTest` 1건 추가(`slashCommandSkipsProjectContextAndWikiHint`), 경계 테스트 9건·Gradle `testDebugUnitTest`·`assembleRelease` 로컬 빌드 통과. 폰 확인 전

### 2026-12-06: 실기기 로그 점검 및 기존 브리지 세션 새로고침 보강 (브리지 v28, 0.8.71-test142, 269)
- 실기기 확인(ADB, `test141` + 브리지 `v27`):
  - `MbtARefresh`: 새 응답을 받은 브리지 세션(`MbtA(1696eb)`, `키보드(79ef23)`)은 `cli=true` 로 자동 저장 확인
  - `WikiGraph`: 캔버스 터치(`touchstart`/`touchend`) 및 렌더 루프(`프레임=236`, `터치=2`) 정상 동작 확인
- 보강(기존 `cliSessionId` 가 비어 있는 과거 브리지 세션 새로고침):
  - `scripts/mbta-bridge.py` (v28): `/session_messages` 가 `mbta_session_id` 로 `bridge-sessions.json` 매핑을 찾아 조회하고 `cli_session_id` 를 함께 반환
  - `network/GitBridgeClient.kt`·`ui/MainScreen.kt`: `cliSessionId` 가 비어 있는 브리지 세션도 `mbta_session_id` 로 새로고침하고 반환된 `cli_session_id` 를 세션에 자동 저장
- 시험: 브리지 단위 테스트 58건(`test_agy_spill.py` +1), 경계 테스트 9건, Gradle `testDebugUnitTest`·`assembleRelease` 로컬 빌드 통과. `test142` 설치·브리지 v28 재시작 후 실기기 확인 전

### 2026-12-06: 명령 바로보내기 즉시 중단·전송 복원 및 대기열 디스크 영속화 (0.8.71-test141, 268)
- 버그 1(`chat/ChatRunner.kt`): `sendNow`·`sendQueuedNow` 가 실행 중인 요청을 `replaced = true` 로 중단한 뒤 즉시 새 명령을 전송하도록 복원 (대기열 최우선 배치만 하던 `test138` 동작 되돌림)
- 버그 2(`model/ProjectSession.kt`, `chat/ChatRunner.kt`, `orch/OrchRunner.kt`, `ui/MainScreen.kt`): `AgentSession.queuedPrompts` 필드 추가, 대기열 추가·삭제·전송 시 `SessionRepository` 로 디스크에 영속화하고 앱 시작 시 `ChatRunState.queuedPromptsMap` 으로 복원
- 시험: `ChatRunnerTest` 갱신 및 재시작 영속화 테스트 1건 추가, 경계 테스트 9건·Gradle `testDebugUnitTest`·`assembleRelease` 로컬 빌드 통과. 폰 확인 전

### 2026-12-06: `HeadlessWebBridge.kt` 에서 JS 주입 스크립트를 `webview/WebScripts.kt` 로 분리 (동작 변경 없음, APK 미빌드)
- `webview/HeadlessWebBridge.kt` 의 `buildInsertJs`, `buildAutomationJs` 및 `companion object` JS 주입 상수(1,621줄)를 `webview/WebScripts.kt` 로 분리 (`HeadlessWebBridge.kt` 4,293줄 → 2,676줄)
- `tests/injected-js/extract.js` 가 `HeadlessWebBridge.kt` 와 `WebScripts.kt` 를 함께 읽도록 연동
- `docs/ARCHITECTURE.md` 표 갱신, JS·경계 126건 및 Gradle `testDebugUnitTest` 통과

### 2026-12-06: `NewSessionDialog.kt` 분리 및 `ui/common/ModelPicker.kt` 공통화 (동작 변경 없음, APK 미빌드)
- `ui/MainScreen.kt` 하단의 `NewSessionDialog` (480줄)를 `ui/NewSessionDialog.kt` 로 분리 (`MainScreen.kt` 3,311줄 → 2,141줄, 총 -1,170줄)
- `ui/common/ModelPicker.kt` 신설(`rememberDynamicModels`, `ModelDropdownMenu`, `EffortDropdownChip`)로 `SessionPane.kt`·`LandscapeSidebar.kt` 의 중복 모델·effort 선택 UI 통합
- `docs/ARCHITECTURE.md` 표 갱신, 경계 테스트 9건 및 Gradle `testDebugUnitTest` 통과

### 2026-12-06: `SessionPane` 5곳 중복 호출을 `ui/common/PaneHost.kt` 로 통합 (동작 변경 없음, APK 미빌드)
- `ui/common/PaneHost.kt` 신설: `SplitMode`(단일·세로 분할·가로 분할) 배치를 한 곳에서 처리하고 `MainScreen.kt` 의 `SessionPane(...)` 5곳 중복을 1곳으로 축소 (`MainScreen.kt` -308줄)
- `docs/ARCHITECTURE.md` 표 갱신(`ui/common/PaneHost` 5단계 완료), 경계 테스트 9건 및 Gradle `testDebugUnitTest` 통과

### 2026-12-06: 오케스트레이션 실행기를 `orch/OrchRunner.kt` 로 분리 (동작 변경 없음, APK 미빌드)
- `ui/MainScreen.kt` 의 `runOrchestration` 및 서브에이전트 실행·중지·재시도·워크트리 병합/삭제 로직(약 420줄)을 `orch/OrchRunner.kt` (`OrchEnv` + `OrchRunner`)로 분리 (`MainScreen.kt` -388줄)
- `docs/ARCHITECTURE.md` 표 갱신(`orch/OrchRunner` 3단계 완료), 경계 테스트 9건 및 Gradle `testDebugUnitTest` 통과

### 2026-12-06: 웹 브리지 경계 정리 3·4단계 완료 (동작 변경 없음, APK 미빌드) — `WebHost`·`WebDiagnostics` 분리로 `ui` 직접 호출 0곳 달성
- 4단계(`agent/AgentTypes.kt`, `AppAgentPorts.kt`, `AgentGateway.kt`): 진단 3종(`getLogsText`, `dumpDom`, `dumpSidebar`)을 `WebDiagnostics` 인터페이스로 묶고 `AgentGateway.diagnostics()` 로 노출. `skipWebQuestion` 도 `AgentGateway` 로, `fetchCodeSessionOffline` 은 `WebQueries` 로 이전
- 3단계(`webview/WebHost.kt`, `HeadlessWebBridge.kt`): 창 수명·표시 14종을 `WebHost` 인터페이스로 분리. `SessionPane`, `ReconnectBar`, `ExistingSessionDialog`, `NewSessionDialog` 에서 `HeadlessWebBridge` 의존을 완전히 제거하고 `WebQueries`·`WebHost`·`WebDiagnostics`·`AgentGateway` 만 받도록 정리
- 경계 시험(`tests/architecture/boundaries.test.js`) 기준 `23 → 0` 으로 하향, `docs/ARCHITECTURE.md` 1~4단계 완료 반영
- 시험: `AgentGatewayTest` 진단·skip 검증 추가, Gradle `testDebugUnitTest` 및 `tests/architecture` 9건 통과

### 2026-12-06: 웹 브리지 경계 정리 2단계 (동작 변경 없음, APK 미빌드) — 진행 중 요청 조작을 `AgentGateway` 로 이동
- `agent/AgentTypes.kt` (`WebPort`), `AppAgentPorts.kt` (`HiddenWebPort`), `AgentGateway.kt` 에 진행 중 웹 조작 5종(`cancelWebRequest`, `insertWhileAnswering`, `answerWebQuestion`, `clickWebActionButton`, `attachWebFile` + `contentUri` 지원) 이전
- `ui/MainScreen.kt` (3곳)·`ui/SessionPane.kt` (4곳)의 `headlessWebBridge` 직접 호출 7곳을 `gateway.*` 로 교체하고, `SessionPane` 에 `gateway: AgentGateway` 전달
- 경계 시험(`tests/architecture/boundaries.test.js`) 기준 `30 → 23` 으로 하향, `docs/ARCHITECTURE.md` 표 갱신
- 시험: `AgentGatewayTest` 1건 추가, Gradle `testDebugUnitTest` 및 `tests/architecture` 9건 통과. 리팩터링 전용 커밋이라 실기기 확인·APK 빌드는 다음 기능 빌드와 함께 진행

### 2026-12-06: 인수인계 요약 txt 전환·브리지 /agy 자동 txt 우회·cliSessionId 저장 (브리지 v27, 0.8.71-test140, 267)
- P0 (긴 프롬프트·요약 60,000바이트 한도 해소):
  - `scripts/mbta-bridge.py` (v27): `/agy` 프롬프트가 60,000바이트를 넘으면 HTTP 413 대신 `~/mbta-uploads/agy_prompt_*.txt`로 저장하고 경로 안내 프롬프트만 `argv`로 전달(`build_spilled_prompt`). `sync_vault` 622행 미닫힘 파일 핸들도 `with open`으로 정리
  - `chat/HandoffRunner.kt`·`HandoffText.kt`: 다른 AI로 인수인계 요약 시 대화 원문이 `6,000자`를 넘으면 웹 연결은 `.txt` 첨부, 브리지 연결은 `.txt` 업로드 경로(`summaryFilePrompt`)로 전달
- P1 (브리지 세션 복귀 시 자동 새로고침 누락 해소):
  - `scripts/mbta-bridge.py`: `/agy` 응답과 `/start_job`의 `finish_job`에 `session_id` 포함
  - `network/AiApiClient.kt`·`agent/AgentTypes.kt`·`AppAgentPorts.kt`·`chat/ChatRunner.kt`: 브리지가 반환한 `session_id`를 `AgentSession.cliSessionId`에 저장해 앱 복귀 시 전체 새로고침이 동작하게 수정
- 시험: 브리지 단위 테스트 57건(`test_agy_spill.py` 추가), 경계 테스트 9건, Gradle `testDebugUnitTest`(`HandoffRunnerTest` +2, `ChatRunnerTest` +1), `assembleRelease` 로컬 빌드 통과. 폰 설치·브리지 v27 재시작 후 실기기 확인 전

### 2026-12-06: 세션 전달 본문이 6,000자를 넘으면 .txt 파일로 전달 (0.8.71-test139, 266)
- 요청(사용자): 세션 전달 시 6,000자가 넘으면 전달이 안 되므로, 긴 텍스트는 `.txt` 문서로 전달하는 기능 추가
- 변경(`agent/AgentTypes.kt`, `AppAgentPorts.kt`, `AgentGateway.kt`, `chat/HandoffText.kt`, `HandoffRunner.kt`):
  - `WebPort.attachFile` / `DirectPort.uploadFile` → `AgentGateway.attachWebFile` / `uploadBridgeFile` 경로 추가(화면의 웹 브리지 직접 호출을 늘리지 않음)
  - `HandoffRunner`: `바로 전송` 상태에서 본문이 `6,000자`(`HandoffText.TXT_THRESHOLD`)를 넘으면 웹 연결은 `handoff_*.txt` 파일 첨부 + 짧은 안내 프롬프트 전송, CLI·원격 브리지 연결은 `~/mbta-uploads/`에 업로드 후 파일 경로를 프롬프트로 전달. API 연결은 기존 텍스트 전송 유지
  - 웹 세션이 응답 중이거나 첨부·업로드에 실패하면 토스트 안내 후 전달 중단(받는 세션 변경 없음), 배너에 `txt 첨부` 표시
- 시험: `HandoffRunnerTest` 7건 추가, Gradle `testDebugUnitTest` 통과, 경계 테스트 9건 통과, `assembleRelease` 로컬 빌드 완료. 폰 확인 전

### 2026-12-06: 자동 재전송 제거·진행 중 요청 끊지 않고 대기열 최우선 배치 (0.8.71-test138, 265)
- 변경(`chat/ChatRunner.kt`, `ChatEnv.kt`, `ChatRunState.kt`, `data/AppPrefs.kt`, `ui/MainScreen.kt`, `ui/SettingsScreen.kt`, `ui/SessionPane.kt`):
  - 일시 오류 시 자동으로 `"Keep going"` 을 재전송하던 로직과 설정의 `멈춤 감지 & 자동 재개` 스위치, 오류 세션 진입 시 1회 자동 재가동(`onRetryLast`)을 제거
  - `sendNow`·`sendQueuedNow` 가 실행 중인 요청을 취소(`cancelSessionTask`)하지 않고 대기열 맨 앞에 넣어 현재 작업이 끝난 직후 바로 이어 보내도록 변경
- 시험: `ChatRunnerTest`·`HandoffRunnerTest` 갱신, Gradle `testDebugUnitTest` 통과, JS·경계 126건 통과, `assembleRelease` 로컬 빌드 완료. 폰 확인 전

### 2026-12-06: 앱을 켜도 세션을 눌러야 이어받던 문제 (0.8.71-test136, 263)
- 증상(사용자): 앱을 켜면 완료 세션 말고는 전체 세션이 바로 새로고침돼야 하는데 세션을 눌러야 함
- 확인(폰 logcat `MbtARefresh`, 설치한 test135 로그): 앱을 켜면 세션 10개 중 9개를 새로고침한다고 하나 2개는 '연결 없음'으로 건너뛰고, 브릿지 세션 6개는 `cliSessionId` 가 비어(앱에서 새로 만든 세션은 이 번호가 채워지지 않음, '이전 세션 불러오기' 세션만 채워짐) 새로고침이 할 일이 없음. 앱을 닫은 사이 온 답은 되받기(`reattach`, `pendingRequestId`)로만 채워지는데, 시작 때 한 번만 시도했고 클릭해야 `activeSessionId` 효과가 다시 시도함
- 수정(`ui/MainScreen.kt`): 되받기를 시작 때 한 번이 아니라 앱이 앞으로 돌아올 때(`returnCount`)와 연결 목록이 준비될 때(`connections.size`)마다 다시 시도. 전체 새로고침은 한꺼번에 하지 않고 400ms 간격으로 하나씩. 두 곳에 `MbtARefresh` 진단 로그 추가
- 확인 못 한 것: 대기 중인 세션이 실제로 클릭 없이 채워지는지 화면으로는 못 봄(로그로 '대기 1개 중 1개 시도'까지 확인). 'cliSessionId 가 빈 브릿지 세션은 새로고침이 하는 일이 없음' 은 그대로이고, 완료 세션을 건너뛰는 규칙은 넣지 않음
### 2026-12-06: 질문창이 여러 개일 때 하나만 보내지고 나머지가 무시되던 문제 (0.8.71-test134, 261)
- 증상(사용자): AI 질문창이 3개인데 1개를 보내면 나머지 2개가 씹힘
- 원인: `chat/QuickReplies.kt` 의 `parseAskMarker` 가 AskUserQuestion 의 질문 배열에서 첫 질문만 읽고(`qs.getJSONObject(0)`) 나머지는 안내 글 한 줄로만 언급해서, 첫 답만 전송됨
- 수정: `parseAskMarker(raw, index)` 로 질문을 차례로 읽고 `DetectedQuestion` 에 `step`·`total` 추가. `ui/SessionPane.kt` 가 단계별로 같은 창에 다음 질문을 띄우며 답을 모으고, 마지막 질문에서 한 번에 보냄(제목에 (1/3) 표시, 질문마다 키가 달라 선택·입력 칸이 초기화됨). 웹 질문 카드(`web`)는 예전처럼 한 개씩. 질문이 하나면 예전과 동일
- 시험: `QuestionKeyTest` 3건 추가, 단위 테스트 전체 202건 통과. 폰 확인 전, 디버깅은 와이파이 연결 뒤
### 2026-12-06: 오케스트레이션 메인 호출에 요청 번호를 붙여 앱이 닫혀도 이어받기 (0.8.71-test133, 260)
- 요청: 문자 주고받듯 단순하게 — 보내면 브릿지가 받아 보관하고, 앱은 열 때 가져감
- `ui/MainScreen.kt`: 오케스트레이션 메인 호출(브릿지 연결)에 `requestId` 를 붙이고 `pendingRequestId` 에 저장, 답이 정상으로 돌아오면 비움. 번호가 있는 요청은 화면 재생성 등으로 취소돼도 브릿지가 `claude` 를 죽이지 않음(`detachOnCancel`), 사용자가 누른 중지는 그대로 `/cancel`
- `chat/ChatRunner.kt` `reattach`: 오케스트레이션 세션이면 되받은 메인의 답에서 지침 블록을 숨기고 '지휘가 멈췄으니 계속 보내라' 안내를 붙임
- 서브·검토 호출은 번호를 붙이지 않음(시간 초과 취소로 서브가 실제로 멈춰야 하므로). 서브 도중 앱이 닫히면 그 서브 결과는 여전히 잃음
- 시험: `chat`·`orch` 단위 102건 통과(신규 1건). 폰 확인 전, 디버깅은 와이파이 연결 뒤
### 2026-12-06: 브릿지 연결 문제 로그 분석 + 종료·취소 기록 추가 (브릿지 v26)
- 분석(dispatch 로그 85건, 12-06 00:27~17:42): 전부 code=200 → 브릿지가 오류로 거절한 요청은 없음. 같은 세션 같은 글 반복 5건: 'Keep going' 5회(직전 요청과 간격 35분·4.6분·9.6분·20초·5분), DUP-SUSPECT 1건(13:56, 20초 간격으로 다른 request_id 로 두 번). 100초 넘게 걸린 턴 다수(12~35분 구간). request_id 없는 요청 39/85건(서브·검토 등 앱 내부 호출)은 앱이 다시 시작되면 되받을 수 없음
- 한계: 로그에 '시작'만 있고 끝난 방식(소요 시간·빈 응답·취소)이 없어 끊김의 직접 원인은 확정 못 함
- 변경: dispatch 로그에 `END`(상태·소요 시간·응답 길이, 빈 응답이면 BLANK, 오류 문구)와 `CANCEL`(앱이 /cancel 로 중지한 시점) 줄을 추가. 다음에 끊기면 어느 쪽인지 바로 보임
- 시험: 브릿지 56건 통과(2건 추가). 브릿지 재시작 필요
### 2026-12-06: 브릿지 세션 파일 위치 이동·서브 중단 문구 (브릿지 v25, 0.8.71-test132, 259)
- 브릿지의 세션 연결 파일(`bridge-sessions.json`)과 dispatch 로그를 `~/.cache` 에서 `~/.local/share/mbta/` 로 옮김(캐시 정리에 지워져 앱 세션과 Claude 대화 연결이 끊기는 것 방지). 예전 파일이 더 새로우면 복사만 함, 지우지 않음. 브릿지 재시작 필요
- `ui/MainScreen.kt`: 서브가 시간 초과로 취소돼도 '사용자가 중단했습니다' 로 보이던 문구를 '중단했습니다(사용자 중단 또는 시간 초과)' 로 바꿈(사용자가 직접 중지한 경우는 그대로)
- 조사만 한 것(미수정, 근거는 코드): 검토 턴이 끊기면 지휘 전체가 처음부터 다시 시작돼 서브가 중복 실행됨, 앱이 요청을 포기하면 `/cancel` 로 `claude` 가 죽음, 되받기(`reattach`)는 Remote Control 연결에만 있음, 진행 중 작업은 브릿지 재시작 때 사라짐. 시스템 로그(팬텀 프로세스·절전)는 와이파이 없이 확인 못 함
### 2026-12-06: 오케스트레이션 1~3단계 — 체크리스트·결과 판정·안전장치 (0.8.71-test131, 258)
- 요청: 타 하네스처럼 오케스트레이션 발전, 단계 1→2→3 먼저(4 위키 연동·5 작업 폴더 격리/재개는 써 본 뒤 결정)
- 1단계 `orch/ConductorProtocol.kt`·`Conductor.kt`: 지침 블록에 선택 필드 `title`, 서브 상태 체크리스트(⬜ ⏳ ✅ ❌ ⛔)를 상태가 바뀔 때마다 갱신해 화면(`showProgress`)과 지휘 기록에 남김. 예전의 `▶ id: task` 줄을 대체
- 2단계: 서브 프롬프트가 마지막 줄 `[결과] 완료|막힘|실패 — 요약` 을 요구하고 앱이 읽음(`interpret`). 막힘·실패는 ok=false 라서 뒤따르는 작업을 보내지 않고, 메인 검토 글에 판정이 표시됨. 줄이 없으면 예전처럼 동작
- 3단계: `Conductor` 의 서브 시간 제한(앱에서 20분)·통신 실패 1회 재시도(시간 초과·막힘은 재시도 안 함)·전체 시간 예산(90분, 넘으면 새 위임 없이 '계속' 안내). 값은 `ui/MainScreen.kt` 의 `Conductor(...)` 호출에 있음
- 시험: `ConductorTest` 23건(신규 10건) 통과. 폰 실사용 확인 전. 시간 초과는 서브 대화를 취소할 뿐 웹 화면에서 이미 시작된 생성을 멈추는지는 확인 못 함
### 2026-12-06: 한도 상세 창도 5시간 초기화 후 100% (0.8.71-test130, 257)
- `ui/SessionPane.kt`: 상세 창의 5시간 `남음` 값도 초기화 시각이 지나면 100%. 주간 한도는 그대로. 폰 확인 전
- 로컬 빌드: `gradle assembleRelease -x lintVitalRelease -x lintVitalReportRelease` (린트가 폰에서 매우 느림). 호출 하나가 약 100초를 넘으면 세션이 끊기므로 빌드는 백그라운드로 돌리고 짧게 확인
### 2026-12-06: 압축 '작업 완료' 제안 줄 숨김, 5시간 한도 초기화 후 100% (0.8.71-test129, 256)
- `ui/SessionPane.kt`: 컨텍스트 압축은 진행 중(`컨텍스트 압축 중`) 줄만 보이고 `작업이 완료되었습니다 · 컨텍스트 압축` 제안 줄(FeatureDone)은 숨김. 길이 초과 제안 줄은 그대로
- 한도 배지: 5시간 초기화 시각(`quotaResetFiveHourMs`)이 지나면 저장된 값과 상관없이 100% 로 표시(다시 읽어 오기 전까지). 상세 창은 그대로. 폰 확인 전
### 2026-12-06: 위키를 옵시디언처럼 — md 원본·자동 동기화·AI 쓰기 (브릿지 v24, 0.8.71-test128, 255)
- 사용자 요청: 위키가 옵시디언처럼 작동, AI 가 "이 앱은" 만으로는 위치를 모름, 웹 AI 제외·쓰기 가능
- 브릿지: 볼트 md 가 원본(`sync_vault`): 새 글·직접 고친 글을 노트로 반영(이력 남김), 모든 글의 `[[링크]]` 를 다시 이음(앞머리 없는 글·`[[이름|별칭]]` 도 읽음). 1분마다·검색/읽기/그래프 때 바뀐 경우만 동기화. DB 가 더 새로우면 옛 파일로 덮지 않음
- AI 쓰기: MCP `wiki_write`(Claude Code), `/knowledge/write` + 앱 API 도구 `wiki_write`(Claude·OpenAI·Gemini). 같은 프로젝트·제목은 덮어쓰고 이력에 남김, 삭제 도구는 없음
- AI 안내: Claude Code 요청에 볼트 경로·쓰는 법(`wiki_guide`)을 시스템 프롬프트로 붙임. API 모델은 도구 설명으로 안내
- 시험: 브릿지 54건(위키 3건 추가), JS 126건, Gradle `testDebugUnitTest` 통과. 폰 실사용 확인 전. 브릿지는 Termux 에서 다시 시작해야 적용
### 2026-12-06: 질문 선택창 버튼을 제목 줄로, 접기 버튼 대신 아래로 스와이프 (0.8.71-test127, 254)
- `ui/SessionPane.kt`: `닫기`·`답변 전송` 을 제목 줄 오른쪽으로 옮기고 `접기` 버튼 삭제, 패널을 아래로 120px 이상 끌면 접힘(`detectVerticalDragGestures`). 선택지 목록 위에서 시작한 끌기는 목록 스크롤이 먼저 받아 접히지 않을 수 있음
- 폰에서 Termux 로 직접 빌드함(Gradle 8.10.2 를 `~/tools/` 에, `~/.gradle/gradle.properties` 에 Termux aapt2 지정). 폰 화면 확인 전
### 2026-12-06: AI 질문 선택창 여백 축소·버튼 상단 이동 (0.8.71-test126, 253)
- 사용자 요청: 질문 선택창의 상하 여백이 커서 대화창을 가림 → 여백 축소, `닫기`·`답변 전송` 버튼을 창 상단(제목 줄 아래)으로 이동
- 변경: `ui/SessionPane.kt` 의 질문 패널 안쪽 패딩·간격·선택지 카드 패딩 축소, 버튼 높이 34dp, 최소 터치 영역(48dp) 해제. 권한 확인 패널은 그대로
- 확인 전: 컴파일(CI)·폰 화면 확인은 아직 안 함

### 2026-12-06: 위키 DB 유실 복구·재발 방지 (브릿지 v23, 앱 변경 없음)
- 원인: 위키 DB(`~/.cache/mbta-knowledge.db`)가 캐시 정리로 지워짐(업데이트와 무관). 볼트 .md 52건만 남아 있었음
- 변경: DB 를 `~/.local/share/mbta/knowledge.db` 로 이동(예전 파일이 있으면 복사만), `--import-vault` 로 볼트 → DB 복구(이미 있는 id 는 건드리지 않음), 브릿지가 6시간마다 볼트를 git 커밋(`_db/knowledge.db` 사본 포함, origin 이 있으면 푸시)
- 한계: 볼트에 내보내지 않은 예전 노트·이력·링크는 복구 불가. 폰의 브릿지는 다시 시작해야 새 코드가 적용됨(확인 전)

### 2026-12-05: 위키 그래프 먹통 보강 — 애니메이션 의존 제거·루프 깨우기 (0.8.71-test125, 252)
- 증상(사용자): 맞춤 버튼을 누르기 전에는 확대·축소·터치가 모두 안 되고, 맞춤을 누르면 그 뒤로 터치가 됨(화면은 초기 상태로 멈춰 있음)
- 확인: 가상 화면에서는 같은 앱이 정상(버튼·핀치·이동). 폰에서는 test124 진단 로그를 얻지 못함(폰에 test123 설치 상태, adb 연결도 한 번 끊겨 재연결). 라이브러리 코드상 확대·맞춤(`centerAt`·`zoom` 의 지속시간 있는 호출)은 tween 이 그리기 루프에서 돌아야 진행됨 → 루프가 안 돌면 화면이 초기 상태로 멈추는 것과 일치(추정, 미확정)
- 변경: ① 버튼·맞춤·엔진 정지 시 맞춤을 모두 즉시 적용(애니메이션 없음) ② `resumeAnimation()` 으로 루프를 깨움(시작 직후, 첫 터치, 버튼, 화면 보임 전환) ③ 손대기 전까지 150·500·1200·2500·5000ms 에 즉시 맞춤 재시도 ④ WebView 포커스·`onResume`·`resumeTimers`
- 시험: JS 9건, 빌드. 폰·가상 화면 모두 설치해 확인하지 못함(설치는 작업 중인 앱을 끊어 `--force` 가 필요해 사용자 확인 대기)

### 2026-12-05: 위키 그래프가 폰에서만 먹통 — 진단 로그 (0.8.71-test124, 251)
- 증상(사용자): test123 에서 `＋ － 맞춤` 버튼도 안 눌리고 확대·이동도 안 됨(화면이 초기 상태로 멈춤)
- 재현 시도: 가상 화면(같은 앱 프로세스)에서는 버튼이 동작(확대 0.54→0.86→0.54)하고 자동 맞춤·이동·핀치도 정상. 즉 코드 논리는 맞고 폰 실제 화면에서만 페이지가 죽거나 터치가 안 닿는 것으로 보임. 이전 로그에는 흔적 없음
- 추가: 원인 추측 대신 진단. 앱 로그 태그 `WikiGraph` 에 ① 페이지 JS 오류·콘솔 ② 2초마다 박동(프레임 수·확대·보임 여부·크기) ③ 페이지에 닿은 touchstart/touchend/click ④ 네이티브가 받은 터치(액션·포인터 수·창 크기·보임) ⑤ 렌더러 종료 기록. 위키 창을 열고 만져 본 뒤 `adb logcat -d -s WikiGraph` 로 확인
- 시험: JS 9건, 빌드. 아직 폰에서 확인 안 함

### 2026-12-05: 위키 그래프가 초기 화면에 멈춤 — 맞춤 판정·버튼·진단 표시 (0.8.71-test123, 250)
- 증상(사용자 캡처): 확대·축소가 안 되고 점 3개만 보이는 화면에 멈춰 있음. 이 구도는 가상 화면에서 열자마자 본 "맞춤 전" 상태와 같음(가상 화면에서는 몇 초 뒤 `onEngineStop` 맞춤으로 전체가 보였음)
- 추정(미확정): 열자마자 손을 대면 `pointerdown` 만으로 `touched=true` 가 되어 자동 맞춤이 영영 안 돌았음. 한 손가락 이동·핀치는 가상 화면(주입 터치·DevTools)에서 정상이라 제스처 자체의 문제인지는 모름
- 변경: ① 손댐은 12px 이상 끌었을 때만(눌렀다 뗀 것은 맞춤을 막지 않음) ② 초기 배치를 300틱 미리 돌림 ③ 그래프 오른쪽 위에 `＋ － 맞춤` 버튼(제스처가 안 먹어도 확대·축소) ④ 아래 줄에 `확대 ×k · 터치 n` 표시(터치가 페이지까지 오는지, 확대값이 바뀌는지 폰에서 바로 보임)
- 시험: JS 126건(눌렀다 뗀 것은 맞춤 유지, 끈 뒤엔 유지 안 함), 빌드. 폰에서 확인 안 함

### 2026-12-05: 위키 창 전체 화면에 가깝게, 그래프 크게 (0.8.71-test122, 249)
- 요청(사용자): 위키 그래프에서 점을 누르거나 상호작용은 되는데 좀 이상함, 애초에 창(dialog)이 전체 화면이 아님
- 원인: `AlertDialog` 기본 너비 제한(`usePlatformDefaultWidth`)으로 화면의 약 2/3 폭, 그래프 300dp 고정
- 수정: `KnowledgeDialog` 너비 제한 해제(좌우 12dp), 내용 높이를 화면 높이−190dp 로, 전체 그래프 높이를 화면의 절반으로
- 확인: 컴파일만. 폰·가상 화면에서 못 봄. "상호작용이 좀 이상함"의 구체적 증상은 아직 모름(창이 좁아 그래프가 작아서였을 수 있음)

### 2026-12-05: 위키 그래프 확대·이동 점검 (0.8.71-test121, 248)
- 증상(사용자): 위키 그래프 확대·축소·이동이 또 안 됨(앞서 한 번은 "잘된다"고 했다가 다시)
- 점검(가상 화면, CDP): 큰 그래프·노트 안 작은 그래프(스크롤 가능한 창 안) 모두 `adb input` 드래그로 이동됨, CDP 두 손가락 핀치(`Input.dispatchTouchEvent`)로 확대(0.386→1.67)·이동됨. 즉 라이브러리·페이지·한 손가락 경로는 정상. 실제 손가락(특히 두 손가락)에서만 생기는 문제는 재현하지 못함
- 보강(원인 미확정, 부모 스크롤 충돌 가능성 차단): WebView `isNestedScrollingEnabled=false`, 오버스크롤 끔, 터치 중(두 번째 손가락·움직임 포함) 부모가 가로채지 못하게 계속 요청, 손을 떼면 해제. 점 이름 글자를 10→8로 줄여 겹침 완화
- 시험: `wikigraph.test.js` 9건, 빌드. 폰에서 확인 안 함. 또 안 되면 어디서(전체 연결관계/노트 안)·어떤 동작(한 손가락 이동/핀치)인지 필요

### 2026-12-05: 위키 그래프 점 이름 항상 표시 (0.8.71-test120, 247)
- 요청(사용자): 전체 연결관계 그래프의 점에 이름도 보이게. 확대해야만(1.6배↑) 보이던 것을 항상 표시(화면 10px 고정, 14자 초과는 …)
- 확대·이동: 사용자가 "잘된다"고 확인. 가상 화면에서 배경 드래그 이동은 재현되어 정상(핀치는 시험 못 함). 이 건으로 코드를 바꾼 것은 없음
- 시험: `wikigraph.test.js` 9건(이름은 확대 정도와 선택에 상관없이 그림), Gradle 빌드. 폰에서 이름이 겹쳐 읽기 어렵지 않은지 확인 안 함(노트 77개 기준)

### 2026-12-05: 웹 브리지 경계 정리 1단계 (APK `0.8.71-test119`(246) 빌드, 폰 확인 안 함) — 읽기 조회를 `WebQueries` 로 모음 (동작 변경 없음)
- `model/WebQueries.kt` 신설(현재 URL·로그인·계정·사용량 3종·대화/세션 읽기·활동·명령 목록·모델 표시 이름·멈춤 초). `HeadlessWebBridge` 가 구현하고 `queries` 로 내놓음. 화면 호출 18곳을 `headlessWebBridge.queries.x()` 로 바꿈
- `ExternalSessionItem` 을 `webview` → `model` 로 이동(인터페이스가 `agent`·`webview` 를 몰라도 되게)
- 경계 시험의 화면 직접 호출 기준 48 → 30. 남은 것: 요청 조작(2단계)·창 수명(3단계)·진단(4단계)
- 시험: Gradle `testDebugUnitTest`, `tests/architecture` 9건 통과. 실기기 확인 안 함(웹 대화 불러오기·사용량·로그인 확인·`/` 명령·멈춤 표시)
- 한계: 화면이 아직 `HeadlessWebBridge` 타입을 인자로 받아 `.queries` 는 이름 약속임. 인자 타입 교체는 3단계

### 2026-12-05: 구조 점검 — 데드 코드 삭제, 역방향 의존 해소, 경계 시험 보강, 웹 브리지 정리 계획 (동작 변경 없음)
- 지운 것: `AgentGateway.switchNow`, `GitBridgeClient.checkHealth`, `defaultContextLimitFor(AiConnection)`, `WorkspaceStore.defaultSessions` (호출처 없음 확인)
- 의존 정리: `InterruptedMessages` 를 `chat` → `model` 로 이동(`data` 가 쓰므로), 인수인계 진행 문구 상수 `HANDOFF_PROGRESS_PREFIX` 를 `model` 에 둠, `claudeSupportsThinking` 을 `network` → `model` 로 이동
- 중복 합침: 사용량 남은 % 계산을 `model/TokenUsage.kt` `customRemainingPercent` 로 (`SessionPane`, `TokenDashboardDialog`), 시험 추가
- 시험: `boundaries.test.js` 에 아래 계층→위 계층 참조 금지, 화면의 웹 브리지 직접 호출 48곳 이하(늘리지 않기) 추가. JS 125건, Gradle `testDebugUnitTest` 통과
- 계획: `docs/ARCHITECTURE.md` 에 웹 브리지 경계 정리 4단계 계획 추가(실행은 아직 안 함)
- 남김: `ProjectSession` 의 `timestamp`·`createdAt` 는 저장 호환 때문에 그대로, `legacyBlock` 등 예전 형식 수용 코드도 그대로. APK 는 새로 안 만듦(폰 확인 안 함)

### 2026-12-05: 시스템이 보내는 지침 점검 — 위키 자동 주입 정밀도 (브릿지 v22)
- 지휘 요청에 위키 주입을 빼고(`MainScreen.kt`), 도구 호출이 되는 메인은 `wikiTools` 로 직접 찾게 함.
- 브릿지 `wiki_context` 자동 주입은 검색어 6자 미만이면 주입하지 않고, 프로젝트가 있으면 다른 프로젝트 노트를 제외(`strict`). `Keep going` 노트는 검색에서 빼고, 6자 미만 짧은 명령("푸시" 등)은 `_auto_record` 가 노트로 저장하지 않음(이미 저장된 짧은 노트는 그대로).
- 같은 세션이 동시에 `claude -p` 두 개로 돈 것을 확인: 같은 질문이 두 번 전달된 증거. 원인은 v21 `~/.cache/mbta-dispatch.log` 로 확인 필요(브릿지 재시작 필요).
- 시험: 브릿지 51개, JS, Gradle `testDebugUnitTest` 통과. APK `0.8.71-test118`(245)로 빌드, 폰 확인 안 함. 브릿지 v22 재시작 필요.

### 2026-12-05: 사용자가 모르고 보낸 메시지 검토 — 지침 블록 파서 수정, 중복 전송 진단 기록 (브릿지 v21)

- 검토(이 세션 기록의 사용자 메시지 121건): ① 같은 글이 3~32초 간격으로 두 번 도착한 곳이 있음(`중간 사고과정도 업데이트가 안되네` 3초, `Keep going` 9초 등) ② `Keep going` 은 앱이 글을 채워 보내는 경로가 셋 있음: 채찍 버튼(`SessionPane.kt`, 사용자가 누르는 의도된 기능), 오류 알림 버튼(`MainScreen.kt`), 일시 오류 자동 재시도(`ChatRunner.finishDirect`, `autoResume` 설정, 5초 뒤 최대 2회). 세션 기록의 `Keep going` 이 이 중 어느 것인지는 구분되지 않으며, 사용자가 직접 보냈다고 확인한 것도 있음(이상한 요청 아님) ③ `[지침 블록 오류]` 는 앱 파서 버그, `인덱싱과 관계 ⏎ ㅣ` 는 끝에 한글 조합 글자 하나가 붙은 것
- 중복 전송 원인: 확정하지 못함. 확인된 것 — test96(`launchMode=singleTask`) 이전에는 MainActivity 가 여러 개 쌓여 `ChatRunner` 가 화면마다 따로 돌았음(`duplicate-mainactivity-cause`). 현재 기기에는 MainActivity 1개. 그 뒤에도 몇 분 간격의 같은 글 반복이 남았지만 사용자가 선택지 칩을 다시 누른 것과 구분되지 않음. 코드의 재전송 경로(`sendNow`·`interrupt`·`sendQueuedNow`·`sendNextQueued`·`reattach`·알림 답장)는 읽어서 같은 글을 두 번 보내는 곳을 찾지 못함. 추측으로 막지 않고 진단 기록을 넣음
- 수정: `ConductorProtocol` 의 블록 정규식이 여는 표시 `[[SUBAGENTS]]` 가 설명 글에 먼저 나오면 첫 표시부터 잡아 `Value ["SUBAGENTS"] … JSONArray` 오류가 나던 것. 몸통 안에 여는 표시가 다시 나오면 안 되게 해 마지막 블록을 씀(`<<SUBAGENTS>>` 도 같음). `ConductorTest` 1건 추가
- 진단: 브릿지 v21 이 작업 요청마다 `~/.cache/mbta-dispatch.log` 에 시각·세션·request_id·글 해시를 남기고, 같은 세션에 같은 글이 120초 안에 다른 request_id 로 오면 `DUP-SUSPECT` 로 표시. 같은 request_id 는 `duplicate`(응답 유실 재시도, 정상). 다음에 중복이 생기면 이 파일로 앱이 두 번 보낸 것인지 브릿지가 못 걸러낸 것인지 갈림
- 확인: 브릿지 시험 47건 통과(`test_dispatch_log.py` 2건 추가), Gradle `testDebugUnitTest` 통과. 앱 APK 는 아직 빌드하지 않음(파서 수정은 다음 빌드부터 반영). 브릿지 v21 은 Termux 에서 재시작해야 적용

### 2026-12-05: 위키 도구 여러 환경 시험 (브릿지 v20 코드 임시 포트, API 가짜 서버)

- Claude Code(실제 `claude`, 브릿지 v20 코드를 임시 포트에 띄워 `/claude` 로 호출): plan·acceptEdits·auto(skip)·default 권한 모드, haiku·sonnet, 작업 폴더 `~/MbtA`·`~`·tmp 에서 모두 위키를 찾아 정답(test48) 답함. `wiki_mcp` 를 끄면 `도구없음`(대조), 세션을 이어받아(`cli_session_id`) 다시 물어도 동작
- API 3종: `AiApiToolLoopTest`(가짜 서버, 순수 ServerSocket)로 Claude(생각 블록 그대로 되돌림)·OpenAI(`role=tool`)·Gemini(`thoughtSignature` 보존) 도구 루프, 토큰 합산, 도구 요청이 계속돼도 3회 뒤 마지막 회차는 도구 없이 답, 설정 꺼짐·브릿지 미지원 시 도구 미전송 5건 통과. `WikiTools.available` 을 바꿔 끼울 수 있게 함
- 미확인: 실제 Claude·OpenAI·Gemini 서버(가짜 서버는 우리가 짠 응답 형식 기준), 폰에서 앱을 거친 전체 경로, 브릿지 v20 재시작 후 실제 브릿지

### 2026-12-05: 위키 RAG 직접 시험 — plan 모드에서 MCP 위키 도구가 막히던 것 수정 (브릿지 v20)

- 시험(실제 브릿지 v19, 실제 DB): `/knowledge/context` 5개 질문(ChatGPT 구조·Gemini 태스크·리모트 재실행·경로 확장·RAG 다이어그램)이 모두 관련 노트를 앞에 가져옴, 없는 주제는 0자. 단 `[프로젝트 컨텍스트]`·`라이브러리(force-graph)로…` 같은 예전 원문 노트가 검색에 섞임
- 발견: `/claude` 에 `wiki_mcp` 를 보내도 `permission_mode: plan` 이면 Claude Code 가 MCP 도구를 막아 `도구없음` 으로 답함(`acceptEdits` 는 정상). 원인은 MCP 도구에 읽기 전용 표시가 없어서
- 수정: `wiki_search`·`wiki_read` 에 `annotations.readOnlyHint: true` 추가 → plan 모드에서도 CLI 가 위키를 찾아 답함(수동 확인). `[프로젝트 컨텍스트]` 로 시작하는 예전 원문 노트는 노이즈로 숨김. 브릿지 v20
- 확인: `tests/bridge` 45건 통과(읽기 전용 표시 검사 추가). 앱 → 브릿지 → CLI 전체 경로는 v20 으로 재시작한 뒤 다시 확인해야 함
- 남은 일: 위 원문 노트는 DB 에 그대로 있음(숨기기만 함). 지울지는 사용자 결정 대기

### 2026-12-05: 전체 연결 그래프를 force-graph 라이브러리로 교체 (0.8.71-test117)

- 이유: 직접 짠 캔버스 그래프(test114~116)가 폰에서 보이지 않는다는 보고. 모의 시험만 통과했을 뿐 실제 WebView 에서는 한 번도 확인하지 못했고 원인도 못 찾음. 검증된 라이브러리로 바꿈
- 변경: `force-graph` 1.52.1(MIT, `app/src/main/assets/force-graph.min.js`·`force-graph.LICENSE.txt`)을 페이지에 인라인(오프라인). `ui/WikiGraphView.kt` 의 웹 글은 색(프로젝트별)·선택 이웃 강조·한 번 누르면 선택/한 번 더 누르면 열기·자동 맞춤(손대기 전까지)·크기 0 시작 대응만 담당. 그리기·힘 배치·확대·이동·끌기는 라이브러리가 함
- 시험: `wikigraph.test.js` 8건(가짜 `ForceGraph` 로 선택·열기·강조·크기 0·자동 맞춤). 실제 라이브러리 렌더는 Node 에서 시험하지 못함
- 미확인: 폰 WebView 에서 실제로 그려지는지, 터치 조작감, 큰 그래프 성능 (`autoPauseRedraw(false)` 라 대화창이 열려 있는 동안 계속 그림)

### 2026-12-05: wiki-connect 를 도구로 제공 — Claude Code 는 MCP, API 는 앱 도구 호출 루프 (0.8.71-test116, 브릿지 v19)

- 변경: 브릿지 `--wiki-mcp` 인자로 stdio MCP 서버(`wiki_search`·`wiki_read`)가 뜸. `/claude` 요청에 `wiki_mcp` 가 있으면 `--mcp-config`·`--allowedTools` 를 붙임. 앱 `network/WikiTools.kt` 가 Claude·OpenAI·Gemini API 의 도구 스키마·호출 해석·결과 되돌리기를 맡고, `AiApiClient` 의 `sendClaude/sendOpenAi/sendGemini` 가 최대 3회 도구 루프(마지막 회차는 도구 없이)를 돔. `ChatRunner` 는 도구를 직접 지원하는 연결(API 3종·`/claude` 브릿지)에 `AgentRequest.wikiTools` 를 켜고 텍스트 안내를 생략. 웹·agy 는 기존 `[[WIKI: 검색어]]` 표식 유지. 오케스트레이션 지휘자는 기존 주입 방식 유지
- 확인: `node --test` 124/124, `python3 -m unittest discover -s tests/bridge` 통과(`test_idempotent_jobs` 가 병렬 실행 중 한 번 실패했으나 재실행 2회 통과), Gradle `testDebugUnitTest` 통과. 실제 `claude -p --model haiku --mcp-config … --allowedTools …` 로 임시 DB 의 노트를 도구로 찾아 답함
- 미확인: 앱 → 브릿지 `wiki_mcp` 경로 실기기, 실제 Claude·OpenAI·Gemini API 도구 루프(특히 Gemini 스키마 대문자 type·thought signature), agy 의 MCP 지원 여부. 브릿지는 Termux 에서 다시 시작해야 v19 가 적용됨 (구버전 브릿지는 `wiki_mcp` 를 무시하므로 그동안 `/claude` 연결에서는 위키 조회가 안 됨)

### 2026-12-05: wiki-connect 창 배치(그래프 맨 위, 폴더·노트 접힘)와 그래프가 안 보이던 원인 후보 수정 (0.8.71-test115, 브릿지 v18)

- 배치: 지식 창 맨 위에 `전체 연결관계` 그래프, 그 아래 통계·검색·태그 칩·버튼, 그 아래 `폴더`(프로젝트) 목록. 폴더는 접혀 있다가 누르면 노트 제목이 펼쳐지고, 노트를 누르면 상세. 검색하면 폴더 목록 대신 검색 결과가 나오고 `닫기` 로 폴더 목록으로 돌아감. 그래프를 못 받으면 이유를 글로 보여줌(예전에는 아무것도 안 보였음).
- 그래프가 안 보이던 원인 후보(폰에서 확인 못 함): 웹 창이 아직 크기가 정해지기 전(`innerWidth` 0)에 노드 위치를 계산해, 점들이 화면 왼쪽 위 밖에 몰렸을 가능성. 위치를 원점 기준으로 바꾸고 `fit()` 으로 크기가 정해지면 화면에 맞춰 자동 배치(손으로 움직이기 전까지). 그래프가 목록 맨 아래에 있어 안 보였을 가능성도 같이 해소.
- 브릿지 v18: 폴더 목록·검색에서 앱 내부 노트(지휘 지시문·압축 요청 등)를 뺌, 프로젝트가 없는 노트는 `-` 폴더로 모음.
- 시험: `wikigraph.test.js` 9건(크기 0 으로 시작해도 모든 노드가 화면 안, 손으로 움직인 뒤엔 자동 맞춤이 되돌리지 않음), `test_wiki.py` 20건.
- adb 확인 시도: 설치된 앱은 test114, 브릿지 그래프 데이터는 정상(노드 32·링크 40). 가상 화면(`vd`)으로 지식 창을 열려 했으나 폰 화면이 꺼지고 잠금 상태(`Dozing`)라 앱이 멈춰 화면을 보지 못함. 폰을 깨우지는 않음. **그래프가 실제로 보이는지는 미확인.**

### 2026-12-05: wiki-connect 그래프 뷰(옵시디언 식) + AI가 필요할 때만 조회 (0.8.71-test114, 브릿지 v17)

- 전체 연결도: Mermaid 도식을 지우고 캔버스 그래프 뷰(`ui/WikiGraphView.kt`)로 바꿈. 힘 기반 배치, 연결 많은 노드가 더 큼, 프로젝트별 색, 끌기·이동·두 손가락 확대, 점을 누르면 이웃 강조과 제목 표시, 같은 점을 한 번 더 누르면 노트 열기. 노트 상세의 `이웃 그래프`도 같은 화면(중심 노트는 흰색). 브릿지 `/knowledge/graph` 는 `{nodes, links}` JSON 을 돌려줌(`build_knowledge_graph`, 예전 `mermaid` 응답과 `build_knowledge_mermaid` 는 삭제).
- 필요할 때만 조회: v16 의 "매 메시지마다 관련 노트 붙이기"를 없애고, 짧은 안내(`WikiLookup.HINT`)만 붙임. AI 가 과거 기록이 필요하다고 판단하면 답 전체를 `[[WIKI: 검색어]]` 한 줄로 쓰고, 앱(`ChatRunner.startWikiLookup`)이 위키를 찾아 `[위키 조회 결과: …]` 글로 자동 전송(점수 기준 1점, 노트 4개). 한 턴에 한 번만 조회하고, 기록이 없으면 `관련 기록 없음` 을 보내 답하게 함. 웹·API·브릿지 어느 연결이든 글만으로 동작. 안내는 웹·브릿지 세션은 앱을 켠 뒤 세션당 한 번, API 는 매번(대화를 다시 보내므로). 셸 연결(`TERMUX_CLI`)에는 붙이지 않음. 설정 `AI가 요청마다 위키 참고` 스위치로 끔(기본 켜짐).
- 오케스트레이션 지휘 메인은 답을 지침 블록 규약으로 해석해서 `[[WIKI]]` 규약을 쓸 수 없으므로, 질문과 맞는 노트가 있을 때만 앞에 붙이는 방식(v16)을 그대로 둠. 서브에이전트에는 붙이지 않음.
- 브릿지는 안내 머리말과 `[위키 조회 결과` 되돌림을 노트로 기록하지 않음.
- 시험: `tests/bridge/test_wiki.py` 19건, `tests/injected-js/wikigraph.test.js` 7건(가짜 캔버스에서 누르기·한 번 더 누르면 열기·끌기·확대·크기·색·겹침), `ChatRunnerTest`·`WikiLookupTest`(안내·조회·한 턴 한 번·꺼짐·세션당 한 번). 실기기 미확인: 웹 창 안의 그래프 터치(끌기가 바깥 스크롤과 겹치는지), AI 가 실제로 `[[WIKI: …]]` 규약을 지키는지(모델마다 다를 수 있음).

### 2026-12-05: wiki-connect 를 AI가 실제로 쓰게 함(RAG), 전체 연결 그래프 (0.8.71-test113, 브릿지 v16)

- 문제 확인: 지금까지 `search_knowledge` 는 지식 창의 검색 버튼에서만 불렸고 AI 요청에는 위키가 한 번도 들어가지 않았음. 기본 그래프는 `edges` 앞 25줄이라 프로젝트 파편만 보였음. 실제 DB 노트 제목이 지휘 지시문·압축 요청문·`[프로젝트 컨텍스트]` 머리말이었음.
- RAG: `GET /knowledge/context` (`wiki_context`)가 질문과 맞는 노트 3개 + 그와 이어진 노트 2개를 `[작업 위키: …]` 글로 돌려줌(1400자 이내). 점수 2 미만이면 빈 글, 노트 대부분(40%+)에 나오는 흔한 단어는 검색어에서 제외, 지금 세션의 노트는 제외, 같은 프로젝트 +1. 앱은 `ChatRunner` 가 셸(`TERMUX_CLI`)을 뺀 모든 연결의 요청 앞에, 오케스트레이션은 지휘 메인의 프로젝트 컨텍스트 뒤에 붙임(`ChatEnv.wikiContext`). 화면 말풍선에는 원문만 보임. 브릿지가 없거나 2.5초 안에 못 받으면 그냥 보냄. 설정 `AI가 요청마다 위키 참고` 로 끌 수 있음(기본 켜짐). 서브에이전트 요청에는 붙이지 않음.
- 기록 품질: 브리지가 노트를 만들기 전 `[사용자 요청]` 뒤 또는 `[프로젝트 컨텍스트]`·`[작업 위키]` 머리말을 걷어 실제 사용자 말만 남김. 지휘 지시문·서브 지시문·압축 요청 같은 앱 내부 요청은 기록하지 않음. 검색·RAG·그래프에서도 이미 저장된 그런 노트는 제외.
- 전체 연결 그래프(`/knowledge/graph` 중심 없음): 최근 노트 60개 사이의 관련 3점 이상 + 링크·전달 연결을 프로젝트별 묶음으로, 강한 순 40개. 파일·커밋 노드는 넣지 않음. 지식 창 상단에 `노트 N · 색인 파일 a 태그 b 커밋 c 핵심어 d` 표시.
- 시험: `test_wiki.py` 17건(머리말 제거, RAG 글 내용·제외·흔한 단어, 전체 그래프, 통계), `ChatRunnerTest` 2건(위키 글이 요청 앞에 붙고 말풍선엔 안 보임 / 빈 글이면 그대로). 실기기 미확인.
- 남은 문제: 이미 저장된 노트 106건에는 시험용(`SLEEP:0.5 job…`, `안녕`, `구앱`)과 `docs/WORKLOG.md` 에서 가져온 긴 노트가 섞여 있어 검색 결과가 길고 지저분함(지울지 사용자 확인 대기). 의미는 같은데 단어가 다른 질문은 못 찾음(임베딩 없음). 가중치·점수 기준은 추정값.

### 2026-12-05: wiki-connect 색인·관련 노트·이웃 그래프 (0.8.71-test112, 브릿지 v15)

- 브릿지: 노트 저장 때 파일·커밋·태그·프로젝트·핵심어(조사 뗀 2자 이상 단어 12개)를 역색인 `note_index` 에 넣음. 색인 도입 전 노트는 처음 열 때 한 번에 색인.
- 관련 노트(`_related`): 색인을 공유하는 노트를 점수순으로. 커밋 4·파일 3·태그 2·핵심어 2개 이상 겹치면 최대 4·같은 프로젝트 +0.5(프로젝트만 같으면 이어지지 않음). 근거(`파일 x.kt` 등)를 함께 돌려줌. `/knowledge/note` 의 `related`, 마크다운 `## 관련 노트`. 새 노트가 생기면 관련 노트 5개 파일도 다시 씀.
- `/knowledge/graph?center=<id>`: 그 노트의 직접 연결 + 관련 6개 + 각 관련 노트의 관련 2개를 그림(선 30개 제한). 파일·커밋 노드와 중심 노트는 색으로 구분. 중심이 없으면 예전 전체 그래프.
- 앱: 노트 상세에 `관련 노트`(눌러서 이동, 점수·근거)와 `이웃 그래프 보기`.
- 시험: `test_wiki.py` 12건. 같은 날 `test_idempotent_jobs`·`test_scenarios` 가 실제 지식 DB 와 위키 폴더에 쓰던 것을 임시 폴더로 격리. 실기기 미확인.
- 한계: 핵심어 겹침은 단어 빈도 기반이라 의미가 같고 단어가 다른 노트는 이어지지 않음. 점수 가중치는 추정값이라 실제 노트로 확인 필요. 관계 종류를 AI 가 판정하는 것은 하지 않음.

### 2026-12-05: wiki-connect (작업 지식 → 위키) 확장 (0.8.71-test111, 브릿지 v14)

- 이름을 `작업 지식 · 연결관계` 에서 `wiki-connect` 로 바꿈(설정 항목·창 제목).
- 브릿지(`scripts/mbta-bridge.py`): ① 노트를 덮어쓰지 않고 `note_revisions` 에 이력을 쌓음(같은 내용은 안 늘림) ② 본문 `[[제목]]` 을 `링크` edge 로 잇고 `/knowledge/note` 가 링크·백링크·이력을 돌려줌 ③ 검색을 FTS5 단어 일치에서 부분 문자열 점수 검색으로 바꿈(조사 붙은 한국어 대응, 제목>태그>본문·파일 가중, `#태그` 필터), `notes_fts` 는 삭제 ④ 노트마다 `<볼트>/<프로젝트>/<제목>--<id8>.md` (YAML 프로퍼티·링크·백링크·이력) 를 씀. 볼트는 `~/storage/shared/MbtA-Vault/wiki-connect` (환경변수 `MBTA_VAULT`), 쓰기 실패는 기록을 막지 않음. `POST /knowledge/export` 로 기존 노트 전체를 다시 씀 ⑤ `/knowledge/tags` 로 태그·프로젝트별 개수. 태그 없이 다시 기록해도 기존 태그를 지우지 않음.
- 앱: 창에서 검색·태그/프로젝트 칩·노트 상세(링크·백링크 누르면 이동, 이력)·마크다운 내보내기 버튼.
- 시험: `tests/bridge/test_wiki.py` 8건. 실기기 미확인. 새 기능은 브릿지를 다시 시작해야 반영(`MIN_BRIDGE_VERSION` 은 그대로 11).
- 이번에 하지 않음: 앱에서 노트 직접 편집·삭제, 사용자가 `[[링크]]` 를 직접 쓰는 입력 화면(AI 가 쓴 본문에 `[[ ]]` 가 있을 때만 이어짐).

### 2026-12-05: 압축 완료·시작 팝업 제거, 알림 줄은 `컨텍스트 압축 중 · N초` 만 (0.8.71-test110)

- 압축 시작("AI로 컨텍스트 요약 중...")·완료("압축 완료 N → M건", 로컬 압축 완료) 토스트를 없앰. 알림 줄이 나타났다 사라지는 것으로 대신함. AI 요약 실패 토스트는 알려야 하므로 유지.
- 알림 줄 글자를 `컨텍스트 압축 중 · N초` 로 줄임(`끝나면 자동으로 닫힘` 삭제). 폰에서 확인하지 못함.

### 2026-12-05: AI 컨텍스트 압축 중 알림 줄 표시 (0.8.71-test109)

- 압축(`압축` 버튼)을 누르면 채팅창 위에 `대화가 길어졌습니다 · 컨텍스트 압축` 과 같은 `NoticeBar` 로 `컨텍스트 압축 중 · N초째 · 끝나면 자동으로 닫힘` 을 로딩 표시와 함께 보여 주고, 압축이 끝나면(성공·실패 모두) 저절로 사라짐. 이전에는 토스트만 떴음.
- 구현: `MainScreen.compactingMap`(세션 → 시작 시각)을 `compactSession` 이 채우고 `finally` 에서 비움 → `SessionPane(compactingSince)` 가 1초마다 경과 시간을 갱신.
- 예상 소요 시간(몇 초)은 실측값이 없어 표시하지 않고 경과 시간만 보여 줌. 폰에서 확인하지 못함.

### 2026-12-05: 오케스트레이션 메인이 지휘 지시문을 못 받던 문제 (0.8.71-test108)

- 증상: 오케스트레이션을 켠 세션에서 메인이 서브에게 맡기지 않고 직접 처리(`앱 서브 실행 0개`). 메인은 지휘 지시문을 본 적이 없다고 함(대화 기록에도 렌더된 지시문 없음).
- 원인(브릿지 `/claude` 로 직접 확인): Claude CLI 는 `--append-system-prompt` 를 세션을 처음 만들 때 한 번만 적용하고, `--resume` 때 넘긴 값은 무시함. 첫 호출 `APPLE` → 재개 호출 `BANANA` 로 물으면 `APPLE` 이 답으로 나옴. 지휘 지시문을 시스템 프롬프트로만 보내서, 오케스트레이션을 중간에 켠 세션·서브나 기준을 바꾼 세션에서는 메인에게 전달되지 않았음.
- 수정: `MainScreen.runOrchestration` 이 지휘 지시문을 항상 사용자 명령 앞에 붙임(`sysChannel` 제거). 서브 지시(`subPrompt`)는 원래 프롬프트에 포함됨.
- 폰에서 확인하지 못함. 설치 후 오케스트레이션 세션에서 큰 작업을 맡겨 `앱 서브 실행 N개`(N≥1) 가 나오는지 확인 필요.

### 2026-12-05: AI 질문 줄 숨김과 알림 줄·질문 창 여백 10dp (0.8.71-test107)

- 질문 답변 창(선택지)을 열면 같은 질문의 `AI 질문 · 선택지 N` 줄은 숨김(접으면 다시 보임) (`SessionPane`).
- `NoticeBar`(알림 줄 공통)의 위아래 여백을 10dp 로 하고, 글자 버튼의 기본 터치 높이(48dp)가 줄을 키우지 않게 20dp 로 줄임(`NoticeAction`). 질문 창 안쪽 위아래 여백도 14dp → 10dp, `접기` 버튼도 24dp.
- 폰에서 확인하지 못함(화면 크기만 바뀜). 줄 전체를 눌러도 열리므로 버튼이 작아져도 조작은 가능.

### 2026-12-05: Gemini 태스크 시작을 새 세션 만들 때 1회 선택으로 변경 (0.8.71-test106)

- 설정의 전역 스위치(test105)를 없애고, 새 세션 대화상자에서 Gemini 를 고르면 `채팅 | 태스크` 를 고르게 함(기본 채팅). 태스크를 고른 세션 ID 는 `AppPrefs.setGeminiTaskSession` 에 저장됨.
- 그 세션의 창이 새 대화 화면(`gemini.google.com`, `/app`)으로 열리면 '태스크' 를 한 번 누름(`webview/GeminiTaskMode.kt`, `HeadlessWebBridge.applyGeminiTaskMode`). 첫 답 뒤 주소가 `/app/<id>` 가 되면 다시 누르지 않음. 2.5·5·8초에 나눠 시도.
- **폰에서 확인하지 못함**: adb 가 꺼져 화면 구조를 못 봤고, 글자(`태스크`/`Tasks`/`Task`)로 찾음. 태스크 모드에서 보내기·답 읽기가 되는지도 미확인. 이미 만든 세션은 바꿀 수 없음(새로 만들어야 함).

### 2026-12-05: 알림 버튼 답이 세션을 열 때까지 안 보내지던 문제 (0.8.71-test104)

- 증상(사용자 보고): 알림의 답변 버튼(허용·선택지 등)을 눌렀는데 앱이 안 열리고, 나중에 세션을 열 때까지 답이 안 보내짐
- 원인 추정(실기기에서 재현·확인하지 못함): 기기는 Android SDK 37, 앱 targetSdk 35. 알림 버튼은 `PendingIntent.getActivity` 로 `MainActivity` 를 여는데, 만든 쪽의 백그라운드 실행 허용(`setPendingIntentCreatorBackgroundActivityStartMode`)이 없어 인텐트만 `onNewIntent` 로 전달되고 화면은 앞으로 오지 않은 것으로 보임. 그러면 답을 보내는 코드가 `MainScreen` 의 `LaunchedEffect` 안에 있어 화면이 다시 그려질 때(세션을 열 때)에야 돌았음
- 수정 2가지: ① `NotificationHelper` 의 PendingIntent 에 백그라운드 실행 허용 옵션(API 34+) ② 화면과 무관하게 바로 처리 — `NotificationActionBridge.handler` 를 `MainScreen` 이 등록하고 `MainActivity.handleNotificationIntent` 가 앱이 떠 있으면 그 핸들러를 즉시 호출(세션 열기 + 답 전송). 앱이 꺼져 있다가 알림으로 시작된 경우는 기존처럼 `LaunchedEffect` 가 처리
- 시험: 단위·구조 테스트 통과(알림·PendingIntent 동작은 단위 테스트로 확인할 수 없음). **실기기 미확인** — 설치 후 알림 버튼을 눌러 ① 앱이 앞으로 오는지 ② 앱이 안 와도 답이 바로 전송되는지 확인 필요

### 2026-12-05: 브릿지 업데이트 — 디스크 스크립트가 더 새로우면 교체, 설정에 '업데이트' 버튼 (0.8.71-test103, 브릿지 v13)

- 원인: 앱의 재시작 기능(`BridgeBar`·`mbta-bridge.sh`)은 '앱이 요구하는 최소 버전'만 비교해, 떠 있는 브릿지가 최소 버전 이상이면 디스크에 더 새 스크립트가 있어도 교체하지 않았음. 브릿지만 고친 변경(v12 큰 프롬프트 수정)은 앱 빌드를 올리지 않으면 재시작 수단이 없었음
- `assets/mbta-bridge.sh`: 디스크 스크립트의 `BRIDGE_VERSION` 을 읽어, 떠 있는 버전이 더 낮으면 끄고 새 스크립트로 다시 켬. 인자 `status` 는 아무것도 바꾸지 않고 `running=N disk=M` 출력. 끌 때 `/health` 의 `pid` 로 그 프로세스만 끔(옛 버전은 이름으로 찾던 방식 유지 — 같은 이름의 다른 브릿지를 끄지 않게)
- 브릿지 v13: `/health` 에 `pid` 추가
- 앱: `TermuxRemote.bridgeVersions`(두 버전 확인)·설정 화면 브릿지 행에 `v11 → v12 업데이트 가능` 배지와 `업데이트` 버튼(확인 창: 진행 중인 작업이 끊김을 알림). 자동으로 재시작하지 않음(작업을 끊을 수 있어서). `BridgeBar` 의 자동 재시작은 꺼져 있을 때만 동작하도록 그대로
- 시험: `tests/bridge/test_restart_script.py` 4건(status 출력, 꺼져 있을 때, 이미 최신이면 그대로, 디스크가 새로우면 pid 로 교체) + `TermuxRemoteTest` 추가, 모두 통과. 실제 8765 브릿지는 건드리지 않음
- 미확인: 실기기에서 Termux RUN_COMMAND 로 `status`·재시작이 도는지. 지금 떠 있는 브릿지(v11)는 `/health` 에 pid 가 없어, 첫 업데이트는 이름으로 찾는 옛 방식으로 끔

### 2026-12-05: 재접속 일시 실패 뒤 대기열 글이 멈추던 문제 + 연속 전송·취소 시나리오 시험 (0.8.71-test102)

- 찾은 버그(test100 에서 내가 만든 것): 재접속이 일시 실패하면 `return@launch` 로 끝나 `sendNextInQueue` 를 부르지 않아, 재접속 중 대기열에 쌓인 글이 다음 조작 전까지 멈춰 있었음. 실패 경로에서도 대기열을 이어서 보내도록 수정
- 시험 추가(`ChatRunnerTest`): 재접속 중 쌓인 글이 일시 실패 뒤에도 나감 / 취소 직후 새 글을 보내면 새 요청만 실행되고 취소된 요청의 늦은 답이 새 상태를 건드리지 않음 / 연속 3건은 순서대로 한 번에 하나씩 전송. 모두 통과
- 실기기 미확인

### 2026-12-05: 시나리오 시험으로 찾은 구조 버그 — 큰 프롬프트가 브릿지 연결을 끊음 (브릿지 v12)

- 방법: `tests/bridge/test_scenarios.py` — 가짜 `claude` 실행 파일을 PATH 앞에 두고 **진짜 `run_cli`·프로세스 실행/취소**로 큰 프롬프트(한글 10만 자), 취소 직후 새 작업, 실행 중 연속 전송(busy), 같은 요청 중복, 8세션 병렬, 종료 후 상태 정리를 시험
- 찾은 버그: 프롬프트를 `claude -p <프롬프트>` 인자로 넘겨서, 한 인자 128KB 를 넘으면 `OSError: Argument list too long` 이 처리되지 않은 예외가 되어 브릿지가 응답 없이 연결을 끊음(앱에는 `Remote end closed connection without response` 로 보임). 컨텍스트 압축(76건 요약)·세션 전달처럼 긴 글에서 실제로 닿는 경로
- 수정: 60KB(UTF-8 바이트)를 넘는 프롬프트는 표준입력으로 전달(`run_cli(stdin_text=)`), 실행 실패(OSError)는 명확한 오류로 응답, agy 는 인자로만 받으므로 너무 크면 실행 전에 413 과 안내를 돌려줌. 실제 `claude -p` 가 264KB 를 표준입력으로 받는 것을 직접 확인
- 같이 고침: 진행 표시 첫 줄 `▶ claude -p …` 이 프롬프트 본문을 그대로 담던 것을 `claude -p` 까지만 표시
- 확인 결과: 취소 직후 새 작업·연속 전송(busy → 이후 성공)·중복 요청 1회 실행·병렬 8세션·상태 정리는 문제 없음(통과)
- 시험 중 실수: 첫 시험이 가짜 대신 진짜 `claude` 를 실행함(Termux 에 `/usr/bin/env` 가 없어 가짜 shebang 이 실패하고 PATH 의 다음 `claude` 로 넘어감). 가짜 shebang 을 `sys.executable` 로 고쳐 해결. 저장소 파일은 바뀌지 않았음
- 미확인: 실제 앱에서 큰 컨텍스트 압축이 이제 끝까지 가는지. 브릿지를 Termux 에서 다시 시작해야 반영(앱 변경 없음, `MIN_BRIDGE_VERSION` 11 유지)

### 2026-12-05: 브릿지 busy(409)면 오류 대신 앞 작업이 끝날 때까지 기다렸다 다시 보내기 (0.8.71-test101)

- 증상 근거: 브릿지 로그에 같은 세션의 `start_job` 409(busy)가 연속으로 찍힘. 앱이 이를 오류로 처리해 보내기를 포기했음
- 수정: `AiApiClient.startBridgeJobWaitingIfBusy` — busy 면 같은 요청(같은 `request_id`)을 2초마다 다시 보냄(최대 90분, 취소되면 즉시 멈춤). 앞 작업의 진행은 세션 기준 `/progress` 로 이미 화면에 나옴
- 한계: '앞 작업 끝나길 기다리는 중' 문구를 따로 띄우지는 않음(진행 표시줄만). Kotlin 단위 테스트는 네트워크 계층이라 추가하지 못함. 실기기 미확인
- 2026-12-05 10:25 가상 화면으로 앱을 직접 확인: 세션은 정상으로 보이고 진행 중 작업 표시(`프로세스 활성 · N초 경과`)도 나옴. 앞서 안 보이던 설치 완료 답은 사용자가 누른 컨텍스트 압축(10:22)이 이전 76건을 요약으로 바꿔서 확인할 수 없음

### 2026-12-05: 재접속이 일시 실패해도 요청 ID 유지, 세션 열 때 다시 붙기 (0.8.71-test100)

- 증상: 앱을 설치·재시작한 뒤 `답 이어받는 중`에서 멈춤. 브릿지에는 답이 `done` 으로 남아 있었고(요청 ID 로 조회하면 본문이 나옴) 앱이 그 요청을 조회한 흔적은 로그에 없었음. 구버전 브릿지가 응답하던 시점에 재접속이 실패했을 것으로 추정(앱 화면 상태는 직접 보지 못해 미확인)
- 원인으로 확인된 허점: `ChatRunner.reattach` 가 어떤 오류든 요청 ID(`pendingRequestId`)를 지워, 브릿지에 답이 남아 있어도 다시 붙을 길이 없었음
- 수정: `job not found`(브릿지가 작업을 잃음)일 때만 요청 ID 를 지우고 안내 문구를 남김. 그 밖의 실패는 요청 ID 를 유지하고 답 칸을 `답 이어받는 중` 으로 되돌림(오류 알림 없음). `MainScreen` 은 세션을 열 때마다(`LaunchedEffect(activeSessionId)`) 요청 ID 가 남은 세션이면 다시 붙음
- 시험: `ChatRunnerTest` 에 '일시 실패 → 요청 ID 유지 → 다시 붙어 답 수신' 추가, 단위 테스트 통과. 실기기 미확인
- 한계: 앱을 켜 두고 세션을 열지 않으면 자동 재시도는 없음

### 2026-12-05: 작업 지식 'AI 심화 정리' 자동 주기 선택 (0.8.71-test99)

- 설정 → 작업 지식 · 연결관계에 `자동 정리 주기` 추가: 수동(기본) / 작업 끝날 때마다 / N시간마다(1·3·6·12·24, 기본 6)
- `KnowledgeRefineScheduler`: 작업 끝날 때마다는 답 하나가 끝난 직후(`recordReplyUsage`) 호출하며 최소 1분 간격. N시간마다는 앱이 켜진 동안 10분마다 확인(시작 직후 포함). 시도 시각을 먼저 저장해 실패해도 바로 다시 돌지 않음. 정리 모델은 기존 선택값 사용
- 한계: 앱이 꺼져 있으면 주기가 돌지 않음. 브릿지가 꺼져 있으면 시도만 하고 실패(다음 주기까지 재시도 없음)
- 시험: `KnowledgeRefineSchedulerTest` 3건, 단위 테스트 통과. 실기기 미확인
- N시간 선택지(1·3·6·12·24)는 제가 정한 기본값. 필요하면 조정

### 2026-12-05: 대기열 글 바로 보내기 — 실행 중 작업을 '취소됨'이 아니라 '대체됨'으로 표시 (0.8.71-test98)

- 사용자 결정: 취소는 사용자가 중지 버튼을 누를 때만. 대기열 글을 바로 보낼 때는 실행 중 작업을 끊되 `↪️ 새 메시지로 대체되었습니다.` 로 남김 (`claude -p` 는 세션당 프로세스 하나라 실행 중인 작업에 입력을 넣을 수 없어 끊고 이어서 보내는 방식)
- `InterruptedMessages.REPLACED` 추가(오류 표시 아님), `ChatRunner.cancelSessionTask(replaced=)`. `sendQueuedNow` 와 실행 중 끼워 보내기(`interrupt`)가 `replaced=true` 로 호출
- `sendQueuedNow` 는 끊기(작업·브릿지 취소)가 끝난 뒤에 새 글을 보내도록 바꿈. 이전에는 브릿지 취소를 기다리지 않아 늦게 도착한 취소가 새 작업을 끊거나 `busy` 가 날 수 있었음
- 시험: `ChatRunnerTest` 에 '대체됨 문구가 남고 취소됨은 없음' 검사 추가, 단위 테스트 통과. 실기기는 미확인
- 브릿지 쪽 `cancel_session_jobs` 는 대체와 취소를 구분하지 않음(앱이 표시를 정함)

### 2026-12-05: 브릿지 전송을 멱등으로 — request_id 중복 방지·앱 재시작 후 같은 작업에 다시 붙기 (0.8.71-test97)

- 배경: 앱을 내렸다 켜면 `⏳ 답 이어받는 중`에서 못 넘어가고, 같은 글에 브릿지 작업이 2건 도는 것이 의심됨(대화 기록상 프롬프트 13건 대 `start_job` 14건). 진행 표시 `활성 0초`는 같은 세션에 새 프로세스가 떠서 시작 시각이 덮인 것
- `mbta-bridge.py`(v11): 앱이 보내는 `request_id` 로 같은 요청은 한 번만 실행(재전송이면 기존 작업을 돌려줌), 세션당 실행 중 작업은 1개(`409 busy`), `/job_status` 는 `request_id` 로도 조회, 끝난 작업은 `~/.mbta-bridge-jobs.json` 에 저장해 브릿지를 다시 시작해도 조회 가능, 취소는 해당 세션 작업을 취소 상태로 표시, 프로세스 상태는 소유한 프로세스만 지움(`release_run_state`)
- 앱: `ChatRunner` 가 브릿지(REMOTE_CONTROL) 전송마다 `request_id` 를 만들어 세션 `pendingRequestId` 에 저장, 답이 오면 비움. `AiApiClient` 는 `start_job` 실패 시 같은 `request_id` 로만 재시도하고 직접 호출로 되돌아가지 않음(구버전 브릿지 404 일 때만 예전 방식). 앱 시작 시 `pendingRequestId` 가 있는 세션은 `ChatRunner.reattach` 로 그 작업을 이어받음. `MIN_BRIDGE_VERSION` 11
- 시험: `tests/bridge`(`python3 -m unittest discover -s tests/bridge`, 9건), `ChatRunnerTest` 20건(추가 7건), `node --test` 115건 통과. 브릿지 시험은 node 시험과 동시에 돌렸을 때 1회 오류가 났으나 단독 5회 재실행은 모두 통과(원인 미확인, 부하 때문으로 추정)
- 미확인: 실기기 동작, 같은 글이 두 번 실행되던 원래 경로가 막혔는지. 브릿지를 Termux 에서 다시 시작해야 새 기능이 켜짐(구버전 브릿지에서도 동작은 하되 중복 방지·재접속 없음)

### 2026-12-05: 알림은 완료인데 세션에 답이 없는 문제 — MainActivity 인스턴스 하나로 고정 (0.8.71-test96)

- 원인(폰 `dumpsys activity`·이벤트 로그·사용자 캡처로 확인): `MainActivity` 에 `launchMode` 가 없어 런처(삼성 `LAUNCH_MULTIPLE`)로 열 때마다 한 태스크에 새 인스턴스가 쌓임 (실측 6개). `SessionRepository`·`ChatRunner`·`HeadlessWebBridge` 가 인스턴스마다 따로 생기고, `saveSessions` 는 전체 목록을 덮어써서 옛 인스턴스가 받은 답은 보는 화면에 없고(알림만 뜸) 새 인스턴스가 저장하면 사라질 수 있음. 전역 `AiApiClient.webModelSource` 등은 가장 나중 인스턴스를 가리킴
- `AndroidManifest.xml`: `MainActivity` 에 `launchMode="singleTask"` (알림 탭은 기존 `onNewIntent` → `handleNotificationIntent` 로 받음)
- `tests/architecture/single-instance.test.js` 추가: `singleTask` 선언과 `onNewIntent` 처리를 검사 (수정 전 매니페스트에서는 실패함을 확인)
- 확인: `node --test` 통과. Kotlin 빌드·단위 테스트(CI)와 실기기 동작은 미확인 (GitHub 토큰 403 으로 푸시·CI 불가, 로컬 커밋만 있음)
- 미확인: 옛 인스턴스가 알림을 보내는 순간·저장 덮어쓰기를 앱 로그로 직접 보지는 못함 (로그가 메모리 전용). 한 글에 브릿지 작업이 2건 돈 이유도 미확인
- 검증 방법: 설치 후 `adb shell dumpsys activity activities | grep "ActivityRecord.*MainActivity"` 가 1건인지, 런처로 여러 번 열어도 늘지 않는지, 백그라운드에서 답이 온 뒤 알림을 눌렀을 때 세션에 답이 보이는지

### 2026-12-04: 답 수신 지연·알림 후 답 누락 방어·세션 전달 이름 통일 (0.8.71-test95)

- `HandoffRunner.kt`: 세션 전달 시 받는 세션 제목을 원래 세션 제목과 똑같이 맞춤 (`HandoffRunnerTest` 추가)
- `ChatRunner.kt`: 답이 왔는데 답 칸(placeholder)이 사라졌으면 버리지 않고 대화 끝에 붙임 (알림은 뜨는데 세션에 답이 없던 증상의 방어책. 원인은 실기기에서 재현하지 못함)
- `MainScreen.kt`: 세션에 들어갈 때 마지막이 내 글이거나 `답 이어받는 중`이면 바로 새로고침해 읽음. `답 이어받는 중`인 웹 세션은 열린 화면만 읽던 것을 10초마다 새로고침해 읽도록 변경 (멈춘 화면에서 못 벗어나던 원인 추정)
- `AiApiClient.kt`·`mbta-bridge.py`: 브릿지 작업 상태 확인 2.5초 → 1초(연속 실패 허용 25회), CLI 결과 뒤 종료 대기 2초 → 0.5초. 브릿지는 Termux 에서 다시 시작해야 반영
- 확인: `node --test` 113/113 통과. Kotlin 빌드·단위 테스트(CI)와 실기기 동작은 미확인
### 2026-12-05: 컨텍스트 압축 AI 의미 요약 + 로컬 폴백 전환 (0.8.71-test84)

- `ContextCompaction.kt`·`MainScreen.kt`: 컨텍스트 압축을 단순 로컬 문자열 자르기에서 `gateway.ask` 기반 AI 의미 요약(목표·변경 파일·결정 사항·남은 작업 4항목)으로 전환하고, AI 요약 실패·오프라인 시에만 로컬 압축으로 자동 폴백하도록 변경
- 확인: `node --test tests/architecture/*.test.js` 5/5 통과. Kotlin 빌드·단위 테스트(CI) 및 실기기 동작은 미확인

### 2026-12-05: 오케스트레이션 서브에이전트 Git 워크트리 격리·병합/삭제 및 컨텍스트 압축·규칙 자동 주입 (0.8.71-test83)

- `scripts/mbta-bridge.py` (`BRIDGE_VERSION = 10`)·`GitBridgeClient.kt`: `/git/worktree/create`(UUID 충돌 방지)·`/git/worktree/merge`(미커밋 자동 스냅샷·충돌 시 abort)·`/git/worktree/remove` 및 `GET /project/rules`(작업 폴더 `CLAUDE.md`/`GEMINI.md`/`AGENTS.md` 읽기) 추가
- `ProjectSession.kt`·`MainScreen.kt`·`SessionPane.kt`: 오케스트레이션 CLI 서브에이전트 실행 시 Git 워크트리 자동 생성·격리, 상단 Orch 바 `🌿` 배지 및 서브에이전트 상세 다이얼로그 `병합`/`삭제` 버튼 추가
- `ContextCompaction.kt`·`ChatEnv.kt`·`ChatRunner.kt`·`SessionPane.kt`: 대화 24,000자 이상 또는 기능 구현 완료 감지 시 `NoticeBar`로 컨텍스트 압축 제안(`압축`/`무시`), 웹·API 세션 첫 턴에 프로젝트 규칙 자동 주입
- 확인: `py_compile` 및 `node --test tests/injected-js/*.test.js tests/architecture/*.test.js` 통과. Kotlin 빌드·단위 테스트(CI) 및 실기기 동작은 미확인

### 2026-12-03: 작업 지식 RAG 검색·연결관계 다이어그램·정리 모델 선택 (0.8.71-test53)

- `scripts/mbta-bridge.py` (`BRIDGE_VERSION = 6`): SQLite FTS5 기반 로컬 지식 DB(`~/.cache/mbta-knowledge.db`) 추가. `/claude`·`/agy` 작업 완료 시 백그라운드 자동 저장 및 `수정`/`커밋`/`전달`/`연관` 엣지 추출, `/knowledge/search`·`/knowledge/graph`(Mermaid)·`/knowledge/refine`(agy 모델 선택 지원) 구현
- `GitBridgeClient.kt`·`KnowledgeDialog.kt`·`SettingsScreen.kt`: 설정 화면에서 심화 정리 모델(`기본 (최고 성능)`/`gemini-2.5-pro`/`gemini-2.5-flash`) 선택 및 `검색 · 다이어그램` 다이얼로그(`MermaidBlock` 렌더링) 추가

### 2026-12-03: 글머리 선택지 뒤 예·아니오 확인 질문 오인 방지 (0.8.71-test52)

- 증상(실기기 스크린샷 확인): 글머리(`-`)로 여러 선택지를 나열한 뒤 `"어디까지 적용해 드릴까요?"`로 끝나면, `QuickReplies.kt`가 예·아니오 확인 질문으로 오인해 `네, 진행해줘` / `아니요` 2개짜리 질문창을 띄움
- 수정: `QuickReplies.kt`에서 꼬리 영역에 글머리(`- `, `* `, `• `) 항목이 2개 이상 있을 때는 4번(예·아니오 확인 질문)으로 감지하지 않도록 수정 (`QuestionKeyTest` 추가)

### 2026-12-03: Antigravity 스킬 디스크 즉시 읽기 및 Remote 스킬 조회·프리로드 (0.8.71-test51)

- `scripts/mbta-bridge.py`: `fetch_commands("agy")`가 `agy -p /skills` 대신 `~/.gemini/config/skills/*/SKILL.md` 및 `builtin/skills/*/SKILL.md`에서 즉시 읽도록 변경
- `~/.claude/skills/*`를 `~/.gemini/config/skills/`에 심볼릭 링크로 연결
- `SessionPane.kt`: Antigravity Remote 세션도 `bridgeCliKind = "agy"`로 브릿지 `/commands?kind=agy`를 조회하고, `/` 입력 전 세션 진입 시 미리 불러오도록 개선

### 2026-12-03: 배터리 사용량 절감 최적화 (0.8.71-test50)

- 요청(사용자): 앱 배터리 사용량이 큰 원인을 전체 점검하고 개선 사항 전체 적용
- 수정:
  - `MainScreen.kt`: 포그라운드 `pollViewed`를 고정 1초 → 가변 간격(작업 중 1.5초 / 유휴 4초)으로 변경해 유휴 시 WebView JS 주입 75% 절감
  - `AgentGateway.kt`·`AiApiClient.kt`: 브릿지 진행률(`/progress`)·작업 상태(`/job_status`) 폴링 간격을 각각 1.2초·1.5초 → 2.5초로 완화
  - `ReconnectBar.kt`: 연결 상태 체크 간격을 10초 → 20초, `agy` Termux 생존 체크(`isAgyAlive`)를 20초 → 45초로 완화
  - `HeadlessWebBridge.kt`·`MainActivity.kt`: 백그라운드 전환(`onPause`) 시 응답 대기 중이 아닌 유휴 WebView에 `onPause()` 호출해 렌더링 절전
  - `mbta-bridge.sh`·`mbta-rc.sh`·`mbta-agy.sh`: 해제되지 않던 `termux-wake-lock` 영구 점유 제거 (`MBTA_WAKE_LOCK=1` 지정 시에만 사용)

### 2026-12-03: 브릿지·리모트 세션 진입 시 자동 재실행 및 X 취소·재시도 (0.8.71-test49)

- 요청(사용자): 앱을 껐다 켜거나 연결이 끊겼을 때 세션을 보면 자동으로 브릿지 켜기·리모트 재실행이 바로 시작되고, 진행 중 `X` 버튼으로 취소, 취소·실패 뒤 `재시도` 버튼으로 재시도. 다른 세션 탭에 갔다 돌아오면 다시 자동 실행
- 수정:
  - `ReconnectBar.kt`: `ReconnectBar`·`BridgeBar`가 끊김 감지 + Termux 권한 보유 시 자동으로 켜기/재실행 시작. 진행 중 `NoticeBar(working = true)` + `Close(X)` 취소 버튼, 취소·실패 시 `재시도` 버튼 표시. 탭 전환 시 `remember(key, remoteKey)` / `remember(sessionKey)` 초기화로 재진입 시 다시 자동 실행
  - `SessionPane.kt`: `BridgeBar(sessionKey = session.id)` 전달
  - `ReconnectAutoTest.kt`: `shouldAutoReconnect` 조건 단위 테스트 추가

### 2026-12-03: 브릿지 ~ 경로 확장 및 새 세션 작업 폴더 입력칸 추가 (0.8.71-test48)

- `scripts/mbta-bridge.py` (`BRIDGE_VERSION = 5`): `run_cli`가 `os.path.expanduser`로 `~` 경로를 확장하도록 수정 (`~/MbtA` 같은 경로가 홈 폴더로 빠지던 문제 해결), `mbta-bridge.sh` 요구 버전을 5로 상향
- `MainScreen.kt` (`NewSessionDialog`): 브릿지(`REMOTE_CONTROL`)·Termux CLI 새 세션 생성 창에 `작업 폴더 (예: ~/MbtA)` 입력칸 추가 (기본값은 프로젝트 경로, 입력 시 세션별 `worktreePath`로 저장돼 `cwd`로 전달)

### 2026-12-03: 본문 file:// 마크다운 링크 표시 및 선택지 백틱·링크 문구 보존 (0.8.71-test47)

- 증상(실기기 확인 중 발견): 본문의 `[AI_DISPLAY.md](file:///...)` 링크가 원문 그대로 노출되고, 선택지 패널이 번호 목록을 추출할 때 백틱(`` `...` ``) 안 글자를 통째로 지워 `(, )`처럼 빈 문구가 만들어짐
- 수정:
  - `Markdown.kt`: 인라인 링크 정규식이 `https?://` 외에 `file://`도 인식하도록 확장 (`MarkdownTest` 검증 추가)
  - `QuickReplies.kt`: `inlineCodeRegex`와 마크다운 링크(`[이름](url)`)를 삭제 대신 안쪽 글자(`$1`)로 풀어 유지 (`QuestionKeyTest` 검증 추가)
  - `WORKLOG.md`: 앞으로 할 일을 무선 디버깅/폰 확인·수동 정리·정책 결정으로 재정리

### 2026-12-03: inline-flex 마침표 줄바꿈 및 Gemini 멈춤 안내 보강 (0.8.71-test46)

- `HeadlessWebBridge.kt` (`ROW_TEXT_JS`): `display: inline-flex`·`inline-grid`·`inline-table`·`ruby`를 블록으로 오판해 뒤따르는 마침표 등이 다음 줄로 떨어지던 문제 수정 (`reply-text.test.js` 20개 통과)
- `WebActivityBar.kt`·`SessionPane.kt`: 작업 수·이름·경과 시간 없이 중지 버튼만 남고 60초 이상 변화가 없으면(예: Gemini 스트림 멈춤) 멈춤 안내(`재시도`/`중지`)가 뜨도록 보강
- `.gitignore`: `__pycache__/`, `*.pyc` 추가

### 2026-12-03: 세션 전달 중첩 방지 및 브릿지 초기 세션 ID 즉시 저장 (0.8.71-test45)

- 증상(실기기 재현): Claude Code Remote → Antigravity 세션 전달 시 과거 인수인계 전문이 3중 중첩(약 4.8만 자)되어 전달됐고, 첫 전달 턴이 완료되기 전 중단되자 다음 메시지가 같은 MbtA 세션인데도 새 Antigravity 대화로 분리됨
- 원인:
  1. `HandoffRunner`/`HandoffText`가 이전 대화 복사본(`imp_`)과 기존 `[세션 인수인계 — ...]` 사용자 말풍선을 둘 다 다시 포함하고, 웹에서 다시 읽은 중첩 인수인계 머리말도 그대로 감쌈
  2. `scripts/mbta-bridge.py`가 `agy`/`claude`의 `conversation_id`/`session_id`를 프로세스 정상 종료(`returncode == 0`) 뒤에만 저장해, 첫 턴이 취소·오류로 끝나면 다음 메시지가 `--resume`하지 못함
- 수정:
  - `HandoffText.withoutRedundantHandoffs`·`unwrapNestedHandoff` 추가 및 `HandoffRunner` 적용, `HandoffRunnerTest`에 연쇄 전달·중첩 해제 시험 2개 추가
  - `scripts/mbta-bridge.py` (`BRIDGE_VERSION = 4`)가 `stream-json`의 `init`·`result` 이벤트에서 세션 ID를 즉시 저장하도록 수정, `mbta-bridge.sh` 요구 버전을 4로 올리고 `~/MbtA/scripts/mbta-bridge.py`를 우선 탐색하도록 정리
- 확인: `scripts/mbta-bridge.py` 문법·초기 `init` 이벤트 저장 단위 검증 통과, JS 시험 107개 통과. Kotlin 단위 시험 및 CI 빌드는 커밋·푸시 후 확인 필요, 로컬 브릿지 재시작(v4 반영)은 앱의 `브릿지 켜기` 또는 수동 재시작 필요

### 2026-12-02: 오류 화면이 앱을 다시 죽이던 것 (0.8.71-test44)

- 증상(사용자): test43 을 설치해도 안 열림. 다운로드 폴더에 같은 오류 기록이 10개 쌓임
- 원인: 내가 만든 오류 화면. 이전 버전이 남긴 기록이 앱 데이터에 남아 있으면 `onCreate` 가 앱 본체(웹 브리지)를 만들지 않고 오류 화면만 띄우는데, `onResume`·`onPause`·`onDestroy` 가 만들어지지 않은 `headlessWebBridge`(lateinit)를 써서 죽고, 그 오류가 다시 기록되어 반복됨. 그래서 test43 의 파일 카드 수정은 한 번도 실행되지 못했음
- 수정: 생명주기 함수가 브리지가 없을 때를 견딤. 이전 버전의 오류 기록은 새 버전에서 지움. 같은 기록을 다운로드 폴더에 한 번만 저장
- 교훈: 새 안전장치(오류 화면)를 폰 없이 넣어 오히려 열리지 않게 만들었음. 오류 화면 경로를 시험하지 않았음

### 2026-12-02: 앱이 열리지 않던 원인 (0.8.71-test43)

- 증상(사용자): 갑자기 앱이 열리지 않고 꺼짐. test42 의 오류 기록(`mbta-crash.txt`)이 원인을 남김: 화면을 다시 그리는 중 `ClassCastException: String cannot be cast to CompositionScopedCoroutineScopeCanceller` (`SessionPane`)
- 이름은 R8 으로 난독화돼 있어 빌드가 올리는 `mapping.txt`(`MbtA-mapping` 아티팩트)로 되돌려 읽음
- 원인: `FileRefCards` 가 `if (!exists) return@forEach` 로 건너뛴 뒤 `rememberCoroutineScope()` 를 호출. 기기 파일 카드는 `exists` 가 false → true 로 바뀌면서 기억 칸이 늘어 화면을 다시 그릴 때 깨짐. 숨김 폴더 이미지가 막혀 있어 전환이 없다가, test39 에서 agy 이미지(`file://`)를 허용하자 처음으로 일어남
- 수정: 카드마다 `FileRefCard` 함수로 나눠 그 안에서 `return`. `return@forEach` 가 SessionPane.kt 에 없도록 시험 추가
- 빌드가 `mapping.txt` 를 함께 올림

### 2026-12-02: 앱이 열리지 않을 때 원인을 남기는 기능 (0.8.71-test42)

- 증상(사용자): 갑자기 앱이 안 열림. 와이파이가 없어 폰 로그를 못 봄. 앱에는 오류를 남기는 코드가 없었음
- 추가: `util/CrashReport.kt` 가 죽을 때 원인을 파일에 남기고, 다음 시작에서 앱 화면 대신 기본 화면(`MainActivity.showCrashScreen`)에 보여주며 다운로드 폴더에 `mbta-crash.txt` 로 저장. `그래도 다시 시작` 으로 기록을 지우고 시작
- 원인을 고친 것은 아님. 이 기능은 확인되지 않았고, 앱이 JVM 오류로 죽을 때만 잡음(시스템이 강제 종료하거나 설치가 안 된 경우는 못 잡음)

### 2026-12-02: 선택지 창을 아래로, 키보드는 기타일 때만 (0.8.71-test41)

- 요청(사용자): 선택지는 아래에 뜨고 위의 대화를 볼 수 있게, 키보드는 접혀 있다가 기타를 고를 때만
- 가운데 대화상자를 입력창 위에 붙는 패널(최대 300dp)로 바꿈. 직접 입력 칸은 `✎ 기타` 를 고를 때만 열리고 그때 키보드가 올라옴. 질문이 뜰 때 키보드·포커스를 내림
- 화면 시험 없음(CI 컴파일·단위 테스트만)

### 2026-12-02: 세션 전달 때 이전 대화를 화면에 그대로 (0.8.71-test40)

- 요청(사용자): AI 에게는 대화 전문을 보내도, 내 대화창에는 이전 대화가 그대로 보이게
- 받는 세션에 이전 대화를 말풍선(같은 순서·글·말하는 사람)으로 복사(`imp_` id). AI 에게 가는 글은 그대로(전문 또는 요약 + 최근 원문). 복사본은 API 연결의 대화 기록에서 뺌. 전문이 담긴 전달 말풍선은 접어서 한 줄로 보이고 누르면 펼침
- 웹 대화를 다시 읽어 맞추는 코드는 마지막 내 글 기준이라 복사본에 영향 없다고 봤음(코드로만 확인, 폰 미확인)
- 한계: `스마트 압축` 에서도 요약 전의 전체 대화가 화면에 복사됨(AI 에게 가는 것과 다름)

### 2026-12-02: agy 이미지가 경로만 보임, mermaid (0.8.71-test39)

- 증상(사용자): 안티그래비티 브릿지에서 이미지를 줬는데 경로만 보이고 이미지가 안 보임, mermaid 도 안 됨
- 원인(실제 agy 로 재현): agy 는 이미지를 `~/.gemini/antigravity-cli/brain/<대화>/` 에 저장하고 답에 `[이름](file:///경로)` 로 알림. 브릿지의 내려받기 허용 규칙이 이름이 `.` 으로 시작하는 폴더를 통째로 막아 파일 확인이 실패 → 앱이 파일 카드를 숨기고 경로 글자만 남김. mermaid 는 코드 상자로만 그리던 것
- 수정: 브릿지가 agy 의 `brain` 폴더만 허용(사용자가 올린 파일과 생성 미디어만, 로그·기록·인증 토큰은 계속 막음, 시험·실제 확인). `file://` 링크 인식. mermaid 블록을 웹 창에서 mermaid.js(jsDelivr CDN)로 그림, 못 그리면 코드. 브릿지 버전 3
- 확인 못 함: 앱 화면(와이파이 없어 adb 불가), mermaid 가 앱에서 그려지는 것

### 2026-12-02: 대기열이 앱을 안 보면 안 나가던 것 (0.8.71-test38)

- 요청(사용자): 대기열은 앱을 안 보고 있어도 답이 오면 바로 보내야 함
- 원인 둘(코드): 답이 끝났을 때 `quickRepliesOf`(답 글 모양으로 질문·선택지를 추측)가 비어 있어야만 다음 글을 보냈음 → 답이 `…할까요?` 로 끝나면 영영 안 나감. 앱이 화면에 없으면 웹 확인 간격이 3초가 아니라 15초
- 수정: 글 모양 보류 삭제(웹 질문 카드가 실제로 있을 때만 보관). 대기열이 있는 웹 세션은 안 보고 있어도 3초 간격. 앞의 것은 시험으로 확인, 뒤의 것은 폰에서 미확인
- 남은 것: 대기열은 앱을 완전히 끄면 사라짐(저장하지 않음)

### 2026-12-02: 웹 작업 줄에 고정 문구·틀린 시간 (0.8.71-test37)

- 증상(사용자 캡처): 앱 줄에 `Clauding…` 이 항상 나옴(웹은 그런 문구를 항상 띄우지 않음), 시간이 웹은 `10분 3초`, 앱은 `349분 58초`. 요청은 웹의 진행 표시처럼 보이게 하라는 것이었지 고정 문구가 아니었음
- 원인: `Clauding…` 을 내가 박아 넣음. 작업 이름은 문서 전체의 마지막 실행 버튼, 시간은 마지막 busy 줄에서 따로 읽어 서로 다른 줄의 값이 섞임
- 수정: 고정 문구 삭제, 이름·시간을 busy 줄 하나에서만 읽음, 작업 줄이 없으면 `작업 중`. 이름 버튼이 줄 안에 있다는 것은 가정이고 실제 구조는 못 봄(와이파이 없어 adb 불가)

### 2026-12-02: agy 브릿지의 스킬·사용량 (0.8.71-test36)

- 증상(사용자): agy 브릿지에서 스킬이 안 뜨고 사용량도 안 뜸 (agy 에서 `/usage` 하면 다 보임)
- 스킬: 앱이 CLI 의 명령·스킬을 가져오는 곳은 웹 연결뿐이었음. 브릿지에 `/commands` 추가(agy 는 `/help`·`/skills` 출력, Claude Code 는 `~/.claude` 의 스킬·명령 파일) 하고 `/` 목록에 넣음
- 사용량: 브릿지는 값을 주고 있었음(`/quota?kind=agy` → 99%). 앱이 시작 때 한 번만 읽어 그때 브릿지가 꺼져 있으면 비어 있었음 → 보는 동안 60초마다 읽음. 실제 화면에서 안 뜬 이유는 확인 못 함
- 옛 브릿지: 켜져 있던 것은 `~/multi-agent` 의 11월 28일 복사본이었고, 앞서 만든 `브릿지 켜기` 는 응답만 있으면 그대로 뒀음 → `/health` 에 버전을 넣고, 낮으면 끄고 가장 최근에 고친 스크립트로 다시 켬 (이 폰에서 실제로 교체 확인)
- `scripts/__pycache__` 를 git 에서 지움

### 2026-12-02: 세션 탭 이름이 순서로 바뀌던 것 (0.8.71-test35)

- 증상(사용자): 세션 이름이 `세션 7` 인데 탭에는 `3`
- 원인: 이름이 `세션 N`·연결 이름·`기본 세션` 이면 저장된 이름 대신 만든 순서 번호(`creationNumbers`)로 다시 계산해 보였음. 가로 화면 목록은 연결 이름으로 보였음
- 수정: 탭·목록 모두 저장된 이름만 보임 (비었을 때만 `세션`). 계산 함수와 시험을 지움. 이미 저장된 이름은 그대로라 데이터 이전 없음

### 2026-12-02: agy 리모트와 브릿지 켜기 (0.8.71-test34)

- 요청: agy 도 Claude Code 처럼 폴더에서 리모트로 켜고, 브릿지는 Claude Code 도 되며 리모트처럼 세션을 이어가게
- 정정: 앞서 "agy 에는 리모트가 없다" 고 한 것은 틀렸음 (도움말을 잘라 봄). `agy --remote-control` 이 있고 `https://antigravity.google.com/r/<ID>-v2` 주소를 줌
- agy: 다시 켜면(`agy --resume <대화> --remote-control`) 같은 대화가 이어지지만 원격 주소는 새로 만들어짐. 주소와 대화·폴더의 연결은 `~/.gemini/antigravity-cli/log/cli-*.log` 에만 있음. `assets/mbta-agy.sh` (start·resume·alive) 를 이 폰의 실제 agy 로 확인(새 폴더 신뢰 자동, 켜짐 확인, 강제 종료 뒤 재실행에서 새 주소와 이전 대화 유지)
- 버그 수정: 새 세션의 `이 폰에서 실행` 이 Antigravity Remote 연결에서도 `claude remote-control` 을 켜던 것
- 브릿지: `assets/mbta-bridge.sh` 가 꺼져 있으면 켬(이 폰에서 실제로 확인, 한 번만 켜짐, Claude Code·agy 세션 목록 응답 확인). 앱은 `브릿지 꺼짐` 줄에서 켬. 대화 이어가기는 브릿지가 저장한 CLI 세션 ID 로 이미 됨
- 확인 못 함: 앱에서의 동작 (와이파이가 없어 adb 불가), antigravity 웹 화면 구조

### 2026-12-02: 앱을 직접 보며 ChatGPT·Claude 채팅 구조 확인 (0.8.71-test33)

- 가상 화면에서 새 Gemini·ChatGPT·Claude 채팅 세션에 짧은 글을 보내 확인. 보내기·답 받기는 셋 다 정상 (test32)
- 발견: ChatGPT 는 `data-message-author-role`·`.markdown`·`#prompt-textarea` 가 없어졌고(내 글 `data-user-message-bubble`, 답 `data-response-body`, 작업 중 `data-talvt-turn-state`, 중지 `중지`), Claude 채팅은 `.font-claude-response` 가 없어졌음(답 `assistant-message`, 생성 중 `data-is-streaming`, 중지 `응답 중지`). 다시 읽기가 ChatGPT 는 전부, Claude 채팅은 답을 못 읽던 상태
- 수정: `web-sites.js` 에 두 웹의 새 구조 규칙 추가, 새 구조 표시가 없으면 예전 규칙
- 확인 못 함: 앱을 껐다 켠 뒤 두 웹의 대화를 다시 읽는지(test33 설치 뒤 확인 필요)

### 2026-12-02: AI 웹별 규칙을 한 파일로 (0.8.71-test32)

- 요청: AI 마다 고유한 규칙으로 읽고 간격 같은 공통 규칙은 묶기, 단순하고 근본적으로
- `assets/web-sites.js` 에 웹별 대화 읽기·작업 중 판정·중지 버튼. 구조를 확인한 곳은 Claude Code·Gemini, 나머지는 예전 규칙 그대로 옮김
- Gemini 실기기 구조로 확인해 고친 것: 내 글이 낭독용 제목까지 두 번 읽히던 것(짧은 글은 앱 대화와 짝을 못 찾음), 다시 읽을 때 생각 과정이 섞일 수 있던 것
- 작업 중 판정을 하나로. 중지는 Claude Code·Gemini 에서 이름이 정확한 버튼. 앱이 시작하지 않은 작업도 생성 중에는 새로고침하지 않음

### 2026-12-02: 웹의 작업 중 상태를 앱에 표시 (0.8.71-test31)

- 요청: Claude 웹처럼 `Clauding`, `실행 중 작업 1개` 를 앱에도
- Claude Code 웹 구조(가상 화면, 실행 중인 이 대화에서 4번 읽음): `code-working-line` 의 `data-turn-working`, busy `TurnStatus`
- 웹의 상태를 보는 동안 1초마다 읽어 입력창 위에 표시. 앱이 보낸 요청이 아니어도 보임. 작업 중이면 `초째 멈춤` 을 띄우지 않음

### 2026-12-02: 앱 재시작을 작업 중단으로 보지 않음 (0.8.71-test30)

- 사용자 지적: 앱이 다시 시작해도 작업은 중단된 것이 아님
- test29 는 다시 읽었을 때 답이 없으면 중단으로 바꿨음. 아직 생성 중일 수 있어 웹·CLI 대화의 중단 판정을 없앰
- 남은 것: 다시 켠 뒤에는 중지 버튼 등 `보내는 중` 상태까지 되살리지는 않음

### 2026-12-02: 다시 읽기 전에 뜨던 빨간 경고 (0.8.71-test29)

- 증상(사용자): 앱을 다시 켜면 새로고침 전에 `응답 없음 …초` 같은 빨간 경고. 실제로는 다시 읽는 중이고 예전 글이 남은 것
- 원인(코드): 켜지는 순간 끝나지 않은 답을 중단 오류로 확정. `…초째 멈춤` 은 앱이 화면에 없던 시간도 셈
- 수정: 웹·CLI 대화는 `이전 답 확인 중` 으로 두고, 다시 읽었는데도 답이 없을 때만 중단 오류. 멈춤 시간은 화면에 돌아온 때부터 다시 셈. 사용자가 본 문구 자체는 재현하지 않음

### 2026-12-02: 글 모양으로 답을 지우던 규칙 제거 (0.8.71-test28)

- 같은 줄, 앞부분이 같은 문단, 시간 표시처럼 보이는 줄, `작업 중` 같은 줄을 지우던 규칙은 실제 답도 지움. 아이콘 글자와 낱자 한자 줄 제거만 남김
- 가상 화면에서 앱의 읽기 함수로 원본을 뽑아 비교: Claude Code 웹의 화면에 그려진 답(페이지 2곳, 각 2개), Gemini 답 8개에서 지운 규칙에 걸리는 줄 없음
- 확인 못 함: ChatGPT, Claude 일반 채팅, 받는 중인 답. 시험 중 사용자가 폰에서 앱을 열어 조작을 멈춤

### 2026-12-02: 권한 자동 승인이 추측만으로 승인하던 것 수정 (0.8.71-test27)

- 요청: 근본 대신 겉만 고친 것 찾아 해결
- 문제(코드 확인): 답 글 모양으로 권한 질문을 추측한 뒤, `run` 등이 글자 일부로 든 버튼도 누르고, 버튼이 없으면 `허용` 을 글로 보냄. 누르기 전에 승인됐다고 표시
- 수정: 웹에 이름이 정확히 같은 승인 버튼이 있을 때만 누르고, 눌렸을 때만 표시. 글은 보내지 않음. 버튼 선택은 JS 를 따로 실행해 확인, 폰 확인 전
- test26: 앱을 다시 설치한 뒤 띄운 질문에 답이 돌아옴 (앱에서 답했는지는 사용자 확인 필요)
- 남은 후보: `webview/WebTextCleaner.kt` (같은 줄·앞부분이 같은 문단·시간처럼 보이는 줄을 지워 실제 답도 지울 수 있음. 사이트별 화면 구조 확인 필요), `chat/QuickReplies.kt` 의 글 모양 권한·선택지 추측 (실제 승인 카드의 화면 구조 필요), CLI `프로세스 활성` 줄을 글에서 골라냄

### 2026-12-02: 질문 카드를 웹 대화의 상태로 다룸 (0.8.71-test26)

- 증상(사용자): 앱이 꺼졌다 켜지면 질문창이 안 뜨고, 보내려 하면 `웹에서 답하라` 며 막음
- 원인: 질문 카드를 보내는 요청에 딸린 것으로 처리. 보내는 동안만 읽고 답 글에 `<<ASK>>` 로 끼워 저장
- 수정: 세션별 상태 하나로 두고 보는 동안 1초 확인이 계속 읽음. 차단 안내, 새 글·중지·`×` 때의 자동 건너뛰기, 건너뛰기 확인창을 없앰. 질문 중의 글은 대기열에 보관
- 확인 못 함: 위 안내가 글이 전달된 뒤에 나온 경위

### 2026-12-01: 알림 줄 모양 통일, 설명 문구 줄임 (0.8.71-test25)

- test25 는 설치만 확인. 가상 화면에서 터치가 먹지 않아 새 모양은 보지 못함
- test23 방식으로 사용자의 약 25만 토큰 터미널 세션이 22:23 에 다시 켜져 `connected` 상태이고 그 뒤 답을 마친 것을 기록으로 확인
- 요청: UI 일관성, 불필요한 설명을 줄이고 배치와 짧은 표시로 알 수 있게
- 입력창 위 알림(연결 끊김·답변 멈춤·질문·권한)을 `NoticeBar` 한 모양으로(짧은 상태 + 오른쪽 버튼)
- 화면의 긴 안내 문구를 줄임. 전부 허용·재시도 중복·질문 닫힘·삭제·앱 설치 권한·Termux 외부 앱 허용의 경고는 짧게 남김. AI 에게 보내는 글은 그대로

### 2026-12-01: `재실행` 줄 위치와 로딩 표시 (0.8.71-test24)

- 요청: 다른 경고처럼 아래에 두고, 진행 문구 대신 버튼에 로딩 표시
- 입력창 위 `답변이 …초째 그대로예요` 자리에 같은 모양으로 옮김. 누르면 연결이 돌아올 때까지 버튼이 로딩 표시(그동안 2초마다 확인, 켜진 뒤 60초가 지나도 안 바뀌면 버튼 복귀). 실패 이유는 계속 보여줌

### 2026-12-01: 터미널에서 켠 리모트 세션도 `재실행` (0.8.71-test23)

- 증상(사용자 캡처): `재실행` 이 `Session … has no environment` 로 실패
- 원인: Termux 에서 `claude` 를 켜고 `/remote-control` 한 세션은 `claude remote-control` 서버 세션이 아니라 `--session-id` 로 열 수 없음. test22 는 서버 세션만 시험했음
- 수정: 기록의 `entrypoint` 가 `cli` 면 `script` 가상 터미널에서 `claude --resume <대화 ID> --remote-control`. 요약 선택창은 환경 변수로 끔. 다른 터미널에서 실행 중인 대화는 열지 않음. 보관(archived) 상태도 끊김으로 봄
- 실제 대화형 시험 세션으로 확인: 정상 종료(보관)·강제 종료 뒤에 같은 세션 주소로 다시 연결, 암호 단어를 답함, 실행 중이면 열지 않음
- test23 를 설치해 가상 화면에서 확인: `/exit` 10초 뒤 `재실행` 줄이 뜸, 누르면 Termux 에서 가상 터미널로 켜지고 줄이 사라짐, 앱에서 보낸 글에 이전 대화를 바탕으로 답함
- 확인 못 함: 큰 대화에서 선택창이 실제로 안 뜨는지, 사용자의 실패했던 세션, Termux 앱 자체를 종료한 상태

### 2026-12-01: 끊긴 Claude Code 리모트 세션 `재실행` (0.8.71-test22)

- 요청: 앱에서 작업하다 Termux 나 리모트가 꺼지면 `재실행` 버튼으로 같은 경로·대화를 이어서 작업
- 끊김 확인: 보이는 Claude Code 웹 세션만 10초마다 `/v1/sessions/{ID}` 의 `connection_status` 를 읽음
- 실행: `mbta-rc.sh --resume <ID>` 가 `~/.claude` 의 기록에서 작업 폴더·마지막 권한 모드를 찾아 `claude remote-control --session-id` 실행. 서버 없이 남은 작업 프로세스는 끔
- Termux 에서 실제 시험 세션으로 확인: 연결 중이면 새로 안 켬, 서버·작업 프로세스를 강제 종료한 뒤와 서버만 죽인 뒤에 같은 폴더·같은 로컬 대화 ID 로 다시 연결됨. 서버를 죽인 뒤 `connection_status` 가 약 2분 안에 `disconnected` 로 바뀜 (claude-code-remote 도구로 확인)
- test22 를 설치해 가상 화면에서 시험 세션으로 확인: 프로세스를 강제 종료하면 `재실행` 줄이 뜸(한 번 재서 75초), 누르면 Termux 에서 다시 켜지고 줄이 사라짐, 다시 연결한 세션이 끊기 전에 알려 준 암호 단어를 답함
- 확인 못 함: Termux 앱 자체를 종료한 상태, 같은 폴더에 다른 서버가 정상으로 켜진 경우, 정상 종료(Ctrl+C)한 서버의 세션, 오래(몇 시간 이상) 지난 세션

### 2026-12-01: 기록에서 읽은 답으로 앞 턴의 답도 바로잡음 (0.8.71-test21)

- 증상(사용자 캡처, 가상 화면에서 앱 직접 확인): `근본적으로 살펴서 고쳐` 의 답에 작업 알림 뒤에 이어진 답 세 개가 없음. 그 답은 test19 로 보내던 중 test20 설치로 앱이 다시 켜져, 앱에 저장된 앞부분은 화면에서 읽은 글이었음
- 원인: 합치기는 앱의 답이 읽은 답의 앞부분일 때만, 그리고 마지막 턴만 바꿈. 글 모양이 다르거나 그 뒤에 턴이 더 있으면 영영 반영되지 않음
- 기록에서 읽은 글(id `log_`)은 빠짐없는 원본으로 보고, 마지막 사용자 글부터 뒤로 사용자 글끼리 짝지어 답이 다르면 기록의 답으로 바꿈(짝이 안 맞는 곳에서 멈춤, 기록에 답이 없는 턴은 앱의 글 유지). 화면에서 읽은 글은 예전 규칙 그대로

### 2026-12-01: Claude Code 웹 대화를 화면 대신 기록 API 로 읽음 (0.8.71-test20)

- 증상(사용자 화면 캡처): 작업 알림 뒤에 이어진 답 "맞습니다. 폰에서 직접 재 봤습니다…"가 웹에는 있는데 앱에는 없음. 1초 확인은 돌고 있었음
- 원인: Claude Code 웹은 보이는 곳 근처의 줄(약 10개)만 화면에 그림. 도구 줄이 많은 답에서는 마지막 내 글이 그려지지 않아, 앱이 화면에서 읽은 답의 뒷부분을 앱 대화의 어디에 붙일지 찾지 못하고 버림. 보내는 중에 읽은 답도 같은 이유로 앞부분이 빠질 수 있음
- 웹이 대화를 받아 오는 `/v1/sessions/<세션>/events` 를 페이지 안에서 같은 로그인으로 부름(헤더 `anthropic-beta: ccr-byoc-2025-07-29`, `x-organization-uuid` 는 쿠키 `lastActiveOrg`). 사람이 보낸 글과 답의 글만 남기고(도구 실행·결과, 하위 작업, `isSynthetic`, 중단 표시 제외) 한 답은 하나로 합침. 지난번 뒤의 기록만 이어서 받음
- 1초 확인·새로고침은 이 기록을 먼저 쓰고, 못 읽으면 예전처럼 화면을 읽음. 보낸 답은 끝났을 때 마지막 내 글이 보낸 글이면 그 뒤의 답 전체를 최종 답으로 씀(8초 안에 못 읽으면 화면 글)
- 답에 도구 단계 이름(`Read measurement result` 등)은 더 이상 들어가지 않음. 웹 화면이 진행 중에 바꿔 보여 주는 글 대신 실제 답 글이 들어옴
- 폰의 실제 페이지에서 코드를 실행해, 앱에 빠졌던 답까지 18개 글(사용자 9)로 읽히는 것을 확인. 앱 설치 시험은 아님. 이미 앱에 저장된 예전 답(단계 이름 포함)은 글이 달라 자동으로 바뀌지 않을 수 있음

### 2026-12-01: Claude Code 웹 보내기 버튼 찾기, 전송 실패 진단 (0.8.71-test19)

- 전송 실패 안내(입력창에 글 19자가 남고 `보내기` 버튼이 30초 내내 비활성)를 조사. 폰 앱의 현재 세션 페이지에서 앱과 같은 방법으로 글을 넣어 보니 편집기에 들어가고 버튼은 활성(빈 입력에서도 활성). 따라서 그때는 웹이 그 세션의 전송을 막은 상태였던 것으로 보임. 실패한 세션 페이지는 이미 닫혀 있어 원인은 미확인
- 진단에 웹의 안내 문구(`role=alert`·`status`)를 덧붙여 다음 실패 때 막힌 이유를 볼 수 있게 함
- 도구 버튼 `백그라운드에서 실행: <명령 설명>` 은 설명에 send·run 이 들어가면 보내기 버튼으로 잡힐 수 있어 제외하고, 이름이 정확히 `보내기`·`Send` 인 버튼을 먼저 찾게 함. 폰 확인 전

### 2026-12-01: 진행 표시를 화면 구조로 제외, 배터리 최적화 표시 (0.8.71-test18)

- adb·CDP로 폰 앱의 Claude Code 웹 창을 직접 봄: 진행 중인 단계는 `data-cds="TurnStatus"` `data-state="busy"` 요소이고, 같은 글 두 줄은 반짝이 효과 복제본(`data-cds-shimmer-clone`), 시간은 그 안의 경과 시간 표시였음. 아래쪽 작업 줄(`code-working-line`)은 이미 빼고 있었음
- 진행 중인 `TurnStatus`, 반짝이 복제본, `TurnStatus` 안의 낭독 알림(`role=status`)을 읽지 않게 하고, test17의 글자 모양으로 지우던 코드는 삭제. 고친 코드를 폰의 실제 페이지에 넣어 진행 줄은 빈 글, 끝난 단계는 이름 한 번으로 읽히는 것을 확인 (앱 설치 시험은 아님)
- 설정의 배터리 최적화: 허용 창 직후에 상태를 읽던 것을 앱 화면으로 돌아올 때마다 다시 읽게 함. 폰 확인 전
- 같은 시각 폰에서 Claude Code 웹 전송 실패 안내(보내기 버튼 비활성, 59회 시도)가 한 번 나옴 (test19 항목 참고)
- test18 을 adb 로 설치함 (versionCode 145 확인)

### 2026-12-01: 보고 있는 세션을 1초마다 확인 (0.8.71-test17, 사용자 요청)

- 앱이 화면에 있을 때 보고 있는 세션(분할 화면은 두 창)을 앞의 확인이 끝나고 1초 뒤 다시 확인. 웹은 새로고침 없이 열린 화면을 읽고, 화면 글의 길이가 같으면 대화를 다시 읽지 않음. 보내는 중·웹 창 작업 중·오케스트레이션 세션은 제외. 창이 없으면 한 번 열어 읽음
- 쓰는 중인 답은 조금 늘어도 반영
- 같은 버전에 포함: Claude Code 웹의 진행 표시(`생각 중` 두 줄 + `11초`, 사용자 화면 캡처)가 답 본문에 섞이던 것을 제외. 웹 화면 구조는 보지 못해 글 모양이 정확히 같을 때만 지움
- 한계: 다른 기기에서 바뀐 내용이 새로고침 없이 웹 화면에 나타나는지는 사이트에 달려 있고 확인하지 못함. 새로고침은 앱 시작·30초 뒤 복귀·탭 누를 때만. 폰 확인 전

### 2026-12-01: 앱을 다시 켰을 때 대화가 갱신되지 않던 문제 (0.8.71-test16, 사용자 보고)

- 원인(코드 기준, 폰에서 재현하지 않음): 갱신이 탭을 눌렀을 때만 실행됨 / 웹은 최근 40개만 읽는데 읽은 수가 저장된 수보다 많아야 붙여서 긴 대화는 갱신 불가 / 중단 표시가 된 답은 개수가 같아 그대로 / 새로 연 화면은 다 뜨기 전에 읽을 수 있음
- 수정: 앱 시작·30초 넘게 나갔다 돌아올 때 보고 있는 세션을 다시 읽음. 개수 대신 마지막 사용자 글의 위치를 맞춰 반영(`chat/RemoteMerge.kt`, 위치를 못 찾으면 바꾸지 않음). 새로 연 화면은 두 번 같게 읽힐 때까지 대기. Claude 불러오기도 받을 때와 같은 방식으로 읽음
- 한계: 읽는 순간 웹이 아직 답하는 중이면 그때까지의 글만 반영되고, 다시 탭을 누르거나 돌아올 때 이어서 갱신. 마지막 내 글이 웹의 최근 40개 안에 없으면 바꾸지 않음

### 2026-12-01: 목록·인용·제목 안의 수식 (0.8.71-test15, 코드 검토에서 발견)

- test14 는 따로 한 줄인 수식이 목록 첫 내용·인용·제목에 있으면 `\[ \]` 글자로 보였음(추출 스크립트를 실행해 출력 확인). 이 위치에서는 문장 속 수식 `\( \)` 으로 넘기게 수정. 폰 확인 전

### 2026-12-01: 답변의 수식을 그림으로 표시 (0.8.71-test14, 사용자 요청)

- 추출: 웹의 `data-math` 또는 KaTeX `annotation` 에 LaTeX 원문이 있으면 `\(…\)`·`\[…\]` 로 넘기고, 없으면 test13 의 한 줄 글자. `data-math` 는 공개된 Gemini 용 스크립트가 읽는 속성이며 이 폰의 화면에서는 직접 확인하지 못함
- 표시: `ru.noties:jlatexmath-android:0.2.0` (`ui/MathText.kt`). 해석하지 못한 식은 원문을 글자로 보여줌. 복사하면 LaTeX 원문. 터미널(CLI) 출력은 바꾸지 않음
- 라이선스: 라이브러리는 GPLv2, 소스 머리말에 링크 예외 조항이 있음. R8 에서 라이브러리 클래스는 제외(`proguard-rules.pro`)
- 한글은 라이브러리 소스상 폰 글꼴로 그림. 실제 화면은 확인하지 못함
- 이미 저장된 메시지는 바뀌지 않음. Claude 일반 채팅의 대화 불러오기는 이전 방식 그대로

### 2026-12-01: Gemini 수식·링크 (0.8.71-test13, 사용자 보고)

- 증상: Gemini 답의 수식이 기호마다 줄이 바뀌고 두 번 나옴(화면 캡처), 링크가 잘 안 됨
- 원인(코드 기준): 수식은 낭독용 MathML 과 화면용 글자 조각을 `innerText` 등으로 둘 다 읽음. 목록·굵은 글씨가 없는 답과 대화 불러오기는 `innerText` 로 읽어 링크 주소가 빠짐
- 수정: 수식은 MathML 을 한 줄 유니코드로 변환(없으면 `data-math` 의 LaTeX 원문), 링크·수식이 있는 답과 표의 칸, 불러온 ChatGPT·Gemini 답을 구조대로 읽음
- JS 시험 81개 통과. 폰에서 2026-12-01 사용자 확인("된다"). 불러오기·ChatGPT 를 따로 확인했는지는 모름. 이미 저장된 메시지는 바뀌지 않음

### 2026-12-01: 세션 전달 화면을 탭으로 구분 (0.8.71-test12, 사용자 요청)

- 사용자 의견: 위의 열린 세션 목록이 아래 새 세션 목록보다 눈에 띄지 않아 사용법이 모호함. 설명 대신 배치로 보여줄 것
- `열린 세션` / `새 세션` 탭으로 나누고, 두 탭에 공통인 전달 방식은 아래에 고정. 설명 글 삭제
- 열린 세션도 눌러서 고른 뒤 `전달` 버튼 (이전에는 누르면 바로 전달). 열린 세션이 없으면 `새 세션` 탭으로 열림
- CI 빌드까지만 확인, 화면은 폰에서 미확인

### 2026-12-01: 세션 전달을 새 세션 만들기와 같은 방식으로 (0.8.71-test11, 사용자 요청)

- 전달 버튼이 새 세션 창을 그대로 엶: 일반·Orch 생성, 기존 세션 불러오기, 폰에서 실행이 같은 코드. 위에 전달 방식과 `열린 세션에 전달` 목록(같은 프로젝트)이 붙음
- 사용자 선택: **원래 세션은 그대로 남김**. 현재 세션의 AI를 바꾸고 대화를 비우던 방식과 AI 선택 목록은 삭제. 받는 세션의 기존 대화 뒤에 붙고, 응답 중이면 대기열에 들어감
- 요약하는 동안은 원래 세션에 머물고 전달할 때 받는 세션으로 이동 (그 사이 다른 세션으로 옮겼으면 그대로). 기존 세션 불러오기는 대화를 다 읽은 뒤 전달
- 새 세션을 만든 뒤 요약에 실패하거나 중지하면 빈 새 세션은 남음
- Kotlin 단위 시험은 CI, 화면은 폰에서 미확인

### 2026-12-01: 받은 답을 전달 실패로 알리던 문제 (0.8.71-test10)

- 폰에서 확인 (test9 로 받은 화면·진단 로그, 설치 버전은 따로 확인하지 않음): 앱에서 `~/testremote` 폰 세션이 만들어지고 답을 받음, 웹 화면에 `권한 무시` 표시
- 같은 시험에서 새 대화의 `ㅎㅇㅎㅇ` 는 웹이 답했는데 앱은 `NOT_DELIVERED`
- 원인: 전달 확인 때 영문·숫자·완성형 한글만 남겨 낱자 한글이 모두 지워짐 (다른 나라 글자·기호만 보낸 글도 같음). JS 시험으로 재현 후 수정. 폰 재확인 전

### 2026-12-01: 앱에서 권한·설정 안내 (0.8.71-test9, 사용자 요청)

- 요청은 앱이 권한까지 주는 것. 앱이 혼자 할 수 없음: 안드로이드 권한은 사용자가 허용 창에서 승인해야 하고, `allow-external-apps` 는 Termux 전용 저장소의 파일
- 구현: 허용하면 `생성` 을 다시 누르지 않고 이어서 진행, 거부하면 `앱 설정 열기`, 설정 때문에 실패하면 `설정 명령 복사하고 Termux 열기` (붙여넣고 Enter 는 사용자가 함)
- 설정 명령은 JS 시험으로 확인(두 번 실행해도 한 줄). 버튼 화면은 폰에서 미확인
- 이 폰은 2026-12-01 사용자 요청으로 `allow-external-apps = true` 를 켬

### 2026-12-01: 작업 폴더가 없으면 만들기 (0.8.71-test8, 사용자 요청)

- 새 빈 폴더에서는 실제 claude 가 `Workspace not trusted` 로 거부함. 사용자 선택: **앱이 새로 만든 폴더만 자동 신뢰** (`~/.claude.json`). 원래 있던 폴더의 신뢰 설정은 바꾸지 않고, 신뢰 전이면 승인 방법을 안내
- 기록 실패(설정 파일이 깨짐 등)면 덮어쓰지 않고 방금 만든 빈 폴더를 지움
- Termux 에서 실제 claude 로 확인: 새 폴더 생성 → 신뢰 기록 → 서버 주소 수신. 시험 서버·폴더·신뢰 기록은 삭제함
- test7 폰 시도: 앱의 요청이 Termux 까지 갔으나 `allow-external-apps` 가 꺼져 있어 거부됨. 설정 뒤 앱에서의 동작은 미확인

### 2026-12-01: 새 리모트 세션에서 폰 서버 자동 시작 (0.8.71-test7, 사용자 요청)

- Claude Code 웹 새 세션에 `이 폰에서 실행` 추가: 작업 폴더와 권한 모드를 고르면 Termux 에서 `claude remote-control` 서버를 확인·시작하고, 그 서버 주소로 새 세션을 만듦. 서버를 끄는 버튼은 없음
- 처음 한 번 필요: `~/.termux/termux.properties` 의 `allow-external-apps=true`, MbtA 의 Termux 명령 실행 권한
- 실제 claude 로 확인: 직접 켠 서버가 `폰-MbtA` 로 연결됨. **한 폴더에는 서버 하나만** 켜져 충돌을 바로 안내 (스크립트로 확인)
- 가짜 claude 로만 확인: 스크립트의 정상 시작·재사용. 앱 → Termux 실행, 서버 주소로 연 화면에서 폰 세션이 만들어지는지는 미확인

### 2026-12-01: 질문 카드 전체 재작성 (사용자 결정)

코드 점검에서 확인한 구조 문제:

- `removeCardLines` 가 답변 전체에서 선택지와 같은 줄·숫자만 있는 줄을 지움
- 답할 때 순번만 보내 같은 질문인지 확인하지 않음
- 단일·복수 선택을 읽지 않고 앱은 항상 복수 선택
- 선택 상태를 확인하지 않고 눌러 해제될 수 있음
- 카드를 해석 방법 5개로 추측하며 같은 코드가 읽기·답 전송에 두 벌, 실제 카드 해석 시험 없음
- 새 메시지·중지 때 남은 질문을 확인 없이 건너뜀
- 질문 감시는 `REMOTE_WEB` 응답 중에만 함. CLI 질문은 첫 질문만 선택창으로 표시

계획: ① 실제 카드 구조 확보(단일·복수·질문 2개) ② 해석 코드 하나로 통합 ③ 같은 질문인지 확인하고 원하는 선택 상태로 맞춤 ④ 단일 선택은 하나만 ⑤ 답변 줄 삭제 제거 ⑥ 건너뛰기 전에 확인

- 0.8.71-test6: ②~⑥ 구현. 읽기·답 전송이 같은 해석 코드를 씀, 사용자가 본 질문과 다르면 누르지 않음, 선택 상태를 맞춤, 단일 선택은 하나만, 답변 줄 삭제 처리 제거(웹에서 읽을 때 질문 카드 영역만 제외), 새 메시지·Keep going 전에 건너뛸지 확인, 남은 카드가 있으면 닫지 않고 보내지 않음. 작업 중지는 이전처럼 카드를 닫음
  - 2026-12-01 사용자 폰 확인: "잘되네" (시험 항목별 결과는 따로 받지 않음)
  - 실제 구조를 본 것은 **단일 선택 카드뿐**. 복수 선택 구분(radio 표시가 없으면 복수)과 `기타` 입력칸은 추정
  - 남은 것: CLI 질문의 첫 질문만 선택창 표시, 일반 Claude 채팅은 질문 감시 안 함
- 0.8.71-test5: ①용 진단판. 질문 카드가 뜨면 구조를 저장해 진단 로그에 붙임 (동작 수정 없음)

### 2026-12-01: 0.8.71-test4

- 중간에 한자 질문창이 뜨는 문제: 질문 카드를 읽을 때 아이콘 글꼴 글자·낱자 한자 줄을 거르지 않았고(일반 답변은 거름), 답을 누르는 중의 카드를 새 질문으로 읽었을 것으로 판단. 글자를 거르고, 답을 누르는 동안에는 카드를 읽지 않음
- 단일·복수 선택 구분을 위해 답할 때 선택지 화면 구조를 진단 로그에 남김

### 2026-12-01: 0.8.71-test3

- test2 진단 로그로 원인 확인: ① 복수 선택은 첫 선택 뒤 그 버튼의 이름을 읽을 수 없어, 다음 질문으로 넘어간 것으로 잘못 판단하고 중단 (test2 의 판정 방식 결함) ② `기타`는 글자 없는 `aria-label=기타` 버튼인데 다른 요소를 누름
- 수정: 처음 카드에 질문 글과 건너뛰기 버튼이 남았는지로 판단, `기타` 버튼을 aria-label 로 찾음, 선택+직접 입력은 선택지를 누른 뒤 입력칸에 글만 넣음
- `기타`를 누른 뒤 열리는 입력칸의 구조는 아직 못 봄. 폰 확인 아직

### 2026-12-01: 0.8.71-test2

- 웹 질문 카드 답 전송 (원인 미확인, 실제 화면 구조는 못 봄): 누를 때마다 카드를 다시 읽고, 카드가 넘어간 것을 확인해야 성공으로 알림. 실패하면 단계와 카드 구조를 진단 로그에 남김. 가짜 카드 시험 6개 추가
- 폰 확인 아직

### 2026-12-01: 0.8.71-test1

- 세션을 길게 눌러 끌어 순서 이동 (세로 상단 탭, 가로 왼쪽 목록). 순서는 저장됨
- 이름 없는 세션의 번호는 위치가 아니라 만든 순서로 표시해 옮겨도 따라감. 세션을 삭제하면 이전처럼 번호가 당겨짐
- 수정: 웹 질문 카드에 질문이 2개면 첫 답을 보낸 뒤 두 번째 질문창이 앱에 안 뜸. 코드에서 질문창을 메시지 단위로 숨기던 것을 확인하고, 질문 내용까지 구분하게 바꿈 (실제 웹 카드로는 미재현)
- CI 에서 JS 시험, Kotlin 단위 테스트, 릴리즈 APK 빌드 성공. 설치와 폰 확인은 아직 (와이파이가 없어 adb 연결 못 함)

### 2026-11-30 ~ 12-01: v0.8.70 ([#24](https://github.com/mbt030809-debug/multi-agent/pull/24))

- Keep going을 대기열 없이 바로 보냄. Claude Code 웹은 작업을 멈추지 않고 끼워넣음
- Claude 웹의 명령·스킬을 `/` 뒤에 입력한 이름으로 실시간 검색
- Gemini·Claude effort 선택. Gemini는 용도 이름 대신 모델 이름 표시
- 눈알 버튼은 지금 세션의 웹을 열고, 보고 있는 세션의 웹은 닫지 않음
- 답변의 제목·목록·표·굵은 글씨를 살려 표시
- 수정: Gemini 새 대화의 질문이 답처럼 보임, 웹 화면이 뜨기 전에 사진 첨부, 화면 분할 두 번째 창의 동작이 첫 번째 세션에 적용됨
- 내부 정리: 대화 실행·상태 저장 구조 분리, 단위 테스트 추가
- Gemini 모델 이름의 `()` 안쪽이 빠져 모델을 구분할 수 없던 문제: `4 Neon`·`4 Hydrogen` 표시로 해결 (2026-12-01 사용자 확인)
- 보류했던 답 잘림(이전 Gemini 답이 `PyTorch`만 남음)과 설치 링크가 앱에 안 뜨던 문제: 해결 (2026-12-01 사용자 확인)
- 폰에서 확인: Gemini 모델 이름·effort, Gemini 사진 첨부 1장, 스킬 검색, 눈알, Claude Code 웹 effort, Keep going 끼워넣기 1회

### 2026-11-29: v0.8.68 ~ v0.8.69

- v0.8.68 ([#20](https://github.com/mbt030809-debug/multi-agent/pull/20)): 메인이 지휘하고 서브 결과를 검토하는 방식으로 오케스트레이션 개편. 작업이 끝난 웹 창 닫기, ChatGPT·Claude 웹 답변 읽기 수정, 상태 마크 새 디자인, AI 요청 통로 통합, 자동 검사 추가
- v0.8.69 ([#21](https://github.com/mbt030809-debug/multi-agent/pull/21)~[#23](https://github.com/mbt030809-debug/multi-agent/pull/23)): 앱 아이콘 교체

### 2026-11-28: v0.8.47 무렵 ~ v0.8.67 ([#1](https://github.com/mbt030809-debug/multi-agent/pull/1)~[#19](https://github.com/mbt030809-debug/multi-agent/pull/19))

- 웹 세션 분리·동시 실행, 기존 세션 불러오기, 설정 화면 개편, 가로모드 사이드바
- 웹 질문 카드 연동, 모델·effort 전환, 사용 한도 표시, 대기열
- 오케스트레이션 웹 자동화, Gemini 전송 문제 수정, 백그라운드 실행 유지
- v0.8.67: API effort 전달, 중지·오류 처리 개선, 브리지 토큰 지원 (기본값에서는 강제하지 않음)

### 2026-11-27: v0.8.x 초기

- 로컬 브리지(Claude Code·Antigravity), 모델 선택, WebView 입력 수정, `main` 푸시 시 APK 릴리즈 자동 게시

버전별 상세 내용은 `git log`와 [GitHub 릴리즈](https://github.com/mbt030809-debug/multi-agent/releases)에 있습니다.
