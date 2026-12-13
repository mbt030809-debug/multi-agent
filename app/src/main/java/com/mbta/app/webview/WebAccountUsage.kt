package com.mbta.app.webview

import com.mbta.app.model.ExternalSessionItem
import com.mbta.app.webview.HeadlessWebBridge.PendingRequest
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

internal fun HeadlessWebBridge.fetchClaudeWebUsagePercentImpl(key: String, onResult: (Int?, String, Long, Long) -> Unit) {
    val wv = anyViewOf(key)
    if (wv == null) {
        onResult(null, "", 0L, 0L)
        return
    }
    // 같은 연결을 동시에 두 번 조회해도 결과가 섞이지 않게 호출마다 다른 ID
    val usageReqId = "__usage_${key}_${UUID.randomUUID()}"
    val quotedUsageId = JSONObject.quote(usageReqId)
    val js = """
        (function() {
            var usageId = $quotedUsageId;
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
                        if (!data) {
                            window.MbtABridge && window.MbtABridge.onChunk(usageId, '');
                            return;
                        }
                        var h5 = data.five_hour && typeof data.five_hour.utilization === 'number' ? Math.max(0, Math.min(100, Math.round(100 - data.five_hour.utilization))) : null;
                        var d7 = data.seven_day && typeof data.seven_day.utilization === 'number' ? Math.max(0, Math.min(100, Math.round(100 - data.seven_day.utilization))) : null;
                        if (h5 === null && d7 === null) {
                            window.MbtABridge && window.MbtABridge.onChunk(usageId, '');
                            return;
                        }
                        var primary = h5 !== null ? h5 : d7;
                        var parts = [];
                        if (h5 !== null) parts.push('5시간 ' + h5 + '%');
                        if (d7 !== null) parts.push('주간 ' + d7 + '%');
                        var r5 = data.five_hour && data.five_hour.resets_at ? (new Date(data.five_hour.resets_at).getTime() || 0) : 0;
                        var r7 = data.seven_day && data.seven_day.resets_at ? (new Date(data.seven_day.resets_at).getTime() || 0) : 0;
                        var payload = primary + '|' + parts.join(' · ') + '|' + r5 + '|' + r7;
                        window.MbtABridge && window.MbtABridge.onChunk(usageId, payload);
                    })
                    .catch(function(){ window.MbtABridge && window.MbtABridge.onChunk(usageId, ''); });
            } catch(e) { window.MbtABridge && window.MbtABridge.onChunk(usageId, ''); }
        })();
    """.trimIndent()
    var settled = false
    fun finish(remPct: Int?, lbl: String, r5: Long, r7: Long) {
        if (settled) return
        settled = true
        pending.remove(usageReqId)
        onResult(remPct, lbl, r5, r7)
    }
    pending[usageReqId] = PendingRequest(
        inputTokens = 0L,
        onChunk = { payload ->
            if (payload.isBlank()) {
                finish(null, "", 0L, 0L)
            } else {
                val parts = payload.split("|")
                val remPct = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 100)
                val lbl = parts.getOrNull(1).orEmpty().ifBlank { "Claude 계정" }
                val r5 = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                val r7 = parts.getOrNull(3)?.toLongOrNull() ?: 0L
                finish(remPct, lbl, r5, r7)
            }
        },
        onDone = { _, _, _ -> },
        onError = { _ -> finish(null, "", 0L, 0L) }
    )
    mainHandler.postDelayed({ finish(null, "", 0L, 0L) }, 12_000L)
    wv.evaluateJavascript(js, null)
}

internal fun HeadlessWebBridge.fetchChatGptWebUsagePercentImpl(key: String, onResult: (Int?, String) -> Unit) {
    val wv = anyViewOf(key)
    if (wv == null) {
        onResult(null, "")
        return
    }
    // 같은 연결을 동시에 두 번 조회해도 결과가 섞이지 않게 호출마다 다른 ID
    val usageReqId = "__usage_${key}_${UUID.randomUUID()}"
    val quotedUsageId = JSONObject.quote(usageReqId)
    val js = """
        (function() {
            var usageId = $quotedUsageId;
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
                                window.MbtABridge && window.MbtABridge.onChunk(usageId, primary + '|' + parts.join(' · '));
                                return;
                            }
                        }
                        return fetch('/backend-api/conversation_limit', { credentials: 'include' })
                            .then(function(r2) { return r2.ok ? r2.json() : null; })
                            .then(function(d2) {
                                if (d2 && typeof d2.remaining === 'number' && typeof d2.limit === 'number' && d2.limit > 0) {
                                    var pct = Math.max(0, Math.min(100, Math.round((d2.remaining / d2.limit) * 100)));
                                    window.MbtABridge && window.MbtABridge.onChunk(usageId, pct + '|' + d2.remaining + '/' + d2.limit + ' 남음');
                                } else {
                                    window.MbtABridge && window.MbtABridge.onChunk(usageId, '');
                                }
                            });
                    })
                    .catch(function(){ window.MbtABridge && window.MbtABridge.onChunk(usageId, ''); });
            } catch(e) { window.MbtABridge && window.MbtABridge.onChunk(usageId, ''); }
        })();
    """.trimIndent()
    var settled = false
    fun finish(remPct: Int?, lbl: String) {
        if (settled) return
        settled = true
        pending.remove(usageReqId)
        onResult(remPct, lbl)
    }
    pending[usageReqId] = PendingRequest(
        inputTokens = 0L,
        onChunk = { payload ->
            if (payload.isBlank()) {
                finish(null, "")
            } else {
                val parts = payload.split("|", limit = 2)
                val remPct = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 100)
                val lbl = parts.getOrNull(1).orEmpty().ifBlank { "ChatGPT 계정" }
                finish(remPct, lbl)
            }
        },
        onDone = { _, _, _ -> },
        onError = { _ -> finish(null, "") }
    )
    mainHandler.postDelayed({ finish(null, "") }, 12_000L)
    wv.evaluateJavascript(js, null)
}

/**
 * Gemini 웹(gemini.google.com/usage) 페이지를 백그라운드 WebView 로 열어
 * 현재 사용량(5시간)·주간 한도(%) 및 초기화 시각을 읽는다.
 */
internal fun HeadlessWebBridge.fetchGeminiWebUsagePercentImpl(key: String, onResult: (Int?, String, Long, Long) -> Unit) {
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

            // 공용 렌더러가 죽었을 때 기본값(false)이면 앱 프로세스까지 종료됨 → 이 임시 창만 정리하고 조회를 결과 없음으로 끝냄
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                mainHandler.post { finish(null, "", 0L, 0L) }
                return true
            }
        }
        wv.loadUrl("https://gemini.google.com/usage")
    }
}

/**
 * Claude Code 웹 세션의 대화 전체를 기록 API 로 읽음. 읽지 못하면 null (화면 읽기로 대신함).
 * onlyNew: 지난 확인 뒤 새 기록이 없으면 빈 목록
 */

internal fun HeadlessWebBridge.fetchWebAccountNameImpl(key: String, kind: ConnectionKind, url: String, onResult: (String) -> Unit) {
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
        val cur = anyViewOf(key) ?: run { onResult(""); return }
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

internal fun HeadlessWebBridge.checkLoginStatusImpl(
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

