package com.dan.airbxl.integration

import com.dan.airbxl.AirChecker
import com.dan.airbxl.AppController
import com.dan.airbxl.FakePlatform
import com.dan.airbxl.data.DayCount
import com.dan.airbxl.data.PollenMeasurements
import com.dan.airbxl.data.SciensanoTaxon
import com.dan.airbxl.data.TaxonSeries
import com.dan.airbxl.localDay
import com.dan.airbxl.nowMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Comptages Sciensano dans l'appli : `GET /pollen` (faux serveur), copie gardée sur l'appareil, et arrivée
 * des chiffres dans le conseil sans retarder l'écran.
 */
class PollenIntegrationTest {
    /** Récolte du serveur « il y a [hoursAgo] h » : graminées comptées hier. */
    private fun measurements(hoursAgo: Long = 0) = PollenMeasurements(
        fetchedAtMs = nowMs() - hoursAgo * 3_600_000L,
        series = listOf(TaxonSeries(SciensanoTaxon.GRASS, localDay(nowMs()) - 1, listOf(DayCount(localDay(nowMs()) - 1, 42.0)))),
    )

    @Test
    fun copieRecenteSurLAppareilPasDeNouvelAppelAvant3h() = runTest {
        val server = FakePollenServer(measurements())
        val checker = AirChecker(FakePlatform(), fixtureRepository(), server.api)
        assertEquals(42.0, checker.freshPollen()!!.series.single().latest)
        checker.freshPollen()
        checker.freshPollen()
        assertEquals(1, server.calls) // l'API Render n'est pas réveillée à chaque actualisation
    }

    @Test
    fun copieDePlusDe3hRedemandeeAuServeur() = runTest {
        val platform = FakePlatform()
        val server = FakePollenServer(measurements(hoursAgo = 4))
        val checker = AirChecker(platform, fixtureRepository(), server.api)
        checker.freshPollen() // enregistre une récolte vieille de 4 h
        server.measurements = measurements()
        checker.freshPollen()
        assertEquals(2, server.calls)
    }

    @Test
    fun apiInjoignableOnGardeLaCopieDeLAppareil() = runTest {
        val platform = FakePlatform()
        val server = FakePollenServer(measurements(hoursAgo = 4))
        val checker = AirChecker(platform, fixtureRepository(), server.api)
        checker.freshPollen()
        server.measurements = null // 503
        assertEquals(42.0, checker.freshPollen()!!.series.single().latest)
    }

    @Test
    fun sansAucuneRecolteLeConseilSeFaitSansMesures() = runTest {
        val checker = AirChecker(FakePlatform(), fixtureRepository(), FakePollenServer(null).api)
        assertNull(checker.freshPollen())
        assertNull(checker.load().pollenMeasurements)
    }

    @Test
    fun lesMesuresArriventDansLeConseilApresLAffichage() = runTest {
        val app = AppController(FakePlatform(), backgroundScope, fixtureRepository(), pollenApi = FakePollenServer(measurements()).api)
        app.refresh()
        // Demandées en arrière-plan (l'API peut dormir) : on attend leur arrivée (temps réel, MockEngine).
        withContext(Dispatchers.Default) {
            withTimeout(5_000) { while (app.snapshot?.pollenMeasurements == null) delay(10) }
        }
        assertNotNull(app.advice)
        assertEquals(SciensanoTaxon.GRASS, app.snapshot!!.pollenMeasurements!!.series.single().taxon)
    }
}
