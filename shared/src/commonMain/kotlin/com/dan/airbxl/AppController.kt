package com.dan.airbxl

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dan.airbxl.data.AirRepository
import com.dan.airbxl.data.Snapshot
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

/** Heure locale (0–23) à Bruxelles. */
fun localHour(ms: Long, utcOffsetSeconds: Int): Int =
    (((ms / 1000 + utcOffsetSeconds) / 3600) % 24).toInt()

fun formatTime(ms: Long, utcOffsetSeconds: Int): String {
    val totalMin = (ms / 1000 + utcOffsetSeconds) / 60
    val h = (totalMin / 60) % 24
    val m = totalMin % 60
    return "${h}h" + m.toString().padStart(2, '0')
}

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
        ) { formatTime(it, snapshot.utcOffsetSeconds) }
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
        if (settingsRepository.loadSettings().closeReminder) platform.notify(AlertEngine.closeReminderMessage())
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
) {
    private val checker = AirChecker(platform, repository)
    private val settingsRepo = checker.settingsRepository

    var settings by mutableStateOf(settingsRepo.loadSettings())
        private set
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

    val sensorIndoor: Indoor? get() = sensor.toIndoorOrNull()

    val indoor: Indoor
        get() = sensorIndoor.takeIf { settings.useDeviceSensors }
            ?: Indoor(settings.manualIndoorTemperature, settings.manualIndoorHumidity)

    val advice: Advice? get() = snapshot?.let { Advisor.now(it, indoor, settings) }
    val forecast: List<HourAdvice> get() = snapshot?.let { Advisor.forecast(it, indoor, settings) } ?: emptyList()
    val plan: Plan? get() = snapshot?.let { checker.plan(it, indoor, settings, alertState) }

    fun start() {
        scope.launch { platform.sensors.collect { sensor = it } }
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
        } catch (e: Throwable) {
            error = "Impossible de récupérer les données : ${e.message ?: e::class.simpleName}"
        } finally {
            loading = false
        }
    }

    fun refreshAsync() {
        scope.launch { refresh() }
    }

    fun updateSettings(transform: (Settings) -> Settings) {
        val new = transform(settings)
        settings = new
        settingsRepo.saveSettings(new)
        platform.scheduleBackgroundChecks(new.openAlerts || new.closeAlerts)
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
            AlertMessage("Test AirBXL", "Les notifications fonctionnent.", AlertMessage.Kind.OPEN)
        )
    }
}
