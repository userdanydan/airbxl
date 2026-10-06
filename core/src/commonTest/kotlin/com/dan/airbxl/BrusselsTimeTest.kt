package com.dan.airbxl

import com.dan.airbxl.data.AirValues
import com.dan.airbxl.data.HourForecast
import com.dan.airbxl.i18n.Lang
import com.dan.airbxl.i18n.Tr
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.HourAdvice
import com.dan.airbxl.logic.Indoor
import com.dan.airbxl.logic.Planner
import com.dan.airbxl.logic.Settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Heure de Bruxelles et changements d'heure (règle UE : dernier dimanche de mars et d'octobre, 01:00 UTC).
 * Dates en UTC écrites en clair pour être relues facilement.
 */
class BrusselsTimeTest {
    private val fr = Tr(Lang.FR)
    private fun utc(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0): Long {
        // jours depuis 1970 (algorithme civil → jours), suffisant pour des dates de test
        val yy = if (mo <= 2) y - 1 else y
        val era = yy / 400
        val yoe = yy - era * 400
        val doy = (153 * (mo + (if (mo > 2) -3 else 9)) + 2) / 5 + d - 1
        val days = era * 146097L + yoe * 365 + yoe / 4 - yoe / 100 + doy - 719468
        return days * 86_400_000L + h * 3_600_000L + mi * 60_000L
    }

    @Test
    fun passageALHeureDHiverLe25Octobre2026A3hDuMatin() {
        assertEquals("02:59", formatTime(utc(2026, 10, 25, 0, 59), fr)) // encore l'heure d'été (UTC+2)
        assertEquals("02:00", formatTime(utc(2026, 10, 25, 1, 0), fr)) // 3 h → 2 h : heure d'hiver (UTC+1)
        assertEquals(7200, brusselsOffsetSeconds(utc(2026, 10, 24, 12)))
        assertEquals(3600, brusselsOffsetSeconds(utc(2026, 10, 26, 12)))
    }

    @Test
    fun passageALHeureDEteLe29Mars2026A2hDuMatin() {
        assertEquals("01:59", formatTime(utc(2026, 3, 29, 0, 59), fr))
        assertEquals("03:00", formatTime(utc(2026, 3, 29, 1, 0), fr))
    }

    @Test
    fun leDernierDimancheEstBienCalculeChaqueAnnee() {
        // 2027 : 28 mars et 31 octobre ; 2028 : 26 mars et 29 octobre
        assertEquals(3600, brusselsOffsetSeconds(utc(2027, 3, 28, 0, 59)))
        assertEquals(7200, brusselsOffsetSeconds(utc(2027, 3, 28, 1, 0)))
        assertEquals(7200, brusselsOffsetSeconds(utc(2027, 10, 31, 0, 59)))
        assertEquals(3600, brusselsOffsetSeconds(utc(2028, 10, 29, 1, 0)))
        assertEquals(3600, brusselsOffsetSeconds(utc(2026, 1, 15, 12)))
    }

    @Test
    fun aujourdhuiEtDemainSuiventLeJourLocalPasLeJourUtc() {
        // 23:30 UTC le 5 octobre = 01:30 le 6 à Bruxelles : c'est déjà « demain » par rapport à 12:00 UTC le 5.
        assertEquals(localDay(utc(2026, 10, 5, 12)) + 1, localDay(utc(2026, 10, 5, 23, 30)))
    }

    /**
     * Le défaut corrigé : une prévision qui traverse le changement d'heure. Le 26 octobre, « 7 h » est
     * 06:00 UTC (et non plus 05:00 UTC comme la veille) : le plan ne doit rien proposer avant 7 h locale.
     */
    @Test
    fun lePlanRespecteLaPlageHoraireApresLeChangementDHeure() {
        val settings = Settings(wakeStartHour = 7, wakeEndHour = 22)
        val start = utc(2026, 10, 24, 22) // samedi 24, minuit local (été)
        val forecast = (0 until 48).map { i ->
            val h = HourForecast(start + i * 3_600_000L, 14.0, 60.0, 0.0, 0.0, 0, 10.0, AirValues(4.0, 9.0, 8.0, 45.0), null)
            HourAdvice(h, Advisor.forHour(h, Indoor(21.0, 55.0), settings))
        }
        val plan = Planner.plan(forecast, utc(2026, 10, 25, 20), settings, null) // dimanche 25, 21 h locale (hiver)
        assertTrue(plan.sessions.isNotEmpty(), plan.notes.toString())
        plan.sessions.forEach { s -> assertTrue(localHour(s.startMs) in 7..22, "séance à ${formatTime(s.startMs, fr)}") }
    }
}
