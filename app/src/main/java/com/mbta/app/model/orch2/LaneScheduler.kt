package com.mbta.app.model.orch2

import kotlinx.serialization.Serializable

/** 병렬 실행 시 같은 레인으로 직렬화해야 하는 공유 자원 태그 */
@Serializable
enum class ResourceTag {
    GRADLE_BUILD,
    PORT_8765,
    DB_MIGRATION,
    LOCKFILE,
    ADB_DEVICE,
}

/** 워커 1건의 수정 범위(scope)와 공유 자원 요구 명세 */
@Serializable
data class WorkSpec(
    val taskId: String,
    val scopeGlobs: List<String> = emptyList(),
    val sharedResources: Set<ResourceTag> = emptySet(),
)

/**
 * 파일 경계와 공유 자원을 함께 고려해 병렬 실행 가능한 작업을 고르는 순수 레인 스케줄러.
 * 병렬 상한 = min(독립 레인 수, maxWorkers), 빌드 자원(GRADLE_BUILD)은 buildSlots 로 별도 제한한다.
 */
object LaneScheduler {
    fun normalizePattern(raw: String): String =
        raw.trim().replace('\\', '/').trimStart('/').removePrefix("./")

    /** 두 scope 패턴(정확 경로, 폴더 접두사, `*` 와일드카드)이 서로 겹칠 수 있는지 판정 */
    fun patternsOverlap(rawA: String, rawB: String): Boolean {
        val a = normalizePattern(rawA)
        val b = normalizePattern(rawB)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b || a == "*" || b == "*" || a == "**" || b == "**") return true
        val prefixA = a.substringBefore('*').trimEnd('/')
        val prefixB = b.substringBefore('*').trimEnd('/')
        if (prefixA.isEmpty() || prefixB.isEmpty()) return true
        return prefixA == prefixB ||
            prefixA.startsWith("$prefixB/") ||
            prefixB.startsWith("$prefixA/")
    }

    fun scopesOverlap(a: List<String>, b: List<String>): Boolean =
        a.any { pa -> b.any { pb -> patternsOverlap(pa, pb) } }

    /** 파일 scope가 겹치거나 동일한 공유 자원을 요구하면 충돌(같은 레인 직렬화 대상) */
    fun conflicts(a: WorkSpec, b: WorkSpec): Boolean =
        scopesOverlap(a.scopeGlobs, b.scopeGlobs) ||
            a.sharedResources.any { it in b.sharedResources }

    /**
     * 현재 실행 중인 [running]과 충돌하지 않고 서로도 충돌하지 않는 최대 작업 ID 목록을 반환한다.
     */
    fun pickRunnable(
        queued: List<WorkSpec>,
        running: List<WorkSpec>,
        maxWorkers: Int = 4,
        buildSlots: Int = 2,
    ): List<String> {
        val remainingSlots = (maxWorkers - running.size).coerceAtLeast(0)
        if (remainingSlots == 0 || queued.isEmpty()) return emptyList()

        val active = running.toMutableList()
        var activeBuilds = running.count { ResourceTag.GRADLE_BUILD in it.sharedResources }
        val picked = mutableListOf<String>()

        for (cand in queued) {
            if (picked.size >= remainingSlots) break
            val needsBuild = ResourceTag.GRADLE_BUILD in cand.sharedResources
            if (needsBuild && activeBuilds >= buildSlots) continue
            if (active.any { conflicts(it, cand) }) continue

            picked += cand.taskId
            active += cand
            if (needsBuild) activeBuilds++
        }
        return picked
    }
}
