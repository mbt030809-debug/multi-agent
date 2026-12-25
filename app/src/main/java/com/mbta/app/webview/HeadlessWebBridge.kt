package com.mbta.app.webview

import com.mbta.app.model.ExternalSessionItem
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.mbta.app.model.ConnectionKind
import com.mbta.app.model.WebMedia
import com.mbta.app.network.FileDownloader
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.math.ceil

/**
 * 첨부 성공 판정. 붙여넣기·끌어놓기 이벤트를 보냈다는 것(paste_drop_sent)만으로는 성공이 아니며,
 * 파일 입력칸에 직접 넣었거나, 미리보기가 떴거나, 파일 선택창이 파일을 가져갔어야 함
 */
internal fun attachSucceeded(firstRes: String, previewShown: Boolean, chooserTookFile: Boolean): Boolean =
    firstRes == "input_ok" || previewShown || chooserTookFile

class HeadlessWebBridge(
    internal val context: Context,
    private val onFileChooserRequested: (Intent, ValueCallback<Array<Uri>>) -> Unit
) : com.mbta.app.model.WebQueries, WebHost {
    /** 화면이 읽기 조회에 쓰는 창구 (웹 브리지 경계 정리 1단계) */
    val queries: com.mbta.app.model.WebQueries get() = this
    /** 화면이 웹 창 수명·표시 제어에 쓰는 창구 (웹 브리지 경계 정리 3단계) */
    val host: WebHost get() = this

    internal val pool = mutableMapOf<String, WebView>()
    internal val loadedUrls = mutableMapOf<String, Boolean>()
    internal val lastPageUrls = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val loadedAtMs = mutableMapOf<String, Long>()
    /** 마지막으로 사용한 시각 — 유휴 WebView 휴면 판정용 */
    private val lastUsedAt = mutableMapOf<String, Long>()
    /** 휴면시킨 WebView 의 마지막 주소 — 다시 만들 때 같은 대화를 연다. 답 완료 처리가 화면 스레드 밖에서도 읽음 */
    internal val sleptUrls = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** 웹 화면 직접 보기·로그인처럼 작업이 없어도 닫으면 안 되는 key */
    private var keepAliveKeys: Set<String> = emptySet()
    /** 지금 화면에서 보고 있는 세션의 key */
    private var viewedKeys: Set<String> = emptySet()
    private var appForeground = true
    /** 요청별로 답변이 마지막으로 바뀐 시각 — 정지 안내용 */
    private val lastProgressAt = mutableMapOf<String, Long>()
    private var hiddenHost: FrameLayout? = null
    /** 지금 화면을 그려야 하는 창 (사용자가 누른 버튼의 동작 중). 마지막 항목이 맨 앞 */
    private val activeViews = mutableListOf<String>()
    /** 전송을 준비하거나 답을 기다리는 창 — 새로고침하지 않음 */
    private val sendHolds = mutableMapOf<String, Int>()
    /** 창별 버튼 동작(새로고침·목록 읽기·전환)이 겹치지 않게 순서대로 실행 */
    private val actionLocks = mutableMapOf<String, Mutex>()
    private val targetUrls = mutableMapOf<String, String>()
    /** 선택창을 열어 새로 불러오기 시작한 시각 — 속도 진단 로그용 */
    private val refreshStartedAt = mutableMapOf<String, Long>()
    /** 마지막으로 읽은 목록. 선택창을 열면 바로 보여주고 웹에서 다시 읽어 바꿈 */
    internal val listStore = WebListStore(java.io.File(context.noBackupFilesDir, "web-lists.json"))
    /** 창별 마지막 전송의 연결 종류·주소 — 답변 뒤 목록을 읽을 때 사용 */
    private val sendTargets = mutableMapOf<String, Pair<ConnectionKind, String>>()
    /** 목록별로 마지막에 읽은 시각 — 답변마다 메뉴를 열지 않게 함 */
    private val listReadAtMs = mutableMapOf<String, Long>()
    internal val mainHandler = Handler(Looper.getMainLooper())
    internal val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val logs = ArrayDeque<String>()

    init {
        // adb(무선 디버깅) 승인된 기기에서만 접근 가능한 WebView 원격 디버깅 (DOM/전송 버튼 구조 확인용)
        runCatching { WebView.setWebContentsDebuggingEnabled(true) }
    }

    internal fun log(msg: String) {
        val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        synchronized(logs) {
            if (logs.size >= 60) logs.removeFirst()
            logs.addLast("[$ts] $msg")
        }
    }

    fun getLogsText(): String {
        val poolInfo = pool.entries.joinToString("\n") { (k, wv) -> "  pool[$k] url=${wv.url} loaded=${loadedUrls[k]}" }
        val logLines = synchronized(logs) { logs.joinToString("\n") }
        val cards = cardDumps.mapIndexed { i, dump -> "--- 카드 ${i + 1}/${cardDumps.size} ---\n$dump" }.joinToString("\n")
        return "=== MbtA WebBridge Diagnostics ===\nActive WebViews:\n$poolInfo\n\nRecent Events:\n$logLines" +
            "\n\n=== 질문 카드 구조 (${cardDumps.size}개) ===\n$cards"
    }

    fun dumpDomDiagnostics(key: String, onResult: (String) -> Unit) {
        val wv = pool[key]
        if (wv == null) {
            onResult("WebView($key) not in pool")
            return
        }
        val js = """
            (function(){
                try {
                    var iframes = Array.from(document.querySelectorAll('iframe')).map(function(f){
                        var r = f.getBoundingClientRect();
                        var sameOrigin = false;
                        try { sameOrigin = !!f.contentDocument; } catch(e) {}
                        return (f.src || '(no src)').slice(0, 80) + ' [' + Math.round(r.width) + 'x' + Math.round(r.height) + ', sameOrigin=' + sameOrigin + ']';
                    });
                    var edits = document.querySelectorAll('textarea, input, [contenteditable]').length;
                    var txt = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').trim().slice(0, 250);
                    var tcount = {};
                    document.querySelectorAll('[data-testid]').forEach(function(e) { var k = e.getAttribute('data-testid'); tcount[k] = (tcount[k] || 0) + 1; });
                    var tids = Object.keys(tcount).slice(0, 40).map(function(k) { return k + 'x' + tcount[k]; }).join(', ');
                    var roles = document.querySelectorAll('[data-message-author-role]').length;
                    var arts = document.querySelectorAll('article').length;
                    return 'href=' + location.href + '\nreadyState=' + document.readyState + '\niframes(' + iframes.length + ')=' + iframes.join(' | ') + '\neditable=' + edits + '\ntestids=' + tids + '\nauthorRole=' + roles + ' article=' + arts + '\nbodyText=' + txt;
                } catch(e) { return 'dump error: ' + e; }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js) { res ->
            onResult(res ?: "null")
        }
    }

    internal data class PendingRequest(
        val inputTokens: Long,
        val onChunk: (String) -> Unit,
        val onDone: (String, Long, Long) -> Unit,
        val onError: (String) -> Unit
    )

    internal val pending = mutableMapOf<String, PendingRequest>()
    /** Claude Code 웹 대화 기록을 받을 곳 (페이지의 비동기 결과가 onCodeLog 로 돌아옴) */
    internal val codeLogWaiters = java.util.concurrent.ConcurrentHashMap<String, (String) -> Unit>()
    /** 창별 진행 중 요청 ID. 답 완료 처리가 화면 스레드 밖에서도 읽음 */
    private val activeReqByKey = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** 요청별 전송 감시 (판정, 다음 확인) */
    private val watchdogs = mutableMapOf<String, Pair<SendWatchdog, Runnable>>()
    /** 진단용: 화면에 뜬 질문 카드의 구조. 모양이 달라질 때마다 저장 (진단 로그에 함께 복사) */
    private val cardDumps = ArrayDeque<String>()

    internal fun captureQuestionCard(wv: WebView) {
        wv.evaluateJavascript("(function() { try {\n$DEEP_QUERY_JS\n$CARD_DUMP_JS\nreturn dumpQuestionCard(); } catch(e) { return 'err:' + e; } })();") { raw ->
            val dump = runCatching { org.json.JSONTokener(raw.orEmpty()).nextValue() as? String }.getOrNull().orEmpty()
            if (dump.isNotBlank() && dump !in cardDumps) {
                if (cardDumps.size >= 10) cardDumps.removeFirst()
                cardDumps.addLast(dump)
            }
        }
    }

    private val pendingAutoUploadUris = mutableMapOf<String, Uri>()
    /** 지연 전송(postDelayed) 중인 프롬프트 주입 작업 — 중지/해제 시 제거하려고 key별로 보관 */
    private val pendingSendRunnables = mutableMapOf<String, Runnable>()
    /** 메인 프레임 로드 실패가 난 key — 이후 onPageFinished 가 loaded=true 로 덮어쓰지 않게 함 */
    internal val loadFailedKeys = mutableSetOf<String>()
    /** 이번 전송을 위해 로드 실패한 창을 이미 한 번 다시 불러온 key — 또 실패하면 전송을 오류로 끝냄 */
    private val sendReloadedKeys = mutableSetOf<String>()
    /** 전송 스크립트를 이미 화면에 넣은 요청 (key → 요청 ID). 화면이 다시 열리면 감시가 사라지므로 오류로 끝냄 */
    private val injectedReqByKey = mutableMapOf<String, String>()

    init {
        mainHandler.postDelayed({ idleSweep.run() }, IdleWebViewPolicy.SWEEP_MS)
    }

    /** 렌더러 종료 등으로 WebView 가 풀에서 사라졌을 때 호출 (세션 키). 외부 캐시 무효화용 */
    override var onWebViewDropped: ((String) -> Unit)? = null
    /** 웹 자동화가 로그인 필요(NEED_LOGIN)를 보고했을 때 호출 (세션 키) */
    override var onNeedLogin: ((String) -> Unit)? = null

    fun cancelActiveRequest(key: String) {
        pendingSendRunnables.remove(key)?.let { mainHandler.removeCallbacks(it) }
        sendReloadedKeys.remove(key)
        val reqId = activeReqByKey.remove(key)
        if (reqId != null) { pending.remove(reqId); lastProgressAt.remove(reqId); stopWatchdog(reqId) }
        abortPage(key, stopGenerating = true)
    }

    /** 페이지의 전송 타이머를 끝내고 입력창에 남은 이번 글을 지움. [stopGenerating] 이면 생성 중지도 누름 */
    private fun abortPage(key: String, stopGenerating: Boolean) {
        val wv = pool[key] ?: return
        val stopJs = if (stopGenerating) "var stopBtn = mbtaSite('').stopButton(); if (stopBtn) stopBtn.click();" else ""
        val js = """
            (function() {
                try {
                    if (window.__mbtaClearDraft) window.__mbtaClearDraft();
                    window.__mbtaStep = null;
                    if (Array.isArray(window.__mbtaTimers)) {
                        window.__mbtaTimers.forEach(function(t) { clearTimeout(t); clearInterval(t); });
                    }
                    window.__mbtaTimers = [];
                    window.__mbtaReqId = null;
                    $DEEP_QUERY_JS
                    $siteJs
                    $stopJs
                } catch(e) {}
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    /** 웹 화면에서 긁어온 텍스트의 아이콘 폰트 글리프(사설 영역 문자)와 낱자 한자 줄을 제거 */
    private fun cleanWebText(requestId: String, raw: String): String {
        if (requestId.startsWith("__")) return raw
        return WebTextCleaner.clean(raw)
    }

    /** 답 글의 data: 이미지·첨부를 앱 저장소로 옮김 */
    internal fun persistWebMedia(text: String, pageUrl: String = ""): String =
        WebMedia.persist(text, pageUrl) { FileDownloader.webMedia(context).saveDataUrl(it) }

    private inner class JsBridge {
        @JavascriptInterface
        fun onChunk(requestId: String, rawText: String) {
            // 아직 기기에 옮기지 않은 이미지·첨부는 받는 중 표시
            val text = if (requestId.startsWith("__")) rawText else WebMedia.pending(rawText)
            mainHandler.post {
                // "__" 로 시작하는 내부 조회(사용량 등)는 호출마다 ID 가 달라 진행 시각을 남기지 않음 (쌓이지 않게)
                if (!requestId.startsWith("__")) {
                    lastProgressAt[requestId] = System.currentTimeMillis()
                    watchdogs[requestId]?.first?.onChunk(SystemClock.elapsedRealtime())
                }
                pending[requestId]?.onChunk?.invoke(cleanWebText(requestId, text))
            }
        }

        @JavascriptInterface
        fun onDone(requestId: String, rawText: String) {
            // data: 로 받은 이미지·첨부는 파일로 옮기고 글에는 경로만 남김 (화면 스레드 밖에서 저장)
            val key = activeReqByKey.entries.firstOrNull { it.value == requestId }?.key
            val pageUrl = key?.let { lastPageUrls[it] ?: sleptUrls[it] }.orEmpty()
            val finalText = if (requestId.startsWith("__")) rawText else persistWebMedia(rawText, pageUrl)
            mainHandler.post {
                log("onDone req=$requestId len=${finalText.length}")
                lastProgressAt.remove(requestId)
                stopWatchdog(requestId)
                activeReqByKey.entries.firstOrNull { it.value == requestId }?.let { touch(it.key) }
                val req = pending.remove(requestId) ?: return@post
                val cleaned = cleanWebText(requestId, finalText)
                val outTokens = ceil(cleaned.length / 3.0).toLong().coerceAtLeast(1L)
                req.onDone(cleaned, req.inputTokens, outTokens)
            }
        }

        @JavascriptInterface
        fun onCodeLog(token: String, json: String) {
            mainHandler.post { codeLogWaiters.remove(token)?.invoke(json) }
        }

        @JavascriptInterface
        fun onError(requestId: String, code: String, message: String) {
            mainHandler.post {
                log("onError req=$requestId code=$code msg=$message")
                lastProgressAt.remove(requestId)
                stopWatchdog(requestId)
                activeReqByKey.entries.firstOrNull { it.value == requestId }?.let { touch(it.key) }
                if (code == "NEED_LOGIN") {
                    activeReqByKey.entries.firstOrNull { it.value == requestId }?.key?.let { onNeedLogin?.invoke(it) }
                }
                val req = pending.remove(requestId) ?: return@post
                req.onError(message)
            }
        }
    }

    /**
     * 메인 프레임 로드 실패: 로드 상태를 미완료로 두고 진행 중 요청을 오류로 끝냄.
     * 전송이 페이지를 기다리는 중이고 아직 다시 불러오지 않았으면, 전송 쪽에서 한 번 다시 불러오게 둠
     */
    private fun markLoadFailed(key: String, msg: String, canRetrySend: Boolean = true) {
        loadFailedKeys.add(key)
        loadedUrls[key] = false
        if (canRetrySend && pendingSendRunnables.containsKey(key) && key !in sendReloadedKeys) {
            log("loadFailed key=$key 전송 전에 한 번 다시 불러옴")
            return
        }
        failActiveRequest(key, msg)
    }

    /** key 의 진행 중 요청을 오류로 끝냄. 아직 넣지 않은 지연 전송도 취소해 프롬프트가 뒤늦게 입력되지 않게 함 */
    private fun failActiveRequest(key: String, msg: String) {
        pendingSendRunnables.remove(key)?.let { mainHandler.removeCallbacks(it) }
        sendReloadedKeys.remove(key)
        injectedReqByKey.remove(key)
        val reqId = activeReqByKey.remove(key) ?: return
        lastProgressAt.remove(reqId)
        stopWatchdog(reqId)
        val req = pending.remove(reqId) ?: return
        req.onError(msg)
    }

    private fun stopWatchdog(reqId: String) {
        watchdogs.remove(reqId)?.let { mainHandler.removeCallbacks(it.second) }
    }

    /**
     * 주입한 요청을 네이티브 시계로 감시. 주기마다 `__mbtaStep` 으로 상태를 읽으며 전송·답 읽기를 이어 주고,
     * 전송이 확인되지 않거나 페이지가 조용하면 오류로 끝내 대기열을 풂. 같은 글을 다시 주입하지 않음
     */
    private fun startWatchdog(key: String, reqId: String) {
        val dog = SendWatchdog(SystemClock.elapsedRealtime())
        var lastState = ""
        val tick = object : Runnable {
            override fun run() {
                if (activeReqByKey[key] != reqId || !pending.containsKey(reqId)) { stopWatchdog(reqId); return }
                val verdict = dog.judge(SystemClock.elapsedRealtime())
                if (verdict != SendWatchdog.Verdict.WAIT) {
                    log("watchdog $verdict key=$key req=$reqId last=$lastState")
                    abortPage(key, stopGenerating = false)
                    failActiveRequest(key, SendWatchdog.message(verdict))
                    return
                }
                pool[key]?.let { wv ->
                    runCatching { wv.resumeTimers() }
                    wv.evaluateJavascript("window.__mbtaStep ? window.__mbtaStep(${JSONObject.quote(reqId)}) : null") { raw ->
                        val state = runCatching { JSONObject(raw ?: "") }.getOrNull() ?: return@evaluateJavascript
                        dog.onState(SystemClock.elapsedRealtime(), state.optBoolean("confirmed"), state.optBoolean("hold"))
                        // 상태가 바뀔 때만 남김 (답 글 내용은 들어 있지 않음)
                        if (raw != lastState) { lastState = raw.orEmpty(); log("sendState req=$reqId $lastState") }
                    }
                }
                mainHandler.postDelayed(this, dog.nextDelayMs())
            }
        }
        stopWatchdog(reqId)
        watchdogs[reqId] = dog to tick
        mainHandler.postDelayed(tick, dog.nextDelayMs())
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun getOrCreateWebView(key: String, requestedUrl: String): WebView {
        touch(key)
        pool[key]?.let { return it }
        // 휴면했던 창은 마지막 주소로 복원. 호출자가 대화 주소를 따로 주면 navigateIfNeeded 가 이어서 이동시킴
        val url = sleptUrls.remove(key) ?: requestedUrl
        targetUrls[key] = url
        log("createWebView key=$key url=$url")

        val webView = WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#11111B"))
            // 백그라운드에서도 렌더러 우선순위를 유지해 페이지 정지를 줄임
            runCatching { setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                loadWithOverviewMode = true
                useWideViewPort = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                userAgentString = MOBILE_UA
            }

            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(this, true)

            addJavascriptInterface(JsBridge(), "MbtABridge")

            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    loadFailedKeys.remove(key)
                    log("onPageStarted key=$key url=$url")
                    // 답을 읽던 화면이 다시 열리면 감시 스크립트가 사라져 완료·오류가 오지 않음 → 기다리지 않게 오류로 끝냄
                    val injected = injectedReqByKey.remove(key)
                    if (injected != null && activeReqByKey[key] == injected && pending.containsKey(injected)) {
                        log("onPageStarted key=$key 답변 중 화면이 다시 열려 요청 종료 req=$injected")
                        failActiveRequest(key, "답을 기다리는 중에 웹 화면이 다시 열려 답을 끝까지 읽지 못했습니다. 👁️ 웹 화면에서 답을 확인해 주세요.")
                    }
                    view?.evaluateJavascript(
                        """
                        (function(){
                          if (window.__mbtaShadowHooked) return;
                          window.__mbtaShadowHooked = true;
                          var orig = Element.prototype.attachShadow;
                          if (orig) {
                            Element.prototype.attachShadow = function(init) {
                              var root = orig.call(this, init);
                              try { this.__mbtaShadowRoot = root; } catch(e) {}
                              return root;
                            };
                          }
                        })();
                        """.trimIndent(),
                        null
                    )
                }

                override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                    super.onPageFinished(view, loadedUrl)
                    if (key !in loadFailedKeys) {
                        if (loadedUrls[key] != true) loadedAtMs[key] = System.currentTimeMillis()
                        loadedUrls[key] = true
                        if (!loadedUrl.isNullOrBlank() && loadedUrl.startsWith("http")) lastPageUrls[key] = loadedUrl
                    }
                    log("onPageFinished key=$key url=$loadedUrl failed=${key in loadFailedKeys}")
                    refreshStartedAt.remove(key)?.let {
                        log("refreshTiming key=$key 로딩 끝=${System.currentTimeMillis() - it}ms")
                    }
                    CookieManager.getInstance().flush()
                    if (view != null && com.mbta.app.data.AppPrefs.isGeminiTaskSession(context, key.substringAfter('#', "")) && GeminiTaskMode.isNewChatUrl(loadedUrl)) {
                        applyGeminiTaskMode(view, loadedUrl.orEmpty())
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame != true) return
                    val desc = error?.description?.toString()?.takeIf { it.isNotBlank() } ?: "알 수 없는 오류"
                    log("onReceivedError key=$key code=${error?.errorCode} desc=$desc")
                    markLoadFailed(key, "페이지 로드 실패: $desc")
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?
                ) {
                    super.onReceivedHttpError(view, request, errorResponse)
                    if (request?.isForMainFrame != true) return
                    val status = errorResponse?.statusCode ?: 0
                    // 401/403/429 등은 로그인·보안 확인 페이지가 뒤이어 정상 로드되는 경우가 많아 서버 오류(5xx)만 실패로 처리
                    if (status < 500) { log("onReceivedHttpError key=$key status=$status (무시)"); return }
                    log("onReceivedHttpError key=$key status=$status")
                    markLoadFailed(key, "페이지 로드 실패: HTTP $status")
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    log("onRenderProcessGone key=$key didCrash=${detail?.didCrash()}")
                    // 창 자체를 버리므로 다시 불러오지 않고 바로 오류로 끝냄
                    markLoadFailed(key, "페이지 로드 실패: 웹 렌더러가 종료되었습니다", canRetrySend = false)
                    // 죽은 WebView 는 풀에서 빼고 해제 — 다음 요청 때 새로 만든다
                    pool.remove(key)?.let { dead ->
                        (dead.parent as? ViewGroup)?.removeView(dead)
                        mainHandler.post { runCatching { dead.destroy() } }
                    }
                    loadedUrls.remove(key)
                    targetUrls.remove(key)
                    loadFailedKeys.remove(key)
                    onWebViewDropped?.invoke(key)
                    return true
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase() ?: return false
                    if (scheme == "http" || scheme == "https") return false
                    return try {
                        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                        true
                    } catch (_: Exception) {
                        true
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    if (filePathCallback == null) return false
                    val autoUri = pendingAutoUploadUris.remove(key)
                    if (autoUri != null) {
                        log("onShowFileChooser auto-fulfilled key=$key uri=$autoUri")
                        filePathCallback.onReceiveValue(arrayOf(autoUri))
                        return true
                    }
                    val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    onFileChooserRequested(intent, filePathCallback)
                    return true
                }
            }

            loadUrl(url)
        }

        pool[key] = webView
        hiddenHost?.addView(webView)
        // 동작 중인 창이 새 창에 가려지지 않게 다시 맨 앞으로
        activeViews.lastOrNull()?.let { showFront(it) }
        return webView
    }

    internal fun lockFor(key: String): Mutex = actionLocks.getOrPut(key) { Mutex() }

    fun holdForSend(key: String) {
        sendHolds[key] = (sendHolds[key] ?: 0) + 1
        // 목록을 읽으려고 버튼을 기다리는 중이면 메뉴를 열지 않고 끝냄 (이미 연 메뉴는 닫은 뒤 전송이 이어짐)
        pool[key]?.evaluateJavascript("window.__mbtaListAbort = true;", null)
    }

    fun releaseSendHold(key: String) {
        val left = (sendHolds[key] ?: 0) - 1
        if (left > 0) sendHolds[key] = left else sendHolds.remove(key)
        touch(key)
        if (left <= 0) scheduleListRead(key)
    }

    private fun scheduleListRead(key: String) {
        // 세션의 창만. 인수인계 요약용 임시 창과 서브 대화 창은 제외
        if ('#' !in key || "#summary-" in key || '~' in key) return
        mainHandler.postDelayed({
            backgroundScope.launch { readListsWhileOpen(key) }
        }, AFTER_REPLY_DELAY_MS)
    }

    /** 새로고침·전송·다른 버튼 동작을 하지 않고 지금 열려 있는 화면에서 읽을 수 있는지 */
    private fun canReadOpenPage(key: String): Boolean =
        pool[key] != null && loadedUrls[key] == true && !isAnswering(key) &&
            key !in keepAliveKeys && lockFor(key).isLocked.not()

    /** 답변이 끝난 뒤 아직 열려 있는 창에서 목록을 읽어 둠 */
    private suspend fun readListsWhileOpen(key: String) {
        if (!canReadOpenPage(key)) return
        if (hasWebQuestion(key) || !canReadOpenPage(key)) return
        val (kind, url) = sendTargets[key] ?: return
        val connectionId = key.substringBefore('#')

        // 세션 목록은 아무것도 누르지 않고, 화면에 있는 사이드바의 링크만 합침
        fetchWebSessions(key, kind, url, passive = true) { found ->
            if (found.isNotEmpty()) {
                listStore.saveSessions(connectionId, SessionListMerge.merge(listStore.sessions(connectionId).orEmpty(), found))
            }
            log("listWhileOpen key=$key sessions=${found.size}")
        }

        val hasEffort = kind == ConnectionKind.CLAUDE_WEB || kind == ConnectionKind.GEMINI_WEB ||
            url.lowercase().contains("claude.ai")
        for (efforts in if (hasEffort) listOf(false, true) else listOf(false)) {
            val cacheKey = listCacheKey(key, efforts)
            val readAt = listReadAtMs[cacheKey]
            if (readAt != null && System.currentTimeMillis() - readAt < LIST_REREAD_MS) continue
            if (!canReadOpenPage(key)) return
            lockFor(key).withLock {
                activate(key)
                try {
                    val names = readModelMenu(key, efforts)
                    listReadAtMs[cacheKey] = System.currentTimeMillis()
                    if (names.isNotEmpty()) saveList(key, efforts, names)
                    // 메뉴가 닫히기 전에 다음 전송이 입력하지 않게 잠시 둠
                    kotlinx.coroutines.delay(500L)
                } finally {
                    deactivate(key)
                }
            }
        }
    }

    /** 모델 목록은 연결마다 같고, effort 는 세션의 모델에 따라 달라 창마다 기억 */
    private fun listCacheKey(key: String, efforts: Boolean): String =
        if (efforts) "efforts:$key" else "models:${key.substringBefore('#')}"

    /** 이 창에서 읽은 effort 가 없으면 같은 연결에서 마지막으로 읽은 목록을 먼저 보여줌 */
    private fun rememberedList(key: String, efforts: Boolean): List<String>? =
        listStore.models(listCacheKey(key, efforts))
            ?: if (efforts) listStore.models("efforts:${key.substringBefore('#')}") else null

    private fun saveList(key: String, efforts: Boolean, names: List<String>) {
        listStore.saveModels(listCacheKey(key, efforts), names)
        if (efforts) listStore.saveModels("efforts:${key.substringBefore('#')}", names)
        listReadAtMs[listCacheKey(key, efforts)] = System.currentTimeMillis()
    }

    /** 답변 중이라 새로고침·목록 읽기를 할 수 없는 창인지 */
    fun isAnswering(key: String): Boolean = isBusy(key) || (sendHolds[key] ?: 0) > 0

    /** 숨은 영역(앱 화면 뒤)의 맨 앞으로 올리고 화면 처리를 켬. 사용자에게는 보이지 않음 */
    private fun showFront(key: String) {
        val wv = pool[key] ?: return
        runCatching {
            wv.visibility = View.VISIBLE
            wv.onResume()
            wv.resumeTimers()
            wv.bringToFront()
            wv.requestLayout()
            wv.invalidate()
        }
    }

    private fun activate(key: String) {
        activeViews.add(key)
        touch(key)
        showFront(key)
    }

    private fun deactivate(key: String) {
        val index = activeViews.lastIndexOf(key)
        if (index >= 0) activeViews.removeAt(index)
        touch(key)
        activeViews.lastOrNull()?.let { showFront(it) }
    }

    /** 모델·effort 를 실제로 바꾸는 동안 창을 활성 상태로 둠 */
    suspend fun <T> whileActive(key: String, block: suspend () -> T): T = withContext(Dispatchers.Main) {
        lockFor(key).withLock {
            activate(key)
            try {
                block()
            } finally {
                deactivate(key)
            }
        }
    }

    /**
     * 사용자가 누른 버튼의 동작: 창을 활성화하고, 할 수 있으면 새로 불러온 뒤 block 을 실행.
     * block 의 인자는 이번에 화면을 새로 불러왔는지 여부.
     */
    internal suspend fun <T> userAction(
        key: String,
        url: String,
        label: String,
        beforeRefresh: suspend () -> Unit = {},
        block: suspend (Boolean) -> T
    ): T =
        withContext(Dispatchers.Main) {
            lockFor(key).withLock {
                activate(key)
                try {
                    val startedAt = System.currentTimeMillis()
                    beforeRefresh()
                    val fresh = refreshPage(key, url, label)
                    val result = block(fresh)
                    log("refreshTiming key=$key by=$label 읽기 끝=${System.currentTimeMillis() - startedAt}ms loaded=${loadedUrls[key]}")
                    result
                } finally {
                    deactivate(key)
                }
            }
        }

    /** 새 화면이 나타났으면 true (읽기를 시작할 수 있음). 나머지 로딩은 기다리지 않음 */
    private suspend fun refreshPage(key: String, url: String, label: String): Boolean {
        val existing = pool[key]
        val loadedAt = loadedAtMs[key]
        val busy = isAnswering(key) || (existing != null && loadedUrls[key] == true &&
            evaluate(existing, "(function() { try { $DEEP_QUERY_JS $siteJs return mbtaSite('').working(); } catch (e) { return false; } })();", 1000L) == "true")
        val hasQuestion = existing != null && !busy && hasWebQuestion(key)
        val action = WebRefreshPolicy.decide(
            exists = existing != null,
            loaded = loadedUrls[key] == true,
            failed = key in loadFailedKeys,
            loadedAgoMs = if (loadedAt == null) Long.MAX_VALUE else System.currentTimeMillis() - loadedAt,
            busy = busy,
            hasQuestion = hasQuestion
        )
        log("refreshPage key=$key by=$label action=$action busy=$busy question=$hasQuestion")
        // 새로고침 전의 이전 화면에는 표시를 남겨, 그 화면을 읽지 않게 함
        var oldPageMarked = true
        val startedAt = System.currentTimeMillis()
        when (action) {
            WebRefreshPolicy.Action.KEEP -> return false
            WebRefreshPolicy.Action.CREATE -> {
                refreshStartedAt[key] = startedAt
                getOrCreateWebView(key, url)
                showFront(key)
            }
            WebRefreshPolicy.Action.WAIT -> Unit
            WebRefreshPolicy.Action.RELOAD -> {
                oldPageMarked = existing == null ||
                    evaluate(existing, "(window.__mbtaOldPage = true)", 1000L) == "true"
                refreshStartedAt[key] = System.currentTimeMillis()
                // 불러오는 동안의 전송은 새 화면이 열릴 때까지 기다리게 함
                loadedUrls[key] = false
                loadFailedKeys.remove(key)
                // 새로 불러온 화면에는 앱이 고른 모델·effort 를 다음 전송 때 다시 맞춤
                onWebViewDropped?.invoke(key)
                existing?.reload()
            }
        }
        while (loadedUrls[key] != true && key !in loadFailedKeys &&
            System.currentTimeMillis() - startedAt < WebRefreshPolicy.LOAD_TIMEOUT_MS
        ) {
            val wv = pool[key] ?: break
            // 표시를 남기지 못했으면 이전 화면과 구분할 수 없어 로딩이 끝날 때까지 기다림
            if (oldPageMarked && evaluate(wv, NEW_PAGE_UP_JS, 700L) == "true") break
            touch(key)
            kotlinx.coroutines.delay(200L)
        }
        log("refreshTiming key=$key by=$label 새 화면=${System.currentTimeMillis() - startedAt}ms loaded=${loadedUrls[key]} failed=${key in loadFailedKeys}")
        logRenderState(key, label)
        return true
    }

    /** 응답이 timeoutMs 안에 없으면 null */
    private suspend fun evaluate(wv: WebView, js: String, timeoutMs: Long): String? {
        val result = CompletableDeferred<String>()
        wv.evaluateJavascript(js) { result.complete(it ?: "null") }
        return withTimeoutOrNull(timeoutMs) { result.await() }
    }

    /** 로딩 중인 화면에 모델 버튼이 나타날 때까지 기다림. 로딩이 끝나면 바로 넘김 (읽기 스크립트가 이어서 찾음) */
    private suspend fun awaitModelButton(key: String) {
        val startedAt = System.currentTimeMillis()
        val js = "(function() { $DEEP_QUERY_JS $PICKER_FIND_JS return !!findPicker(true); })();"
        while (loadedUrls[key] != true && key !in loadFailedKeys && !isAnswering(key) &&
            System.currentTimeMillis() - startedAt < WebRefreshPolicy.LOAD_TIMEOUT_MS
        ) {
            val wv = pool[key] ?: return
            if (evaluate(wv, js, 1000L) == "true") break
            touch(key)
            kotlinx.coroutines.delay(300L)
        }
        log("refreshTiming key=$key 모델 버튼 대기=${System.currentTimeMillis() - startedAt}ms loaded=${loadedUrls[key]}")
    }

    private suspend fun hasWebQuestion(key: String): Boolean {
        val result = CompletableDeferred<Boolean>()
        readWebQuestion(key) { result.complete(it != null) }
        return withTimeoutOrNull(2500L) { result.await() } == true
    }

    /** 숨은 창이 실제로 화면을 그리는지 진단 로그에 남김 (raf=1 이면 새 화면 프레임이 만들어진 것) */
    private fun logRenderState(key: String, label: String) {
        val wv = pool[key] ?: return
        wv.evaluateJavascript("window.__mbtaFrame = 0; requestAnimationFrame(function() { window.__mbtaFrame = 1; });", null)
        mainHandler.postDelayed({
            if (pool[key] === wv) {
                val native = "attached=${wv.isAttachedToWindow} shown=${wv.isShown} size=${wv.width}x${wv.height} " +
                    "inHost=${wv.parent === hiddenHost}"
                wv.evaluateJavascript(
                    "JSON.stringify({vis: document.visibilityState, w: innerWidth, h: innerHeight, ready: document.readyState, " +
                        "raf: window.__mbtaFrame, nodes: document.getElementsByTagName('*').length})"
                ) { page -> log("renderState key=$key by=$label $native page=$page") }
            }
        }, 500L)
    }

    internal fun touch(key: String) {
        lastUsedAt[key] = System.currentTimeMillis()
    }

    private fun isBusy(key: String): Boolean =
        pendingSendRunnables.containsKey(key) || activeReqByKey[key]?.let { pending.containsKey(it) } == true

    override fun setViewState(viewed: Set<String>, keepAlive: Set<String>) {
        // 목록에서 빠지는 창은 이 순간부터 유휴 시간을 잼
        (keepAliveKeys - keepAlive).forEach { touch(it) }
        keepAliveKeys = keepAlive
        if (viewed == viewedKeys) return
        viewedKeys = viewed
        applyCheckIntervals()
    }

    fun setAppForeground(foreground: Boolean) {
        if (foreground == appForeground) return
        appForeground = foreground
        applyCheckIntervals()
    }

    /** 앱이 화면에 없어도 답이 끝나자마자 다음 글을 보내야 하는 창 (대기열이 있는 세션) */
    private val fastKeys = mutableSetOf<String>()

    override fun setFastCheck(key: String, fast: Boolean) {
        val changed = if (fast) fastKeys.add(key) else fastKeys.remove(key)
        if (changed) applyCheckIntervals()
    }

    fun checkIntervalFor(key: String): Long =
        IdleWebViewPolicy.checkIntervalMs((appForeground && key in viewedKeys) || key in fastKeys)

    private fun applyCheckIntervals() {
        pool.forEach { (key, wv) ->
            if (isBusy(key)) {
                wv.evaluateJavascript("window.__mbtaSetInterval && window.__mbtaSetInterval(${checkIntervalFor(key)});", null)
            }
        }
    }

    /** 팬딩으로 닫힌 창을 입력을 시작할 때 미리 열어 둠 */
    override fun prewake(key: String, url: String) {
        getOrCreateWebView(key, url)
    }

    /** AI 웹마다 다른 읽기·작업 중·중지 규칙 */
    internal val siteJs: String by lazy { context.assets.open("web-sites.js").bufferedReader().use { it.readText() } }

    /** 웹이 지금 작업 중이면 {tasks, name, elapsed} JSON, 아니면 null. 누가 시작한 작업이든 웹 화면의 상태를 읽음 */
    override fun readWebActivity(key: String, onResult: (String?) -> Unit) {
        val wv = pool[key] ?: return onResult(null)
        wv.evaluateJavascript("(function() { try { $DEEP_QUERY_JS $siteJs $ACTIVITY_JS return webActivity(); } catch (e) { return ''; } })();") { raw ->
            val json = runCatching { org.json.JSONTokener(raw.orEmpty()).nextValue() as? String }.getOrNull()
            onResult(json?.ifBlank { null })
        }
    }

    /** 앱이 화면에 없던 시간은 답이 멈춘 시간으로 세지 않음. 돌아온 때부터 다시 잼 */
    override fun restartStallClocks() {
        val now = System.currentTimeMillis()
        lastProgressAt.keys.toList().forEach { lastProgressAt[it] = now }
    }

    /** 이 세션(서브 대화 포함)의 웹 답변이 안내 기준 이상 멈춰 있으면 멈춘 초, 아니면 0 */
    override fun stalledSeconds(sessionId: String): Long {
        val now = System.currentTimeMillis()
        val stalledMs = activeReqByKey.entries
            .filter { it.key.substringAfter('#', "").substringBefore('~') == sessionId && pending.containsKey(it.value) }
            .mapNotNull { entry -> lastProgressAt[entry.value]?.let { now - it } }
            .maxOrNull() ?: 0L
        return if (stalledMs >= IdleWebViewPolicy.STALL_NOTICE_MS) stalledMs / 1000L else 0L
    }

    /** 작업이 끝나고 쓰지 않는 WebView 를 닫아 메모리·CPU 를 돌려줌 (대화 주소는 기억) */
    private fun sleepIdleWebViews(force: Boolean = false) {
        val now = System.currentTimeMillis()
        pool.keys.toList()
            .filter {
                val protectedView = it in keepAliveKeys || it in activeViews || (appForeground && it in viewedKeys)
                if (force) !protectedView && !isAnswering(it)
                else IdleWebViewPolicy.shouldSleep(
                    // 보고 있는 세션의 웹은 닫지 않음 (눈알·전송 때 처음부터 다시 불러오지 않게)
                    protectedView,
                    isAnswering(it),
                    now - (lastUsedAt[it] ?: now)
                )
            }
            .forEach { key ->
                val lastUrl = pool[key]?.url.orEmpty()
                val loadOk = loadedUrls[key] == true
                log("sleepWebView key=$key force=$force url=$lastUrl")
                releaseWebView(key)
                if (loadOk && lastUrl.startsWith("http")) sleptUrls[key] = lastUrl
                onWebViewDropped?.invoke(key)
            }
    }

    /** 시스템 메모리 압박(onTrimMemory) 시 보고 있지 않고 작업 중이 아닌 모든 유휴 WebView 를 즉시 슬립 */
    fun sleepIdleOnMemoryPressure() {
        mainHandler.post { runCatching { sleepIdleWebViews(force = true) } }
    }

    private val idleSweep = object : Runnable {
        override fun run() {
            runCatching { sleepIdleWebViews() }
            mainHandler.postDelayed(this, IdleWebViewPolicy.SWEEP_MS)
        }
    }

    /** 새 Gemini 대화 화면이면 '태스크' 전환을 누름. 화면이 늦게 그려질 수 있어 몇 번 나눠 시도하고, 그 사이 다른 주소로 가면 멈춤 */
    private fun applyGeminiTaskMode(view: WebView, url: String) {
        val js = GeminiTaskMode.clickScript(DEEP_QUERY_JS)
        GeminiTaskMode.retryDelaysMs.forEach { delayMs ->
            mainHandler.postDelayed({
                if (view.url.orEmpty() != url) return@postDelayed
                view.evaluateJavascript(js) { result -> log("geminiTaskMode result=$result delay=$delayMs") }
            }, delayMs)
        }
    }

    /** 창을 만들고(또는 깨우고) 로딩이 끝날 때까지 기다림. 모델 전환처럼 페이지가 필요한 작업 전에 호출 */
    suspend fun ensureLoaded(key: String, url: String) {
        // 선택창을 열어 새로고침 중이면 끝난 뒤에 이어서 진행
        withContext(Dispatchers.Main) { lockFor(key).withLock { } }
        awaitPageLoad(key, url)
        // 로딩 완료 후에도 웹 앱이 화면과 이전 대화를 그릴 시간이 필요. 로딩 뒤 이미 지난 시간은 빼고 기다림
        val loadedAt = loadedAtMs[key]?.takeIf { loadedUrls[key] == true }
        val settle = IdleWebViewPolicy.SETTLE_MS
        val remain = if (loadedAt == null) settle else settle - (System.currentTimeMillis() - loadedAt)
        if (remain > 0L) kotlinx.coroutines.delay(remain)
        touch(key)
    }

    private suspend fun awaitPageLoad(key: String, url: String) {
        getOrCreateWebView(key, url)
        var waited = 0L
        while (loadedUrls[key] != true && key !in loadFailedKeys && waited < 15000L) {
            kotlinx.coroutines.delay(100L)
            waited += 100L
        }
        touch(key)
    }

    /** 같은 연결(같은 로그인 쿠키·출처)의 열려 있는 창 — 사용량·계정 조회는 아무 창이나 쓰면 됨 */
    internal fun anyViewOf(connKey: String): WebView? =
        pool[connKey] ?: pool.entries.firstOrNull { it.key.startsWith("$connKey#") && loadedUrls[it.key] == true }?.value

    /** 숨은 호스트를 등록하고 이미 열려 있는 창을 모두 붙임 (여기서는 새 창을 만들지 않음) */
    override fun bindHiddenHost(host: FrameLayout) {
        hiddenHost = host
        pool.values.forEach { wv ->
            if (wv.parent !== host) {
                (wv.parent as? ViewGroup)?.removeView(wv)
                host.addView(wv)
            }
        }
    }

    override fun attachToHiddenHost(host: FrameLayout, key: String, url: String) {
        val wv = getOrCreateWebView(key, url)
        if (wv.parent !== host) {
            (wv.parent as? ViewGroup)?.removeView(wv)
            host.addView(wv)
        }
    }

    override fun navigateIfNeeded(key: String, desiredUrl: String): Boolean {
        val wv = pool[key] ?: return false
        if (desiredUrl.isBlank()) return false
        val cur = wv.url.orEmpty().trimEnd('/')
        val target = desiredUrl.trimEnd('/')
        if (cur == target) return false
        // 답을 읽는 중에 다른 주소로 가면 감시 스크립트가 사라져 요청이 끝나지 않음 → 이동하지 않음
        if (isBusy(key)) {
            log("navigateIfNeeded 건너뜀 key=$key (답변 중) to=$desiredUrl")
            return false
        }
        targetUrls[key] = desiredUrl
        loadedUrls[key] = false
        log("navigateIfNeeded key=$key to=$desiredUrl")
        wv.loadUrl(desiredUrl)
        return true
    }

    /** 첨부는 대화 화면이 열리고 입력칸이 그려진 뒤에 해야 함. 전송과 같은 주소로 맞추고 입력칸이 보일 때까지 최대 10초 기다림 */
    private suspend fun awaitComposer(key: String, url: String, conversationUrl: String) {
        val target = conversationUrl.ifBlank { url }
        getOrCreateWebView(key, target)
        // 새 대화는 이동하지 않음 (웹이 시작 주소를 바꾸면 다시 열려 먼저 붙인 첨부가 사라짐)
        if (conversationUrl.isNotBlank()) navigateIfNeeded(key, conversationUrl)
        ensureLoaded(key, target)
        val js = "(function(){$DEEP_QUERY_JS return queryAllDeep('[contenteditable=\"true\"], textarea').some(function(e){var r=e.getBoundingClientRect();return r.width>40&&r.height>12;});})()"
        var waited = 0L
        while (waited < 10_000L) {
            val wv = pool[key] ?: return
            if (evaluate(wv, js, 1500L) == "true") break
            kotlinx.coroutines.delay(250L)
            waited += 250L
        }
        log("attachFile composer key=$key waited=${waited}ms")
    }

    suspend fun attachFileToWebInputSuspend(
        key: String,
        url: String,
        filename: String,
        mimeType: String,
        base64Data: String,
        contentUri: Uri? = null,
        conversationUrl: String = ""
    ): Boolean {
        val wv = withContext(Dispatchers.Main) {
            awaitComposer(key, url, conversationUrl)
            getOrCreateWebView(key, url)
        }
        if (contentUri != null) {
            pendingAutoUploadUris[key] = contentUri
        }
        val qName = JSONObject.quote(filename)
        val qMime = JSONObject.quote(mimeType.ifBlank { "application/octet-stream" })
        val qB64 = JSONObject.quote(base64Data)
        val js = """
            (function() {
                try {
                    $DEEP_QUERY_JS
                    function buildDataTransfer() {
                        var bin = atob($qB64);
                        var arr = new Uint8Array(bin.length);
                        for (var i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
                        var file = new File([arr], $qName, { type: $qMime, lastModified: Date.now() });
                        var dt = new DataTransfer();
                        dt.items.add(file);
                        return dt;
                    }
                    // Tier 1: Direct <input type="file"> injection
                    var inputs = queryAllDeep('input[type="file"]');
                    if (inputs && inputs.length > 0) {
                        var inp = inputs[inputs.length - 1];
                        var dt1 = buildDataTransfer();
                        inp.files = dt1.files;
                        inp.dispatchEvent(new Event('input', { bubbles: true }));
                        inp.dispatchEvent(new Event('change', { bubbles: true }));
                        return 'input_ok';
                    }
                    // Tier 2: ClipboardEvent paste + DragEvent drop onto rich editor (Gemini / Claude / ChatGPT)
                    var editors = queryAllDeep('rich-textarea [contenteditable="true"], .ql-editor[contenteditable="true"], #prompt-textarea, div.ProseMirror[contenteditable="true"], [contenteditable="true"], textarea');
                    var target = null;
                    for (var j = 0; j < editors.length; j++) {
                        var er = editors[j].getBoundingClientRect();
                        if (er.width > 40 && er.height > 12) { target = editors[j]; break; }
                    }
                    if (target) {
                        target.focus();
                        try {
                            var dt2 = buildDataTransfer();
                            var pasteEvt = new ClipboardEvent('paste', { bubbles: true, cancelable: true, clipboardData: dt2 });
                            target.dispatchEvent(pasteEvt);
                        } catch(pe) {}
                        try {
                            var dt3 = buildDataTransfer();
                            target.dispatchEvent(new DragEvent('dragenter', { bubbles: true, cancelable: true, dataTransfer: dt3 }));
                            target.dispatchEvent(new DragEvent('dragover', { bubbles: true, cancelable: true, dataTransfer: dt3 }));
                            target.dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: dt3 }));
                        } catch(de) {}
                        return 'paste_drop_sent';
                    }
                    return 'no_target';
                } catch(e) { return 'err:' + e; }
            })();
        """.trimIndent()

        val firstRes = suspendCancellableCoroutine<String> { cont ->
            mainHandler.post {
                wv.evaluateJavascript(js) { res ->
                    if (cont.isActive) cont.resume(res.orEmpty().trim('"'))
                }
            }
        }
        log("attachFile tier12 key=$key res=$firstRes")

        // Wait briefly and check if attachment preview appeared; if not, trigger Tier 3 (upload button + silent onShowFileChooser)
        kotlinx.coroutines.delay(700L)
        suspend fun previewShown(): Boolean = suspendCancellableCoroutine { cont ->
            val checkJs = """
                (function() {
                    try {
                        $DEEP_QUERY_JS
                        var els = queryAllDeep('img[src^="blob:"], img[src^="data:image/"], [data-test-id*="image"], [data-test-id*="file"], .file-preview, button[aria-label*="Remove" i], button[aria-label*="삭제"], button[aria-label*="제거"]');
                        for (var i = 0; i < els.length; i++) {
                            var r = els[i].getBoundingClientRect();
                            if (r.width > 12 && r.height > 12) return 'yes';
                        }
                        return 'no';
                    } catch(e) { return 'no'; }
                })();
            """.trimIndent()
            mainHandler.post {
                wv.evaluateJavascript(checkJs) { res ->
                    if (cont.isActive) cont.resume(res?.contains("yes") == true)
                }
            }
        }

        var previewAfterPaste = previewShown()
        // 미리보기는 늦게 뜰 수 있으므로 몇 초 동안 다시 확인함
        var previewTries = 0
        while (!previewAfterPaste && firstRes == "paste_drop_sent" && previewTries < 8) {
            kotlinx.coroutines.delay(400L)
            previewAfterPaste = previewShown()
            previewTries++
        }

        if (attachSucceeded(firstRes, previewAfterPaste, chooserTookFile = false)) {
            pendingAutoUploadUris.remove(key)
            // Give Gemini/web app enough time to finish uploading the image before send
            kotlinx.coroutines.delay(1400L)
            return true
        }

        // Tier 3: Click Gemini/web upload button -> click "파일 업로드" / "Upload file" menu item -> triggers silent onShowFileChooser
        if (contentUri != null) {
            val triggerUploadJs = """
                (function() {
                    try {
                        $DEEP_QUERY_JS
                        var btns = queryAllDeep('button[aria-label*="Upload" i], button[aria-label*="업로드"], button[aria-label*="파일"], button[aria-label*="이미지"], button[aria-label*="추가"], button.upload-card-button, xap-deferred-trigger-button button');
                        for (var i = 0; i < btns.length; i++) {
                            var r = btns[i].getBoundingClientRect();
                            if (r.width > 16 && r.height > 16) {
                                btns[i].click();
                                setTimeout(function() {
                                    var items = queryAllDeep('button, [role="menuitem"], mat-list-item, li');
                                    for (var k = 0; k < items.length; k++) {
                                        var txt = (items[k].innerText || items[k].getAttribute('aria-label') || '').trim();
                                        if (/파일\s*업로드|이미지\s*업로드|사진|upload\s*file|upload\s*from|add\s*file|photos/i.test(txt)) {
                                            items[k].click();
                                            break;
                                        }
                                    }
                                }, 350);
                                return 'clicked_upload';
                            }
                        }
                        return 'no_upload_btn';
                    } catch(e) { return 'err:' + e; }
                })();
            """.trimIndent()
            val tier3Res = suspendCancellableCoroutine<String> { cont ->
                mainHandler.post {
                    wv.evaluateJavascript(triggerUploadJs) { res ->
                        if (cont.isActive) cont.resume(res.orEmpty().trim('"'))
                    }
                }
            }
            log("attachFile tier3 key=$key res=$tier3Res")
            if (tier3Res == "clicked_upload") {
                kotlinx.coroutines.delay(2200L)
            }
        }
        // onShowFileChooser 가 파일을 가져가면 대기 목록에서 빠짐. 남아 있으면 선택창이 열리지 않은 것
        val unusedUri = pendingAutoUploadUris.remove(key)
        val chooserTookFile = contentUri != null && unusedUri == null
        val ok = attachSucceeded(firstRes, previewShown = false, chooserTookFile = chooserTookFile)
        log("attachFile done key=$key ok=$ok chooser=$chooserTookFile")
        return ok
    }

    fun sendPrompt(
        key: String,
        kind: ConnectionKind,
        url: String,
        prompt: String,
        conversationUrl: String = "",
        onChunk: (String) -> Unit,
        onDone: (String, Long, Long) -> Unit,
        onError: (String) -> Unit
    ) {
        sendTargets[key] = kind to url
        val wv = getOrCreateWebView(key, conversationUrl.ifBlank { url })
        // 백그라운드에서 pauseIdle 로 멈춘 창이면 다시 켬 (멈춘 채로는 화면이 그려지지 않아 전송·읽기가 늦어짐)
        runCatching { wv.onResume() }
        // 모델 목록을 읽으려고 버튼을 기다리는 중이면, 전송 도중에 메뉴가 열리지 않게 중단
        wv.evaluateJavascript("window.__mbtaListAbort = true;", null)
        // 같은 WebView에서 진행 중이던 이전 요청은 새 요청이 타이머를 정리하므로 끝나지 않음 → 오류로 종료시켜 대기 상태로 남지 않게 함
        // (이동 전에 정리해야 navigateIfNeeded 가 이전 요청 때문에 이동을 건너뛰지 않음)
        activeReqByKey[key]?.let { oldId ->
            stopWatchdog(oldId)
            pending.remove(oldId)?.let { old -> mainHandler.post { old.onError("새 요청이 시작되어 이전 요청을 중단했습니다.") } }
        }
        // 같은 key 의 이전 지연 전송은 새 요청으로 대체되므로 취소 (이전 프롬프트가 뒤늦게 주입되지 않게)
        pendingSendRunnables.remove(key)?.let { mainHandler.removeCallbacks(it) }
        sendReloadedKeys.remove(key)
        injectedReqByKey.remove(key)
        val navigated = if (conversationUrl.isNotBlank()) navigateIfNeeded(key, conversationUrl) else false
        val reqId = UUID.randomUUID().toString()
        activeReqByKey[key] = reqId
        log("sendPrompt key=$key kind=${kind.name} navigated=$navigated loaded=${loadedUrls[key]} failed=${key in loadFailedKeys} wvUrl=${wv.url}")
        val estInput = ceil(prompt.length / 3.0).toLong().coerceAtLeast(1L)
        pending[reqId] = PendingRequest(estInput, onChunk, onDone, onError)

        val ready = !navigated && loadedUrls[key] == true
        var waitedMs = 0L
        val sendRunnable = object : Runnable {
            var settled = ready
            override fun run() {
                // 로드에 실패한 창(오류 화면)에는 넣지 않음: 한 번 다시 불러오고, 또 실패하면 네트워크 오류로 끝냄 (로그인 만료로 오인하지 않게)
                if (key in loadFailedKeys) {
                    if (key in sendReloadedKeys) {
                        failActiveRequest(key, "웹 페이지를 다시 불러와도 열리지 않았습니다. 네트워크 연결을 확인한 뒤 다시 보내 주세요.")
                        return
                    }
                    sendReloadedKeys.add(key)
                    val reloadUrl = conversationUrl.ifBlank { targetUrls[key] ?: url }
                    log("sendPrompt 로드 실패 창을 다시 불러옴 key=$key url=$reloadUrl")
                    loadFailedKeys.remove(key)
                    loadedUrls[key] = false
                    targetUrls[key] = reloadUrl
                    wv.loadUrl(reloadUrl)
                    settled = false
                    waitedMs = 0L
                    mainHandler.postDelayed(this, 500L)
                    return
                }
                if (!settled) {
                    if (loadedUrls[key] != true && waitedMs < 15000L) {
                        waitedMs += 250L
                        mainHandler.postDelayed(this, 250L)
                    } else {
                        // 이전 대화가 다 그려지기 전에 보내면 옛 답변을 새 답변으로 읽을 수 있어 잠시 더 기다림
                        settled = true
                        mainHandler.postDelayed(this, IdleWebViewPolicy.SETTLE_MS)
                    }
                    return
                }
                pendingSendRunnables.remove(key)
                sendReloadedKeys.remove(key)
                injectedReqByKey[key] = reqId
                touch(key)
                lastProgressAt[reqId] = System.currentTimeMillis()
                runCatching { wv.onResume(); wv.resumeTimers() }
                wv.evaluateJavascript(buildAutomationJs(siteJs, reqId, kind.name, prompt, checkIntervalFor(key)), null)
                startWatchdog(key, reqId)
            }
        }
        pendingSendRunnables[key] = sendRunnable
        mainHandler.postDelayed(sendRunnable, if (ready) 50L else 500L)
    }

    suspend fun sendPromptSuspend(
        key: String,
        kind: ConnectionKind,
        url: String,
        prompt: String,
        conversationUrl: String = "",
        onChunk: (String) -> Unit = {}
    ): Pair<Triple<String, Long, Long>, String?> = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            // 앱에서 중지하면 웹 AI의 생성도 멈춤
            if (Looper.myLooper() == Looper.getMainLooper()) cancelActiveRequest(key)
            else mainHandler.post { cancelActiveRequest(key) }
        }
        sendPrompt(
            key = key,
            kind = kind,
            url = url,
            prompt = prompt,
            conversationUrl = conversationUrl,
            onChunk = onChunk,
            onDone = { finalText, inTok, outTok ->
                if (cont.isActive) cont.resume(Triple(finalText, inTok, outTok) to null)
            },
            onError = { err ->
                if (cont.isActive) cont.resume(Triple("", 0L, 0L) to err)
            }
        )
    }

    override fun reload(key: String) {
        val wv = pool[key] ?: return
        // 답을 읽는 중에 다시 불러오면 감시 스크립트가 사라져 요청이 끝나지 않음 → 새로고침하지 않음
        if (isBusy(key)) {
            log("reload 건너뜀 key=$key (답변 중)")
            android.widget.Toast.makeText(context, "답을 받는 중이라 새로고침하지 않았습니다. 중지한 뒤 다시 눌러 주세요", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        wv.reload()
    }

    override fun goBack(key: String) {
        pool[key]?.let { if (it.canGoBack()) it.goBack() }
    }

    override fun flushCookies() {
        CookieManager.getInstance().flush()
    }

    /** 웹 화면의 모델 메뉴에서 모델 선택. 결과(JSON: picker/clicked/after/sample)를 onResult로 돌려주고 진단 로그에도 남김 */
    fun switchWebModel(key: String, modelName: String, onResult: (String) -> Unit = {}) {
        val wv = pool[key]
        if (wv == null) {
            onResult("{\"error\":\"nowebview\"}")
            return
        }
        val quoted = JSONObject.quote(modelName.lowercase())
        val reqId = "__swm_$key"
        val quotedReq = JSONObject.quote(reqId)
        val js = """
            (function() {
                $DEEP_QUERY_JS
                $FULL_CLICK_JS
                $PICKER_FIND_JS
                $MODEL_CONFIRM_JS
                $MODEL_MATCH_JS
                $MODEL_LIST_JS
                var target = $quoted;
                var res = { picker: null, clicked: null, after: '', sample: [] };
                function send() { try { window.MbtABridge.onChunk($quotedReq, JSON.stringify(res)); } catch(e) {} }
                $WAIT_JS
                // 앞서 확인하지 못하고 남은 확인창은 입력을 막으므로 먼저 닫음
                window.__mbtaListAbort = true;
                dismissModelConfirm();
                var matchTier = modelMatcher(target);
                var picker = null;
                var visBefore = null;
                function findBest() {
                    var items = queryAllDeep('[role="menuitem"], [role="option"], [role="menuitemradio"], li, button, div');
                    var best = null;
                    for (var j = 0; j < items.length; j++) {
                        var el = items[j];
                        if (visBefore.has(el) || !isShown(el)) continue;
                        if (el === picker || picker.contains(el) || el.contains(picker)) continue;
                        if (el.children && el.children.length > 4) continue;
                        var txt = (el.innerText || '').toLowerCase().trim();
                        if (!txt || txt.length > 60) continue;
                        var tier = matchTier(txt);
                        if (!tier) continue;
                        // 순위: 등급 → 역할 없는 일반 div 는 마지막 → 가장 짧은 텍스트
                        var divPen = (el.tagName === 'DIV' && !(el.getAttribute && el.getAttribute('role'))) ? 1 : 0;
                        var key = [tier, divPen, txt.length];
                        if (!best || key[0] < best.key[0] || (key[0] === best.key[0] && (key[1] < best.key[1] || (key[1] === best.key[1] && key[2] < best.key[2])))) {
                            best = { el: el, txt: txt, key: key, sig: txt + '/' + tier + '/' + divPen };
                        }
                    }
                    return best;
                }
                function menuOpen() {
                    return queryAllDeep('[role="menuitem"], [role="option"], [role="menuitemradio"]').some(function(e) { return !visBefore.has(e) && isShown(e); });
                }
                // 대화가 이어지는 세션은 모델을 누른 뒤 '모델을 변경하시겠습니까?' 확인창이 한 번 더 뜸
                function confirmPicked() { if (!res.confirmed && confirmModelChange(target)) res.confirmed = true; }
                function labelNowMatches() { var p = findPicker(); return !!p && matchTier(pickerLabel(p)) > 0; }
                function finish() {
                    if (!res.clicked) {
                        var items = queryAllDeep('[role="menuitem"], [role="option"], [role="menuitemradio"], li, button, div');
                        for (var q = 0; q < items.length && res.sample.length < 14; q++) {
                            var e2 = items[q];
                            if (visBefore.has(e2) || !isShown(e2)) continue;
                            if (e2.children && e2.children.length > 4) continue;
                            var t2 = (e2.innerText || '').trim().replace(/\s+/g, ' ');
                            if (t2 && t2.length <= 40) res.sample.push(t2);
                        }
                    }
                    // 메뉴가 남아 있으면 다음 전송의 입력이 막히므로 닫은 뒤 결과를 알림
                    closeModelMenu(picker, menuOpen);
                    waitFor(function(waited) { return waited >= 300 && !menuOpen() && labelNowMatches(); }, 700, 100, function() {
                        var p2 = findPicker();
                        res.after = p2 ? pickerLabel(p2).replace(/\s+/g, ' ').slice(0, 40) : '';
                        res.labelMatches = labelNowMatches();
                        send();
                    });
                }
                function choose(best) {
                    if (!best) { finish(); return; }
                    res.clicked = best.txt.replace(/\s+/g, ' ').slice(0, 40);
                    // 이미 선택된 모델은 누르지 않음 (눌러도 표시가 안 바뀌고 메뉴가 남을 수 있음)
                    if (isChecked(best.el)) { res.already = true; finish(); return; }
                    fullClick(best.el);
                    waitFor(function(waited) {
                        confirmPicked();
                        return waited >= 450 && !modelConfirmDialog() && labelNowMatches();
                    }, 1700, 150, finish);
                }
                // 모델 버튼이 늦게 그려지면 나타날 때까지 확인. 처음에는 확실한 버튼만 고름
                waitFor(function(waited) { return findPicker(waited < 1500); }, 3000, 150, function(found) {
                    if (!found) { res.error = 'nopicker'; send(); return; }
                    picker = found;
                    res.picker = pickerLabel(picker).replace(/\s+/g, ' ').slice(0, 40);
                    visBefore = snapshotVisible();
                    fullClick(picker);
                    var reclicked = false;
                    waitFor(whenStable(function(waited) {
                        var best = findBest();
                        // 첫 클릭이 먹지 않아 메뉴가 안 열렸으면 한 번만 다시 누름
                        if (!best && !reclicked && waited >= 1200 && !menuOpen()) { reclicked = true; fullClick(picker); }
                        // 메뉴 항목보다 먼저 보이는 일반 div 는 잠시 더 기다림
                        return best && (best.key[1] === 0 || waited >= 600) ? best : null;
                    }), 2500, 150, function(best) { choose(best || findBest()); });
                });
            })();
        """.trimIndent()
        pending[reqId] = PendingRequest(
            inputTokens = 0L,
            onChunk = { payload ->
                pending.remove(reqId)
                log("switchWebModel key=$key target=$modelName -> $payload")
                android.util.Log.i("MbtAModel", "switch target=$modelName -> $payload")
                onResult(payload)
            },
            onDone = { _, _, _ -> },
            onError = { _ -> }
        )
        wv.evaluateJavascript(js, null)
    }

    /** 모델 버튼의 글자만 읽어 modelName 인지 확인. 버튼을 못 찾거나 응답이 없으면 null */
    suspend fun webModelShown(key: String, modelName: String): Boolean? = withContext(Dispatchers.Main) {
        val wv = pool[key] ?: return@withContext null
        val quoted = JSONObject.quote(modelName.lowercase())
        val js = """
            (function() {
                $DEEP_QUERY_JS
                $PICKER_FIND_JS
                $MODEL_MATCH_JS
                var picker = findPicker();
                if (!picker) return null;
                var shown = modelMatcher($quoted)(pickerLabel(picker)) > 0;
                return shown;
            })();
        """.trimIndent()
        val result = CompletableDeferred<String>()
        wv.evaluateJavascript(js) { result.complete(it ?: "null") }
        val value = withTimeoutOrNull(1500L) { result.await() }
        android.util.Log.i("MbtAModel", "shown target=$modelName -> $value")
        when (value) { "true" -> true; "false" -> false; else -> null }
    }

    /** 웹 화면의 모델 메뉴를 열어 지금 고를 수 있는 모델 이름을 읽고 닫음. 이름은 저장하지 않으며, 읽지 못하면 빈 목록 */
    suspend fun listWebModels(
        key: String,
        url: String,
        efforts: Boolean = false,
        onEarly: (List<String>) -> Unit = {}
    ): List<String> = withContext(Dispatchers.Main) {
        val hasOwnList = listStore.models(listCacheKey(key, efforts)) != null
        val remembered = rememberedList(key, efforts)
        if (remembered != null) onEarly(remembered)
        // 전송·생성 중에는 메뉴를 열면 입력이 섞이거나 답변에 영향을 줄 수 있어 읽지 않음
        if (isAnswering(key)) return@withContext emptyList<String>()
        val label = if (efforts) "efforts" else "models"
        val openedAt = System.currentTimeMillis()
        // 기억해 둔 목록이 없고 화면이 열려 있으면, 새로고침 전에 지금 화면에서 먼저 읽어 보여줌
        val readOpenPage: suspend () -> Unit = {
            if (!hasOwnList && loadedUrls[key] == true && !isAnswering(key)) {
                val early = readModelMenu(key, efforts)
                log("refreshTiming key=$key by=$label 먼저 보여줌=${System.currentTimeMillis() - openedAt}ms count=${early.size}")
                if (early.isNotEmpty()) onEarly(early)
            }
        }
        userAction(key, url, label, readOpenPage) { fresh ->
            if (fresh) awaitModelButton(key)
            var names = readModelMenu(key, efforts)
            // 막 나타난 버튼은 아직 동작하지 않을 수 있어 다시 읽음. 로딩이 끝난 뒤 한 번 더 읽고도 없으면 포기
            val retryUntil = System.currentTimeMillis() + WebRefreshPolicy.LOAD_TIMEOUT_MS
            var triedAfterLoad = false
            while (names.isEmpty() && fresh && !triedAfterLoad && !isAnswering(key) &&
                System.currentTimeMillis() < retryUntil
            ) {
                triedAfterLoad = loadedUrls[key] == true
                kotlinx.coroutines.delay(if (triedAfterLoad) IdleWebViewPolicy.SETTLE_MS else 1500L)
                names = readModelMenu(key, efforts)
            }
            if (names.isEmpty()) logRenderState(key, "$label-empty") else saveList(key, efforts, names)
            names
        }
    }

    private suspend fun saveModelAliases(key: String, wv: WebView) {
        val raw = evaluate(wv, "window.__mbtaModelAlias || null", 1000L) ?: return
        val found = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val cacheKey = "alias:${key.substringBefore('#')}"
        val merged = listStore.models(cacheKey).orEmpty()
            .associate { it.substringBefore('\t') to it.substringAfter('\t') }.toMutableMap()
        found.keys().forEach { merged[it] = found.getString(it) }
        if (merged.isNotEmpty()) listStore.saveModels(cacheKey, merged.map { "${it.key}\t${it.value}" })
    }

    /** 저장된 선택이 용도 이름(Gemini)이면 웹 메뉴에서 읽은 모델 이름으로 보여줌 */
    override fun modelDisplayName(key: String, name: String): String =
        listStore.models("alias:${key.substringBefore('#')}")
            ?.firstOrNull { it.substringBefore('\t') == name }?.substringAfter('\t') ?: name

    private suspend fun readModelMenu(key: String, efforts: Boolean): List<String> {
        if (isAnswering(key)) return emptyList()
        val wv = pool[key] ?: return emptyList()
        val reqId = "__lwm_$key"
        val quotedReq = JSONObject.quote(reqId)
        val result = CompletableDeferred<String>()
        val js = """
            (function() {
                $DEEP_QUERY_JS
                $FULL_CLICK_JS
                $PICKER_FIND_JS
                $MODEL_LIST_JS
                $WAIT_JS
                var reported = false;
                function send(names) { if (reported) return; reported = true; try { window.MbtABridge.onChunk($quotedReq, JSON.stringify(names)); } catch(e) {} }
                var picker = null;
                var visBefore = null;
                function opened(selector) {
                    return queryAllDeep(selector).filter(function(e) { return !visBefore.has(e) && isShown(e); }).map(function(e) {
                        return { text: e.innerText || '', testId: (e.getAttribute('data-test-id') || '') + ' ' + (e.getAttribute('data-testid') || '') };
                    });
                }
                var wantEfforts = $efforts;
                var openedSubmenu = false;
                function read() {
                    if (wantEfforts) {
                        var found = effortNames(opened('[role="menuitemradio"], [role="option"], [role="menuitem"], button'));
                        // effort 가 하위 메뉴에 들어 있는 화면이면 한 번 열어 봄
                        if (!found.length && !openedSubmenu) openedSubmenu = openEffortSubmenu(visBefore);
                        return found;
                    }
                    var names = modelNames(opened('[role="menuitemradio"], [role="option"]'));
                    if (!names.length) names = modelNames(opened('[role="menuitem"]').filter(function(i) { return /gpt|o[0-9]|opus|sonnet|haiku|gemini/i.test(i.text); }));
                    return names;
                }
                function close() { closeModelMenu(picker, function() { return opened('[role="menuitemradio"], [role="option"], [role="menuitem"]').length > 0; }); }
                function finish(names) { close(); send(names); }
                function menuOpen() { return opened('[role="menuitemradio"], [role="option"], [role="menuitem"]').length > 0; }
                window.__mbtaListAbort = false;
                waitFor(function(waited) { return findPicker(waited < 2500); }, 8000, 200, function(found) {
                    // 기다리는 사이에 전송·전환이 시작됐으면 메뉴를 열지 않음
                    if (!found || window.__mbtaListAbort) { send([]); return; }
                    picker = found;
                    visBefore = snapshotVisible();
                    fullClick(picker);
                    var reclicked = false;
                    // 연속 두 번 같은 목록이 읽히면 다 그려진 것으로 봄
                    waitFor(whenStable(function(waited) {
                        var names = read();
                        if (!names.length && !reclicked && waited >= 1500 && !menuOpen()) { reclicked = true; fullClick(picker); }
                        return names.length ? { sig: names.join('|'), names: names } : null;
                    }), 3000, 150, function(result) { finish(result ? result.names : read()); });
                });
            })();
        """.trimIndent()
        pending[reqId] = PendingRequest(
            inputTokens = 0L,
            onChunk = { payload -> result.complete(payload) },
            onDone = { _, _, _ -> },
            onError = { _ -> }
        )
        wv.evaluateJavascript(js, null)
        val payload = withTimeoutOrNull(14000L) { result.await() }
        pending.remove(reqId)
        log("listWebModels key=$key efforts=$efforts -> $payload")
        if (!efforts) saveModelAliases(key, wv)
        return runCatching {
            val arr = org.json.JSONArray(payload ?: "[]")
            List(arr.length()) { arr.getString(it) }
        }.getOrDefault(emptyList())
    }

    /**
     * 웹 입력칸에 /query 를 넣어 / 메뉴(명령·스킬) 이름을 지금 화면에서 읽음. 저장해 두지 않고 부를 때마다 새로 읽음.
     * 폰에 연결된 세션의 웹은 / 만으로는 기본 명령만 보여주고 스킬은 이름을 넣어야 나옴.
     * 새로고침하지 않으며 작성 중인 글이 있으면 건드리지 않음. 읽지 못하면 빈 목록.
     */
    override suspend fun listWebCommands(key: String, url: String, query: String): List<String> = withContext(Dispatchers.Main) {
        if (isAnswering(key)) return@withContext emptyList<String>()
        ensureLoaded(key, url)
        if (loadedUrls[key] != true || isAnswering(key) || hasWebQuestion(key)) return@withContext emptyList<String>()
        lockFor(key).withLock {
            activate(key)
            try {
                // 읽기 시작하면 입력이 바뀌어도 끝까지 마침 (넣은 글을 지운 뒤에 다음 검색이 시작되게)
                withContext(NonCancellable) { readCommandMenu(key, query) }
            } finally {
                deactivate(key)
            }
        }
    }

    private suspend fun readCommandMenu(key: String, query: String): List<String> {
        val wv = pool[key] ?: return emptyList()
        val reqId = "__lwc_$key"
        val quotedReq = JSONObject.quote(reqId)
        val quotedQuery = JSONObject.quote(query)
        val result = CompletableDeferred<String>()
        val js = """
            (function() {
                $DEEP_QUERY_JS
                $WAIT_JS
                function send(names) { try { window.MbtABridge.onChunk($quotedReq, JSON.stringify(names)); } catch(e) {} }
                function textOf(e) { return (e.value !== undefined ? e.value : e.innerText || '').trim(); }
                var box = queryAllDeep('.ProseMirror[contenteditable="true"], [contenteditable="true"], textarea')
                    .filter(function(e) { return e.getClientRects().length > 0; })[0];
                if (!box || textOf(box)) { send([]); return; }
                window.__mbtaListAbort = false;
                var lastSig = '', sameSince = 0, latest = [];
                function read() {
                    return queryAllDeep('[role="menu"] [role="menuitem"], [role="listbox"] [role="option"]')
                        .map(function(i) { return (i.innerText || '').trim().split('\n')[0].replace(/^\//, ''); })
                        .filter(function(n) { return /^[A-Za-z0-9][A-Za-z0-9_:.-]*$/.test(n); });
                }
                var query = $quotedQuery;
                var typed = '/';
                box.focus();
                document.execCommand('insertText', false, '/');
                // / 로 메뉴가 열린 뒤 검색어를 이어 넣음
                if (query) setTimeout(function() {
                    if (window.__mbtaListAbort || textOf(box) !== typed) return;
                    typed += query;
                    box.focus();
                    document.execCommand('insertText', false, query);
                }, 300);
                // 스킬은 기본 명령보다 늦게 붙을 수 있어 목록이 1초 동안 그대로일 때까지 기다림
                waitFor(function(waited) {
                    if (window.__mbtaListAbort) { latest = []; return true; }
                    // 검색어를 넣기 전의 목록은 읽지 않음
                    latest = typed === '/' + query ? read() : [];
                    var sig = latest.join('|');
                    if (sig !== lastSig) { lastSig = sig; sameSince = waited; }
                    return latest.length && waited - sameSince >= 1000;
                }, 6000, 200, function() {
                    // 내가 넣은 글만 지움 (그사이 다른 글이 들어왔으면 그대로 둠)
                    if (textOf(box) === typed) {
                        box.focus();
                        document.execCommand('selectAll');
                        document.execCommand('delete');
                    }
                    send(latest);
                });
            })();
        """.trimIndent()
        pending[reqId] = PendingRequest(
            inputTokens = 0L,
            onChunk = { payload -> result.complete(payload) },
            onDone = { _, _, _ -> },
            onError = { _ -> }
        )
        wv.evaluateJavascript(js, null)
        val payload = withTimeoutOrNull(9000L) { result.await() }
        pending.remove(reqId)
        log("listWebCommands key=$key -> $payload")
        return runCatching {
            val arr = org.json.JSONArray(payload ?: "[]")
            List(arr.length()) { arr.getString(it) }.distinct()
        }.getOrDefault(emptyList())
    }

    /** claude.ai/code 모델 메뉴 하단 '노력(effort)' 항목을 눌러 적용 (낮음/중간/높음/엑스트라/최대) */
    fun switchWebEffort(key: String, effort: String, onResult: (String) -> Unit = {}) {
        val wv = pool[key]
        if (wv == null) {
            onResult("{\"error\":\"nowebview\"}")
            return
        }
        // 웹에서 읽은 글자를 그대로 찾되, 예전에 저장한 영어 값과 화면 언어가 달라도 맞도록 같은 뜻을 함께 찾음
        val wanted = effort.trim().lowercase()
        val cands = listOf(
            listOf("낮음", "low"),
            listOf("중간", "보통", "medium"),
            listOf("높음", "high"),
            listOf("엑스트라", "extra", "xhigh", "extra high"),
            listOf("최대", "max")
        ).firstOrNull { wanted in it } ?: listOf(wanted)
        val arr = cands.joinToString(",") { JSONObject.quote(it) }
        val reqId = "__swe_$key"
        val quotedReq = JSONObject.quote(reqId)
        val js = """
            (function() {
                $DEEP_QUERY_JS
                var cands = [$arr];
                $FULL_CLICK_JS
                $PICKER_FIND_JS
                $MODEL_LIST_JS
                $WAIT_JS
                var res = { picker: null, clicked: null, after: '', sample: [] };
                function send() { try { window.MbtABridge.onChunk($quotedReq, JSON.stringify(res)); } catch(e) {} }
                var picker = null;
                var visBefore = null;
                var DIALOGS = '[role="alertdialog"], [role="dialog"]';
                var dialogsBefore = [];
                // 전환 뒤에 새로 뜬 확인 창(취소 버튼이 있는 것)은 입력을 막으므로 취소로 닫고 글을 남김
                function dismissNewDialog() {
                    var ds = queryAllDeep(DIALOGS);
                    for (var i = 0; i < ds.length; i++) {
                        var d = ds[i];
                        if (dialogsBefore.indexOf(d) !== -1 || !isShown(d)) continue;
                        var bs = d.querySelectorAll('button');
                        for (var b = 0; b < bs.length; b++) {
                            if (/^(취소|cancel)$/i.test((bs[b].innerText || '').trim())) {
                                res.dialog = (d.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 120);
                                bs[b].click();
                                return true;
                            }
                        }
                    }
                    return false;
                }
                function clickEffort() {
                    var items = queryAllDeep('[role="menuitem"], [role="option"], [role="menuitemradio"], li, button, div');
                    var best = null;
                    for (var j = 0; j < items.length; j++) {
                        var el = items[j];
                        if (visBefore.has(el) || !isShown(el)) continue;
                        if (el.children && el.children.length > 4) continue;
                        if (picker && (el === picker || picker.contains(el) || el.contains(picker))) continue;
                        var txt = (menuLines(el.innerText)[0] || '').toLowerCase();
                        if (!txt) continue;
                        for (var k = 0; k < cands.length; k++) {
                            if (txt === cands[k] || (txt.indexOf(cands[k]) === 0 && txt.length - cands[k].length <= 6)) {
                                var found = { el: el, txt: txt, rank: effortRank(el), length: (el.innerText || '').length };
                                // 여러 항목을 감싼 바깥 영역도 첫 줄이 같으므로, 실제 항목 → 버튼 → 글이 가장 짧은 것 순서
                                if (!best || found.rank < best.rank || (found.rank === best.rank && found.length < best.length)) best = found;
                                break;
                            }
                        }
                    }
                    if (!best) return false;
                    res.clicked = best.txt.slice(0, 40);
                    fullClick(best.el);
                    return true;
                }
                function effortRank(el) {
                    if (/^(menuitem|menuitemradio|option)$/.test(el.getAttribute('role') || '')) return 0;
                    return el.tagName === 'BUTTON' ? 1 : 2;
                }
                function finish() {
                    if (!res.clicked) {
                        var items = queryAllDeep('[role="menuitem"], [role="option"], [role="menuitemradio"], li, button, div');
                        for (var q = 0; q < items.length && res.sample.length < 14; q++) {
                            var e2 = items[q];
                            if (visBefore.has(e2) || !isShown(e2)) continue;
                            if (e2.children && e2.children.length > 4) continue;
                            var t2 = (e2.innerText || '').trim().replace(/\s+/g, ' ');
                            if (t2 && t2.length <= 40) res.sample.push(t2);
                        }
                    }
                    function menuOpen() {
                        return queryAllDeep('[role="menuitem"], [role="option"], [role="menuitemradio"]').some(function(e) { return !visBefore.has(e) && isShown(e); });
                    }
                    if (dismissNewDialog()) { res.clicked = null; res.error = 'dialog'; }
                    // 메뉴가 남아 있으면 다음 전송의 입력이 막히므로 닫은 뒤 결과를 알림
                    else if (picker) closeModelMenu(picker, menuOpen);
                    setTimeout(function() {
                        var p2 = findPicker();
                        res.after = p2 ? pickerLabel(p2).replace(/\s+/g, ' ').slice(0, 40) : '';
                        send();
                    }, 400);
                }
                window.__mbtaListAbort = true;
                waitFor(function(waited) { return findPicker(waited < 1500); }, 3000, 150, function(found) {
                    if (!found) { res.error = 'nopicker'; send(); return; }
                    picker = found;
                    res.picker = pickerLabel(picker).replace(/\s+/g, ' ').slice(0, 40);
                    visBefore = snapshotVisible();
                    dialogsBefore = queryAllDeep(DIALOGS).filter(isShown);
                    fullClick(picker);
                    var openedSubmenu = false;
                    waitFor(function(waited) {
                        if (waited < 150) return false;
                        if (clickEffort()) return true;
                        if (!openedSubmenu && waited >= 450) openedSubmenu = openEffortSubmenu(visBefore);
                        return false;
                    }, 2500, 150, function() { setTimeout(finish, 300); });
                });
            })();
        """.trimIndent()
        pending[reqId] = PendingRequest(
            inputTokens = 0L,
            onChunk = { payload ->
                pending.remove(reqId)
                log("switchWebEffort key=$key effort=$effort -> $payload")
                onResult(payload)
            },
            onDone = { _, _, _ -> },
            onError = { _ -> }
        )
        wv.evaluateJavascript(js, null)
    }

    override fun currentUrl(key: String): String? = pool[key]?.url

    override fun pageTitle(key: String): String? = pool[key]?.title

    /** 세션 삭제 시 해당 세션 전용 WebView 해제 */
    override fun releaseWebView(key: String) {
        pendingSendRunnables.remove(key)?.let { mainHandler.removeCallbacks(it) }
        sendReloadedKeys.remove(key)
        injectedReqByKey.remove(key)
        // 기다리는 쪽(sendPromptSuspend)이 끝나도록 오류로 알림. 알리지 않으면 전송 중 상태가 남음
        activeReqByKey.remove(key)?.let { reqId ->
            lastProgressAt.remove(reqId)
            pending.remove(reqId)?.let { req -> mainHandler.post { req.onError("웹 창을 닫아 요청을 중단했습니다.") } }
        }
        sleptUrls.remove(key)
        lastUsedAt.remove(key)
        val wv = pool.remove(key) ?: return
        loadedUrls.remove(key)
        loadedAtMs.remove(key)
        loadFailedKeys.remove(key)
        targetUrls.remove(key)
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.destroy()
    }

    fun clickWebActionButton(key: String, label: String, onResult: (Boolean) -> Unit = {}) =
        clickWebActionButtonImpl(key, label, onResult)

    override fun fetchClaudeWebUsagePercent(key: String, onResult: (Int?, String, Long, Long) -> Unit) =
        fetchClaudeWebUsagePercentImpl(key, onResult)

    override fun fetchChatGptWebUsagePercent(key: String, onResult: (Int?, String) -> Unit) =
        fetchChatGptWebUsagePercentImpl(key, onResult)

    override fun fetchGeminiWebUsagePercent(key: String, onResult: (Int?, String, Long, Long) -> Unit) =
        fetchGeminiWebUsagePercentImpl(key, onResult)

    override fun fetchCodeSessionOffline(key: String, sessionId: String, onResult: (Boolean?) -> Unit) =
        fetchCodeSessionOfflineImpl(key, sessionId, onResult)

    override fun fetchWebSessionMessages(
        key: String,
        kind: ConnectionKind,
        url: String,
        agentName: String,
        forceReload: Boolean,
        passive: Boolean,
        onResult: (List<com.mbta.app.model.ChatMessage>) -> Unit
    ) = fetchWebSessionMessagesImpl(key, kind, url, agentName, forceReload, passive, onResult)

    fun fetchWebSessions(
        key: String,
        kind: ConnectionKind = ConnectionKind.GEMINI_WEB,
        url: String = "",
        isWanted: () -> Boolean = { true },
        passive: Boolean = false,
        onPartial: (List<ExternalSessionItem>) -> Unit = {},
        onResult: (List<ExternalSessionItem>) -> Unit
    ) = fetchWebSessionsImpl(key, kind, url, isWanted, passive, onPartial, onResult)

    override suspend fun refreshAndFetchSessions(
        key: String,
        kind: ConnectionKind,
        url: String,
        onEarly: (List<ExternalSessionItem>) -> Unit
    ): List<ExternalSessionItem> = refreshAndFetchSessionsImpl(key, kind, url, onEarly)

    fun readWebQuestion(key: String, onResult: (String?) -> Unit) =
        readWebQuestionImpl(key, onResult)

    fun skipWebQuestion(key: String, onResult: (Boolean) -> Unit) =
        skipWebQuestionImpl(key, onResult)

    fun answerWebQuestion(key: String, question: String, optionIndices: List<Int>, freeText: String, onResult: (Boolean) -> Unit) =
        answerWebQuestionImpl(key, question, optionIndices, freeText, onResult)

    fun dumpSidebarDiagnostics(key: String, onResult: (String) -> Unit) =
        dumpSidebarDiagnosticsImpl(key, onResult)

    override fun fetchWebAccountName(key: String, kind: ConnectionKind, url: String, onResult: (String) -> Unit) =
        fetchWebAccountNameImpl(key, kind, url, onResult)

    override fun checkLoginStatus(
        key: String,
        kind: ConnectionKind,
        url: String,
        onResult: (Boolean) -> Unit
    ) = checkLoginStatusImpl(key, kind, url, onResult)

    fun destroyAll() {
        mainHandler.removeCallbacks(idleSweep)
        hiddenHost = null
        activeViews.clear()
        refreshStartedAt.clear()
        backgroundScope.coroutineContext.cancelChildren()
        sendTargets.clear()
        listReadAtMs.clear()
        sendHolds.clear()
        actionLocks.clear()
        sleptUrls.clear()
        lastUsedAt.clear()
        lastProgressAt.clear()
        pendingSendRunnables.values.forEach { mainHandler.removeCallbacks(it) }
        watchdogs.values.forEach { mainHandler.removeCallbacks(it.second) }
        watchdogs.clear()
        pendingSendRunnables.clear()
        sendReloadedKeys.clear()
        injectedReqByKey.clear()
        pending.clear()
        pool.values.forEach { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
        }
        pool.clear()
    }

    /** 앱이 포그라운드로 돌아올 때 풀의 WebView 타이머·렌더링을 다시 켬 */
    fun resumeAll() {
        pool.values.forEach { wv ->
            runCatching {
                wv.onResume()
                wv.resumeTimers()
            }
        }
    }

    /** 앱이 백그라운드로 갈 때 작업 중이 아닌 WebView 의 렌더링을 일시정지해 배터리 소모를 줄임 */
    fun pauseIdle() {
        pool.forEach { (key, wv) ->
            if (!isAnswering(key) && key !in fastKeys) {
                runCatching { wv.onPause() }
            }
        }
    }

    suspend fun insertWhileAnswering(key: String, kindName: String, prompt: String): Boolean {
        val wv = pool[key] ?: return false
        val reqId = activeReqByKey[key] ?: return false
        val insertId = UUID.randomUUID().toString()
        evaluate(wv, buildInsertJs(insertId, kindName, prompt), 5000L)
        val readJs = "(function(){var s=window.__mbtaInsert;return s&&s.id===${JSONObject.quote(insertId)}?s.result:'GONE';})()"
        var result = ""
        var waited = 0L
        var queuedNotified = false
        while (result.isEmpty() && waited < 35_000L) {
            delay(400L)
            result = evaluate(wv, readJs, 5000L)?.toString().orEmpty().trim('"').takeIf { it != "null" }.orEmpty()
            if (result == "QUEUED") {
                if (!queuedNotified) {
                    queuedNotified = true
                    android.widget.Toast.makeText(context, "웹에 전달했어요. 지금 답이 끝나면 이어서 표시됩니다", android.widget.Toast.LENGTH_LONG).show()
                }
                // 웹이 글을 대화에 올릴 때까지는 시간 제한 없이 기다림. 그 사이 요청이 끝나면 전달된 것으로 처리 (다시 보내지 않음)
                result = if (pending.containsKey(reqId)) "" else "OK"
            } else {
                waited += 400L
            }
        }
        log("insertWhileAnswering key=$key result=${result.ifEmpty { "TIMEOUT" }}")
        return result == "OK"
    }

}
