package com.dan.airbxl.server

import com.jayway.jsonpath.JsonPath
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Comptes maison, de bout en bout : vrais jetons, vrai vérificateur JWT, vrai Postgres. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestInfra::class)
class AuthApiTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val mailer: RecordingMailer,
    @Autowired private val clock: MutableClock,
) {
    private val pwd = "correct-horse-battery"

    @BeforeEach
    fun reset() {
        jdbc.sql("truncate users cascade").update()
        mailer.sent.clear()
        clock.ms = FIXTURE_NOW_MS
    }

    private fun postJson(url: String, body: String) =
        mvc.perform(post(url).contentType("application/json").content(body))

    private fun register(email: String = "dan@example.be", password: String = pwd) =
        postJson("/auth/register", """{"email":"$email","password":"$password"}""")

    private fun login(email: String = "dan@example.be", password: String = pwd) =
        postJson("/auth/login", """{"email":"$email","password":"$password"}""")

    private fun refresh(token: String) = postJson("/auth/refresh", """{"refreshToken":"$token"}""")

    private fun ResultActions.field(name: String): String =
        JsonPath.read(andReturn().response.contentAsString, "$.$name")

    private fun settingsWith(accessToken: String) =
        mvc.perform(get("/api/me/settings").header("Authorization", "Bearer $accessToken"))

    @Test
    fun `inscription puis accès à l'API avec le jeton émis`() {
        val access = register().andExpect(status().isCreated).field("accessToken")
        settingsWith(access).andExpect(status().isOk)
    }

    @Test
    fun `inscription refusée - adresse déjà prise (casse ignorée), e-mail invalide, mot de passe trop court`() {
        register().andExpect(status().isCreated)
        register(email = "DAN@Example.be").andExpect(status().isConflict)
            .andExpect(jsonPath("$.detail").value("Un compte existe déjà avec cette adresse")) // affiché par l'appli
        register(email = "pas-un-email").andExpect(status().isBadRequest)
        register(email = "autre@example.be", password = "court").andExpect(status().isBadRequest)
    }

    @Test
    fun `mot de passe faux et adresse inconnue donnent la même réponse`() {
        register()
        val wrong = login(password = "mauvais-mot-de-passe").andExpect(status().isUnauthorized).andReturn().response
        val unknown = login(email = "inconnu@example.be").andExpect(status().isUnauthorized).andReturn().response
        assertEquals(wrong.contentAsString, unknown.contentAsString)
        login().andExpect(status().isOk)
    }

    @Test
    fun `compte bloqué 15 min après 5 échecs, même avec le bon mot de passe`() {
        register()
        repeat(5) { login(password = "mauvais-mot-de-passe").andExpect(status().isUnauthorized) }
        login().andExpect(status().isTooManyRequests)

        clock.ms += 16 * 60_000
        login().andExpect(status().isOk)
    }

    @Test
    fun `jeton d'accès expiré ou signé par un autre serveur refusé`() {
        val access = register().field("accessToken")
        clock.ms += 20 * 60_000 // 15 min de validité + 1 min de tolérance d'horloge
        settingsWith(access).andExpect(status().isUnauthorized)

        val forged = TokenService(AirbxlProperties(jwtSecret = "une-autre-cle-de-32-octets-minimum!!"), clock).accessToken("x")
        settingsWith(forged).andExpect(status().isUnauthorized)
    }

    @Test
    fun `rafraîchissement avec rotation - réutiliser un ancien jeton révoque toute la session`() {
        val first = register().field("refreshToken")
        val second = refresh(first).andExpect(status().isOk).field("refreshToken")
        assertNotEquals(first, second)

        refresh(first).andExpect(status().isUnauthorized) // vol supposé
        refresh(second).andExpect(status().isUnauthorized) // toute la famille est révoquée
    }

    @Test
    fun `jeton de rafraîchissement expiré au bout de 30 jours, déconnexion immédiate`() {
        val r1 = register().field("refreshToken")
        clock.ms += 31L * 24 * 3_600_000
        refresh(r1).andExpect(status().isUnauthorized)

        val r2 = login().field("refreshToken")
        postJson("/auth/logout", """{"refreshToken":"$r2"}""").andExpect(status().isNoContent)
        refresh(r2).andExpect(status().isUnauthorized)
    }

    @Test
    fun `mot de passe oublié - lien par e-mail, usage unique, ferme les sessions`() {
        val oldRefresh = register().field("refreshToken")

        postJson("/auth/password-reset/request", """{"email":"inconnu@example.be"}""").andExpect(status().isAccepted)
        assertTrue(mailer.sent.isEmpty())

        postJson("/auth/password-reset/request", """{"email":"dan@example.be"}""").andExpect(status().isAccepted)
        val mail = mailer.sent.single()
        assertEquals("dan@example.be", mail.to)
        val token = Regex("https://airbxl.test/#reset=([A-Za-z0-9_-]+)").find(mail.body)!!.groupValues[1]

        postJson("/auth/password-reset/confirm", """{"token":"$token","newPassword":"nouveau-mot-de-passe"}""")
            .andExpect(status().isNoContent)
        login().andExpect(status().isUnauthorized)
        login(password = "nouveau-mot-de-passe").andExpect(status().isOk)
        refresh(oldRefresh).andExpect(status().isUnauthorized)

        postJson("/auth/password-reset/confirm", """{"token":"$token","newPassword":"encore-un-autre-mdp"}""")
            .andExpect(status().isBadRequest) // déjà utilisé
    }

    @Test
    fun `lien de réinitialisation expiré au bout d'une heure`() {
        register()
        postJson("/auth/password-reset/request", """{"email":"dan@example.be"}""")
        val token = mailer.sent.single().body.substringAfter("#reset=").substringBefore("\n")

        clock.ms += 61 * 60_000
        postJson("/auth/password-reset/confirm", """{"token":"$token","newPassword":"nouveau-mot-de-passe"}""")
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `erreurs et e-mails dans la langue de l'appli (Accept-Language)`() {
        register()
        mvc.perform(post("/auth/register").header("Accept-Language", "nl").contentType("application/json")
            .content("""{"email":"dan@example.be","password":"$pwd"}"""))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.detail").value("Er bestaat al een account met dit adres"))
        mvc.perform(post("/auth/login").header("Accept-Language", "en-GB,en;q=0.9").contentType("application/json")
            .content("""{"email":"dan@example.be","password":"faux-mot-de-passe"}"""))
            .andExpect(jsonPath("$.detail").value("Invalid email or password"))

        mvc.perform(post("/auth/password-reset/request").header("Accept-Language", "en").contentType("application/json")
            .content("""{"email":"dan@example.be"}"""))
        val mail = mailer.sent.single()
        assertEquals("AirBXL: password reset", mail.subject)
        assertTrue(mail.body.startsWith("To choose a new password"), mail.body)
    }
}
