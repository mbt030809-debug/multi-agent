package com.mbta.app.chat

internal val attMarkerRegex = Regex("<<ATT>>([\\s\\S]*?)<</ATT>>")

internal fun stripAttMarker(text: String): String = text.replace(attMarkerRegex, "").trim()
