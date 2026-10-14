package com.dan.airbxl.data

import com.dan.airbxl.i18n.Lang
import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.Tr
import com.dan.airbxl.logic.KeyValueStore
import com.dan.airbxl.logic.Settings
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Client du compte AirBXL : connexion à NOTRE serveur (Spring Boot, voir server/) et
 * synchronisation des réglages entre les appareils de l'utilisateur.
 *
 * Partagé tel quel par l'appli Android et le site web : une seule implémentation des règles
 * de session, testée une fois (core/src/jvmTest).
 *
 * Le compte est facultatif : sans connexion, l'appli fonctionne seule avec ses réglages locaux.
 */

/** API de production (Render, Francfort). Pas de secret ici : l'adresse est publique. */
const val API_BASE_URL = "https://airbxl-api.onrender.com"

/** Erreur renvoyée par l'API, avec un message prêt à afficher (traduit par le serveur dans la langue envoyée en Accept-Language). */
class ApiException(val status: Int, message: String) : Exception(message)

/** La session a expiré ou a été révoquée : l'utilisateur doit se reconnecter. */
class NotLoggedInException(message: String) : Exception(message)

/** Réponse du serveur à une connexion ou un rafraîchissement. */
@Serializable
internal data class TokenPair(val accessToken: String, val refreshToken: String, val expiresIn: Long = 0)

/**
 * Ce qu'on garde sur l'appareil entre deux lancements.
 *
 * Seul le jeton de **rafraîchissement** est stocké (30 jours, à usage unique) : le jeton d'accès
 * (15 min) reste en mémoire et se renouvelle à la demande. Le mot de passe n'est jamais stocké.
 */
@Serializable
internal data class StoredSession(val email: String, val refreshToken: String)

/**
 * Client du compte. [store] : stockage de l'appareil (la session y survit au redémarrage) ; [client] et
 * [baseUrl] : injectables pour les tests (faux serveur).
 */
class AccountApi(
    private val store: KeyValueStore,
    private val client: HttpClient = HttpClient(),
    private val baseUrl: String = API_BASE_URL,
    /**
     * Langue courante de l'appli, lue à chaque requête : envoyée au serveur (Accept-Language) pour
     * qu'il réponde dans cette langue, et utilisée pour nos propres messages de secours.
     */
    private val language: () -> Lang = { Lang.FR },
) {
    private val t get() = Tr(language())

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var session: StoredSession? = loadStoredSession()
    private var accessToken: String? = null

    /** Un seul rafraîchissement à la fois (voir [refresh]). */
    private val refreshLock = Mutex()

    /** Session enregistrée sur l'appareil (relue à chaque rafraîchissement : un autre onglet a pu la changer). */
    private fun loadStoredSession(): StoredSession? = store.get(KEY)
        ?.let { runCatching { json.decodeFromString<StoredSession>(it) }.getOrNull() }

    /** Adresse du compte connecté, ou null. */
    val email: String? get() = session?.email

    /** Crée un compte et ouvre une session ; [ApiException] avec le message du serveur en cas de refus. */
    suspend fun register(email: String, password: String) = authenticate("/auth/register", email, password)

    /** Ouvre une session ; [ApiException] (« Identifiants invalides »…) en cas de refus. */
    suspend fun login(email: String, password: String) = authenticate("/auth/login", email, password)

    /** Révoque la session côté serveur (best effort : même hors ligne, on oublie la session locale). */
    suspend fun logout() {
        session?.let { s -> runCatching { post("/auth/logout", """{"refreshToken":${quote(s.refreshToken)}}""") } }
        clear()
    }

    /** Le serveur répond pareil que l'adresse ait un compte ou non (pas d'énumération des comptes). */
    suspend fun requestPasswordReset(email: String) {
        post("/auth/password-reset/request", """{"email":${quote(email.trim())}}""").orThrow()
    }

    /** [token] vient du lien reçu par e-mail (`…/#reset=<token>`). Ferme toutes les sessions existantes. */
    suspend fun confirmPasswordReset(token: String, newPassword: String) {
        post("/auth/password-reset/confirm", """{"token":${quote(token)},"newPassword":${quote(newPassword)}}""").orThrow()
    }

    /** Réglages enregistrés sur le compte. */
    suspend fun fetchSettings(): Settings =
        json.decodeFromString(authorized { client.get("$baseUrl/api/me/settings") { bearer(it) } }.bodyAsText())

    /** Envoie les réglages de l'appareil au compte. */
    suspend fun pushSettings(settings: Settings) {
        authorized {
            client.put("$baseUrl/api/me/settings") {
                bearer(it); jsonBody(json.encodeToString(Settings.serializer(), settings))
            }
        }
    }

    /** Droit à l'effacement : supprime le compte et toutes ses données sur le serveur. */
    suspend fun deleteAccount() {
        authorized { client.delete("$baseUrl/api/me") { bearer(it) } }
        clear()
    }

    // ---------- Mécanique de session ----------

    /** Inscription ou connexion (même réponse) : enregistre la session obtenue. */
    private suspend fun authenticate(path: String, email: String, password: String) {
        val res = post(path, """{"email":${quote(email.trim())},"password":${quote(password)}}""").orThrow()
        val tokens = json.decodeFromString<TokenPair>(res.bodyAsText())
        save(StoredSession(email.trim(), tokens.refreshToken), tokens.accessToken)
    }

    /**
     * Exécute une requête authentifiée. Jeton d'accès absent ou refusé (401, typiquement expiré
     * au bout de 15 min) → UN rafraîchissement puis UNE nouvelle tentative ; jamais de boucle.
     * Si le rafraîchissement échoue (jeton expiré, révoqué ou réutilisé), la session locale est
     * effacée et l'appelant reçoit [NotLoggedInException] : l'UI repropose la connexion.
     */
    private suspend fun authorized(request: suspend (accessToken: String) -> HttpResponse): HttpResponse {
        val used = accessToken
        val first = used?.let { request(it) }
        if (first != null && first.status != HttpStatusCode.Unauthorized) return first.orThrow()
        refresh(staleAccessToken = used)
        val retry = request(accessToken!!)
        if (retry.status == HttpStatusCode.Unauthorized) { clear(); throw NotLoggedInException(t(K.API_SESSION_EXPIRED)) }
        return retry.orThrow()
    }

    /**
     * Le serveur fait tourner les jetons de rafraîchissement : chaque usage en rend un nouveau et
     * invalide l'ancien ; réutiliser un ancien jeton passe pour un vol et ferme la session. D'où :
     *  - un verrou : si deux requêtes reçoivent un 401 en même temps (typique au démarrage, ou quand le
     *    serveur se réveille), une seule rafraîchit ; l'autre attend puis réutilise le nouveau jeton
     *    d'accès ([staleAccessToken] = celui qui a été refusé) ;
     *  - relecture du stockage : un autre onglet a peut-être déjà fait tourner le jeton ;
     *  - le nouveau jeton est enregistré AVANT toute autre requête, sinon un plantage entre-temps nous
     *    laisserait avec un jeton déjà consommé.
     */
    private suspend fun refresh(staleAccessToken: String?) = refreshLock.withLock {
        if (accessToken != null && accessToken != staleAccessToken) return@withLock // déjà fait pendant l'attente
        var s = loadStoredSession() ?: session ?: throw NotLoggedInException(t(K.API_SESSION_EXPIRED))
        var res = post("/auth/refresh", """{"refreshToken":${quote(s.refreshToken)}}""")
        if (res.status == HttpStatusCode.Unauthorized) {
            // Refus ≠ forcément session perdue : un autre onglet a pu faire tourner le jeton entre notre
            // lecture et notre requête (le serveur tolère ce cas 30 s sans révoquer la session). S'il a
            // enregistré un AUTRE jeton entre-temps, on réessaie une fois avec ; sinon la session est
            // vraiment terminée. Ne jamais effacer le stockage partagé sur un simple refus : ce serait
            // déconnecter aussi l'onglet qui vient de réussir.
            val newer = loadStoredSession()?.takeIf { it.refreshToken != s.refreshToken }
                ?: throw expired(usedToken = s.refreshToken)
            s = newer
            res = post("/auth/refresh", """{"refreshToken":${quote(s.refreshToken)}}""")
            if (res.status == HttpStatusCode.Unauthorized) throw expired(usedToken = s.refreshToken)
        }
        val tokens = json.decodeFromString<TokenPair>(res.orThrow().bodyAsText())
        save(s.copy(refreshToken = tokens.refreshToken), tokens.accessToken)
    }

    /**
     * Session terminée : on l'oublie, mais on n'efface le stockage que s'il contient encore le jeton
     * refusé (sinon un autre onglet y a mis une session valide, qu'on ne doit pas détruire).
     */
    private fun expired(usedToken: String): NotLoggedInException {
        session = null
        accessToken = null
        if (loadStoredSession()?.refreshToken == usedToken) store.put(KEY, "")
        return NotLoggedInException(t(K.API_SESSION_EXPIRED))
    }

    /** Retient la session : jeton d'accès en mémoire, jeton de rafraîchissement sur l'appareil. */
    private fun save(s: StoredSession, access: String) {
        session = s
        accessToken = access
        store.put(KEY, json.encodeToString(StoredSession.serializer(), s))
    }

    /** KeyValueStore n'a pas de suppression : une chaîne vide vaut « pas de session » (décodage en échec). */
    private fun clear() {
        session = null
        accessToken = null
        store.put(KEY, "")
    }

    /** POST JSON vers notre API, avec la langue courante. */
    private suspend fun post(path: String, body: String): HttpResponse =
        client.post("$baseUrl$path") { lang(); jsonBody(body) }

    /**
     * Les erreurs du serveur suivent la RFC 9457 (Problem Details) : `detail` contient un message
     * rédigé pour l'utilisateur. À défaut (panne, proxy), message générique selon le statut.
     */
    private suspend fun HttpResponse.orThrow(): HttpResponse {
        if (status.isSuccess()) return this
        val detail = runCatching {
            json.parseToJsonElement(bodyAsText()).jsonObject["detail"]?.jsonPrimitive?.content
        }.getOrNull()
        throw ApiException(status.value, detail ?: when (status.value) {
            401 -> t(K.API_INVALID_CREDENTIALS)
            429 -> t(K.API_TOO_MANY_ATTEMPTS)
            in 500..599 -> t(K.API_SERVER_UNAVAILABLE)
            else -> t(K.API_HTTP_ERROR, status.value)
        })
    }

    /** Jeton d'accès dans l'en-tête Authorization (+ langue). */
    private fun HttpRequestBuilder.bearer(token: String) {
        header("Authorization", "Bearer $token")
        lang()
    }

    /** Le serveur choisit la langue de ses messages et de ses e-mails d'après cet en-tête. */
    private fun HttpRequestBuilder.lang() = header("Accept-Language", language().code)

    /** Corps JSON déjà sérialisé. */
    private fun HttpRequestBuilder.jsonBody(body: String) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    /** Échappement JSON d'une chaîne (mots de passe avec guillemets, antislash…). */
    private fun quote(s: String): String = Json.encodeToString(kotlinx.serialization.serializer<String>(), s)

    private companion object {
        const val KEY = "account_session"
    }
}
