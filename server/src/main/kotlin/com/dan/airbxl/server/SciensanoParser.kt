package com.dan.airbxl.server

import com.dan.airbxl.data.DayCount
import com.dan.airbxl.data.Particle
import com.dan.airbxl.data.SciensanoTaxon
import com.dan.airbxl.data.TaxonSeries
import org.slf4j.LoggerFactory
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Lit les comptages quotidiens de la page publique « Station de Bruxelles » d'AirAllergy (Sciensano).
 *
 * Pourquoi lire des graphiques : Sciensano ne publie pas les chiffres sous forme de données. Chaque espèce
 * est un graphique SVG déjà dessiné par leur site (champ Drupal `field-graph-body`) ; il n'existe ni fichier
 * de données, ni flux plus léger (le flux RSS par espèce et la page « impression » sont plus lourds). La page
 * de la station contient les ~10 graphiques de Bruxelles en une seule requête (~66 Ko compressés).
 *
 * Ce qu'on garde de chaque graphique (le reste de la page est ignoré) :
 *  - le nom de l'espèce (`taxonomy-term-description`) ;
 *  - la date de la dernière mesure (`date-display-single`, « Mercredi, 30 septembre, 2026 ») ;
 *  - les graduations de l'axe vertical (pixel → grains/m³, échelle linéaire) ;
 *  - la légende (couleur de chaque année) pour reconnaître la courbe de l'année la plus récente ;
 *  - cette courbe : un point de passage par jour, le dernier étant le jour de la dernière mesure.
 *
 * Exactitude vérifiée sur un vrai cas : armoise, semaine du 17 au 23 août 2026, somme des 7 jours lus = 5,
 * exactement le total publié dans la newsletter de Sciensano. Résolution : 1 pixel de l'axe (exact pour les
 * pollens, ±30 spores sur une échelle de 24 000 pour Cladosporium).
 *
 * Fragilité connue : si Sciensano change la mise en page de ses graphiques, la lecture échoue. Chaque
 * graphique est alors IGNORÉ (journalisé), jamais deviné : mieux vaut « pas de mesure » qu'un faux chiffre
 * donné à un allergique.
 */
object SciensanoParser {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Jours gardés par espèce : assez pour une tendance sur deux semaines, sans alourdir `GET /pollen`. */
    const val KEPT_DAYS = 14

    /**
     * Taille maximale du bloc d'un graphique (caractères). Un graphique fait ~20 à 50 Ko ; au-delà, ce n'est plus
     * le graphique attendu. Borne aussi le coût des expressions régulières sur une page altérée.
     */
    const val MAX_CHART_CHARS = 500_000

    /**
     * Valeurs plausibles maximales (par m³ et par jour). Records publiés à Bruxelles : quelques milliers de grains
     * de bouleau, quelques dizaines de milliers de spores de Cladosporium. Au-delà (×10 de marge), la valeur vient
     * d'un graphique mal lu ou d'une page altérée : on ignore l'espèce plutôt que d'alarmer un allergique à tort.
     */
    const val MAX_POLLEN_PER_M3 = 100_000.0
    const val MAX_SPORES_PER_M3 = 1_000_000.0

    private val speciesStart = Regex("""taxonomy-term-description"><p>([^<]+)""")
    private val lastMeasure = Regex("""date-display-single">([^<]+)""")
    /** Graduation de l'axe vertical : position (pixel) et valeur affichée. */
    private val yTick = Regex("""class="tick"[^>]*translate\(0,([0-9.]+)\)[^>]*>(?:<[^t][^>]*>)*<text[^>]*>([^<]+)""")
    /** Entrée de légende : couleur du trait puis texte (« 2026 », « Moyenne 2016 - 2025 », « seuil critique »). */
    private val legend = Regex("""stroke: (#[0-9A-Fa-f]{6});"/></svg><text[^>]*>([^<]+)""")
    private val line = Regex("""<path class="line"[^>]*>""")
    private val stroke = Regex("""stroke="(#[0-9A-Fa-f]{6})"""")
    private val pathData = Regex(""" d="([^"]+)"""")
    private val number = Regex("""-?[0-9]+(?:\.[0-9]+)?""")

    /**
     * Toutes les séries reconnues de la page, limitées aux [keptDays] derniers jours ; une espèce illisible ou
     * inconnue est ignorée (et journalisée).
     */
    fun parse(html: String, keptDays: Int = KEPT_DAYS): List<TaxonSeries> {
        val starts = speciesStart.findAll(html).toList()
        return starts.mapIndexedNotNull { i, start ->
            val name = start.groupValues[1].trim()
            val block = html.substring(start.range.first, starts.getOrNull(i + 1)?.range?.first ?: html.length)
            if (block.length > MAX_CHART_CHARS) {
                log.warn("Sciensano : graphique « {} » anormalement grand ({} caractères), ignoré", name, block.length)
                return@mapIndexedNotNull null
            }
            val taxon = SciensanoTaxon.fromSiteName(name)
            if (taxon == null) {
                log.warn("Sciensano : espèce inconnue « {} », ignorée (ajouter à SciensanoTaxon)", name)
                return@mapIndexedNotNull null
            }
            runCatching { parseChart(taxon, block, keptDays) }
                .onFailure { log.warn("Sciensano : graphique « {} » illisible, ignoré : {}", name, it.message) }
                .getOrNull()
        }
    }

    /** Une espèce : courbe de l'année la plus récente convertie en comptages par jour. */
    private fun parseChart(taxon: SciensanoTaxon, block: String, keptDays: Int): TaxonSeries {
        val lastDay = parseFrenchDate(requireNotNull(lastMeasure.find(block)) { "pas de date de dernière mesure" }.groupValues[1])

        // Axe vertical : linéaire, de la première à la dernière graduation. Les positions des graduations
        // portent un décalage de 0,5 px (alignement net des traits), absent des points de la courbe.
        val ticks = yTick.findAll(block).map { it.groupValues[1].toDouble() - 0.5 to it.groupValues[2].trim().toDouble() }.toList()
        require(ticks.size >= 2) { "moins de 2 graduations" }
        require(ticks.all { it.first.isFinite() && it.second.isFinite() }) { "graduation non numérique" }
        val (y0, v0) = ticks.first()
        val (y1, v1) = ticks.last()
        require(y0 != y1) { "axe vertical plat" }
        fun valueAt(y: Double) = maxOf(0.0, (y - y0) / (y1 - y0) * (v1 - v0) + v0)

        // Courbe de l'année la plus récente : sa couleur vient de la légende (elle change d'une année à l'autre).
        val currentYearColor = legend.findAll(block)
            .mapNotNull { m -> m.groupValues[2].trim().toIntOrNull()?.let { year -> year to m.groupValues[1].uppercase() } }
            .maxByOrNull { it.first }?.second
            ?: error("pas d'année dans la légende")
        val d = line.findAll(block).map { it.value }
            .firstOrNull { stroke.find(it)?.groupValues?.get(1)?.uppercase() == currentYearColor }
            ?.let { pathData.find(it)?.groupValues?.get(1) }
            ?: error("pas de courbe de couleur $currentYearColor")

        val points = knots(d)
        require(points.size >= 2) { "courbe de moins de 2 points" }
        // Un point par jour, le dernier = jour de la dernière mesure. L'écart horizontal entre deux jours se
        // déduit de la courbe elle-même (les graduations de dates n'ont pas d'année et varient : jours ou mois).
        val pxPerDay = (points.last().first - points.first().first) / (points.size - 1)
        require(pxPerDay > 0) { "courbe sans étendue horizontale" }
        val days = points.map { (x, y) ->
            DayCount(lastDay - ((points.last().first - x) / pxPerDay).roundToInt(), round1(valueAt(y)))
        }.distinctBy { it.day }.takeLast(keptDays)
        val max = if (taxon.particle == Particle.POLLEN) MAX_POLLEN_PER_M3 else MAX_SPORES_PER_M3
        require(days.all { it.value.isFinite() && it.value <= max }) { "valeur hors de toute plausibilité (> $max)" }
        return TaxonSeries(taxon, lastDay, days)
    }

    /**
     * Points de passage d'un tracé SVG « M x,y C x1,y1,x2,y2,x,y C … » (courbe lissée par d3) : le point de
     * départ puis l'extrémité de chaque segment. Les deux points de contrôle de chaque segment ne servent
     * qu'au lissage du dessin : ce ne sont pas des mesures.
     */
    internal fun knots(d: String): List<Pair<Double, Double>> {
        val segments = d.trim().removePrefix("M").split('C')
        return segments.mapNotNull { seg ->
            val n = number.findAll(seg).map { it.value.toDouble() }.toList()
            if (n.size < 2) null else n[n.size - 2] to n[n.size - 1]
        }
    }

    private val frenchMonths = listOf(
        "janvier", "février", "mars", "avril", "mai", "juin",
        "juillet", "août", "septembre", "octobre", "novembre", "décembre",
    )

    /** « Mercredi, 30 septembre, 2026 » → jour depuis le 1/1/1970 (date du calendrier, sans heure). */
    internal fun parseFrenchDate(text: String): Long {
        val m = requireNotNull(Regex("""(\d{1,2})\s+(\p{L}+),?\s+(\d{4})""").find(text)) { "date illisible : $text" }
        val month = frenchMonths.indexOf(m.groupValues[2].lowercase()) + 1
        require(month > 0) { "mois inconnu : ${m.groupValues[2]}" }
        return LocalDate.of(m.groupValues[3].toInt(), month, m.groupValues[1].toInt()).toEpochDay()
    }

    private fun round1(v: Double) = (v * 10).roundToInt() / 10.0
}
