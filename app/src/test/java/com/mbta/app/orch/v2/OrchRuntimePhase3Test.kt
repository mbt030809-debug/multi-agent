package com.mbta.app.orch.v2

import com.mbta.app.chat.v2.OrchV2Host
import com.mbta.app.data.OrchStore
import com.mbta.app.data.TaskMeta
import com.mbta.app.model.AgentSession
import com.mbta.app.model.orch2.MainAction
import com.mbta.app.model.orch2.OrchEvent
import com.mbta.app.model.orch2.OrchTrack
import com.mbta.app.model.orch2.ResourceTag
import com.mbta.app.model.orch2.TaskState
import com.mbta.app.model.orch2.parseMainReply
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class P3MemStore : OrchStore {
    val ev = Collections.synchronizedList(ArrayList<OrchEvent>())
    val inboxes = HashMap<String, MutableList<String>>()
    val metas = HashMap<String, TaskMeta>()
    val chat = Collections.synchronizedList(ArrayList<String>())
    var mem = ""
    override fun events(): List<OrchEvent> = synchronized(ev) { ev.toList() }
    override fun appendEvent(event: OrchEvent) { synchronized(ev) { ev.add(event) } }
    override fun inbox(taskId: String): List<String> = synchronized(inboxes) { inboxes[taskId]?.toList() ?: emptyList() }
    override fun appendInbox(taskId: String, text: String) { synchronized(inboxes) { inboxes.getOrPut(taskId) { ArrayList() }.add(text) } }
    override fun meta(taskId: String): TaskMeta? = synchronized(metas) { metas[taskId] }
    override fun writeMeta(taskId: String, meta: TaskMeta) { synchronized(metas) { metas[taskId] = meta } }
    override fun memory(): String = mem
    override fun writeMemory(text: String) { mem = text }
    override fun appendChat(line: String) { chat.add(line) }
    override fun recentChat(n: Int): List<String> = synchronized(chat) { chat.takeLast(n) }
}

private class P3FakeHost : OrchV2Host {
    override fun v2Allowed(): Boolean = true
    override fun session(folderSessionId: String): AgentSession? = null
    override fun appendUser(folderSessionId: String, text: String) {}
    override fun appendAssistant(folderSessionId: String, text: String) {}
    override fun notice(folderSessionId: String, text: String) {}
    override fun saveMainWebUrl(folderSessionId: String, url: String) {}
}

class OrchRuntimePhase3Test {
    private fun waitUntil(timeoutMs: Long = 5_000L, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("시간 초과")
            Thread.sleep(15)
        }
    }

    @Test
    fun parsesStartTaskOptionalPhase3FieldsAndWorkerChangeRequest() {
        val rawMain = """
            {
              "say": "배분합니다",
              "actions": [
                {
                  "action": "start_task",
                  "title": "브리지 API",
                  "src_msg_ids": [1],
                  "scope": ["scripts/mbta-bridge.py"],
                  "resources": ["PORT_8765"],
                  "contract_id": "wiki-api",
                  "contract_hash": "sha-123",
                  "estimated_files": 2
                }
              ]
            }
        """.trimIndent()
        val parsed = parseMainReply(rawMain)
        assertNotNull(parsed)
        val st = parsed!!.actions.first() as MainAction.StartTask
        assertEquals(listOf("scripts/mbta-bridge.py"), st.scopeGlobs)
        assertEquals(setOf(ResourceTag.PORT_8765), st.sharedResources)
        assertEquals("wiki-api", st.contractId)
        assertEquals("sha-123", st.contractHash)
        assertEquals(2, st.estimatedFiles)

        val rep = parseWorkerReport(
            """{"status":"done","summary":"필드 추가 필요","change_request":{"contract_id":"wiki-api","reason":"status 필드 추가"}}""",
        )
        assertNotNull(rep?.changeRequest)
        assertEquals("wiki-api", rep?.changeRequest?.contractId)
        assertEquals("status 필드 추가", rep?.changeRequest?.reason)
    }

    @Test
    fun serializesConflictingScopeWorkersViaLaneScheduler() = runBlocking {
        val store = P3MemStore()
        val gateFirst = CompletableDeferred<Unit>()
        val startedIds = Collections.synchronizedList(ArrayList<String>())
        val worker = object : OrchWorkerPort {
            override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult {
                startedIds.add(taskId)
                if (taskId == "t1") gateFirst.await()
                return TurnResult("""{"status":"done","summary":"ok $taskId"}""", null, 1L, 1L, "c-$taskId")
            }
        }
        val main = object : OrchMainPort {
            var calls = 0
            override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
                calls++
                return if (calls == 1) {
                    // t1, t2 는 같은 scope (app/ui/*) → 직렬화되어야 함. t3 는 독립 scope → t1과 동시 실행!
                    TurnResult(
                        """{"say":"배분","actions":[
                            {"action":"start_task","title":"UI1","src_msg_ids":[1],"scope":["app/ui/Settings.kt"]},
                            {"action":"start_task","title":"UI2","src_msg_ids":[1],"scope":["app/ui/*"]},
                            {"action":"start_task","title":"Docs","src_msg_ids":[1],"scope":["docs/README.md"]}
                        ]}""",
                        null, 1L, 1L, "m1",
                    )
                } else {
                    TurnResult("""{"say":"완료","actions":[]}""", null, 1L, 1L, "m1")
                }
            }
        }
        val sc = CoroutineScope(Dispatchers.Default)
        try {
            val rt = OrchRuntime(
                folderId = "f1",
                store = store,
                worker = worker,
                main = main,
                router = Router(object : RouterBackend {
                    override suspend fun complete(system: String, user: String) = """{"route":"main"}"""
                }),
                host = P3FakeHost(),
                scope = sc,
                workDirOf = { "/repo" },
                maxWorkers = 3,
            )
            rt.start()
            rt.onUserMessage("UI 2개랑 문서 고쳐줘")

            // t1이 멈춰 있는 동안 t3는 병렬로 실행·완료되지만, t2는 t1과 scope 충돌이라 아직 시작되면 안 됨
            waitUntil { "t1" in startedIds && "t3" in startedIds }
            Thread.sleep(80)
            assertTrue("t2는 t1과 scope 충돌이므로 t1 완료 전 실행되면 안 됨: $startedIds", "t2" !in startedIds)
            assertEquals(OrchTrack.FULL, rt.boardSnapshot().tasks["t1"]?.track)

            // t1 완료 해제 → t2가 이어서 실행·완료
            gateFirst.complete(Unit)
            waitUntil {
                val snap = rt.boardSnapshot().tasks
                snap["t1"]?.state == TaskState.DONE &&
                    snap["t2"]?.state == TaskState.DONE &&
                    snap["t3"]?.state == TaskState.DONE
            }
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun secondChangeRequestOnSameContractEscalatesOnlyThatTaskToWaitingUser() = runBlocking {
        val store = P3MemStore()
        var workerTurn = 0
        val worker = object : OrchWorkerPort {
            override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult {
                workerTurn++
                return TurnResult(
                    """{"status":"done","summary":"cr #$workerTurn","change_request":{"contract_id":"c-api","reason":"change $workerTurn"}}""",
                    null, 1L, 1L, "c1",
                )
            }
        }
        val main = object : OrchMainPort {
            var calls = 0
            override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
                calls++
                return when (calls) {
                    1 -> TurnResult(
                        """{"say":"시작","actions":[{"action":"start_task","title":"API","src_msg_ids":[1],"contract_id":"c-api","contract_hash":"h1"}]}""",
                        null, 1L, 1L, "m1",
                    )
                    2 -> TurnResult(
                        """{"say":"1회 승인 후 재지시","actions":[{"action":"send_to_task","task_id":"t1","text":"변경 승인됨 계속"}]}""",
                        null, 1L, 1L, "m1",
                    )
                    else -> TurnResult("""{"say":"사용자 확인 필요","actions":[]}""", null, 1L, 1L, "m1")
                }
            }
        }
        val sc = CoroutineScope(Dispatchers.Default)
        try {
            val rt = OrchRuntime(
                folderId = "f1",
                store = store,
                worker = worker,
                main = main,
                router = Router(object : RouterBackend {
                    override suspend fun complete(system: String, user: String) = """{"route":"main"}"""
                }),
                host = P3FakeHost(),
                scope = sc,
                workDirOf = { "/repo" },
            )
            rt.start()
            rt.onUserMessage("API 만들어줘")

            waitUntil { rt.boardSnapshot().tasks["t1"]?.state == TaskState.WAITING_USER }
            assertEquals(2, rt.boardSnapshot().contracts.contracts["c-api"]?.changeRequestCount)
        } finally {
            sc.cancel()
        }
    }
}
