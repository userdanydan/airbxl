package com.dan.airbxl

import com.dan.airbxl.data.AirValues
import com.dan.airbxl.data.HourForecast
import com.dan.airbxl.data.Pollutant
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.AlertEngine
import com.dan.airbxl.logic.AlertMessage
import com.dan.airbxl.logic.AlertState
import com.dan.airbxl.logic.HourAdvice
import com.dan.airbxl.logic.Indoor
import com.dan.airbxl.logic.OutdoorConditions
import com.dan.airbxl.logic.Planner
import com.dan.airbxl.logic.Settings
import com.dan.airbxl.logic.Zone
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AdvisorTest {
    private val pristine = AirValues(pm25 = 4.0, pm10 = 9.0, no2 = 8.0, o3 = 45.0)
    private val moderate = AirValues(pm25 = 18.0, pm10 = 27.0, no2 = 16.0, o3 = 52.0) // BelAQI 5 typique
    private val polluted = AirValues(pm25 = 40.0, pm10 = 55.0, no2 = 50.0, o3 = 40.0)
    private val settings = Settings()
    private val home = Indoor(21.0, 55.0)

    private fun outdoor(t: Double = 14.0, rh: Double = 60.0, air: AirValues = pristine, rainProb: Double = 0.0, wind: Double = 10.0) =
        OutdoorConditions(t, rh, 0.0, rainProb, wind, air, null)

    @Test
    fun absoluteHumidityMatchesReference() {
        assertTrue(abs(Advisor.absoluteHumidity(20.0, 50.0) - 8.6) < 0.2)
    }

    @Test
    fun coldHumidAirDriesHeatedHome() {
        val rh = Advisor.relativeHumidityAt(5.0, 90.0, 21.0)
        assertTrue(rh in 28.0..35.0, "rh=$rh")
    }

    @Test
    fun belAqiTakesWorstPollutant() {
        assertEquals(2, Advisor.subIndex(Pollutant.PM25, 5.0))
        assertEquals(7, Advisor.belAqi(pristine.copy(no2 = 48.0)))
    }

    @Test
    fun pristineConditionsAreBlue() {
        val a = Advisor.evaluate(outdoor(), home, settings)
        assertEquals(Zone.BLUE, a.zone, a.issues.toString())
        assertTrue(a.score >= 75)
    }

    @Test
    fun belAqi5IsOnlyAcceptable() {
        val a = Advisor.evaluate(outdoor(air = moderate), home, settings)
        assertEquals(Zone.YELLOW, a.zone, a.issues.toString())
    }

    @Test
    fun pollutionRainOrHeatAreRed() {
        assertEquals(Zone.RED, Advisor.evaluate(outdoor(air = polluted), home, settings).zone)
        assertEquals(Zone.RED, Advisor.evaluate(outdoor(rainProb = 80.0), home, settings).zone)
        assertEquals(Zone.RED, Advisor.evaluate(outdoor(t = 32.0, rh = 40.0), Indoor(25.0, 50.0), settings).zone)
    }

    @Test
    fun oneShowerChanceIsEnoughToLoseBlue() {
        assertEquals(Zone.YELLOW, Advisor.evaluate(outdoor(rainProb = 25.0), home, settings).zone)
    }

    // ---------- Planificateur ----------

    private val hour = 3_600_000L
    /** Septembre 2026 : heure d'été à Bruxelles (UTC+2) sur les 48 h de prévision. */
    private val offset = 7200
    /** 0 h locale le 1er jour */
    private val day0 = 1_790_000_000_000L - (1_790_000_000_000L + offset * 1000L).mod(24 * hour)

    private fun forecastOf(airAt: (localHour: Int) -> AirValues): List<HourAdvice> = (0 until 48).map { i ->
        val t = day0 + i * hour
        val h = HourForecast(t, 14.0, 60.0, 0.0, 0.0, 0, 10.0, airAt(i % 24), null)
        HourAdvice(h, Advisor.forHour(h, home, settings))
    }

    @Test
    fun cleanDayGivesTwoSessionsAbout12hApart() {
        val f = forecastOf { pristine }
        val plan = Planner.plan(f, day0 + 6 * hour, settings, null)
        assertEquals(2, plan.sessions.size, plan.notes.toString())
        val gap = (plan.sessions[1].startMs - plan.sessions[0].startMs) / hour
        assertTrue(gap in 9..15, "gap=$gap")
    }

    @Test
    fun pollutedEveningMeansOnlyOneSession() {
        // Matin propre, tout le reste de la journée pollué (ex. trafic + chauffage au bois le soir)
        val f = forecastOf { h -> if (h in 6..10) pristine else polluted }
        val plan = Planner.plan(f, day0 + 6 * hour, settings, null)
        assertEquals(1, plan.sessions.size, plan.notes.toString())
        assertEquals(Zone.BLUE, plan.sessions[0].zone)
        assertTrue(plan.notes.first().contains("Une seule aération"))
    }

    @Test
    fun alwaysAtLeastOneSessionEvenWhenAllRed() {
        val f = forecastOf { h -> if (h == 14) polluted.copy(no2 = 42.0) else polluted }
        val plan = Planner.plan(f, day0 + 6 * hour, settings, null)
        assertEquals(1, plan.sessions.size)
        assertEquals(5, plan.sessions[0].minutes)
    }

    @Test
    fun acceptableNowBeatsSlightlyBetterSlotTomorrow() {
        // 19 h : acceptable maintenant ; demain 7 h pollué ; demain 17 h à peine meilleur
        val slightlyBetter = moderate.copy(o3 = 75.0)
        val f = forecastOf { h -> if (h in 6..10) polluted else if (h == 17) slightlyBetter else moderate }
        val now = day0 + 19 * hour
        val plan = Planner.plan(f, now, settings, null)
        assertTrue(plan.sessions.first().startMs < now + 4 * hour, plan.toString())
    }

    @Test
    fun nextSessionWaitsAfterRecentAiring() {
        val f = forecastOf { pristine }
        val now = day0 + 8 * hour
        val plan = Planner.plan(f, now, settings, lastAiredMs = now - hour)
        assertTrue(plan.sessions.first().startMs >= now + 7 * hour)
    }

    // ---------- Alertes ----------

    @Test
    fun openAlertFiresOnceAtPlannedSession() {
        val f = forecastOf { pristine }
        val now = day0 + 7 * hour + 5 * 60_000
        val plan = Planner.plan(f, now, settings, null)
        val atSession = plan.sessions.first().startMs + 60_000
        val nowAdvice = f.first { it.hour.timeMs == plan.sessions.first().startMs }.advice
        val (s1, m1) = AlertEngine.evaluate(nowAdvice, plan, settings, AlertState(), atSession) { "" }
        assertEquals(listOf(AlertMessage.Kind.OPEN), m1.map { it.kind })
        val (_, m2) = AlertEngine.evaluate(nowAdvice, plan, settings, s1, atSession + 15 * 60_000) { "" }
        assertTrue(m2.isEmpty())
    }

    @Test
    fun closeAlertWhenAirTurnsRedWithWindowsOpen() {
        val bad = Advisor.evaluate(outdoor(air = polluted), home, settings)
        val plan = Planner.plan(forecastOf { pristine }, day0 + 6 * hour, settings, null)
        val state = AlertState(lastZone = Zone.BLUE, windowsOpenSinceMs = day0)
        val (_, m) = AlertEngine.evaluate(bad, plan, settings, state, day0 + 12 * hour) { "" }
        assertEquals(listOf(AlertMessage.Kind.CLOSE), m.map { it.kind })
    }
}
