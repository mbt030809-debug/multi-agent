package com.mbta.app.ui

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject

private const val MERMAID_SRC = "https://cdn.jsdelivr.net/npm/mermaid@10.9.1/dist/mermaid.min.js"

/**
 * 답 안의 ```mermaid 코드 블록을 다이어그램으로 그림. 그리지 못하면(인터넷 없음, 문법 오류) 코드를 그대로 보여줌.
 * 코드는 웹 창 안에서 mermaid 가 그리며, 웹 창은 앱과 연결되는 것이 그리는 높이·실패 알림뿐임
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun MermaidBlock(source: String, dark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f) {
    val clipboard = LocalClipboardManager.current
    var heightDp by remember(source) { mutableIntStateOf(160) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    var fullScreen by remember(source) { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth().clickable(enabled = error == null) { fullScreen = true }
    ) {
        Column(modifier = Modifier.padding(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("mermaid (눌러서 전체화면)", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                if (error == null) {
                    ActionSquareBadge("⤢") { fullScreen = true }
                    Spacer(modifier = Modifier.width(4.dp))
                }
                ActionSquareBadge("C") { clipboard.setText(AnnotatedString(source)) }
            }
            if (error == null) {
                AndroidView(
                    modifier = Modifier.fillMaxWidth().height(heightDp.dp),
                    factory = { context ->
                        WebView(context).apply {
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            settings.javaScriptEnabled = true
                            // 다이어그램 그림만 보여줌: 파일·내용 접근은 막음
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            addJavascriptInterface(object {
                                @JavascriptInterface fun size(px: Int) { post { heightDp = px.coerceIn(60, 1200) } }
                                @JavascriptInterface fun fail(message: String) { post { error = message.take(200) } }
                            }, "Mermaid")
                            loadDataWithBaseURL("https://mermaid.local/", mermaidPage(source, dark), "text/html", "utf-8", null)
                        }
                    },
                    onRelease = { it.destroy() }
                )
            } else {
                Text("그리지 못함 · 코드를 보여줍니다 (${error})", fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    Text(source, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }

    if (fullScreen && error == null) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { fullScreen = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxSize()
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("다이어그램 (핀치 확대 · 드래그 이동)", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                        ActionSquareBadge("✕") { fullScreen = false }
                    }
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { context ->
                            WebView(context).apply {
                                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                settings.javaScriptEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.setSupportZoom(true)
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                loadDataWithBaseURL("https://mermaid.local/", mermaidPage(source, dark), "text/html", "utf-8", null)
                            }
                        },
                        onRelease = { it.destroy() }
                    )
                }
            }
        }
    }
}

/** mermaid 를 불러 그리는 페이지. 소스는 JSON 문자열로 넣어 페이지 코드와 섞이지 않게 함 */
internal fun mermaidPage(source: String, dark: Boolean): String {
    val quoted = JSONObject.quote(source).replace("</", "<\\/")
    val theme = if (dark) "dark" else "default"
    return """
        <!doctype html><html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>html,body{margin:0;background:transparent}#out{overflow-x:auto}#out svg{max-width:100%;height:auto}</style>
        </head><body><div id="out"></div>
        <script src="$MERMAID_SRC" onerror="Mermaid.fail('mermaid 를 불러오지 못했습니다 (인터넷 확인)')"></script>
        <script>
        try {
            mermaid.initialize({ startOnLoad: false, theme: '$theme', securityLevel: 'strict' });
            mermaid.render('g', $quoted).then(function(r) {
                document.getElementById('out').innerHTML = r.svg;
                Mermaid.size(Math.ceil(document.documentElement.scrollHeight) + 4);
            }).catch(function(e) { Mermaid.fail(String(e && e.message || e)); });
        } catch (e) { Mermaid.fail(String(e && e.message || e)); }
        </script></body></html>
    """.trimIndent()
}
