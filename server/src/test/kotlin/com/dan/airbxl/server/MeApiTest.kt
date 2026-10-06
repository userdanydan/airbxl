package com.dan.airbxl.server

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import kotlin.test.assertEquals

/** API utilisateur, de la requête HTTP à Postgres (auth simulée : jeton déjà validé). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestInfra::class)
class MeApiTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val store: UserStore,
    @Autowired private val clock: MutableClock,
    @Autowired private val waker: RecordingWaker,
) {
    @BeforeEach
    fun cleanDb() {
        jdbc.sql("truncate users cascade").update()
        clock.ms = FIXTURE_NOW_MS // horloge partagée par toutes les classes de test (contexte Spring en cache)
        jdbc.createUser("alice")
        jdbc.createUser("bob")
    }

    private fun MockHttpServletRequestBuilder.asUser(uid: String = "alice") =
        with(jwt().jwt { it.subject(uid) })

    private fun MockHttpServletRequestBuilder.json(body: String) =
        contentType("application/json").content(body)

    @Test
    fun `sans jeton l'API refuse, la sonde de santé reste publique`() {
        mvc.perform(get("/api/me/settings")).andExpect(status().isUnauthorized)
        mvc.perform(get("/actuator/health")).andExpect(status().isOk)
    }

    @Test
    fun `les réglages sont synchronisés par utilisateur`() {
        mvc.perform(get("/api/me/settings").asUser())
            .andExpect(status().isOk).andExpect(jsonPath("$.targetTemperature").value(21.0))

        mvc.perform(put("/api/me/settings").asUser().json("""{"targetTemperature":19.5,"pollenAllergy":true}"""))
            .andExpect(status().isOk)

        mvc.perform(get("/api/me/settings").asUser())
            .andExpect(jsonPath("$.targetTemperature").value(19.5))
            .andExpect(jsonPath("$.pollenAllergy").value(true))
            .andExpect(jsonPath("$.wakeStartHour").value(7)) // valeurs par défaut conservées
        mvc.perform(get("/api/me/settings").asUser("bob"))
            .andExpect(jsonPath("$.targetTemperature").value(21.0))
    }

    @Test
    fun `réglages incohérents refusés`() {
        mvc.perform(put("/api/me/settings").asUser().json("""{"wakeStartHour":25}"""))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `abonnement push enregistré, réattribué si l'appareil change de compte, puis supprimé`() {
        val sub = """{"kind":"WEB_PUSH","endpoint":"https://push.example/1","p256dh":"k","auth":"a"}"""
        mvc.perform(put("/api/me/push-subscriptions").asUser().json(sub)).andExpect(status().isNoContent)
        mvc.perform(put("/api/me/push-subscriptions").asUser().json(sub)).andExpect(status().isNoContent) // idempotent
        assertEquals(1, store.subscriptions("alice").size)

        mvc.perform(put("/api/me/push-subscriptions").asUser("bob").json(sub)).andExpect(status().isNoContent)
        assertEquals(0, store.subscriptions("alice").size)
        assertEquals(1, store.subscriptions("bob").size)

        mvc.perform(delete("/api/me/push-subscriptions").asUser("bob").json("""{"endpoint":"https://push.example/1"}"""))
            .andExpect(status().isNoContent)
        assertEquals(0, store.subscriptions("bob").size)
    }

    @Test
    fun `abonnement web push sans clés refusé`() {
        mvc.perform(put("/api/me/push-subscriptions").asUser().json("""{"kind":"WEB_PUSH","endpoint":"https://push.example/1"}"""))
            .andExpect(status().isBadRequest)
        mvc.perform(put("/api/me/push-subscriptions").asUser().json("""{"kind":"FCM","endpoint":"token-123"}"""))
            .andExpect(status().isNoContent)
    }

    @Test
    fun `fenêtres ouvertes programment le rappel de fermeture, fermées l'annulent`() {
        mvc.perform(post("/api/me/windows/opened").asUser().json("""{"minutes":10}"""))
            .andExpect(jsonPath("$.windowsOpenSinceMs").value(FIXTURE_NOW_MS))
            .andExpect(jsonPath("$.plannedCloseAtMs").value(FIXTURE_NOW_MS + 10 * 60_000))
            .andExpect(jsonPath("$.lastAiredMs").value(FIXTURE_NOW_MS))

        mvc.perform(post("/api/me/windows/closed").asUser())
            .andExpect(jsonPath("$.windowsOpenSinceMs").doesNotExist())
        mvc.perform(get("/api/me/alert-state").asUser())
            .andExpect(jsonPath("$.plannedCloseAtMs").doesNotExist())
            .andExpect(jsonPath("$.lastAiredMs").value(FIXTURE_NOW_MS))
    }

    @Test
    fun `suppression du compte efface toutes ses données`() {
        mvc.perform(put("/api/me/settings").asUser().json("""{"targetTemperature":19.0}"""))
        mvc.perform(put("/api/me/push-subscriptions").asUser().json("""{"kind":"FCM","endpoint":"t"}"""))

        mvc.perform(delete("/api/me").asUser()).andExpect(status().isNoContent)

        assertEquals(listOf("bob"), jdbc.sql("select uid from users").query(String::class.java).list())
        assertEquals(0, jdbc.sql("select count(*) from push_subscriptions").query(Int::class.java).single())
    }

    @Test
    fun `fenêtres ouvertes, abonnement ou réglages réveillent le cron sans attendre`() {
        val before = waker.wakes
        mvc.perform(post("/api/me/windows/opened").asUser().json("""{"minutes":10}"""))
        mvc.perform(put("/api/me/push-subscriptions").asUser().json("""{"kind":"FCM","endpoint":"t"}"""))
        mvc.perform(put("/api/me/settings").asUser().json("""{"wakeStartHour":8}"""))
        assertEquals(before + 3, waker.wakes)
    }
}
