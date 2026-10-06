package com.dan.airbxl.integration

import com.dan.airbxl.data.Pollutant
import com.dan.airbxl.data.STATION_RADIUS_KM
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Chemin critique : vraies réponses des 4 API → Snapshot utilisé par toute l'appli. */
class AirRepositoryIntegrationTest {

    @Test
    fun buildsSnapshotFromRealApiResponses() = runTest {
        val s = fixtureRepository().load(FIXTURE_NOW_MS)

        // IRCELINE : stations < 8 km et mesure < 3 h seulement (les fixtures contiennent aussi
        // des stations lointaines et des stations arrêtées depuis des mois).
        assertEquals(5, s.measured.getValue(Pollutant.PM25).readings.size)
        assertEquals(14, s.measured.getValue(Pollutant.NO2).readings.size)
        assertEquals(4, s.measured.getValue(Pollutant.O3).readings.size)
        assertTrue(s.stations.all { it.distanceKm <= STATION_RADIUS_KM })
        assertEquals("41B011 - Berchem-Sainte-Agathe", s.stations.first().stationLabel)

        // Carte RIO-IFDM à la position : BelAQI officiel + valeurs prioritaires sur les stations.
        val rio = assertNotNull(s.interpolated)
        assertEquals(6, rio.belAqi)
        assertEquals(rio.values.pm25, s.airNow(null).pm25)

        // Open-Meteo : prévision à partir de l'heure en cours, max 48 h, polluants recalés.
        assertEquals(48, s.hourly.size)
        assertEquals(FIXTURE_NOW_MS - 3_600_000L, s.hourly.first().timeMs)
        assertTrue(s.hourly.all { it.air.pm25 != null && it.air.no2 != null })
        assertEquals(7200, s.utcOffsetSeconds)
        assertNotNull(s.pollenNow)
    }

    @Test
    fun ircelineOutageDegradesToModelInsteadOfFailing() = runTest {
        val repo = fixtureRepository { req ->
            if (req.url.host == "geo.irceline.be") respondError(HttpStatusCode.ServiceUnavailable) else null
        }
        val s = repo.load(FIXTURE_NOW_MS)
        assertTrue(s.stations.isEmpty())
        assertNull(s.interpolated)
        assertEquals(s.modelAirNow, s.airNow(null))
        assertEquals(48, s.hourly.size)
    }

    @Test
    fun weatherOutageFailsLoudly() = runTest {
        val repo = fixtureRepository { req ->
            if (req.url.host == "api.open-meteo.com") respondError(HttpStatusCode.InternalServerError) else null
        }
        assertFails { repo.load(FIXTURE_NOW_MS) }
    }

    @Test
    fun quotaOuPageDErreurOpenMeteoDonneUneErreurDeSourceClaire() = runTest {
        val repo = fixtureRepository { req ->
            if (req.url.host == "air-quality-api.open-meteo.com") respondError(HttpStatusCode.TooManyRequests, "<html>quota</html>") else null
        }
        val e = kotlin.test.assertFailsWith<com.dan.airbxl.data.SourceUnavailableException> { repo.load(FIXTURE_NOW_MS) }
        assertEquals("Open-Meteo Air Quality", e.source)
        assertEquals(429, e.status)
    }
}
