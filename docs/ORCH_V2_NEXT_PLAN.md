# MbtA 오케스트레이터 v2 차세대 확장 설계 & 구현 플랜 (`orch/v2`)

> **상태 (2026-12-17): Phase 1~5 구현·배포 완료** (test277~283). 이 문서는 설계 기록입니다. 현재 구조는 [ARCHITECTURE.md](ARCHITECTURE.md), 남은 일은 [WORKLOG.md](WORKLOG.md)를 봅니다.

> 작성일: 2026-12-16
> 기반: 기존 `docs/ORCH_V2.md` (이벤트 소싱 9상태 머신) + Antigravity × Claude 2라운드 아키텍처 토론 합의안

---

## 1. 현황 및 갭(Gap) 분석

현재 MbtA `orch/v2`는 이미 탄탄한 뼈대를 갖추고 있습니다.

| 구성 요소 | 현재 구현 (`model/orch2`, `orch/v2`, `chat/v2`) | 부족한 점 (실전 병렬 병목) |
| --- | --- | --- |
| 상태 머신 | 이벤트 소싱 9상태 (`QUEUED`~`CANCELLED`), `generation` 세대 격리, `MAX_ATTEMPTS = 2` | 작업 크기와 무관한 단일 흐름 (소형 과설계 vs 대형 계약 누락) |
| 계약 관리 | 메인 프롬프트 텍스트 전달 | **계약 드리프트**: 구현 중 필드/API 변경 필요 시 공식 경로(`CHANGE_REQUEST`)와 해시 검증 부재 |
| 병렬 스케줄링 | `MAX_WORKERS = 3` 슬롯 부여 | **공유 자원 충돌**: 파일 외 Gradle 캐시·포트·lockfile·마이그레이션 동시 실행 제어 없음 |
| 검증 게이트 | 워커 보고 텍스트 기반 | **기계 검사 부재**: `git diff --name-only` scope 이탈·계약 해시 일치 자동 검증 없음 |
| 병합/귀책 | 메인 세션 일괄 취합 | **실패 귀책 불명**: 다수 워커 결과 합친 뒤 깨졌을 때 원 워커 반려·직렬 rebase 머지 큐 없음 |

---

## 2. 아키텍처 계층 경계 규칙 준수 (`tests/architecture/boundaries.test.js`)

모든 확장은 기존 5개 경계 테스트를 **100% 통과**하도록 배치합니다.

| 패키지 | 허용 의존성 | 신규 배치 모듈 |
| --- | --- | --- |
| `model/orch2/` | **순수 Kotlin + `kotlinx.serialization`만** (`android.*`, `ui/chat/orch/data/network` 금지) | `TrackPolicy.kt`, `ContractRegistry.kt`, `LaneScheduler.kt`, `MergeQueueState.kt`, `OrchEvent.kt` 확장 |
| `orch/v2/` | `model/orch2`, `chat/v2`, `data/OrchStore`, `agent/AgentGateway` (`ui`, `FolderOrchestrator`, `ChatRunner` 금지) | `MechanicalGate.kt`, `SerialMergeRunner.kt`, `OrchRuntime.kt` 연동, `MainProtocol.kt` / `WorkerProtocol.kt` 확장 |
| `data/` | `model/orch2` 이벤트 직렬화 (`OrchStore.kt`) | 기존 JSONL 이벤트 로그 하위 호환 유지 |
| `scripts/mbta-bridge.py` | 로컬 Git worktree / diff / test 실행 보조 | `/git/worktree`, `/git/diff-names`, `/git/rebase-merge` (필요 시) |

---

## 3. 5대 핵심 컴포넌트 상세 설계

### 3.1 `TrackPolicy` — Fast / Full 2-Track 기계 판정 (`model/orch2/TrackPolicy.kt`)
감으로 분기하지 않고 **기계 기준**으로 자동 판정합니다.

```kotlin
enum class OrchTrack { FAST, FULL }

data class TrackInput(
    val estimatedFiles: Int,
    val touchesSharedContract: Boolean,
    val workerCount: Int,
    val hasOverlappingScope: Boolean,
    val usesSharedResource: Boolean,
)

fun decideTrack(input: TrackInput): OrchTrack =
    if (
        input.estimatedFiles <= 2 &&
        !input.touchesSharedContract &&
        input.workerCount <= 1 &&
        !input.hasOverlappingScope &&
        !input.usesSharedResource
    ) OrchTrack.FAST else OrchTrack.FULL
```

- **Fast-Track**: `QUEUED → RUNNING (단일 워커) → MechanicalGate(scope + test) → DONE` (`ContractRegistry`·`LaneScheduler`·`SerialMergeQueue` 생략).
- **자동 승격(Escalation)**: Fast-Track 실행 중 워커가 계약 파일 수정 시도 또는 `CHANGE_REQUEST`를 올리면 즉시 `TrackEscalated` 이벤트를 발행하고 Full-Track으로 승격합니다.

### 3.2 `ContractRegistry` — 계약 해시 고정 & ID별 변경 제한 (`model/orch2/ContractRegistry.kt`)
- 계약은 자연어 문장이 아니라 **실행·해시 가능한 산출물**(예: `.mbta/contracts/<contractId>.md` 또는 OpenAPI/타입 스키마 파일)로 두고 SHA-256 해시를 기록(`ContractFrozen(contractId, hash, affectedTaskIds)`).
- 워커는 계약 파일을 **읽기 전용**으로 취급하며, 변경이 필요하면 `ChangeRequest(contractId, taskId, reason, patch)`만 발행.
- **무한 루프 차단 규칙**:
  - 카운터는 작업 전체가 아니라 **`contractId`별**로 카운트.
  - 1회차 `CHANGE_REQUEST`: Planner 자동 승인 가능 → 새 해시 `v2` 고정 → `affectedTaskIds`에만 diff 주입 재실행.
  - 2회차 `CHANGE_REQUEST`: 즉시 해당 계약 레인만 `WAITING_USER` (설계 확인 요청). **무관한 다른 레인은 대기 없이 계속 실행**.

### 3.3 `LaneScheduler` — 파일 + 공유 자원 레인 배정 (`model/orch2/LaneScheduler.kt`)
- 각 `WorkOrder`는 `scopeGlobs: List<String>`(수정 허용 파일)과 `sharedResources: Set<ResourceTag>`를 선언:
  - `ResourceTag`: `GRADLE_BUILD`, `PORT_8765`, `DB_MIGRATION`, `LOCKFILE`, `ADB_DEVICE`
- **충돌 판정**:
  - `scopeGlobs`가 겹치거나 동일한 `ResourceTag`를 요구하는 작업들은 **같은 Lane**에 직렬 큐잉.
  - 서로 겹치지 않는 작업들만 서로 다른 Lane에서 병렬 실행.
- **병렬 상한**: `effectiveParallelism = min(independentLanes, maxWorkers, buildSlots)` (기본 `maxWorkers = 4`, Termux/로컬 빌드 시 `buildSlots = 2`).

### 3.4 `MechanicalGate` — 머지 전 3중 기계 검사 (`orch/v2/MechanicalGate.kt`)
워커가 `DONE`을 보고해도 아래 3가지를 기계적으로 모두 통과해야 머지 큐 진입 허용:
1. **Scope 무결성**: `git diff --name-only <base>..HEAD`의 모든 파일이 선언된 `scopeGlobs` 안에 포함될 것 (이탈 시 즉시 반려).
2. **계약 해시 일치**: 현재 `ContractRegistry`의 최신 `contractHash`와 워커 실행 시점 해시가 일치할 것 (불일치 시 최신 계약 diff 주입 후 재실행).
3. **Acceptance 테스트 통과**: 지정된 단위·아키텍처 테스트(`node --test`, `cargo test`, `gradle testDebugUnitTest` 등) exit code `0`.

### 3.5 `SerialMergeQueue` — 직렬 Rebase 머지 & 명확한 귀책 (`model/orch2/MergeQueueState.kt` + `orch/v2/SerialMergeRunner.kt`)
- Gate를 통과한 worktree 브랜치를 **1건씩 직렬로** `main` 위에 `git rebase` → 통합 검증 → fast-forward merge.
- **충돌 처리 규칙**:
  - 기계적 충돌(`Cargo.lock`, `package-lock.json`, 자동 생성 인덱스): 자동 재생성 후 재검증.
  - 의미 충돌(소스 코드 충돌) 또는 rebase 후 테스트 실패: Integrator가 직접 고치지 않고 **원 워커에게 충돌 diff/실패 로그와 함께 `RETRYING` 반려** (`MAX_ATTEMPTS = 2` 초과 시 `WAITING_USER` / `FAILED`).
- **비용·속도 최적화**:
  - 린트·단위 검증은 diff 단위 경량 모델/로컬 명령으로 실행.
  - 고비용 E2E/실기기 `adb` 검증은 머지 큐 통과 직전 **1회만** 실행.

---

## 4. 이벤트 스키마 확장 (`model/orch2/OrchEvent.kt`)

기존 이벤트 재생(`Replay.kt`)과 100% 하위 호환되도록 아래 6개 이벤트만 추가합니다.

| 이벤트 | 필드 | 상태/보드 반영 |
| --- | --- | --- |
| `TrackSelected` | `taskId`, `track: OrchTrack`, `reason` | 작업 트랙 기록 |
| `TrackEscalated` | `taskId`, `from`, `to`, `reason` | Fast → Full 승격 |
| `ContractFrozen` | `contractId`, `hash`, `affectedTasks` | 계약 레지스트리 등록/갱신 |
| `ContractChangeRequested` | `contractId`, `taskId`, `count` | `count == 1` 자동승인 대기 / `count >= 2` `WAITING_USER` |
| `GateEvaluated` | `taskId`, `scopeOk`, `contractOk`, `testsOk`, `detail` | 전원 참이면 `MergeQueue` 적재, 거짓이면 `RETRYING` |
| `MergeCompleted` | `taskId`, `commitSha`, `conflictKind` | 성공 시 `DONE`, 의미 충돌 시 원 워커 `RETRYING` |

---

## 5. 단계별 구현 플랜 (Phase 1 ~ Phase 5)

### Phase 1 — 순수 도메인 모델 & 단위 테스트 (`model/orch2/`)
- **작업**:
  1. `TrackPolicy.kt`, `ContractRegistry.kt`, `LaneScheduler.kt`, `MergeQueueState.kt` 작성.
  2. `OrchEvent.kt` / `Replay.kt`에 신규 6개 이벤트 추가 (기존 JSONL 스냅샷 역직렬화 호환 보장).
- **완료 기준**:
  - `node --test tests/architecture/boundaries.test.js` 18/18 통과.
  - `TrackPolicyTest`, `ContractRegistryTest`, `LaneSchedulerTest`, `MergeQueueReplayTest` 단위 테스트 100% 통과.

### Phase 2 — 브리지 Git Worktree · 기계 검사 지원 (`scripts/mbta-bridge.py`, `orch/v2/MechanicalGate.kt`)
- **작업**:
  1. `scripts/mbta-bridge.py`에 worktree 생성/diff 파일 목록 조회(`/git/diff-names`) 엔드포인트 추가 (읽기/격리 브랜치 전용, 파괴 명령 금지).
  2. `orch/v2/MechanicalGate.kt` 구현 (`scopeGlobs` 글롭 매칭 + `contractHash` 일치 + 테스트 실행기 포트 주입).
- **완료 기준**:
  - scope 밖 파일 1개라도 수정 시 Gate가 자동 반려하는 단위 테스트 통과.

### Phase 3 — `OrchRuntime.kt` 2-Track · 레인 스케줄러 · 계약 변경 연동 (`orch/v2/`)
- **작업**:
  1. `MainProtocol.kt`에 `track`, `contracts`, `sharedResources`, `scopeGlobs` JSON 스키마 추가 (미지정 필드는 기본값으로 하위 호환).
  2. `OrchRuntime.kt`의 `dispatch` 루프에 `decideTrack` + `LaneScheduler.pickRunnable()` + `ContractRegistry` 연동.
  3. `WorkerProtocol.kt`에 `CHANGE_REQUEST` 응답 블록 파싱 추가.
- **완료 기준**:
  - Fast-Track 단일 작업 시 계약/머지큐 생략 확인, Full-Track 공유 자원 충돌 작업 자동 직렬화 확인, 계약 2회 변경 시 해당 레인만 `WAITING_USER` 전환 확인 (가짜 `OrchWorkerPort` 통합 테스트).

### Phase 4 — `SerialMergeRunner` & 반려 루프 (`orch/v2/SerialMergeRunner.kt`)
- **작업**:
  1. Gate 통과 작업을 FIFO 큐로 1건씩 `rebase → 통합 테스트 → merge` 실행.
  2. 의미 충돌·테스트 실패 시 원 워커 세션에 로그 첨부 반려(`MAX_ATTEMPTS = 2` 초과 시 `WAITING_USER`).
- **완료 기준**:
  - 2개 병렬 워커 동시 완료 시 직렬 머지 및 2번째 워커 충돌 반려 시나리오 테스트 통과.

### Phase 5 — 실기기 검증 & UI 노출 (`debug/`, `ui/`)
- **작업**:
  1. `debug/DebugCommands.kt`의 `v2-status`에 현재 트랙(`FAST/FULL`), 활성 레인 수, 계약 해시, 머지 큐 길이 출력 추가.
  2. 실기기 `adb`에서 `v2-on`으로 소형(Fast-Track) 1건 + 중형 2병렬(Full-Track) 1건 실행 후 `adb logcat` 크래시 0건 확인.
- **완료 기준**:
  - 아키텍처 테스트 + Kotlin 단위 테스트 + 실기기 `v2-status` 검증 통과 후 릴리즈.
