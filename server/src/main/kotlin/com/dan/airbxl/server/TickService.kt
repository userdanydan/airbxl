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

data class TickReport(val users: Int, val notifications: Int, val removedSubscriptions: Int, val purgedTokens: Int = 0)

/**
 * Passage du cron (toutes les ~15 min) : télécharge les données UNE fois, puis pour chaque
 * utilisateur abonné applique exactement les règles de l'appli (Advisor, Planner, AlertEngine).
 */
@Service
class TickService(
    private val store: UserStore,
    private val airRepository: AirRepository,
    private val notifier: Notifier,
    private val clock: Clock,
    private val accounts: AccountStore,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun tick(): TickReport {
        val now = clock.millis()
        // Ménage d'abord : il doit avoir lieu même si les sources de données sont en panne.
        val purged = accounts.purgeExpiredTokens(clock.instant())
        val snapshot = try {
            runBlocking { airRepository.load(now) }
        } catch (e: Exception) {
            // Visible dans les logs Render ET dans ceux du Worker (qui reçoit un 503) : pas de panne silencieuse.
            log.error("Passage du cron impossible : données indisponibles ({})", e.message)
            throw ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.message)
        }
        var sent = 0
        var removed = 0
        val users = store.usersWithSubscriptions()
        for (uid in users) {
            val messages = runCatching { evaluate(uid, snapshot, now) }
                .onFailure { log.error("Évaluation impossible pour {}", uid, it) }
                .getOrDefault(emptyList())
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
        return TickReport(users.size, sent, removed, purged)
    }

    /** Calcule les alertes d'un utilisateur et enregistre son nouvel état. */
    private fun evaluate(uid: String, snapshot: Snapshot, now: Long): List<AlertMessage> {
        val settings = store.settings(uid) ?: Settings()
        val previous = store.alertState(uid) ?: AlertState()
        // Pas de capteur côté serveur : valeurs intérieures saisies dans les réglages.
        val indoor = Indoor(settings.manualIndoorTemperature, settings.manualIndoorHumidity)
        val plan = Planner.plan(
            Advisor.forecast(snapshot, indoor, settings), now, snapshot.utcOffsetSeconds, settings, previous.lastAiredMs,
        )
        var (state, messages) = AlertEngine.evaluate(
            Advisor.now(snapshot, indoor, settings), plan, settings, previous, now,
        ) { formatTime(it, snapshot.utcOffsetSeconds, settings.tr) } // langue de l'utilisateur

        // Rappel de fermeture échu (même règle que AirChecker.fireCloseReminderIfDue).
        val closeAt = state.plannedCloseAtMs
        if (closeAt != null && now >= closeAt - 60_000L) {
            state = state.copy(plannedCloseAtMs = null)
            if (settings.closeReminder) messages = messages + AlertEngine.closeReminderMessage(settings.tr)
        }
        store.saveAlertState(uid, state)
        return messages
    }
}
