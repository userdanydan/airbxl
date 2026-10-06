package com.dan.airbxl.server

import com.dan.airbxl.i18n.K
import com.dan.airbxl.logic.AlertState
import com.dan.airbxl.logic.Settings
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.time.Clock

/*
 * Routes de l'utilisateur connecté (`/api/me/...`), toutes protégées par le jeton d'accès : un utilisateur
 * ne voit et ne modifie que SES données. Les actions qui avancent une alerte réveillent le cron (CronWaker).
 */

/** Appareil à prévenir : abonnement Web Push du navigateur (URL + clés de chiffrement) ou jeton FCM. */
data class PushSubscriptionRequest(
    val kind: PushKind,
    val endpoint: String,
    val p256dh: String? = null,
    val auth: String? = null,
)

/** Appareil à ne plus prévenir (identifié par son URL / jeton). */
data class UnsubscribeRequest(val endpoint: String)

/** « J'ouvre les fenêtres » : durée conseillée en minutes (rappel de fermeture), null = pas de rappel. */
data class WindowsOpenedRequest(val minutes: Int? = null)

/** Données de l'utilisateur connecté (uid = sujet du jeton d'accès). */
@RestController
@RequestMapping("/api/me")
class MeController(private val store: UserStore, private val clock: Clock, private val cron: CronWaker) {

    /** Identifiant de l'utilisateur = sujet du jeton d'accès, déjà vérifié par Spring Security. */
    private fun Jwt.uid(): String = requireNotNull(subject) { "jeton sans sujet" }

    /** GET /api/me/settings — réglages du compte (valeurs par défaut s'il n'en a jamais enregistré). */
    @GetMapping("/settings")
    fun settings(@AuthenticationPrincipal jwt: Jwt): Settings = store.settings(jwt.uid()) ?: Settings()

    /** PUT /api/me/settings — enregistre les réglages (envoyés par l'appli 1 s après la dernière modification). */
    @PutMapping("/settings")
    fun saveSettings(@AuthenticationPrincipal jwt: Jwt, @RequestBody settings: Settings): Settings {
        if (settings.wakeStartHour !in 0..23 || settings.wakeEndHour !in 0..23) {
            throw ApiError(HttpStatus.BAD_REQUEST, K.SERVER_WAKE_HOURS_INVALID)
        }
        store.saveSettings(jwt.uid(), settings)
        cron.wakeSoon() // plage horaire, alertes… : le plan de cet utilisateur peut avoir changé
        return settings
    }

    /** PUT /api/me/push-subscriptions — ajoute ou met à jour un appareil à prévenir (204). */
    @PutMapping("/push-subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun subscribe(@AuthenticationPrincipal jwt: Jwt, @RequestBody req: PushSubscriptionRequest) {
        if (req.endpoint.isBlank() || (req.kind == PushKind.WEB_PUSH && (req.p256dh.isNullOrBlank() || req.auth.isNullOrBlank()))) {
            throw ApiError(HttpStatus.BAD_REQUEST, K.SERVER_SUBSCRIPTION_INCOMPLETE)
        }
        store.saveSubscription(PushSubscription(jwt.uid(), req.kind, req.endpoint, req.p256dh, req.auth))
        cron.wakeSoon() // nouvel appareil à prévenir : calculer son prochain passage sans attendre
    }

    /** DELETE /api/me/push-subscriptions — retire un appareil (204). */
    @DeleteMapping("/push-subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unsubscribe(@AuthenticationPrincipal jwt: Jwt, @RequestBody req: UnsubscribeRequest) {
        store.deleteSubscription(jwt.uid(), req.endpoint)
    }

    /** GET /api/me/alert-state — état des alertes (fenêtres ouvertes, rappel prévu…). */
    @GetMapping("/alert-state")
    fun alertState(@AuthenticationPrincipal jwt: Jwt): AlertState = store.alertState(jwt.uid()) ?: AlertState()

    /** Mêmes règles que AppController.markWindowsOpened côté appli. */
    @PostMapping("/windows/opened")
    fun windowsOpened(@AuthenticationPrincipal jwt: Jwt, @RequestBody req: WindowsOpenedRequest): AlertState {
        val uid = jwt.uid()
        val now = clock.millis()
        val settings = store.settings(uid) ?: Settings()
        val closeAt = if (settings.closeReminder && req.minutes != null) now + req.minutes * 60_000L else null
        val state = (store.alertState(uid) ?: AlertState())
            .copy(windowsOpenSinceMs = now, plannedCloseAtMs = closeAt, lastAiredMs = now)
        store.saveAlertState(uid, state)
        cron.wakeSoon() // surveillance du rouge + rappel de fermeture à programmer
        return state
    }

    /** POST /api/me/windows/closed — fenêtres fermées : fin de la surveillance et du rappel. */
    @PostMapping("/windows/closed")
    fun windowsClosed(@AuthenticationPrincipal jwt: Jwt): AlertState {
        val uid = jwt.uid()
        val state = (store.alertState(uid) ?: AlertState()).copy(windowsOpenSinceMs = null, plannedCloseAtMs = null)
        store.saveAlertState(uid, state)
        return state
    }

    /** DELETE /api/me — supprime le compte et toutes ses données (droit à l'effacement, RGPD) (204). */
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteAccount(@AuthenticationPrincipal jwt: Jwt) {
        store.deleteUser(jwt.uid())
    }
}
