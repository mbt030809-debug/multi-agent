package com.mbta.app.webview

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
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

data class ExternalSessionItem(
    val id: String,
    val title: String,
    val url: String = "",
    val updatedAt: Long = 0L,
    val updatedLabel: String = ""
)

class HeadlessWebBridge(
    private val context: Context,
    private val onFileChooserRequested: (Intent, ValueCallback<Array<Uri>>) -> Unit
) {
    private val pool = mutableMapOf<String, WebView>()
    private val loadedUrls = mutableMapOf<String, Boolean>()
    private val loadedAtMs = mutableMapOf<String, Long>()
    /** 마지막으로 사용한 시각 — 유휴 WebView 휴면 판정용 */
    private val lastUsedAt = mutableMapOf<String, Long>()
    /** 휴면시킨 WebView 의 마지막 주소 — 다시 만들 때 같은 대화를 연다 */
    private val sleptUrls = mutableMapOf<String, String>()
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
    private val listStore = WebListStore(java.io.File(context.noBackupFilesDir, "web-lists.json"))
    /** 창별 마지막 전송의 연결 종류·주소 — 답변 뒤 목록을 읽을 때 사용 */
    private val sendTargets = mutableMapOf<String, Pair<ConnectionKind, String>>()
    /** 목록별로 마지막에 읽은 시각 — 답변마다 메뉴를 열지 않게 함 */
    private val listReadAtMs = mutableMapOf<String, Long>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val logs = ArrayDeque<String>()

    init {
        // adb(무선 디버깅) 승인된 기기에서만 접근 가능한 WebView 원격 디버깅 (DOM/전송 버튼 구조 확인용)
        runCatching { WebView.setWebContentsDebuggingEnabled(true) }
    }

    private fun log(msg: String) {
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

    private data class PendingRequest(
        val inputTokens: Long,
        val onChunk: (String) -> Unit,
        val onDone: (String, Long, Long) -> Unit,
        val onError: (String) -> Unit
    )

    private val pending = mutableMapOf<String, PendingRequest>()
    /** Claude Code 웹 대화 기록을 받을 곳 (페이지의 비동기 결과가 onCodeLog 로 돌아옴) */
    private val codeLogWaiters = java.util.concurrent.ConcurrentHashMap<String, (String) -> Unit>()
    private val activeReqByKey = mutableMapOf<String, String>()
    /** 진단용: 화면에 뜬 질문 카드의 구조. 모양이 달라질 때마다 저장 (진단 로그에 함께 복사) */
    private val cardDumps = ArrayDeque<String>()

    private fun captureQuestionCard(wv: WebView) {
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
    private val loadFailedKeys = mutableSetOf<String>()

    init {
        mainHandler.postDelayed({ idleSweep.run() }, IdleWebViewPolicy.SWEEP_MS)
    }

    /** 렌더러 종료 등으로 WebView 가 풀에서 사라졌을 때 호출 (세션 키). 외부 캐시 무효화용 */
    var onWebViewDropped: ((String) -> Unit)? = null
    /** 웹 자동화가 로그인 필요(NEED_LOGIN)를 보고했을 때 호출 (세션 키) */
    var onNeedLogin: ((String) -> Unit)? = null

    fun cancelActiveRequest(key: String) {
        pendingSendRunnables.remove(key)?.let { mainHandler.removeCallbacks(it) }
        val reqId = activeReqByKey.remove(key)
        if (reqId != null) { pending.remove(reqId); lastProgressAt.remove(reqId) }
        val wv = pool[key] ?: return
        val js = """
            (function() {
                try {
                    if (Array.isArray(window.__mbtaTimers)) {
                        window.__mbtaTimers.forEach(function(t) { clearTimeout(t); clearInterval(t); });
                    }
                    window.__mbtaTimers = [];
                    window.__mbtaReqId = null;
                    $DEEP_QUERY_JS
                    $siteJs
                    var stopBtn = mbtaSite('').stopButton();
                    if (stopBtn) stopBtn.click();
                } catch(e) {}
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    /** 웹 화면에서 긁어온 텍스트의 아이콘 폰트 글리프(사설 영역 문자)와 낱자 한자 줄을 제거 */
    private fun cleanWebText(raw: String): String {
        if (raw.startsWith("__")) return raw
        return WebTextCleaner.clean(raw)
    }

    private inner class JsBridge {
        @JavascriptInterface
        fun onChunk(requestId: String, text: String) {
            mainHandler.post {
                lastProgressAt[requestId] = System.currentTimeMillis()
                pending[requestId]?.onChunk?.invoke(cleanWebText(text))
            }
        }

        @JavascriptInterface
        fun onDone(requestId: String, finalText: String) {
            mainHandler.post {
                log("onDone req=$requestId len=${finalText.length}")
                lastProgressAt.remove(requestId)
                activeReqByKey.entries.firstOrNull { it.value == requestId }?.let { touch(it.key) }
                val req = pending.remove(requestId) ?: return@post
                val cleaned = cleanWebText(finalText)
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
                activeReqByKey.entries.firstOrNull { it.value == requestId }?.let { touch(it.key) }
                if (code == "NEED_LOGIN") {
                    activeReqByKey.entries.firstOrNull { it.value == requestId }?.key?.let { onNeedLogin?.invoke(it) }
                }
                val req = pending.remove(requestId) ?: return@post
                req.onError(message)
            }
        }
    }

    /** 메인 프레임 로드 실패: 진행 중 요청이 있으면 오류로 끝내고 로드 상태를 미완료로 둠 */
    private fun markLoadFailed(key: String, msg: String) {
        loadFailedKeys.add(key)
        loadedUrls[key] = false
        val reqId = activeReqByKey.remove(key) ?: return
        val req = pending.remove(reqId) ?: return
        req.onError(msg)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreateWebView(key: String, requestedUrl: String): WebView {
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
                    }
                    log("onPageFinished key=$key url=$loadedUrl failed=${key in loadFailedKeys}")
                    refreshStartedAt.remove(key)?.let {
                        log("refreshTiming key=$key 로딩 끝=${System.currentTimeMillis() - it}ms")
                    }
                    CookieManager.getInstance().flush()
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
                    markLoadFailed(key, "페이지 로드 실패: 웹 렌더러가 종료되었습니다")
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

    private fun lockFor(key: String): Mutex = actionLocks.getOrPut(key) { Mutex() }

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
    private suspend fun <T> userAction(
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

    private fun touch(key: String) {
        lastUsedAt[key] = System.currentTimeMillis()
    }

    private fun isBusy(key: String): Boolean =
        pendingSendRunnables.containsKey(key) || activeReqByKey[key]?.let { pending.containsKey(it) } == true

    fun setViewState(viewed: Set<String>, keepAlive: Set<String>) {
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

    fun setFastCheck(key: String, fast: Boolean) {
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
    fun prewake(key: String, url: String) {
        getOrCreateWebView(key, url)
    }

    /** AI 웹마다 다른 읽기·작업 중·중지 규칙 */
    private val siteJs: String by lazy { context.assets.open("web-sites.js").bufferedReader().use { it.readText() } }

    /** 웹이 지금 작업 중이면 {tasks, name, elapsed} JSON, 아니면 null. 누가 시작한 작업이든 웹 화면의 상태를 읽음 */
    fun readWebActivity(key: String, onResult: (String?) -> Unit) {
        val wv = pool[key] ?: return onResult(null)
        wv.evaluateJavascript("(function() { try { $DEEP_QUERY_JS $siteJs $ACTIVITY_JS return webActivity(); } catch (e) { return ''; } })();") { raw ->
            val json = runCatching { org.json.JSONTokener(raw.orEmpty()).nextValue() as? String }.getOrNull()
            onResult(json?.ifBlank { null })
        }
    }

    /** 앱이 화면에 없던 시간은 답이 멈춘 시간으로 세지 않음. 돌아온 때부터 다시 잼 */
    fun restartStallClocks() {
        val now = System.currentTimeMillis()
        lastProgressAt.keys.toList().forEach { lastProgressAt[it] = now }
    }

    /** 이 세션(서브 대화 포함)의 웹 답변이 안내 기준 이상 멈춰 있으면 멈춘 초, 아니면 0 */
    fun stalledSeconds(sessionId: String): Long {
        val now = System.currentTimeMillis()
        val stalledMs = activeReqByKey.entries
            .filter { it.key.substringAfter('#', "").substringBefore('~') == sessionId && pending.containsKey(it.value) }
            .mapNotNull { entry -> lastProgressAt[entry.value]?.let { now - it } }
            .maxOrNull() ?: 0L
        return if (stalledMs >= IdleWebViewPolicy.STALL_NOTICE_MS) stalledMs / 1000L else 0L
    }

    /** 작업이 끝나고 쓰지 않는 WebView 를 닫아 메모리·CPU 를 돌려줌 (대화 주소는 기억) */
    private fun sleepIdleWebViews() {
        val now = System.currentTimeMillis()
        pool.keys.toList()
            .filter {
                IdleWebViewPolicy.shouldSleep(
                    // 보고 있는 세션의 웹은 닫지 않음 (눈알·전송 때 처음부터 다시 불러오지 않게)
                    it in keepAliveKeys || it in activeViews || (appForeground && it in viewedKeys),
                    isAnswering(it),
                    now - (lastUsedAt[it] ?: now)
                )
            }
            .forEach { key ->
                val lastUrl = pool[key]?.url.orEmpty()
                val loadOk = loadedUrls[key] == true
                log("sleepWebView key=$key url=$lastUrl")
                releaseWebView(key)
                if (loadOk && lastUrl.startsWith("http")) sleptUrls[key] = lastUrl
                onWebViewDropped?.invoke(key)
            }
    }

    private val idleSweep = object : Runnable {
        override fun run() {
            runCatching { sleepIdleWebViews() }
            mainHandler.postDelayed(this, IdleWebViewPolicy.SWEEP_MS)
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
    private fun anyViewOf(connKey: String): WebView? =
        pool[connKey] ?: pool.entries.firstOrNull { it.key.startsWith("$connKey#") && loadedUrls[it.key] == true }?.value

    /** 숨은 호스트를 등록하고 이미 열려 있는 창을 모두 붙임 (여기서는 새 창을 만들지 않음) */
    fun bindHiddenHost(host: FrameLayout) {
        hiddenHost = host
        pool.values.forEach { wv ->
            if (wv.parent !== host) {
                (wv.parent as? ViewGroup)?.removeView(wv)
                host.addView(wv)
            }
        }
    }

    fun attachToHiddenHost(host: FrameLayout, key: String, url: String) {
        val wv = getOrCreateWebView(key, url)
        if (wv.parent !== host) {
            (wv.parent as? ViewGroup)?.removeView(wv)
            host.addView(wv)
        }
    }

    fun navigateIfNeeded(key: String, desiredUrl: String): Boolean {
        val wv = pool[key] ?: return false
        if (desiredUrl.isBlank()) return false
        val cur = wv.url.orEmpty().trimEnd('/')
        val target = desiredUrl.trimEnd('/')
        if (cur == target) return false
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
        withContext(Dispatchers.Main) { awaitComposer(key, url, conversationUrl) }
        val wv = getOrCreateWebView(key, url)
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
                    function hasAttachmentPreview() {
                        var sels = 'img[src^="blob:"], img[src^="data:image/"], [data-test-id*="image-preview"], [data-test-id*="file-preview"], .file-preview, [aria-label*="Remove attachment" i], [aria-label*="첨부" i][aria-label*="삭제"], [aria-label*="제거"]';
                        var els = queryAllDeep(sels);
                        for (var i = 0; i < els.length; i++) {
                            var r = els[i].getBoundingClientRect();
                            if (r.width > 12 && r.height > 12) return true;
                        }
                        return false;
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
        val previewAfterPaste = suspendCancellableCoroutine<Boolean> { cont ->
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

        if (previewAfterPaste || firstRes == "input_ok") {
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
                pendingAutoUploadUris.remove(key)
                return true
            }
        }
        pendingAutoUploadUris.remove(key)
        return firstRes == "paste_drop_sent"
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
        // 모델 목록을 읽으려고 버튼을 기다리는 중이면, 전송 도중에 메뉴가 열리지 않게 중단
        wv.evaluateJavascript("window.__mbtaListAbort = true;", null)
        val navigated = if (conversationUrl.isNotBlank()) navigateIfNeeded(key, conversationUrl) else false
        val reqId = UUID.randomUUID().toString()
        // 같은 WebView에서 진행 중이던 이전 요청은 새 요청이 타이머를 정리하므로 끝나지 않음 → 오류로 종료시켜 대기 상태로 남지 않게 함
        activeReqByKey[key]?.let { oldId ->
            pending.remove(oldId)?.let { old -> mainHandler.post { old.onError("새 요청이 시작되어 이전 요청을 중단했습니다.") } }
        }
        activeReqByKey[key] = reqId
        log("sendPrompt key=$key kind=${kind.name} navigated=$navigated loaded=${loadedUrls[key]} wvUrl=${wv.url}")
        val estInput = ceil(prompt.length / 3.0).toLong().coerceAtLeast(1L)
        pending[reqId] = PendingRequest(estInput, onChunk, onDone, onError)

        val ready = !navigated && loadedUrls[key] == true
        // 같은 key 의 이전 지연 전송은 새 요청으로 대체되므로 취소 (이전 프롬프트가 뒤늦게 주입되지 않게)
        pendingSendRunnables.remove(key)?.let { mainHandler.removeCallbacks(it) }
        var waitedMs = 0L
        val sendRunnable = object : Runnable {
            var settled = ready
            override fun run() {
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
                touch(key)
                lastProgressAt[reqId] = System.currentTimeMillis()
                wv.evaluateJavascript(buildAutomationJs(reqId, kind.name, prompt, checkIntervalFor(key)), null)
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

    fun reload(key: String) {
        pool[key]?.reload()
    }

    fun goBack(key: String) {
        pool[key]?.let { if (it.canGoBack()) it.goBack() }
    }

    fun flushCookies() {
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
                if (!shown) console.log('MbtAModel label=' + pickerLabel(picker).replace(/\s+/g, ' ').slice(0, 60));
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
    fun modelDisplayName(key: String, name: String): String =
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
    suspend fun listWebCommands(key: String, url: String, query: String): List<String> = withContext(Dispatchers.Main) {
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

    fun currentUrl(key: String): String? = pool[key]?.url

    /** 세션 삭제 시 해당 세션 전용 WebView 해제 */
    fun releaseWebView(key: String) {
        pendingSendRunnables.remove(key)?.let { mainHandler.removeCallbacks(it) }
        activeReqByKey.remove(key)?.let { pending.remove(it); lastProgressAt.remove(it) }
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

    fun clickWebActionButton(key: String, label: String, onResult: (Boolean) -> Unit = {}) {
        val slept = sleptUrls[key]
        if (pool[key] == null && slept != null) {
            getOrCreateWebView(key, slept)
            mainHandler.postDelayed({ clickWebActionButton(key, label, onResult) }, 6000L)
            return
        }
        touch(key)
        val wv = pool[key]
        if (wv == null) {
            onResult(false)
            return
        }
        val norm = label.trim().lowercase()
        val candidates = when (norm) {
            "허용" -> listOf("허용", "allow", "allow once", "approve", "run")
            "허용 안 함", "거부" -> listOf("허용 안 함", "거부", "deny", "don't allow", "do not allow", "reject")
            "항상 허용" -> listOf("항상 허용", "always allow", "allow always")
            else -> listOf(norm)
        }
        val candJson = org.json.JSONArray(candidates).toString()
        val js = """
            (function() {
                try {
                    $DEEP_QUERY_JS
                    var cands = $candJson;
                    var btns = queryAllDeep('button, [role="button"]');
                    // 승인은 되돌릴 수 없어 이름이 정확히 같은 버튼만 누름
                    for (var i = btns.length - 1; i >= 0; i--) {
                        var b = btns[i];
                        if (b.disabled || b.getAttribute('aria-disabled') === 'true') continue;
                        var r = b.getBoundingClientRect();
                        if (r.width <= 0 || r.height <= 0) continue;
                        var t = ((b.innerText || b.textContent || b.getAttribute('aria-label') || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
                        if (!t || t.length > 40) continue;
                        for (var j = 0; j < cands.length; j++) {
                            var c = cands[j];
                            if (t === c) {
                                b.scrollIntoView({block: 'center'});
                                b.click();
                                return '1';
                            }
                        }
                    }
                    return '0';
                } catch(e) { return '0'; }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js) { res ->
            val ok = res?.contains("1") == true
            log("clickWebActionButton($key, '$label') -> $ok")
            onResult(ok)
        }
    }

    fun fetchClaudeWebUsagePercent(key: String, onResult: (Int?, String, Long, Long) -> Unit) {
        val wv = anyViewOf(key)
        if (wv == null) {
            onResult(null, "", 0L, 0L)
            return
        }
        val js = """
            (function() {
                try {
                    fetch('/api/organizations', { credentials: 'include' })
                        .then(function(r) { return r.ok ? r.json() : null; })
                        .then(function(orgs) {
                            if (!orgs || !orgs.length) return null;
                            var orgId = orgs[0].uuid || orgs[0].id;
                            if (!orgId) return null;
                            return fetch('/api/organizations/' + orgId + '/usage', { credentials: 'include' })
                                .then(function(r2) { return r2.ok ? r2.json() : null; });
                        })
                        .then(function(data) {
                            if (!data) return;
                            var h5 = data.five_hour && typeof data.five_hour.utilization === 'number' ? Math.max(0, Math.min(100, Math.round(100 - data.five_hour.utilization))) : null;
                            var d7 = data.seven_day && typeof data.seven_day.utilization === 'number' ? Math.max(0, Math.min(100, Math.round(100 - data.seven_day.utilization))) : null;
                            if (h5 === null && d7 === null) return;
                            var primary = h5 !== null ? h5 : d7;
                            var parts = [];
                            if (h5 !== null) parts.push('5시간 ' + h5 + '%');
                            if (d7 !== null) parts.push('주간 ' + d7 + '%');
                            var r5 = data.five_hour && data.five_hour.resets_at ? (new Date(data.five_hour.resets_at).getTime() || 0) : 0;
                            var r7 = data.seven_day && data.seven_day.resets_at ? (new Date(data.seven_day.resets_at).getTime() || 0) : 0;
                            var payload = primary + '|' + parts.join(' · ') + '|' + r5 + '|' + r7;
                            window.MbtABridge && window.MbtABridge.onChunk('__usage_' + '$key', payload);
                        })
                        .catch(function(){});
                } catch(e) {}
            })();
        """.trimIndent()
        val usageReqId = "__usage_$key"
        pending[usageReqId] = PendingRequest(
            inputTokens = 0L,
            onChunk = { payload ->
                pending.remove(usageReqId)
                val parts = payload.split("|")
                val remPct = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 100)
                val lbl = parts.getOrNull(1).orEmpty().ifBlank { "Claude 계정" }
                val r5 = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                val r7 = parts.getOrNull(3)?.toLongOrNull() ?: 0L
                onResult(remPct, lbl, r5, r7)
            },
            onDone = { _, _, _ -> },
            onError = { _ -> }
        )
        wv.evaluateJavascript(js, null)
    }

    fun fetchChatGptWebUsagePercent(key: String, onResult: (Int?, String) -> Unit) {
        val wv = anyViewOf(key)
        if (wv == null) {
            onResult(null, "")
            return
        }
        val js = """
            (function() {
                try {
                    fetch('/backend-api/wham/usage', { credentials: 'include' })
                        .then(function(r) { return r.ok ? r.json() : null; })
                        .then(function(data) {
                            if (data && data.rate_limit) {
                                var rl = data.rate_limit;
                                var p = rl.primary_window && typeof rl.primary_window.used_percent === 'number' ? Math.max(0, Math.min(100, Math.round(100 - rl.primary_window.used_percent))) : null;
                                var s = rl.secondary_window && typeof rl.secondary_window.used_percent === 'number' ? Math.max(0, Math.min(100, Math.round(100 - rl.secondary_window.used_percent))) : null;
                                if (p !== null || s !== null) {
                                    var primary = p !== null ? p : s;
                                    var parts = [];
                                    if (p !== null) parts.push('5시간 ' + p + '%');
                                    if (s !== null) parts.push('주간 ' + s + '%');
                                    window.MbtABridge && window.MbtABridge.onChunk('__usage_' + '$key', primary + '|' + parts.join(' · '));
                                    return;
                                }
                            }
                            return fetch('/backend-api/conversation_limit', { credentials: 'include' })
                                .then(function(r2) { return r2.ok ? r2.json() : null; })
                                .then(function(d2) {
                                    if (d2 && typeof d2.remaining === 'number' && typeof d2.limit === 'number' && d2.limit > 0) {
                                        var pct = Math.max(0, Math.min(100, Math.round((d2.remaining / d2.limit) * 100)));
                                        window.MbtABridge && window.MbtABridge.onChunk('__usage_' + '$key', pct + '|' + d2.remaining + '/' + d2.limit + ' 남음');
                                    }
                                });
                        })
                        .catch(function(){});
                } catch(e) {}
            })();
        """.trimIndent()
        val usageReqId = "__usage_$key"
        pending[usageReqId] = PendingRequest(
            inputTokens = 0L,
            onChunk = { payload ->
                pending.remove(usageReqId)
                val parts = payload.split("|", limit = 2)
                val remPct = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 100)
                val lbl = parts.getOrNull(1).orEmpty().ifBlank { "ChatGPT 계정" }
                onResult(remPct, lbl)
            },
            onDone = { _, _, _ -> },
            onError = { _ -> }
        )
        wv.evaluateJavascript(js, null)
    }

    /**
     * Gemini 웹(gemini.google.com/usage) 페이지를 백그라운드 WebView 로 열어
     * 현재 사용량(5시간)·주간 한도(%) 및 초기화 시각을 읽는다.
     */
    fun fetchGeminiWebUsagePercent(key: String, onResult: (Int?, String, Long, Long) -> Unit) {
        mainHandler.post {
            val wv = WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                anyViewOf(key)?.settings?.userAgentString?.let { settings.userAgentString = it }
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            }
            var finished = false
            fun finish(pct: Int?, lbl: String, r5: Long, r7: Long) {
                if (finished) return
                finished = true
                runCatching { wv.stopLoading(); wv.destroy() }
                onResult(pct, lbl, r5, r7)
            }
            mainHandler.postDelayed({ finish(null, "", 0L, 0L) }, 18_000L)

            fun pollUsageText(attempt: Int) {
                if (finished) return
                val js = "(function(){ return document.body ? document.body.innerText : ''; })()"
                wv.evaluateJavascript(js) { raw ->
                    if (finished) return@evaluateJavascript
                    val text = runCatching {
                        org.json.JSONTokener(raw).nextValue()?.toString().orEmpty()
                    }.getOrDefault("")
                    val parsed = parseGeminiUsageText(text)
                    if (parsed != null) {
                        finish(parsed.first, parsed.second, parsed.third, parsed.fourth)
                    } else if (attempt < 8) {
                        mainHandler.postDelayed({ pollUsageText(attempt + 1) }, 1000L)
                    } else {
                        finish(null, "", 0L, 0L)
                    }
                }
            }

            wv.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!finished) mainHandler.postDelayed({ pollUsageText(0) }, 800L)
                }
            }
            wv.loadUrl("https://gemini.google.com/usage")
        }
    }

    private data class GeminiUsageQuad(val first: Int, val second: String, val third: Long, val fourth: Long)

    private fun parseGeminiUsageText(text: String): GeminiUsageQuad? {
        if (text.isBlank()) return null
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var curUsed: Int? = null
        var weekUsed: Int? = null
        var curResetMs = 0L
        var weekResetMs = 0L
        var section = "" // "cur" | "week"

        val pctRegex = Regex("""(\d{1,3})\s*%\s*(?:사용됨|used)""", RegexOption.IGNORE_CASE)
        for (line in lines) {
            when {
                line.contains("현재 사용량") || line.contains("Current usage", ignoreCase = true) -> section = "cur"
                line.contains("주간 한도") || line.contains("Weekly limit", ignoreCase = true) -> section = "week"
            }
            val pm = pctRegex.find(line)
            if (pm != null) {
                val u = pm.groupValues[1].toIntOrNull()?.coerceIn(0, 100)
                if (u != null) {
                    if (section == "week") weekUsed = u
                    else if (section == "cur") curUsed = u
                }
            }
            if (line.contains("초기화") || line.contains("Resets", ignoreCase = true)) {
                val ms = parseKoreanOrEnglishResetTime(line)
                if (ms > 0L) {
                    if (section == "week") weekResetMs = ms
                    else if (section == "cur") curResetMs = ms
                }
            }
        }
        if (curUsed == null && weekUsed == null) return null
        val h5 = curUsed?.let { 100 - it }
        val d7 = weekUsed?.let { 100 - it }
        val primary = h5 ?: d7 ?: return null
        val parts = buildList {
            if (h5 != null) add("5시간 ${h5}%")
            if (d7 != null) add("주간 ${d7}%")
        }
        return GeminiUsageQuad(primary, parts.joinToString(" · "), curResetMs, weekResetMs)
    }

    private fun parseKoreanOrEnglishResetTime(line: String): Long {
        val now = java.util.Calendar.getInstance()
        val cal = java.util.Calendar.getInstance()
        val dateMatch = Regex("""(\d{1,2})월\s*(\d{1,2})일""").find(line)
        val timeMatch = Regex("""(오전|오후|AM|PM)?\s*(\d{1,2}):(\d{2})""", RegexOption.IGNORE_CASE).find(line)
            ?: return 0L
        val ampm = timeMatch.groupValues[1].trim().uppercase()
        var hour = timeMatch.groupValues[2].toIntOrNull() ?: return 0L
        val minute = timeMatch.groupValues[3].toIntOrNull() ?: return 0L
        if (ampm == "오후" || ampm == "PM") {
            if (hour < 12) hour += 12
        } else if (ampm == "오전" || ampm == "AM") {
            if (hour == 12) hour = 0
        }
        cal.set(java.util.Calendar.HOUR_OF_DAY, hour)
        cal.set(java.util.Calendar.MINUTE, minute)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        if (dateMatch != null) {
            val month = (dateMatch.groupValues[1].toIntOrNull() ?: return 0L) - 1
            val day = dateMatch.groupValues[2].toIntOrNull() ?: return 0L
            cal.set(java.util.Calendar.MONTH, month)
            cal.set(java.util.Calendar.DAY_OF_MONTH, day)
            if (cal.timeInMillis < now.timeInMillis - 24L * 3600_000L) {
                cal.add(java.util.Calendar.YEAR, 1)
            }
        } else if (cal.timeInMillis <= now.timeInMillis) {
            cal.add(java.util.Calendar.DAY_OF_MONTH, 1)
        }
        return cal.timeInMillis
    }

    /**
     * Claude Code 웹 세션의 대화 전체를 기록 API 로 읽음. 읽지 못하면 null (화면 읽기로 대신함).
     * onlyNew: 지난 확인 뒤 새 기록이 없으면 빈 목록
     */
    private fun readCodeLog(wv: WebView, sessionId: String, onlyNew: Boolean, agentName: String, onResult: (List<com.mbta.app.model.ChatMessage>?) -> Unit) {
        val token = UUID.randomUUID().toString()
        codeLogWaiters[token] = { json ->
            if (json == "null") onResult(null) else onResult(parseFetchedMessages(json, agentName))
        }
        mainHandler.postDelayed({ codeLogWaiters.remove(token)?.invoke("null") }, 10_000L)
        val js = """
            (function() {
                try {
                    $CODE_LOG_JS
                    codeLog('$sessionId', function(list, changed) {
                        var log = window.__mbtaCodeLog;
                        var fresh = !!log && log.polledId !== log.lastId;
                        if (list && $onlyNew) log.polledId = log.lastId;
                        window.MbtABridge.onCodeLog('$token', !list ? 'null' : JSON.stringify(($onlyNew && !fresh) ? [] : list.slice(-40)));
                    });
                } catch (e) { window.MbtABridge.onCodeLog('$token', 'null'); }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    /** 이 창의 Claude Code 세션이 컴퓨터(Termux)와 끊겼는지. 창이 없거나 읽지 못하면 null */
    fun fetchCodeSessionOffline(key: String, sessionId: String, onResult: (Boolean?) -> Unit) {
        val wv = pool[key] ?: return onResult(null)
        val token = UUID.randomUUID().toString()
        codeLogWaiters[token] = { answer -> onResult(answer.toBooleanStrictOrNull()) }
        mainHandler.postDelayed({ codeLogWaiters.remove(token)?.invoke("null") }, 10_000L)
        val js = """
            (function() {
                try {
                    $CODE_LOG_JS
                    codeOffline('$sessionId', function(offline) { window.MbtABridge.onCodeLog('$token', String(offline)); });
                } catch (e) { window.MbtABridge.onCodeLog('$token', 'null'); }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    /** 페이지가 돌려준 [{role, content}] JSON 을 대화 글로 */
    private fun parseFetchedMessages(json: String, agentName: String): List<com.mbta.app.model.ChatMessage> {
        val list = mutableListOf<com.mbta.app.model.ChatMessage>()
        try {
            val arr = org.json.JSONArray(json)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val content = obj.optString("content").trim()
                if (content.isBlank()) continue
                val role = if (obj.optString("role") == "user") com.mbta.app.model.MessageRole.USER else com.mbta.app.model.MessageRole.ASSISTANT
                list.add(
                    com.mbta.app.model.ChatMessage(
                        id = "${com.mbta.app.model.FROM_LOG_ID_PREFIX}${UUID.randomUUID()}",
                        role = role,
                        content = content,
                        agentName = if (role == com.mbta.app.model.MessageRole.ASSISTANT) agentName else ""
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    fun fetchWebSessionMessages(
        key: String,
        kind: ConnectionKind,
        url: String,
        agentName: String,
        forceReload: Boolean = false,
        // 보고 있는 동안의 확인: 열려 있는 화면을 그대로 한 번 읽음 (창 만들기·이동·새로고침·재시도·로그 없음). 항상 onResult 를 부름
        passive: Boolean = false,
        onResult: (List<com.mbta.app.model.ChatMessage>) -> Unit
    ) {
        val expectedPath = runCatching { Uri.parse(url).path.orEmpty() }.getOrDefault("")
        val wv = if (!passive) getOrCreateWebView(key, url) else {
            val open = pool[key]
            if (open == null || loadedUrls[key] != true || isAnswering(key) || lockFor(key).isLocked ||
                !open.url.orEmpty().contains(expectedPath)
            ) {
                onResult(emptyList())
                return
            }
            open
        }
        val navigated = !passive && navigateIfNeeded(key, url)
        val reloaded = if (!passive && !navigated && forceReload) {
            loadedUrls[key] = false
            log("fetchWebSessionMessages reload key=$key url=$url")
            mainHandler.post { wv.reload() }
            true
        } else false
        val delayMs = if (passive) 0L else if (navigated || reloaded) 1800L else 300L
        val codeWebFetch = kind == ConnectionKind.REMOTE_WEB && url.contains("claude.ai", ignoreCase = true)
        val js = """
            (function() {
                try {
                    // 반복 확인: 화면의 글이 지난번과 같으면 대화를 다시 읽지 않음
                    if ($passive) {
                        var size = ((document.body && document.body.textContent) || '').length;
                        if (window.__mbtaPollSize === size) return '[]';
                        window.__mbtaPollSize = size;
                    }
                    $DEEP_QUERY_JS
                    var scrollers = queryAllDeep('infinite-scroller, .chat-history, main, [role="main"]');
                    for (var s = 0; s < scrollers.length; s++) {
                        try { scrollers[s].scrollTop = scrollers[s].scrollHeight; } catch(se) {}
                    }
                    $ROW_TEXT_JS
                    $siteJs
                    var out = mbtaSite('${kind.name}').messages();
                    return JSON.stringify(out.slice(-40));
                } catch(e) { return '[]'; }
            })();
        """.trimIndent()
        var stableReads = 0
        var lastCount = -1
        var lastTail = ""
        // Claude Code 웹은 대화 기록 API 를 먼저 씀 (화면은 보이는 곳 근처만 그려 긴 답이 빠짐)
        val codeSessionId = if (codeWebFetch) Regex("/code/(session_[A-Za-z0-9]+)").find(url)?.groupValues?.get(1) else null
        var codeLogTried = codeSessionId == null
        fun attemptFetch(attempt: Int) {
            val curWvUrl = wv.url.orEmpty()
            // Wait for reload/navigation onPageFinished before reading DOM so we never read stale pre-reload DOM
            if ((navigated || reloaded) && loadedUrls[key] != true && attempt < 18) {
                mainHandler.postDelayed({ attemptFetch(attempt + 1) }, 500L)
                return
            }
            if (expectedPath.isNotBlank() && !curWvUrl.contains(expectedPath) && attempt < 18) {
                mainHandler.postDelayed({ attemptFetch(attempt + 1) }, 600L)
                return
            }
            if (!codeLogTried && codeSessionId != null) {
                readCodeLog(wv, codeSessionId, onlyNew = passive, agentName = agentName) { found ->
                    if (found != null && (passive || found.isNotEmpty())) {
                        if (!passive) log("fetchWebSessionMessages codeLog key=$key count=${found.size}")
                        onResult(found)
                    } else {
                        codeLogTried = true
                        attemptFetch(attempt)
                    }
                }
                return
            }
            wv.evaluateJavascript(js) { raw ->
                val list = mutableListOf<com.mbta.app.model.ChatMessage>()
                try {
                    val cleaned = raw?.trim()?.let {
                        if (it.startsWith("\"") && it.endsWith("\"")) {
                            org.json.JSONTokener(it).nextValue().toString()
                        } else it
                    } ?: "[]"
                    val arr = org.json.JSONArray(cleaned)
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val roleStr = obj.optString("role")
                        val content = obj.optString("content").trim()
                        if (content.isBlank()) continue
                        val role = if (roleStr == "user") com.mbta.app.model.MessageRole.USER else com.mbta.app.model.MessageRole.ASSISTANT
                        list.add(
                            com.mbta.app.model.ChatMessage(
                                id = "msg_${UUID.randomUUID()}",
                                role = role,
                                content = content,
                                agentName = if (role == com.mbta.app.model.MessageRole.ASSISTANT) agentName else ""
                            )
                        )
                    }
                } catch (_: Exception) {}
                if (passive) {
                    onResult(list)
                    return@evaluateJavascript
                }
                val tailSig = list.lastOrNull()?.content.orEmpty()
                // 새로 열었거나 새로고침한 화면은 내용이 다 뜨기 전일 수 있어 두 번 같게 읽힐 때까지 기다림
                if (list.isNotEmpty() && (reloaded || navigated)) {
                    if (list.size == lastCount && tailSig == lastTail) {
                        stableReads++
                    } else {
                        lastCount = list.size
                        lastTail = tailSig
                        stableReads = 0
                    }
                    if (stableReads < 1 && attempt < 16) {
                        mainHandler.postDelayed({ attemptFetch(attempt + 1) }, 700L)
                        return@evaluateJavascript
                    }
                }
                if (list.isNotEmpty() || attempt >= 18) {
                    log("fetchWebSessionMessages key=$key url=$curWvUrl count=${list.size} attempt=$attempt reloaded=$reloaded")
                    onResult(list)
                } else {
                    mainHandler.postDelayed({ attemptFetch(attempt + 1) }, 600L)
                }
            }
        }
        mainHandler.postDelayed({ attemptFetch(0) }, delayMs)
    }

    fun fetchWebSessions(
        key: String,
        kind: ConnectionKind = ConnectionKind.GEMINI_WEB,
        url: String = "",
        isWanted: () -> Boolean = { true },
        passive: Boolean = false,
        onPartial: (List<ExternalSessionItem>) -> Unit = {},
        onResult: (List<ExternalSessionItem>) -> Unit
    ) {
        val wv = pool[key] ?: if (url.isNotBlank()) getOrCreateWebView(key, url) else null
        if (wv == null) {
            onResult(emptyList())
            return
        }

        val scrapeJs = """
            (function() {
                try {
                    $DEEP_QUERY_JS
                    var seen = {};
                    var out = [];
                    var iconWords = /^(chat_bubble|chat_bubble_outline|more_vert|more_horiz|push_pin|keep|edit|delete|auto_awesome|spark|menu|close|add|search|history|chevron_right|expand_more|forum|chat|comment|star|pin|open_in_new|content_copy|share)$/i;

                    function cleanTitle(raw) {
                        if (!raw) return '';
                        var lines = raw.split(/\r?\n/).map(function(l) { return l.trim(); }).filter(function(l) {
                            if (!l) return false;
                            if (iconWords.test(l)) return false;
                            if (/^[\u200B-\u200D\uFEFF\uE000-\uF8FF]+$/.test(l)) return false;
                            return true;
                        });
                        var joined = lines.join(' ').replace(/\s+/g, ' ').trim();
                        if (/^[0-9a-f\-_]{14,}$/i.test(joined)) return '';
                        return joined;
                    }

                    function findTimeLabel(el) {
                        try {
                            var tEl = el.querySelector && el.querySelector('time');
                            if (tEl) {
                                var txt = (tEl.innerText || tEl.getAttribute('datetime') || '').trim();
                                if (txt) return txt;
                            }
                            var cur = el;
                            for (var up = 0; up < 5 && cur; up++) {
                                var prev = cur.previousElementSibling;
                                var steps = 0;
                                while (prev && steps < 6) {
                                    var tag = (prev.tagName || '').toLowerCase();
                                    var cls = (prev.className || '').toString().toLowerCase();
                                    if (/^h[1-6]$/.test(tag) || prev.getAttribute('role') === 'heading' || /date|group|section|header|time|label|title/.test(cls)) {
                                        var htxt = (prev.innerText || '').replace(/\s+/g, ' ').trim();
                                        if (htxt && htxt.length <= 32 && /(오늘|어제|지난|최근|이번|전|년|월|일|today|yesterday|previous|last|recent|week|month|ago|202\d)/i.test(htxt)) {
                                            return htxt;
                                        }
                                    }
                                    prev = prev.previousElementSibling;
                                    steps++;
                                }
                                cur = cur.parentElement;
                            }
                        } catch(e) {}
                        return '';
                    }

                    function extractTitleFromEl(el) {
                        var titleSelectors = ['.conversation-title', '[data-test-id="conversation-title"]', '.title', '.truncate', 'span[dir="auto"]', 'div[dir="auto"]'];
                        for (var s = 0; s < titleSelectors.length; s++) {
                            try {
                                var sub = el.querySelector && el.querySelector(titleSelectors[s]);
                                if (sub) {
                                    var ct = cleanTitle(sub.innerText || sub.textContent || '');
                                    if (ct) return ct;
                                }
                            } catch(e) {}
                        }
                        var direct = cleanTitle(el.innerText || '');
                        if (direct) return direct;
                        var aria = cleanTitle(el.getAttribute && (el.getAttribute('aria-label') || el.getAttribute('title')) || '');
                        return aria;
                    }

                    var links = queryAllDeep('a[href]');
                    // 아무것도 누르지 않고 읽을 때는 대화 본문의 링크가 섞이지 않게 사이드바 영역만 봄
                    var navOnly = $passive;
                    function inNav(el) {
                        for (var cur = el; cur; cur = cur.parentElement || (cur.getRootNode && cur.getRootNode().host)) {
                            if (cur.tagName === 'NAV' || cur.tagName === 'ASIDE' || (cur.getAttribute && cur.getAttribute('role') === 'navigation')) return true;
                        }
                        return false;
                    }
                    for (var i = 0; i < links.length; i++) {
                        if (navOnly && !inNav(links[i])) continue;
                        var href = links[i].href || '';
                        if (!/(\/c\/[^\/?#]+|\/chat\/[^\/?#]+|\/app\/[^\/?#]+|\/r\/[^\/?#]+|\/gem\/[^\/?#]+\/[^\/?#]+|\/code\/(?:sessions?\/)?(?:session_)?[A-Za-z0-9_-]{8,})/.test(href)) continue;
                        if (/\/(new|settings|pricing|login|signin|about|faq|updates|extensions|gems)(\/|$|\?)/i.test(href)) continue;
                        if (seen[href]) continue;
                        var title = extractTitleFromEl(links[i]);
                        if (!title) continue;
                        seen[href] = true;
                        out.push({
                            id: href,
                            title: title.slice(0, 80),
                            url: href,
                            updatedLabel: findTimeLabel(links[i])
                        });
                        if (out.length >= 25) break;
                    }
                    return JSON.stringify(out);
                } catch(e) { return '[]'; }
            })();
        """.trimIndent()

        val openSidebarJs = """
            (function() {
                try {
                    $DEEP_QUERY_JS
                    function isVisible(el) {
                        if (!el) return false;
                        try {
                            var st = window.getComputedStyle(el);
                            if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                            var r = el.getBoundingClientRect();
                            return r.width > 0 && r.height > 0;
                        } catch(e) { return true; }
                    }
                    var selectors = [
                        '[data-testid="sidebar-compact-trigger"]',
                        'button[data-test-id="side-nav-menu-button"]',
                        'side-nav-menu-button button',
                        'button[data-testid="open-sidebar-button"]',
                        'button[data-testid="sidebar-toggle"]',
                        'button[data-testid="menu-button"]',
                        'button[aria-label*="Main menu" i]',
                        'button[aria-label*="기본 메뉴"]',
                        'button[aria-label*="Open sidebar" i]',
                        'button[aria-label*="사이드바 열기"]',
                        'button[aria-label*="사이드바"]',
                        'button[aria-label*="sidebar" i]',
                        'button[aria-label*="내비게이션"]',
                        'button[aria-label*="navigation" i]',
                        'button[aria-label*="메뉴"]',
                        'button[aria-label*="menu" i]'
                    ];
                    for (var i = 0; i < selectors.length; i++) {
                        var els = queryAllDeep(selectors[i]);
                        for (var j = 0; j < els.length; j++) {
                            var el = els[j];
                            if (!isVisible(el)) continue;
                            var lbl = ((el.getAttribute('aria-label') || '') + ' ' + (el.innerText || '')).toLowerCase();
                            if (/close|닫기|more|옵션|settings|설정|account|계정|profile|프로필/.test(lbl)) continue;
                            var expanded = el.getAttribute('aria-expanded');
                            if (expanded === 'true') return 'already_open';
                            el.click();
                            return 'clicked:' + selectors[i];
                        }
                    }
                    var icons = queryAllDeep('mat-icon, span.google-symbols, span.material-symbols-outlined');
                    for (var k = 0; k < icons.length; k++) {
                        var txt = (icons[k].innerText || icons[k].textContent || '').trim().toLowerCase();
                        if (txt === 'menu' || txt === 'side_navigation' || txt === 'dock_to_right') {
                            var btn = icons[k].closest ? icons[k].closest('button, [role="button"]') : icons[k].parentElement;
                            if (btn && isVisible(btn)) {
                                btn.click();
                                return 'clicked_icon:' + txt;
                            }
                        }
                    }
                    return 'not_found';
                } catch(e) { return 'err:' + e; }
            })();
        """.trimIndent()

        // Claude Code 웹은 /code/ 세션만 (일반 채팅 링크가 섞여 나오는 것 방지)
        val codeOnly = kind == ConnectionKind.REMOTE_WEB && url.contains("claude.ai/code", ignoreCase = true)
        fun parseResult(raw: String?): List<ExternalSessionItem> {
            val list = mutableListOf<ExternalSessionItem>()
            try {
                val cleaned = raw?.trim()?.let {
                    if (it.startsWith("\"") && it.endsWith("\"")) {
                        org.json.JSONTokener(it).nextValue().toString()
                    } else it
                } ?: "[]"
                val arr = org.json.JSONArray(cleaned)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val title = obj.optString("title").trim()
                    if (title.isBlank()) continue
                    if (codeOnly && !obj.optString("url").contains("/code/")) continue
                    list.add(
                        ExternalSessionItem(
                            id = obj.optString("id"),
                            title = title,
                            url = obj.optString("url"),
                            updatedLabel = obj.optString("updatedLabel")
                        )
                    )
                }
            } catch (_: Exception) {}
            return list
        }

        if (passive) {
            wv.evaluateJavascript(scrapeJs) { raw -> onResult(parseResult(raw)) }
            return
        }

        val startedAt = System.currentTimeMillis()
        var loadedSeenAt: Long? = null
        var sidebarDone = false
        var sidebarTriedAt = 0L
        var clickedBeforeLoad = false
        var lastCount = -1

        // 페이지가 열리기 전에는 포기하지 않고, 열린 뒤에도 목록이 그려질 때까지 더 기다림
        fun pollScrape() {
            if (!isWanted()) return
            // 그사이 창이 닫혔거나 새로 만들어졌으면 이 창에서는 더 읽지 않음
            if (pool[key] !== wv) {
                log("fetchWebSessions key=$key 창이 바뀌어 중단")
                onResult(emptyList())
                return
            }
            touch(key) // 읽는 동안 휴면하지 않게
            wv.evaluateJavascript(scrapeJs) { raw ->
                val list = parseResult(raw)
                val now = System.currentTimeMillis()
                if (loadedSeenAt == null && loadedUrls[key] == true) loadedSeenAt = now
                val afterLoad = loadedSeenAt?.let { now - it }
                // 로딩 중인 화면은 목록이 그려지는 중일 수 있어 개수가 두 번 같을 때 받음
                val ready = SessionListWait.isReady(list.size, lastCount, loadedUrls[key] == true)
                lastCount = list.size
                // 로딩 중에 누른 목록 버튼이 동작하지 않았을 수 있어, 로딩 뒤에도 비어 있으면 한 번만 다시 누름
                if (clickedBeforeLoad && list.isEmpty() && afterLoad != null && afterLoad >= SessionListWait.REOPEN_AFTER_LOAD_MS) {
                    clickedBeforeLoad = false
                    sidebarDone = false
                }
                if (ready || SessionListWait.giveUp(now - startedAt, afterLoad, key in loadFailedKeys)) {
                    log("fetchWebSessions key=$key kind=${kind.name} waited=${now - startedAt}ms afterLoad=$afterLoad found=${list.size}")
                    onResult(list)
                } else {
                    if (list.isNotEmpty()) onPartial(list)
                    val mayOpenSidebar = afterLoad != null || now - startedAt >= SessionListWait.SIDEBAR_BEFORE_LOAD_MS
                    if (mayOpenSidebar && !sidebarDone && now - sidebarTriedAt >= SessionListWait.SIDEBAR_RETRY_MS) {
                        sidebarTriedAt = now
                        wv.evaluateJavascript(openSidebarJs) { openRes ->
                            log("fetchWebSessions autoOpenSidebar key=$key res=$openRes")
                            // 한 번 눌렀거나 이미 열려 있으면 다시 누르지 않음 (다시 누르면 닫힘)
                            if (openRes != null && (openRes.contains("clicked") || openRes.contains("already_open"))) {
                                sidebarDone = true
                                if (loadedSeenAt == null && openRes.contains("clicked")) clickedBeforeLoad = true
                            }
                        }
                    }
                    mainHandler.postDelayed({ pollScrape() }, SessionListWait.STEP_MS)
                }
            }
        }

        mainHandler.postDelayed({ pollScrape() }, if (loadedUrls[key] == true) 50L else SessionListWait.STEP_MS)
    }

    /** 기존 세션 목록을 연 경우: 웹을 활성화·새로고침한 뒤 목록을 읽음 */
    suspend fun refreshAndFetchSessions(
        key: String,
        kind: ConnectionKind,
        url: String,
        onEarly: (List<ExternalSessionItem>) -> Unit = {}
    ): List<ExternalSessionItem> = withContext(Dispatchers.Main) {
        val remembered = listStore.sessions(key)
        if (remembered != null) onEarly(remembered)
        var shown = remembered.orEmpty()
        // 읽히는 대로 전의 목록 위에 끼워 넣어 보여줌
        val showPartial: (List<ExternalSessionItem>) -> Unit = { partial ->
            val merged = SessionListMerge.merge(shown, partial)
            if (merged != shown) {
                shown = merged
                onEarly(merged)
            }
        }
        val readOpenPage: suspend () -> Unit = {
            if (loadedUrls[key] == true) {
                val early = withTimeoutOrNull(EARLY_SESSIONS_MS) { awaitSessions(key, kind, url, showPartial) }.orEmpty()
                if (early.isNotEmpty()) showPartial(early)
            }
        }
        userAction(key, url, "sessions", readOpenPage) {
            val read = awaitSessions(key, kind, url, showPartial)
            if (read.isEmpty()) return@userAction read
            // 로딩이 끝난 화면에서 읽었으면 전체 목록으로 바꿔 삭제·이름 변경까지 반영
            val result = if (loadedUrls[key] == true) read else SessionListMerge.merge(shown, read)
            listStore.saveSessions(key, result)
            result
        }
    }

    private suspend fun awaitSessions(
        key: String,
        kind: ConnectionKind,
        url: String,
        onPartial: (List<ExternalSessionItem>) -> Unit
    ): List<ExternalSessionItem> {
        val result = CompletableDeferred<List<ExternalSessionItem>>()
        try {
            fetchWebSessions(key, kind, url, isWanted = { !result.isCancelled }, onPartial = onPartial) { result.complete(it) }
            return result.await()
        } finally {
            // 목록을 닫으면 읽기도 멈춤
            if (!result.isCompleted) result.cancel()
        }
    }

    /** claude.ai/code 등 웹 화면에 떠 있는 AI 질문 카드(번호 선택지 + 건너뛰기)를 읽어 JSON으로 반환. 없으면 null */
    fun readWebQuestion(key: String, onResult: (String?) -> Unit) {
        val wv = pool[key]
        if (wv == null) {
            onResult(null)
            return
        }
        captureQuestionCard(wv)
        val js = """
            (function() {
                try {
                    $DEEP_QUERY_JS
                    $QUESTION_CARD_JS
                    var card = questionCard();
                    if (!card) return '';
                    return JSON.stringify({
                        web: true,
                        question: card.question,
                        multiSelect: card.multiSelect,
                        options: card.options.map(function(o) { return { label: o.label, description: o.description }; })
                    });
                } catch(e) { return ''; }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js) { raw ->
            val cleaned = runCatching { org.json.JSONTokener(raw.orEmpty()).nextValue() as? String }.getOrNull().orEmpty()
            onResult(cleaned.ifBlank { null })
        }
    }

    /** 웹 질문 카드의 '건너뛰기' 버튼을 눌러 질문을 건너뜀 (원본 AI가 건너뛴 것을 알 수 있도록) */
    fun skipWebQuestion(key: String, onResult: (Boolean) -> Unit) {
        val wv = pool[key]
        if (wv == null) {
            onResult(false)
            return
        }
        val js = """
            (function() {
                try {
                    $DEEP_QUERY_JS
                    $FULL_CLICK_JS
                    var btns = queryAllDeep('button, [role="button"]');
                    for (var i = 0; i < btns.length; i++) {
                        var t = (btns[i].innerText || '').trim();
                        if (/^(건너뛰기|skip)$/i.test(t)) { fullClick(btns[i]); return 'clicked'; }
                    }
                    return 'nocard';
                } catch(e) { return 'err'; }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js) { raw -> onResult(raw?.trim('"') == "clicked") }
    }

    /**
     * 웹 질문 카드에 답함. question 은 사용자가 본 질문이며, 웹의 카드가 다른 질문이면 아무것도 누르지 않음.
     * 카드가 사라지거나 다음 질문으로 바뀐 것을 확인해야 성공.
     */
    fun answerWebQuestion(key: String, question: String, optionIndices: List<Int>, freeText: String, onResult: (Boolean) -> Unit) {
        val wv = pool[key]
        if (wv == null) {
            onResult(false)
            return
        }
        val quotedQuestion = JSONObject.quote(question)
        val quotedText = JSONObject.quote(freeText)
        val idxArr = optionIndices.joinToString(",")
        val reqId = "__ans_$key"
        val quotedReq = JSONObject.quote(reqId)
        val js = """
            (function() {
                try {
                    $DEEP_QUERY_JS
                    $FULL_CLICK_JS
                    $QUESTION_CARD_JS
                    function report(result) {
                        try { window.MbtABridge.onChunk($quotedReq, JSON.stringify(result)); } catch(e) {}
                    }
                    $ANSWER_FLOW_JS
                    runAnswer($quotedQuestion, [$idxArr], $quotedText);
                    return 'started';
                } catch(e) { return 'err:' + e; }
            })();
        """.trimIndent()
        val result = CompletableDeferred<String>()
        pending[reqId] = PendingRequest(
            inputTokens = 0L,
            onChunk = { payload -> result.complete(payload) },
            onDone = { _, _, _ -> },
            onError = { _ -> }
        )
        backgroundScope.launch {
            wv.evaluateJavascript(js) { raw ->
                if (raw?.trim('"') != "started") result.complete(JSONObject().put("status", raw.orEmpty()).toString())
            }
            val payload = withTimeoutOrNull(15_000L) { result.await() }
            pending.remove(reqId)
            val json = runCatching { JSONObject(payload.orEmpty()) }.getOrNull()
            val status = json?.optString("status") ?: "timeout"
            log("answerWebQuestion key=$key 선택=[$idxArr] 직접입력=${freeText.length}자 결과=$status 단계=${json?.optJSONArray("steps")}")
            if (status != "ok") captureQuestionCard(wv)
            onResult(status == "ok")
        }
    }

    /** 세션 목록이 비었을 때 원인 파악용: 현재 페이지의 링크/사이드바 요소를 텍스트로 덤프 */
    fun dumpSidebarDiagnostics(key: String, onResult: (String) -> Unit) {
        val wv = pool[key]
        if (wv == null) {
            onResult("WebView 없음 (key=$key)")
            return
        }
        val js = """
            (function() {
                try {
                    $DEEP_QUERY_JS
                    var out = [];
                    out.push('url=' + location.href);
                    var links = queryAllDeep('a[href]');
                    out.push('links=' + links.length);
                    for (var i = 0; i < links.length && i < 60; i++) {
                        out.push('A ' + (links[i].getAttribute('href') || '') + ' | ' + ((links[i].innerText || '').trim().replace(/\s+/g, ' ').slice(0, 40)));
                    }
                    var cands = queryAllDeep('[data-session-id],[data-testid*="session" i],[role="link"],[role="listitem"],nav button');
                    out.push('candidates=' + cands.length);
                    for (var j = 0; j < cands.length && j < 30; j++) {
                        var e = cands[j];
                        out.push('E <' + e.tagName.toLowerCase() + ' testid=' + (e.getAttribute('data-testid') || '') + ' sid=' + (e.getAttribute('data-session-id') || '') + '> ' + ((e.innerText || '').trim().replace(/\s+/g, ' ').slice(0, 40)));
                    }
                    return out.join('\n');
                } catch(e) { return 'err:' + e; }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js) { raw ->
            val text = raw?.trim()?.let {
                if (it.startsWith("\"") && it.endsWith("\"")) org.json.JSONTokener(it).nextValue().toString() else it
            } ?: ""
            onResult(text)
        }
    }

    /** 로그인된 웹 계정의 이메일/이름을 읽어옴 (Claude/ChatGPT는 계정 API, 그 외는 화면의 계정 아바타 라벨) */
    fun fetchWebAccountName(key: String, kind: ConnectionKind, url: String, onResult: (String) -> Unit) {
        val wv = anyViewOf(key)
        if (wv == null) {
            onResult("")
            return
        }
        val endpoint = when {
            kind == ConnectionKind.CLAUDE_WEB -> "/api/account"
            kind == ConnectionKind.CHATGPT_WEB -> "/api/auth/session"
            kind == ConnectionKind.REMOTE_WEB && url.contains("claude.ai", ignoreCase = true) -> "/api/account"
            else -> ""
        }
        val reqId = "__acct_$key"
        val js = """
            (function() {
                $DEEP_QUERY_JS
                function send(v) { try { window.MbtABridge && window.MbtABridge.onChunk('$reqId', v || ''); } catch(e) {} }
                function domScan() {
                    try {
                        var els = queryAllDeep('[aria-label],[title]');
                        for (var i = 0; i < els.length; i++) {
                            var t = (els[i].getAttribute('aria-label') || els[i].getAttribute('title') || '');
                            var m = t.match(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/);
                            if (m) return m[0];
                        }
                    } catch(e) {}
                    return '';
                }
                var ep = ${JSONObject.quote(endpoint)};
                if (ep) {
                    fetch(ep, { credentials: 'include' })
                        .then(function(r) { return r.ok ? r.json() : null; })
                        .then(function(d) {
                            var v = '';
                            if (d) v = d.email_address || d.email || (d.user && d.user.email) || d.full_name || d.name || '';
                            send(v || domScan());
                        })
                        .catch(function() { send(domScan()); });
                } else {
                    send(domScan());
                }
            })();
        """.trimIndent()
        fun attempt(n: Int) {
            val cur = pool[key] ?: run { onResult(""); return }
            pending[reqId] = PendingRequest(
                inputTokens = 0L,
                onChunk = { payload ->
                    pending.remove(reqId)
                    val v = payload.trim()
                    if (v.isNotEmpty()) onResult(v)
                    else if (n < 4) mainHandler.postDelayed({ attempt(n + 1) }, 3000L)
                    else onResult("")
                },
                onDone = { _, _, _ -> },
                onError = { _ -> }
            )
            cur.evaluateJavascript(js, null)
        }
        attempt(0)
    }

    fun checkLoginStatus(
        key: String,
        kind: ConnectionKind,
        url: String,
        onResult: (Boolean) -> Unit
    ) {
        val wv = pool[key]
        val cookieMgr = CookieManager.getInstance()
        val cookies = listOfNotNull(
            cookieMgr.getCookie(url),
            wv?.url?.let { cookieMgr.getCookie(it) },
            if (kind == ConnectionKind.GEMINI_WEB || kind == ConnectionKind.REMOTE_WEB) {
                cookieMgr.getCookie("https://google.com")
            } else null,
            if (kind == ConnectionKind.GEMINI_WEB || kind == ConnectionKind.REMOTE_WEB) {
                cookieMgr.getCookie("https://accounts.google.com")
            } else null
        ).joinToString(";")

        val hasAuthCookie = when (kind) {
            ConnectionKind.CLAUDE_WEB -> cookies.contains("sessionKey") || cookies.contains("__cf_bm")
            ConnectionKind.CHATGPT_WEB -> cookies.contains("__Secure-next-auth.session-token") || cookies.contains("oai-did")
            ConnectionKind.GEMINI_WEB -> cookies.contains("SID=") || cookies.contains("__Secure-1PSID")
            ConnectionKind.REMOTE_WEB -> cookies.isNotBlank()
            else -> false
        }

        if (wv != null && loadedUrls[key] == true) {
            val js = """
                (function() {
                    $DEEP_QUERY_JS
                    var host = (location.hostname || '').toLowerCase();
                    var path = (location.pathname || '').toLowerCase();
                    if (host === 'accounts.google.com' || host === 'auth0.com' || /^\/(login|signin|oauth|account-chooser)/.test(path)) return 'false';
                    var els = queryAllDeep('#prompt-textarea, div.ProseMirror, rich-textarea [contenteditable], [contenteditable]:not([contenteditable="false"]), textarea, [role="textbox"]');
                    if (els.length > 0) return 'true';
                    try {
                        if (window.localStorage && window.localStorage.length > 0) return 'true';
                    } catch(e) {}
                    if (${if (hasAuthCookie) "true" else "false"}) return 'true';
                    var bodyLen = (document.body && document.body.innerText) ? document.body.innerText.trim().length : 0;
                    if (bodyLen > 40) return 'true';
                    return 'false';
                })();
            """.trimIndent()
            wv.evaluateJavascript(js) { res ->
                val ok = res?.contains("true") == true
                onResult(ok)
            }
            return
        }

        onResult(hasAuthCookie)
    }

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
        pendingSendRunnables.clear()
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

    private fun buildInsertJs(insertId: String, kindName: String, prompt: String): String {
        val quotedInsertId = JSONObject.quote(insertId)
        val quotedInsertKind = JSONObject.quote(kindName)
        val quotedInsertText = JSONObject.quote(prompt)

        return """
            (function() {
                var insertId = $quotedInsertId;
                var kind = $quotedInsertKind;
                var text = $quotedInsertText;
                var state = window.__mbtaInsert = { id: insertId, result: '' };

                $DEEP_QUERY_JS

                function isVisible(el) {
                    try {
                        var st = window.getComputedStyle(el);
                        if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                        var r = el.getBoundingClientRect();
                        return r.width > 0 && r.height > 0;
                    } catch(e) { return true; }
                }
                function firstVisible(selectors) {
                    for (var i = 0; i < selectors.length; i++) {
                        var els = [];
                        try { els = queryAllDeep(selectors[i]); } catch(e) {}
                        for (var j = 0; j < els.length; j++) if (els[j] && isVisible(els[j])) return els[j];
                    }
                    return null;
                }
                var inputSelectors = ['[contenteditable]:not([contenteditable="false"])', 'textarea', '[role="textbox"]'];
                if (kind === 'CHATGPT_WEB') inputSelectors.unshift('#prompt-textarea');
                if (kind === 'CLAUDE_WEB' || kind === 'REMOTE_WEB') inputSelectors.unshift('div.ProseMirror');
                if (kind === 'GEMINI_WEB') inputSelectors.unshift('rich-textarea [contenteditable]', 'div.ql-editor');

                var startedAt = Date.now();
                window.__mbtaHoldUntil = startedAt + 40000;
                var box = null;
                function typed() { return ((box.value !== undefined ? box.value : box.innerText) || '').trim(); }
                function write(value) {
                    box.focus();
                    if (box.tagName === 'TEXTAREA' || box.tagName === 'INPUT') {
                        var proto = box.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                        Object.getOwnPropertyDescriptor(proto, 'value').set.call(box, value);
                    } else {
                        try {
                            document.execCommand('selectAll', false, null);
                            document.execCommand(value ? 'insertText' : 'delete', false, value);
                        } catch(e) { box.textContent = value; }
                    }
                    try { box.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: value })); }
                    catch(e) { box.dispatchEvent(new Event('input', { bubbles: true })); }
                }
                // 전송 버튼만 고름. 응답 중에는 같은 자리가 중지 버튼으로 바뀌는 웹이 있어 중지 표시가 있으면 누르지 않음
                function sendButton() {
                    // 이름이 정확히 맞는 버튼을 먼저 찾음 (claude.ai/code 의 '추가 전송 옵션'은 보내는 버튼이 아님)
                    var selectors = ['button[aria-label="보내기"]', 'button[aria-label="Send"]',
                        'button[aria-label="메시지 보내기"]', 'button[aria-label="Send message"]', 'button[data-testid="send-button"]',
                        'button.send-button', 'button[aria-label*="send" i]', 'button[aria-label*="전송"]', 'button[aria-label*="보내기"]'];
                    for (var i = 0; i < selectors.length; i++) {
                        var els = [];
                        try { els = queryAllDeep(selectors[i]); } catch(e) {}
                        for (var j = 0; j < els.length; j++) {
                            var b = els[j];
                            if (!b || !isVisible(b) || b.disabled || b.getAttribute('aria-disabled') === 'true') continue;
                            var label = [b.getAttribute('aria-label'), b.getAttribute('data-testid'), b.getAttribute('class'), b.innerText].join(' ');
                            if (/stop|중지|중단|정지|cancel|취소|내보내기|공유|export|share|mic|voice|마이크|음성|옵션|option/i.test(b.getAttribute('aria-label') || '') ||
                                /stop|중지|중단|정지|cancel|취소|내보내기|공유|export|share|mic|voice|마이크|음성/i.test(label)) continue;
                            return b;
                        }
                    }
                    return null;
                }
                function userMessages() { return queryAllDeep('[data-testid="user-message"]'); }
                var isCodeWeb = typeof location !== 'undefined' && /^\/code(\/|$)/.test(location.pathname || '');
                var anchor = null;
                // 낱자 한글(ㅎㅇ)·다른 나라 글자를 지우면 안 됨. 기호·이모지뿐인 글은 공백만 빼고 비교
                function key(s) { var t = String(s || '').toLowerCase(); return t.replace(/[^\p{L}\p{N}]+/gu, '') || t.replace(/\s+/g, ''); }
                // Claude Code 웹은 받은 글을 대기시키고 하던 답을 계속 씀. 대화에 올라간 때에 말풍선을 나눠야 앞의 답이 안 잘림
                function waitUntilShown() {
                    if (window.__mbtaInsert !== state) return;
                    var users = userMessages();
                    var last = users[users.length - 1];
                    var shown = !!last && last !== anchor && key(last.innerText).indexOf(key(text).slice(0, 40)) >= 0;
                    if (!shown && window.__mbtaReqId) {
                        state.result = 'QUEUED';
                        window.__mbtaHoldUntil = Date.now() + 40000;
                        return void setTimeout(waitUntilShown, 500);
                    }
                    // 앞의 답의 끝부분을 먼저 보낸 뒤 알림. 새 답은 앱이 말풍선을 나눌 시간을 둔 뒤부터 읽음
                    if (window.__mbtaCheck) window.__mbtaCheck();
                    finish('OK');
                    setTimeout(function() {
                        window.__mbtaAnchor = null;
                        if (window.__mbtaCheck) window.__mbtaCheck();
                    }, 2000);
                }
                function finish(result) {
                    if (result !== 'OK') window.__mbtaAnchor = null;
                    // 받아들인 글은 웹이 이어받을 시간을 줌
                    window.__mbtaHoldUntil = result === 'OK' ? Date.now() + 15000 : 0;
                    state.result = result;
                }
                var pressedAt = 0, entered = false;
                function step() {
                    if (window.__mbtaInsert !== state) return;
                    var now = Date.now();
                    if (!pressedAt) {
                        // 처음 보낸 글이 아직 입력창에 있으면 나갈 때까지 기다림
                        if (!window.__mbtaReqId || window.__mbtaSentReqId !== window.__mbtaReqId) {
                            if (now - startedAt > 20000) return finish('NOT_READY');
                            return void setTimeout(step, 300);
                        }
                        box = firstVisible(inputSelectors);
                        if (!box) return finish('NO_INPUT');
                        if (isCodeWeb) {
                            var before = userMessages();
                            anchor = before[before.length - 1] || null;
                            window.__mbtaAnchor = anchor;
                        }
                        write(text);
                        pressedAt = now;
                        return void setTimeout(step, text.length > 1000 ? 1200 : 400);
                    }
                    if (!typed()) return anchor ? waitUntilShown() : finish('OK');
                    if (now - pressedAt > 6000) {
                        write('');
                        return finish('REFUSED');
                    }
                    var button = sendButton();
                    if (button) {
                        try { button.click(); } catch(e) {}
                    } else if (!entered) {
                        entered = true;
                        var opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };
                        box.dispatchEvent(new KeyboardEvent('keydown', opts));
                        box.dispatchEvent(new KeyboardEvent('keypress', opts));
                        box.dispatchEvent(new KeyboardEvent('keyup', opts));
                    }
                    setTimeout(step, 1500);
                }
                step();
            })();
        """.trimIndent()
    }

    /** 응답을 멈추지 않고 글을 하나 더 보냄. 웹이 받지 않으면 false (입력창은 비워 둠) */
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

    private fun buildAutomationJs(reqId: String, kindName: String, prompt: String, checkMs: Long): String {
        val quotedPrompt = JSONObject.quote(prompt)
        val quotedReqId = JSONObject.quote(reqId)
        val quotedKind = JSONObject.quote(kindName)

        return """
            (function() {
                var reqId = $quotedReqId;
                var kind = $quotedKind;
                var promptText = $quotedPrompt;
                var checkMs = $checkMs;
                // 이전 요청의 타이머를 모두 정리하고, 이 요청의 타이머만 유효하도록 등록
                var prevTimers = Array.isArray(window.__mbtaTimers) ? window.__mbtaTimers : [];
                prevTimers.forEach(function(t) { clearTimeout(t); clearInterval(t); });
                window.__mbtaTimers = [];
                window.__mbtaReqId = reqId;

                $DEEP_QUERY_JS

                function isVisible(el) {
                    if (!el) return false;
                    try {
                        var st = window.getComputedStyle(el);
                        if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                        var r = el.getBoundingClientRect();
                        return r.width > 0 && r.height > 0;
                    } catch(e) { return true; }
                }

                function findFirst(selectors) {
                    var fallback = null;
                    for (var i = 0; i < selectors.length; i++) {
                        try {
                            var els = queryAllDeep(selectors[i]);
                            for (var j = 0; j < els.length; j++) {
                                if (els[j] && !fallback) fallback = els[j];
                                if (isVisible(els[j])) return els[j];
                            }
                        } catch(e) {}
                    }
                    return fallback;
                }

                var inputSelectors = [];
                var msgSelectors = [];
                if (kind === 'CHATGPT_WEB') {
                    inputSelectors = ['#prompt-textarea', '[contenteditable]:not([contenteditable="false"])', 'textarea', '[role="textbox"]'];
                    msgSelectors = ['[data-message-author-role="assistant"] .markdown', '[data-message-author-role="assistant"]', '[data-response-body]'];
                } else if (kind === 'CLAUDE_WEB') {
                    inputSelectors = ['div.ProseMirror', 'fieldset [contenteditable]', '[contenteditable]:not([contenteditable="false"])', 'textarea', '[role="textbox"]'];
                    msgSelectors = ['.font-claude-response', '.font-claude-message', '[data-testid="assistant-message"]', '[data-is-streaming]', '.prose'];
                } else if (kind === 'GEMINI_WEB') {
                    inputSelectors = ['rich-textarea [contenteditable]', 'div.ql-editor', '[contenteditable]:not([contenteditable="false"])', 'textarea', '[role="textbox"]'];
                    msgSelectors = ['model-response .markdown', 'model-response message-content', 'message-content', '.model-response-text'];
                } else {
                    inputSelectors = [
                        '[contenteditable]:not([contenteditable="false"])',
                        '[role="textbox"]',
                        'textarea',
                        'input[type="text"]',
                        'input[type="search"]',
                        'input:not([type="hidden"]):not([type="checkbox"]):not([type="radio"]):not([type="file"])'
                    ];
                    msgSelectors = ['[data-message-author-role="assistant"]', '.font-claude-response', '.prose', 'article', 'pre'];
                    // claude.ai/code: article/pre(코드 블록)를 응답으로 오인하지 않도록 어시스턴트 메시지 셀렉터만 쓰고 나머지는 화면 텍스트 증가분으로 보완
                    if (kind === 'REMOTE_WEB' && (location.hostname || '').indexOf('claude.ai') >= 0) {
                        msgSelectors = ['[data-testid="assistant-message"]', '.font-claude-response', '.font-claude-message', '[data-message-author-role="assistant"]'];
                    }
                }

                $ROW_TEXT_JS
                $siteJs
                $CODE_LOG_JS
                var site = mbtaSite(kind);
                // claude.ai/code: 실제 화면 구조(진단 로그 기준) - 마지막 사용자 메시지 이후의 대화 행을 읽음.
                // 코드 블록이 assistant-message 바깥에 있어도 포함되도록 행 단위로 읽고, 행이 없으면 assistant-message 방식으로 대체
                var isCodeWeb = (kind === 'REMOTE_WEB' && (location.hostname || '').indexOf('claude.ai') >= 0);
                function getCodeRowsReply() {
                    var rows = queryAllDeep('[data-testid="transcript-row"]');
                    if (!rows.length) return null;
                    var users = queryAllDeep('[data-testid="user-message"]');
                    var lastUser = users.length ? users[users.length - 1] : null;
                    // 끼워넣는 동안에는 그 전의 내 글에 이어지는 답을 읽음 (새 글이 올라간 뒤에도 앱이 말풍선을 나눌 때까지)
                    var anchor = window.__mbtaAnchor;
                    if (anchor && users.indexOf(anchor) >= 0) lastUser = anchor;
                    var parts = [];
                    for (var ri = 0; ri < rows.length; ri++) {
                        var r = rows[ri];
                        if (lastUser && !(lastUser.compareDocumentPosition(r) & Node.DOCUMENT_POSITION_FOLLOWING)) continue;
                        if (r.querySelector('[data-testid="user-message"]')) { if (parts.length) break; continue; }
                        // 웹이 아직 읽지 않고 대기시킨 내 글('지금 보내기' 버튼이 붙음)은 답이 아님
                        var queued = Array.prototype.some.call(r.querySelectorAll('button'), function(b) {
                            return /^(지금 보내기|send now)$/i.test((b.getAttribute('aria-label') || b.innerText || '').trim());
                        });
                        if (queued) continue;
                        var t = rowText(r);
                        if (t && parts.indexOf(t) < 0) parts.push(t);
                        var ls = r.querySelectorAll('a[href]');
                        for (var li = 0; li < ls.length; li++) {
                            var l = ls[li];
                            var href = l.href || '';
                            if (!href || href.indexOf('blob:') === 0 || t.indexOf(href) >= 0) continue;
                            if (l.hasAttribute('download') || /\.(apk|zip|pdf|png|jpe?g|gif|webp|mp4|mp3|csv|xlsx?|docx?|pptx?|tar|gz|7z|txt|md|json)(\?|#|$)/i.test(href) || /\/(download|files)\//i.test(href)) {
                                var nm = ((l.getAttribute('download') || l.innerText || '') + '').trim().split('\n')[0] || href.split('?')[0].split('/').pop();
                                parts.push('[📎 ' + nm + '](' + href + ')');
                            }
                        }
                    }
                    return { count: rows.length, text: parts.join('\n') };
                }
                function getCodeReply() {
                    var viaRows = getCodeRowsReply();
                    if (viaRows) return viaRows;
                    var users = queryAllDeep('[data-testid="user-message"]');
                    var assts = queryAllDeep('[data-testid="assistant-message"]');
                    var lastUser = users.length ? users[users.length - 1] : null;
                    // 중첩된 assistant-message는 바깥쪽 하나만 사용 (같은 글이 두 번 잡히는 것 방지)
                    assts = assts.filter(function(a) { return !assts.some(function(b) { return b !== a && b.contains(a); }); });
                    var parts = [];
                    for (var ai = 0; ai < assts.length; ai++) {
                        var a = assts[ai];
                        if (lastUser && !(lastUser.compareDocumentPosition(a) & Node.DOCUMENT_POSITION_FOLLOWING)) continue;
                        // 화면 낭독용 숨은 머리말("Claude 응답:") 제거, 똑같은 블록은 한 번만
                        var t = (a.innerText || '').trim().replace(/^Claude\s*(응답|said|responded)\s*[:：]\s*/i, '');
                        if (t && parts.indexOf(t) < 0) parts.push(t);
                        // 파일 카드/다운로드 링크는 글자만으로는 안 보이므로 [📎 이름](주소) 줄로 덧붙임 (앱이 다운로드 버튼으로 표시)
                        var ls = a.querySelectorAll('a[href]');
                        for (var li = 0; li < ls.length; li++) {
                            var l = ls[li];
                            var href = l.href || '';
                            if (!href || href.indexOf('blob:') === 0 || t.indexOf(href) >= 0) continue;
                            if (l.hasAttribute('download') || /\.(apk|zip|pdf|png|jpe?g|gif|webp|mp4|mp3|csv|xlsx?|docx?|pptx?|tar|gz|7z|txt|md|json)(\?|#|$)/i.test(href) || /\/(download|files)\//i.test(href)) {
                                var nm = ((l.getAttribute('download') || l.innerText || '') + '').trim().split('\n')[0] || href.split('?')[0].split('/').pop();
                                parts.push('[📎 ' + nm + '](' + href + ')');
                            }
                        }
                    }
                    return { count: assts.length, text: parts.join('\n\n') };
                }

                function findAnyEditable() {
                    var el = findFirst(inputSelectors);
                    if (el) return el;
                    var all = queryAllDeep('*');
                    for (var k = 0; k < all.length; k++) {
                        try {
                            var node = all[k];
                            if (!node) continue;
                            if (node.isContentEditable && isVisible(node)) return node;
                            var ph = (node.getAttribute && (node.getAttribute('placeholder') || node.getAttribute('data-placeholder') || node.getAttribute('aria-label'))) || '';
                            if (/ask anything|@ to mention|message|물어보기|입력/i.test(ph) && isVisible(node)) return node;
                        } catch(e) {}
                    }
                    for (var m = 0; m < all.length; m++) {
                        try {
                            var txtNode = all[m];
                            if (!txtNode || !isVisible(txtNode)) continue;
                            var txt = (txtNode.innerText || txtNode.textContent || '').trim();
                            if (txt.length > 0 && txt.length <= 80 && /ask anything|@ to mention|물어보기/i.test(txt)) {
                                var p = txtNode;
                                for (var up = 0; up < 4 && p; up++) {
                                    if (p.querySelector) {
                                        var cand = p.querySelector('[contenteditable], textarea, input:not([type="hidden"]), [role="textbox"]');
                                        if (cand && isVisible(cand)) return cand;
                                    }
                                    p = p.parentElement;
                                }
                                txtNode.click();
                                var ae = document.activeElement;
                                if (ae && (ae.isContentEditable || ae.tagName === 'TEXTAREA' || ae.tagName === 'INPUT' || ae.getAttribute('role') === 'textbox')) {
                                    return ae;
                                }
                            }
                        } catch(e) {}
                    }
                    return null;
                }

                function proceedWithInput(inputEl) {
                    function getLatestMsgText() {
                        if (isCodeWeb) return getCodeReply();
                        var own = site.replyNodes();
                        if (own && own.length) return { count: own.length, text: site.replyText(own[own.length - 1]) };
                        if (own) return { count: 0, text: '' };
                        for (var i = 0; i < msgSelectors.length; i++) {
                            try {
                                var nodes = queryAllDeep(msgSelectors[i]);
                                if (nodes && nodes.length > 0) {
                                    var lastNode = nodes[nodes.length - 1];
                                    return { count: nodes.length, text: kind === 'CLAUDE_WEB' ? replyText(lastNode) : plainReplyText(lastNode) };
                                }
                            } catch(e) {}
                        }
                        return { count: 0, text: '' };
                    }

                    var before = getLatestMsgText();
                    // claude.ai/code: 보낸 글이 대화에 올라간 것을 확인하기 전에는 어떤 글도 답으로 받지 않음
                    // (대화가 늦게 그려지면 이전 답이 새 답처럼 보임)
                    function plainKey(s) { var t = String(s || '').toLowerCase(); return t.replace(/[^\p{L}\p{N}]+/gu, '') || t.replace(/\s+/g, ''); }
                    function lastUserMessage() {
                        var els = [];
                        try { els = queryAllDeep('[data-testid="user-message"]'); } catch (e) {}
                        var el = els.length ? els[els.length - 1] : null;
                        return { el: el, text: el ? plainKey(el.innerText) : '' };
                    }
                    var beforeUser = isCodeWeb ? lastUserMessage() : null;
                    var sentKey = plainKey(promptText);
                    function deliveredNow() {
                        var u = lastUserMessage();
                        if (!u.el) return false;
                        var head = sentKey.slice(0, 40);
                        var matches = !!head && !!u.text && (u.text.indexOf(head) >= 0 || (u.text.length >= 20 && sentKey.indexOf(u.text) === 0));
                        if (matches && (u.el !== beforeUser.el || u.text !== beforeUser.text)) return true;
                        // 아주 긴 글은 웹이 접거나 첨부로 바꿔 글자가 다를 수 있어, 마지막 내 글이 바뀐 것으로 확인
                        return promptText.length > 1500 && !!beforeUser.text && u.text !== beforeUser.text;
                    }
                    var beforeBodyLen = (document.body && document.body.innerText) ? document.body.innerText.length : 0;

                    inputEl.focus();
                    if (inputEl.tagName === 'TEXTAREA' || inputEl.tagName === 'INPUT') {
                        var proto = inputEl.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                        var setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
                        setter.call(inputEl, promptText);
                        inputEl.dispatchEvent(new Event('input', { bubbles: true }));
                    } else {
                        try {
                            document.execCommand('selectAll', false, null);
                            document.execCommand('insertText', false, promptText);
                        } catch(e) {
                            inputEl.textContent = promptText;
                        }
                        try {
                            inputEl.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: promptText }));
                        } catch(e) {
                            inputEl.dispatchEvent(new Event('input', { bubbles: true }));
                        }
                    }

                    var proceedDelay = promptText.length > 1000 ? 1200 : 300;
                    window.__mbtaTimers.push(setTimeout(function() {
                        if (window.__mbtaReqId !== reqId) return;
                        function findSendBtn() {
                            var sendSelectors = [
                                'button[aria-label="메시지 보내기"]',
                                'button[aria-label="Send message"]',
                                'button[data-testid="send-button"]',
                                'button.send-button',
                                'button[aria-label*="send" i]',
                                'button[aria-label*="submit" i]',
                                'button[aria-label*="run" i]',
                                'button[aria-label*="전송"]',
                                'button[aria-label*="보내기"]',
                                'button[type="submit"]'
                            ];
                            // Claude Code 웹의 '백그라운드에서 실행: <명령 설명>' 버튼은 설명에 send·run 이 들어가도 보내기 버튼이 아님
                            var excludeRe = /내보내기|공유|export|share|stop|중지|취소|cancel|opus|sonnet|haiku|fable|flash|\bpro\b|모델|백그라운드|background/i;
                            var exactSendSelectors = ['button[aria-label="메시지 보내기"]', 'button[aria-label="Send message"]', 'button[aria-label="보내기"]', 'button[aria-label="Send"]'];
                            var sb = null;
                            // 1) 정확 일치 셀렉터: 요소가 있으면 가시성·화면 위치와 무관하게 첫 요소 선택 (disabled 여부는 trySend 에서 판단)
                            for (var ei = 0; ei < exactSendSelectors.length && !sb; ei++) {
                                var exEls = [];
                                try { exEls = queryAllDeep(exactSendSelectors[ei]); } catch(e) { exEls = []; }
                                if (exEls && exEls.length > 0 && exEls[0]) sb = exEls[0];
                            }
                            // 2) 그 외 셀렉터: 가시 + 화면 안 우선, 없으면 제외 패턴에 안 걸리는 첫 후보(가시성 무관)를 폴백
                            var fallbackCand = null;
                            for (var si = 0; si < sendSelectors.length && !sb; si++) {
                                if (exactSendSelectors.indexOf(sendSelectors[si]) >= 0) continue;
                                var sEls = [];
                                try { sEls = queryAllDeep(sendSelectors[si]); } catch(e) { sEls = []; }
                                for (var se = 0; se < sEls.length; se++) {
                                    var cand = sEls[se];
                                    if (!cand) continue;
                                    var candLabel = (cand.getAttribute('aria-label') || '') + ' ' + (cand.innerText || '');
                                    if (/mic|voice|마이크|음성/i.test(candLabel)) continue;
                                    if (excludeRe.test(candLabel)) continue;
                                    if (!fallbackCand) fallbackCand = cand;
                                    if (!isVisible(cand)) continue;
                                    var cr = cand.getBoundingClientRect();
                                    if (!(cr.bottom > 0 && cr.top < innerHeight)) continue;
                                    sb = cand;
                                    break;
                                }
                            }
                            if (!sb && fallbackCand) sb = fallbackCand;
                            if (!sb) {
                                var scopeEl = (inputEl.closest && inputEl.closest('form')) || (inputEl.parentElement && inputEl.parentElement.parentElement && inputEl.parentElement.parentElement.parentElement);
                                if (scopeEl && scopeEl.querySelectorAll) {
                                    var btns = scopeEl.querySelectorAll('button');
                                    // 입력창 주변 버튼: 가시 버튼 우선, 없으면 가시성 무관 첫 비제외 버튼
                                    for (var pass = 0; pass < 2 && !sb; pass++) {
                                        for (var b = btns.length - 1; b >= 0; b--) {
                                            var btn = btns[b];
                                            if (!btn || btn.disabled) continue;
                                            if (pass === 0 && !isVisible(btn)) continue;
                                            var bLabel = ((btn.getAttribute('aria-label') || '') + ' ' + (btn.innerText || '')).toLowerCase();
                                            if (/attach|upload|mic|voice|record|plus|add|menu|model|gemini|claude|마이크|음성|첨부|업로드|추가|도구|모델|내보내기|공유|export|share|stop|중지|취소|cancel|opus|sonnet|haiku|fable|flash|\bpro\b/.test(bLabel)) continue;
                                            sb = btn;
                                            break;
                                        }
                                    }
                                }
                            }
                            return sb;
                        }
                        function fireEnter(el) {
                            var opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };
                            el.dispatchEvent(new KeyboardEvent('keydown', opts));
                            el.dispatchEvent(new KeyboardEvent('keypress', opts));
                            el.dispatchEvent(new KeyboardEvent('keyup', opts));
                        }
                        function inputRemaining() {
                            return ((inputEl.value !== undefined ? inputEl.value : inputEl.innerText) || '').trim().length > 0;
                        }
                        // 프레임워크가 전송 버튼을 활성화할 때까지 기다리며 여러 번 시도 (Gemini 등은 입력 반영이 늦음)
                        var sendAttempts = 0;
                        var lastSendAction = 'none';
                        var lastClickAt = 0;
                        function describeBtn(b) {
                            try {
                                return '[' + (b.getAttribute('aria-label') || '').slice(0, 20) + '|' + (b.innerText || '').trim().slice(0, 12) + '|dis=' + (b.disabled ? 1 : 0) + '|ariaDis=' + (b.getAttribute('aria-disabled') || '-') + '|vis=' + (isVisible(b) ? 1 : 0) + ']';
                            } catch(e) { return '[?]'; }
                        }
                        // 전송 실패 진단: 입력창 글자 수, 마지막 전송 동작, 입력창 주변 버튼 목록
                        function sendDiag() {
                            var info = 'input=' + (((inputEl.value !== undefined ? inputEl.value : inputEl.innerText) || '').trim().length) + '/' + promptText.length + ', last=' + lastSendAction + ', attempts=' + sendAttempts;
                            try {
                                var sc = (inputEl.closest && inputEl.closest('form')) || (inputEl.parentElement && inputEl.parentElement.parentElement && inputEl.parentElement.parentElement.parentElement && inputEl.parentElement.parentElement.parentElement.parentElement);
                                if (sc && sc.querySelectorAll) {
                                    var bl = sc.querySelectorAll('button');
                                    var parts = [];
                                    for (var bi = 0; bi < bl.length && bi < 10; bi++) parts.push(describeBtn(bl[bi]));
                                    info += ', buttons=' + parts.join('');
                                }
                            } catch(e) {}
                            // 웹이 전송을 막은 이유(연결 끊김·세션 종료 등)가 안내 문구로 떠 있을 수 있음
                            try {
                                var notes = [];
                                var al = document.querySelectorAll('[role="alert"], [role="status"], [role="alertdialog"]');
                                for (var ai = 0; ai < al.length && notes.length < 4; ai++) {
                                    var nt = (al[ai].innerText || '').trim().replace(/\s+/g, ' ').slice(0, 60);
                                    if (nt && notes.indexOf(nt) < 0) notes.push(nt);
                                }
                                if (notes.length) info += ', notes=' + notes.join(' / ');
                            } catch(e) {}
                            return info;
                        }
                        var firstSendAt = 0;
                        // 첫 글이 입력창에서 빠져나간 것을 표시 (그 전에는 끼워넣기가 입력창을 건드리지 않음)
                        function markSubmitted() {
                            if (!inputRemaining()) window.__mbtaSentReqId = reqId;
                        }
                        function trySend() {
                            markSubmitted();
                            sendAttempts++;
                            if (!firstSendAt) firstSendAt = Date.now();
                            var sb = findSendBtn();
                            var enabled = !!sb && !sb.disabled && sb.getAttribute('aria-disabled') !== 'true';
                            if (enabled && (lastClickAt === 0 || Date.now() - lastClickAt >= 1500)) {
                                // 클릭 후 1.5초 안에는 다시 누르지 않음. 그래도 입력이 남아 있으면 다음 시도에서 다시 클릭
                                lastClickAt = Date.now();
                                lastSendAction = 'click#' + sendAttempts + ':' + describeBtn(sb);
                                try { sb.click(); } catch(e) {}
                            } else if (!enabled && sendAttempts >= 7 && (sendAttempts - 7) % 4 === 0) {
                                // 버튼이 없거나 비활성인 상태가 이어지면 7회차부터 Enter를 보내되, 과다 입력을 막기 위해 4회마다 한 번만
                                lastSendAction = 'enter#' + sendAttempts + (sb ? ' (btn disabled:' + describeBtn(sb) + ')' : ' (no btn)');
                                fireEnter(inputEl);
                            } else {
                                lastSendAction = 'wait#' + sendAttempts + (sb ? ' (btn ' + (enabled ? 'cooldown' : 'disabled') + ':' + describeBtn(sb) + ')' : ' (no btn)');
                            }
                            var retryTimer = setTimeout(function() {
                                if (window.__mbtaReqId !== reqId) return;
                                markSubmitted();
                                // 첫 시도 후 30초(500ms 간격 약 60회) 안에서만 재시도
                                if (Date.now() - firstSendAt < 30000 && inputRemaining()) trySend();
                            }, 500);
                            window.__mbtaTimers.push(retryTimer);
                        }
                        trySend();

                        // 화면 안에 떠 있고 마지막 사용자 메시지 이후에 있는 '건너뛰기' 버튼만 질문 카드로 인정 (옛 대화 내용 오탐 방지)
                        function liveSkipOnScreen() {
                            var anchor = null;
                            var uSels = isCodeWeb ? ['[data-testid="user-message"]'] : ['user-query', '[data-message-author-role="user"]', '[data-testid="user-message"]'];
                            for (var ui = 0; ui < uSels.length; ui++) {
                                var uEls = [];
                                try { uEls = queryAllDeep(uSels[ui]); } catch(e) { uEls = []; }
                                for (var uj = 0; uj < uEls.length; uj++) {
                                    var uc = uEls[uj];
                                    if (uc && (!anchor || (anchor.compareDocumentPosition(uc) & Node.DOCUMENT_POSITION_FOLLOWING))) anchor = uc;
                                }
                            }
                            var sbs = document.querySelectorAll('button, [role="button"]');
                            for (var si2 = 0; si2 < sbs.length; si2++) {
                                var sk = sbs[si2];
                                if (!/^(건너뛰기|skip)$/i.test((sk.innerText || '').trim())) continue;
                                if (!isVisible(sk)) continue;
                                var skr = sk.getBoundingClientRect();
                                if (!(skr.bottom > 0 && skr.top < innerHeight)) continue;
                                if (!anchor || (anchor.compareDocumentPosition(sk) & Node.DOCUMENT_POSITION_FOLLOWING)) return true;
                            }
                            return false;
                        }

                        var lastText = '';
                        // 틱 수 대신 실제 경과 시간으로 판정 (백그라운드에서 타이머가 늦게 돌아도 시간 기준은 유지)
                        var startAt = Date.now();
                        var lastActiveAt = startAt;
                        var lastActivityAt = startAt;
                        var stableSince = startAt;
                        // 변화 감지는 textContent 길이로 (innerText 와 달리 화면 배치 계산이 필요 없음)
                        function bodySize() { return (document.body && document.body.textContent) ? document.body.textContent.length : 0; }
                        var lastBodyLen = bodySize();
                        var timer = null, observer = null, confirmTimer = null, finished = false;
                        function stopWatch() {
                            finished = true;
                            clearInterval(timer);
                            clearTimeout(confirmTimer);
                            if (observer) observer.disconnect();
                            if (window.__mbtaSetInterval === setCheckInterval) window.__mbtaSetInterval = null;
                        }
                        var intervalMs = 0;
                        function setCheckInterval(ms) {
                            if (finished) return;
                            // 안 보던 창을 보기 시작해 간격이 짧아지면 다음 차례를 기다리지 않고 바로 한 번 확인
                            var nowWatching = intervalMs > 0 && ms < intervalMs;
                            intervalMs = ms;
                            clearInterval(timer);
                            timer = setInterval(check, ms);
                            window.__mbtaTimers.push(timer);
                            if (nowWatching) check();
                        }
                        // 일반 채팅(ChatGPT/Claude/Gemini)은 셀렉터만 사용, 그 외(Claude Code 웹 등)는 화면 텍스트 증가분도 보조로 사용
                        var useBodyFallback = (!isCodeWeb && kind !== 'CHATGPT_WEB' && kind !== 'CLAUDE_WEB' && kind !== 'GEMINI_WEB');
                        var delivered = !isCodeWeb;
                        // 답 완료. Claude Code 웹은 화면이 긴 답의 앞부분을 그리지 않으므로 기록 API 에서 이 글에 대한 답 전체를 읽어 씀
                        function finishReply(screenText) {
                            var sent = false;
                            function send(t) {
                                if (sent) return;
                                sent = true;
                                if (window.MbtABridge) window.MbtABridge.onDone(reqId, t || screenText);
                            }
                            var sm = /\/code\/(session_[A-Za-z0-9]+)/.exec(location.pathname || '');
                            if (!isCodeWeb || !sm) { send(''); return; }
                            setTimeout(function() { send(''); }, 8000);
                            function norm(t) { return (t || '').replace(/\s+/g, ' ').trim(); }
                            try {
                                codeLog(sm[1], function(list) {
                                    if (!list) { send(''); return; }
                                    // 마지막 내 글이 이번에 보낸 글일 때만 그 뒤의 답을 씀 (끼워넣은 글 등은 화면에서 읽은 글을 씀)
                                    for (var i = list.length - 1; i >= 0; i--) {
                                        if (list[i].role !== 'user') continue;
                                        var want = norm(promptText).slice(0, 40);
                                        var next = list[i + 1];
                                        send(want && norm(list[i].content).indexOf(want) === 0 && next && next.role === 'assistant' ? next.content : '');
                                        return;
                                    }
                                    send('');
                                });
                            } catch (e) { send(''); }
                        }
                        function check() {
                            if (finished) return;
                            if (window.__mbtaReqId !== reqId) { stopWatch(); return; }
                            var now = Date.now();
                            var bodyNow = bodySize();
                            var activity = bodyNow !== lastBodyLen;
                            lastBodyLen = bodyNow;
                            var streamingNow = site.working();
                            // 질문 카드(건너뛰기 버튼)가 떠 있으면 사용자 답을 기다리는 중이므로 시간 초과/완료로 보지 않음
                            if (!streamingNow && liveSkipOnScreen()) streamingNow = true;
                            if (isCodeWeb) {
                                // 화면 변화 없이 10분(500ms 틱 1200회)이 지나면 '작업 중' 상태여도 생성 중으로 보지 않음
                                if (activity || !streamingNow) lastActivityAt = now;
                                streamingNow = streamingNow && (now - lastActivityAt) < 600000;
                            }
                            // 끼워넣은 글을 웹이 이어받는 동안에는 지금 답이 멈춰 보여도 끝내지 않음
                            if (now < (window.__mbtaHoldUntil || 0)) streamingNow = true;
                            if (activity || streamingNow) lastActiveAt = now;
                            if (!delivered) {
                                delivered = deliveredNow();
                                if (!delivered) {
                                    // 웹이 이전 작업 중이면 내 글은 그 뒤에 올라가므로 계속 기다림
                                    if (!streamingNow && now - startAt > 45000) {
                                        stopWatch();
                                        window.MbtABridge.onError(reqId, 'NOT_DELIVERED', '보낸 글이 웹 대화에 올라간 것을 확인하지 못했습니다. 이전 답은 새 답으로 표시하지 않았습니다. 다시 보내기 전에 👁️ 웹 화면을 확인해 주세요. [전송 진단 ' + sendDiag() + ']');
                                    }
                                    return;
                                }
                                lastActiveAt = now;
                            }
                            // 화면이 계속 변하거나 생성 중이면 오래 걸려도 계속 기다림. 3분간 변화가 없거나 90분이 넘으면 종료
                            if (now - startAt > 90 * 60 * 1000 || now - lastActiveAt > 180 * 1000) {
                                stopWatch();
                                if (lastText) {
                                    var doneText = isCodeWeb ? lastText + '\n\n(⚠️ 응답 대기 시간 초과 — 일부만 수신되었을 수 있음)' : lastText;
                                    window.MbtABridge.onDone(reqId, doneText);
                                } else {
                                    window.MbtABridge.onError(reqId, 'TIMEOUT', '응답 시간이 초과되었습니다. [전송 진단 ' + sendDiag() + ']');
                                }
                                return;
                            }

                            var cur = getLatestMsgText();
                            var candidate = '';
                            if (cur.count > before.count || (cur.text && cur.text !== before.text)) {
                                candidate = cur.text;
                            }
                            // Gemini 는 답변 칸이 생기기 전 화면에 늘어난 글이 내가 보낸 질문이라 본문 전체로 대신 읽지 않음
                            if (!candidate && (useBodyFallback || (cur.count === 0 && kind !== 'GEMINI_WEB')) && document.body) {
                                var bodyText = document.body.innerText || '';
                                if (bodyText.length > beforeBodyLen + promptText.length + 5) {
                                    candidate = bodyText.slice(beforeBodyLen).trim();
                                    if (candidate.indexOf(promptText) === 0) {
                                        candidate = candidate.slice(promptText.length).trim();
                                    }
                                }
                            }

                            if (candidate && candidate !== lastText) {
                                lastText = candidate;
                                stableSince = now;
                                if (window.MbtABridge) window.MbtABridge.onChunk(reqId, lastText);
                            } else if (lastText) {
                                if (!streamingNow && !activity) {
                                    // 마지막 텍스트 변화 후 2.5초 경과하면 완료
                                    if (now - stableSince >= 2500) {
                                        stopWatch();
                                        finishReply(lastText);
                                    }
                                } else {
                                    stableSince = now;
                                }
                            }
                        }
                        window.__mbtaSetInterval = setCheckInterval;
                        window.__mbtaAnchor = null;
                        window.__mbtaCheck = check;
                        setCheckInterval(checkMs);
                        // 생성이 끝나는 순간(중지 버튼이 사라짐)은 확인 간격을 기다리지 않고 바로 확인
                        var wasStreaming = false, lastProbeAt = 0;
                        function confirmDone(left) {
                            clearTimeout(confirmTimer);
                            confirmTimer = setTimeout(function() {
                                check();
                                if (!finished && left > 1) confirmDone(left - 1);
                            }, 2700);
                            window.__mbtaTimers.push(confirmTimer);
                        }
                        try {
                            observer = new MutationObserver(function() {
                                if (finished) return;
                                if (window.__mbtaReqId !== reqId) { stopWatch(); return; }
                                var t = Date.now();
                                if (t - lastProbeAt < 500) return;
                                lastProbeAt = t;
                                var s = site.working();
                                if (wasStreaming && !s) { check(); confirmDone(2); }
                                wasStreaming = s;
                            });
                            observer.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['aria-label', 'data-is-streaming'] });
                        } catch(e) {}
                    }, proceedDelay));
                }

                var waitTries = 0;
                var readyTries = 0, lastRowCount = -1, sameRowCount = 0;
                // claude.ai/code 의 기존 대화: 대화 줄이 나타나고 수가 1.2초 동안 그대로일 때까지 기다림 (최대 20초)
                function transcriptReady() {
                    if (!isCodeWeb || !/\/code\/session_/.test(location.pathname || '')) return true;
                    var count = queryAllDeep('[data-testid="transcript-row"], [data-testid="user-message"]').length;
                    sameRowCount = (count > 0 && count === lastRowCount) ? sameRowCount + 1 : 0;
                    lastRowCount = count;
                    return sameRowCount >= 3 || ++readyTries >= 50;
                }
                var waitTimer = setInterval(function() {
                    if (window.__mbtaReqId !== reqId) { clearInterval(waitTimer); return; }
                    var found = findAnyEditable();
                    if (found && !transcriptReady()) return;
                    if (found) {
                        clearInterval(waitTimer);
                        proceedWithInput(found);
                        return;
                    }
                    waitTries++;
                    if (waitTries >= 25) {
                        clearInterval(waitTimer);
                        if (window.MbtABridge) {
                            var loc = (location.hostname || '') + (location.pathname || '');
                            var iframeEls = document.querySelectorAll('iframe');
                            var iframes = iframeEls.length;
                            var iframeInfo = '';
                            if (iframes > 0) {
                                try {
                                    var f0 = iframeEls[0];
                                    var r0 = f0.getBoundingClientRect();
                                    iframeInfo = ', f0=' + (f0.src || '').slice(0, 60) + ' [' + Math.round(r0.width) + 'x' + Math.round(r0.height) + ']';
                                } catch(e) {}
                            }
                            var ta = queryAllDeep('textarea, input, [contenteditable]').length;
                            window.MbtABridge.onError(reqId, 'NEED_LOGIN', '입력창을 찾을 수 없습니다 (' + loc + ', iframe=' + iframes + iframeInfo + ', editable=' + ta + '). 상단 👁️ 버튼으로 화면 상태를 확인해주세요.');
                        }
                    }
                }, 400);
                window.__mbtaTimers.push(waitTimer);
            })();
        """.trimIndent()
    }

    companion object {
        /** 새로고침 전 화면이 아니고 내용이 생긴 웹 화면인지 */
        private const val NEW_PAGE_UP_JS =
            "(!window.__mbtaOldPage && /^https?:/.test(location.protocol) && !!document.body && document.body.getElementsByTagName('*').length > 0)"

        /** 새로고침 전에 열린 화면의 세션 목록을 읽어 보는 시간 */
        /** 답변이 끝난 뒤 목록을 읽기까지의 여유 (대기 중인 다음 전송이 먼저 시작되게) */
        private const val AFTER_REPLY_DELAY_MS = 1_500L
        /** 답변 뒤에 같은 목록의 메뉴를 다시 여는 최소 간격 */
        private const val LIST_REREAD_MS = 10 * 60_000L
        private const val EARLY_SESSIONS_MS = 2_000L

        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        /** React/Radix 메뉴는 click만으로는 안 열리는 경우가 있어 포인터/마우스 이벤트 전체를 발생시킴 */
        private const val FULL_CLICK_JS = """
            // 메뉴를 열기 전에 화면에 보이던 요소를 기억해 두었다가, 열린 뒤 새로 보이는 요소만 메뉴 항목 후보로 사용
            // (대화 내용에 "opus", "높음" 같은 글자가 있어도 그걸 누르지 않도록)
            function isShown(el) {
                try { return !!(el.offsetParent || (el.getClientRects && el.getClientRects().length)); } catch (e) { return true; }
            }
            function snapshotVisible() {
                var set = new Set();
                var all = queryAllDeep('*');
                for (var i = 0; i < all.length; i++) { if (isShown(all[i])) set.add(all[i]); }
                return set;
            }
            function fullClick(el) {
                try {
                    el.scrollIntoView({ block: 'center' });
                    var r = el.getBoundingClientRect();
                    var x = r.left + r.width / 2, y = r.top + r.height / 2;
                    var o = { bubbles: true, cancelable: true, view: window, clientX: x, clientY: y, button: 0, buttons: 1, pointerId: 1, pointerType: 'mouse', isPrimary: true };
                    ['pointerover', 'pointerenter', 'mouseover', 'pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click'].forEach(function(t) {
                        var ev;
                        try { ev = (t.indexOf('pointer') === 0) ? new PointerEvent(t, o) : new MouseEvent(t, o); } catch (e) { ev = new MouseEvent(t === 'click' ? 'click' : t.replace('pointer', 'mouse'), o); }
                        el.dispatchEvent(ev);
                    });
                } catch (e) { try { el.click(); } catch (e2) {} }
            }
        """

        /**
         * 웹의 작업 중 상태를 표시용으로. 작업 중인지는 web-sites.js 가 판정하고,
         * Claude Code 웹은 busy 상태의 작업 줄에서 개수·이름·시간을 더함
         */
        private const val ACTIVITY_JS = """
            function webActivity() {
                if (!mbtaSite('').working()) return '';
                var busy = queryAllDeep('[data-cds="TurnStatus"][data-state="busy"]').filter(function(el) {
                    return !(el.closest && el.closest('[data-testid="code-working-line"]'));
                });
                // 이름과 시간은 같은 줄 하나에서만 읽음 (다른 줄의 값이 섞이지 않게)
                var name = '', elapsed = '';
                if (busy.length) {
                    var row = busy[busy.length - 1];
                    var text = (row.textContent || '').replace(/\s+/g, ' ').trim();
                    var time = /((\d+\s*(시간|분|초|h|m|s)\s*)+)/.exec(text);
                    if (time) elapsed = time[1].trim();
                    var run = row.querySelector && row.querySelector('button[aria-label^="백그라운드에서 실행: "], button[aria-label^="Run in background: "]');
                    if (run) {
                        name = run.getAttribute('aria-label').replace(/^[^:]*: /, '');
                    } else {
                        // 줄의 글: 반짝임용 복사본으로 같은 글이 두 번 나오면 한 번만
                        name = text.replace(time ? time[1] : '', '').replace(/\s*(실행 중|running)\s*$/i, '').trim();
                        var half = name.length / 2;
                        if (name.length % 2 === 1 && name.slice(0, Math.floor(half)) === name.slice(Math.ceil(half))) name = name.slice(0, Math.floor(half));
                        if (name.length > 2 && name.slice(0, name.length / 2).trim() === name.slice(name.length / 2).trim()) name = name.slice(0, name.length / 2).trim();
                    }
                }
                return JSON.stringify({ tasks: busy.length, name: name, elapsed: elapsed });
            }
        """

        /** claude.ai/code 대화 행의 텍스트 추출: 코드 블록(pre)을 ```로 감싸 포함하고 shadow DOM까지 읽음 (innerText는 둘 다 놓칠 수 있음) */
        /**
         * Claude Code 웹의 대화 기록. 웹 화면은 보이는 곳 근처의 줄만 그려 긴 답·긴 대화를 화면에서 다 읽을 수 없으므로,
         * 웹이 대화를 받아 오는 기록 API 를 같은 로그인으로 불러 읽음. 지난번에 받은 뒤의 기록만 이어서 받음
         */
        private const val CODE_LOG_JS = """
            function codeOrgId() {
                var m = /(?:^|;\s*)lastActiveOrg=([0-9a-f-]{36})/.exec(document.cookie || '');
                if (m) return m[1];
                var names = [];
                try { names = performance.getEntriesByType('resource').map(function(e) { return e.name; }); } catch (e) {}
                for (var i = names.length - 1; i >= 0; i--) {
                    var o = /\/organizations\/([0-9a-f-]{36})/.exec(names[i]);
                    if (o) return o[1];
                }
                return null;
            }
            // 기록 하나를 대화 글로 줄임: 사람이 보낸 글과 답의 글만 (도구 실행·결과, 하위 작업, 자동으로 넣은 글은 뺌)
            function codeLogItem(e) {
                if (!e || e.parent_tool_use_id || !e.message) return null;
                var c = e.message.content;
                var blocks = typeof c === 'string' ? [{ type: 'text', text: c }] : (Array.isArray(c) ? c : []);
                var texts = [];
                for (var i = 0; i < blocks.length; i++) {
                    if (blocks[i] && blocks[i].type === 'tool_result') return null;
                    if (blocks[i] && blocks[i].type === 'text' && blocks[i].text) texts.push(blocks[i].text);
                }
                var text = texts.join('\n').trim();
                if (!text) return null;
                if (e.type === 'user') {
                    if (e.isSynthetic || /^\[Request interrupted/.test(text)) return null;
                    return { role: 'user', content: text };
                }
                if (e.type === 'assistant') return { role: 'assistant', content: text };
                return null;
            }
            // 대화 글 목록. 한 답이 도구 실행으로 나뉜 글은 하나로 합침
            function codeLogMessages(items) {
                var out = [];
                for (var i = 0; i < items.length; i++) {
                    var prev = out.length ? out[out.length - 1] : null;
                    if (prev && prev.role === 'assistant' && items[i].role === 'assistant') prev.content += '\n\n' + items[i].content;
                    else out.push({ role: items[i].role, content: items[i].content });
                }
                return out;
            }
            function codeHeaders(org) {
                return { 'anthropic-version': '2023-06-01', 'anthropic-beta': 'ccr-byoc-2025-07-29', 'x-organization-uuid': org };
            }
            // done(true: 세션을 돌리는 컴퓨터와 끊김, false: 연결됨, null: 알 수 없음)
            function codeOffline(sid, done) {
                var org = codeOrgId();
                if (!org || !window.fetch) { done(null); return; }
                fetch('/v1/sessions/' + sid, { credentials: 'include', headers: codeHeaders(org) })
                    .then(function(r) { if (!r.ok) throw new Error('http ' + r.status); return r.json(); })
                    .then(function(j) {
                        var state = j && j.connection_status;
                        // 터미널에서 정상 종료한 세션은 보관 상태가 되고 connection_status 가 없을 수 있음
                        var archived = /archived/i.test((j && j.session_status) || '');
                        done(state === 'disconnected' || archived ? true : state === 'connected' ? false : null);
                    })
                    .catch(function() { done(null); });
            }
            // done(목록, 새 기록이 있었는지). 열린 화면이 그 세션이 아니거나 읽지 못하면 done(null)
            function codeLog(sid, done) {
                var m = /\/code\/(session_[A-Za-z0-9]+)/.exec(location.pathname || '');
                var org = codeOrgId();
                if (!m || m[1] !== sid || !org || !window.fetch) { done(null, false); return; }
                var log = window.__mbtaCodeLog;
                if (!log || log.sid !== sid) log = window.__mbtaCodeLog = { sid: sid, items: [], seen: {}, lastId: null };
                var before = log.lastId, pages = 0;
                function next() {
                    var url = '/v1/sessions/' + sid + '/events?limit=500' + (log.lastId ? '&after_id=' + encodeURIComponent(log.lastId) : '');
                    fetch(url, { credentials: 'include', headers: codeHeaders(org) })
                        .then(function(r) { if (!r.ok) throw new Error('http ' + r.status); return r.json(); })
                        .then(function(j) {
                            var data = (j && j.data) || [];
                            for (var i = 0; i < data.length; i++) {
                                var e = data[i];
                                if (!e || !e.uuid || log.seen[e.uuid]) continue;
                                log.seen[e.uuid] = 1;
                                var it = codeLogItem(e);
                                if (it) log.items.push(it);
                            }
                            if (data.length) log.lastId = j.last_id || data[data.length - 1].uuid;
                            pages++;
                            if (j && j.has_more && data.length && pages < 40) next();
                            else done(codeLogMessages(log.items), log.lastId !== before);
                        })
                        .catch(function() { done(null, false); });
                }
                next();
            }
        """

        private const val ROW_TEXT_JS = """
            var ROW_SKIP_TESTIDS = { 'message-actions': 1, 'epitaxy-read-aloud': 1, 'user-message-actions': 1, 'user-message-copy': 1, 'code-working-line': 1, 'response-status-announcer': 1, 'jump-to-latest': 1, 'user-message': 1 };
            // 수식: 웹은 화면용 글자 조각과 MathML 을 함께 두므로 그대로 읽으면 기호마다 줄이 바뀌고 두 번 나옴. 한 줄 글자로 바꿈
            var SUP_CHARS = scriptMap('0123456789+-−=()abcdefghijklmnoprstuvwxyzT', '⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁻⁼⁽⁾ᵃᵇᶜᵈᵉᶠᵍʰⁱʲᵏˡᵐⁿᵒᵖʳˢᵗᵘᵛʷˣʸᶻᵀ');
            var SUB_CHARS = scriptMap('0123456789+-−=()aehijklmnoprstuvx', '₀₁₂₃₄₅₆₇₈₉₊₋₋₌₍₎ₐₑₕᵢⱼₖₗₘₙₒₚᵣₛₜᵤᵥₓ');
            var MATH_ACCENTS = { '¯': '̄', 'ˉ': '̄', '‾': '̄', '^': '̂', 'ˆ': '̂', '→': '⃗', '⃗': '⃗', '~': '̃', '∼': '̃', '˜': '̃', '˙': '̇' };
            var MATH_SPACED_OPS = /^[=≈≠≤≥<>+\-−×÷⋅±∓→←⇒⇔∝≡∈∼≃≅]/;
            function scriptMap(from, to) {
                var map = {}, f = Array.from(from), t = Array.from(to);
                for (var i = 0; i < f.length; i++) map[f[i]] = t[i];
                return map;
            }
            function mathKids(node) {
                return Array.prototype.filter.call(node.childNodes, function(c) { return c.nodeType === 1; });
            }
            // 위·아래 첨자. 모든 글자에 작은 글자가 있으면 그것을, 아니면 ^ _ 로 적음
            function mathScript(text, map, mark) {
                var s = text.replace(/\s+/g, '');
                if (!s) return '';
                if (s === '∘') return '°';
                if (/^[′″]+/.test(s)) return s;
                var chars = Array.from(s);
                if (chars.every(function(c) { return map[c]; })) return chars.map(function(c) { return map[c]; }).join('');
                return mark + (chars.length > 1 ? '(' + s + ')' : s);
            }
            // 분수·제곱근 안의 식이 한 덩어리가 아니면 괄호로 묶음
            function mathGroup(text) {
                var t = text.trim();
                return /^[\p{L}\p{N}\p{M}.,′]*$/u.test(t) ? t : '(' + t + ')';
            }
            function mathRow(nodes) {
                var out = '', operandBefore = false;
                for (var i = 0; i < nodes.length; i++) {
                    var n = nodes[i];
                    var t = mathText(n);
                    if ((n.tagName || '').toLowerCase() === 'mo') {
                        // 맨 앞이나 다른 연산자 뒤의 부호(-x)는 띄우지 않음
                        if (operandBefore && MATH_SPACED_OPS.test(t)) { out += ' ' + t + ' '; operandBefore = false; continue; }
                        operandBefore = /^[)\]}|!′%]/.test(t);
                    } else if (t.trim()) {
                        operandBefore = true;
                    }
                    out += t;
                }
                return out;
            }
            function mathText(node) {
                var tag = (node.tagName || '').toLowerCase();
                var kids = mathKids(node);
                function k(i) { return kids[i] ? mathText(kids[i]).trim() : ''; }
                if (tag === 'annotation' || tag === 'annotation-xml' || tag === 'mphantom') return '';
                if (tag === 'semantics') return kids[0] ? mathText(kids[0]) : '';
                if (tag === 'mspace') return ' ';
                if (!kids.length) return (node.textContent || '').replace(/[\u2061-\u2064\u200B]/g, '').replace(/\s+/g, ' ');
                if (tag === 'msup') return k(0) + mathScript(k(1), SUP_CHARS, '^');
                if (tag === 'msub' || tag === 'munder') return k(0) + mathScript(k(1), SUB_CHARS, '_');
                if (tag === 'msubsup' || tag === 'munderover') return k(0) + mathScript(k(1), SUB_CHARS, '_') + mathScript(k(2), SUP_CHARS, '^');
                if (tag === 'mover') return MATH_ACCENTS[k(1)] ? k(0) + MATH_ACCENTS[k(1)] : k(0) + mathScript(k(1), SUP_CHARS, '^');
                if (tag === 'mfrac') return mathGroup(k(0)) + '/' + mathGroup(k(1));
                if (tag === 'msqrt') return '√' + mathGroup(mathRow(kids));
                if (tag === 'mroot') return mathScript(k(1), SUP_CHARS, '^') + '√' + mathGroup(k(0));
                if (tag === 'mtable') return kids.map(function(r) { return mathText(r).trim(); }).join('\n');
                if (tag === 'mtr' || tag === 'mlabeledtr') return kids.map(function(c) { return mathText(c).trim(); }).filter(function(c) { return c; }).join(' ');
                return mathRow(kids);
            }
            function findMath(node) {
                if ((node.tagName || '').toLowerCase() === 'math') return node;
                var kids = mathKids(node);
                for (var i = 0; i < kids.length; i++) {
                    var found = findMath(kids[i]);
                    if (found) return found;
                }
                return null;
            }
            // KaTeX 가 MathML 안에 적어 두는 LaTeX 원문
            function texAnnotation(node) {
                if ((node.tagName || '').toLowerCase() === 'annotation') {
                    return node.getAttribute('encoding') === 'application/x-tex' ? (node.textContent || '') : null;
                }
                var kids = mathKids(node);
                for (var i = 0; i < kids.length; i++) {
                    var found = texAnnotation(kids[i]);
                    if (found !== null) return found;
                }
                return null;
            }
            // 이 요소가 수식 하나면 앱에 넘길 글을, 아니면 null 을 돌려줌.
            // LaTeX 원문(data-math 또는 KaTeX annotation)이 있으면 앱이 수식으로 그리도록 \( \) 나 \[ \] 로 감싸고, 없으면 MathML 을 한 줄 글자로 바꿈
            function formulaText(node, tag) {
                var tex = node.getAttribute ? node.getAttribute('data-math') : null;
                var katex = !!(node.classList && node.classList.contains('katex'));
                if (tag !== 'math' && !katex && tex === null) return null;
                var math = findMath(node);
                var source = (tex || texAnnotation(node) || '').replace(/\s*\n\s*/g, ' ').trim();
                if (source) {
                    var parent = node.parentElement;
                    var display = hasClass(node, 'math-block') || hasClass(node, 'katex-display') || !!(parent && hasClass(parent, 'katex-display')) ||
                        !!(math && math.getAttribute && math.getAttribute('display') === 'block');
                    return display ? '\u0001\\[' + source + '\\]\u0001' : '\\(' + source + '\\)';
                }
                var text = math ? mathText(math).replace(/[ \t\u00A0]+/g, ' ').trim() : '';
                if (!text) return null;
                // 따로 한 줄을 차지하는 수식은 앞뒤를 나눔
                return hasClass(node, 'math-block') || text.indexOf('\n') >= 0 ? '\u0001' + text + '\u0001' : text;
            }
            // 앱은 \[ \] 를 한 줄을 통째로 차지할 때만 수식으로 읽으므로, 표 칸·인용·제목·목록 첫 줄에서는 문장 속 수식으로 바꿈
            function asInlineFormula(text) {
                return text.replace(/\\\[([\s\S]*?)\\\]/g, function(m, tex) { return '\\(' + tex + '\\)'; });
            }
            function hasClass(node, name) {
                return !!(node.classList && node.classList.contains(name));
            }
            // innerText 로는 빠지거나 깨지는 것이 있는 답
            function needsRowText(node) {
                return !!(node.querySelector && node.querySelector('ol, ul, h1, h2, h3, h4, table, blockquote, strong, b, a[href], .katex, math, [data-math]'));
            }
            function rowWalk(node, out, inPre) {
                if (node.nodeType === 3) {
                    var v = node.nodeValue || '';
                    if (!inPre) v = v.replace(/\s+/g, ' ');
                    out.push(v);
                    return;
                }
                if (node.nodeType !== 1) return;
                var tag = (node.tagName || '').toLowerCase();
                if (node.classList && node.classList.contains('sr-only')) return; // 화면 낭독용 숨은 글
                if (tag === 'table') {
                    var trs = node.querySelectorAll('tr'), lines = [];
                    for (var ti = 0; ti < trs.length; ti++) {
                        var cells = trs[ti].querySelectorAll('th, td'), cols = [];
                        for (var ci = 0; ci < cells.length; ci++) {
                            var cell = cells[ci];
                            // 수식·링크가 있는 칸은 본문처럼 읽음
                            var cellText = cell.querySelector && cell.querySelector('a[href], .katex, math, [data-math]')
                                ? innerOf(cell, false).replace(/[\u0001\u0002\u0003\n]+/g, ' ') : (cell.textContent || '');
                            // 수식의 | 는 표 칸 구분과 겹치지 않게 같은 뜻의 명령으로 바꿈
                            cellText = asInlineFormula(cellText).replace(/\\\([\s\S]*?\\\)/g, function(m) { return m.replace(/\\\|/g, '\\Vert ').replace(/\|/g, '\\vert '); });
                            cols.push(cellText.replace(/\s+/g, ' ').trim().replace(/\|/g, '/'));
                        }
                        lines.push('| ' + cols.join(' | ') + ' |');
                        if (ti === 0) lines.push('|' + cols.map(function() { return ' --- '; }).join('|') + '|');
                    }
                    out.push('\u0002' + lines.join('\n') + '\u0002');
                    return;
                }
                if (tag === 'script' || tag === 'style' || tag === 'svg' || tag === 'button' || tag === 'noscript') return;
                var tid = node.getAttribute ? node.getAttribute('data-testid') : null;
                if (tid && ROW_SKIP_TESTIDS[tid]) return;
                // 질문 카드는 답변 글이 아님
                if (node.getAttribute && node.getAttribute('data-question-card-slot') !== null) return;
                if (node.getAttribute && node.getAttribute('role') === 'button') return;
                // Claude Code 웹: 진행 중인 단계 표시(TurnStatus, 이름·반짝이 복제본·경과 시간)는 답이 아님. 끝난 단계는 이름을 남김
                if (node.getAttribute && node.getAttribute('data-cds') === 'TurnStatus' && node.getAttribute('data-state') !== 'done') return;
                // 반짝이 효과용 복제 글과 단계 표시의 낭독용 알림은 같은 글이 두 번 읽힘
                if (node.getAttribute && node.getAttribute('data-cds-shimmer-clone') !== null) return;
                if (node.getAttribute && node.getAttribute('role') === 'status' && node.parentElement && node.parentElement.getAttribute
                    && node.parentElement.getAttribute('data-cds') === 'TurnStatus') return;
                var st = null;
                try { st = window.getComputedStyle(node); } catch (e) {}
                if (st && (st.display === 'none' || st.visibility === 'hidden')) return;
                if (tag === 'br') { out.push('\n'); return; }
                var formula = formulaText(node, tag);
                if (formula !== null) {
                    out.push(formula);
                    return;
                }
                // 웹이 모양으로만 보여주는 구조는 글자로 읽히지 않으므로 마크다운 기호로 남김
                if (tag === 'hr') { out.push('\u0002---\u0002'); return; }
                // 목록의 번호·글머리는 브라우저가 그려 넣는 표시라 직접 붙임
                if (tag === 'li') {
                    var num = listNumber(node);
                    var body = trimBreaks(innerOf(node, inPre));
                    if (body.indexOf('\\[') === 0) {
                        var lineEnd = body.search(/[\u0001\u0002\n]/);
                        body = lineEnd < 0 ? asInlineFormula(body) : asInlineFormula(body.slice(0, lineEnd)) + body.slice(lineEnd);
                    }
                    if (body) {
                        var indent = '';
                        for (var d = listDepth(node); d > 0; d--) indent += '\u0003\u0003';
                        var marker = num !== null ? num + '.' : '-';
                        out.push('\u0001' + indent + marker + (body.indexOf('```') === 0 ? '\n' : ' ') + body + '\u0001');
                    }
                    return;
                }
                if (!inPre) {
                    var level = /^h[1-6]$/.test(tag) ? Number(tag.charAt(1)) : 0;
                    if (level) {
                        var title = asInlineFormula(trimBreaks(innerOf(node, false))).replace(/[\u0001\u0002\n]+/g, ' ').replace(/\*\*/g, '');
                        if (title) out.push('\u0002' + '######'.slice(0, level) + ' ' + title + '\u0002');
                        return;
                    }
                    if (tag === 'blockquote') {
                        var quoted = asInlineFormula(finishText(innerOf(node, false)));
                        if (quoted) out.push('\u0002' + quoted.split('\n').map(function(l) { return '> ' + l; }).join('\n') + '\u0002');
                        return;
                    }
                    var wrap = (tag === 'strong' || tag === 'b') ? '**' : (tag === 'code' ? '`' : '');
                    var href = tag === 'a' ? String(node.getAttribute('href') || '') : '';
                    if (wrap || /^https?:\/\/[^)\s]+$/.test(href)) {
                        var raw = innerOf(node, false);
                        var word = raw.trim();
                        // 여러 줄이거나 안에 코드 블록이 있으면 기호를 붙이지 않음
                        if (word && !/[\u0001\u0002\n]/.test(word) && !(wrap === '`' && word.indexOf('`') >= 0)) {
                            if (wrap) out.push(raw.replace(word, function() { return wrap + word + wrap; }));
                            else if (word !== href && word.indexOf(']') < 0) out.push(raw.replace(word, function() { return '[' + word + '](' + href + ')'; }));
                            else out.push(raw);
                            return;
                        }
                        if (wrap === '`' || href) { out.push(raw); return; }
                    }
                }
                var isPre = (tag === 'pre');
                var block = st ? (st.display.indexOf('inline') !== 0 && st.display !== 'contents' && st.display !== 'ruby')
                               : /^(div|p|pre|li|ul|ol|h[1-6]|table|tr|blockquote)$/.test(tag);
                var hardBlock = /^(p|ul|ol|table)$/.test(tag) && !(/^(ul|ol)$/.test(tag) && listDepth(node) > 0);
                var BRK = hardBlock ? '\u0002' : '\u0001';
                if (isPre) out.push('\n```\n'); else if (block) out.push(BRK);
                var kids = node.shadowRoot ? node.shadowRoot.childNodes : node.childNodes;
                for (var i = 0; i < kids.length; i++) rowWalk(kids[i], out, inPre || isPre);
                if (isPre) out.push('\n```\n'); else if (block) out.push(BRK);
            }
            function innerOf(node, inPre) {
                var sub = [];
                var kids = node.shadowRoot ? node.shadowRoot.childNodes : node.childNodes;
                for (var i = 0; i < kids.length; i++) rowWalk(kids[i], sub, inPre);
                return sub.join('');
            }
            function trimBreaks(s) {
                return s.replace(/^[\s\u0001\u0002]+/, '').replace(/[\s\u0001\u0002]+$/, '');
            }
            // 바깥에 있는 목록 항목 수 (하위 목록의 들여쓰기)
            function listDepth(node) {
                var depth = 0;
                for (var p = node.parentElement; p; p = p.parentElement) {
                    if ((p.tagName || '').toLowerCase() === 'li') depth++;
                }
                return depth;
            }
            // 번호 목록(ol) 항목의 번호. ol 의 start 와 항목의 value 를 따르고, 번호 목록이 아니면 null
            function listNumber(li) {
                var list = li.parentElement;
                if (!list || (list.tagName || '').toLowerCase() !== 'ol') return null;
                var start = parseInt(list.getAttribute('start'), 10);
                var n = isNaN(start) ? 1 : start;
                var items = list.childNodes;
                for (var i = 0; i < items.length; i++) {
                    var it = items[i];
                    if (it.nodeType !== 1 || (it.tagName || '').toLowerCase() !== 'li') continue;
                    var value = parseInt(it.getAttribute('value'), 10);
                    if (!isNaN(value)) n = value;
                    if (it === li) return n;
                    n++;
                }
                return null;
            }
            // ChatGPT·Gemini 답변: 평소에는 innerText, 목록·표·굵은 글씨·링크·수식 등이 있으면 빠지거나 깨지지 않게 rowText 로 읽음
            function plainReplyText(node) {
                if (needsRowText(node)) return rowText(node);
                return (node.innerText || '').trim();
            }
            function finishText(joined) {
                // 블록 경계: 중첩 div가 빈 줄을 만들지 않도록 연속 경계는 하나로 합침 (문단/제목/목록만 빈 줄 유지)
                var t = joined
                    .replace(/([\u0001\u0002])[ \t]+/g, '$1').replace(/[ \t]+([\u0001\u0002])/g, '$1')
                    .replace(/[\u0001\u0002]*\u0002[\u0001\u0002]*/g, '\n\n')
                    .replace(/\u0001+/g, '\n')
                    .replace(/[ \t]+\n/g, '\n')
                    .replace(/\n[ \t]+/g, '\n')
                    .replace(/\n{3,}/g, '\n\n')
                    .replace(/\n(Text|text|plaintext|bash|shell|sh|json|kotlin|kt|python|py|js|javascript|ts|typescript|html|css|xml|yaml|yml|java|sql|diff|markdown|md)[ \t]*\n+```/g, '\n```')
                    .trim()
                    .replace(/\u0003/g, ' ');
                return t;
            }
            function rowText(row) {
                var out = [];
                rowWalk(row, out, false);
                var t = finishText(out.join(''));
                return t.replace(/^Claude\s*(응답|said|responded)\s*[:：]\s*/i, '');
            }
            // Claude 웹 답변: 본문(markdown) 영역만 읽어 낭독용 제목·생각 요약·버튼 글자를 제외
            function replyText(message) {
                var found = Array.prototype.slice.call(message.querySelectorAll('.standard-markdown, .progressive-markdown'));
                var blocks = found.filter(function(b) {
                    for (var p = b.parentElement; p && p !== message; p = p.parentElement) {
                        if (found.indexOf(p) >= 0) return false;
                    }
                    return true;
                });
                if (!blocks.length) {
                    return message.getAttribute('data-is-streaming') === 'true' ? '' : rowText(message);
                }
                return blocks.map(rowText).filter(function(t) { return t; }).join('\n\n');
            }
        """

        /** 모델/effort 선택 버튼 찾기: 입력창 근처의 '모델명+숫자' 버튼 우선 (사이드바의 'Claude' 같은 버튼을 잘못 고르지 않도록) */
        /** 메뉴 항목 글자가 고른 모델인지 판정. 등급 1=완전 일치, 2=항목이 이름을 포함, 3=이름의 단어를 모두 포함, 0=아님 */
        private const val MODEL_MATCH_JS = """
            // 이미 선택된 항목인지. 가장 가까운 선택 항목 하나만 확인 (더 바깥의 상태를 보면 다른 모델도 선택된 것으로 오판)
            function isChecked(el) {
                for (var p = el, i = 0; p && p.getAttribute && i < 4; i++, p = p.parentElement) {
                    var role = p.getAttribute('role');
                    if (role === 'menuitemradio' || role === 'option') {
                        return p.getAttribute('aria-checked') === 'true' || p.getAttribute('aria-selected') === 'true';
                    }
                    if (role === 'menu' || role === 'listbox' || role === 'group') return false;
                }
                return false;
            }
            function modelMatcher(target) {
                // 정규화: 소문자, 공백/하이픈 제거. 점은 버전 숫자 사이만 남김 (5 와 5.5 를 구분)
                function normText(s) { return (s || '').toLowerCase().replace(/[\s\-]+/g, ' ').replace(/\.(?![0-9])/g, '').replace(/(^|[^0-9])\./g, '$1').replace(/ /g, ''); }
                // 숫자로 시작하거나 끝나는 이름은 그 앞뒤에 숫자나 '.'으로 이어진 숫자가 있으면 다른 버전
                function has(text, name) {
                    for (var i = text.indexOf(name); i !== -1; i = text.indexOf(name, i + 1)) {
                        var headOk = !/^[0-9]/.test(name) || !/[0-9]\.?$/.test(text.slice(0, i));
                        var tailOk = !/[0-9]$/.test(name) || !/^\.?[0-9]/.test(text.slice(i + name.length));
                        if (headOk && tailOk) return true;
                    }
                    return false;
                }
                var targetN = normText(target);
                // 웹 메뉴에는 회사 이름이 없음 (Gemini 웹의 항목은 '4 Neon', '4 Hydrogen')
                var toks = String(target).toLowerCase().split(/[\s\-]+/).filter(function(t) { return t && t !== 'claude' && t !== 'gemini'; });
                return function(txt) {
                    var nt = normText(txt);
                    if (!nt || !targetN) return 0;
                    if (nt === targetN) return 1;
                    if (has(nt, targetN)) return 2;
                    if (toks.length && toks.every(function(t) { return has(nt, normText(t)); })) return 3;
                    return 0;
                };
            }
        """

        /** 모델 메뉴에서 읽은 항목 글자 → 모델 이름 목록. effort 항목과 업그레이드 안내 항목은 뺌 */
        private const val MODEL_LIST_JS = """
            // 모델 버튼을 다시 눌러 닫음. Claude Code 에서는 Escape 가 진행 중인 답변을 멈출 수 있어 보내지 않음
            function closeModelMenu(picker, stillOpen) {
                // 닫혀 있는데 누르면 오히려 열림
                if (!stillOpen()) return;
                fullClick(picker);
                setTimeout(function() {
                    if (!stillOpen() || location.pathname.indexOf('/code') === 0) return;
                    var menu = document.querySelector('[role="menu"], [role="listbox"]') || document.body;
                    menu.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true }));
                }, 250);
            }
            // 선택 표시 아이콘의 글자(check 등)는 뺀 메뉴 항목의 줄
            function menuLines(text) {
                return String(text || '').split('\n').map(function(l) { return l.trim(); }).filter(function(l) {
                    return l && !/^(check|check_circle|done|lock|expand_more|expand_less|keyboard_arrow_(up|down)|chevron_right)$/i.test(l);
                });
            }
            var EFFORT_LINE = /^(낮음|중간|보통|높음|매우 높음|엑스트라|최대|low|medium|high|extra high|extra|x-?high|max)( |$)/i;
            // 모델 메뉴 항목 중 effort 만 웹에 보이는 글자로
            function effortNames(items) {
                var names = [];
                for (var i = 0; i < items.length; i++) {
                    var first = menuLines(items[i].text)[0] || '';
                    var m = EFFORT_LINE.exec(first);
                    if (m && names.indexOf(m[1]) < 0) names.push(m[1]);
                }
                return names;
            }
            // Claude 는 'effort' 하위 메뉴, Gemini 는 모델 메뉴 아래의 '사고 수준' 펼침 줄
            function openEffortSubmenu(visBefore) {
                var items = queryAllDeep('[role="menuitem"], [role="button"], button, [aria-expanded]');
                var best = null;
                var bestLength = 0;
                for (var i = 0; i < items.length; i++) {
                    if (visBefore.has(items[i]) || !isShown(items[i])) continue;
                    var text = menuLines(items[i].innerText).join(' ');
                    if (!/^(노력|effort|사고 수준|thinking level)/i.test(text)) continue;
                    // 겹쳐 있으면 안쪽(글이 가장 짧고 뒤에 나오는 것)을 누름
                    if (!best || text.length <= bestLength) { best = items[i]; bestLength = text.length; }
                }
                // 이미 펼쳐져 있으면 누르지 않음 (누르면 접힘)
                if (!best || best.getAttribute('aria-expanded') === 'true') return false;
                fullClick(best);
                return true;
            }
            function modelNames(items) {
                var names = [];
                for (var i = 0; i < items.length; i++) {
                    if (/upsell/i.test(items[i].testId || '')) continue;
                    var lines = menuLines(items[i].text);
                    if (!lines.length) continue;
                    if (EFFORT_LINE.test(lines[0])) continue;
                    // 설명이 첫 줄인 메뉴(Gemini)는 버전 숫자가 있는 짧은 줄이 모델 이름
                    var name = lines.filter(function(l) { return /[0-9]/.test(l) && l.length <= 24; })[0] || lines[0];
                    // 용도 이름으로 저장된 선택도 모델 이름으로 보여줄 수 있게 짝을 남김
                    if (name !== lines[0] && typeof window !== 'undefined') {
                        (window.__mbtaModelAlias = window.__mbtaModelAlias || {})[lines[0]] = name;
                    }
                    if (name.length <= 40 && names.indexOf(name) < 0) names.push(name);
                }
                return names;
            }
        """

        /**
         * 진단용: '건너뛰기' 버튼에서 위로 올라가며 대화 내용·입력창을 포함하지 않는 가장 큰 영역을 글로 옮김.
         * 앱의 카드 해석과 무관하게 실제 구조를 남김. 아이콘 글자는 {U+코드} 로 표시. 카드가 없으면 빈 글
         */
        private const val CARD_DUMP_JS = """
            function dumpQuestionCard() {
                var skips = queryAllDeep('button, [role="button"]').filter(function(b) { return /^(건너뛰기|skip)$/i.test((b.textContent || '').trim()); });
                if (!skips.length) return '';
                var card = skips[skips.length - 1];
                for (var up = 0; up < 8 && card.parentElement; up++) {
                    if (card.parentElement.querySelector('.ProseMirror, [data-testid="transcript-row"], [data-testid="user-message"]')) break;
                    card = card.parentElement;
                }
                function visible(t) {
                    return t.replace(/[\uE000-\uF8FF\u4E00-\u9FFF]/g, function(c) { return '{U+' + c.charCodeAt(0).toString(16).toUpperCase() + '}'; });
                }
                var out = [], size = 0;
                function walk(node, depth) {
                    if (size > 7000) return;
                    var line = '';
                    if (node.nodeType === 3) {
                        var t = node.nodeValue.trim();
                        if (t) line = '"' + visible(t.slice(0, 60)) + '"';
                    } else if (node.nodeType === 1) {
                        line = node.tagName.toLowerCase();
                        Array.prototype.slice.call(node.attributes).forEach(function(a) {
                            if (/^(role|type|name|disabled|checked|tabindex|class)$|^(aria|data)-/.test(a.name)) line += ' ' + a.name + '=' + visible(a.value.slice(0, a.name === 'class' ? 80 : 40));
                        });
                        if (node.checked === true) line += ' [checked]';
                    }
                    if (line) { line = new Array(depth + 1).join(' ') + line; out.push(line); size += line.length; }
                    if (node.nodeType === 1 && node.tagName.toLowerCase() !== 'svg') {
                        Array.prototype.slice.call(node.childNodes).forEach(function(child) { walk(child, depth + 1); });
                    }
                }
                walk(card, 0);
                if (size > 7000) out.push('(잘림)');
                return out.join('\n');
            }
        """

        /**
         * Claude Code 웹의 질문 카드 해석. 읽기와 답 전송이 함께 씀. 2026-12-01 실기기 카드 구조 기준.
         * 선택지는 button[data-question-answer], 선택 상태는 aria-pressed, 단일 선택은 radio-mark 표시.
         * 복수 선택 카드의 표시는 아직 보지 못해, radio-mark 가 없으면 복수 선택으로 봄.
         */
        private const val QUESTION_CARD_JS = """
            function questionCard() {
                var answers = queryAllDeep('button[data-question-answer]');
                if (!answers.length) return null;
                var el = answers[answers.length - 1].closest('[data-approval-card-root]');
                if (!el) return null;
                function isOther(b) { return /^(기타|other)$/i.test(b.getAttribute('aria-label') || ''); }
                function textOf(node) { return node ? (node.textContent || '').trim() : ''; }
                var buttons = Array.prototype.slice.call(el.querySelectorAll('button[data-question-answer]'));
                var options = buttons.filter(function(b) { return !isOther(b); }).map(function(b) {
                    var body = Array.prototype.slice.call(b.children).filter(function(c) { return c.tagName === 'DIV'; })[0];
                    var label = body && body.children.length ? textOf(body.children[0]) : textOf(body || b);
                    var description = body && body.children.length > 1 ? textOf(body.children[1]) : '';
                    return { label: label, description: description === label ? '' : description, selected: b.getAttribute('aria-pressed') === 'true', el: b };
                });
                var question = (el.getAttribute('aria-label') || '').trim();
                if (!question || !options.length) return null;
                // 제출·다음·건너뛰기. 질문 사이를 오가는 화살표는 aria-label 만 있어 글자로 걸러짐
                function action(pattern) {
                    return Array.prototype.slice.call(el.querySelectorAll('button')).filter(function(b) {
                        return !b.getAttribute('aria-label') && pattern.test(textOf(b));
                    })[0] || null;
                }
                return {
                    el: el,
                    question: question,
                    options: options,
                    multiSelect: !el.querySelector('.epitaxy-radio-mark'),
                    other: buttons.filter(isOther)[0] || null,
                    submit: action(/^(제출|다음|submit|next)/i)
                };
            }
        """

        /**
         * 질문 카드에 답하는 순서. 단계마다 카드를 다시 읽고, 누르기 전에 선택 상태를 확인해
         * 원하는 상태로 맞춤 (이미 선택된 것을 눌러 해제하지 않음).
         * 사용자가 본 질문이 아니면 누르지 않고, 카드가 사라지거나 다른 질문이 되어야 성공(ok).
         */
        private const val ANSWER_FLOW_JS = """
            function runAnswer(question, idxs, text) {
                var steps = [];
                function finish(status) { report({ status: status, steps: steps }); }
                function current() {
                    var card = questionCard();
                    return card && card.question === question ? card : null;
                }
                var first = current();
                if (!first) return finish(questionCard() ? 'mismatch' : 'nocard');
                if (!idxs.length && !text) return finish('noop');
                if (idxs.some(function(i) { return i < 0 || i >= first.options.length; })) return finish('nooption');
                var multi = first.multiSelect;
                if (!multi && idxs.length + (text ? 1 : 0) > 1) return finish('single');
                var pressed = function(b) { return !!b && b.getAttribute('aria-pressed') === 'true'; };
                var clicks = 0;

                // 한 번에 하나씩 눌러 원하는 선택 상태로 맞춤
                function nextToggle(card) {
                    for (var i = 0; i < card.options.length; i++) {
                        var want = idxs.indexOf(i) >= 0;
                        var option = card.options[i];
                        // 단일 선택은 다른 것을 고르면 자동으로 해제되므로 해제하러 누르지 않음
                        if (want !== option.selected && (want || multi)) return { name: '선택 ' + i, el: option.el };
                    }
                    if (text && !pressed(card.other)) return card.other ? { name: '기타', el: card.other } : null;
                    if (!text && multi && pressed(card.other)) return { name: '기타 해제', el: card.other };
                    return null;
                }
                function select() {
                    var card = current();
                    if (!card) {
                        // 단일 선택은 누르자마자 다음으로 넘어갈 수 있음
                        return finish(!multi && clicks > 0 && !text ? 'ok' : 'changed');
                    }
                    var step = nextToggle(card);
                    if (!step) return text ? write(0) : submit(0);
                    if (++clicks > card.options.length + 2) return finish('select-failed');
                    steps.push(step.name);
                    fullClick(step.el);
                    setTimeout(select, 400);
                }
                function findInput(card) {
                    return card.el.querySelector('textarea, input[type="text"], input:not([type]), [contenteditable="true"]');
                }
                function write(tries) {
                    var card = current();
                    if (!card) return finish('changed');
                    if (!card.other) return finish('noinput');
                    var input = findInput(card);
                    if (!input) {
                        if (tries >= 6) return finish('noinput');
                        return setTimeout(function() { write(tries + 1); }, 400);
                    }
                    steps.push('입력');
                    input.focus();
                    if (input.isContentEditable) {
                        document.execCommand('selectAll');
                        document.execCommand('insertText', false, text);
                    } else {
                        var proto = input.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                        Object.getOwnPropertyDescriptor(proto, 'value').set.call(input, text);
                        input.dispatchEvent(new Event('input', { bubbles: true }));
                    }
                    setTimeout(function() { submit(0); }, 400);
                }
                function submit(tries) {
                    var card = current();
                    if (!card) return finish('ok');
                    var button = card.submit;
                    if (button && !button.disabled && button.getAttribute('aria-disabled') !== 'true') {
                        steps.push('제출');
                        fullClick(button);
                        return verify(0);
                    }
                    if (tries < 5) return setTimeout(function() { submit(tries + 1); }, 300);
                    finish('nosubmit');
                }
                function verify(tries) {
                    if (!current()) return finish('ok');
                    if (tries >= 10) return finish('stuck');
                    setTimeout(function() { verify(tries + 1); }, 300);
                }
                select();
            }
        """

        /** claude.ai 의 모델 변경 확인창 처리. 고른 모델 이름이 적힌 확인창에서만 '모델 변경'을 누름 */
        private const val MODEL_CONFIRM_JS = """
            function modelConfirmDialog() {
                var ds = queryAllDeep('[role="alertdialog"]');
                for (var i = 0; i < ds.length; i++) {
                    if (/모델을 변경|(change|switch) (the )?model/i.test(ds[i].innerText || '')) return ds[i];
                }
                return null;
            }
            function dialogButton(dialog, pattern) {
                var bs = dialog.querySelectorAll('button');
                for (var i = 0; i < bs.length; i++) {
                    if (!bs[i].disabled && pattern.test((bs[i].innerText || '').trim())) return bs[i];
                }
                return null;
            }
            function confirmModelChange(target) {
                var dialog = modelConfirmDialog();
                if (!dialog) return false;
                var body = (dialog.innerText || '').toLowerCase();
                var words = String(target).toLowerCase().split(/[^a-z]+/).filter(function(w) { return w.length > 2 && w !== 'claude'; });
                if (!words.length || !words.every(function(w) { return body.indexOf(w) !== -1; })) return false;
                var ok = dialogButton(dialog, /^(모델 변경|change model|switch model)$/i);
                if (!ok) return false;
                ok.click();
                return true;
            }
            function dismissModelConfirm() {
                var dialog = modelConfirmDialog();
                var cancel = dialog && dialogButton(dialog, /^(취소|cancel)$/i);
                if (cancel) cancel.click();
            }
        """

        private const val WAIT_JS = """
            // stepMs 간격으로 확인. find(지난 ms) 가 값을 주면 바로 done(값), limitMs 가 지나면 done(null)
            function waitFor(find, limitMs, stepMs, done) {
                var waited = 0;
                (function check() {
                    var value = null;
                    try { value = find(waited); } catch (e) {}
                    if (value) { done(value); return; }
                    if (waited >= limitMs) { done(null); return; }
                    waited += stepMs;
                    setTimeout(check, stepMs);
                })();
            }
            // read 가 같은 sig 를 연속 두 번 줄 때만 값을 돌려줌 (그리는 중인 메뉴를 읽지 않게)
            function whenStable(read) {
                var last = null;
                return function(waited) {
                    var value = read(waited);
                    var same = !!value && value.sig === last;
                    last = value ? value.sig : null;
                    return same ? value : null;
                };
            }
        """

        private const val PICKER_FIND_JS = """
            function pickerLabel(b) { return ((b.innerText || '') + ' ' + (b.getAttribute('aria-label') || '')).trim(); }
            var VNUM = /(opus|sonnet|haiku|fable|gemini|gpt|neon|hydrogen)[^a-z0-9]{0,3}\d/i;
            // strictOnly: 모델 이름·모델 선택이 분명한 버튼만 (화면이 덜 그려진 때 다른 버튼을 고르지 않게)
            function findPicker(strictOnly) {
                var inputs = queryAllDeep('[contenteditable="true"], textarea, [role="textbox"]');
                for (var i = 0; i < inputs.length; i++) {
                    var p = inputs[i];
                    for (var up = 0; up < 7 && p; up++) {
                        p = p.parentElement;
                        if (!p) break;
                        var bs = p.querySelectorAll('button, [role="button"], [aria-haspopup]');
                        for (var j = 0; j < bs.length; j++) { if (VNUM.test(pickerLabel(bs[j]))) return bs[j]; }
                    }
                }
                var all = queryAllDeep('button, [role="button"], [aria-haspopup]');
                var last = null;
                for (var k = 0; k < all.length; k++) { if (VNUM.test(pickerLabel(all[k]))) last = all[k]; }
                if (last) return last;
                for (var n = 0; n < all.length; n++) {
                    if (/모드 선택|모델 선택|mode picker|model selector|select (a )?model/i.test(pickerLabel(all[n]))) return all[n];
                }
                if (strictOnly) return null;
                for (var m = 0; m < all.length; m++) {
                    if (/gemini|claude|gpt|sonnet|opus|haiku|neon|hydrogen|model|모델|모드 선택/i.test(pickerLabel(all[m]))) return all[m];
                }
                return null;
            }
        """

        private const val DEEP_QUERY_JS = """
            function queryAllDeep(selector) {
                var results = [];
                function walk(root) {
                    if (!root || !root.querySelectorAll) return;
                    try {
                        var found = root.querySelectorAll(selector);
                        for (var i = 0; i < found.length; i++) results.push(found[i]);
                    } catch(e) {}
                    try {
                        var all = root.querySelectorAll('*');
                        for (var j = 0; j < all.length; j++) {
                            if (all[j].shadowRoot) walk(all[j].shadowRoot);
                            if (all[j].__mbtaShadowRoot && all[j].__mbtaShadowRoot !== all[j].shadowRoot) walk(all[j].__mbtaShadowRoot);
                            if (all[j].tagName === 'IFRAME') {
                                try {
                                    if (all[j].contentDocument) walk(all[j].contentDocument);
                                } catch(e) {}
                            }
                        }
                    } catch(e) {}
                }
                walk(document);
                return results;
            }
        """
    }
}
