@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.dan.airbxl

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import com.dan.airbxl.logic.AlertMessage
import com.dan.airbxl.logic.KeyValueStore
import com.dan.airbxl.ui.App
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

private fun lsGet(key: String): String? = js("window.localStorage.getItem(key)")
private fun lsSet(key: String, value: String) { js("window.localStorage.setItem(key, value)") }
private fun notificationPermission(): String =
    js("('Notification' in window) ? Notification.permission : 'unsupported'")
private fun requestPermission() { js("if ('Notification' in window) { Notification.requestPermission(); }") }
/** Lit puis efface `#reset=…` de l'URL, pour qu'un rechargement ne réutilise pas un lien déjà consommé. */
private fun takeResetFragment(): String =
    js("(function(){ var h = window.location.hash; if (h.indexOf('#reset=') !== 0) return ''; history.replaceState(null, '', window.location.pathname); return h.substring(7); })()")
private fun setPageLanguage(code: String, title: String) {
    js("{ document.documentElement.lang = code; document.title = title; }")
}
private fun navigatorLanguage(): String = js("navigator.language || 'fr'")
private fun hideLoading() { js("{ var e = document.getElementById('loading'); if (e) e.remove(); }") }
private fun showNotification(title: String, body: String) {
    js("new Notification(title, { body: body, tag: 'airbxl' })")
}

object WebPlatform : PlatformServices {
    private val scope = MainScope()
    private var reminder: Job? = null

    override val name = "Web"

    override val languageTag: String = navigatorLanguage()

    override val store = object : KeyValueStore {
        override fun get(key: String): String? = lsGet("airbxl.$key")
        override fun put(key: String, value: String) = lsSet("airbxl.$key", value)
    }

    // Les navigateurs n'exposent pas de capteur d'humidité / température ambiante.
    override val sensors: Flow<SensorReading> = flowOf(SensorReading())

    override val supportsBackgroundAlerts = false

    override fun notificationsAllowed() = notificationPermission() == "granted"

    override fun requestNotificationPermission() = requestPermission()

    override fun notify(message: AlertMessage) {
        if (notificationsAllowed()) showNotification(message.title, message.body)
    }

    // Pas de tâche de fond sur le web : la boucle de l'AppController (10 min) fait le travail.
    override fun scheduleBackgroundChecks(enabled: Boolean) = Unit

    override fun languageChanged(code: String, appTitle: String) = setPageLanguage(code, appTitle)

    override fun consumeResetToken(): String? = takeResetFragment().ifBlank { null }

    override fun scheduleCloseReminder(atMs: Long?) {
        reminder?.cancel()
        if (atMs == null) return
        reminder = scope.launch {
            delay((atMs - nowMs()).coerceAtLeast(0))
            AirChecker(WebPlatform).fireCloseReminderIfDue()
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    // Rappel de fermeture encore en attente (page rechargée)
    com.dan.airbxl.logic.SettingsRepository(WebPlatform.store).loadState().plannedCloseAtMs?.let {
        WebPlatform.scheduleCloseReminder(it)
    }
    hideLoading()
    ComposeViewport("composeApp") {
        App(WebPlatform)
    }
}
