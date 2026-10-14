package com.dan.airbxl.server

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import kotlin.test.assertEquals

/** GET /pollen, de la page de Sciensano (simulée) à Postgres et retour. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestInfra::class)
class PollenApiTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val clock: MutableClock,
    @Autowired private val sciensano: SciensanoFixture,
    @Autowired private val service: PollenService,
) {
    @BeforeEach
    fun reset() {
        jdbc.sql("delete from pollen_measurements").update()
        service.clearCacheForTests()
        clock.ms = SCIENSANO_FIXTURE_NOW_MS
        sciensano.down = false
        sciensano.redirect = false
        sciensano.page = sciensano.original
        sciensano.calls = 0
    }

    private fun getPollen() = mvc.perform(get("/pollen"))

    @Test
    fun `public sans compte - les 10 séries de Bruxelles, avec un cache navigateur de 30 min`() {
        getPollen()
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.series.length()").value(10))
            .andExpect(jsonPath("$.fetchedAtMs").value(SCIENSANO_FIXTURE_NOW_MS))
            .andExpect(header().string("Cache-Control", "max-age=1800, public"))
    }

    @Test
    fun `Sciensano n'est relu qu'après 6 h, pas à chaque ouverture de l'appli`() {
        repeat(3) { getPollen().andExpect(status().isOk) }
        assertEquals(1, sciensano.calls)
        clock.ms += PollenService.REFRESH_MS + 60_000
        getPollen().andExpect(jsonPath("$.fetchedAtMs").value(clock.ms))
        assertEquals(2, sciensano.calls)
    }

    @Test
    fun `récolte gardée en base - un redémarrage de l'API ne relit pas Sciensano`() {
        getPollen().andExpect(status().isOk)
        service.clearCacheForTests() // comme un redémarrage : mémoire vide, base intacte
        getPollen().andExpect(status().isOk).andExpect(jsonPath("$.fetchedAtMs").value(SCIENSANO_FIXTURE_NOW_MS))
        assertEquals(1, sciensano.calls)
    }

    @Test
    fun `Sciensano en panne sans récolte précédente - 503, et pas de nouvel essai avant 30 min`() {
        sciensano.down = true
        getPollen().andExpect(status().isServiceUnavailable)
        getPollen().andExpect(status().isServiceUnavailable)
        assertEquals(1, sciensano.calls)
        clock.ms += PollenService.RETRY_AFTER_FAILURE_MS + 60_000
        sciensano.down = false
        getPollen().andExpect(status().isOk)
        assertEquals(2, sciensano.calls)
    }

    @Test
    fun `Sciensano en panne après une récolte - on sert la précédente`() {
        getPollen().andExpect(status().isOk)
        sciensano.down = true
        clock.ms += PollenService.REFRESH_MS + 60_000
        getPollen().andExpect(status().isOk).andExpect(jsonPath("$.fetchedAtMs").value(SCIENSANO_FIXTURE_NOW_MS))
    }

    @Test
    fun `réponse énorme (serveur compromis) - refusée sans être chargée en mémoire`() {
        sciensano.page = "x".repeat(SciensanoClient.MAX_PAGE_BYTES + 10)
        getPollen().andExpect(status().isServiceUnavailable)
    }

    @Test
    fun `redirection vers un autre hôte - refusée, la page n'est pas lue ailleurs`() {
        sciensano.redirect = true
        getPollen().andExpect(status().isServiceUnavailable)
    }

    @Test
    fun `dernière mesure dans le futur (horloge déréglée, page altérée) - espèce écartée`() {
        clock.ms = FIXTURE_NOW_MS // 5 octobre : Cladosporium et basidiospores sont datés du 7
        getPollen().andExpect(status().isOk).andExpect(jsonPath("$.series.length()").value(8))
    }
}

/** 14 octobre 2026, 10 h UTC : jour d'enregistrement de la page de Sciensano (dernière mesure : 7 octobre). */
const val SCIENSANO_FIXTURE_NOW_MS = 1_791_972_000_000L
