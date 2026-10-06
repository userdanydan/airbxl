package com.dan.airbxl.integration

import com.dan.airbxl.data.AccountApi
import com.dan.airbxl.data.ApiException
import com.dan.airbxl.data.NotLoggedInException
import com.dan.airbxl.logic.KeyValueStore
import com.dan.airbxl.logic.Settings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Règles de session du client, contre un faux serveur qui applique les mêmes règles que
 * server/ (rotation des refresh tokens, 401 sur jeton d'accès périmé, erreurs RFC 9457).
 * Le vrai serveur est testé de son côté (server/…/AuthApiTest).
 */
class AccountApiTest {

    private class MemoryStore : KeyValueStore {
        val map = mutableMapOf<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String) { map[key] = value }
    }

    /** Faux serveur minimal : un compte, des jetons numérotés, des réglages en mémoire. */
    private class FakeServer {
        var counter = 0
        val validAccess = mutableSetOf<String>()
        val validRefresh = mutableSetOf<String>()
        var settingsJson = """{"targetTemperature":21.0}"""
        var down = false
        /** Appelé au début de chaque /auth/refresh (simulation d'un autre onglet qui agit au même moment). */
        var onRefresh: () -> Unit = {}
        val requests = mutableListOf<String>()
        var lastBody = ""

        fun expireAccessTokens() = validAccess.clear()

        private fun MockRequestHandleScope.json(status: HttpStatusCode, body: String) =
            respond(body, status, headersOf("Content-Type", "application/json"))

        private fun MockRequestHandleScope.tokens(): HttpResponseData {
            counter++
            validAccess += "a$counter"; validRefresh += "r$counter"
            return json(HttpStatusCode.OK, """{"accessToken":"a$counter","refreshToken":"r$counter","expiresIn":900}""")
        }

        fun handle(scope: MockRequestHandleScope, req: HttpRequestData): HttpResponseData = with(scope) {
            val path = req.url.encodedPath
            requests += "${req.method.value} $path"
            lastBody = (req.body as? TextContent)?.text ?: ""
            if (down) return respond("Bad Gateway", HttpStatusCode.BadGateway)
            val body = runCatching { Json.parseToJsonElement(lastBody).jsonObject }.getOrNull()
            fun field(name: String) = body?.get(name)?.jsonPrimitive?.content
            val bearer = req.headers["Authorization"]?.removePrefix("Bearer ")
            when (path) {
                "/auth/register" -> if (field("email") == "pris@example.be")
                    json(HttpStatusCode.Conflict, """{"status":409,"detail":"Un compte existe déjà avec cette adresse"}""")
                else tokens()
                "/auth/login" -> if (field("password") == "bon-mot-de-passe") tokens()
                else json(HttpStatusCode.Unauthorized, """{"status":401,"detail":"Identifiants invalides"}""")
                "/auth/refresh" -> if (onRefresh().let { validRefresh.remove(field("refreshToken")) }) tokens()
                else json(HttpStatusCode.Unauthorized, """{"status":401}""")
                "/auth/logout" -> respond("", HttpStatusCode.NoContent)
                "/api/me/settings" -> when {
                    bearer !in validAccess -> json(HttpStatusCode.Unauthorized, "")
                    req.method.value == "PUT" -> { settingsJson = lastBody; json(HttpStatusCode.OK, lastBody) }
                    else -> json(HttpStatusCode.OK, settingsJson)
                }
                "/api/me" -> if (bearer in validAccess) respond("", HttpStatusCode.NoContent) else json(HttpStatusCode.Unauthorized, "")
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
    }

    private val server = FakeServer()
    private val store = MemoryStore()
    private fun api() = AccountApi(store, HttpClient(MockEngine { server.handle(this, it) }), "https://api.test")

    @Test
    fun connexionPuisSynchronisationDesReglages() = runTest {
        val api = api()
        api.login("dan@example.be", "bon-mot-de-passe")
        assertEquals("dan@example.be", api.email)

        api.pushSettings(Settings(targetTemperature = 19.5))
        assertEquals(19.5, api.fetchSettings().targetTemperature)
    }

    @Test
    fun laSessionSurvitAuRedemarrageGraceAuJetonDeRafraichissement() = runTest {
        api().login("dan@example.be", "bon-mot-de-passe")

        val apresRedemarrage = api() // même stockage, plus de jeton d'accès en mémoire
        assertEquals("dan@example.be", apresRedemarrage.email)
        apresRedemarrage.fetchSettings()
        assertEquals(listOf("POST /auth/login", "POST /auth/refresh", "GET /api/me/settings"), server.requests)
    }

    @Test
    fun jetonDAccesExpireUnSeulRafraichissementPuisNouvelEssai() = runTest {
        val api = api()
        api.login("dan@example.be", "bon-mot-de-passe")
        server.expireAccessTokens()
        server.requests.clear()

        api.fetchSettings()

        assertEquals(listOf("GET /api/me/settings", "POST /auth/refresh", "GET /api/me/settings"), server.requests)
        // Le nouveau refresh token (rotation) est bien celui enregistré : un 2e redémarrage marche encore.
        server.expireAccessTokens()
        api().fetchSettings()
    }

    @Test
    fun sessionRevoqueeOnOublieLaSessionEtOnDemandeDeSeReconnecter() = runTest {
        val api = api()
        api.login("dan@example.be", "bon-mot-de-passe")
        server.expireAccessTokens()
        server.validRefresh.clear() // ex. mot de passe changé depuis un autre appareil

        assertFailsWith<NotLoggedInException> { api.fetchSettings() }
        assertNull(api.email)
        assertNull(api().email)
    }

    @Test
    fun lesMessagesDErreurDuServeurSontAffichablesTelsQuels() = runTest {
        val e1 = assertFailsWith<ApiException> { api().register("pris@example.be", "un-mot-de-passe") }
        assertEquals("Un compte existe déjà avec cette adresse", e1.message)
        assertEquals(409, e1.status)

        val e2 = assertFailsWith<ApiException> { api().login("dan@example.be", "mauvais") }
        assertEquals("Identifiants invalides", e2.message)

        server.down = true // Render qui se réveille, proxy en erreur : pas de JSON
        val e3 = assertFailsWith<ApiException> { api().login("dan@example.be", "bon-mot-de-passe") }
        assertEquals("Le serveur est indisponible, réessayez dans une minute", e3.message)
    }

    @Test
    fun deconnexionEtSuppressionOublientLaSessionMemeHorsLigne() = runTest {
        val api = api()
        api.login("dan@example.be", "bon-mot-de-passe")
        server.down = true
        api.logout()
        assertNull(api.email)

        server.down = false
        val api2 = api()
        api2.login("dan@example.be", "bon-mot-de-passe")
        api2.deleteAccount()
        assertNull(api2.email)
    }

    @Test
    fun lesCaracteresSpeciauxDuMotDePasseSontEchappes() = runTest {
        runCatching { api().login("dan@example.be", "a\"b\\c") }
        assertEquals("a\"b\\c", Json.parseToJsonElement(server.lastBody).jsonObject["password"]!!.jsonPrimitive.content)
    }

    @Test
    fun deuxRequetesSimultaneesNeFontQuUnSeulRafraichissement() = runTest {
        api().login("dan@example.be", "bon-mot-de-passe")
        val relance = api() // démarrage : pas de jeton d'accès en mémoire
        server.requests.clear()

        kotlinx.coroutines.coroutineScope {
            listOf(async { relance.fetchSettings() }, async { relance.fetchSettings() }).forEach { it.await() }
        }

        assertEquals(1, server.requests.count { it == "POST /auth/refresh" }, server.requests.toString())
        assertEquals("dan@example.be", relance.email)
    }

    @Test
    fun unAutreOngletADejaFaitTournerLeJetonOnReprendLeSien() = runTest {
        api().login("dan@example.be", "bon-mot-de-passe")
        val ongletA = api()
        val ongletB = api() // a lu la session avant que A ne la fasse tourner
        ongletA.fetchSettings() // rafraîchit : l'ancien refresh token est consommé

        ongletB.fetchSettings() // relit le stockage partagé au lieu de rejouer l'ancien jeton

        assertEquals("dan@example.be", ongletB.email)
    }

    /**
     * Vraie course entre onglets : B envoie le jeton qu'il a lu ; pendant ce temps A l'a déjà fait
     * tourner et a enregistré le nouveau. Le serveur refuse B (401, sans révoquer la session) :
     * B doit relire le stockage et réessayer, et surtout ne pas effacer la session de A.
     */
    @Test
    fun courseEntreOngletsLeRefusNeDeconnectePersonne() = runTest {
        api().login("dan@example.be", "bon-mot-de-passe")
        val ongletA = api()
        val ongletB = api()
        var dejaFait = false
        server.onRefresh = {
            if (!dejaFait) {
                dejaFait = true
                server.onRefresh = {}
                ongletA.let { kotlinx.coroutines.runBlocking { it.fetchSettings() } } // A fait tourner le jeton
            }
        }

        ongletB.fetchSettings()

        assertEquals("dan@example.be", ongletB.email)
        assertEquals("dan@example.be", api().email) // la session enregistrée est intacte
    }

    @Test
    fun sessionVraimentRevoqueeOnOublieQuandMemeLaSessionLocale() = runTest {
        api().login("dan@example.be", "bon-mot-de-passe")
        server.validRefresh.clear()
        val relance = api()
        assertFailsWith<NotLoggedInException> { relance.fetchSettings() }
        assertNull(api().email)
    }
}
