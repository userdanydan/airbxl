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

data class PushSubscriptionRequest(
    val kind: PushKind,
    val endpoint: String,
    val p256dh: String? = null,
    val auth: String? = null,
)

data class UnsubscribeRequest(val endpoint: String)

data class WindowsOpenedRequest(val minutes: Int? = null)

/** Données de l'utilisateur connecté (uid = sujet du jeton d'accès). */
@RestController
@RequestMapping("/api/me")
class MeController(private val store: UserStore, private val clock: Clock, private val cron: CronWaker) {

    private fun Jwt.uid(): String = requireNotNull(subject) { "jeton sans sujet" }

    @GetMapping("/settings")
    fun settings(@AuthenticationPrincipal jwt: Jwt): Settings = store.settings(jwt.uid()) ?: Settings()

    @PutMapping("/settings")
    fun saveSettings(@AuthenticationPrincipal jwt: Jwt, @RequestBody settings: Settings): Settings {
        if (settings.wakeStartHour !in 0..23 || settings.wakeEndHour !in 0..23) {
            throw ApiError(HttpStatus.BAD_REQUEST, K.SERVER_WAKE_HOURS_INVALID)
        }
        store.saveSettings(jwt.uid(), settings)
        cron.wakeSoon() // plage horaire, alertes… : le plan de cet utilisateur peut avoir changé
        return settings
    }

    @PutMapping("/push-subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun subscribe(@AuthenticationPrincipal jwt: Jwt, @RequestBody req: PushSubscriptionRequest) {
        if (req.endpoint.isBlank() || (req.kind == PushKind.WEB_PUSH && (req.p256dh.isNullOrBlank() || req.auth.isNullOrBlank()))) {
            throw ApiError(HttpStatus.BAD_REQUEST, K.SERVER_SUBSCRIPTION_INCOMPLETE)
        }
        store.saveSubscription(PushSubscription(jwt.uid(), req.kind, req.endpoint, req.p256dh, req.auth))
        cron.wakeSoon() // nouvel appareil à prévenir : calculer son prochain passage sans attendre
    }

    @DeleteMapping("/push-subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unsubscribe(@AuthenticationPrincipal jwt: Jwt, @RequestBody req: UnsubscribeRequest) {
        store.deleteSubscription(jwt.uid(), req.endpoint)
    }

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

    @PostMapping("/windows/closed")
    fun windowsClosed(@AuthenticationPrincipal jwt: Jwt): AlertState {
        val uid = jwt.uid()
        val state = (store.alertState(uid) ?: AlertState()).copy(windowsOpenSinceMs = null, plannedCloseAtMs = null)
        store.saveAlertState(uid, state)
        return state
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteAccount(@AuthenticationPrincipal jwt: Jwt) {
        store.deleteUser(jwt.uid())
    }
}
