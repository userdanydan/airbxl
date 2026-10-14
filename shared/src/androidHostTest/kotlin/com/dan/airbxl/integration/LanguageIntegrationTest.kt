package com.dan.airbxl.integration

import com.dan.airbxl.AppController
import com.dan.airbxl.FakePlatform
import com.dan.airbxl.MemoryStore
import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.Lang
import com.dan.airbxl.logic.SettingsRepository
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Langue de l'appli : choix au premier lancement, changement, persistance, effet sur les textes. */
class LanguageIntegrationTest {

    @Test
    fun premierLancementLaLangueDuTelephoneEstRetenueEtEnregistree() = runTest {
        val platform = FakePlatform(languageTag = "nl-BE")
        val app = AppController(platform, backgroundScope, fixtureRepository(), pollenApi = fixturePollenApi())

        assertEquals("nl", app.settings.language)
        assertEquals("Nu", app.tr(K.TAB_NOW))
        assertEquals("nl", SettingsRepository(platform.store).loadSettings().language) // suivra le compte
    }

    @Test
    fun uneLangueDejaChoisieNEstPasRemplaceeParCelleDuTelephone() = runTest {
        val store = MemoryStore()
        AppController(FakePlatform(store, languageTag = "en-US"), backgroundScope, fixtureRepository(), pollenApi = fixturePollenApi()).setLanguage(Lang.FR)

        val relaunched = AppController(FakePlatform(store, languageTag = "en-US"), backgroundScope, fixtureRepository(), pollenApi = fixturePollenApi())
        assertEquals("fr", relaunched.settings.language)
    }

    @Test
    fun changerDeLangueTraduitAussiLesConseilsEtLesMessages() = runTest {
        val app = AppController(FakePlatform(), backgroundScope, fixtureRepository(), pollenApi = fixturePollenApi())
        app.refresh()
        assertTrue(app.advice!!.issues.first().text.startsWith("Indice BelAQI"))

        app.setLanguage(Lang.EN)

        assertTrue(app.advice!!.issues.first().text.startsWith("BelAQI index"), app.advice!!.issues.toString())
        app.testNotification()
    }
}
