package com.dan.airbxl.server

import com.dan.airbxl.data.PollenMeasurements
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.isSuccess
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.locks.ReentrantLock

/**
 * Téléchargement de la page publique de la station de Bruxelles d'AirAllergy (Sciensano). Adresse fixe :
 * le serveur n'appelle jamais une adresse venue d'une requête d'utilisateur (pas de SSRF possible).
 */
class SciensanoClient(
    private val http: HttpClient,
    private val url: String = PollenMeasurements.SOURCE_URL,
) {
    /**
     * HTML de la page ; exception si Sciensano ne répond pas, redirige ailleurs ou renvoie une page anormalement
     * grande. La taille est contrôlée PENDANT la lecture (au plus [MAX_PAGE_BYTES] + 1 octets lus), pas après :
     * lire d'abord tout le corps puis le mesurer laisserait une réponse énorme (serveur compromis, intermédiaire)
     * remplir la mémoire de l'API (512 Mo sur Render Free) et la faire tomber.
     */
    suspend fun stationPage(): String = http.prepareGet(url) { header("User-Agent", USER_AGENT) }.execute { response ->
        // Redirections désactivées sur le client (voir le bean) : une 3xx arrive ici et est refusée.
        check(response.status.isSuccess()) { "Sciensano a répondu ${response.status}" }
        val bytes = response.bodyAsChannel().readRemaining(MAX_PAGE_BYTES + 1L).readByteArray()
        check(bytes.size <= MAX_PAGE_BYTES) { "page Sciensano anormalement grande (plus de $MAX_PAGE_BYTES octets)" }
        bytes.decodeToString()
    }

    companion object {
        /** ~300 Ko aujourd'hui : au-delà de 3 Mo, ce n'est plus la page attendue (on ne la lit pas). */
        const val MAX_PAGE_BYTES = 3_000_000
        /** Identification honnête auprès de Sciensano (qui nous lit et pourquoi), au lieu d'un faux navigateur. */
        const val USER_AGENT = "AirBXL/1.0 (conseil d'aération, Anderlecht ; lecture toutes les 6 h au plus)"
    }
}

/** Dernière récolte, gardée en base (une seule ligne, voir V4__pollen_measurements.sql). */
@Repository
class PollenStore(private val jdbc: JdbcClient) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): PollenMeasurements? =
        jdbc.sql("select data::text from pollen_measurements where id = 1")
            .query(String::class.java).optional().orElse(null)
            ?.let { runCatching { json.decodeFromString<PollenMeasurements>(it) }.getOrNull() }

    fun save(m: PollenMeasurements) {
        jdbc.sql(
            """insert into pollen_measurements(id, data, fetched_at) values (1, ?::jsonb, ?)
               on conflict (id) do update set data = excluded.data, fetched_at = excluded.fetched_at"""
        ).params(
            json.encodeToString(PollenMeasurements.serializer(), m),
            OffsetDateTime.ofInstant(Instant.ofEpochMilli(m.fetchedAtMs), ZoneOffset.UTC),
        ).update()
    }
}

/**
 * Comptages de Sciensano pour l'appli (`GET /pollen`) et pour le cron (conseil des abonnés).
 *
 * Récolte paresseuse : la page de Sciensano n'est relue que si la dernière récolte a plus de [REFRESH_MS],
 * au moment où quelqu'un en a besoin. Pas de tâche planifiée : l'API dort la plupart du temps (Render Free),
 * et Sciensano ne publie qu'une fois par jour ouvrable. Une seule récolte à la fois ; si Sciensano est en
 * panne, nouvel essai au plus tôt après [RETRY_AFTER_FAILURE_MS] (on ne martèle pas leur site à chaque
 * ouverture de l'appli), et on continue de servir la récolte précédente.
 */
@Service
class PollenService(
    private val store: PollenStore,
    private val sciensano: SciensanoClient,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Sciensano publie une fois par jour ouvrable (vers midi) : relire toutes les 6 h suffit. */
        const val REFRESH_MS = 6 * 3_600_000L
        /** Après un échec de lecture : pas de nouvel essai avant 30 min. */
        const val RETRY_AFTER_FAILURE_MS = 30 * 60_000L
    }

    @Volatile private var cached: PollenMeasurements? = null
    @Volatile private var loadedFromStore = false
    @Volatile private var lastFailureMs = 0L
    private val refreshing = ReentrantLock()

    /** Dernière récolte (relue chez Sciensano si elle est trop ancienne) ; null si aucune n'a jamais réussi. */
    fun current(): PollenMeasurements? {
        if (!loadedFromStore) {
            cached = cached ?: store.load()
            loadedFromStore = true
        }
        val now = clock.millis()
        val stale = cached.let { it == null || now - it.fetchedAtMs > REFRESH_MS }
        if (stale && now - lastFailureMs > RETRY_AFTER_FAILURE_MS) refresh(now)
        return cached
    }

    /** Oublie l'état en mémoire (tests : le service est partagé par toute la suite). */
    internal fun clearCacheForTests() {
        cached = null
        loadedFromStore = false
        lastFailureMs = 0
    }

    /** Une récolte. Une requête qui arrive pendant une récolte en cours ne l'attend pas : elle sert l'ancienne. */
    private fun refresh(now: Long) {
        if (!refreshing.tryLock()) return
        try {
            // Dates futures (horloge de Sciensano déréglée, page altérée) : rejetées. +1 jour de marge : la date
            // est un jour de Bruxelles, l'horloge du serveur est en UTC.
            val today = Instant.ofEpochMilli(now).atZone(java.time.ZoneId.of("Europe/Brussels")).toLocalDate().toEpochDay()
            val series = SciensanoParser.parse(runBlocking { sciensano.stationPage() })
                .filter { it.lastDay <= today + 1 }
            // Aucune espèce lisible : sûrement un changement de mise en page chez Sciensano. On garde l'ancienne
            // récolte plutôt que d'effacer les mesures (et on le signale dans les logs).
            check(series.isNotEmpty()) { "aucune série lisible sur la page de Sciensano" }
            val m = PollenMeasurements(fetchedAtMs = now, series = series)
            store.save(m)
            cached = m
            log.info("Sciensano : {} séries récoltées", series.size)
        } catch (e: Exception) {
            lastFailureMs = now
            log.warn("Sciensano : récolte impossible, on garde la précédente : {}", e.message)
        } finally {
            refreshing.unlock()
        }
    }
}
