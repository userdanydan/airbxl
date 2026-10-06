package com.dan.airbxl.i18n

import java.text.NumberFormat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

// API Java (CLDR). Même code pour Android et le serveur JVM : deux cibles Kotlin distinctes, d'où
// deux copies identiques (Formats.jvmMain.kt / Formats.androidMain.kt).

internal actual fun platformDecimal(value: Double, decimals: Int, localeTag: String): String =
    NumberFormat.getNumberInstance(Locale.forLanguageTag(localeTag))
        .apply { minimumFractionDigits = decimals; maximumFractionDigits = decimals }
        .format(value)

internal actual fun platformInteger(value: Long, localeTag: String): String =
    NumberFormat.getIntegerInstance(Locale.forLanguageTag(localeTag)).format(value)

internal actual fun platformPercent(percent: Double, localeTag: String): String =
    NumberFormat.getPercentInstance(Locale.forLanguageTag(localeTag)).format(percent / 100.0)

internal actual fun platformClock(hour: Int, minute: Int, localeTag: String): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.forLanguageTag(localeTag))
        .format(LocalTime.of(hour, minute))
