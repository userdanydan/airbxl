package com.dan.airbxl

import com.dan.airbxl.logic.AlertMessage
import com.dan.airbxl.logic.Indoor
import com.dan.airbxl.logic.KeyValueStore
import kotlinx.coroutines.flow.Flow

/** Mesures des capteurs du téléphone (null si le capteur n'existe pas). */
data class SensorReading(
    val temperature: Double? = null,
    val humidity: Double? = null,
    val pressure: Double? = null,
) {
    fun toIndoorOrNull(): Indoor? =
        if (temperature != null && humidity != null) Indoor(temperature, humidity) else null
}

/** Services fournis par chaque plateforme (Android / Web). */
interface PlatformServices {
    val name: String
    val store: KeyValueStore

    /** Flux des capteurs d'ambiance ; émet SensorReading() vide si aucun capteur. */
    val sensors: Flow<SensorReading>

    /** true si les alertes continuent quand l'appli est fermée. */
    val supportsBackgroundAlerts: Boolean

    fun notificationsAllowed(): Boolean
    fun requestNotificationPermission()
    fun notify(message: AlertMessage)

    /** (Re)programme la vérification périodique en arrière-plan. */
    fun scheduleBackgroundChecks(enabled: Boolean)

    /** Programme un rappel de fermeture à l'heure donnée (null = annuler). */
    fun scheduleCloseReminder(atMs: Long?)
}
