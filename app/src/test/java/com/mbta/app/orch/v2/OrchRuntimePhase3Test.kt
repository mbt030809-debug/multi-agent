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
import kotlinx.coroutines.launch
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
    val notices = Collections.synchronizedList(ArrayList<String>())
    override fun v2Allowed(): Boolean = true
    override fun session(folderSessionId: String): AgentSession? = null
    override fun appendUser(folderSessionId: String, text: String) {}
    override fun appendAssistant(folderSessionId: String, text: String) {}
    override fun notice(folderSessionId: String, text: String) { notices.add(text) }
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

    @Test
    fun orchV2EngineAcceptsFolderMainWithoutHiddenFlagAndRespectsToggle() {
        var allowed = true
        val host = object : OrchV2Host {
            override fun v2Allowed(): Boolean = allowed
            override fun session(folderSessionId: String): AgentSession? = null
            override fun appendUser(folderSessionId: String, text: String) {}
            override fun appendAssistant(folderSessionId: String, text: String) {}
            override fun notice(folderSessionId: String, text: String) {}
            override fun saveMainWebUrl(folderSessionId: String, url: String) {}
        }
        val fakeWeb = object : com.mbta.app.agent.WebPort {
            override suspend fun ensureLoaded(key: String, url: String) {}
            override suspend fun readQuestion(key: String): String? = null
            override suspend fun switchSetting(isModel: Boolean, key: String, value: String): String = "{}"
            override suspend fun showsModel(key: String, model: String): Boolean? = null
            override suspend fun send(
                request: com.mbta.app.agent.AgentRequest,
                onChunk: (String) -> Unit,
            ): com.mbta.app.agent.AgentReply = com.mbta.app.agent.AgentReply(text = "", error = "unused")
            override fun currentUrl(key: String): String = ""
            override fun checkIntervalMs(key: String): Long = 1000L
        }
        val fakeDirect = object : com.mbta.app.agent.DirectPort {
            override suspend fun send(request: com.mbta.app.agent.AgentRequest): com.mbta.app.agent.AgentReply =
                com.mbta.app.agent.AgentReply(text = "", error = "unused")
            override suspend fun progress(sessionId: String): List<String> = emptyList()
        }
        val fakeGateway = com.mbta.app.agent.AgentGateway(fakeWeb, fakeDirect)
        val sc = CoroutineScope(Dispatchers.Default)
        try {
            val engine = OrchV2Engine(
                baseDir = java.io.File(System.getProperty("java.io.tmpdir"), "orch-v2-accept-test"),
                host = host,
                gateway = fakeGateway,
                scope = sc,
            )
            val folderMain = AgentSession(id = "fm1", title = "메인", isFolderMain = true, orchV2 = false)
            val regular = AgentSession(id = "s1", title = "일반", isFolderMain = false, orchV2 = true)

            assertTrue("숨겨진 v2-on 플래그 없이도 폴더 메인 수락", engine.accepts(folderMain))
            assertTrue("일반 세션은 v2 대상 아님", !engine.accepts(regular))
            assertEquals(null, engine.statusSummary("fm1"))
            assertEquals(null, engine.overallStatusSummary())

            allowed = false
            assertTrue("설정에서 끄면 v1 폴백을 위해 false", !engine.accepts(folderMain))
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun runtimeRunsMechanicalGateAndSerialMergeRunnerAndRetriesOnFailure() = runBlocking {
        val store = P3MemStore()
        var workerTurns = 0
        val receivedPrompts = Collections.synchronizedList(ArrayList<String>())
        val worker = object : OrchWorkerPort {
            override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult {
                workerTurns++
                receivedPrompts.add(prompt)
                return TurnResult("""{"status":"done","summary":"수정 완료 #$workerTurns"}""", null, 1L, 1L, "c1")
            }
        }
        val main = object : OrchMainPort {
            var calls = 0
            override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
                calls++
                return if (calls == 1) {
                    TurnResult(
                        """{"say":"시작","actions":[{"action":"start_task","title":"UI 정리","src_msg_ids":[1],"scope":["app/ui/*"]}]}""",
                        null, 1L, 1L, "m1",
                    )
                } else {
                    TurnResult("""{"say":"확인","actions":[]}""", null, 1L, 1L, "m1")
                }
            }
        }
        var diffCalls = 0
        val gate = MechanicalGate(
            diffPort = DiffNamesPort { _, _ ->
                diffCalls++
                // 1회차: scope 이탈 파일 포함 → 게이트 반려, 2회차: scope 안 파일만 → 통과
                if (diffCalls == 1) Result.success(listOf("app/data/Forbidden.kt"))
                else Result.success(listOf("app/ui/MainScreen.kt"))
            },
        )
        var mergeCalls = 0
        val mergeRunner = SerialMergeRunner(
            mergePort = object : MergePort {
                override suspend fun rebaseAndMerge(cwd: String, branch: String): MergePortResult {
                    mergeCalls++
                    return MergePortResult(commitSha = "sha-ok-$mergeCalls", conflictKind = com.mbta.app.model.orch2.MergeConflictKind.NONE, detail = "병합 성공")
                }
            },
        )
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
                workerRetryDelaysMs = longArrayOf(10L, 10L),
                mechanicalGate = gate,
                mergeRunner = mergeRunner,
            )
            rt.start()
            rt.onUserMessage("UI 정리해줘")

            waitUntil { rt.boardSnapshot().tasks["t1"]?.state == TaskState.DONE }
            assertEquals(2, diffCalls)
            assertEquals(1, mergeCalls)
            assertTrue("재시도 프롬프트에 게이트 반려 사유가 전달되어야 함", receivedPrompts.any { it.contains("[게이트 반려]") })
            assertEquals(0, rt.boardSnapshot().mergeQueue.size)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun runtimeRetriesWorkerWhenSerialMergeHitsSemanticConflict() = runBlocking {
        val store = P3MemStore()
        val receivedPrompts = Collections.synchronizedList(ArrayList<String>())
        val worker = object : OrchWorkerPort {
            override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult {
                receivedPrompts.add(prompt)
                return TurnResult("""{"status":"done","summary":"작업 끝"}""", null, 1L, 1L, "c1")
            }
        }
        val main = object : OrchMainPort {
            var calls = 0
            override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
                calls++
                return if (calls == 1) {
                    TurnResult(
                        """{"say":"시작","actions":[{"action":"start_task","title":"병합 시험","src_msg_ids":[1],"scope":["app/ui/*"]}]}""",
                        null, 1L, 1L, "m1",
                    )
                } else {
                    TurnResult("""{"say":"완료","actions":[]}""", null, 1L, 1L, "m1")
                }
            }
        }
        val gate = MechanicalGate(diffPort = DiffNamesPort { _, _ -> Result.success(listOf("app/ui/A.kt")) })
        var mergeCalls = 0
        val mergeRunner = SerialMergeRunner(
            mergePort = object : MergePort {
                override suspend fun rebaseAndMerge(cwd: String, branch: String): MergePortResult {
                    mergeCalls++
                    return if (mergeCalls == 1) {
                        MergePortResult(conflictKind = com.mbta.app.model.orch2.MergeConflictKind.SEMANTIC, detail = "의미 충돌 발생")
                    } else {
                        MergePortResult(commitSha = "sha-clean", conflictKind = com.mbta.app.model.orch2.MergeConflictKind.NONE, detail = "병합 완료")
                    }
                }
            },
        )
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
                workerRetryDelaysMs = longArrayOf(10L, 10L),
                mechanicalGate = gate,
                mergeRunner = mergeRunner,
            )
            rt.start()
            rt.onUserMessage("병합 시험해줘")

            waitUntil { rt.boardSnapshot().tasks["t1"]?.state == TaskState.DONE }
            assertEquals(2, mergeCalls)
            assertTrue("재시도 프롬프트에 머지 반려 사유가 전달되어야 함", receivedPrompts.any { it.contains("[머지 반려]") })
            val uiSnap = rt.uiBoardSnapshot()
            assertEquals(1, uiSnap.lanes.size)
            assertEquals("DONE", uiSnap.lanes.first().stateName)
            assertTrue(uiSnap.mergeQueueTaskIds.isEmpty())
            assertEquals(null, uiSnap.activeMergeTaskId)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun parseErrorsRejectsBatchAndRetriesMainWithoutRunningValidActions() = runBlocking {
        val store = P3MemStore()
        val said = Collections.synchronizedList(ArrayList<String>())
        val host = object : OrchV2Host {
            override fun v2Allowed(): Boolean = true
            override fun session(folderSessionId: String): AgentSession? = null
            override fun appendUser(folderSessionId: String, text: String) {}
            override fun appendAssistant(folderSessionId: String, text: String) { said.add(text) }
            override fun notice(folderSessionId: String, text: String) {}
            override fun saveMainWebUrl(folderSessionId: String, url: String) {}
        }
        val worker = object : OrchWorkerPort {
            override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult =
                TurnResult("""{"status":"done","summary":"ok"}""", null, 1L, 1L, "c1")
        }
        val main = object : OrchMainPort {
            var calls = 0
            override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
                calls++
                return when (calls) {
                    1 -> TurnResult(
                        """{"say":"잘못된 말","actions":[{"action":"unknown_op"},{"action":"start_task","title":"정상 작업","src_msg_ids":[1]}]}""",
                        null, 1L, 1L, "m1",
                    )
                    2 -> {
                        assertTrue("거부 알림으로 재호출되어야 함", prompt.contains("[액션 거부]"))
                        TurnResult(
                            """{"say":"수정된 말","actions":[{"action":"start_task","title":"정상 작업","src_msg_ids":[1]}]}""",
                            null, 1L, 1L, "m1",
                        )
                    }
                    else -> TurnResult("""{"say":"완료","actions":[]}""", null, 1L, 1L, "m1")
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
                host = host,
                scope = sc,
                workDirOf = { "/repo" },
            )
            rt.start()
            rt.onUserMessage("작업 하나 해줘")
            waitUntil { rt.boardSnapshot().tasks["t1"]?.state == TaskState.DONE }
            assertTrue("parseErrors 가 있던 1차 응답의 say 는 출력되면 안 됨", "잘못된 말" !in said)
            assertTrue("재시도 성공한 2차 응답의 say 가 출력되어야 함", "수정된 말" in said)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun restoresWorkSpecsAndTaskRolesFromTaskMetaAfterRestart() = runBlocking {
        val store = P3MemStore()
        // t1(RUNNING)과 t2(QUEUED)가 같은 scope 를 가지도록 이벤트와 메타를 미리 기록해 재시작 시뮬레이션
        store.appendEvent(com.mbta.app.model.orch2.Start(1L, "t1", "작업1"))
        store.appendEvent(com.mbta.app.model.orch2.InboxAppended(2L, "t1"))
        store.appendInbox("t1", "요청1")
        store.appendEvent(com.mbta.app.model.orch2.SlotGranted(3L, "t1"))
        store.writeMeta("t1", TaskMeta(cwd = "/repo", scopeGlobs = listOf("app/ui/*"), role = "impl"))

        store.appendEvent(com.mbta.app.model.orch2.Start(4L, "t2", "작업2"))
        store.appendEvent(com.mbta.app.model.orch2.InboxAppended(5L, "t2"))
        store.appendInbox("t2", "요청2")
        store.writeMeta("t2", TaskMeta(cwd = "/repo", scopeGlobs = listOf("app/ui/Settings.kt"), role = "verify"))

        val gateT1 = CompletableDeferred<Unit>()
        val startedIds = Collections.synchronizedList(ArrayList<String>())
        val seenRoles = Collections.synchronizedMap(HashMap<String, String>())
        val worker = object : OrchWorkerPort {
            override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult =
                TurnResult("""{"status":"done","summary":"ok"}""", null, 1L, 1L, "c-$taskId")

            override suspend fun turnWithContext(
                taskId: String,
                prompt: String,
                meta: TaskMeta,
                reattach: Boolean,
                trackName: String,
                role: String,
            ): TurnResult {
                startedIds.add(taskId)
                seenRoles[taskId] = role
                if (taskId == "t1") gateT1.await()
                return TurnResult("""{"status":"done","summary":"ok $taskId"}""", null, 1L, 1L, "c-$taskId")
            }
        }
        val sc = CoroutineScope(Dispatchers.Default)
        try {
            val rt = OrchRuntime(
                folderId = "f1",
                store = store,
                worker = worker,
                main = object : OrchMainPort {
                    override suspend fun turn(prompt: String, cliSessionId: String) =
                        TurnResult("""{"say":"","actions":[]}""", null, 1L, 1L, "m1")
                },
                router = Router(object : RouterBackend {
                    override suspend fun complete(system: String, user: String) = """{"route":"main"}"""
                }),
                host = P3FakeHost(),
                scope = sc,
                workDirOf = { "/repo" },
                maxWorkers = 3,
            )
            rt.start()
            waitUntil { "t1" in startedIds }
            Thread.sleep(80)
            assertTrue("재시작 후에도 복원된 scope 충돌로 t2는 t1 완료 전 시작되면 안 됨: $startedIds", "t2" !in startedIds)
            assertEquals("impl", seenRoles["t1"])

            gateT1.complete(Unit)
            waitUntil { rt.boardSnapshot().tasks["t2"]?.state == TaskState.DONE }
            assertEquals("verify", seenRoles["t2"])
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun gatePassRechecksUnreadInboxBeforeEnteringMerge() = runBlocking {
        val store = P3MemStore()
        val gateEntered = CompletableDeferred<Unit>()
        val gateRelease = CompletableDeferred<Unit>()
        var workerTurns = 0
        var mergeCalls = 0
        val worker = object : OrchWorkerPort {
            override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult {
                workerTurns++
                return TurnResult("""{"status":"done","summary":"turn #$workerTurns"}""", null, 1L, 1L, "c1")
            }
        }
        val main = object : OrchMainPort {
            var calls = 0
            override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
                calls++
                return if (calls == 1) {
                    TurnResult(
                        """{"say":"시작","actions":[{"action":"start_task","title":"게이트중 메시지","src_msg_ids":[1],"scope":["app/ui/*"]}]}""",
                        null, 1L, 1L, "m1",
                    )
                } else {
                    TurnResult("""{"say":"확인","actions":[]}""", null, 1L, 1L, "m1")
                }
            }
        }
        val gate = MechanicalGate(
            diffPort = DiffNamesPort { _, _ ->
                if (workerTurns == 1) {
                    gateEntered.complete(Unit)
                    gateRelease.await()
                }
                Result.success(listOf("app/ui/A.kt"))
            },
        )
        val mergeRunner = SerialMergeRunner(
            mergePort = object : MergePort {
                override suspend fun rebaseAndMerge(cwd: String, branch: String): MergePortResult {
                    mergeCalls++
                    return MergePortResult(commitSha = "sha-$mergeCalls", conflictKind = com.mbta.app.model.orch2.MergeConflictKind.NONE)
                }
            },
        )
        val sc = CoroutineScope(Dispatchers.Default)
        try {
            val rt = OrchRuntime(
                folderId = "f1",
                store = store,
                worker = worker,
                main = main,
                router = Router(object : RouterBackend {
                    override suspend fun complete(system: String, user: String) = """{"route":"follow","task_id":"t1","conf":0.95}"""
                }),
                host = P3FakeHost(),
                scope = sc,
                workDirOf = { "/repo" },
                mechanicalGate = gate,
                mergeRunner = mergeRunner,
            )
            rt.start()
            rt.onUserMessage("UI 고쳐줘")
            gateEntered.await()
            // 게이트 실행 도중 후속 메시지 도착 → unread > 0 (/t1 명시 명령으로 즉시 t1 inbox 추가)
            rt.onUserMessage("/t1 색상도 바꿔줘")
            gateRelease.complete(Unit)

            waitUntil { rt.boardSnapshot().tasks["t1"]?.state == TaskState.DONE }
            assertEquals("1차 게이트 통과 후 unread>0 이므로 재실행돼 총 2턴 돌아야 함", 2, workerTurns)
            assertEquals("2차 완료 때만 머지에 진입해야 함", 1, mergeCalls)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun drainMergeQueueExposesActiveMergeTaskIdAndUserCancelUnblocksQueuedTask() = runBlocking {
        val store = P3MemStore()
        val mergeEntered = CompletableDeferred<Unit>()
        val mergeRelease = CompletableDeferred<Unit>()
        val gateT1 = CompletableDeferred<Unit>()
        val startedIds = Collections.synchronizedList(ArrayList<String>())
        val worker = object : OrchWorkerPort {
            override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult {
                startedIds.add(taskId)
                if (taskId == "t1") gateT1.await()
                return TurnResult("""{"status":"done","summary":"ok $taskId"}""", null, 1L, 1L, "c-$taskId")
            }
        }
        val main = object : OrchMainPort {
            var calls = 0
            override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
                calls++
                return if (calls == 1) {
                    TurnResult(
                        """{"say":"시작","actions":[
                            {"action":"start_task","title":"충돌1","src_msg_ids":[1],"scope":["app/ui/*"]},
                            {"action":"start_task","title":"충돌2","src_msg_ids":[1],"scope":["app/ui/*"]}
                        ]}""",
                        null, 1L, 1L, "m1",
                    )
                } else {
                    TurnResult("""{"say":"끝","actions":[]}""", null, 1L, 1L, "m1")
                }
            }
        }
        val gate = MechanicalGate(diffPort = DiffNamesPort { _, _ -> Result.success(listOf("app/ui/A.kt")) })
        val mergeRunner = SerialMergeRunner(
            mergePort = object : MergePort {
                override suspend fun rebaseAndMerge(cwd: String, branch: String): MergePortResult {
                    mergeEntered.complete(Unit)
                    mergeRelease.await()
                    return MergePortResult(commitSha = "sha-ok", conflictKind = com.mbta.app.model.orch2.MergeConflictKind.NONE)
                }
            },
        )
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
                mechanicalGate = gate,
                mergeRunner = mergeRunner,
            )
            rt.start()
            rt.onUserMessage("UI 두 개 해줘")
            waitUntil { "t1" in startedIds }
            // t1 을 사용자가 취소 → workSpecs 정리 + startWorkers() 호출로 t2 가 실행되어야 함
            rt.userCancelTask("t1")
            gateT1.complete(Unit)

            mergeEntered.await()
            val duringMerge = rt.uiBoardSnapshot()
            assertEquals("머지 진행 중 activeMergeTaskId 가 노출되어야 함", "t2", duringMerge.activeMergeTaskId)
            assertTrue(duringMerge.lanes.first { it.id == "t2" }.isMerging)

            mergeRelease.complete(Unit)
            waitUntil { rt.boardSnapshot().tasks["t2"]?.state == TaskState.DONE }
            assertEquals(null, rt.uiBoardSnapshot().activeMergeTaskId)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun uiBoardSnapshotReflectsMainBusyAndPhaseDuringMainBridgeCall() = runBlocking {
        val store = P3MemStore()
        val mainEntered = CompletableDeferred<Unit>()
        val mainRelease = CompletableDeferred<Unit>()
        val stateChanges = java.util.concurrent.atomic.AtomicInteger(0)
        val host = object : OrchV2Host {
            override fun v2Allowed(): Boolean = true
            override fun session(folderSessionId: String): AgentSession? = null
            override fun appendUser(folderSessionId: String, text: String) {}
            override fun appendAssistant(folderSessionId: String, text: String) {}
            override fun notice(folderSessionId: String, text: String) {}
            override fun saveMainWebUrl(folderSessionId: String, url: String) {}
            override fun onStateChanged(folderSessionId: String) {
                stateChanges.incrementAndGet()
            }
        }
        val worker = object : OrchWorkerPort {
            override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult =
                TurnResult("""{"status":"done","summary":"ok"}""", null, 1L, 1L, "c-$taskId")
        }
        val main = object : OrchMainPort {
            override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
                mainEntered.complete(Unit)
                mainRelease.await()
                return TurnResult("""{"say":"응답 완료","actions":[]}""", null, 1L, 1L, "m1")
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
                host = host,
                scope = sc,
                workDirOf = { "/repo" },
            )
            rt.start()
            assertEquals(false, rt.uiBoardSnapshot().mainBusy)
            assertEquals("", rt.uiBoardSnapshot().mainPhase)

            // 질문·대화 메시지는 규칙상 CHAT/UNSURE로 mainOnce 호출
            rt.onUserMessage("지금 상태가 어때?")
            mainEntered.await()

            val during = rt.uiBoardSnapshot()
            assertTrue("메인 브리지 호출 중 mainBusy=true 이어야 함", during.mainBusy)
            assertEquals("브리지 전송·응답 대기 중…", during.mainPhase)
            assertTrue("상태 변화 알림이 호출되어야 함", stateChanges.get() > 0)

            mainRelease.complete(Unit)
            waitUntil { !rt.uiBoardSnapshot().mainBusy }
            val after = rt.uiBoardSnapshot()
            assertEquals(false, after.mainBusy)
            assertEquals("", after.mainPhase)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun uiBoardSnapshotReflectsRouterClassificationPhase() = runBlocking<Unit> {
        val store = P3MemStore()
        val workerHold = CompletableDeferred<Unit>()
        val mainEntered = CompletableDeferred<Unit>()
        val mainRelease = CompletableDeferred<Unit>()
        val routerEntered = CompletableDeferred<Unit>()
        val routerRelease = CompletableDeferred<Unit>()
        val stateChanges = java.util.concurrent.atomic.AtomicInteger(0)
        val host = object : OrchV2Host {
            override fun v2Allowed(): Boolean = true
            override fun session(folderSessionId: String): AgentSession? = null
            override fun appendUser(folderSessionId: String, text: String) {}
            override fun appendAssistant(folderSessionId: String, text: String) {}
            override fun notice(folderSessionId: String, text: String) {}
            override fun saveMainWebUrl(folderSessionId: String, url: String) {}
            override fun onStateChanged(folderSessionId: String) {
                stateChanges.incrementAndGet()
            }
        }
        val worker = object : OrchWorkerPort {
            override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult {
                workerHold.await()
                return TurnResult("""{"status":"done","summary":"ok"}""", null, 1L, 1L, "c-$taskId")
            }
        }
        val main = object : OrchMainPort {
            override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
                mainEntered.complete(Unit)
                mainRelease.await()
                return TurnResult("""{"say":"ok","actions":[]}""", null, 1L, 1L, "m1")
            }
        }
        val router = Router(object : RouterBackend {
            override suspend fun complete(system: String, user: String): String {
                routerEntered.complete(Unit)
                routerRelease.await()
                return """{"route":"ack"}"""
            }
        })
        val sc = CoroutineScope(Dispatchers.Default)
        try {
            val rt = OrchRuntime(
                folderId = "f1",
                store = store,
                worker = worker,
                main = main,
                router = router,
                host = host,
                scope = sc,
                workDirOf = { "/repo" },
            )
            rt.start()
            // 1) 열린 작업 t1 생성 (/new 규칙으로 즉시 생성, workerHold로 RUNNING 유지)
            rt.onUserMessage("/new 첫 작업")
            waitUntil { rt.boardSnapshot().tasks["t1"]?.state == TaskState.RUNNING }

            // 2) 메인을 바쁜 상태로 진입시킴 (whenNeedModel(mainBusy=true) → CallRouter 유도)
            rt.onUserMessage("지금 진행 상황 알려줘")
            mainEntered.await()
            assertEquals("브리지 전송·응답 대기 중…", rt.uiBoardSnapshot().mainPhase)

            // 3) 메인이 바쁘고 열린 작업이 있는 상태에서 추가 메시지 → 라우터 분류 중('분류 중…')
            val beforeCount = stateChanges.get()
            val secondMsgJob = sc.launch {
                rt.onUserMessage("이거 색상도 같이 맞춰줘")
            }
            routerEntered.await()

            val duringRouter = rt.uiBoardSnapshot()
            assertTrue("라우터 분류 중 mainBusy=true 이어야 함", duringRouter.mainBusy)
            assertEquals("분류 중…", duringRouter.mainPhase)
            assertTrue("라우터 시작 시 onStateChanged 가 호출되어야 함", stateChanges.get() > beforeCount)

            // 4) 라우터 종료 후 메인 대기 중 단계로 복귀, 메인 종료 후 false/"" 로 초기화
            routerRelease.complete(Unit)
            secondMsgJob.join()
            assertTrue(rt.uiBoardSnapshot().mainBusy)
            assertEquals("브리지 전송·응답 대기 중…", rt.uiBoardSnapshot().mainPhase)

            mainRelease.complete(Unit)
            waitUntil { !rt.uiBoardSnapshot().mainBusy }
            assertEquals(false, rt.uiBoardSnapshot().mainBusy)
            assertEquals("", rt.uiBoardSnapshot().mainPhase)
            workerHold.complete(Unit)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun transientDelayIsNotCountedAsErrorAndRetriesOnAppResume() = runBlocking<Unit> {
        val store = P3MemStore()
        val host = P3FakeHost()
        val mainAttempts = java.util.concurrent.atomic.AtomicInteger(0)
        val workerAttempts = java.util.concurrent.atomic.AtomicInteger(0)
        val workerReattached = java.util.concurrent.atomic.AtomicBoolean(false)
        val main = object : OrchMainPort {
            override suspend fun turn(prompt: String, cliSessionId: String): TurnResult {
                val n = mainAttempts.incrementAndGet()
                return if (n == 1) {
                    TurnResult("", "SocketTimeoutException: timeout", 0L, 0L, "")
                } else {
                    TurnResult(
                        """{"say":"배정 완료","actions":[{"action":"start_task","title":"조사","src_msg_ids":[1],"scope":["app/**"]}]}""",
                        null, 10L, 5L, "m1",
                    )
                }
            }
        }
        val worker = object : OrchWorkerPort {
            override suspend fun turn(taskId: String, prompt: String, meta: TaskMeta, reattach: Boolean): TurnResult {
                val n = workerAttempts.incrementAndGet()
                return if (n == 1) {
                    TurnResult("", "Failed to connect to 127.0.0.1:8765", 0L, 0L, "")
                } else {
                    if (reattach) workerReattached.set(true)
                    TurnResult("""{"status":"done","summary":"정상 완료"}""", null, 10L, 5L, "w1")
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
                host = host,
                scope = sc,
                workDirOf = { "/repo" },
            )
            rt.start()
            rt.onUserMessage("점검해줘")
            waitUntil { mainAttempts.get() == 1 && !rt.uiBoardSnapshot().mainBusy }
            // 응답 지연은 오류로 카운트되거나 "응답 지연" 알림을 띄우지 않음
            assertEquals(0, rt.uiBoardSnapshot().mainErrors)
            assertTrue(host.notices.none { it.contains("응답 지연") })

            // 앱 복귀 시 메인 즉시 재시도 -> t1 시작 -> 워커 1차 연결 끊김 발생
            rt.onAppResume()
            waitUntil { workerAttempts.get() == 1 && rt.boardSnapshot().tasks["t1"] != null }
            kotlinx.coroutines.delay(100L)
            val t1AfterDelay = rt.boardSnapshot().tasks["t1"]!!
            assertEquals("응답 지연 시 워커는 오류/재시도 상태가 아니라 RUNNING 유지", TaskState.RUNNING, t1AfterDelay.state)
            assertEquals("응답 지연 시 워커 attempts 가 증가하면 안 됨", 0, t1AfterDelay.attempts)

            // 앱 다시 열면 워커 reattach=true 로 자동 재시도되어 DONE 완료
            rt.onAppResume()
            waitUntil { rt.boardSnapshot().tasks["t1"]?.state == TaskState.DONE }
            assertTrue("앱 복귀 시 워커가 reattach=true 로 재시도되어야 함", workerReattached.get())
        } finally {
            sc.cancel()
        }
    }
}
