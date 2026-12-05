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

/** 그래프 뷰 웹 페이지. `__DATA__` 자리에 노드·링크 JSON 이 들어감 (이 글에는 `$` 를 쓰지 않음: 코틀린 치환 변수와 겹침) */
internal object WikiGraphHtml {
    fun page(graphJson: String): String = PAGE.replace("__DATA__", graphJson.replace("</", "<\\/"))

    private val PAGE = """
<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,user-scalable=no">
<style>html,body{margin:0;height:100%;background:#1e1e1e;overflow:hidden}canvas{display:block;touch-action:none}
#t{position:absolute;left:8px;bottom:6px;right:8px;color:#dadada;font:12px sans-serif;pointer-events:none;text-shadow:0 0 3px #000}</style></head>
<body><canvas id="c"></canvas><div id="t"></div><script>
var DATA = __DATA__;
var cv = document.getElementById('c'), ctx = cv.getContext('2d'), tip = document.getElementById('t');
var W = 0, H = 0, dpr = window.devicePixelRatio || 1;
function resize() { W = window.innerWidth; H = window.innerHeight; cv.width = W * dpr; cv.height = H * dpr; cv.style.width = W + 'px'; cv.style.height = H + 'px'; }
resize();
function hue(s) { var h = 0; for (var i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) % 360; return h; }
var byId = {};
var nodes = DATA.nodes.map(function (n, i) {
  var a = i * 2.4, r = 18 * Math.sqrt(i + 1);
  var o = { id: n.id, title: n.title, project: n.project, degree: n.degree, center: !!n.center,
            x: r * Math.cos(a), y: r * Math.sin(a), vx: 0, vy: 0, fixed: false,
            r: 4 + Math.sqrt(n.degree) * 2.6, nb: {} };
  byId[n.id] = o; return o;
});
var links = DATA.links.map(function (l) {
  var s = byId[l.source], t = byId[l.target];
  s.nb[t.id] = true; t.nb[s.id] = true;
  return { s: s, t: t, score: l.score, rel: l.rel };
});
var view = { x: 0, y: 0, k: 1 };
var alpha = 1, selected = null, drag = null, dirty = true, running = false, touched = false;
var projects = {}; nodes.forEach(function (n) { projects[n.project] = true; });
function color(n) { return n.center ? '#ffffff' : 'hsl(' + hue(n.project) + ',55%,62%)'; }

function tick() {
  var i, j, a, b, dx, dy, d2, d, f;
  for (i = 0; i < nodes.length; i++) for (j = i + 1; j < nodes.length; j++) {
    a = nodes[i]; b = nodes[j]; dx = b.x - a.x; dy = b.y - a.y; d2 = dx * dx + dy * dy + 0.5; d = Math.sqrt(d2);
    f = Math.min(2400 / d2, 6) * alpha; dx = dx / d * f; dy = dy / d * f;
    a.vx -= dx; a.vy -= dy; b.vx += dx; b.vy += dy;
  }
  links.forEach(function (l) {
    var ddx = l.t.x - l.s.x, ddy = l.t.y - l.s.y, dd = Math.sqrt(ddx * ddx + ddy * ddy) + 0.01;
    var ff = (dd - 70) * 0.04 * alpha; ddx = ddx / dd * ff; ddy = ddy / dd * ff;
    l.s.vx += ddx; l.s.vy += ddy; l.t.vx -= ddx; l.t.vy -= ddy;
  });
  nodes.forEach(function (n) {
    n.vx -= n.x * 0.006 * alpha; n.vy -= n.y * 0.006 * alpha;
    if (n.fixed) { n.vx = 0; n.vy = 0; return; }
    n.vx *= 0.82; n.vy *= 0.82; n.x += n.vx; n.y += n.vy;
  });
  alpha *= 0.99;
}

function fit() {
  if (!nodes.length || W < 10 || H < 10) return;
  var x0 = 1e9, y0 = 1e9, x1 = -1e9, y1 = -1e9;
  nodes.forEach(function (n) { x0 = Math.min(x0, n.x - n.r); x1 = Math.max(x1, n.x + n.r); y0 = Math.min(y0, n.y - n.r - 12); y1 = Math.max(y1, n.y + n.r + 14); });
  var k = Math.max(0.3, Math.min(1.4, (W - 24) / Math.max(x1 - x0, 1), (H - 24) / Math.max(y1 - y0, 1)));
  view.k = k; view.x = W / 2 - (x0 + x1) / 2 * k; view.y = H / 2 - (y0 + y1) / 2 * k;
}
function sx(n) { return n.x * view.k + view.x; }
function sy(n) { return n.y * view.k + view.y; }
function draw() {
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.fillStyle = '#1e1e1e'; ctx.fillRect(0, 0, W, H);
  if (!nodes.length) { ctx.fillStyle = '#9a9a9a'; ctx.font = '13px sans-serif'; ctx.textAlign = 'center'; ctx.fillText('아직 노트 사이 연결이 없습니다', W / 2, H / 2); return; }
  links.forEach(function (l) {
    var on = selected && (l.s === selected || l.t === selected);
    ctx.strokeStyle = on ? 'rgba(167,139,250,0.95)' : (selected ? 'rgba(130,130,130,0.10)' : 'rgba(130,130,130,0.45)');
    ctx.lineWidth = on ? 1.6 : 1;
    ctx.beginPath(); ctx.moveTo(sx(l.s), sy(l.s)); ctx.lineTo(sx(l.t), sy(l.t)); ctx.stroke();
  });
  ctx.textAlign = 'center'; ctx.font = '11px sans-serif';
  nodes.forEach(function (n) {
    var rel = !selected || n === selected || selected.nb[n.id];
    var rr = Math.max(2.5, n.r * view.k);
    ctx.globalAlpha = rel ? 1 : 0.18;
    ctx.fillStyle = color(n); ctx.beginPath(); ctx.arc(sx(n), sy(n), rr, 0, 6.2832); ctx.fill();
    if (n === selected) { ctx.strokeStyle = '#a78bfa'; ctx.lineWidth = 2; ctx.stroke(); }
    var label = n === selected || (selected && selected.nb[n.id]) || n.center || (view.k >= 0.9 && n.degree >= 2) || view.k >= 1.6;
    if (label && rel) { ctx.fillStyle = '#dadada'; ctx.fillText(n.title.length > 18 ? n.title.slice(0, 17) + '…' : n.title, sx(n), sy(n) + rr + 11); }
    ctx.globalAlpha = 1;
  });
  var names = Object.keys(projects).slice(0, 6), y = 14;
  ctx.textAlign = 'left'; ctx.font = '10px sans-serif';
  names.forEach(function (p) { ctx.fillStyle = 'hsl(' + hue(p) + ',55%,62%)'; ctx.fillRect(8, y - 8, 8, 8); ctx.fillStyle = '#b5b5b5'; ctx.fillText(p, 20, y); y += 13; });
}

function frame() {
  running = false;
  if (alpha > 0.03) { tick(); dirty = true; }
  if (!touched) { fit(); dirty = true; }
  if (dirty) { draw(); dirty = false; }
  if (alpha > 0.03 || drag) { running = true; requestAnimationFrame(frame); }
}
function kick() { if (!running) { running = true; requestAnimationFrame(frame); } }

function hit(px, py) {
  var best = null, bd = 1e9;
  nodes.forEach(function (n) {
    var d = Math.hypot(sx(n) - px, sy(n) - py), lim = Math.max(2.5, n.r * view.k) + 10;
    if (d < lim && d < bd) { best = n; bd = d; }
  });
  return best;
}
function setTip() {
  tip.textContent = selected ? selected.title + '  ·  ' + selected.project + '  ·  연결 ' + selected.degree + '  (한 번 더 누르면 열기)' : '';
}

var pts = {}, pinch = null;
function count() { return Object.keys(pts).length; }
cv.addEventListener('pointerdown', function (e) {
  touched = true;
  cv.setPointerCapture && cv.setPointerCapture(e.pointerId);
  pts[e.pointerId] = { x: e.clientX, y: e.clientY, sx: e.clientX, sy: e.clientY, moved: false };
  if (count() === 2) {
    var k = Object.keys(pts), p = pts[k[0]], q = pts[k[1]];
    pinch = { d: Math.hypot(p.x - q.x, p.y - q.y), k: view.k }; drag = null; return;
  }
  var n = hit(e.clientX, e.clientY);
  drag = n ? { node: n, startSel: selected } : { pan: true, vx: view.x, vy: view.y };
  if (n) { n.fixed = true; alpha = Math.max(alpha, 0.3); }
  kick();
});
cv.addEventListener('pointermove', function (e) {
  var p = pts[e.pointerId]; if (!p) return;
  var mx = e.clientX - p.x, my = e.clientY - p.y;
  if (Math.hypot(e.clientX - p.sx, e.clientY - p.sy) > 6) p.moved = true;
  p.x = e.clientX; p.y = e.clientY;
  if (pinch && count() === 2) {
    var k = Object.keys(pts), a = pts[k[0]], b = pts[k[1]];
    var nk = Math.max(0.3, Math.min(4, pinch.k * Math.hypot(a.x - b.x, a.y - b.y) / pinch.d));
    var cx = (a.x + b.x) / 2, cy = (a.y + b.y) / 2;
    view.x = cx - (cx - view.x) * nk / view.k; view.y = cy - (cy - view.y) * nk / view.k; view.k = nk; dirty = true; kick(); return;
  }
  if (!drag) return;
  if (drag.node) { if (p.moved) { drag.node.x += mx / view.k; drag.node.y += my / view.k; drag.node.vx = 0; drag.node.vy = 0; alpha = Math.max(alpha, 0.3); } }
  else if (drag.pan) { view.x += mx; view.y += my; }
  dirty = true; kick();
});
function up(e) {
  var p = pts[e.pointerId]; delete pts[e.pointerId];
  if (pinch) { if (count() < 2) pinch = null; return; }
  if (!drag) return;
  var d = drag; drag = null;
  if (d.node) {
    d.node.fixed = false;
    if (p && !p.moved) {
      if (d.startSel === d.node) { if (window.Android) Android.open(d.node.id); }
      else { selected = d.node; setTip(); }
    }
  } else if (p && !p.moved) { selected = null; setTip(); }
  dirty = true; kick();
}
cv.addEventListener('pointerup', up);
cv.addEventListener('pointercancel', up);
window.addEventListener('resize', function () { resize(); if (!touched) fit(); dirty = true; kick(); });
for (var w = 0; w < 160 && nodes.length > 1; w++) tick();
fit(); draw(); kick();
</script></body></html>
"""
}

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
                    }, "Android")
                    // 그래프를 끌 때 바깥 스크롤이 가로채지 않게 함
                    setOnTouchListener { v, e ->
                        if (e.actionMasked == MotionEvent.ACTION_DOWN) v.parent?.requestDisallowInterceptTouchEvent(true)
                        false
                    }
                    loadDataWithBaseURL(null, WikiGraphHtml.page(graphJson), "text/html", "utf-8", null)
                }
            }
        )
    }
}
