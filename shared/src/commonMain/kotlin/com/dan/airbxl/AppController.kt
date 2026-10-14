package com.dan.airbxl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dan.airbxl.data.AccountApi
import com.dan.airbxl.data.AirRepository
import com.dan.airbxl.data.ApiException
import com.dan.airbxl.data.NotLoggedInException
import com.dan.airbxl.data.PollenApi
import com.dan.airbxl.data.PollenMeasurements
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/*
 * Le chef d'orchestre de l'appli (Android et web), en deux classes :
 *
 *  - AirChecker : la vérification complète « télécharger → conseiller → alerter », SANS interface. C'est
 *    elle que la tâche de fond Android (Workers.kt) exécute toutes les ~15 min, appli fermée.
 *  - AppController : ce que les écrans affichent et les actions de l'utilisateur. Ses champs sont des
 *    `mutableStateOf` : quand l'un change, Compose redessine automatiquement les écrans qui le lisent.
 *    Les écrans (ui/) ne contiennent donc aucune logique : ils lisent cet état et appellent ses fonctions.
 *
 * Toutes les règles viennent de :core (Advisor, Planner, AlertEngine) : ce fichier ne fait que les
 * enchaîner, persister l'état sur l'appareil et parler à la plateforme (notifications, capteurs).
 */

/**
 * Vérification complète (téléchargement + calcul + alertes). Utilisée par l'UI,
 * par la boucle web et par la tâche de fond Android.
 */
class AirChecker(
    private val platform: PlatformServices,
    private val repository: AirRepository = AirRepository(),
    private val pollenApi: PollenApi = PollenApi(),
) {
    val settingsRepository = SettingsRepository(platform.store)
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Comptages Sciensano gardés sur l'appareil (dernière réponse de `GET /pollen`) : le conseil en tient
     * compte dès l'ouverture, sans attendre notre API (Render peut mettre une minute à se réveiller).
     */
    fun cachedPollen(): PollenMeasurements? = platform.store.get(KEY_POLLEN)
        ?.let { runCatching { json.decodeFromString<PollenMeasurements>(it) }.getOrNull() }

    /**
     * Nouvelle demande à `GET /pollen` si la copie de l'appareil a plus de [POLLEN_REFRESH_MS] ; sinon la
     * copie. Pourquoi ne pas redemander à chaque actualisation (toutes les 10 min) : chaque appel réveille
     * l'API Render, dont les heures gratuites sont comptées, pour des chiffres qui changent une fois par jour.
     */
    suspend fun freshPollen(): PollenMeasurements? {
        val cached = cachedPollen()
        if (cached != null && nowMs() - cached.fetchedAtMs < POLLEN_REFRESH_MS) return cached
        val fresh = pollenApi.latest() ?: return cached
        platform.store.put(KEY_POLLEN, json.encodeToString(PollenMeasurements.serializer(), fresh))
        return fresh
    }

    private companion object {
        const val KEY_POLLEN = "pollen_measurements"
        /** Le serveur relit Sciensano toutes les 6 h ; redemander toutes les 3 h suffit à ne jamais être en retard de plus d'une publication. */
        const val POLLEN_REFRESH_MS = 3 * 3_600_000L
        /** Tâche de fond : on n'attend pas le réveil de l'API plus d'une minute et demie. */
        const val POLLEN_TIMEOUT_MS = 90_000L
    }

    /**
     * Vérification appli fermée (tâche de fond Android) : pas d'écran ni de capteur actif, donc
     * l'intérieur est la dernière mesure de capteur si elle est récente, sinon la saisie manuelle.
     */
    suspend fun runBackgroundCheck(): List<AlertMessage> {
        val pollen = withTimeoutOrNull(POLLEN_TIMEOUT_MS) { freshPollen() } ?: cachedPollen()
        val snapshot = repository.load(nowMs()).copy(pollenMeasurements = pollen)
        val indoor = lastIndoor() ?: settingsRepository.loadSettings().let {
            Indoor(it.manualIndoorTemperature, it.manualIndoorHumidity)
        }
        return processAlerts(snapshot, indoor)
    }

    /**
     * Télécharge un nouvel instantané (toutes les sources, en parallèle), avec les comptages Sciensano
     * gardés sur l'appareil ; les plus récents arrivent ensuite par [freshPollen].
     */
    suspend fun load(): Snapshot = repository.load(nowMs()).copy(pollenMeasurements = cachedPollen())

    /** Plan des 24 h pour ces conditions, en tenant compte de la dernière aération déclarée. */
    fun plan(snapshot: Snapshot, indoor: Indoor, settings: Settings, state: AlertState): Plan =
        Planner.plan(
            Advisor.forecast(snapshot, indoor, settings), nowMs(),
            settings, state.lastAiredMs,
        )

    /**
     * Applique AlertEngine, enregistre le nouvel état, puis envoie les notifications (si autorisées) et
     * le rappel de fermeture échu. Renvoie les messages, que l'écran peut aussi afficher.
     */
    fun processAlerts(snapshot: Snapshot, indoor: Indoor): List<AlertMessage> {
        val settings = settingsRepository.loadSettings()
        val previous = settingsRepository.loadState()
        val now = nowMs()
        val (state, messages) = AlertEngine.evaluate(
            Advisor.now(snapshot, indoor, settings),
            plan(snapshot, indoor, settings, previous),
            settings, previous, now,
        ) { formatTime(it, settings.tr) }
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

    /**
     * Mémorise la dernière mesure du capteur d'ambiance, horodatée, pour la tâche de fond (qui n'a pas
     * accès aux capteurs en continu). Format texte simple « temp;humidité;instant » : une seule valeur.
     */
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

/**
 * État et actions de l'interface. Créé une fois par App() ; [scope] est celui de l'écran (les tâches
 * s'arrêtent quand l'appli se ferme). [repository] et [accountApi] sont injectables pour les tests.
 */
class AppController(
    val platform: PlatformServices,
    private val scope: CoroutineScope,
    repository: AirRepository = AirRepository(),
    /** null = client de production ; les tests passent un client branché sur un faux serveur. */
    accountApi: AccountApi? = null,
    pollenApi: PollenApi = PollenApi(),
) {
    private val checker = AirChecker(platform, repository, pollenApi)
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

    /** Changement de langue (sélecteur des réglages) : tout l'écran se redessine dans la nouvelle langue. */
    fun setLanguage(lang: Lang) = updateSettings { it.copy(language = lang.code) }

    // ---------- État affiché par les écrans (chaque changement redessine ce qui le lit) ----------

    /** Mémoire des alertes (fenêtres ouvertes, rappel prévu…). */
    var alertState by mutableStateOf(settingsRepo.loadState())
        private set
    /** Dernières données téléchargées ; null avant le premier chargement réussi. */
    var snapshot by mutableStateOf<Snapshot?>(null)
        private set
    /** Téléchargement en cours (barre de progression). */
    var loading by mutableStateOf(false)
        private set
    /** Message d'erreur à afficher (déjà traduit), null si tout va bien. */
    var error by mutableStateOf<String?>(null)
        private set
    /** Dernière lecture des capteurs du téléphone (valeurs nulles s'il n'en a pas). */
    var sensor by mutableStateOf(SensorReading())
        private set
    var notificationsAllowed by mutableStateOf(platform.notificationsAllowed())
        private set
    /** Dernières notifications produites (pour les afficher aussi dans l'appli). */
    var lastMessages by mutableStateOf<List<AlertMessage>>(emptyList())
        private set

    // ---------- Compte (facultatif) ----------

    /** Adresse du compte connecté ; null = appli utilisée sans compte (réglages locaux seulement). */
    var accountEmail by mutableStateOf(account.email)
        private set
    var accountBusy by mutableStateOf(false)
        private set
    /** Dernier message à montrer dans la carte « Compte » (succès ou erreur, déjà traduit). */
    var accountMessage by mutableStateOf<String?>(null)
        private set
    /** Jeton du lien « mot de passe oublié » (web : `#reset=…`) ; affiche le formulaire de nouveau mot de passe. */
    var resetToken by mutableStateOf(platform.consumeResetToken())
        private set

    /** Envoi différé des réglages au serveur (voir [updateSettings]) ; exposé pour les tests. */
    internal var settingsSync: Job? = null
        private set

    // ---------- Valeurs calculées ----------
    // Recalculées à chaque lecture à partir de l'état : jamais de copie à tenir à jour, et changer un
    // réglage (allergie, température souhaitée…) met immédiatement à jour conseil, prévision et plan.

    /** Intérieur mesuré par le téléphone, s'il a les deux capteurs (température et humidité). */
    val sensorIndoor: Indoor? get() = sensor.toIndoorOrNull()

    /** Intérieur retenu pour les calculs : capteurs si disponibles et autorisés, sinon saisie manuelle. */
    val indoor: Indoor
        get() = sensorIndoor.takeIf { settings.useDeviceSensors }
            ?: Indoor(settings.manualIndoorTemperature, settings.manualIndoorHumidity)

    /** Conseil du moment (carte « Maintenant »). */
    val advice: Advice? get() = snapshot?.let { Advisor.now(it, indoor, settings) }
    /** Conseil heure par heure (écran « Prévisions »). */
    val forecast: List<HourAdvice> get() = snapshot?.let { Advisor.forecast(it, indoor, settings) } ?: emptyList()
    /** Plan d'aération (carte « Plan »). */
    val plan: Plan? get() = snapshot?.let { checker.plan(it, indoor, settings, alertState) }

    /**
     * Démarrage (une fois, à l'ouverture de l'appli) : écoute des capteurs, récupération des réglages
     * du compte, programmation de la tâche de fond (Android), puis rafraîchissement toutes les 10 min
     * tant que l'appli est ouverte (sur le web, c'est la seule source d'alertes).
     */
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

    /** Télécharge, recalcule et traite les alertes ; en cas d'échec, garde les données précédentes. */
    suspend fun refresh() {
        loading = true
        error = null
        try {
            val s = checker.load()
            snapshot = s
            refreshPollenInBackground()
            if (settings.useDeviceSensors) sensorIndoor?.let(checker::saveLastIndoor)
            val msgs = checker.processAlerts(s, indoor)
            if (msgs.isNotEmpty()) lastMessages = msgs
            alertState = settingsRepo.loadState()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Message pour l'utilisateur, pas d'exception technique. Les données précédentes restent
            // affichées, avec leur heure : un conseil d'il y a 20 min vaut mieux qu'un écran vide.
            val previous = snapshot
            error = if (previous != null) tr(K.APP_LOAD_ERROR_STALE, formatTime(previous.fetchedAtMs, tr))
            else tr(K.APP_LOAD_ERROR)
        } finally {
            loading = false
        }
    }

    /**
     * Comptages Sciensano à jour, demandés à part : l'écran et le conseil s'affichent tout de suite avec la
     * copie de l'appareil, puis se mettent à jour quand notre API répond (jusqu'à ~1 min si elle dormait).
     */
    private fun refreshPollenInBackground() {
        scope.launch {
            val fresh = checker.freshPollen() ?: return@launch
            val current = snapshot ?: return@launch
            if (current.pollenMeasurements?.fetchedAtMs != fresh.fetchedAtMs) snapshot = current.copy(pollenMeasurements = fresh)
        }
    }

    /** Bouton « Actualiser » : lance [refresh] sans bloquer l'écran. */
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

    /** Déconnexion : la session est fermée sur le serveur ; l'appli garde les réglages de l'appareil. */
    fun logout(): Job = accountAction {
        account.logout()
        tr(K.ACCOUNT_MSG_LOGGED_OUT)
    }

    /** Suppression définitive du compte et de ses données sur le serveur (droit à l'effacement). */
    fun deleteAccount(): Job = accountAction {
        account.deleteAccount()
        tr(K.ACCOUNT_MSG_DELETED)
    }

    /** Réponse volontairement identique que l'adresse ait un compte ou non (comme le serveur). */
    fun requestPasswordReset(email: String): Job = accountAction {
        account.requestPasswordReset(email)
        tr(K.ACCOUNT_MSG_RESET_SENT)
    }

    /** Nouveau mot de passe choisi via le lien reçu par e-mail ; ferme toutes les sessions du compte. */
    fun confirmPasswordReset(newPassword: String): Job = accountAction {
        account.confirmPasswordReset(requireNotNull(resetToken), newPassword)
        resetToken = null
        tr(K.ACCOUNT_MSG_PASSWORD_CHANGED)
    }

    /** Applique les réglages venus du serveur : écran, stockage local et tâche de fond. */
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

    /** Bouton « Autoriser les notifications » : demande au système, puis surveille la réponse. */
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

    /**
     * Bouton « J'ouvre les fenêtres » : mémorise l'ouverture (surveillance du passage au rouge, plan suivant
     * ~12 h plus tard) et programme le rappel de fermeture après [minutes] (durée conseillée affichée).
     */
    fun markWindowsOpened(minutes: Int?) {
        val now = nowMs()
        val closeAt = if (settings.closeReminder && minutes != null) now + minutes * 60_000L else null
        alertState = settingsRepo.loadState().copy(windowsOpenSinceMs = now, plannedCloseAtMs = closeAt, lastAiredMs = now)
        settingsRepo.saveState(alertState)
        platform.scheduleCloseReminder(closeAt)
    }

    /** Bouton « J'ai fermé les fenêtres » : fin de la surveillance, rappel annulé. */
    fun markWindowsClosed() {
        alertState = settingsRepo.loadState().copy(windowsOpenSinceMs = null, plannedCloseAtMs = null)
        settingsRepo.saveState(alertState)
        platform.scheduleCloseReminder(null)
    }

    /** Bouton « Envoyer une notification test » : vérifier que les notifications arrivent bien. */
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
