package com.dan.airbxl

import com.dan.airbxl.i18n.Tr
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/*
 * Heure locale de Bruxelles.
 *
 * Toute l'appli raisonne en heure de Bruxelles (position fixe, Anderlecht) : plage d'aération 7 h–22 h,
 * libellés « Demain 07:00 », notes du plan. Les données arrivent en UTC (timestamps Unix).
 *
 * Pourquoi pas un décalage fixe : Open-Meteo donne un seul `utc_offset_seconds` (celui du moment de la
 * requête). Une prévision sur 48 h qui chevauche le changement d'heure aurait alors toutes les heures
 * d'après décalées d'une heure (créneaux et alertes faux deux fois par an).
 *
 * Pourquoi pas une base de fuseaux (kotlinx-datetime) : dans le navigateur (Wasm), elle impose d'embarquer
 * toute la base IANA en JavaScript, pour un seul fuseau. La règle belge tient en quelques lignes :
 * directive européenne 2000/84/CE, appliquée en Belgique — heure d'été (UTC+2) du dernier dimanche de
 * mars au dernier dimanche d'octobre, changement à 01:00 UTC ; sinon heure d'hiver (UTC+1).
 * Si l'UE abandonne un jour le changement d'heure, c'est ici qu'il faudra l'adapter.
 */

/** Instant présent en millisecondes UTC (seule source d'heure réelle ; le serveur, lui, injecte une horloge pour ses tests). */
@OptIn(ExperimentalTime::class)
fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS

/** Décalage de Bruxelles par rapport à UTC à l'instant [ms] : 7200 s en heure d'été, 3600 s sinon. */
fun brusselsOffsetSeconds(ms: Long): Int {
    val year = civilFromDays(ms.floorDiv(DAY_MS)).first
    val summerStart = lastSundayOf(year, 3) * DAY_MS + HOUR_MS // 01:00 UTC
    val summerEnd = lastSundayOf(year, 10) * DAY_MS + HOUR_MS
    return if (ms in summerStart until summerEnd) 7200 else 3600
}

/** Instant [ms] exprimé en millisecondes « murales » de Bruxelles (pour en extraire jour, heure, minute). */
private fun brusselsWallMs(ms: Long): Long = ms + brusselsOffsetSeconds(ms) * 1000L

/** Heure locale (0–23) à Bruxelles. */
fun localHour(ms: Long): Int = (brusselsWallMs(ms).floorDiv(HOUR_MS) % 24).toInt()

/** Jour local à Bruxelles (nombre de jours depuis le 1/1/1970) : pour « aujourd'hui / demain ». */
fun localDay(ms: Long): Long = brusselsWallMs(ms).floorDiv(DAY_MS)

/** Heure locale à Bruxelles, au format court de la langue de [t] (API de la plateforme) : « 14:05 ». */
fun formatTime(ms: Long, t: Tr): String {
    val minutes = brusselsWallMs(ms).floorDiv(60_000L)
    return t.clock((minutes / 60 % 24).toInt(), (minutes % 60).toInt())
}

/** Jours depuis 1970 du dernier dimanche du mois [month] (1–12) de [year]. */
private fun lastSundayOf(year: Int, month: Int): Long {
    val lastDay = daysFromCivil(if (month == 12) year + 1 else year, if (month == 12) 1 else month + 1, 1) - 1
    // 1970-01-01 était un jeudi : jour de semaine 0 = lundi … 6 = dimanche.
    val weekday = (lastDay + 3).mod(7L)
    return lastDay - (weekday - 6).mod(7L)
}

// Conversions calendrier grégorien ↔ jours depuis 1970 (algorithmes « days_from_civil » / « civil_from_days »
// de Howard Hinnant, exacts pour toutes les dates utiles).

private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
    val y = if (month <= 2) year - 1 else year
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val doy = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146097L + doe - 719468
}

private fun civilFromDays(days: Long): Triple<Int, Int, Int> {
    val z = days + 719468
    val era = (if (z >= 0) z else z - 146096) / 146097
    val doe = z - era * 146097
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val day = (doy - (153 * mp + 2) / 5 + 1).toInt()
    val month = (if (mp < 10) mp + 3 else mp - 9).toInt()
    return Triple((yoe + era * 400 + if (month <= 2) 1 else 0).toInt(), month, day)
}
