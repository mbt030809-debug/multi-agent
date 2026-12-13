package com.mbta.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CollapsibleMessageParserTest {

    @Test
    fun `parseProgressLog extracts last sentence from chat delta`() {
        val raw = """
            ⏳ 작업 진행 로그:
            ▶ agy -p test 실행 중...
            🔗 Antigravity 세션 연결됨
            🔧 read_file
            💬 파일을 확인했습니다. 이제 수정합니다.
        """.trimIndent()

        val parsed = CollapsibleMessageParser.parseProgressLog(raw)!!
        assertEquals("", parsed.prefixText)
        assertEquals(4, parsed.logLines.size)
        assertEquals("💬 이제 수정합니다.", parsed.lastSummary)
    }

    @Test
    fun `parseProgressLog keeps tool line as last summary`() {
        val raw = "앞 안내\n\n⏳ 작업 진행 로그:\n🔗 연결됨\n🔧 run_command: git status"
        val parsed = CollapsibleMessageParser.parseProgressLog(raw)!!
        assertEquals("앞 안내", parsed.prefixText)
        assertEquals(2, parsed.logLines.size)
        assertEquals("🔧 run_command: git status", parsed.lastSummary)
    }

    @Test
    fun `parseProgressLog returns null for regular message`() {
        assertNull(CollapsibleMessageParser.parseProgressLog("일반 답변입니다."))
    }

    @Test
    fun `parseUserMessageAttachments extracts path attachments and merges metadata`() {
        val raw = """
            이거 봐줘
            [📎 첨부: shot1.jpg]
            경로: /data/data/com.termux/files/home/mbta-uploads/1_shot1.jpg
            [📎 첨부: shot2.jpg]
            경로: /data/data/com.termux/files/home/mbta-uploads/2_shot2.jpg
        """.trimIndent()
        val meta = listOf(
            AttachmentEntry(name = "shot1.jpg", size = 1024L, thumbPath = "/thumb/1.jpg"),
            AttachmentEntry(name = "shot2.jpg", size = 2048L, thumbPath = "/thumb/2.jpg")
        )

        val parsed = CollapsibleMessageParser.parseUserMessageAttachments(raw, meta)
        assertEquals("이거 봐줘", parsed.bodyText)
        assertEquals(2, parsed.attachments.size)
        assertEquals("shot1.jpg", parsed.attachments[0].name)
        assertEquals("/data/data/com.termux/files/home/mbta-uploads/1_shot1.jpg", parsed.attachments[0].path)
        assertEquals(1024L, parsed.attachments[0].size)
        assertEquals("/thumb/1.jpg", parsed.attachments[0].thumbPath)
        assertEquals("/data/data/com.termux/files/home/mbta-uploads/2_shot2.jpg", parsed.attachments[1].path)
    }

    @Test
    fun `parseUserMessageAttachments handles inline text and web-only meta`() {
        val raw = "확인해줘\n\n[📎 첨부: log.txt]\n```\nline1\nline2\n```"
        val parsed = CollapsibleMessageParser.parseUserMessageAttachments(raw)
        assertEquals("확인해줘", parsed.bodyText)
        assertEquals(1, parsed.attachments.size)
        assertEquals("log.txt", parsed.attachments[0].name)

        val webOnly = CollapsibleMessageParser.parseUserMessageAttachments(
            "웹 첨부 확인",
            listOf(AttachmentEntry(name = "pic.png", size = 500L, thumbPath = "/t.jpg", mime = "image/png"))
        )
        assertEquals("웹 첨부 확인", webOnly.bodyText)
        assertEquals(1, webOnly.attachments.size)
        assertEquals("pic.png", webOnly.attachments[0].name)
        assertEquals("image/png", webOnly.attachments[0].mime)
    }

    @Test
    fun `parseUserMessageAttachments preserves rawBlock for round-trip restore`() {
        val raw = "봐줘\n[📎 첨부: shot.jpg]\n경로: /tmp/shot.jpg"
        val parsed = CollapsibleMessageParser.parseUserMessageAttachments(
            raw,
            listOf(AttachmentEntry(name = "shot.jpg", size = 321L, thumbPath = "/thumb/s.jpg", mime = "image/jpeg"))
        )
        assertEquals("봐줘", parsed.bodyText)
        assertEquals("[📎 첨부: shot.jpg]\n경로: /tmp/shot.jpg", parsed.attachments.single().rawBlock)
        assertEquals("image/jpeg", parsed.attachments.single().mime)
    }

    @Test
    fun `formatQueuedPromptLabel hides attachment markup and keeps plain text`() {
        val plain = CollapsibleMessageParser.parseUserMessageAttachments("일반 대기 텍스트")
        assertEquals("일반 대기 텍스트", CollapsibleMessageParser.formatQueuedPromptLabel(plain))

        val attOnly = CollapsibleMessageParser.parseUserMessageAttachments(
            "[📎 첨부: shot.jpg]\n경로: /data/data/com.termux/files/home/mbta-uploads/shot.jpg"
        )
        assertEquals("📎 shot.jpg", CollapsibleMessageParser.formatQueuedPromptLabel(attOnly))

        val withBody = CollapsibleMessageParser.parseUserMessageAttachments(
            "이 화면 확인해줘\n[📎 첨부: a.jpg]\n경로: /tmp/a.jpg\n[📎 첨부: b.png]\n경로: /tmp/b.png"
        )
        assertEquals("📎2 이 화면 확인해줘", CollapsibleMessageParser.formatQueuedPromptLabel(withBody))
    }
}
