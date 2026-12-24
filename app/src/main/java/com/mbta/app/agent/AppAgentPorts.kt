package com.mbta.app.agent

import com.mbta.app.network.AiApiClient
import com.mbta.app.network.WorkspaceClient
import com.mbta.app.webview.HeadlessWebBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** AgentGateway 의 포트를 앱의 실제 웹 창·API 클라이언트에 연결 */
class HiddenWebPort(private val bridge: HeadlessWebBridge) : WebPort {
    override fun beginUse(key: String) = bridge.holdForSend(key)

    override fun endUse(key: String) = bridge.releaseSendHold(key)

    override suspend fun ensureLoaded(key: String, url: String) = bridge.ensureLoaded(key, url)

    override suspend fun readQuestion(key: String): String? = await { done -> bridge.readWebQuestion(key) { done(it) } }

    override suspend fun switchSetting(isModel: Boolean, key: String, value: String): String =
        bridge.whileActive(key) {
            val result = CompletableDeferred<String>()
            if (isModel) bridge.switchWebModel(key, value) { result.complete(it) }
            else bridge.switchWebEffort(key, value) { result.complete(it) }
            result.await()
        }

    override suspend fun showsModel(key: String, model: String): Boolean? = bridge.webModelShown(key, model)

    override suspend fun send(request: AgentRequest, onChunk: (String) -> Unit): AgentReply {
        val effectivePrompt = if (request.systemPrompt.isNotBlank()) {
            request.systemPrompt.trim() + "\n\n" + request.prompt
        } else {
            request.prompt
        }
        val (reply, error) = bridge.sendPromptSuspend(
            key = request.webKey,
            kind = request.connection.kind,
            url = request.connection.endpointUrl,
            prompt = effectivePrompt,
            conversationUrl = request.conversationUrl,
            onChunk = onChunk
        )
        return AgentReply(text = reply.first, error = error, inputTokens = reply.second, outputTokens = reply.third)
    }

    override fun currentUrl(key: String): String = bridge.currentUrl(key).orEmpty()

    override fun checkIntervalMs(key: String): Long = bridge.checkIntervalFor(key)

    override fun cancelRequest(key: String) = bridge.cancelActiveRequest(key)

    override suspend fun insertWhileAnswering(key: String, kindName: String, text: String): Boolean =
        bridge.insertWhileAnswering(key, kindName, text)

    override fun answerQuestion(
        key: String,
        title: String,
        indices: List<Int>,
        customText: String,
        onResult: (Boolean) -> Unit
    ) = bridge.answerWebQuestion(key, title, indices, customText, onResult)

    override fun skipQuestion(key: String, onResult: (Boolean) -> Unit) =
        bridge.skipWebQuestion(key, onResult)

    override fun clickActionButton(key: String, label: String, onResult: (Boolean) -> Unit) =
        bridge.clickWebActionButton(key, label, onResult)

    override fun diagnostics(): WebDiagnostics = object : WebDiagnostics {
        override fun getLogsText(): String = bridge.getLogsText()
        override fun dumpDom(key: String, onResult: (String) -> Unit) = bridge.dumpDomDiagnostics(key, onResult)
        override fun dumpSidebar(key: String, onResult: (String) -> Unit) = bridge.dumpSidebarDiagnostics(key, onResult)
    }

    override suspend fun attachFile(
        key: String,
        url: String,
        conversationUrl: String,
        filename: String,
        mimeType: String,
        bytes: ByteArray,
        contentUri: String?
    ): Boolean {
        val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        return bridge.attachFileToWebInputSuspend(
            key = key,
            url = url,
            conversationUrl = conversationUrl,
            filename = filename,
            mimeType = mimeType,
            base64Data = b64,
            contentUri = contentUri?.let(android.net.Uri::parse)
        )
    }

    /** 창이 닫혔거나 페이지가 응답하지 않으면 콜백이 오지 않을 수 있어 기다리는 시간을 제한 */
    private suspend fun <T> await(call: ((T?) -> Unit) -> Unit): T? {
        val result = CompletableDeferred<T?>()
        call { result.complete(it) }
        return withTimeoutOrNull(CALLBACK_TIMEOUT_MS) { result.await() }
    }

    private companion object {
        const val CALLBACK_TIMEOUT_MS = 2500L
    }
}

class AppDirectPort : DirectPort {
    override suspend fun send(request: AgentRequest): AgentReply {
        val reply = AiApiClient.send(
            connection = request.connection,
            history = request.history,
            userMessage = request.prompt,
            sessionId = request.sessionId,
            cwd = request.cwd,
            cliSessionId = request.cliSessionId,
            effort = request.effort,
            skipPermissions = request.skipPermissions,
            systemPrompt = request.systemPrompt,
            requestId = request.requestId,
            reattach = request.reattach,
            noShip = request.noShip,
            newConversation = request.newConversation,
            noShipTextRule = request.noShipTextRule,
            disableAskAndWiki = request.disableAskAndWiki
        )
        return AgentReply(
            text = reply.text,
            error = reply.error,
            inputTokens = reply.inputTokens,
            outputTokens = reply.outputTokens,
            servedModel = reply.servedModel,
            quotaPercent = reply.quotaPercent,
            quotaLabel = reply.quotaLabel,
            cliSessionId = reply.cliSessionId,
            recovered = reply.recovered
        )
    }

    override suspend fun progress(sessionId: String): List<String> = WorkspaceClient.fetchProgress(sessionId)

    override fun outputTokens(sessionId: String): Long =
        com.mbta.app.terminal.CliPtyBridge.liveOutputTokens(sessionId)

    override suspend fun uploadFile(filename: String, bytes: ByteArray): String? =
        WorkspaceClient.uploadFile(filename, bytes)
}
