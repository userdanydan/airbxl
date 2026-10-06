package com.dan.airbxl.logic

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Settings(
    /** Température intérieure souhaitée (°C). */
    val targetTemperature: Double = 21.0,
    /** Valeurs intérieures saisies à la main (utilisées si pas de capteur). */
    val manualIndoorTemperature: Double = 21.0,
    val manualIndoorHumidity: Double = 55.0,
    val useDeviceSensors: Boolean = true,
    /** Plage horaire où une aération peut être planifiée (heures locales, incluses). */
    val wakeStartHour: Int = 7,
    val wakeEndHour: Int = 22,
    /** Notification au début de chaque aération planifiée. */
    val openAlerts: Boolean = true,
    /** Notification si l'air passe en zone rouge alors que les fenêtres sont ouvertes. */
    val closeAlerts: Boolean = true,
    /** Rappel de fermeture après la durée d'aération conseillée. */
    val closeReminder: Boolean = true,
    val pollenAllergy: Boolean = false,
    /** Station IRCELINE de référence (null = carte interpolée à la position). */
    val stationId: Int? = null,
    /**
     * Langue de l'appli et des notifications : « fr », « nl » ou « en » (voir i18n.Lang).
     * null = réglages enregistrés avant les traductions (→ français) ; au premier lancement,
     * l'appli la remplit avec la langue du téléphone ou du navigateur.
     */
    val language: String? = null,
)

/** État persistant pour les alertes (partagé entre l'appli et la tâche de fond). */
@Serializable
data class AlertState(
    val lastZone: Zone? = null,
    /** Horodatage où l'utilisateur a indiqué avoir ouvert les fenêtres (null = fermées). */
    val windowsOpenSinceMs: Long? = null,
    val plannedCloseAtMs: Long? = null,
    /** Dernière aération déclarée, pour espacer la suivante d'environ 12 h. */
    val lastAiredMs: Long? = null,
    val lastOpenAlertMs: Long = 0,
)

interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
}

class SettingsRepository(private val store: KeyValueStore) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun loadSettings(): Settings = store.get(KEY_SETTINGS)
        ?.let { runCatching { json.decodeFromString<Settings>(it) }.getOrNull() } ?: Settings()

    fun saveSettings(s: Settings) = store.put(KEY_SETTINGS, json.encodeToString(Settings.serializer(), s))

    fun loadState(): AlertState = store.get(KEY_STATE)
        ?.let { runCatching { json.decodeFromString<AlertState>(it) }.getOrNull() } ?: AlertState()

    fun saveState(s: AlertState) = store.put(KEY_STATE, json.encodeToString(AlertState.serializer(), s))

    private companion object {
        const val KEY_SETTINGS = "settings"
        const val KEY_STATE = "alert_state"
    }
}
