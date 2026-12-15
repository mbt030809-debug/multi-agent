package com.mbta.app.model.orch2

import kotlinx.serialization.Serializable

/** 오케 v2 실행 트랙: 소형 단건(FAST) vs 병렬·계약·머지큐(FULL) */
@Serializable
enum class OrchTrack { FAST, FULL }

/**
 * Fast/Full 2-Track 기계 판정 입력.
 * 감으로 고르지 않고 예상 파일 수, 공유 계약 접촉, 워커 수, 스코프 겹침, 공유 자원 여부로 결정한다.
 */
@Serializable
data class TrackInput(
    val estimatedFiles: Int,
    val touchesSharedContract: Boolean = false,
    val workerCount: Int = 1,
    val hasOverlappingScope: Boolean = false,
    val usesSharedResource: Boolean = false,
)

/** 예상 변경 파일 2개 이하 + 계약 미접촉 + 단일 워커 + 스코프/공유자원 충돌 없음이면 FAST, 그 외 FULL */
fun decideTrack(input: TrackInput): OrchTrack =
    if (
        input.estimatedFiles in 0..2 &&
        !input.touchesSharedContract &&
        input.workerCount <= 1 &&
        !input.hasOverlappingScope &&
        !input.usesSharedResource
    ) OrchTrack.FAST else OrchTrack.FULL

/** Fast-Track 실행 중 공유 계약 변경이 드러나면 Full-Track으로 승격 */
fun shouldEscalateToFull(
    current: OrchTrack,
    touchedContract: Boolean,
    changeRequested: Boolean,
): Boolean = current == OrchTrack.FAST && (touchedContract || changeRequested)
