package com.mbta.app.data

import com.mbta.app.model.orch2.OrchEvent
import com.mbta.app.model.orch2.OrchEventCodec
import com.mbta.app.model.orch2.OrchRequest
import com.mbta.app.model.orch2.ResourceTag
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** 작업별 실행 정보 (재개·이어받기·스코프/자원/역할 복원용). 런타임만 쓴다. "_main" 키는 메인 세션 */
@Serializable
data class TaskMeta(
    val cliSessionId: String = "",
    val requestId: String = "",
    val cwd: String = "",
    val scopeGlobs: List<String> = emptyList(),
    val sharedResources: Set<ResourceTag> = emptySet(),
    val role: String = "",
    /** 메인 기록 전용: 말풍선은 붙었지만 작업이 남아 아직 알리지 않은 메인의 답 */
    val pendingAnswer: String = "",
    /** 워커: 성공한 턴으로 CLI 대화에 전달한 inbox 줄 수. 재개 글은 이 뒤의 줄을 보냄 (실패한 턴의 줄은 다시 감) */
    val deliveredLines: Int = 0,
    /** 메인 기록 전용: 교체했으므로 다음 호출은 저장된 CLI 대화를 잊고 새로 시작 */
    val newConversation: Boolean = false,
    /** 워커: 작업 첫 실행 때 이미 있던 변경 파일 → 내용 해시. null 이면 기준 없음(git 저장소가 아니거나 조회 안 함) */
    val baseline: Map<String, String>? = null,
    /** 워커: 승인을 요청할 때 적은 단계 설명. 승인 실행기는 새 대화라 이 글로 무엇을 할지 안다 */
    val approvalNote: String = "",
    /** 메인 기록 전용: 아직 답을 보여 주지 않은 사용자 명령 장부 */
    val requests: List<OrchRequest> = emptyList(),
    /** 메인 기록 전용: 작업이 남아 보여 주지 않고 모아 둔 메인의 답 */
    val heldAnswers: List<String> = emptyList(),
    /** 메인 기록 전용: 마지막 사용자 메시지 번호 (앱을 다시 켜도 번호가 겹치지 않게) */
    val lastMsgId: Long = 0L,
    /** 메인 기록 전용: 아직 답을 보여 주지 않은 명령들에 메인과 워커가 쓴 토큰 */
    val roundInput: Long = 0L,
    val roundOutput: Long = 0L,
    /** 워커: 지금 턴을 보낸 시각 (앱을 다시 켜고 이어받아도 걸린 시간을 처음부터 세도록) */
    val startedAtMs: Long = 0L,
)

/**
 * 오케 v2 저장소. 파일마다 쓰는 주인은 런타임 하나다(워커는 자기 작업 폴더만 씀).
 * 인터페이스를 data 에 둬서 시험은 메모리 구현을, 앱은 [FileOrchStore] 를 쓴다.
 */
interface OrchStore {
    fun events(): List<OrchEvent>
    fun appendEvent(event: OrchEvent)
    fun inbox(taskId: String): List<String>
    fun appendInbox(taskId: String, text: String)
    fun meta(taskId: String): TaskMeta?
    fun writeMeta(taskId: String, meta: TaskMeta)
    fun memory(): String
    fun writeMemory(text: String)
    fun appendChat(line: String)
    fun recentChat(n: Int): List<String>
    /** 메인에게 아직 전해지지 않은 줄(호출 중이던 묶음 + 대기열). 앱이 꺼졌다 켜져도 사용자 글·작업 소식이 사라지지 않게 */
    fun pendingMain(): List<String> = emptyList()
    fun writePendingMain(lines: List<String>) {}
}

/** 앱 파일 영역의 폴더별 디렉터리 구현. 한 줄 한 기록(추가 전용)이 원칙 */
class FileOrchStore(private val dir: File) : OrchStore {
    private val eventFile = File(dir, "events.jsonl")
    private val chatFile = File(dir, "chat.jsonl")
    private val memoryFile = File(dir, "memory.md")
    private val pendingFile = File(dir, "pending_main.jsonl")
    private val inboxDir = File(dir, "inbox")
    private val taskDir = File(dir, "tasks")
    private val json = Json { ignoreUnknownKeys = true }

    init {
        inboxDir.mkdirs()
        taskDir.mkdirs()
    }

    private fun safe(id: String): String = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }

    override fun events(): List<OrchEvent> =
        if (!eventFile.exists()) emptyList() else eventFile.readLines().mapNotNull { OrchEventCodec.decode(it) }

    override fun appendEvent(event: OrchEvent) {
        eventFile.appendText(OrchEventCodec.encode(event) + "\n")
    }

    override fun inbox(taskId: String): List<String> {
        val f = File(inboxDir, safe(taskId) + ".jsonl")
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { runCatching { json.decodeFromString(String.serializer(), it) }.getOrNull() }
    }

    override fun appendInbox(taskId: String, text: String) {
        File(inboxDir, safe(taskId) + ".jsonl").appendText(json.encodeToString(String.serializer(), text) + "\n")
    }

    override fun meta(taskId: String): TaskMeta? {
        val f = File(taskDir, safe(taskId) + ".json")
        if (!f.exists()) return null
        return runCatching { json.decodeFromString(TaskMeta.serializer(), f.readText()) }.getOrNull()
    }

    override fun writeMeta(taskId: String, meta: TaskMeta) {
        File(taskDir, safe(taskId) + ".json").writeText(json.encodeToString(TaskMeta.serializer(), meta))
    }

    override fun memory(): String = if (memoryFile.exists()) memoryFile.readText() else ""

    override fun writeMemory(text: String) {
        memoryFile.writeText(text)
    }

    override fun appendChat(line: String) {
        chatFile.appendText(json.encodeToString(String.serializer(), line) + "\n")
    }

    override fun recentChat(n: Int): List<String> {
        if (!chatFile.exists()) return emptyList()
        return chatFile.readLines().mapNotNull { runCatching { json.decodeFromString(String.serializer(), it) }.getOrNull() }.takeLast(n)
    }

    override fun pendingMain(): List<String> {
        if (!pendingFile.exists()) return emptyList()
        return pendingFile.readLines().mapNotNull { runCatching { json.decodeFromString(String.serializer(), it) }.getOrNull() }
    }

    override fun writePendingMain(lines: List<String>) {
        if (lines.isEmpty()) {
            pendingFile.delete()
            return
        }
        val tmp = File(dir, "pending_main.tmp")
        tmp.writeText(lines.joinToString("") { json.encodeToString(String.serializer(), it) + "\n" })
        if (!tmp.renameTo(pendingFile)) {
            pendingFile.writeText(tmp.readText())
            tmp.delete()
        }
    }
}
