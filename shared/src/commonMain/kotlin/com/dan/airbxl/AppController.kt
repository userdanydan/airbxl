package com.dan.airbxl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dan.airbxl.data.AccountApi
import com.dan.airbxl.data.AirRepository
import com.dan.airbxl.data.ApiException
import com.dan.airbxl.data.NotLoggedInException
import com.dan.airbxl.data.Snapshot
import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.Lang
import com.dan.airbxl.i18n.Tr
import com.dan.airbxl.i18n.lang
import com.dan.airbxl.i18n.tr
import com.dan.airbxl.logic.Advice
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.AlertEngine
import com.dan.airbxl.logic.AlertMessage
import com.dan.airbxl.logic.AlertState
import com.dan.airbxl.logic.HourAdvice
import com.dan.airbxl.logic.Indoor
import com.dan.airbxl.logic.Plan
import com.dan.airbxl.logic.Planner
import com.dan.airbxl.logic.Settings
import com.dan.airbxl.logic.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Vérification complète (téléchargement + calcul + alertes). Utilisée par l'UI,
 * par la boucle web et par la tâche de fond Android.
 */
class AirChecker(
    private val platform: PlatformServices,
    private val repository: AirRepository = AirRepository(),
) {
    val settingsRepository = SettingsRepository(platform.store)

    suspend fun runBackgroundCheck(): List<AlertMessage> {
        val snapshot = repository.load(nowMs())
        val indoor = lastIndoor() ?: settingsRepository.loadSettings().let {
            Indoor(it.manualIndoorTemperature, it.manualIndoorHumidity)
        }
        return processAlerts(snapshot, indoor)
    }

    suspend fun load(): Snapshot = repository.load(nowMs())

    fun plan(snapshot: Snapshot, indoor: Indoor, settings: Settings, state: AlertState): Plan =
        Planner.plan(
            Advisor.forecast(snapshot, indoor, settings), nowMs(), snapshot.utcOffsetSeconds,
            settings, state.lastAiredMs,
        )

    fun processAlerts(snapshot: Snapshot, indoor: Indoor): List<AlertMessage> {
        val settings = settingsRepository.loadSettings()
        val previous = settingsRepository.loadState()
        val now = nowMs()
        val (state, messages) = AlertEngine.evaluate(
            Advisor.now(snapshot, indoor, settings),
            plan(snapshot, indoor, settings, previous),
            settings, previous, now,
        ) { formatTime(it, snapshot.utcOffsetSeconds, settings.tr) }
        settingsRepository.saveState(state)
        if (platform.notificationsAllowed()) messages.forEach(platform::notify)
        fireCloseReminderIfDue()
        return messages
    }

    /** Envoie le rappel « fermez les fenêtres » s'il est échu (une seule fois). */
    fun fireCloseReminderIfDue() {
        val state = settingsRepository.loadState()
        val at = state.plannedCloseAtMs ?: return
        if (nowMs() < at - 60_000L) return
        settingsRepository.saveState(state.copy(plannedCloseAtMs = null))
        if (settingsRepository.loadSettings().closeReminder) platform.notify(AlertEngine.closeReminderMessage(settingsRepository.loadSettings().tr))
    }

    fun saveLastIndoor(indoor: Indoor) {
        platform.store.put("last_indoor", "${indoor.temperature};${indoor.humidity};${nowMs()}")
    }

    /** Dernière valeur intérieure issue d'un capteur, si elle date de moins de 2 h. */
    private fun lastIndoor(): Indoor? {
        val parts = platform.store.get("last_indoor")?.split(';') ?: return null
        if (parts.size != 3) return null
        val ts = parts[2].toLongOrNull() ?: return null
        if (nowMs() - ts > 2 * 3_600_000L) return null
        return Indoor(parts[0].toDoubleOrNull() ?: return null, parts[1].toDoubleOrNull() ?: return null)
    }
}

class AppController(
    val platform: PlatformServices,
    private val scope: CoroutineScope,
    repository: AirRepository = AirRepository(),
    /** null = client de production ; les tests passent un client branché sur un faux serveur. */
    accountApi: AccountApi? = null,
) {
    private val checker = AirChecker(platform, repository)
    private val settingsRepo = checker.settingsRepository

    var settings by mutableStateOf(initialSettings())
        private set

    /** Traducteur dans la langue choisie : textes de l'UI et messages de ce contrôleur. */
    val tr: Tr get() = settings.tr

    /** Le client d'API lit la langue à chaque requête : le serveur répond dans la langue courante. */
    private val account: AccountApi = accountApi ?: AccountApi(platform.store, language = { settings.lang })

    /**
     * Premier lancement (ou réglages d'avant les traductions) : la langue n'est pas encore choisie,
     * on prend celle du téléphone ou du navigateur, et on l'enregistre pour qu'elle suive le compte.
     */
    private fun initialSettings(): Settings {
        val stored = settingsRepo.loadSettings()
        if (stored.language != null) return stored
        return stored.copy(language = Lang.fromSystem(platform.languageTag).code).also(settingsRepo::saveSettings)
    }

    fun setLanguage(lang: Lang) = updateSettings { it.copy(language = lang.code) }
    var alertState by mutableStateOf(settingsRepo.loadState())
        private set
    var snapshot by mutableStateOf<Snapshot?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var sensor by mutableStateOf(SensorReading())
        private set
    var notificationsAllowed by mutableStateOf(platform.notificationsAllowed())
        private set
    var lastMessages by mutableStateOf<List<AlertMessage>>(emptyList())
        private set

    // ---------- Compte (facultatif) ----------

    /** Adresse du compte connecté ; null = appli utilisée sans compte (réglages locaux seulement). */
    var accountEmail by mutableStateOf(account.email)
        private set
    var accountBusy by mutableStateOf(false)
        private set
    /** Dernier message à montrer dans la carte « Compte » (succès ou erreur, déjà en français). */
    var accountMessage by mutableStateOf<String?>(null)
        private set
    /** Jeton du lien « mot de passe oublié » (web : `#reset=…`) ; affiche le formulaire de nouveau mot de passe. */
    var resetToken by mutableStateOf(platform.consumeResetToken())
        private set

    /** Envoi différé des réglages au serveur (voir [updateSettings]) ; exposé pour les tests. */
    internal var settingsSync: Job? = null
        private set

    val sensorIndoor: Indoor? get() = sensor.toIndoorOrNull()

    val indoor: Indoor
        get() = sensorIndoor.takeIf { settings.useDeviceSensors }
            ?: Indoor(settings.manualIndoorTemperature, settings.manualIndoorHumidity)

    val advice: Advice? get() = snapshot?.let { Advisor.now(it, indoor, settings) }
    val forecast: List<HourAdvice> get() = snapshot?.let { Advisor.forecast(it, indoor, settings) } ?: emptyList()
    val plan: Plan? get() = snapshot?.let { checker.plan(it, indoor, settings, alertState) }

    fun start() {
        scope.launch { platform.sensors.collect { sensor = it } }
        // Connecté : on récupère les réglages éventuellement modifiés sur un autre appareil.
        if (account.email != null) accountAction { applyServerSettings(account.fetchSettings()); null }
        platform.scheduleBackgroundChecks(settings.openAlerts || settings.closeAlerts)
        scope.launch {
            while (true) {
                refresh()
                delay(10 * 60_000L)
            }
        }
    }

    suspend fun refresh() {
        loading = true
        error = null
        try {
            val s = checker.load()
            snapshot = s
            if (settings.useDeviceSensors) sensorIndoor?.let(checker::saveLastIndoor)
            val msgs = checker.processAlerts(s, indoor)
            if (msgs.isNotEmpty()) lastMessages = msgs
            alertState = settingsRepo.loadState()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Message pour l'utilisateur, pas d'exception technique. Les données précédentes restent
            // affichées, avec leur heure : un conseil d'il y a 20 min vaut mieux qu'un écran vide.
            val previous = snapshot
            error = if (previous != null) tr(K.APP_LOAD_ERROR_STALE, formatTime(previous.fetchedAtMs, previous.utcOffsetSeconds, tr))
            else tr(K.APP_LOAD_ERROR)
        } finally {
            loading = false
        }
    }

    fun refreshAsync() {
        scope.launch { refresh() }
    }

    /**
     * Les réglages sont toujours enregistrés localement d'abord (l'appli marche hors ligne).
     * Connecté, ils partent aussi au serveur, mais 1 s après la DERNIÈRE modification : glisser un
     * curseur appelle cette fonction des dizaines de fois, on n'envoie que la valeur finale.
     */
    fun updateSettings(transform: (Settings) -> Settings) {
        val new = transform(settings)
        settings = new
        settingsRepo.saveSettings(new)
        platform.scheduleBackgroundChecks(new.openAlerts || new.closeAlerts)
        if (account.email != null) {
            settingsSync?.cancel()
            settingsSync = scope.launch {
                delay(SETTINGS_SYNC_DELAY_MS)
                try {
                    account.pushSettings(new)
                } catch (e: NotLoggedInException) {
                    accountEmail = null
                    accountMessage = e.message
                } catch (_: Exception) {
                    // Hors ligne ou serveur endormi : la valeur locale reste, elle repartira au prochain changement.
                }
            }
        }
    }

    /** Nouveau compte : il adopte les réglages déjà faits sur cet appareil. */
    fun register(email: String, password: String): Job = accountAction {
        account.register(email, password)
        account.pushSettings(settings)
        tr(K.ACCOUNT_MSG_CREATED)
    }

    /** Compte existant : ses réglages (serveur) remplacent ceux de l'appareil. */
    fun login(email: String, password: String): Job = accountAction {
        account.login(email, password)
        applyServerSettings(account.fetchSettings())
        tr(K.ACCOUNT_MSG_LOGGED_IN)
    }

    fun logout(): Job = accountAction {
        account.logout()
        tr(K.ACCOUNT_MSG_LOGGED_OUT)
    }

    fun deleteAccount(): Job = accountAction {
        account.deleteAccount()
        tr(K.ACCOUNT_MSG_DELETED)
    }

    /** Réponse volontairement identique que l'adresse ait un compte ou non (comme le serveur). */
    fun requestPasswordReset(email: String): Job = accountAction {
        account.requestPasswordReset(email)
        tr(K.ACCOUNT_MSG_RESET_SENT)
    }

    fun confirmPasswordReset(newPassword: String): Job = accountAction {
        account.confirmPasswordReset(requireNotNull(resetToken), newPassword)
        resetToken = null
        tr(K.ACCOUNT_MSG_PASSWORD_CHANGED)
    }

    private fun applyServerSettings(s: Settings) {
        settings = s
        settingsRepo.saveSettings(s)
        platform.scheduleBackgroundChecks(s.openAlerts || s.closeAlerts)
    }

    /**
     * Cadre commun des actions de compte : indicateur d'activité, message de résultat, et
     * traduction des erreurs en phrases pour l'utilisateur. Renvoie le Job (attendu par les tests).
     */
    private fun accountAction(block: suspend () -> String?): Job = scope.launch {
        accountBusy = true
        accountMessage = null
        try {
            accountMessage = block()
        } catch (e: NotLoggedInException) {
            accountMessage = e.message
        } catch (e: ApiException) {
            accountMessage = e.message
        } catch (_: Exception) {
            accountMessage = tr(K.ACCOUNT_MSG_UNREACHABLE)
        } finally {
            accountEmail = account.email
            accountBusy = false
        }
    }

    fun requestNotifications() {
        platform.requestNotificationPermission()
        scope.launch {
            // La permission est accordée de manière asynchrone : on re-vérifie quelques fois.
            repeat(20) {
                delay(1000)
                notificationsAllowed = platform.notificationsAllowed()
                if (notificationsAllowed) return@launch
            }
        }
    }

    fun markWindowsOpened(minutes: Int?) {
        val now = nowMs()
        val closeAt = if (settings.closeReminder && minutes != null) now + minutes * 60_000L else null
        alertState = settingsRepo.loadState().copy(windowsOpenSinceMs = now, plannedCloseAtMs = closeAt, lastAiredMs = now)
        settingsRepo.saveState(alertState)
        platform.scheduleCloseReminder(closeAt)
    }

    fun markWindowsClosed() {
        alertState = settingsRepo.loadState().copy(windowsOpenSinceMs = null, plannedCloseAtMs = null)
        settingsRepo.saveState(alertState)
        platform.scheduleCloseReminder(null)
    }

    fun testNotification() {
        platform.notify(
            AlertMessage(tr(K.ALERT_TEST_TITLE), tr(K.ALERT_TEST_BODY), AlertMessage.Kind.OPEN)
        )
    }

    private companion object {
        /** Délai après la dernière modification avant d'envoyer les réglages au serveur. */
        const val SETTINGS_SYNC_DELAY_MS = 1_000L
    }
}
