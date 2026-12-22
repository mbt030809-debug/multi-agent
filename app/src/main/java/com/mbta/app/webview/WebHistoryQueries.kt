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

internal fun HeadlessWebBridge.readCodeLog(wv: WebView, sessionId: String, onlyNew: Boolean, agentName: String, onResult: (List<com.mbta.app.model.ChatMessage>?) -> Unit) {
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
internal fun HeadlessWebBridge.fetchCodeSessionOfflineImpl(key: String, sessionId: String, onResult: (Boolean?) -> Unit) {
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
internal fun HeadlessWebBridge.parseFetchedMessages(json: String, agentName: String): List<com.mbta.app.model.ChatMessage> {
    val list = mutableListOf<com.mbta.app.model.ChatMessage>()
    try {
        val arr = org.json.JSONArray(json)
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val content = persistWebMedia(obj.optString("content")).trim()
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

internal fun HeadlessWebBridge.fetchWebSessionMessagesImpl(
    key: String,
    kind: ConnectionKind,
    url: String,
    agentName: String,
    forceReload: Boolean,
    // 보고 있는 동안의 확인: 열려 있는 화면을 그대로 한 번 읽음 (창 만들기·이동·새로고침·재시도·로그 없음). 항상 onResult 를 부름
    passive: Boolean,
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
    // 답을 읽는 중에는 다시 불러오지 않음 (감시 스크립트가 사라져 요청이 끝나지 않음). 열린 화면을 그대로 읽음
    val reloaded = if (!passive && !navigated && forceReload && !isAnswering(key)) {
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
                var json = inlineCachedMedia(JSON.stringify(out.slice(-40)));
                // 이미지를 받는 중이면 화면이 그대로여도 다음 확인에서 다시 읽음
                if (mediaKeys(json).length) window.__mbtaPollSize = -1;
                return json;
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
                    val content = persistWebMedia(obj.optString("content"), curWvUrl).trim()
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
            // 아직 기기로 옮기는 중인 이미지가 있으면 조금 더 기다림
            val loadingMedia = raw.orEmpty().contains("(mbta-media:")
            if (loadingMedia && !passive && attempt < 16) {
                mainHandler.postDelayed({ attemptFetch(attempt + 1) }, 700L)
                return@evaluateJavascript
            }
            // 보는 중 확인은 다 받은 다음 번에 반영
            if (passive) {
                onResult(if (loadingMedia) emptyList() else list)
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

internal fun HeadlessWebBridge.fetchWebSessionsImpl(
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
internal suspend fun HeadlessWebBridge.refreshAndFetchSessionsImpl(
    key: String,
    kind: ConnectionKind,
    url: String,
    onEarly: (List<ExternalSessionItem>) -> Unit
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

internal suspend fun HeadlessWebBridge.awaitSessions(
    key: String,
    kind: ConnectionKind,
    url: String,
    onPartial: (List<ExternalSessionItem>) -> Unit
): List<ExternalSessionItem> {
    val result = CompletableDeferred<List<ExternalSessionItem>>()
    try {
        fetchWebSessionsImpl(key, kind, url, isWanted = { !result.isCancelled }, onPartial = onPartial) { result.complete(it) }
        return result.await()
    } finally {
        // 목록을 닫으면 읽기도 멈춤
        if (!result.isCompleted) result.cancel()
    }
}

/** claude.ai/code 등 웹 화면에 떠 있는 AI 질문 카드(번호 선택지 + 건너뛰기)를 읽어 JSON으로 반환. 없으면 null */

internal fun HeadlessWebBridge.dumpSidebarDiagnosticsImpl(key: String, onResult: (String) -> Unit) {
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
