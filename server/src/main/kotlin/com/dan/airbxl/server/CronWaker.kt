package com.dan.airbxl.server

import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Demande au Worker de cron de passer dès son prochain déclenchement (≤ 10 min), au lieu d'attendre
 * l'heure prévue au dernier passage. Appelé quand un utilisateur change quelque chose qui avance une
 * alerte : fenêtres ouvertes (surveillance du rouge, rappel de fermeture), nouvel abonnement, réglages.
 */
fun interface CronWaker {
    /** Demande un passage du cron au prochain déclenchement. */
    fun wakeSoon()
}

/**
 * Appel HTTP au Worker (POST /wake, même secret que /jobs/tick). Asynchrone et sans bloquer la requête de
 * l'utilisateur ; un échec est seulement journalisé : au pire, le réveil de sécurité (6 h) rattrape.
 * Sans URL configurée (dev, tests), ne fait rien.
 */
class HttpCronWaker(private val wakeUrl: String, private val cronSecret: String) : CronWaker {
    private val log = LoggerFactory.getLogger(javaClass)
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    override fun wakeSoon() {
        if (wakeUrl.isBlank() || cronSecret.isBlank()) return
        val request = HttpRequest.newBuilder(URI.create("${wakeUrl.trimEnd('/')}/wake"))
            .timeout(Duration.ofSeconds(10))
            .header("X-Cron-Secret", cronSecret)
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()
        http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete { res, e ->
            if (e != null || res.statusCode() !in 200..299) {
                log.warn("Réveil du cron refusé ou impossible ({})", e?.message ?: "HTTP ${res.statusCode()}")
            }
        }
    }
}
