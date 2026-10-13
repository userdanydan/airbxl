package com.dan.airbxl

import com.dan.airbxl.data.MeasuredPollutant
import com.dan.airbxl.data.Pollutant
import com.dan.airbxl.data.StationReading
import com.dan.airbxl.i18n.Lang
import com.dan.airbxl.i18n.Tr
import com.dan.airbxl.logic.AlertState
import com.dan.airbxl.logic.HumidityBother
import com.dan.airbxl.logic.KeyValueStore
import com.dan.airbxl.logic.PollenTaxon
import com.dan.airbxl.logic.Settings
import com.dan.airbxl.logic.SettingsRepository
import com.dan.airbxl.logic.Zone
import com.dan.airbxl.logic.togglePollenTaxon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class SettingsAndStationsTest {
    private class MemoryStore(val map: MutableMap<String, String> = mutableMapOf()) : KeyValueStore {
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
    }

    @Test
    fun settingsAndStateSurviveARoundTrip() {
        val repo = SettingsRepository(MemoryStore())
        val s = Settings(targetTemperature = 19.5, pollenAllergy = true, stationId = 1030)
        val st = AlertState(lastZone = Zone.RED, plannedCloseAtMs = 42L)
        repo.saveSettings(s)
        repo.saveState(st)
        assertEquals(s, repo.loadSettings())
        assertEquals(st, repo.loadState())
    }

    @Test
    fun corruptedOrMissingStorageFallsBackToDefaults() {
        val repo = SettingsRepository(MemoryStore(mutableMapOf("settings" to "{oops", "alert_state" to "42")))
        assertEquals(Settings(), repo.loadSettings())
        assertEquals(AlertState(), repo.loadState())
        assertEquals(Settings(), SettingsRepository(MemoryStore()).loadSettings())
    }

    @Test
    fun ancienJsonAllergiqueAuPollenSansListeCompteTousLesTaxons() {
        val repo = SettingsRepository(MemoryStore(mutableMapOf("settings" to """{"pollenAllergy":true}""")))
        val s = repo.loadSettings()
        assertEquals(PollenTaxon.entries.toSet(), s.effectivePollenTaxa())
        assertEquals(HumidityBother.YES, s.humidityBother)
        assertFalse(s.onboardingCompleted)
    }

    @Test
    fun cocherLeBouleauCocheAussiLAulneEtDecocherLeBouleauLaisseLAulne() {
        assertEquals(setOf(PollenTaxon.BIRCH, PollenTaxon.ALDER), togglePollenTaxon(emptySet(), PollenTaxon.BIRCH))
        assertEquals(setOf(PollenTaxon.ALDER), togglePollenTaxon(setOf(PollenTaxon.BIRCH, PollenTaxon.ALDER), PollenTaxon.BIRCH))
        val explicite = Settings().withPollenTaxa(emptySet())
        assertFalse(explicite.pollenAllergy)
        assertEquals(emptySet(), explicite.effectivePollenTaxa())
    }

    @Test
    fun unknownKeysFromAnOlderVersionAreIgnored() {
        val repo = SettingsRepository(MemoryStore(mutableMapOf("settings" to """{"targetTemperature":18.0,"removed":1}""")))
        assertEquals(18.0, repo.loadSettings().targetTemperature)
    }

    @Test
    fun timeFormattingUsesLocalOffset() {
        val ms = 1_791_194_400_000L // 10:00 UTC
        assertEquals(12, localHour(ms)) // octobre, avant le 25 : heure d'été (UTC+2)
        assertEquals("12:05", formatTime(ms + 5 * 60_000, Tr(Lang.FR)))
    }

    @Test
    fun nearestStationWeighsMostInTheAverage() {
        fun r(id: Int, v: Double, d: Double) = StationReading(id, "s$id", v, 0L, d)
        val m = MeasuredPollutant(Pollutant.NO2, listOf(r(1, 10.0, 1.0), r(2, 50.0, 4.0)))
        val avg = m.valueFor(null)!!
        assertEquals(10 + 40 * (1 / 16.0) / (1 + 1 / 16.0), avg, 1e-9)
        assertEquals(50.0, m.valueFor(2))
        assertNull(m.valueFor(99))
        assertNull(MeasuredPollutant(Pollutant.NO2, emptyList()).valueFor(null))
    }
}
