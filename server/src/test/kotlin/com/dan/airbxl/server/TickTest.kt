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
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Chemin critique : cron → données (réponses enregistrées) → règles de :core → Postgres → notifications.
 * À FIXTURE_NOW_MS l'air est « à éviter » (BelAQI 6) et la prochaine aération planifiée est à 16 h.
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
) {
    private val hour = 3_600_000L

    @BeforeEach
    fun reset() {
        jdbc.sql("truncate users cascade").update()
        notifier.sent.clear()
        notifier.result = SendResult.OK
        clock.ms = FIXTURE_NOW_MS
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

    @Test
    fun `sur 24 h de cron, 1 ou 2 alertes d'ouverture espacées d'au moins 6 h`() {
        subscribed("alice")
        val opens = mutableListOf<Long>()
        repeat(24 * 4) {
            notifier.sent.clear()
            tick().andExpect(status().isOk)
            if (AlertMessage.Kind.OPEN in kinds()) opens += clock.ms
            clock.ms += 15 * 60_000
        }
        assertTrue(opens.size in 1..2, "alertes à ${opens.map { (it - FIXTURE_NOW_MS) / 60_000 }} min")
        assertTrue(opens.zipWithNext().all { (a, b) -> b - a >= 6 * hour })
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
        tick().andExpect(jsonPath("$.nextTickAt").value(FIXTURE_NOW_MS + 4 * hour)) // 16 h, créneau idéal (fixtures)
    }

    @Test
    fun `fenêtres ouvertes - surveillance toutes les 15 min, ou plus tôt pour le rappel de fermeture`() {
        subscribed("alice", AlertState(lastZone = Zone.RED, windowsOpenSinceMs = FIXTURE_NOW_MS))
        tick().andExpect(jsonPath("$.nextTickAt").value(FIXTURE_NOW_MS + TickService.WINDOWS_OPEN_WATCH_MS))

        store.saveAlertState("alice", AlertState(lastZone = Zone.RED, windowsOpenSinceMs = FIXTURE_NOW_MS, plannedCloseAtMs = FIXTURE_NOW_MS + 8 * 60_000))
        tick().andExpect(jsonPath("$.nextTickAt").value(FIXTURE_NOW_MS + 7 * 60_000)) // 1 min avant l'échéance
    }
}
