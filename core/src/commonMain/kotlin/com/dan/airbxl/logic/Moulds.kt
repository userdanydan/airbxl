package com.dan.airbxl.logic

import com.dan.airbxl.data.PollenMeasurements
import com.dan.airbxl.data.SciensanoTaxon
import com.dan.airbxl.localDay

/**
 * Moisissures de l'air extérieur pour les allergiques : spores d'Alternaria et de Cladosporium.
 *
 * Seule source : les comptages quotidiens de Sciensano à Bruxelles (Copernicus ne prévoit pas les spores).
 * Ce sont les deux moisissures allergisantes majeures de l'air extérieur en Europe ; les basidiospores, aussi
 * comptées, ne sont pas une cause reconnue d'allergie courante : affichées, mais pas dans le conseil.
 *
 * Seuils (spores/m³, moyenne journalière) :
 *  - « élevé » = le SEUIL CRITIQUE que Sciensano trace sur ses propres graphiques : Cladosporium 3 000,
 *    Alternaria 500 (relevé sur la page de la station de Bruxelles) ;
 *  - Alternaria « modéré » dès 100 : seuil d'apparition des symptômes chez les sensibilisés (Rapiejko et al. 2007,
 *    Ann Agric Environ Med, étude clinique polonaise souvent reprise par les réseaux européens) ;
 *  - Cladosporium « modéré » dès 1 500 (moitié du seuil critique) ; « très élevé » au double du seuil critique.
 *
 * Pluie : les spores sont lessivées comme le pollen ([PollenWashout]), Alternaria (20–60 µm) comme un grain de
 * pollen, Cladosporium (4–12 µm) moins efficacement ([PollenWashout.SMALL_SPORE_EFFICIENCY]).
 */
object Moulds {
    /** Moisissures comptées dans le conseil, dans l'ordre des clés i18n `mould.species.0` et `.1`. */
    val SPECIES = listOf(SciensanoTaxon.CLADOSPORIUM, SciensanoTaxon.ALTERNARIA)

    const val CLADOSPORIUM_MODERATE = 1_500.0
    /** Seuil critique de Sciensano (ligne « seuil critique » de leur graphique Cladosporium). */
    const val CLADOSPORIUM_HIGH = 3_000.0
    const val CLADOSPORIUM_VERY_HIGH = 6_000.0
    /** Seuil de symptômes (Rapiejko et al. 2007). */
    const val ALTERNARIA_MODERATE = 100.0
    /** Seuil critique de Sciensano (ligne « seuil critique » de leur graphique Alternaria). */
    const val ALTERNARIA_HIGH = 500.0
    const val ALTERNARIA_VERY_HIGH = 1_000.0

    /** Niveau 0 à 3 d'un comptage de spores (clés pollen.level.*) ; null pour une espèce hors du conseil. */
    fun level(taxon: SciensanoTaxon, spores: Double): Int? = when (taxon) {
        SciensanoTaxon.CLADOSPORIUM -> when {
            spores >= CLADOSPORIUM_VERY_HIGH -> 3; spores >= CLADOSPORIUM_HIGH -> 2; spores >= CLADOSPORIUM_MODERATE -> 1; else -> 0
        }
        SciensanoTaxon.ALTERNARIA -> when {
            spores >= ALTERNARIA_VERY_HIGH -> 3; spores >= ALTERNARIA_HIGH -> 2; spores >= ALTERNARIA_MODERATE -> 1; else -> 0
        }
        else -> null
    }

    /** Efficacité de captage par la pluie selon la taille des spores (voir l'en-tête). */
    fun washoutEfficiency(taxon: SciensanoTaxon): Double =
        if (taxon == SciensanoTaxon.CLADOSPORIUM) PollenWashout.SMALL_SPORE_EFFICIENCY else PollenWashout.COLLECTION_EFFICIENCY

    /**
     * Dernier comptage de chaque moisissure s'il date de [Advisor.MAX_MEASUREMENT_AGE_DAYS] jours au plus
     * (sinon absente de la map : une semaine plus tard, le chiffre ne dit plus rien de l'air du jour).
     */
    fun recent(m: PollenMeasurements?, atMs: Long): Map<SciensanoTaxon, Double> {
        if (m == null) return emptyMap()
        val today = localDay(atMs)
        return SPECIES.mapNotNull { taxon ->
            m.series(taxon)?.takeIf { today - it.lastDay <= Advisor.MAX_MEASUREMENT_AGE_DAYS }?.let { taxon to it.latest }
        }.toMap()
    }

    /** Âge (jours) du dernier comptage publié, récent ou non (pour dire « dernière mesure il y a 7 jours »). */
    fun lastAgeDays(m: PollenMeasurements?, atMs: Long): Int? {
        if (m == null) return null
        val today = localDay(atMs)
        return SPECIES.mapNotNull { m.series(it)?.let { s -> (today - s.lastDay).toInt().coerceAtLeast(0) } }.minOrNull()
    }
}

/**
 * Les moisissures dans un conseil, pour l'AFFICHER même quand elles ne changent rien (allergiques seulement).
 * [measuredAgeDays] null = pas de comptage récent : [lastAgeDays] dit alors de quand date le dernier.
 */
data class MouldStatus(
    val level: Int,
    /** Index i18n de l'espèce dominante (`mould.species.*`), null si tout est à 0 ou sans mesure. */
    val dominantSpecies: Int?,
    val measuredAgeDays: Int?,
    val lastAgeDays: Int?,
    /** Part restante après la pluie récente pour l'espèce dominante (1 = pas d'effet). */
    val remaining: Double = 1.0,
)
