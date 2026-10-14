package com.dan.airbxl.integration

import com.dan.airbxl.AppController
import com.dan.airbxl.FakePlatform
import com.dan.airbxl.data.AccountApi
import com.dan.airbxl.logic.SettingsRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Chemin critique « compte » de l'appli : formulaire → AppController → AccountApi → serveur (simulé).
 * Les règles de session elles-mêmes sont testées dans core (AccountApiTest) et server (AuthApiTest).
 */
class AccountSyncIntegrationTest {

    /** Serveur simulé : un compte existant, des réglages côté serveur à 18 °C, PUT comptés. */
    private class Server {
        var settings = """{"targetTemperature":18.0,"pollenAllergy":true}"""
        var puts = 0
        var revoked = false
        val engine = MockEngine { req ->
            val body = (req.body as? TextContent)?.text ?: ""
            fun ok(json: String) = respond(json, HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
            fun problem(status: HttpStatusCode, detail: String) =
                respond("""{"status":${status.value},"detail":"$detail"}""", status, headersOf("Content-Type", "application/json"))
            val tokens = """{"accessToken":"a","refreshToken":"r","expiresIn":900}"""
            when (req.url.encodedPath) {
                "/auth/register" -> if ("dan@example.be" in body) problem(HttpStatusCode.Conflict, "Un compte existe déjà avec cette adresse") else ok(tokens)
                "/auth/login" -> if ("bon-mot-de-passe" in body) ok(tokens) else problem(HttpStatusCode.Unauthorized, "Identifiants invalides")
                "/auth/refresh" -> if (revoked) problem(HttpStatusCode.Unauthorized, "") else ok(tokens)
                "/api/me/settings" -> when {
                    revoked -> problem(HttpStatusCode.Unauthorized, "")
                    req.method.value == "PUT" -> { puts++; settings = body; ok(body) }
                    else -> ok(settings)
                }
                "/auth/password-reset/request" -> respond("", HttpStatusCode.Accepted)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
    }

    private val server = Server()

    private fun TestScope.app(platform: FakePlatform = FakePlatform()) = AppController(
        platform, backgroundScope, fixtureRepository(),
        AccountApi(platform.store, HttpClient(server.engine), "https://api.test"),
        fixturePollenApi(),
    )

    @Test
    fun creerUnCompteSauvegardeLesReglagesDeLAppareil() = runTest {
        val app = app()
        app.updateSettings { it.copy(targetTemperature = 20.5) } // réglé avant d'avoir un compte

        app.register("nouveau@example.be", "un-mot-de-passe").join()

        assertEquals("nouveau@example.be", app.accountEmail)
        assertTrue("20.5" in server.settings, server.settings)
        assertTrue(app.accountMessage!!.startsWith("Compte créé"))
    }

    @Test
    fun seConnecterRecupereLesReglagesDuCompte() = runTest {
        val platform = FakePlatform()
        val app = app(platform)

        app.login("dan@example.be", "bon-mot-de-passe").join()

        assertEquals(18.0, app.settings.targetTemperature)
        assertTrue(app.settings.pollenAllergy)
        assertEquals(18.0, SettingsRepository(platform.store).loadSettings().targetTemperature) // persistés
    }

    @Test
    fun unCurseurGlisseNEnvoieQueLaValeurFinaleApres1s() = runTest {
        val app = app()
        app.login("dan@example.be", "bon-mot-de-passe").join()

        listOf(19.0, 19.5, 20.0).forEach { t -> app.updateSettings { it.copy(targetTemperature = t) } }
        advanceTimeBy(500)
        assertEquals(0, server.puts) // pas encore : l'utilisateur est peut-être toujours en train de glisser
        advanceTimeBy(600)
        app.settingsSync!!.join()

        assertEquals(1, server.puts)
        assertTrue("20.0" in server.settings, server.settings)
    }

    @Test
    fun sansCompteRienNePartAuServeur() = runTest {
        val app = app()
        app.updateSettings { it.copy(targetTemperature = 23.0) }
        assertNull(app.settingsSync)
        assertEquals(0, server.puts)
    }

    @Test
    fun sessionRevoqueeAilleursLAppliRepasseEnModeSansCompte() = runTest {
        val app = app()
        app.login("dan@example.be", "bon-mot-de-passe").join()
        server.revoked = true // ex. mot de passe changé depuis l'ordinateur

        app.updateSettings { it.copy(targetTemperature = 22.0) }
        advanceTimeBy(1_100)
        app.settingsSync!!.join()

        assertNull(app.accountEmail)
        assertEquals("Session expirée, reconnectez-vous.", app.accountMessage)
        assertEquals(22.0, app.settings.targetTemperature) // le réglage local est conservé
    }

    @Test
    fun lesErreursDuServeurSontAfficheesTellesQuelles() = runTest {
        val app = app()
        app.register("dan@example.be", "un-mot-de-passe").join()
        assertEquals("Un compte existe déjà avec cette adresse", app.accountMessage)
        app.login("dan@example.be", "mauvais-mot-de-passe").join()
        assertEquals("Identifiants invalides", app.accountMessage)
        assertNull(app.accountEmail)
    }

    @Test
    fun deconnexionEtMotDePasseOublie() = runTest {
        val app = app()
        app.login("dan@example.be", "bon-mot-de-passe").join()
        app.logout().join()
        assertNull(app.accountEmail)

        app.requestPasswordReset("dan@example.be").join()
        assertTrue(app.accountMessage!!.startsWith("Si un compte existe"))
    }

    @Test
    fun auDemarrageConnecteLesReglagesDesAutresAppareilsSontRecuperes() = runTest {
        val platform = FakePlatform()
        app(platform).login("dan@example.be", "bon-mot-de-passe").join()
        server.settings = """{"targetTemperature":17.5}""" // modifié depuis l'ordinateur

        val relance = app(platform)
        relance.start()
        // start() lance la récupération en arrière-plan : on attend qu'elle se termine (temps réel, MockEngine).
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeout(5_000) { while (relance.settings.targetTemperature != 17.5) kotlinx.coroutines.delay(10) }
        }
        assertEquals("dan@example.be", relance.accountEmail)
    }
}
