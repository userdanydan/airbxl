package com.dan.airbxl

import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

/** Heure locale (0–23) à Bruxelles. */
fun localHour(ms: Long, utcOffsetSeconds: Int): Int =
    (((ms / 1000 + utcOffsetSeconds) / 3600) % 24).toInt()

fun formatTime(ms: Long, utcOffsetSeconds: Int): String {
    val totalMin = (ms / 1000 + utcOffsetSeconds) / 60
    val h = (totalMin / 60) % 24
    val m = totalMin % 60
    return "${h}h" + m.toString().padStart(2, '0')
}
