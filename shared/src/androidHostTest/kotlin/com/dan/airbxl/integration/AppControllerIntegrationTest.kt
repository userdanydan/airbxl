package com.dan.airbxl.integration

import com.dan.airbxl.AppController
import com.dan.airbxl.FakePlatform
import com.dan.airbxl.logic.SettingsRepository
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Chemin critique : rafraîchissement complet (réseau → conseil → alertes → persistance). */
class AppControllerIntegrationTest {

    @Test
    fun refreshProducesAdviceAndPersistsAlertState() = runTest {
        val platform = FakePlatform()
        val app = AppController(platform, backgroundScope, fixtureRepository(), pollenApi = fixturePollenApi())

        app.refresh()

        assertNull(app.error)
        assertNotNull(app.snapshot)
        val advice = assertNotNull(app.advice)
        assertEquals(advice.zone, SettingsRepository(platform.store).loadState().lastZone)
    }

    @Test
    fun networkFailureIsShownToTheUser() = runTest {
        val app = AppController(FakePlatform(), backgroundScope, fixtureRepository { respondError(HttpStatusCode.BadGateway) }, pollenApi = fixturePollenApi())

        app.refresh()

        assertNull(app.snapshot)
        assertTrue(app.error!!.startsWith("Impossible de récupérer les données"))
        assertEquals(false, app.loading)
    }

    @Test
    fun windowsOpenedSchedulesCloseReminderAndClosedCancelsIt() = runTest {
        val platform = FakePlatform()
        val app = AppController(platform, backgroundScope, fixtureRepository(), pollenApi = fixturePollenApi())

        app.markWindowsOpened(10)
        val closeAt = assertNotNull(app.alertState.plannedCloseAtMs)
        assertEquals(10 * 60_000L, closeAt - app.alertState.windowsOpenSinceMs!!)

        app.markWindowsClosed()
        assertEquals(listOf(closeAt, null), platform.closeReminders)
        assertNull(SettingsRepository(platform.store).loadState().windowsOpenSinceMs)
    }

    @Test
    fun disablingAllAlertsStopsBackgroundChecks() = runTest {
        val platform = FakePlatform()
        val app = AppController(platform, backgroundScope, fixtureRepository(), pollenApi = fixturePollenApi())

        app.updateSettings { it.copy(openAlerts = false, closeAlerts = false) }

        assertEquals(false, platform.backgroundChecks)
        assertEquals(false, SettingsRepository(platform.store).loadSettings().openAlerts)
    }

    @Test
    fun sourceEnPanneApresUnPremierChargementOnGardeLesDonneesAvecLeurHeure() = runTest {
        var down = false
        val app = AppController(FakePlatform(), backgroundScope, fixtureRepository { req ->
            if (down && req.url.host == "api.open-meteo.com") respondError(HttpStatusCode.ServiceUnavailable) else null
        }, pollenApi = fixturePollenApi())
        app.refresh()
        val before = app.snapshot
        down = true

        app.refresh()

        assertEquals(before, app.snapshot) // conseil précédent toujours affiché
        assertTrue(app.error!!.startsWith("Données non actualisées"), app.error)
    }
}
