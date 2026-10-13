package com.dan.airbxl.logic

import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.Tr
import com.dan.airbxl.i18n.tr

/*
 * Moteur d'alertes : transforme le conseil du moment et le plan en notifications, sans jamais spammer.
 * Il est pur (aucun envoi, aucune horloge) : il reçoit l'état précédent et renvoie le nouvel état + les
 * messages ; c'est l'appelant qui envoie (AirChecker dans l'appli, TickService sur le serveur). C'est ce
 * qui permet d'exécuter exactement la même règle sur le téléphone et sur le serveur, et de la tester.
 */

/** Une notification prête à afficher (textes déjà traduits). OPEN = ouvrir, CLOSE = fermer. */
data class AlertMessage(val title: String, val body: String, val kind: Kind) {
    enum class Kind { OPEN, CLOSE }
}

/**
 * Décide quelles notifications envoyer :
 *  - « Aérez maintenant » au début d'une aération planifiée par le [Planner] ;
 *  - « Fermez » si l'air passe en zone rouge alors que les fenêtres sont déclarées ouvertes ;
 * et considère comme refermées des fenêtres déclarées ouvertes depuis trop longtemps.
 * Le rappel de fin d'aération est géré à part (AirChecker.fireCloseReminderIfDue).
 */
object AlertEngine {
    private const val HOUR = 3_600_000L

    /**
     * Fenêtres déclarées ouvertes depuis plus de 3 h : on les considère comme refermées (oubli de toucher
     * « J'ai fermé »). Une aération conseillée dure 5 à 15 min ; personne ne laisse « aérer » 3 h en le
     * signalant à l'appli. Sans cette limite, un oubli laisserait l'état « ouvertes » à jamais : alertes
     * « fermez » hors de propos des jours plus tard, plus d'alerte « aérez » (elle exige des fenêtres
     * fermées), et le serveur surveillerait cet utilisateur toutes les 15 min indéfiniment (quota Render).
     * 3 h laisse toute sa place à une longue aération d'été volontaire.
     */
    const val WINDOWS_FORGOTTEN_MS = 3 * HOUR

    /**
     * Calcule les alertes de ce passage et le nouvel état.
     *
     * [now] : conseil de l'heure actuelle ; [plan] : plan des 24 h ; [state] : mémoire du passage
     * précédent ; [nowMs] : instant de ce passage ; [formatTime] : mise en forme d'une heure (fournie
     * par l'appelant, qui connaît la langue). Appelé toutes les ~15 min (Android) ou à chaque réveil du
     * cron (serveur) : les règles doivent donc donner le même résultat si on les rejoue.
     */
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
        // Oubli présumé (voir WINDOWS_FORGOTTEN_MS) : refermées sans bruit, avant d'appliquer les règles.
        val openSince = state.windowsOpenSinceMs
        val state = if (openSince != null && nowMs - openSince >= WINDOWS_FORGOTTEN_MS) {
            state.copy(windowsOpenSinceMs = null, plannedCloseAtMs = null)
        } else state
        val windowsOpen = state.windowsOpenSinceMs != null
        val session = plan.next
        var lastOpenAlert = state.lastOpenAlertMs

        // « Aérez maintenant » : l'heure de la prochaine aération planifiée est en cours, les fenêtres ne
        // sont pas déjà ouvertes, et on n'a pas déjà prévenu pour cette aération. Une seule alerte par
        // aération : les aérations sont espacées d'au moins 9 h, donc « pas d'alerte depuis 6 h » suffit
        // à reconnaître une nouvelle aération sans stocker laquelle a été annoncée.
        val sessionIsNow = session != null && nowMs >= session.startMs && nowMs < session.startMs + HOUR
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

        // « Fermez » : fenêtres déclarées ouvertes et l'air VIENT de passer au rouge (pas à chaque passage
        // tant qu'il reste rouge). Le message reprend la raison principale (« Pluie (80 % de risque) »…).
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

    /**
     * Rappel de fin d'aération (« la durée conseillée est écoulée »). Séparé d'[evaluate] car il dépend
     * d'une échéance choisie par l'utilisateur (bouton « j'ouvre les fenêtres »), pas du conseil.
     */
    fun closeReminderMessage(t: Tr) = AlertMessage(
        title = t(K.ALERT_CLOSE_TITLE),
        body = t(K.ALERT_CLOSE_REMINDER_BODY),
        kind = AlertMessage.Kind.CLOSE,
    )
}
