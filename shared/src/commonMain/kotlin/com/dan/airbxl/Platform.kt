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
    /** Conditions intérieures utilisables seulement si le téléphone mesure les DEUX (température et humidité). */
    fun toIndoorOrNull(): Indoor? =
        if (temperature != null && humidity != null) Indoor(temperature, humidity) else null
}

/** Services fournis par chaque plateforme (Android / Web). */
interface PlatformServices {
    val name: String

    /** Langue du téléphone / navigateur (« nl-BE », « fr »…), pour choisir la langue au premier lancement. */
    val languageTag: String
    val store: KeyValueStore

    /** Flux des capteurs d'ambiance ; émet SensorReading() vide si aucun capteur. */
    val sensors: Flow<SensorReading>

    /** true si les alertes continuent quand l'appli est fermée. */
    val supportsBackgroundAlerts: Boolean

    /** L'utilisateur a-t-il autorisé les notifications ? (sinon : bouton « Autoriser » dans les réglages) */
    fun notificationsAllowed(): Boolean
    /** Demande l'autorisation au système (boîte de dialogue Android ou du navigateur). */
    fun requestNotificationPermission()
    /** Affiche une notification (déjà traduite). */
    fun notify(message: AlertMessage)

    /** (Re)programme la vérification périodique en arrière-plan. */
    fun scheduleBackgroundChecks(enabled: Boolean)

    /** Programme un rappel de fermeture à l'heure donnée (null = annuler). */
    fun scheduleCloseReminder(atMs: Long?)

    /**
     * Jeton d'un lien « mot de passe oublié » par lequel l'appli a été ouverte, consommé une seule
     * fois. Web : fragment `#reset=<jeton>` de l'URL envoyée par e-mail. Android : pas de lien (null).
     */
    fun consumeResetToken(): String? = null

    /** La langue de l'appli a changé (web : titre de l'onglet et attribut lang de la page). */
    fun languageChanged(code: String, appTitle: String) = Unit
}
