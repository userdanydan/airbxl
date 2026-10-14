package com.dan.airbxl.integration

import com.dan.airbxl.data.AirRepository
import com.dan.airbxl.data.PollenApi
import com.dan.airbxl.data.PollenMeasurements
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.Json

/** Heure (current.time) de l'enregistrement des fixtures : les tests sont déterministes. */
const val FIXTURE_NOW_MS = 1_791_194_400_000L

/**
 * Réponses réelles enregistrées le 2026-10-05 (testdata/api, à la racine du dépôt).
 * Pour les rafraîchir : voir CLAUDE.md, section Tests.
 */
fun fixture(name: String): String =
    requireNotNull(Fixtures::class.java.getResource("/api/$name")) { "fixture manquante : $name" }.readText()

private object Fixtures

/** Associe une URL de prod au fichier enregistré correspondant (null = inconnue). */
fun fixtureFor(url: io.ktor.http.Url): String? = when {
    url.host == "geo.irceline.be" && url.encodedPath.startsWith("/sos/") ->
        "irceline_${url.parameters["phenomenon"]}.json"
    url.host == "geo.irceline.be" && url.encodedPath.startsWith("/rioifdm/") ->
        "rio_${url.parameters["LAYERS"]}.json"
    url.host == "api.open-meteo.com" -> "openmeteo_weather.json"
    url.host == "air-quality-api.open-meteo.com" -> "openmeteo_air.json"
    else -> null
}

/**
 * Repository de prod branché sur un faux serveur HTTP.
 * [override] permet de simuler une panne pour certaines requêtes.
 */
fun fixtureRepository(
    override: MockRequestHandleScope.(HttpRequestData) -> io.ktor.client.request.HttpResponseData? = { null },
): AirRepository = AirRepository(HttpClient(MockEngine { req ->
    override(req) ?: fixtureFor(req.url)?.let {
        respond(fixture(it), HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
    } ?: respond("not found", HttpStatusCode.NotFound)
}))

/**
 * Faux `GET /pollen` de notre API : [measurements] servis tels quels, ou 503 (pas encore de récolte) si null.
 * [calls] compte les appels, pour vérifier que l'appli ne réveille pas l'API à chaque actualisation.
 * Tous les tests de l'appli passent par lui : jamais de vrai réseau.
 */
class FakePollenServer(var measurements: PollenMeasurements? = null) {
    var calls = 0
    val api = PollenApi(
        HttpClient(MockEngine {
            calls++
            measurements?.let { respond(Json.encodeToString(PollenMeasurements.serializer(), it), HttpStatusCode.OK, headersOf("Content-Type", "application/json")) }
                ?: respond("", HttpStatusCode.ServiceUnavailable)
        }),
        baseUrl = "https://api.test",
    )
}

/** Client `/pollen` hors ligne pour les tests qui ne s'intéressent pas au pollen. */
fun fixturePollenApi(): PollenApi = FakePollenServer().api
