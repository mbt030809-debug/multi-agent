package com.mbta.app.webview

/**
 * Gemini 웹을 열 때 채팅이 아니라 '태스크' 모드로 시작하게 하는 보조 기능 (설정 '웹을 태스크로 열기' 가 켜졌을 때만 사용).
 * 새 대화 화면 아래의 '채팅 | 태스크' 전환에서 태스크를 한 번 누름. 화면 구조를 직접 확인하지 못해 이름(글자)으로 찾으며,
 * 못 찾으면 아무것도 하지 않음. 앱의 보내기·답 읽기는 채팅 화면 기준이라 태스크 모드에서 안 맞을 수 있음.
 */
object GeminiTaskMode {
    private val newChat = Regex("""^https://gemini\.google\.com(/u/\d+)?(/app)?/?(\?.*)?(#.*)?$""")

    /** 이전 대화(/app/<id>)가 아니라 새 대화 시작 화면인지 */
    fun isNewChatUrl(url: String?): Boolean = url != null && newChat.matches(url.trim())

    /** 눌렀거나 이미 선택돼 있으면 "1", 못 찾으면 "0" 을 돌려주는 스크립트 */
    fun clickScript(deepQueryJs: String): String = """
        (function() {
            try {
                $deepQueryJs
                var names = ['태스크', 'tasks', 'task'];
                var els = queryAllDeep('button, [role="tab"], [role="radio"], [role="option"], [role="button"], mat-button-toggle, label');
                for (var i = 0; i < els.length; i++) {
                    var el = els[i];
                    var r = el.getBoundingClientRect();
                    if (r.width <= 0 || r.height <= 0) continue;
                    var t = ((el.innerText || el.textContent || el.getAttribute('aria-label') || '') + '').replace(/\s+/g, ' ').trim().toLowerCase();
                    if (!t || t.length > 20 || names.indexOf(t) < 0) continue;
                    var selected = el.getAttribute('aria-selected') === 'true' || el.getAttribute('aria-checked') === 'true' ||
                        el.getAttribute('aria-pressed') === 'true' || /checked|selected|active/.test(el.className || '');
                    if (!selected) el.click();
                    return '1';
                }
                return '0';
            } catch (e) { return '0'; }
        })();
    """.trimIndent()

    /** 웹 앱이 화면을 그리는 데 걸리는 시간을 감안해 몇 번 나눠 시도하는 간격(ms) */
    val retryDelaysMs = longArrayOf(2500L, 5000L, 8000L)
}
