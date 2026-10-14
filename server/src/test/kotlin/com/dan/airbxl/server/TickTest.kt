package com.dan.airbxl.server

import com.dan.airbxl.logic.AlertMessage
import com.dan.airbxl.logic.AlertState
import com.dan.airbxl.logic.Zone
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Chemin critique : cron → données (réponses enregistrées) → règles de :core → Postgres → notifications.
 * À FIXTURE_NOW_MS (12 h à Bruxelles) l'air est « à éviter » (BelAQI 6) et la prochaine aération planifiée
 * est à 16 h. Le Worker de cron est simulé par la même règle que cron/worker.js (voir nextWorkerRun).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestInfra::class)
class TickTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val store: UserStore,
    @Autowired private val notifier: RecordingNotifier,
    @Autowired private val clock: MutableClock,
    @Autowired private val fixtures: FixtureEdits,
) {
    private val hour = 3_600_000L

    @BeforeEach
    fun reset() {
        jdbc.sql("truncate users cascade").update()
        notifier.sent.clear()
        notifier.result = SendResult.OK
        clock.ms = FIXTURE_NOW_MS
        fixtures.weather = { it }
    }

    private fun subscribed(uid: String, state: AlertState? = null) {
        jdbc.createUser(uid)
        store.saveSubscription(PushSubscription(uid, PushKind.FCM, "token-$uid"))
        state?.let { store.saveAlertState(uid, it) }
    }

    private fun tick() = mvc.perform(post("/jobs/tick").header("X-Cron-Secret", "test-secret"))

    private fun kinds() = notifier.sent.map { it.second.kind }

    @Test
    fun `sans le bon secret le cron est refusé`() {
        mvc.perform(post("/jobs/tick")).andExpect(status().isUnauthorized)
        mvc.perform(post("/jobs/tick").header("X-Cron-Secret", "nope")).andExpect(status().isUnauthorized)
    }

    @Test
    fun `air devenu mauvais avec fenêtres ouvertes - une seule alerte de fermeture`() {
        subscribed("alice", AlertState(lastZone = Zone.BLUE, windowsOpenSinceMs = FIXTURE_NOW_MS - hour))

        tick().andExpect(status().isOk)
            .andExpect(jsonPath("$.users").value(1))
            .andExpect(jsonPath("$.notifications").value(1))
        assertEquals(listOf(AlertMessage.Kind.CLOSE), kinds())
        assertEquals(Zone.RED, store.alertState("alice")!!.lastZone)

        clock.ms += 15 * 60_000
        tick().andExpect(jsonPath("$.notifications").value(0)) // pas de doublon au passage suivant
    }

    /**
     * Une journée réelle de cron : le Worker se déclenche toutes les 10 min mais n'appelle l'API qu'à partir
     * du nextTickAt qu'elle a renvoyé (même règle que cron/worker.js). À 13 h, la prévision change : averse de
     * 15 h à 19 h. L'aération prévue à 16 h n'a plus lieu d'être ; le plan l'avance à 14 h. Le recalcul toutes
     * les 2 h (FORECAST_RECHECK_MS) doit la voir à temps : un cron qui dormirait jusqu'à 16 h la manquerait.
     */
    @Test
    fun `journée de cron suivant nextTickAt - une averse annoncée avance l'aération, l'alerte part quand même`() {
        subscribed("alice")
        val opens = mutableListOf<Long>()
        var apiCalls = 0
        while (clock.ms < FIXTURE_NOW_MS + 24 * hour) {
            if (clock.ms >= FIXTURE_NOW_MS + hour) fixtures.weather = rainBetween(FIXTURE_NOW_MS + 3 * hour, FIXTURE_NOW_MS + 7 * hour)
            notifier.sent.clear()
            val next = nextTickAt(tick().andExpect(status().isOk).andReturn().response.contentAsString)
            apiCalls++
            if (AlertMessage.Kind.OPEN in kinds()) opens += clock.ms
            clock.ms = nextWorkerRun(next)
        }
        val atMin = opens.map { (it - FIXTURE_NOW_MS) / 60_000 }
        assertTrue(opens.first() in FIXTURE_NOW_MS + 2 * hour until FIXTURE_NOW_MS + 3 * hour, "alertes à $atMin min (12 h = 0)")
        assertTrue(opens.size in 1..2 && opens.zipWithNext().all { (a, b) -> b - a >= 6 * hour }, "alertes à $atMin min")
        // Coût pour le quota Render : ~1 réveil / 2 h, pas un toutes les 10 min.
        assertTrue(apiCalls <= 15, "$apiCalls réveils de l'API en 24 h")
    }

    @Test
    fun `rappel de fermeture envoyé une fois quand la durée est écoulée`() {
        subscribed("alice", AlertState(lastZone = Zone.RED, windowsOpenSinceMs = FIXTURE_NOW_MS, plannedCloseAtMs = FIXTURE_NOW_MS + 5 * 60_000))
        clock.ms = FIXTURE_NOW_MS + 5 * 60_000

        tick()
        assertEquals(listOf("La durée d'aération conseillée est écoulée."), notifier.sent.map { it.second.body })
        assertNull(store.alertState("alice")!!.plannedCloseAtMs)
    }

    @Test
    fun `abonnement expiré supprimé, utilisateurs sans appareil ignorés`() {
        subscribed("alice", AlertState(lastZone = Zone.BLUE, windowsOpenSinceMs = FIXTURE_NOW_MS))
        jdbc.createUser("bob") // pas d'appareil
        notifier.result = SendResult.GONE

        tick().andExpect(jsonPath("$.users").value(1)).andExpect(jsonPath("$.removedSubscriptions").value(1))
        assertTrue(store.subscriptions("alice").isEmpty())
    }

    @Test
    fun `notifications du cron dans la langue de chaque utilisateur`() {
        subscribed("anna", AlertState(lastZone = Zone.BLUE, windowsOpenSinceMs = FIXTURE_NOW_MS - hour))
        store.saveSettings("anna", com.dan.airbxl.logic.Settings(language = "nl"))
        subscribed("tom", AlertState(lastZone = Zone.BLUE, windowsOpenSinceMs = FIXTURE_NOW_MS - hour))
        store.saveSettings("tom", com.dan.airbxl.logic.Settings(language = "en"))

        tick().andExpect(status().isOk)

        val titles = notifier.sent.associate { (sub, msg) -> sub.uid to msg.title }
        assertEquals(mapOf("anna" to "Sluit de ramen", "tom" to "Close the windows"), titles)
    }

    @Test
    fun `le cron purge les jetons expirés, même quand les données sont en panne`() {
        jdbc.createUser("alice")
        val old = java.sql.Timestamp.from(java.time.Instant.ofEpochMilli(FIXTURE_NOW_MS - 3 * 24 * hour))
        val future = java.sql.Timestamp.from(java.time.Instant.ofEpochMilli(FIXTURE_NOW_MS + 24 * hour))
        jdbc.sql("insert into refresh_tokens(token_hash, uid, family, expires_at) values ('expiré', 'alice', gen_random_uuid(), ?)").param(old).update()
        jdbc.sql("insert into refresh_tokens(token_hash, uid, family, expires_at) values ('valide', 'alice', gen_random_uuid(), ?)").param(future).update()
        jdbc.sql("insert into password_reset_tokens(token_hash, uid, expires_at) values ('vieux', 'alice', ?)").param(old).update()

        tick().andExpect(status().isOk).andExpect(jsonPath("$.purgedTokens").value(2))
        assertEquals(listOf("valide"), jdbc.sql("select token_hash from refresh_tokens").query(String::class.java).list())
    }

    @Test
    fun `sans abonné le cron se rendort 6 h sans interroger les sources`() {
        tick().andExpect(status().isOk)
            .andExpect(jsonPath("$.users").value(0))
            .andExpect(jsonPath("$.nextTickAt").value(FIXTURE_NOW_MS + TickService.MAX_SLEEP_MS))
    }

    @Test
    fun `prochain passage au début de la prochaine aération planifiée`() {
        subscribed("alice")
        clock.ms = FIXTURE_NOW_MS + 150 * 60_000 // 14 h 30
        tick().andExpect(jsonPath("$.nextTickAt").value(FIXTURE_NOW_MS + 4 * hour)) // 16 h, créneau idéal (fixtures)
    }

    @Test
    fun `fenêtres ouvertes - surveillance toutes les 15 min, ou plus tôt pour le rappel de fermeture`() {
        subscribed("alice", AlertState(lastZone = Zone.RED, windowsOpenSinceMs = FIXTURE_NOW_MS))
        tick().andExpect(jsonPath("$.nextTickAt").value(FIXTURE_NOW_MS + TickService.WINDOWS_OPEN_WATCH_MS))

        store.saveAlertState("alice", AlertState(lastZone = Zone.RED, windowsOpenSinceMs = FIXTURE_NOW_MS, plannedCloseAtMs = FIXTURE_NOW_MS + 8 * 60_000))
        tick().andExpect(jsonPath("$.nextTickAt").value(FIXTURE_NOW_MS + 7 * 60_000)) // 1 min avant l'échéance
    }

    @Test
    fun `avec des abonnés, jamais plus de 2 h sans recalculer le plan`() {
        subscribed("alice") // prochaine aération à 16 h, dans 4 h
        tick().andExpect(jsonPath("$.nextTickAt").value(FIXTURE_NOW_MS + TickService.FORECAST_RECHECK_MS))
    }

    @Test
    fun `fenêtres oubliées ouvertes depuis 3 h - la surveillance toutes les 15 min s'arrête`() {
        subscribed("alice", AlertState(lastZone = Zone.RED, windowsOpenSinceMs = FIXTURE_NOW_MS - 3 * hour))
        tick().andExpect(status().isOk)
        assertNull(store.alertState("alice")!!.windowsOpenSinceMs)
        assertTrue(nextTickAt(tick().andReturn().response.contentAsString) > FIXTURE_NOW_MS + TickService.WINDOWS_OPEN_WATCH_MS)
    }

    private fun nextTickAt(reportJson: String) = Regex("\"nextTickAt\":(\\d+)").find(reportJson)!!.groupValues[1].toLong()

    /** Premier déclenchement du Worker (toutes les 10 min, à heure ronde) à partir de [nextTickAt]. */
    private fun nextWorkerRun(nextTickAt: Long): Long {
        val step = 10 * 60_000L
        return (nextTickAt + step - 1) / step * step
    }

    /** Prévision retouchée : risque de pluie de 90 % de [fromMs] (inclus) à [toMs] (exclu). */
    private fun rainBetween(fromMs: Long, toMs: Long): (String) -> String = { body ->
        val root = Json.parseToJsonElement(body).jsonObject
        val hourly = root.getValue("hourly").jsonObject
        val times = hourly.getValue("time").jsonArray.map { it.jsonPrimitive.long * 1000 }
        val probs = hourly.getValue("precipitation_probability").jsonArray
            .mapIndexed { i, p -> if (times[i] in fromMs until toMs) JsonPrimitive(90) else p }
        JsonObject(root + ("hourly" to JsonObject(hourly + ("precipitation_probability" to JsonArray(probs))))).toString()
    }
}
