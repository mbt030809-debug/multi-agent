package com.mbta.app.data

import android.content.Context
import com.mbta.app.model.ScheduleCalculator
import com.mbta.app.model.ScheduledTask
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 예약 작업(스케줄러) 목록을 앱 내부 저장소(scheduled_tasks.json)에 안전하게 저장·조회한다.
 */
object ScheduleStore {
    private const val FILE_NAME = "scheduled_tasks.json"
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    fun fileFor(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    fun load(context: Context): List<ScheduledTask> = loadFromFile(fileFor(context))

    fun save(context: Context, tasks: List<ScheduledTask>) = saveToFile(fileFor(context), tasks)

    fun upsert(context: Context, task: ScheduledTask, nowMs: Long = System.currentTimeMillis()): List<ScheduledTask> =
        synchronized(lock) {
            val file = fileFor(context)
            val current = loadFromFile(file)
            val nextAt = ScheduleCalculator.computeNextRunAtMs(task, nowMs) ?: 0L
            val normalized = task.copy(nextRunAtMs = nextAt)
            val updated = if (current.any { it.id == normalized.id }) {
                current.map { if (it.id == normalized.id) normalized else it }
            } else {
                current + normalized
            }
            saveToFile(file, updated)
            updated
        }

    fun delete(context: Context, taskId: String): List<ScheduledTask> =
        synchronized(lock) {
            val file = fileFor(context)
            val updated = loadFromFile(file).filterNot { it.id == taskId }
            saveToFile(file, updated)
            updated
        }

    fun updateTask(
        context: Context,
        taskId: String,
        transform: (ScheduledTask) -> ScheduledTask
    ): List<ScheduledTask> = synchronized(lock) {
        val file = fileFor(context)
        val updated = loadFromFile(file).map { if (it.id == taskId) transform(it) else it }
        saveToFile(file, updated)
        updated
    }

    internal fun loadFromFile(file: File): List<ScheduledTask> = synchronized(lock) {
        if (!file.isFile) return emptyList()
        runCatching {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) emptyList() else json.decodeFromString<List<ScheduledTask>>(raw)
        }.getOrElse { emptyList() }
    }

    internal fun saveToFile(file: File, tasks: List<ScheduledTask>) = synchronized(lock) {
        runCatching {
            file.parentFile?.mkdirs()
            val encoded = json.encodeToString(tasks)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(encoded, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(encoded, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
