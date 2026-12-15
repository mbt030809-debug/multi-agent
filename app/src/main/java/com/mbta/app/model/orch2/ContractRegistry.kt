package com.mbta.app.model.orch2

import kotlinx.serialization.Serializable

/** 계약 ID별 CHANGE_REQUEST 판정 결과 */
enum class ContractChangeDecision {
    /** 1회차 변경 요청: Planner 자동 승인 후 영향 워커에 diff 전파 가능 */
    AUTO_APPROVE,
    /** 2회차 이상 변경 요청: 설계 미흡으로 즉시 사용자 확인(WAITING_USER) 에스컬레이션 */
    ESCALATE_USER,
    /** 등록되지 않은 계약 ID */
    UNKNOWN_CONTRACT,
}

/** 동결된 실행 가능 계약(타입·OpenAPI·스키마 파일)의 메타 상태 */
@Serializable
data class ContractRecord(
    val id: String,
    val hash: String,
    val version: Int = 1,
    val affectedTaskIds: Set<String> = emptySet(),
    val changeRequestCount: Int = 0,
)

/**
 * 계약 해시 고정 및 계약 ID별 변경 카운터를 관리하는 순수 레지스트리.
 * 카운터는 작업 전체가 아니라 계약 ID별로 독립 관리해 무관한 레인이 막히지 않게 한다.
 */
@Serializable
data class ContractRegistry(
    val contracts: Map<String, ContractRecord> = emptyMap(),
) {
    /** 계약을 새 해시로 동결(또는 갱신). 기존 계약이면 version + 1 */
    fun freeze(contractId: String, hash: String, affectedTaskIds: Set<String> = emptySet()): ContractRegistry {
        val prev = contracts[contractId]
        val next = if (prev == null) {
            ContractRecord(
                id = contractId,
                hash = hash,
                version = 1,
                affectedTaskIds = affectedTaskIds,
                changeRequestCount = 0,
            )
        } else {
            prev.copy(
                hash = hash,
                version = if (prev.hash == hash) prev.version else prev.version + 1,
                affectedTaskIds = prev.affectedTaskIds + affectedTaskIds,
            )
        }
        return copy(contracts = contracts + (contractId to next))
    }

    /** 계약 ID별 CHANGE_REQUEST 기록. 1회차 AUTO_APPROVE, 2회차 이상 ESCALATE_USER */
    fun requestChange(contractId: String): Pair<ContractRegistry, ContractChangeDecision> {
        val prev = contracts[contractId] ?: return this to ContractChangeDecision.UNKNOWN_CONTRACT
        val nextCount = prev.changeRequestCount + 1
        val updated = copy(contracts = contracts + (contractId to prev.copy(changeRequestCount = nextCount)))
        val decision = if (nextCount <= 1) ContractChangeDecision.AUTO_APPROVE else ContractChangeDecision.ESCALATE_USER
        return updated to decision
    }

    /** 기계 게이트용 계약 해시 일치 여부 검사 */
    fun isHashMatching(contractId: String, hash: String?): Boolean {
        val rec = contracts[contractId] ?: return false
        return hash != null && rec.hash == hash
    }

    /** 해당 계약 변경 시 재동기화가 필요한 워커 작업 ID 집합 */
    fun affectedTasks(contractId: String): Set<String> = contracts[contractId]?.affectedTaskIds ?: emptySet()
}
