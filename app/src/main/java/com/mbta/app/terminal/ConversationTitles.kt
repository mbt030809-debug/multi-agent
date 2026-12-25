package com.mbta.app.terminal

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File

/** CLI 가 대화에 스스로 붙인 제목 */
object ConversationTitles {

    /** 제목이 아직 없거나 제목을 만들지 않는 CLI 면 빈 글. 파일을 읽으므로 화면 스레드에서 부르지 말 것 */
    fun read(kind: String, cliId: String, home: File = LocalWorkspaceOps.homeDir()): String = runCatching {
        when (kind.lowercase()) {
            "claude" -> LocalWorkspaceOps.transcriptFile(kind, cliId, home)?.useLines(Charsets.UTF_8) { claudeTitle(it) }
            "agy" -> agyTitle(File(home, ".gemini/antigravity-cli/conversation_summaries.db"), cliId)
            else -> null
        }
    }.getOrNull().orEmpty()

    /** Claude Code 기록의 `{"type":"ai-title","aiTitle":"…"}`. 첫 답 무렵에 생기므로 앞에서 찾으면 멈춤 */
    internal fun claudeTitle(lines: Sequence<String>): String? = lines
        .filter { "\"ai-title\"" in it.take(300) }
        .mapNotNull { line -> runCatching { JSONObject(line) }.getOrNull()?.takeIf { it.optString("type") == "ai-title" }?.optString("aiTitle") }
        .firstOrNull { it.isNotBlank() }

    private fun agyTitle(db: File, id: String): String? {
        if (!db.isFile || id.isBlank()) return null
        return SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY).use { base ->
            base.rawQuery("SELECT title FROM conversation_summaries WHERE conversation_id = ?", arrayOf(id)).use { row ->
                if (row.moveToFirst()) row.getString(0) else null
            }
        }
    }
}
