package com.dan.airbxl

import com.dan.airbxl.i18n.Tr
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

/** Heure locale (0–23) à Bruxelles. */
fun localHour(ms: Long, utcOffsetSeconds: Int): Int =
    (((ms / 1000 + utcOffsetSeconds) / 3600) % 24).toInt()

/** Heure locale à Bruxelles, au format court de la langue de [t] (API de la plateforme) : « 14:05 ». */
fun formatTime(ms: Long, utcOffsetSeconds: Int, t: Tr): String {
    val totalMin = (ms / 1000 + utcOffsetSeconds) / 60
    return t.clock(((totalMin / 60) % 24).toInt(), (totalMin % 60).toInt())
}
