package com.mbta.app.chat

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A2UI 날짜·시간 입력칸의 ISO 8601 글을 읽고 쓰는 순수 함수 */
object A2UiDates {
    private val minutes = DateTimeFormatter.ofPattern("HH:mm")

    private fun local(value: String): LocalDateTime? = runCatching { LocalDateTime.parse(value.trim()) }
        .recoverCatching { OffsetDateTime.parse(value.trim()).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime() }.getOrNull()

    fun dateOf(value: String): LocalDate? = local(value)?.toLocalDate() ?: runCatching { LocalDate.parse(value.trim()) }.getOrNull()

    fun timeOf(value: String): LocalTime? = local(value)?.toLocalTime() ?: runCatching { LocalTime.parse(value.trim()) }.getOrNull()

    fun iso(date: LocalDate?, time: LocalTime?): String =
        listOfNotNull(date?.toString(), time?.format(minutes)).joinToString("T")

    /** 입력칸에 보일 글. 읽지 못하는 값은 그대로 */
    fun shown(value: String): String {
        val date = dateOf(value)
        val time = timeOf(value)
        return if (date == null && time == null) value else listOfNotNull(date?.toString(), time?.format(minutes)).joinToString(" ")
    }

    /** [min] 보다 이르면 [min], [max] 보다 늦으면 [max]. 날짜만 있는 한계는 그날 전체로 봄 */
    fun clamp(value: String, min: String, max: String): String {
        val date = dateOf(value)
        val time = timeOf(value)
        fun key(d: LocalDate?, t: LocalTime?, end: Boolean): LocalDateTime =
            (if (date == null) LocalDate.ofEpochDay(0) else d ?: date).atTime(t ?: if (end) LocalTime.MAX else LocalTime.MIN)
        val now = key(date, time, false)
        fun limited(limit: String, end: Boolean): String? {
            val d = dateOf(limit)
            val t = timeOf(limit)
            if (d == null && t == null) return null
            val edge = key(d, t, end)
            if (if (end) !now.isAfter(edge) else !now.isBefore(edge)) return null
            return iso(if (date == null) null else edge.toLocalDate(), if (time == null) null else edge.toLocalTime())
        }
        return limited(min, false) ?: limited(max, true) ?: value
    }
}
