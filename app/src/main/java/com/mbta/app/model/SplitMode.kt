package com.mbta.app.model

import kotlinx.serialization.Serializable

@Serializable
enum class SplitMode {
    SINGLE,
    SPLIT_VERTICAL,
    SPLIT_HORIZONTAL
}
