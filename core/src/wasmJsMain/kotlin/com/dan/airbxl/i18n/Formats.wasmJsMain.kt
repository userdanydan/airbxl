@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.dan.airbxl.i18n

// Navigateur : API Intl (pas d'API Java en Wasm). Mêmes conventions CLDR que java.text / java.time.

/** Nombre à N décimales selon la locale (« 21,5 » en fr-BE). */
private fun intlDecimal(value: Double, decimals: Int, locale: String): String =
    js("new Intl.NumberFormat(locale, { minimumFractionDigits: decimals, maximumFractionDigits: decimals }).format(value)")

/** Entier avec séparateur de milliers de la locale. */
private fun intlInteger(value: Double, locale: String): String =
    js("new Intl.NumberFormat(locale, { maximumFractionDigits: 0 }).format(value)")

/** Pourcentage selon la locale (espace insécable avant % en français). Reçoit une fraction (0,55). */
private fun intlPercent(ratio: Double, locale: String): String =
    js("new Intl.NumberFormat(locale, { style: 'percent', maximumFractionDigits: 0 }).format(ratio)")

// Heure « murale » : on la place à minuit UTC + h:m et on formate en UTC (aucun fuseau appliqué).
private fun intlClock(hour: Int, minute: Int, locale: String): String =
    js("new Intl.DateTimeFormat(locale, { timeStyle: 'short', timeZone: 'UTC' }).format(new Date(Date.UTC(1970, 0, 1, hour, minute)))")

internal actual fun platformDecimal(value: Double, decimals: Int, localeTag: String): String = intlDecimal(value, decimals, localeTag)

internal actual fun platformInteger(value: Long, localeTag: String): String = intlInteger(value.toDouble(), localeTag)

internal actual fun platformPercent(percent: Double, localeTag: String): String = intlPercent(percent / 100.0, localeTag)

internal actual fun platformClock(hour: Int, minute: Int, localeTag: String): String = intlClock(hour, minute, localeTag)
