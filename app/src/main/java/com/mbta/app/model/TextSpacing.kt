package com.mbta.app.model

/**
 * 대화 글의 줄 간격과 자간 (설정 → 화면 · 대화 표시).
 * [linePercent] 100 과 [letterStep] 0 이 원래 모양. 자간은 한 단계가 0.1sp.
 * 모두 글자 확대([scale], 1 이 원래 크기)에 비례함: 글자를 키우거나 줄여도 모양이 같음
 */
data class TextSpacing(val linePercent: Int = 100, val letterStep: Int = 0) {

    /** 저장된 값이 범위를 벗어났으면 범위 안으로 */
    fun limited() = TextSpacing(linePercent.coerceIn(LINE_MIN, LINE_MAX), letterStep.coerceIn(-LETTER_MAX, LETTER_MAX))

    /** 줄 높이(sp). [base] 는 원래 줄 높이, [textSize] 는 확대까지 반영한 글자 크기. 제목처럼 큰 글도 좁은 줄 간격에서 겹치지 않게 함 */
    fun lineHeight(base: Float, textSize: Float, scale: Float): Float =
        maxOf(base * scale * linePercent / 100f, minOf(base * scale, textSize * TIGHTEST))

    /** 자간(sp). [base] 는 원래 자간 */
    fun letterSpacing(base: Float, scale: Float): Float = (base + letterStep / 10f) * scale

    /** 문단·목록 항목 사이의 빈칸. 줄 간격과 같은 비율로 바뀜 */
    fun gap(base: Float, scale: Float): Float = base * scale * linePercent / 100f

    val letterLabel: String get() = if (letterStep > 0) "+$letterStep" else "$letterStep"

    companion object {
        const val LINE_MIN = 60
        const val LINE_MAX = 160
        const val LINE_STEP = 10
        const val LETTER_MAX = 8
        private const val TIGHTEST = 1.15f
    }
}
