package com.mbta.app.model

/**
 * 대화 글의 줄 간격과 자간 (설정 → 화면 · 대화 표시).
 * [linePercent] 100 과 [letterStep] 0 이 원래 모양. 자간은 한 단계가 0.1sp
 */
data class TextSpacing(val linePercent: Int = 100, val letterStep: Int = 0) {

    /** 저장된 값이 범위를 벗어났으면 범위 안으로 */
    fun limited() = TextSpacing(linePercent.coerceIn(LINE_MIN, LINE_MAX), letterStep.coerceIn(-LETTER_MAX, LETTER_MAX))

    /** 줄 높이(sp). [base] 는 원래 줄 높이. 글자를 크게 확대했을 때 좁은 줄 간격 때문에 글이 겹치지 않게 함 */
    fun lineHeight(base: Float, textSize: Float): Float =
        maxOf(base * linePercent / 100f, minOf(base, textSize * TIGHTEST))

    /** 원래 자간에 더할 값(sp) */
    val extraLetter: Float get() = letterStep / 10f

    val letterLabel: String get() = if (letterStep > 0) "+$letterStep" else "$letterStep"

    companion object {
        const val LINE_MIN = 60
        const val LINE_MAX = 160
        const val LINE_STEP = 10
        const val LETTER_MAX = 8
        private const val TIGHTEST = 1.15f
    }
}
