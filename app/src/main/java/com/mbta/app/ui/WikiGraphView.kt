package com.mbta.app.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * 그래프 뷰 웹 페이지. 그리기·힘 배치·확대·이동·끌기는 force-graph(MIT, assets/force-graph.min.js)가 맡고,
 * 이 글은 색·선택 강조·누르기 동작만 씀. `__LIB__` 에 라이브러리, `__DATA__` 에 노드·링크 JSON 이 들어감
 * (이 글에는 `$` 를 쓰지 않음: 코틀린 치환 변수와 겹침)
 */
internal object WikiGraphHtml {
    fun page(graphJson: String, lib: String): String =
        PAGE.replace("__DATA__", graphJson.replace("</", "<\\/")).replace("__LIB__", lib.replace("</script", "<\\/script"))

    private val PAGE = """
<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,user-scalable=no">
<style>html,body{margin:0;height:100%;background:#1e1e1e;overflow:hidden}#g{position:absolute;left:0;top:0;right:0;bottom:0;touch-action:none}
#b{position:absolute;right:8px;top:8px;display:flex;gap:6px}
#b button{min-width:34px;height:34px;border:0;border-radius:8px;background:rgba(80,80,90,.85);color:#fff;font:15px sans-serif}
#t{position:absolute;left:8px;bottom:6px;right:8px;color:#dadada;font:12px sans-serif;pointer-events:none;text-shadow:0 0 3px #000}</style></head>
<body><div id="g"></div><div id="b"><button id="zi">＋</button><button id="zo">－</button><button id="zf">맞춤</button></div><div id="t"></div><script>__LIB__</script><script>
var DATA = __DATA__;
var el = document.getElementById('g'), tip = document.getElementById('t');
function hue(s) { var h = 0; for (var i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) % 360; return h; }
var ids = {};
var nodes = DATA.nodes.map(function (n) {
  ids[n.id] = true;
  return { id: n.id, title: n.title, project: n.project, degree: n.degree, center: !!n.center, r: 4 + Math.sqrt(n.degree) * 2.6, nb: {} };
});
var byId = {}; nodes.forEach(function (n) { byId[n.id] = n; });
var links = DATA.links.filter(function (l) { return ids[l.source] && ids[l.target]; }).map(function (l) {
  byId[l.source].nb[l.target] = true; byId[l.target].nb[l.source] = true;
  return { source: l.source, target: l.target, score: l.score, rel: l.rel };
});
var selected = null, touched = false;
function color(n) { return n.center ? '#ffffff' : 'hsl(' + hue(n.project || '') + ',55%,62%)'; }
function lit(n) { return !selected || n === selected || !!selected.nb[n.id]; }
function size() { return { w: Math.max(1, window.innerWidth || el.clientWidth || 1), h: Math.max(1, window.innerHeight || el.clientHeight || 1) }; }
function endId(x) { return typeof x === 'object' && x ? x.id : x; }
function setTip() {
  tip.textContent = selected ? selected.title + ' · ' + (selected.project || '-') + ' · 연결 ' + selected.degree + '  (한 번 더 누르면 열기)' : '';
}
var sz = size();
var G = ForceGraph()(el)
  .width(sz.w).height(sz.h).backgroundColor('#1e1e1e')
  .autoPauseRedraw(false)
  .graphData({ nodes: nodes, links: links })
  .nodeRelSize(1).nodeVal(function (n) { return n.r * n.r; })
  .nodeCanvasObject(function (n, ctx, k) {
    ctx.globalAlpha = lit(n) ? 1 : 0.15;
    ctx.beginPath(); ctx.arc(n.x, n.y, n.r, 0, 6.2832); ctx.fillStyle = color(n); ctx.fill();
    if (n === selected) { ctx.lineWidth = 2 / k; ctx.strokeStyle = '#ffd54a'; ctx.stroke(); }
    // 이름은 항상 표시(화면에서 같은 크기). 선택 중이면 이웃만 밝게
    ctx.font = (8 / k) + 'px sans-serif'; ctx.textAlign = 'center'; ctx.fillStyle = '#e6e6e6';
    ctx.fillText(n.title.length > 14 ? n.title.slice(0, 14) + '…' : n.title, n.x, n.y + n.r + 8 / k);
    ctx.globalAlpha = 1;
  })
  .nodePointerAreaPaint(function (n, c, ctx) { ctx.fillStyle = c; ctx.beginPath(); ctx.arc(n.x, n.y, n.r + 4, 0, 6.2832); ctx.fill(); })
  .linkColor(function (l) {
    if (!selected) return 'rgba(160,160,160,0.35)';
    return (endId(l.source) === selected.id || endId(l.target) === selected.id) ? 'rgba(255,213,74,0.85)' : 'rgba(160,160,160,0.06)';
  })
  .linkWidth(function (l) { return 0.6 + Math.min(2, (l.score || 0) / 4); })
  .warmupTicks(300).cooldownTicks(200)
  .onNodeClick(function (n) {
    if (selected === n) { if (window.Android) Android.open(n.id); return; }
    selected = n; setTip();
  })
  .onBackgroundClick(function () { selected = null; setTip(); })
  .onEngineStop(function () { if (!touched) G.zoomToFit(0, 30); });
G.d3Force('link').distance(70);
G.d3Force('charge').strength(-90);
// 손댐 판정: 눌렀다 뗀 것만으로는 자동 맞춤을 막지 않고, 실제로 끌었을 때만 막음
var downAt = null, seen = 0;
function alog(m) { try { if (window.Android && Android.log) Android.log(String(m)); } catch (e) {} }
window.addEventListener('error', function (e) { alog('JS오류 ' + e.message + ' @' + e.lineno); });
['touchstart', 'touchend', 'click'].forEach(function (n) {
  window.addEventListener(n, function (e) { alog('이벤트 ' + n + ' target=' + (e.target && (e.target.id || e.target.tagName))); }, true);
});
if (typeof setInterval === 'function') {
  var beats = 0, frames = 0;
  if (typeof requestAnimationFrame === 'function') { (function f() { frames++; requestAnimationFrame(f); })(); }
  var hb = setInterval(function () {
    beats++; var k = G.zoom();
    alog('박동 ' + beats + ' 프레임=' + frames + ' 확대=' + (typeof k === 'number' ? k.toFixed(2) : '-') + ' 보임=' + document.visibilityState + ' 크기=' + innerWidth + 'x' + innerHeight + ' 터치=' + seen);
    if (beats >= 20) clearInterval(hb);
  }, 2000);
}
function dbg() { var k = G.zoom(); if (!selected) tip.textContent = '확대 ×' + (typeof k === 'number' ? Math.round(k * 100) / 100 : '-') + ' · 터치 ' + seen; }
el.addEventListener('pointerdown', function (e) { downAt = { x: e.clientX, y: e.clientY }; seen++; wake(); dbg(); });
el.addEventListener('pointermove', function (e) {
  if (downAt && !touched && Math.abs(e.clientX - downAt.x) + Math.abs(e.clientY - downAt.y) > 12) touched = true;
});
el.addEventListener('pointerup', function () { downAt = null; dbg(); });
// 제스처가 안 먹는 기기에서도 쓰도록 버튼으로 확대·축소·맞춤
document.getElementById('zi').addEventListener('click', function () { touched = true; var k = G.zoom(); if (typeof k === 'number') G.zoom(k * 1.6); wake(); });
document.getElementById('zo').addEventListener('click', function () { touched = true; var k = G.zoom(); if (typeof k === 'number') G.zoom(k / 1.6); wake(); });
document.getElementById('zf').addEventListener('click', function () { touched = false; G.zoomToFit(0, 30); wake(); });
window.addEventListener('resize', function () {
  var s = size(); G.width(s.w).height(s.h);
  if (!touched) G.zoomToFit(0, 30);
});
// 그리기 루프가 시작되지 않거나 멈춘 채로 남는 경우 대비: 루프를 깨우고(wake), 손대기 전까지 몇 차례 즉시 맞춤
function wake() { try { if (G.resumeAnimation) G.resumeAnimation(); } catch (e) {} }
function refit() { wake(); if (!touched && nodes.length) G.zoomToFit(0, 30); }
if (nodes.length) G.zoomToFit(0, 30);
wake();
if (typeof setTimeout === 'function') [150, 500, 1200, 2500, 5000].forEach(function (ms) { setTimeout(refit, ms); });
if (document.addEventListener) document.addEventListener('visibilitychange', refit);
</script></body></html>
"""
}

private var cachedLib: String? = null
private fun graphLib(context: android.content.Context): String =
    cachedLib ?: context.assets.open("force-graph.min.js").bufferedReader(Charsets.UTF_8).use { it.readText() }.also { cachedLib = it }

/** 옵시디언 그래프 뷰처럼: 힘으로 퍼진 점과 선, 끌기·확대·이동, 점을 누르면 이웃 강조, 한 번 더 누르면 노트 열기 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
internal fun WikiGraphView(graphJson: String, onOpen: (String) -> Unit, height: Dp = 300.dp, modifier: Modifier = Modifier) {
    val latestOpen = rememberUpdatedState(onOpen)
    key(graphJson) {
        AndroidView(
            modifier = modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(8.dp)),
            factory = { context ->
                WebView(context).apply {
                    setBackgroundColor(0xFF1E1E1E.toInt())
                    settings.javaScriptEnabled = true
                    // 그래프만 보여줌: 파일·내용 접근은 막음
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    addJavascriptInterface(object {
                        @JavascriptInterface
                        fun open(id: String) { post { latestOpen.value(id) } }
                        @JavascriptInterface
                        fun log(msg: String) { android.util.Log.d("WikiGraph", msg) }
                    }, "Android")
                    webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                            android.util.Log.d("WikiGraph", "콘솔 ${m.messageLevel()} ${m.message()} @${m.lineNumber()}")
                            return true
                        }
                    }
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun onRenderProcessGone(view: android.webkit.WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                            android.util.Log.w("WikiGraph", "렌더러 종료 crashed=${detail.didCrash()}")
                            return true
                        }
                    }
                    // 그래프를 끌거나 두 손가락으로 확대하는 동안 바깥 스크롤이 가로채지 않게 함.
                    // 처음 닿을 때만이 아니라 두 번째 손가락·움직임마다 다시 요청하고, 손을 떼면 풀어 줌
                    isFocusable = true
                    isFocusableInTouchMode = true
                    onResume()
                    resumeTimers()
                    isNestedScrollingEnabled = false
                    overScrollMode = android.view.View.OVER_SCROLL_NEVER
                    var touchCount = 0
                    setOnTouchListener { v, e ->
                        if (e.actionMasked != MotionEvent.ACTION_MOVE || ++touchCount % 15 == 0) {
                            android.util.Log.d("WikiGraph", "네이티브 터치 action=${e.actionMasked} 포인터=${e.pointerCount} x=${e.x.toInt()} y=${e.y.toInt()} 창=${v.width}x${v.height} 보임=${v.isShown}")
                        }
                        if (e.actionMasked == MotionEvent.ACTION_DOWN && !v.hasFocus()) v.requestFocus()
                        when (e.actionMasked) {
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.parent?.requestDisallowInterceptTouchEvent(false)
                            else -> v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        false
                    }
                    loadDataWithBaseURL(null, WikiGraphHtml.page(graphJson, graphLib(context)), "text/html", "utf-8", null)
                }
            }
        )
    }
}
