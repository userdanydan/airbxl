package com.dan.airbxl.server

import com.dan.airbxl.data.AirRepository
import com.dan.airbxl.logic.AlertMessage
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.simple.JdbcClient
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Heure (current.time) de l'enregistrement des réponses API (testdata/api). */
const val FIXTURE_NOW_MS = 1_791_194_400_000L

/** Horloge réglable : les tests avancent le temps au lieu d'attendre. */
class MutableClock(var ms: Long = FIXTURE_NOW_MS) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?): Clock = this
    override fun instant(): Instant = Instant.ofEpochMilli(ms)
}

class RecordingMailer : Mailer {
    data class Mail(val to: String, val subject: String, val body: String)
    val sent = mutableListOf<Mail>()
    override fun send(to: String, subject: String, body: String) { sent += Mail(to, subject, body) }
}

/** Crée un compte directement en base (pour les tests qui ne portent pas sur l'authentification). */
fun JdbcClient.createUser(uid: String, email: String = "$uid@test.local") {
    sql("insert into users(uid, email, password_hash) values (?, ?, 'x')").params(uid, email).update()
}

class RecordingWaker : CronWaker {
    var wakes = 0
    override fun wakeSoon() { wakes++ }
}

class RecordingNotifier : Notifier {
    val sent = mutableListOf<Pair<PushSubscription, AlertMessage>>()
    var result = SendResult.OK
    override fun send(subscription: PushSubscription, message: AlertMessage): SendResult {
        sent += subscription to message
        return result
    }
}

private fun fixtureFor(url: Url): String? = when {
    url.host == "geo.irceline.be" && url.encodedPath.startsWith("/sos/") -> "irceline_${url.parameters["phenomenon"]}.json"
    url.host == "geo.irceline.be" && url.encodedPath.startsWith("/rioifdm/") -> "rio_${url.parameters["LAYERS"]}.json"
    url.host == "api.open-meteo.com" -> "openmeteo_weather.json"
    url.host == "air-quality-api.open-meteo.com" -> "openmeteo_air.json"
    else -> null
}

/**
 * Postgres réel (même version majeure que Neon) + API externes simulées par les réponses enregistrées.
 * Un seul conteneur pour toute la suite (contexte Spring mis en cache).
 */
@TestConfiguration(proxyBeanMethods = false)
class TestInfra {
    @Bean
    @ServiceConnection
    fun postgres() = PostgreSQLContainer("postgres:17-alpine")

    @Bean
    @Primary
    fun testClock() = MutableClock()

    @Bean
    @Primary
    fun recordingNotifier() = RecordingNotifier()

    @Bean
    @Primary
    fun recordingMailer() = RecordingMailer()

    @Bean
    @Primary
    fun recordingWaker() = RecordingWaker()

    @Bean
    fun fixtureEdits() = FixtureEdits()

    /** Page « Station de Bruxelles » de Sciensano enregistrée le 2026-10-14 (comptages jusqu'au 7 octobre). */
    @Bean
    @Primary
    fun fixtureSciensanoClient(sciensano: SciensanoFixture) = SciensanoClient(HttpClient(MockEngine {
        sciensano.calls++
        if (sciensano.down) respond("down", HttpStatusCode.ServiceUnavailable)
        else if (sciensano.redirect) respond("", HttpStatusCode.Found, headersOf("Location", "https://ailleurs.example.invalid/"))
        else respond(sciensano.page, HttpStatusCode.OK, headersOf("Content-Type", "text/html; charset=utf-8"))
    }))

    @Bean
    fun sciensanoFixture() = SciensanoFixture()

    @Bean
    @Primary
    fun fixtureAirRepository(edits: FixtureEdits) = AirRepository(HttpClient(MockEngine { req ->
        fixtureFor(req.url)?.let { name ->
            val body = requireNotNull(javaClass.getResource("/api/$name")) { "fixture manquante : $name" }.readText()
            respond(edits.apply(name, body), HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
        } ?: respond("not found", HttpStatusCode.NotFound)
    }))
}

/**
 * Page de Sciensano servie aux tests, et panne simulée ([down]). [calls] compte les téléchargements, pour
 * vérifier qu'on ne relit pas leur site à chaque requête. Remis à zéro par les tests qui s'en servent.
 */
class SciensanoFixture {
    val original: String = requireNotNull(javaClass.getResource("/api/sciensano_station_bruxelles.html")).readText()
    @Volatile var page: String = original
    @Volatile var down = false
    /** Réponse 302 vers un autre hôte, au lieu de la page. */
    @Volatile var redirect = false
    @Volatile var calls = 0
}

/**
 * Retouches des réponses enregistrées, pour simuler une prévision qui CHANGE en cours de journée (averse
 * annoncée…) sans enregistrer d'autres fichiers. [weather] reçoit le JSON Open-Meteo météo d'origine.
 * Remis à zéro par chaque test qui s'en sert (bean partagé par toute la suite).
 */
class FixtureEdits {
    var weather: (String) -> String = { it }
    fun apply(name: String, body: String) = if (name == "openmeteo_weather.json") weather(body) else body
}
