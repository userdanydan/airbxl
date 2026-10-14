package com.dan.airbxl.data

import com.dan.airbxl.logic.PollenTaxon
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * Comptages de pollens et de spores de moisissures de Sciensano (réseau belge de surveillance
 * aérobiologique AirAllergy), station de Bruxelles.
 *
 * D'où viennent les chiffres : un capteur volumétrique de type Hirst aspire 1 m³ d'air par jour sur un
 * toit (10–15 m) ; les grains sont comptés au microscope les jours ouvrables. Une valeur = un JOUR, en
 * grains (ou spores) par m³ d'air : c'est une moyenne journalière, pas une mesure instantanée. Publication
 * avec ~1 jour de retard ; chaque espèce n'est publiée que pendant sa saison (bouleau : mars–mai, graminées :
 * avril–août, armoise : juillet–septembre, Cladosporium : avril–novembre…).
 *
 * Sciensano ne publie pas d'API ouverte : c'est NOTRE serveur qui lit la page publique de la station
 * (`server/…/SciensanoParser.kt`), une fois par jour au plus, et sert le résultat sur `GET /pollen`. L'appli
 * lit seulement ce résumé ([PollenApi]) : elle n'appelle jamais Sciensano directement (pas de CORS chez eux,
 * page de ~300 Ko inutile sur un téléphone).
 */

/** Pollen ou spore de moisissure : les unités et les seuils diffèrent (des milliers de spores sont banales). */
enum class Particle { POLLEN, SPORE }

/**
 * Espèces publiées chaque jour pour la station de Bruxelles. [siteName] : nom tel qu'il apparaît sur
 * airallergy.sciensano.be (champ « espèce » de chaque graphique, en français), qui sert à les reconnaître.
 * [taxon] : l'espèce correspondante du profil d'aération, quand elle existe (les autres sont affichées, mais
 * ne changent pas le conseil : le profil ne permet pas de les cocher).
 */
enum class SciensanoTaxon(val siteName: String, val particle: Particle, val taxon: PollenTaxon? = null) {
    HAZEL("Noisetier", Particle.POLLEN),
    ALDER("Aulne", Particle.POLLEN, PollenTaxon.ALDER),
    ASH("Frêne", Particle.POLLEN),
    BIRCH("Bouleau", Particle.POLLEN, PollenTaxon.BIRCH),
    OAK("Chêne", Particle.POLLEN),
    GRASS("Graminées", Particle.POLLEN, PollenTaxon.GRASS),
    MUGWORT("Armoise", Particle.POLLEN, PollenTaxon.MUGWORT),
    CLADOSPORIUM("Cladosporium", Particle.SPORE),
    ALTERNARIA("Alternaria", Particle.SPORE),
    BASIDIOSPORES("Basidiospores", Particle.SPORE);

    companion object {
        /** Espèce reconnue d'après son nom sur le site ; null si Sciensano en ajoute une nouvelle. */
        fun fromSiteName(name: String): SciensanoTaxon? = entries.firstOrNull { it.siteName.equals(name.trim(), ignoreCase = true) }
    }
}

/** Comptage d'un jour. [day] : jour local à Bruxelles en jours depuis le 1/1/1970 (voir `localDay`). */
@Serializable
data class DayCount(val day: Long, val value: Double)

/** Série d'une espèce : un comptage par jour de sa saison, du plus ancien au plus récent. */
@Serializable
data class TaxonSeries(
    val taxon: SciensanoTaxon,
    /** Jour de la dernière mesure publiée (le dernier élément de [days]). */
    val lastDay: Long,
    val days: List<DayCount>,
) {
    /** Dernière valeur publiée (grains ou spores par m³). */
    val latest: Double get() = days.lastOrNull()?.value ?: 0.0
}

/** Ce que sert `GET /pollen` : les séries de la station de Bruxelles et l'heure de leur récolte. */
@Serializable
data class PollenMeasurements(
    /** Heure de la récolte par notre serveur (epoch ms). */
    val fetchedAtMs: Long,
    val series: List<TaxonSeries>,
) {
    fun series(taxon: SciensanoTaxon): TaxonSeries? = series.firstOrNull { it.taxon == taxon }

    companion object {
        /** Page publique d'où viennent les chiffres (citée dans l'appli comme source). */
        const val SOURCE_URL = "https://airallergy.sciensano.be/fr/station/bruxelles"
    }
}

/**
 * Client de `GET /pollen` sur notre API. Ne lève pas d'exception : null si l'API est injoignable ou répond
 * autre chose qu'un succès (le conseil continue alors avec la seule prévision Copernicus).
 * [client] et [baseUrl] : injectables pour les tests.
 */
class PollenApi(
    private val client: HttpClient = HttpClient(),
    private val baseUrl: String = API_BASE_URL,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun latest(): PollenMeasurements? = try {
        val response = client.get("$baseUrl/pollen")
        if (response.status.isSuccess()) json.decodeFromString<PollenMeasurements>(response.bodyAsText()) else null
    } catch (e: CancellationException) {
        throw e // annulation de la coroutine (appli fermée) : ne pas la transformer en « pas de données »
    } catch (_: Exception) {
        null
    }
}
