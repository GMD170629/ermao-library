package com.ermao.library.features.home.ui

import java.time.Instant
import java.time.ZoneId

internal sealed interface HomeLastReadPresentation {
    val instant: Instant

    data class Today(override val instant: Instant) : HomeLastReadPresentation

    data class Yesterday(override val instant: Instant) : HomeLastReadPresentation

    data class Absolute(override val instant: Instant) : HomeLastReadPresentation
}

internal fun homeLastReadPresentation(
    lastReadAtEpochMillis: Long?,
    now: Instant,
    zoneId: ZoneId,
): HomeLastReadPresentation? {
    val instant = lastReadAtEpochMillis?.let(Instant::ofEpochMilli) ?: return null
    val lastRead = instant.atZone(zoneId)
    val today = now.atZone(zoneId).toLocalDate()
    return when (lastRead.toLocalDate()) {
        today -> HomeLastReadPresentation.Today(instant)
        today.minusDays(1) -> HomeLastReadPresentation.Yesterday(instant)
        else -> HomeLastReadPresentation.Absolute(instant)
    }
}
