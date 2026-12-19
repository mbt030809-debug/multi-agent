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

internal fun HeadlessWebBridge.clickWebActionButtonImpl(key: String, label: String, onResult: (Boolean) -> Unit = {}) {
    val slept = sleptUrls[key]
    if (pool[key] == null && slept != null) {
        getOrCreateWebView(key, slept)
        mainHandler.postDelayed({ clickWebActionButtonImpl(key, label, onResult) }, 6000L)
        return
    }
    touch(key)
    val wv = pool[key]
    if (wv == null) {
        onResult(false)
        return
    }
    val norm = label.trim().lowercase()
    val isAllowAction = norm == "허용" || norm == "자동 허용" || norm == "항상 허용"
    val candidates = when (norm) {
        "허용", "자동 허용" -> listOf(
            "자동 허용", "항상 허용", "auto allow", "auto-allow", "always allow", "allow always",
            "허용", "이번만 허용", "승인", "실행", "allow", "allow once", "approve", "run"
        )
        "허용 안 함", "거부" -> listOf("허용 안 함", "거부", "deny", "don't allow", "do not allow", "reject")
        "항상 허용" -> listOf("항상 허용", "자동 허용", "always allow", "allow always", "auto allow")
        else -> listOf(norm)
    }
    val pairedConfirmJson = if (isAllowAction) {
        org.json.JSONArray(listOf("확인", "계속", "계속 진행", "confirm", "continue", "proceed")).toString()
    } else "[]"
    val denySiblingsJson = org.json.JSONArray(
        listOf("취소", "거부", "허용 안 함", "안 함", "cancel", "deny", "reject", "decline", "don't allow", "do not allow")
    ).toString()
    val candJson = org.json.JSONArray(candidates).toString()
    val js = """
        (function() {
            try {
                $DEEP_QUERY_JS
                var cands = $candJson;
                var pairedConfirm = $pairedConfirmJson;
                var denySiblings = $denySiblingsJson;
                var btns = queryAllDeep('button, [role="button"]');
                function btnText(el) {
                    return ((el.innerText || el.textContent || el.getAttribute('aria-label') || '') + '')
                        .replace(/\s+/g, ' ').trim().toLowerCase();
                }
                function isVisibleBtn(el) {
                    if (!el || el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
                    var r = el.getBoundingClientRect();
                    return r.width > 0 && r.height > 0;
                }
                // 1) 우선순위 순으로 정확한 허용/승인 버튼 클릭 (자동 허용·항상 허용 우선)
                for (var j = 0; j < cands.length; j++) {
                    var c = cands[j];
                    for (var i = btns.length - 1; i >= 0; i--) {
                        var b = btns[i];
                        if (!isVisibleBtn(b)) continue;
                        var t = btnText(b);
                        if (!t || t.length > 40) continue;
                        if (t === c) {
                            b.scrollIntoView({block: 'center'});
                            b.click();
                            return '1';
                        }
                    }
                }
                // 2) 같은 카드/컨테이너 안에 취소·거부 버튼이 함께 있을 때만 확인·계속 버튼 클릭
                if (pairedConfirm.length > 0) {
                    for (var i = btns.length - 1; i >= 0; i--) {
                        var b = btns[i];
                        if (!isVisibleBtn(b)) continue;
                        var t = btnText(b);
                        if (!t || t.length > 40 || pairedConfirm.indexOf(t) < 0) continue;
                        var box = b.parentElement;
                        var hasDeny = false;
                        for (var depth = 0; depth < 4 && box && !hasDeny; depth++) {
                            var sibs = box.querySelectorAll('button, [role="button"]');
                            for (var k = 0; k < sibs.length; k++) {
                                if (sibs[k] === b || !isVisibleBtn(sibs[k])) continue;
                                if (denySiblings.indexOf(btnText(sibs[k])) >= 0) { hasDeny = true; break; }
                            }
                            box = box.parentElement;
                        }
                        if (hasDeny) {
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


internal fun HeadlessWebBridge.readWebQuestionImpl(key: String, onResult: (String?) -> Unit) {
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
internal fun HeadlessWebBridge.skipWebQuestionImpl(key: String, onResult: (Boolean) -> Unit) {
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
internal fun HeadlessWebBridge.answerWebQuestionImpl(key: String, question: String, optionIndices: List<Int>, freeText: String, onResult: (Boolean) -> Unit) {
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
