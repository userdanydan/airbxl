package com.dan.airbxl.server

import com.dan.airbxl.data.AirRepository
import com.dan.airbxl.data.Snapshot
import com.dan.airbxl.formatTime
import com.dan.airbxl.i18n.tr
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.AlertEngine
import com.dan.airbxl.logic.AlertMessage
import com.dan.airbxl.logic.AlertState
import com.dan.airbxl.logic.Indoor
import com.dan.airbxl.logic.Planner
import com.dan.airbxl.logic.Settings
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.time.Clock

/**
 * Résultat d'un passage. [nextTickAt] (epoch ms) : quand le prochain passage sera utile. Le Worker de
 * cron ne réveille l'API qu'à partir de cette heure (voir cron/worker.js) : l'API dort le reste du temps.
 */
data class TickReport(
    val users: Int,
    val notifications: Int,
    val removedSubscriptions: Int,
    val purgedTokens: Int = 0,
    val nextTickAt: Long = 0,
)

/**
 * Passage du cron : télécharge les données UNE fois, puis pour chaque utilisateur abonné applique
 * exactement les règles de l'appli (Advisor, Planner, AlertEngine), et calcule le prochain passage utile.
 *
 * Pourquoi « réveil à la demande » plutôt qu'un passage fixe toutes les 10 min : Render Free endort l'API
 * après 15 min sans trafic, et ses 750 h/mois sont partagées entre tous les services du compte. Un passage
 * fixe la garderait éveillée en permanence (~744 h). Une alerte n'est utile qu'à des instants connus à
 * l'avance : début d'aération planifiée, rappel de fermeture, ou surveillance quand des fenêtres sont
 * ouvertes. Entre deux, l'API (et la base Neon) peuvent dormir.
 */
@Service
class TickService(
    private val store: UserStore,
    private val airRepository: AirRepository,
    private val notifier: Notifier,
    private val clock: Clock,
    private val accounts: AccountStore,
    private val pollen: PollenService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Sans aucun abonné : réveil de sécurité seulement (ménage des jetons). */
        const val MAX_SLEEP_MS = 6 * 3_600_000L
        /**
         * Avec des abonnés : jamais plus de 2 h sans recalculer leur plan. L'heure de la prochaine aération
         * vient de la PRÉVISION, qui change (averse annoncée, pic de pollution, embellie) : un plan calculé à
         * 8 h peut, à 10 h, placer une aération plus tôt que prévu. Sans recalcul, le cron dormirait jusqu'à
         * l'ancienne heure et l'alerte « aérez » (valable 1 h après le début, voir AlertEngine) serait perdue.
         * Coût : ~12 réveils/jour ≈ 3 h d'API éveillée (Render l'endort après 15 min), sur 750 h/mois.
         */
        const val FORECAST_RECHECK_MS = 2 * 3_600_000L
        /** Fenêtres déclarées ouvertes : on surveille le passage au rouge à ce rythme. */
        const val WINDOWS_OPEN_WATCH_MS = 15 * 60_000L
        /** Jamais plus tôt que ça (évite une boucle si une échéance vient de passer). */
        const val MIN_SLEEP_MS = 5 * 60_000L
    }

    /** Un passage : ménage, puis conseil et alertes de chaque abonné, puis heure du prochain passage utile. */
    fun tick(): TickReport {
        val now = clock.millis()
        // Ménage d'abord : il doit avoir lieu même si les sources de données sont en panne.
        val purged = accounts.purgeExpiredTokens(clock.instant())
        val users = store.usersWithSubscriptions()
        // Personne à prévenir : inutile d'interroger IRCELINE / Open-Meteo, on se rendort.
        if (users.isEmpty()) return TickReport(0, 0, 0, purged, nextTickAt = now + MAX_SLEEP_MS)
        val snapshot = try {
            // Comptages de Sciensano : le conseil des abonnés allergiques en tient compte, comme dans l'appli.
            // Facultatifs : s'ils manquent, le conseil se fait avec la seule prévision Copernicus.
            runBlocking { airRepository.load(now) }.copy(pollenMeasurements = pollen.current())
        } catch (e: Exception) {
            // Visible dans les logs Render ET dans ceux du Worker (qui reçoit un 503) : pas de panne silencieuse.
            log.error("Passage du cron impossible : données indisponibles ({})", e.message)
            throw ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.message)
        }
        var sent = 0
        var removed = 0
        var next = now + FORECAST_RECHECK_MS
        for (uid in users) {
            val (messages, wakeAt) = runCatching { evaluate(uid, snapshot, now) }
                .onFailure { log.error("Évaluation impossible pour {}", uid, it) }
                .getOrDefault(emptyList<AlertMessage>() to null)
            if (wakeAt != null) next = minOf(next, wakeAt)
            if (messages.isEmpty()) continue
            for (sub in store.subscriptions(uid)) {
                for (msg in messages) {
                    when (notifier.send(sub, msg)) {
                        SendResult.OK -> sent++
                        SendResult.GONE -> { store.deleteSubscription(sub.endpoint); removed++; break }
                        SendResult.FAILED -> log.warn("Envoi échoué ({}) pour {}", sub.kind, uid)
                    }
                }
            }
        }
        return TickReport(users.size, sent, removed, purged, nextTickAt = maxOf(next, now + MIN_SLEEP_MS))
    }

    /**
     * Calcule les alertes d'un utilisateur, enregistre son nouvel état, et renvoie aussi le prochain
     * instant où il faudra le réévaluer (null = rien de prévu : le recalcul toutes les 2 h suffit).
     * Des fenêtres oubliées ouvertes depuis 3 h sont refermées par AlertEngine : leur surveillance s'arrête.
     */
    private fun evaluate(uid: String, snapshot: Snapshot, now: Long): Pair<List<AlertMessage>, Long?> {
        val settings = store.settings(uid) ?: Settings()
        val previous = store.alertState(uid) ?: AlertState()
        // Pas de capteur côté serveur : valeurs intérieures saisies dans les réglages.
        val indoor = Indoor(settings.manualIndoorTemperature, settings.manualIndoorHumidity)
        val plan = Planner.plan(
            Advisor.forecast(snapshot, indoor, settings), now, settings, previous.lastAiredMs,
        )
        var (state, messages) = AlertEngine.evaluate(
            Advisor.now(snapshot, indoor, settings), plan, settings, previous, now,
        ) { formatTime(it, settings.tr) } // langue de l'utilisateur

        // Rappel de fermeture échu (même règle que AirChecker.fireCloseReminderIfDue).
        val closeAt = state.plannedCloseAtMs
        if (closeAt != null && now >= closeAt - 60_000L) {
            state = state.copy(plannedCloseAtMs = null)
            if (settings.closeReminder) messages = messages + AlertEngine.closeReminderMessage(settings.tr)
        }
        store.saveAlertState(uid, state)
        return messages to nextUsefulTick(plan.next?.startMs, state, now)
    }

    /**
     * Prochain instant utile pour cet utilisateur, d'après les règles d'AlertEngine :
     *  - début de la prochaine aération planifiée (alerte « aérez maintenant ») ;
     *  - rappel de fermeture (envoyé dès 1 min avant l'échéance, voir plus haut) ;
     *  - fenêtres ouvertes : passage au rouge possible à tout moment → surveillance régulière.
     * Les échéances déjà passées sont ignorées (l'alerte a été traitée à ce passage-ci).
     */
    private fun nextUsefulTick(nextSessionStart: Long?, state: AlertState, now: Long): Long? = listOfNotNull(
        nextSessionStart,
        state.plannedCloseAtMs?.minus(60_000L),
        state.windowsOpenSinceMs?.let { now + WINDOWS_OPEN_WATCH_MS },
    ).filter { it > now }.minOrNull()
}
