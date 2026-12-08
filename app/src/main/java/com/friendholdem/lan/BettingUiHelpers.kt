package com.friendholdem.lan

import kotlin.math.ceil

internal fun countdownSeconds(deadlineEpochMillis: Long?, nowEpochMillis: Long): Int? =
    deadlineEpochMillis?.let {
        ceil((it - nowEpochMillis).coerceAtLeast(0L) / 1_000.0).toInt().coerceAtMost(20)
    }

internal fun validRaiseAmount(input: String, minimum: Long?, maximum: Long?): Long? {
    if (minimum == null || maximum == null || input.isBlank() || input.any { !it.isDigit() }) return null
    return input.toLongOrNull()?.takeIf { it in minimum..maximum }
}
