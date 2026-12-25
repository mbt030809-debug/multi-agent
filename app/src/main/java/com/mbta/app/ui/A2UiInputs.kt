package com.mbta.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mbta.app.chat.A2UiDates
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 날짜·시간 고르기. 폰의 고르는 창을 띄우고, 고른 값을 ISO 8601 글로 돌려줌 */
@Composable
internal fun A2UiDateField(
    label: String, value: String, date: Boolean, time: Boolean, min: String, max: String, fontScale: Float, onPick: (String) -> Unit
) {
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (label.isNotBlank()) Text(label, fontSize = (11.5f * fontScale).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { pickDateTime(context, value, date, time, min, max, onPick) }, modifier = Modifier.fillMaxWidth()) {
            Text(A2UiDates.shown(value).ifBlank { if (date && time) "날짜와 시간 고르기" else if (date) "날짜 고르기" else "시간 고르기" }, fontSize = (12f * fontScale).sp)
        }
    }
}

private fun pickDateTime(context: Context, value: String, date: Boolean, time: Boolean, min: String, max: String, onPick: (String) -> Unit) {
    val day = A2UiDates.dateOf(value) ?: LocalDate.now()
    val at = A2UiDates.timeOf(value) ?: LocalTime.now()
    fun askTime(picked: LocalDate?) = TimePickerDialog(context, { _, h, m ->
        onPick(A2UiDates.clamp(A2UiDates.iso(picked, LocalTime.of(h, m)), min, max))
    }, at.hour, at.minute, DateFormat.is24HourFormat(context)).show()
    if (!date) return askTime(null)
    val dialog = DatePickerDialog(context, { _, y, m, d ->
        val picked = LocalDate.of(y, m + 1, d)
        if (time) askTime(picked) else onPick(A2UiDates.clamp(A2UiDates.iso(picked, null), min, max))
    }, day.year, day.monthValue - 1, day.dayOfMonth)
    fun millis(d: LocalDate) = d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val from = A2UiDates.dateOf(min)
    val to = A2UiDates.dateOf(max)
    // 앞뒤가 바뀐 범위를 넣으면 창이 앱을 멈추게 함
    if (from == null || to == null || !to.isBefore(from)) {
        from?.let { dialog.datePicker.minDate = millis(it) }
        to?.let { dialog.datePicker.maxDate = millis(it) }
    }
    dialog.show()
}

/** 선택지를 한 줄에 하나씩: 여러 개 고르기는 네모 칸, 하나만 고르기는 동그라미 */
@Composable
internal fun A2UiChoiceList(
    options: List<Pair<String, String>>, selected: Set<String>, multi: Boolean, fontScale: Float, onPick: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        for ((label, value) in options) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { onPick(value) }) {
                if (multi) Checkbox(checked = value in selected, onCheckedChange = { onPick(value) })
                else RadioButton(selected = value in selected, onClick = { onPick(value) })
                Text(label, fontSize = (12f * fontScale).sp)
            }
        }
    }
}
