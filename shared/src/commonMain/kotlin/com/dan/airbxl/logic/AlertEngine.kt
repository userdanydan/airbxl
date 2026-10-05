package com.dan.airbxl.logic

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
        val messages = mutableListOf<AlertMessage>()
        val windowsOpen = state.windowsOpenSinceMs != null
        val session = plan.next
        var lastOpenAlert = state.lastOpenAlertMs

        val sessionIsNow = session != null && nowMs >= session.startMs && nowMs < session.startMs + HOUR
        // Une seule alerte par aération : les aérations sont espacées d'au moins 9 h.
        if (settings.openAlerts && sessionIsNow && !windowsOpen && nowMs - state.lastOpenAlertMs > 6 * HOUR) {
            val then = plan.sessions.getOrNull(1)?.let { " Prochaine : ${formatTime(it.startMs)}." }
                ?: " Ensuite, gardez fermé jusqu'à demain."
            messages += AlertMessage(
                title = "Aérez maintenant (${zoneName(session!!.zone).lowercase()})",
                body = "Ouvrez grand ~${session.minutes} min.$then",
                kind = AlertMessage.Kind.OPEN,
            )
            lastOpenAlert = nowMs
        }

        if (settings.closeAlerts && windowsOpen && now.zone == Zone.RED && state.lastZone != Zone.RED) {
            messages += AlertMessage(
                title = "Fermez les fenêtres",
                body = now.issues.firstOrNull()?.text ?: "L'air extérieur s'est dégradé.",
                kind = AlertMessage.Kind.CLOSE,
            )
        }

        return state.copy(lastZone = now.zone, lastOpenAlertMs = lastOpenAlert) to messages
    }

    fun zoneName(z: Zone) = when (z) {
        Zone.BLUE -> "Idéal"
        Zone.YELLOW -> "Acceptable"
        Zone.RED -> "À éviter"
    }

    fun closeReminderMessage() = AlertMessage(
        title = "Fermez les fenêtres",
        body = "La durée d'aération conseillée est écoulée.",
        kind = AlertMessage.Kind.CLOSE,
    )
}
