package com.friendholdem.lan

import kotlin.math.ceil

internal fun countdownSeconds(deadlineEpochMillis: Long?, nowEpochMillis: Long): Int? =
    deadlineEpochMillis?.let {
        ceil((it - nowEpochMillis).coerceAtLeast(0L) / 1_000.0).toInt().coerceAtMost(20)
    }

internal fun tournamentElapsedMillis(
    snapshotElapsedMillis: Long,
    snapshotEpochMillis: Long,
    timerRunning: Boolean,
    nowEpochMillis: Long,
): Long = snapshotElapsedMillis + if (timerRunning) {
    (nowEpochMillis - snapshotEpochMillis).coerceAtLeast(0L)
} else 0L

internal fun formatTournamentDuration(remainingMillis: Long): String {
    val totalSeconds = kotlin.math.ceil(remainingMillis.coerceAtLeast(0L) / 1_000.0).toLong()
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%02d:%02d".format(minutes, seconds)
}

internal fun validRaiseAmount(input: String, minimum: Long?, maximum: Long?): Long? {
    if (minimum == null || maximum == null || input.isBlank() || input.any { !it.isDigit() }) return null
    return input.toLongOrNull()?.takeIf { it in minimum..maximum }
}
