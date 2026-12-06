package com.mbta.app.webview

import android.webkit.WebView
import android.widget.FrameLayout

/**
 * 숨은 웹 창(WebView)의 생성·수명·표시·내비게이션만 담당하는 인터페이스.
 * 화면은 HeadlessWebBridge 구현 세부 대신 이 인터페이스(창 수명) + WebQueries(읽기 조회) + AgentGateway(전송·조작·진단)만 안다.
 */
interface WebHost {
    var onWebViewDropped: ((String) -> Unit)?
    var onNeedLogin: ((String) -> Unit)?
    fun getOrCreateWebView(key: String, requestedUrl: String): WebView
    fun setViewState(viewed: Set<String>, keepAlive: Set<String>)
    fun setFastCheck(key: String, fast: Boolean)
    fun prewake(key: String, url: String)
    fun restartStallClocks()
    fun bindHiddenHost(host: FrameLayout)
    fun attachToHiddenHost(host: FrameLayout, key: String, url: String)
    fun navigateIfNeeded(key: String, desiredUrl: String): Boolean
    fun reload(key: String)
    fun goBack(key: String)
    fun flushCookies()
    fun releaseWebView(key: String)
}
