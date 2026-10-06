package com.dan.airbxl.logic

import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.Tr
import com.dan.airbxl.i18n.tr

data class AlertMessage(val title: String, val body: String, val kind: Kind) {
    enum class Kind { OPEN, CLOSE }
}

/**
 * Décide quelles notifications envoyer :
 *  - « Aérez maintenant » au début d'une aération planifiée par le [Planner] ;
 *  - « Fermez » si l'air passe en zone rouge alors que les fenêtres sont déclarées ouvertes.
 * Le rappel de fin d'aération est géré à part (AirChecker.fireCloseReminderIfDue).
 */
object AlertEngine {
    private const val HOUR = 3_600_000L

    fun evaluate(
        now: Advice,
        plan: Plan,
        settings: Settings,
        state: AlertState,
        nowMs: Long,
        formatTime: (Long) -> String,
    ): Pair<AlertState, List<AlertMessage>> {
        val t = settings.tr // notifications dans la langue de l'utilisateur (appli comme serveur)
        val messages = mutableListOf<AlertMessage>()
        val windowsOpen = state.windowsOpenSinceMs != null
        val session = plan.next
        var lastOpenAlert = state.lastOpenAlertMs

        val sessionIsNow = session != null && nowMs >= session.startMs && nowMs < session.startMs + HOUR
        // Une seule alerte par aération : les aérations sont espacées d'au moins 9 h.
        if (settings.openAlerts && sessionIsNow && !windowsOpen && nowMs - state.lastOpenAlertMs > 6 * HOUR) {
            messages += AlertMessage(
                title = t(K.ALERT_OPEN_TITLE, zoneName(session!!.zone, t).lowercase()),
                body = plan.sessions.getOrNull(1)
                    ?.let { t(K.ALERT_OPEN_BODY_NEXT, session.minutes, formatTime(it.startMs)) }
                    ?: t(K.ALERT_OPEN_BODY_LAST, session.minutes),
                kind = AlertMessage.Kind.OPEN,
            )
            lastOpenAlert = nowMs
        }

        if (settings.closeAlerts && windowsOpen && now.zone == Zone.RED && state.lastZone != Zone.RED) {
            messages += AlertMessage(
                title = t(K.ALERT_CLOSE_TITLE),
                body = now.issues.firstOrNull()?.text ?: t(K.ALERT_CLOSE_BODY),
                kind = AlertMessage.Kind.CLOSE,
            )
        }

        return state.copy(lastZone = now.zone, lastOpenAlertMs = lastOpenAlert) to messages
    }

    /** « Idéal », « Acceptable », « À éviter » (clés zone.blue / zone.yellow / zone.red). */
    fun zoneName(z: Zone, t: Tr) = t("zone.${z.name.lowercase()}")

    fun closeReminderMessage(t: Tr) = AlertMessage(
        title = t(K.ALERT_CLOSE_TITLE),
        body = t(K.ALERT_CLOSE_REMINDER_BODY),
        kind = AlertMessage.Kind.CLOSE,
    )
}
