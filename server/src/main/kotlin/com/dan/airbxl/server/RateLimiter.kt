package com.dan.airbxl.server

import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Compteur d'événements par clé sur une fenêtre glissante, en mémoire.
 *
 * En mémoire suffit : l'API tourne en UNE seule instance (Render Free, max 1). Un redémarrage remet les
 * compteurs à zéro, ce qui est acceptable pour freiner du bourrage (pas pour une facturation).
 * Utilisé pour : limites par adresse IP, échecs de connexion par (IP + adresse), e-mails de réinitialisation.
 */
@Component
class RateLimiter(private val clock: Clock) {
    private val events = ConcurrentHashMap<String, ArrayDeque<Long>>()

    /** Enregistre un événement et renvoie le nombre d'événements de la fenêtre, celui-ci compris. */
    fun hit(key: String, window: Duration): Int = synchronized(events) {
        cleanupIfLarge()
        val now = clock.millis()
        val q = events.getOrPut(key) { ArrayDeque() }
        q.removeAll { it <= now - window.toMillis() }
        q.addLast(now)
        q.size
    }

    /** Nombre d'événements de la fenêtre, sans en ajouter. */
    fun count(key: String, window: Duration): Int = synchronized(events) {
        val now = clock.millis()
        events[key]?.count { it > now - window.toMillis() } ?: 0
    }

    /** Oublie les événements d'une clé (ex. échecs de connexion effacés après un succès). */
    fun clear(key: String) = synchronized(events) { events.remove(key); Unit }

    /** Tests : repartir de zéro. */
    fun clearAll() = synchronized(events) { events.clear() }

    /** Borne la mémoire : au-delà de 10 000 clés, on oublie celles sans événement depuis 1 h. */
    private fun cleanupIfLarge() {
        if (events.size < 10_000) return
        val limit = clock.millis() - Duration.ofHours(1).toMillis()
        events.entries.removeIf { (_, q) -> q.lastOrNull()?.let { it < limit } ?: true }
    }
}

/**
 * Adresse IP réelle du client. L'API est derrière Cloudflare (devant Render) : l'en-tête CF-Connecting-IP
 * est posé par Cloudflare lui-même (un client ne peut pas le falsifier). À défaut (tests, local) : adresse
 * de la connexion. On n'utilise PAS X-Forwarded-For, dont la première valeur est fournie par le client.
 */
fun clientIp(request: HttpServletRequest): String =
    request.getHeader("CF-Connecting-IP")?.takeIf { it.isNotBlank() } ?: request.remoteAddr
