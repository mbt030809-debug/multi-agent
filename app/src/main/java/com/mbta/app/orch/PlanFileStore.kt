package com.mbta.app.orch

import java.io.File

/** 작업 플랜의 독립 검증(평가 골드피쉬) 레벨 */
enum class VerifyLevel(val wire: String) {
    /** 문서·규칙·단순 텍스트 수정: 평가 디버깅 세션 생략 */
    NONE("none"),
    /** 코드 수정: 단위 테스트·diff 기준 독립 평가 */
    TEST("test"),
    /** UI·동작·실기기 변경: adb·가상화면·logcat 포함 디버깅 세션 평가 */
    ADB("adb");

    companion object {
        fun parse(raw: String?): VerifyLevel = when (raw?.trim()?.lowercase()) {
            "none", "skip", "doc" -> NONE
            "adb", "ui", "device" -> ADB
            else -> TEST
        }
    }
}

/** 엘리펀트(폴더 메인)가 저장하고 골드피쉬(새 서브 세션)가 읽는 작업 플랜 */
data class TaskPlan(
    val id: String,
    val title: String,
    val goal: String,
    val scope: String = "",
    val acceptance: String = "",
    val verify: VerifyLevel = VerifyLevel.TEST,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * 프로젝트 작업 폴더의 `.mbta/plans/<id>.md` 플랜 파일 저장소.
 * 기존 서브 세션의 오염된 대화 대신, 새 서브 세션(골드피쉬)이 이 파일만 읽고 실행하도록 단일 원천을 제공한다.
 */
object PlanFileStore {
    const val PLANS_REL_DIR = ".mbta/plans"

    fun sanitizeId(id: String): String =
        id.trim().replace(Regex("""[^A-Za-z0-9._-]"""), "_").take(64).ifBlank { "plan" }

    fun relativePath(planId: String): String = "$PLANS_REL_DIR/${sanitizeId(planId)}.md"

    fun planFile(workDir: String, planId: String): File = File(File(workDir, PLANS_REL_DIR), "${sanitizeId(planId)}.md")

    fun formatMarkdown(plan: TaskPlan): String = buildString {
        append("# 작업 플랜: ").append(plan.title.ifBlank { plan.id }).append('\n')
        append("- **plan_id**: `").append(sanitizeId(plan.id)).append("`\n")
        append("- **verify**: `").append(plan.verify.wire).append("`\n\n")
        append("## 목표\n").append(plan.goal.trim().ifBlank { "(지시 내용 참고)" }).append("\n\n")
        if (plan.scope.isNotBlank()) {
            append("## 범위\n").append(plan.scope.trim()).append("\n\n")
        }
        if (plan.acceptance.isNotBlank()) {
            append("## 완료 기준\n").append(plan.acceptance.trim()).append("\n\n")
        }
    }

    /** 플랜 파일을 생성/덮어쓰기. 작업 폴더가 로컬에 없으면 null 반환 */
    fun writePlan(workDir: String, plan: TaskPlan): File? {
        if (workDir.isBlank()) return null
        val root = File(workDir)
        if (!root.exists() || !root.isDirectory) return null
        return runCatching {
            val file = planFile(workDir, plan.id)
            file.parentFile?.mkdirs()
            file.writeText(formatMarkdown(plan))
            file
        }.getOrNull()
    }

    /** 구현 결과·평가 피드백을 플랜 파일 하단에 누적 기록(엘리펀트 장기 기억 유지) */
    fun appendSection(workDir: String, planId: String, heading: String, body: String): Boolean {
        if (workDir.isBlank() || body.isBlank()) return false
        val file = planFile(workDir, planId)
        if (!file.exists()) return false
        return runCatching {
            file.appendText("\n## ${heading.trim()}\n${body.trim()}\n")
            true
        }.getOrDefault(false)
    }

    /** 새 구현 서브 세션(골드피쉬)에게 전달할 플랜 파일 읽기 지시문 */
    fun formatWorkerDirective(planRelPath: String, task: String, verify: VerifyLevel): String = buildString {
        append("[작업 플랜 파일] ").append(planRelPath).append('\n')
        append("이전 대화에 의존하지 말고 위 플랜 파일과 아래 지시를 기준으로 깔끔하게 구현하세요.\n")
        append("검증 레벨: ").append(verify.wire).append('\n')
        append("\n[지시]\n").append(task.trim())
    }
}
