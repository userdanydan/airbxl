package com.dan.airbxl.logic

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * Ce que l'appli retient d'un utilisateur : ses RÉGLAGES (choisis par lui) et l'ÉTAT de ses alertes
 * (déduit au fil du temps). Les deux sont de simples données, sans logique : les règles qui s'en
 * servent sont dans Advisor, Planner et AlertEngine.
 *
 * Ils sont enregistrés en JSON, à trois endroits avec le même format : stockage local du téléphone
 * ou du navigateur (SettingsRepository ci-dessous), et base du serveur pour les comptes (UserStore).
 * Les valeurs par défaut font qu'une appli neuve fonctionne sans aucune configuration.
 */

/**
 * Réglages de l'utilisateur. Chaque valeur par défaut est un choix « raisonnable pour la plupart » :
 * 21 °C / 55 % est un logement bruxellois typique en saison de chauffe, 7 h–22 h la plage où l'on est
 * réveillé et chez soi.
 */
@Serializable
data class Settings(
    /** Température intérieure souhaitée (°C). */
    val targetTemperature: Double = 21.0,
    /**
     * Valeurs intérieures saisies à la main, utilisées quand le téléphone n'a pas de capteur d'ambiance
     * (le cas de la plupart des téléphones, et toujours sur le web) : elles servent à estimer l'humidité
     * qu'aura l'air entrant une fois réchauffé, et si dehors est plus chaud que dedans.
     */
    val manualIndoorTemperature: Double = 21.0,
    val manualIndoorHumidity: Double = 55.0,
    /** Utiliser les capteurs d'ambiance du téléphone quand il en a (plus juste que la saisie manuelle). */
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
    /** Allergie au pollen : le pollen devient un critère (jaune dès « modéré », rouge dès « élevé »). */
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

/**
 * Mémoire des alertes, partagée entre l'appli et la tâche de fond (et le serveur pour les comptes).
 * Sans elle, chaque vérification repartirait de zéro : on renverrait la même alerte toutes les 15 min.
 */
@Serializable
data class AlertState(
    /** Zone au dernier passage : l'alerte « fermez » ne part qu'au PASSAGE au rouge, pas à chaque passage en rouge. */
    val lastZone: Zone? = null,
    /** Horodatage où l'utilisateur a indiqué avoir ouvert les fenêtres (null = fermées). */
    val windowsOpenSinceMs: Long? = null,
    /** Heure prévue du rappel « fermez les fenêtres » (ouverture + durée conseillée), null = aucun. */
    val plannedCloseAtMs: Long? = null,
    /** Dernière aération déclarée, pour espacer la suivante d'environ 12 h. */
    val lastAiredMs: Long? = null,
    /** Dernière alerte « aérez maintenant » envoyée : une seule par aération planifiée (voir AlertEngine). */
    val lastOpenAlertMs: Long = 0,
)

/**
 * Stockage clé → texte fourni par chaque plateforme : SharedPreferences sur Android, localStorage dans
 * le navigateur, une simple Map dans les tests. Volontairement minimal (pas de suppression, pas de
 * types) : c'est tout ce dont l'appli a besoin, et c'est trivial à implémenter partout.
 */
interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
}

/**
 * Lecture et écriture des réglages et de l'état sur l'appareil.
 *
 * Choix de robustesse : une donnée illisible (corrompue, ou écrite par une version plus récente avec
 * un format inattendu) donne les valeurs par défaut au lieu de faire planter l'appli au démarrage ;
 * les clés inconnues sont ignorées (une ancienne version de l'appli lit sans erreur les réglages
 * d'une plus récente). Les valeurs par défaut sont écrites aussi (`encodeDefaults`) pour que le JSON
 * soit complet et lisible tel quel, notamment par le serveur.
 */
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
