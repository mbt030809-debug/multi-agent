# adb 진단 · 자체 시험 (개발자용)

폰을 만지지 않고 adb 만으로 앱 상태를 읽고 시험하는 장치입니다. 앱의 본 기능과 분리돼 있고, 기본은 꺼짐입니다.

## 켜고 끄기
- 앱 설정 → **개발자 · adb 진단** 스위치. 바로 적용됩니다(앱 재시작 불필요).
- 꺼져 있으면 방송 수신기·사건 로그 버퍼·이벤트 수신이 만들어지지 않고(`AppEvents.sink` 가 비어 있어 본 코드의 알림 한 줄은 아무것도 하지 않음), 시계 보정도 0 으로 돌아갑니다.
- 끄는 순간 수신기는 해제되고 로그는 비워집니다.

## 구조 (분리 방식)
- 앱 쪽은 `com.mbta.app.debug` 패키지 하나. 본 코드에서 이 패키지를 부르는 곳은 `MainActivity` 의 `DebugHook.install(this)` 한 줄뿐(`tests/architecture/boundaries.test.js` 가 검사).
- 본 코드와 잇는 창구(모두 debug 를 import 하지 않음):
  - `util/AppEvents.kt` — `AppEvents.emit(종류) { 설명 }`. 받는 쪽이 없으면 설명 문구도 만들지 않고 아무것도 안 함. 예외는 삼킴.
  - `util/AppClock.kt` — 앱 시계. 오케의 `clock` 기본값. 진단이 켜졌을 때만 보정값이 0 이 아님.
  - `ui/AppProbe.kt` — MainScreen 이 읽기용 값(세션 목록·실행 상태·창)과 동작 몇 개(열기·보내기)를 내놓는 창구. 화면이 사라지면 뗌.
- 읽기 접근자를 위해 `SessionStatusBadge.kt` 의 `isSessionWorking`·`hasPendingQuestion` 을 `private` → `internal` 로만 바꿨습니다(화면이 쓰는 순수 함수를 덤프가 그대로 쓰기 위함).

## 명령 (adb 방송)
```
adb shell am broadcast -a com.mbta.app.debug.CMD -p com.termux --es cmd <명령> --es id <요청id> [--es a1 <인자>] [--es b64 <글의 base64>]
adb exec-out cat /sdcard/Android/data/com.termux/files/adbdiag/result.json
```
보통은 `scripts/adb_selftest.py` 가 대신 합니다(`dump`, `cmd <이름> ...`).

| 명령 | 하는 일 |
|---|---|
| `dump` | 상태 덤프 JSON (아래) |
| `log` / `log-clear` | 사건 로그(최근 500줄) 읽기 / 비우기 |
| `open-session <id앞4자+>` | 그 세션 화면을 엶 |
| `open-folder <폴더 경로 또는 그 폴더 세션 id앞4자>` | 그 폴더의 세션(보관 제외, `adbtest-main`·폴더 메인 우선)을 엶. 없으면 실패 |
| `open-sub <폴더메인 id앞4자+> [AI 이름·종류]` | 그 폴더에 지정한 AI 로 임시 서브(`adbtest-*`)를 만들어 엶(비우면 폴더 서브 기본 AI). `fixture-remove` 로 지워짐 |
| `send <id앞4자+> <글>` | 세션의 실제 연결로 글 전송(화면에서 보내는 것과 같은 `ChatRunner.send`). **실제 AI 에 보내짐** |
| `limit-inject <서브id> [문구]` | 그 서브의 흐름도 단계를 한도 초과 실패로 바꾸고 문구의 리셋 시각(기본 `resets 8:10am (UTC)`)으로 재개 예약. 실제 파서(`limitResumeAt`)·`FlowChart.finish/setResumeAt` 사용 |
| `clock-advance <ms>` / `clock-reset` | 앱 시계를 앞당김 / 되돌림 (재개 시각 도달 시험) |
| `tidy-run` | 낡은 실패·정지 기록 정리를 지금 실행(앱 시작 때 하는 것과 같은 함수) |
| `fixture-create` / `fixture-remove` / `fixture-working on|off` | 시험용 임시 폴더·세션(`adbtest-*`, 제목 `[ADB-TEST]`)을 만들고 지움 / 서브1 응답 중 표시 |

데이터를 지우거나 고치는 명령은 없습니다. `fixture-remove` 는 `adbtest-` 로 시작하는 임시 세션만 지웁니다. 시험 중에는 폰 목록에 `[ADB-TEST]` 세션이 잠깐 보입니다.

## 덤프 필드 (`schema` 1)
- `appVersion`, `nowMs`(보정 포함), `clockOffsetMs`, `foreground`
- `window`: `kind`(`session`|`folderMain`), `activeSessionId`(앞 8자), `activeFolderKey`
- `counts`: sending·activeJobs·queuedPrompts·unreadDone·compacting·deferredRounds·sessions, 그리고 `sendingIds`·`activeJobIds`·`unreadDoneIds`·`compactingSessions`
- `sessions[]`: id(8자)·title(24자)·isFolderMain·isOrchMain·subNo·folder·messages·lastKind·lastLen·lastHead(앞 6자+길이)·sending·`badge`(`SessionBadgeKind`, 화면과 같은 `sessionBadgeKind`)
- `folders[]`(폴더 메인마다): key·mainId·orch·`tabMark`(화면의 폴더 탭 마크와 같은 `folderGroupKinds`, 메인이 계획 중이면 메인 포함)·limitResumeAt·limitResumeTries·queuedPrompts·`flow`(단계 id·제목·화면 기준 status·autoRetried·after·tasks[session·status·runId·resumeAt])·deferredRounds
- 사건 로그 줄은 `<ms> <종류> <내용>`: `startup-window`·`window`·`tidy-restore`·`tidy-run`·`orch-run-start/end`·`sub-dispatch`·`sub-result`(상태·한도·실패분류·길이)·`flow`(단계 전이)·`round-deferred(-resume)`·`retry-steps`·`retry-queued`·`auto-retry`·`queue-drain`·`limit-main`·`limit-inject`·`limit-due`·`limit-resume`·`chat-send`·`reconcile`·`clock`·`fixture`

## 시나리오 실행
```
python3 scripts/adb_selftest.py              # 모두 (adb-connect 스킬로 연결)
python3 scripts/adb_selftest.py --only 2,3
python3 scripts/adb_selftest.py dump
python3 scripts/adb_selftest.py cmd log
python3 scripts/adb_selftest.py --device IP:포트
```
1 시작 창(시작 사건과 덤프 일치) · 2 서브 응답 중 탭 마크·흐름도 진행 · 3 한도 주입→예약→시계 앞당김→재개 시각 도달 · 4 낡은 실패 정리 · 5 크래시·ANR · 6 브리지(8765)·접근성(8766)·다른 Origin 거부. `--allow-screen` 은 현재 화면을 읽기만 하며(입력 주입 없음) 실행 전에 허락 확인(`yes`)을 받습니다. 진단이 꺼져 있으면 "꺼져 있음, 설정에서 켜세요" 를 알리고 끝납니다(종료코드 3). 실행기는 앱 설치·강제 종료·데이터 삭제를 하지 않습니다.

실행기의 비교 로직 시험: `python3 -m unittest discover -s tests/selftest`.

## 보안 설계와 선택 이유
후보: ① 켤 때 만든 임의 토큰을 앱 전용 폴더에 쓰고 adb 가 읽어 실음 ② 발신자가 shell uid 인지 확인 ③ 켜져 있을 때만 동적 등록 + 시스템 권한 요구.
- **선택: ③ + `android.permission.DUMP` 권한 요구.** 수신기를 `registerReceiver(..., "android.permission.DUMP", ...)` 로 등록하면 그 권한을 가진 발신자(shell, 곧 adb)만 방송을 보낼 수 있고, 일반 앱은 이 권한을 받을 수 없습니다. 토큰 파일 방식은 파일을 읽을 수 있는 다른 도구에도 열리고 관리할 비밀이 늘어서 쓰지 않았습니다. ②(`getSentFromUid`)는 보내는 쪽이 신원 공개를 켜야 값이 와서(기본 -1) 쓸 수 없습니다.
- 켜져 있는 동안만 등록되고, 끄면 해제됩니다.
- 결과는 이 앱 전용 외부 폴더(`Android/data/com.termux/files/adbdiag/`)에만 씁니다. 파일을 못 쓸 때만 logcat(`MbtADebug OUT n/m`)으로 조각을 냅니다.
- 출력 어디에도 토큰·키·쿠키·이메일을 넣지 않습니다(`DebugRedact`: 패턴 가림, 긴 암호 문자열 가림). 대화 글은 앞 6자와 길이, 제목은 24자까지. 사건 로그도 기록 전에 가립니다. 순수 함수라 Kotlin 단위 테스트(`DebugRedactTest`·`DebugDumpTest`·`DebugLogTest`)로 검사합니다.
- 브리지·접근성 서버의 Origin 검사는 HTTP 용이라 여기에는 해당하지 않으며, 같은 목적(다른 앱·웹페이지 차단)을 권한 요구로 이룹니다.

## 한계
- Kotlin 은 이 환경에서 컴파일하지 못했고 CI 에서만 확인됩니다. 실제 폰 동작은 설치 뒤 `adb_selftest.py` 로 확인해야 합니다.
- 시험용 세션에는 실제 AI 연결이 없어 시나리오 3 은 '재개 시각 도달 사건(limit-due)'까지만 봅니다. 실제 재전송 1회(`limit-resume`)는 실제 연결이 있는 세션에서 `limit-inject` 로 시험해야 하고 그때는 AI 에 요청이 나갑니다.
- 시나리오 1(시작 창)은 앱이 시작될 때의 사건을 쓰므로, 진단을 켠 뒤 앱이 다시 시작돼야 값이 있습니다(없으면 건너뜀).
- `Android/data` 읽기가 막힌 기기에서는 logcat 조각으로 대체됩니다(파일을 못 쓴 경우만 내므로, 막힌 경우는 결과를 못 읽을 수 있음 — 확인 필요).
- 진단을 켜 둔 동안 설정 파일 변경 리스너 하나는 앱이 계속 갖고 있습니다(끄고 켜는 것을 바로 알아채기 위함).
