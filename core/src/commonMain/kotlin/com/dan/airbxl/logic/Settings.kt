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
 * Pollens prévus par CAMS, dans l'ordre des clés `pollen.species.0` à `4`.
 * Ne pas réordonner : l'ordinal est l'index du libellé.
 */
@Serializable
enum class PollenTaxon { ALDER, BIRCH, GRASS, MUGWORT, RAGWEED }

/**
 * Gêne déclarée, pas un seuil médical.
 * [STRONG] : jaune dès « modéré », rouge dès « élevé » (comportement historique de l'interrupteur unique).
 * [MILD] : on ignore « modéré », jaune à « élevé », rouge seulement à « très élevé ».
 */
@Serializable
enum class AllergyStrength { MILD, STRONG }

/**
 * Réponse à « ouvrir quand l'air entrant est humide ». Le détail des seuils est dans [Advisor].
 * [YES] est le défaut : mêmes seuils qu'avant ce profil (60 % jaune, 70 % rouge).
 */
@Serializable
enum class HumidityBother { NO, YES, ONLY_IF_DOES_NOT_DRY }

/**
 * Réglages de l'utilisateur. Chaque valeur par défaut est un choix « raisonnable pour la plupart » :
 * 21 °C / 55 % est un logement bruxellois typique en saison de chauffe, 7 h–22 h la plage où l'on est
 * réveillé et chez soi. Pas d'allergie, et l'humidité compte comme avant le profil personnalisé.
 *
 * Les allergies et la gêne face à l'humidité sont des données de santé : uniquement les curseurs
 * dont l'algorithme a besoin, jamais un texte libre. Elles voyagent dans ce même JSON (appareil et
 * compte) parce que le serveur recalcule les alertes avec ces réglages.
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
    /**
     * Ancien interrupteur « allergique au pollen », conservé pour les réglages déjà enregistrés.
     * Vrai et [pollenTaxa] vide = tous les pollens CAMS, gêne [AllergyStrength.STRONG].
     * Dès que l'utilisateur coche des taxons, on écrit la liste et ce booléen devient « liste non vide ».
     */
    val pollenAllergy: Boolean = false,
    /** Taxons cochés. Vide + [pollenAllergy] faux = le pollen n'est pas un critère. */
    val pollenTaxa: Set<PollenTaxon> = emptySet(),
    val allergyStrength: AllergyStrength = AllergyStrength.STRONG,
    /**
     * Acariens de la poussière : pas un pollen. Abaisse les seuils d'humidité dans [Advisor]
     * (les populations diminuent quand l'humidité intérieure reste sous environ 50 %).
     */
    val dustMites: Boolean = false,
    /**
     * Allergie aux moisissures de l'air extérieur (spores d'Alternaria et de Cladosporium, comptées chaque jour
     * par Sciensano en saison). Les seuils et leur source sont dans [Advisor] (`sporeLevel`).
     */
    val mouldAllergy: Boolean = false,
    /** Déshumidificateur, VMC ou chauffage : l'utilisateur peut faire redescendre l'humidité après une aération courte. */
    val canControlHumidity: Boolean = false,
    val humidityBother: HumidityBother = HumidityBother.YES,
    /** Faux tant que l'utilisateur n'a pas terminé ou passé l'introduction. */
    val onboardingCompleted: Boolean = false,
    /** Station IRCELINE de référence (null = carte interpolée à la position). */
    val stationId: Int? = null,
    /**
     * Langue de l'appli et des notifications : « fr », « nl » ou « en » (voir i18n.Lang).
     * null = réglages enregistrés avant les traductions (→ français) ; au premier lancement,
     * l'appli la remplit avec la langue du téléphone ou du navigateur.
     */
    val language: String? = null,
) {
    /**
     * Pollens qui comptent vraiment. Une liste vide avec l'ancien interrupteur encore vrai
     * reprend tous les taxons : sinon un téléphone déjà configuré changerait de conseil
     * sans que la personne ait rien redit.
     */
    fun effectivePollenTaxa(): Set<PollenTaxon> =
        pollenTaxa.ifEmpty { if (pollenAllergy) PollenTaxon.entries.toSet() else emptySet() }

    /** Écrit la liste explicite et aligne l'ancien booléen, pour ne plus dépendre du repli. */
    fun withPollenTaxa(taxa: Set<PollenTaxon>): Settings =
        copy(pollenTaxa = taxa, pollenAllergy = taxa.isNotEmpty())
}

/**
 * Cocher le bouleau coche aussi l'aulne : ces pollens (famille des bétulacées) se croisent souvent.
 * Décocher le bouleau laisse l'aulne : on peut n'être allergique qu'à l'un des deux.
 */
fun togglePollenTaxon(selected: Set<PollenTaxon>, taxon: PollenTaxon): Set<PollenTaxon> {
    val turningOn = taxon !in selected
    val next = if (turningOn) selected + taxon else selected - taxon
    return if (turningOn && taxon == PollenTaxon.BIRCH) next + PollenTaxon.ALDER else next
}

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
