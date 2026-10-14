package com.dan.airbxl.integration

import com.dan.airbxl.AirChecker
import com.dan.airbxl.AppController
import com.dan.airbxl.FakePlatform
import com.dan.airbxl.logic.AlertMessage
import com.dan.airbxl.logic.AlertState
import com.dan.airbxl.logic.Indoor
import com.dan.airbxl.logic.SettingsRepository
import com.dan.airbxl.nowMs
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Chemins de la tâche de fond Android (WorkManager) et de la boucle de l'appli. */
class AirCheckerIntegrationTest {

    @Test
    fun backgroundCheckPersistsStateWithoutTheUi() = runTest {
        val platform = FakePlatform()
        AirChecker(platform, fixtureRepository(), fixturePollenApi()).runBackgroundCheck()
        assertNotNull(SettingsRepository(platform.store).loadState().lastZone)
    }

    @Test
    fun sensorReadingIsTimestampedAndAStaleOneDoesNotBreakTheBackgroundCheck() {
        val platform = FakePlatform()
        val checker = AirChecker(platform, fixtureRepository(), fixturePollenApi())
        checker.saveLastIndoor(Indoor(23.5, 61.0))
        assertTrue(platform.store.map.getValue("last_indoor").startsWith("23.5;61.0;"))

        platform.store.put("last_indoor", "23.5;61.0;${nowMs() - 3 * 3_600_000L}")
        // Valeur trop ancienne : la vérification de fond retombe sur les réglages manuels sans planter.
        runTest { checker.runBackgroundCheck() }
    }

    @Test
    fun closeReminderFiresOnceWhenDue() {
        val platform = FakePlatform()
        val repo = SettingsRepository(platform.store)
        val checker = AirChecker(platform, fixtureRepository(), fixturePollenApi())

        repo.saveState(AlertState(plannedCloseAtMs = nowMs() + 3_600_000L))
        checker.fireCloseReminderIfDue()
        assertTrue(platform.notified.isEmpty()) // pas encore l'heure

        repo.saveState(AlertState(plannedCloseAtMs = nowMs() - 1_000L))
        checker.fireCloseReminderIfDue()
        checker.fireCloseReminderIfDue()
        assertEquals(listOf(AlertMessage.Kind.CLOSE), platform.notified.map { it.kind })
        assertNull(repo.loadState().plannedCloseAtMs)
    }

    @Test
    fun startCollectsSensorsAndSchedulesBackgroundChecks() = runTest {
        val platform = FakePlatform()
        val app = AppController(platform, backgroundScope, fixtureRepository(), pollenApi = fixturePollenApi())

        app.start()
        runCurrent()

        // Le rafraîchissement lui-même est testé dans AppControllerIntegrationTest (refresh()).
        assertEquals(true, platform.backgroundChecks)
        assertEquals(com.dan.airbxl.SensorReading(), app.sensor)
    }

    @Test
    fun notificationPermissionIsPolledUntilGranted() = runTest {
        val platform = FakePlatform(allowed = false)
        val app = AppController(platform, backgroundScope, fixtureRepository(), pollenApi = fixturePollenApi())

        app.requestNotifications()
        platform.allowed = true
        advanceTimeBy(1_500)

        assertTrue(app.notificationsAllowed)
        app.testNotification()
        assertEquals(1, platform.notified.size)
    }
}
