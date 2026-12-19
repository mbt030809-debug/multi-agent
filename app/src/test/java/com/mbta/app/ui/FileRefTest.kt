package com.mbta.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileRefTest {
    @Test
    fun plainUrlWithExtension() {
        val r = extractFileRefs("받으세요: https://github.com/a/b/releases/download/v1/MbtA-v1.apk 입니다")
        assertEquals(1, r.size)
        assertEquals("MbtA-v1.apk", r[0].name)
    }

    @Test
    fun markdownLinkUsesLabel() {
        val r = extractFileRefs("[📎 앱 설치파일](https://x.com/files/abc.apk)")
        assertEquals(1, r.size)
        assertEquals("앱 설치파일", r[0].name)
        assertEquals("https://x.com/files/abc.apk", r[0].url)
    }

    @Test
    fun agyFileSchemeLinkIsADevicePath() {
        // agy 의 실제 답 모양: 이름 링크가 file:// 이고 같은 경로가 백틱 안에 한 번 더 나옴 (두 번 세지 않음)
        val path = "/data/data/com.termux/files/home/mbta-agy-img/red_circle.png"
        val r = extractFileRefs("Created the PNG image at [red_circle.png](file://$path) (`$path`).")
        assertEquals(1, r.size)
        assertEquals("red_circle.png", r[0].name)
        assertEquals(path, r[0].path)
        val onlyLink = extractFileRefs("[그림](file:///data/data/com.termux/files/home/a%20b/x.png)")
        assertEquals("/data/data/com.termux/files/home/a b/x.png", onlyLink.single().path)
    }

    @Test
    fun localDevicePaths() {
        val r = extractFileRefs("저장: /storage/emulated/0/Download/report.pdf 그리고 ~/mbta-uploads/shot.png")
        assertEquals(listOf("report.pdf", "shot.png"), r.map { it.name })
        assertTrue(r.all { it.path != null })
    }

    @Test
    fun ignoresSourceCodePathsPagesAndCodeFences() {
        assertTrue(extractFileRefs("/home/user/multi-agent/app/src/Main.kt 수정").isEmpty())
        assertTrue(extractFileRefs("https://claude.ai/code/session_01abc").isEmpty())
        assertTrue(extractFileRefs("```\nhttps://a.com/x.zip\n```").isEmpty())
    }

    @Test
    fun dedupesSameLink() {
        val r = extractFileRefs("[a](https://x.com/f.zip) https://x.com/f.zip")
        assertEquals(1, r.size)
    }

    @Test
    fun dedupesSameFileAcrossTildeAbsAndLocalhostUrlButKeepsDifferentFiles() {
        val sameImg = extractFileRefs(
            "[suwon.png](file:///data/data/com.termux/files/home/storage/downloads/suwon.png) (`~/storage/downloads/suwon.png`)"
        )
        assertEquals(1, sameImg.size)

        val sameApk = extractFileRefs(
            "http://127.0.0.1:8799/MbtA-0.8.71-test176.apk [MbtA-0.8.71-test176.apk](file:///data/data/com.termux/files/home/storage/downloads/MbtA-0.8.71-test176.apk)"
        )
        assertEquals(1, sameApk.size)

        val twoDiff = extractFileRefs(
            "~/storage/downloads/a.png 그리고 ~/storage/downloads/b.png"
        )
        assertEquals(2, twoDiff.size)
    }

    @Test
    fun copyPathsDropTrailingKoreanParticlesAndPunctuation() {
        val text = "Ubuntu proot에는 /usr/local/bin/bh로 설치했고, ~/MbtA/app/a.kt에서 고쳤습니다. 경로는 /data/data/com.termux/files/home/x.txt입니다. 끝: ~/out.apk."
        assertEquals(
            listOf("/usr/local/bin/bh", "~/MbtA/app/a.kt", "/data/data/com.termux/files/home/x.txt", "~/out.apk"),
            extractCopyPaths(text, emptyList())
        )
        assertEquals("/usr/local/bin/bh", cleanPathTail("/usr/local/bin/bh는,"))
    }

    @Test
    fun copyPathsKeepKoreanFolderNames() {
        assertEquals(listOf("~/문서/만화/보고서.md"), extractCopyPaths("저장: ~/문서/만화/보고서.md에서 확인", emptyList()))
        // 한글로만 된 마지막 이름은 실제 이름일 수 있어 그대로 둠
        assertEquals("~/storage/downloads/만화", cleanPathTail("~/storage/downloads/만화"))
    }

    @Test
    fun urlDropsAttachedKoreanParticleButKeepsKoreanPath() {
        assertEquals(
            listOf("https://github.com/login/device"),
            extractHttpUrls("https://github.com/login/device에 직접 들어가세요")
        )
        assertEquals(
            listOf("https://namu.wiki/w/한글"),
            extractHttpUrls("참고: https://namu.wiki/w/한글")
        )
    }
}
