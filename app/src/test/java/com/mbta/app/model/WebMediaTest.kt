package com.mbta.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebMediaTest {
    @Test
    fun 이미지와_링크_이미지를_읽고_코드_안은_무시() {
        val found = WebMedia.images("글 ![a](https://x.test/a.png) [![b](file:///d/b.png)](https://x.test/p) `![c](https://x.test/c.png)`")
        assertEquals(listOf("a", "b"), found.map { it.alt })
        assertEquals(listOf(null, "https://x.test/p"), found.map { it.link })
    }

    @Test
    fun 미디어_표식_줄은_카드와_A2UI_가_됨() {
        val video = WebMedia.card("[▶ 영상](https://x.test/v.mp4)")!!
        assertEquals(WebMedia.CardKind.VIDEO, video.kind)
        assertTrue(WebMedia.a2ui(video).contains("\"component\":\"Video\""))
        assertEquals(WebMedia.CardKind.AUDIO, WebMedia.card("[▶ 소리](https://x.test/v.mp3)")?.kind)
        assertEquals(WebMedia.CardKind.WIDGET, WebMedia.card("[🧩 지도](https://x.test/c)")?.kind)
        assertEquals(null, WebMedia.card("보기 [▶ 영상](https://x.test/v.mp4) 참고"))
    }

    @Test
    fun data_주소는_파일로_바꾸고_실패는_안내로_남김() {
        val text = "![그림](data:image/png;base64,AAAA) ![늦음](mbta-media:m1)"
        assertEquals(
            "![그림](file:///w/1.png) [⚠️ 표시하지 못한 이미지 — 웹에서 보기]",
            WebMedia.persist(text) { "file:///w/1.png" }
        )
        assertEquals(
            "![그림](file:///w/1.png) [⚠️ 표시하지 못한 이미지 — 웹에서 보기](https://gemini.google.com/app/1)",
            WebMedia.persist(text, "https://gemini.google.com/app/1") { "file:///w/1.png" }
        )
        val bare = WebMedia.card("[⚠️ 표시하지 못한 이미지 — 웹에서 보기]", "https://gemini.google.com/app/1")!!
        assertEquals(WebMedia.CardKind.UNSUPPORTED, bare.kind)
        assertEquals("https://gemini.google.com/app/1", bare.url)
        assertTrue(WebMedia.a2ui(bare).contains("웹에서 보기"))
        val preview = WebMedia.card("## 이 앱을 미리 보시겠어요?", "https://gemini.google.com/app/1")!!
        assertEquals(WebMedia.CardKind.WIDGET, preview.kind)
        assertEquals("https://gemini.google.com/app/1", preview.url)
        assertFalse(WebMedia.persist("![그림](data:image/png;base64,AAAA)") { null }.contains("data:"))
        assertEquals("[이미지 받는 중] [파일 받는 중]", WebMedia.pending("![a](mbta-media:m1) [📎 f](mbta-media:m2)"))
    }

    @Test
    fun 비교와_넘기기에는_기기_주소를_쓰지_않음() {
        assertEquals(WebMedia.compareKey("![a](https://x.test/1?sig=1)"), WebMedia.compareKey("![a](file:///w/2.png)"))
        assertEquals("[이미지: a]", WebMedia.forPrompt("![a](file:///w/2.png)"))
        assertEquals("![a](https://x.test/a.png)", WebMedia.forPrompt("![a](https://x.test/a.png)"))
    }

    @Test
    fun 쿠키는_AI_사이트에만_내부망은_막음() {
        assertTrue(WebMedia.sendsCookie("https://files.oaiusercontent.com/a"))
        assertFalse(WebMedia.sendsCookie("http://chatgpt.com/a"))
        assertFalse(WebMedia.sendsCookie("https://chatgpt.com.evil.test/a"))
        listOf("http://127.0.0.1/a", "http://localhost/a", "http://192.168.0.2/a", "http://[::1]/a", "http://2130706433/a")
            .forEach { assertTrue(it, WebMedia.isPrivateHost(it)) }
        assertFalse(WebMedia.isPrivateHost("https://x.test/a.png"))
    }

    @Test
    fun HTML과_SVG_코드블록만_미리보기_대상으로_판별() {
        assertTrue(WebMedia.isPreviewableHtml("html", "<div>hi</div>"))
        assertTrue(WebMedia.isPreviewableHtml("HTML", "<p>ok</p>"))
        assertTrue(WebMedia.isPreviewableHtml("code", "<!DOCTYPE html><html><body>hi</body></html>"))
        assertTrue(WebMedia.isPreviewableHtml("svg", "<svg width=\"10\"></svg>"))
        assertFalse(WebMedia.isPreviewableHtml("kotlin", "fun main() {}"))
        assertFalse(WebMedia.isPreviewableHtml("html", "   "))
        assertTrue(WebMedia.wrapHtmlForPreview("svg", "<svg></svg>").contains("<!DOCTYPE html>"))
        assertEquals("<h1>a</h1>", WebMedia.wrapHtmlForPreview("html", "<h1>a</h1>"))
    }
}
