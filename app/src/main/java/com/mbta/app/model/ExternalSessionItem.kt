package com.mbta.app.model

/** 웹 사이드바에서 읽은 기존 대화 한 건 */
data class ExternalSessionItem(
    val id: String,
    val title: String,
    val url: String = "",
    val updatedAt: Long = 0L,
    val updatedLabel: String = ""
)
