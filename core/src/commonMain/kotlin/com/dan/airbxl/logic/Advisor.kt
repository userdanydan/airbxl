package com.dan.airbxl.logic

import com.dan.airbxl.data.AirValues
import com.dan.airbxl.data.HourForecast
import com.dan.airbxl.data.Pollen
import com.dan.airbxl.data.PollenMeasurements
import com.dan.airbxl.data.Pollutant
import com.dan.airbxl.data.SciensanoTaxon
import com.dan.airbxl.data.Snapshot
import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.tr
import com.dan.airbxl.localDay
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * BLEU   = idéal : quasiment parfait sur TOUS les critères.
 * JAUNE  = acceptable : on peut aérer, mais un critère au moins n'est pas idéal.
 * ROUGE  = à éviter : au moins un critère est franchement mauvais.
 */
enum class Zone { BLUE, YELLOW, RED }

/** Un critère non rempli, et la zone (jaune ou rouge) qu'il impose. [text] est dans la langue des réglages. */
data class Issue(val text: String, val zone: Zone)

/** Conditions intérieures (capteur du téléphone ou saisie manuelle). */
data class Indoor(val temperature: Double, val humidity: Double)

/** Conditions extérieures d'un moment, quelle que soit leur source (mesure actuelle ou prévision) : l'entrée d'[Advisor.evaluate]. */
data class OutdoorConditions(
    val temperature: Double,
    val humidity: Double,
    val precipitation: Double,
    val precipitationProbability: Double,
    val windSpeed: Double,
    val air: AirValues,
    /** Pollen effectif : prévision Copernicus et mesure Sciensano récente lessivée (voir [Advisor.effectivePollen]). */
    val pollen: Pollen?,
    /** BelAQI officiel IRCELINE (interpolation RIO-IFDM) ; sinon calculé à partir de [air]. */
    val officialBelAqi: Int? = null,
    /** Part du pollen mesuré qui reste après une pluie récente (1 = air sec, voir [PollenWashout]). */
    val pollenRemaining: Double = 1.0,
    /** Orage à cette heure (codes OMM 95–99) : risque d'asthme d'orage pour les allergiques. */
    val thunderstorm: Boolean = false,
    /** Âge (jours) du comptage Sciensano récent des espèces cochées ; null si aucun (le pollen vient alors de la prévision). */
    val measuredAgeDays: Int? = null,
    /** Moisissures comptées par Sciensano, déjà lessivées par la pluie (voir [Moulds]). */
    val moulds: SporeContext = SporeContext(),
)

/**
 * Spores de moisissures pour un moment : [spores] = comptage récent × part restante après la pluie ([remaining],
 * par espèce) ; [ageDays] = âge du comptage récent (null s'il n'y en a pas) ; [lastAgeDays] = âge du dernier
 * comptage publié, même ancien.
 */
data class SporeContext(
    val spores: Map<SciensanoTaxon, Double> = emptyMap(),
    val remaining: Map<SciensanoTaxon, Double> = emptyMap(),
    val ageDays: Int? = null,
    val lastAgeDays: Int? = null,
)

/** Le conseil pour un moment : zone, score, raisons, et grandeurs calculées affichées à l'écran. */
data class Advice(
    val zone: Zone,
    /** 0–100, cohérent avec la zone : bleu ≥ 75, jaune 40–74, rouge < 40. */
    val score: Int,
    val belAqi: Int,
    /** Critères non remplis, du plus grave au moins grave. Vide = zone bleue. */
    val issues: List<Issue>,
    /** Points positifs (pour expliquer un créneau bleu). */
    val positives: List<String>,
    /** Humidité relative intérieure attendue une fois l'air extérieur amené à la température intérieure. */
    val indoorHumidityAfter: Double,
    val absoluteHumidityOut: Double,
    val absoluteHumidityIn: Double,
    /** Durée d'aération conseillée si on aère à ce moment-là (minutes). */
    val suggestedMinutes: Int,
    /** Ce que le pollen a pesé dans ce conseil (null : aucune allergie cochée, le pollen n'est pas compté). */
    val pollen: PollenStatus? = null,
    /** Ce que les moisissures ont pesé (null : allergie aux moisissures non cochée). */
    val mould: MouldStatus? = null,
)

/** D'où vient le chiffre de pollen retenu pour un conseil. */
enum class PollenSource {
    /** Comptage Sciensano récent (≤ [Advisor.MAX_MEASUREMENT_AGE_DAYS] jours). */
    MEASURED,
    /** Prévision Copernicus seule (pas de comptage récent pour les espèces cochées). */
    FORECAST,
    /** Ni comptage récent ni prévision : hors saison ou sources indisponibles. */
    NONE,
}

/**
 * Le pollen dans un conseil, pour l'AFFICHER même quand il ne change rien : l'utilisateur allergique doit voir
 * qu'il est pris en compte, à quel niveau, et sur quelle base (mesure de quel jour, prévision ou rien).
 */
data class PollenStatus(
    /** 0 à 3 (clés pollen.level.*), sur les seules espèces cochées. */
    val level: Int,
    /** Index i18n de l'espèce dominante (`pollen.species.*`), null si tout est à 0. */
    val dominantSpecies: Int?,
    val source: PollenSource,
    /** Âge (jours) du comptage Sciensano le plus récent des espèces cochées, si [source] = MEASURED. */
    val measuredAgeDays: Int? = null,
    /**
     * Part du pollen mesuré qui reste après la pluie récente, vent et séchage compris ([PollenWashout]) :
     * 1 = pas d'effet. Seulement avec une mesure (la prévision Copernicus compte déjà la pluie).
     */
    val remaining: Double = 1.0,
)

/** Une heure de prévision avec son conseil (une barre du graphique, un créneau candidat du Planner). */
data class HourAdvice(val hour: HourForecast, val advice: Advice)

/**
 * Critères stricts, fondés sur :
 *  - les références santé et réglementaires sur la pollution (détail seuil par seuil dans [Limit]) ;
 *  - l'indice BelAQI d'IRCELINE ;
 *  - l'humidité intérieure cible 40–60 % (moisissures / acariens au-dessus, inconfort en dessous),
 *    modulée par le profil (gêne, capacité à faire redescendre l'humidité, acariens) ;
 *  - le pollen CAMS, seulement pour les taxons cochés.
 *
 * Le BLEU exige un air « bon » au sens de ces références ; le JAUNE tolère un air moyen ; au-delà, ROUGE.
 */
object Advisor {

    /**
     * Limites (µg/m³) : idéal (bleu) / acceptable (jaune) ; au-delà de « jaune », rouge.
     *
     * Ce sont des CHOIX de l'appli, ancrés sur des références publiques mais pas copiés d'une seule norme :
     *  - bleu PM2.5 10, PM10 20, NO2 20 : valeurs limites annuelles de l'UE pour 2030 (directive 2024/2881),
     *    et bornes de BelAQI « bon » (niveaux ≤ 3 pour PM2.5 et NO2, ≤ 2 pour PM10) ;
     *  - bleu O3 80 : nettement sous la ligne directrice OMS 2021 (100 sur 8 h), entre les niveaux BelAQI 3 et 4 ;
     *  - jaune PM2.5 20, NO2 40 : borne haute du niveau BelAQI 5 (« assez bon ») ; NO2 40 = ancienne valeur
     *    limite annuelle UE (2008/50/CE). Ces deux seuils sont AU-DESSUS des lignes directrices OMS 2021 sur
     *    24 h (PM2.5 15, NO2 25) : le jaune signifie « acceptable pour une aération courte », pas « sans effet » ;
     *  - jaune PM10 40 et O3 120 : borne haute du niveau BelAQI 4 ; PM10 40 reste sous l'OMS 24 h (45),
     *    O3 120 = valeur cible UE sur 8 h.
     * Les références sont des moyennes (an, 24 h, 8 h) ; elles sont appliquées ici à des valeurs HORAIRES :
     * c'est volontairement exigeant (une pointe d'une heure suffit à déclasser l'heure en question), puisque
     * c'est précisément l'air de cette heure-là qui entre dans le logement.
     */
    private class Limit(val blue: Double, val yellow: Double)

    private val limits = mapOf(
        Pollutant.PM25 to Limit(blue = 10.0, yellow = 20.0),
        Pollutant.PM10 to Limit(blue = 20.0, yellow = 40.0),
        Pollutant.NO2 to Limit(blue = 20.0, yellow = 40.0),
        Pollutant.O3 to Limit(blue = 80.0, yellow = 120.0),
    )

    /**
     * Humidité relative après réchauffement. Choix de l'appli, pas une norme unique :
     *  - 60 % / 70 % : la bande historique « un peu humide » / « trop humide » (cible confort 40–60 %,
     *    moisissures favorisées par une humidité haute qui dure — OMS, indoor air quality: dampness and mould, 2009,
     *    qui ne fixe pas de seuil chiffré sûr) ;
     *  - 80 % : on ne bloque plus un pic de 15 minutes quand la personne dit que ça ne la gêne pas,
     *    mais on déconseille encore au-delà, parce qu'elle ne pourra pas toujours rattraper une humidité très haute ;
     *  - 10 points de moins si acariens déclarés : les populations diminuent quand l'humidité intérieure
     *    reste sous environ 50 % (conseil de santé publique courant ; ce n'est pas un comptage d'acariens).
     */
    private const val COMFORT_YELLOW_RH = 60.0
    private const val COMFORT_RED_RH = 70.0
    private const val MOULD_RED_RH = 80.0
    private const val MITE_RH_SHIFT = 10.0
    private const val VERY_DRY_RH = 30.0

    // Seuils BelAQI (bornes hautes des niveaux 1 à 9 ; au-delà = 10), µg/m³, valeurs horaires,
    // repris des "statusIntervals" publiés par l'API IRCELINE.
    private val thresholds = mapOf(
        Pollutant.PM25 to doubleArrayOf(3.5, 7.5, 10.0, 15.0, 20.0, 35.0, 50.0, 60.0, 75.0),
        Pollutant.PM10 to doubleArrayOf(10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 70.0, 80.0, 100.0),
        Pollutant.NO2 to doubleArrayOf(10.0, 15.0, 20.0, 30.0, 40.0, 45.0, 50.0, 60.0, 75.0),
        Pollutant.O3 to doubleArrayOf(25.0, 50.0, 70.0, 120.0, 160.0, 180.0, 240.0, 280.0, 320.0),
    )

    /** Sous-indice BelAQI (1 = excellent … 10 = exécrable) d'un polluant ; null si pas de mesure. */
    fun subIndex(p: Pollutant, value: Double?): Int? {
        if (value == null) return null
        val t = thresholds.getValue(p)
        val i = t.indexOfFirst { value <= it }
        return if (i == -1) 10 else i + 1
    }

    /**
     * Indice BelAQI calculé à partir des concentrations : comme l'indice officiel, c'est le PIRE des
     * sous-indices (l'air vaut ce que vaut son polluant le plus mauvais). Sert quand l'indice officiel
     * de la carte IRCELINE n'est pas disponible (station choisie à la main, prévision). Sans aucune
     * donnée : 5 (moyen), valeur prudente plutôt qu'« excellent » par défaut.
     */
    fun belAqi(air: AirValues): Int = listOfNotNull(
        subIndex(Pollutant.PM25, air.pm25),
        subIndex(Pollutant.PM10, air.pm10),
        subIndex(Pollutant.NO2, air.no2),
        subIndex(Pollutant.O3, air.o3),
    ).maxOrNull() ?: 5

    /** Pression de vapeur saturante (hPa), formule de Magnus. */
    private fun saturationVaporPressure(t: Double) = 6.112 * exp(17.62 * t / (243.12 + t))

    /**
     * Humidité absolue en g/m³ : la quantité réelle d'eau dans l'air. C'est elle qui se conserve quand
     * l'air entre et se réchauffe ; l'humidité RELATIVE (%) change avec la température.
     */
    fun absoluteHumidity(t: Double, rh: Double): Double =
        216.7 * (rh / 100.0 * saturationVaporPressure(t)) / (273.15 + t)

    /**
     * Humidité relative qu'aurait l'air (t, rh) une fois amené à la température tTarget : c'est ce que
     * l'aération apportera dans la pièce. Ex. : 5 °C / 90 % dehors → ~30 % à 21 °C (l'air froid et
     * « humide » assèche un logement chauffé) ; 25 °C / 70 % dehors → ~85 % à 21 °C (risque de moisissures).
     */
    fun relativeHumidityAt(t: Double, rh: Double, tTarget: Double): Double =
        (absoluteHumidity(t, rh) / absoluteHumidity(tTarget, 100.0) * 100.0).coerceIn(0.0, 100.0)

    private fun AirValues.valueOf(p: Pollutant) = when (p) {
        Pollutant.PM25 -> pm25
        Pollutant.PM10 -> pm10
        Pollutant.NO2 -> no2
        Pollutant.O3 -> o3
    }

    /**
     * Le conseil pour un moment donné : chaque critère (air, humidité, température, météo, pollen) peut
     * ajouter une raison jaune ou rouge ; la zone est la pire des raisons, et sans aucune raison c'est
     * bleu. Le score 0–100 affine le classement à l'intérieur d'une zone (utile au Planner).
     *
     * [out] : conditions extérieures ; [indoor] : conditions intérieures (capteur ou saisie) ;
     * [settings] : allergie, température souhaitée, langue. Les textes des raisons sont rédigés dans la
     * langue des réglages : le même conseil part tel quel dans l'appli et dans les notifications du serveur.
     */
    fun evaluate(out: OutdoorConditions, indoor: Indoor, settings: Settings): Advice {
        val t = settings.tr
        fun label(aqi: Int) = t("belaqi.$aqi")
        val issues = mutableListOf<Issue>()
        var thunderstormFlagged = false // un seul avertissement d'asthme d'orage, pollen ou moisissures
        val positives = mutableListOf<String>()
        fun yellow(text: String) { issues += Issue(text, Zone.YELLOW) }
        fun red(text: String) { issues += Issue(text, Zone.RED) }

        // 1. Qualité de l'air : indice global + chaque polluant
        val aqi = out.officialBelAqi ?: belAqi(out.air)
        when {
            aqi > 5 -> red(t(K.ADVICE_BELAQI_TOO_HIGH, aqi, label(aqi)))
            aqi > 3 -> yellow(t(K.ADVICE_BELAQI_NOT_IDEAL, aqi, label(aqi)))
            else -> positives += t(K.ADVICE_BELAQI_GOOD, aqi, label(aqi).lowercase())
        }
        var load = 0.0
        for ((p, limit) in limits) {
            val v = out.air.valueOf(p) ?: continue
            load = maxOf(load, v / limit.blue)
            when {
                v > limit.yellow -> red(t(K.ADVICE_POLLUTANT_TOO_HIGH, p.label, t.int(v.roundToInt()), t.int(limit.yellow.roundToInt())))
                v > limit.blue -> yellow(t(K.ADVICE_POLLUTANT_NOT_IDEAL, p.label, t.int(v.roundToInt()), t.int(limit.blue.roundToInt())))
            }
        }

        // 2. Humidité : ce que l'air extérieur deviendra une fois à la température de la pièce.
        // Le profil dit si ce chiffre bloque l'ouverture ou seulement s'il n'assèche pas un logement humide.
        val ahOut = absoluteHumidity(out.temperature, out.humidity)
        val ahIn = absoluteHumidity(indoor.temperature, indoor.humidity)
        val rhAfter = relativeHumidityAt(out.temperature, out.humidity, indoor.temperature)
        val humidity = humidityEffect(rhAfter, indoor, settings)
        issues += humidity.issues
        positives += humidity.positives

        // 3. Température
        val tOut = out.temperature
        val tIn = indoor.temperature
        val target = settings.targetTemperature
        when {
            tOut > target && tOut > tIn + 3 -> red(t(K.ADVICE_TEMP_HOTTER, t.num(tOut), t.num(tIn)))
            tOut > target + 1 && tOut > tIn -> yellow(t(K.ADVICE_TEMP_SLIGHTLY_HOTTER, t.num(tOut)))
            tOut < -5 -> yellow(t(K.ADVICE_TEMP_VERY_COLD, t.num(tOut)))
            tIn > target + 2 && tOut < tIn - 2 -> positives += t(K.ADVICE_TEMP_COOLS, t.num(tOut))
            else -> Unit
        }

        // 4. Météo
        when {
            out.precipitation > 0.2 || out.precipitationProbability >= 50 ->
                red(t(K.ADVICE_RAIN, t.percent(out.precipitationProbability)))
            out.precipitation > 0 || out.precipitationProbability >= 20 ->
                yellow(t(K.ADVICE_SHOWER, t.percent(out.precipitationProbability)))
        }
        when {
            out.windSpeed > 50 -> red(t(K.ADVICE_WIND_VERY_STRONG, t.int(out.windSpeed.roundToInt())))
            out.windSpeed > 30 -> yellow(t(K.ADVICE_WIND_STRONG, t.int(out.windSpeed.roundToInt())))
        }

        // 5. Pollen : seulement les taxons cochés. Un bouleau élevé ne ferme pas les fenêtres
        // de quelqu'un qui n'a coché que les graminées. Gêne forte = le comportement historique
        // (jaune dès modéré, rouge dès élevé) ; gêne légère = on ne s'arrête qu'un cran plus haut.
        val taxa = settings.effectivePollenTaxa()
        if (taxa.isNotEmpty() && out.pollen != null) {
            val level = pollenLevel(out.pollen, taxa)
            if (level > 0) {
                val text = t(
                    K.ADVICE_POLLEN,
                    t("pollen.level.$level").lowercase(),
                    t("pollen.species.${dominantPollen(out.pollen, taxa)}"),
                )
                val strong = settings.allergyStrength == AllergyStrength.STRONG
                when {
                    level >= 3 || (strong && level >= 2) -> red(text)
                    level >= 2 || strong -> yellow(text)
                }
            }
            // Orage pendant la saison d'une espèce cochée : rouge, même si le comptage est bas. Les grains
            // éclatés par l'eau libèrent des fragments fins, plus allergisants (asthme d'orage).
            if (out.thunderstorm && pollenPeak(out.pollen, taxa) > 0) {
                red(t(K.ADVICE_POLLEN_THUNDERSTORM))
                thunderstormFlagged = true
            }
            // Pluie récente : dire combien de pollen elle a rabattu (seulement si l'effet est net, > 10 %).
            if (out.pollenRemaining < 0.9 && pollenPeak(out.pollen, taxa) > 0) {
                positives += t(K.ADVICE_POLLEN_WASHED, t.percent((1 - out.pollenRemaining) * 100))
            }
        }

        // 6. Moisissures (allergie cochée) : mêmes règles de gêne que le pollen, seuils de [Moulds].
        if (settings.mouldAllergy) {
            val levels = out.moulds.spores.mapValues { (taxon, spores) -> Moulds.level(taxon, spores) ?: 0 }
            val level = levels.values.maxOrNull() ?: 0
            if (level > 0) {
                val dominant = Moulds.SPECIES.indexOf(levels.maxBy { it.value }.key)
                val text = t(K.ADVICE_MOULD, t("pollen.level.$level").lowercase(), t("mould.species.$dominant"))
                val strong = settings.allergyStrength == AllergyStrength.STRONG
                when {
                    level >= 3 || (strong && level >= 2) -> red(text)
                    level >= 2 || strong -> yellow(text)
                }
            }
            // Alternaria fait partie des allergènes de l'asthme d'orage (spores éclatées par l'eau, comme le pollen).
            if (out.thunderstorm && !thunderstormFlagged && (out.moulds.spores[SciensanoTaxon.ALTERNARIA] ?: 0.0) > 0) {
                red(t(K.ADVICE_POLLEN_THUNDERSTORM))
            }
        }

        val zone = when {
            issues.any { it.zone == Zone.RED } -> Zone.RED
            issues.isNotEmpty() -> Zone.YELLOW
            else -> Zone.BLUE
        }
        // Score continu pour départager les heures d'une même zone.
        val raw = 100 - 25 * load - 4 * issues.count { it.zone == Zone.YELLOW } - 12 * issues.count { it.zone == Zone.RED }
        val score = when (zone) {
            Zone.BLUE -> raw.coerceIn(75.0, 100.0)
            Zone.YELLOW -> (raw - 15).coerceIn(40.0, 74.0)
            Zone.RED -> (raw - 50).coerceIn(0.0, 39.0)
        }.roundToInt()

        return Advice(
            zone = zone,
            score = score,
            belAqi = aqi,
            issues = issues.sortedBy { if (it.zone == Zone.RED) 0 else 1 },
            positives = positives,
            indoorHumidityAfter = rhAfter,
            absoluteHumidityOut = ahOut,
            absoluteHumidityIn = ahIn,
            suggestedMinutes = suggestedDuration(zone, tIn, tOut, target),
            pollen = pollenStatus(out, settings.effectivePollenTaxa()),
            mould = if (settings.mouldAllergy) mouldStatus(out.moulds) else null,
        )
    }

    /** Résumé des moisissures pour l'affichage (voir [MouldStatus]). */
    private fun mouldStatus(c: SporeContext): MouldStatus {
        val levels = c.spores.mapValues { (taxon, spores) -> Moulds.level(taxon, spores) ?: 0 }
        val dominant = levels.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key
        return MouldStatus(
            level = levels.values.maxOrNull() ?: 0,
            dominantSpecies = dominant?.let { Moulds.SPECIES.indexOf(it) },
            measuredAgeDays = c.ageDays,
            lastAgeDays = c.lastAgeDays,
            remaining = dominant?.let { c.remaining[it] } ?: (c.remaining.values.minOrNull() ?: 1.0),
        )
    }

    /**
     * Moisissures pour chaque heure de [upcoming] : comptage récent de Sciensano × part restante après la pluie,
     * calculée pour chaque espèce avec l'efficacité de captage de sa taille de spore ([Moulds.washoutEfficiency]).
     */
    private fun sporeContexts(s: Snapshot, upcoming: List<PollenWashout.Hour>): List<SporeContext> {
        val recent = Moulds.recent(s.pollenMeasurements, s.fetchedAtMs)
        val age = Moulds.SPECIES.mapNotNull { taxon ->
            s.pollenMeasurements?.series(taxon)?.takeIf { it.taxon in recent }?.let { (localDay(s.fetchedAtMs) - it.lastDay).toInt() }
        }.minOrNull()?.coerceAtLeast(0)
        val last = Moulds.lastAgeDays(s.pollenMeasurements, s.fetchedAtMs)
        val fractions = recent.keys.associateWith { washoutHours(s, upcoming, Moulds.washoutEfficiency(it)) }
        return upcoming.indices.map { i ->
            val remaining = fractions.mapValues { it.value[i] }
            SporeContext(recent.mapValues { (taxon, v) -> v * remaining.getValue(taxon) }, remaining, age, last)
        }
    }

    /** Résumé du pollen pour l'affichage (voir [PollenStatus]) ; null sans espèce cochée. */
    private fun pollenStatus(out: OutdoorConditions, taxa: Set<PollenTaxon>): PollenStatus? {
        if (taxa.isEmpty()) return null
        val p = out.pollen ?: return PollenStatus(0, null, PollenSource.NONE)
        val source = if (out.measuredAgeDays != null) PollenSource.MEASURED else PollenSource.FORECAST
        return PollenStatus(
            level = pollenLevel(p, taxa),
            dominantSpecies = if (pollenPeak(p, taxa) > 0) dominantPollen(p, taxa) else null,
            source = source,
            measuredAgeDays = out.measuredAgeDays,
            remaining = if (source == PollenSource.MEASURED) out.pollenRemaining else 1.0,
        )
    }

    /**
     * Âge (jours) du comptage Sciensano le plus récent parmi les espèces cochées, s'il compte
     * (≤ [MAX_MEASUREMENT_AGE_DAYS]) ; null sinon.
     */
    fun measuredAgeDays(m: PollenMeasurements?, taxa: Set<PollenTaxon>, atMs: Long): Int? {
        if (m == null) return null
        val today = localDay(atMs)
        return m.series.filter { it.taxon.taxon in taxa }
            .map { (today - it.lastDay).toInt() }
            .filter { it <= MAX_MEASUREMENT_AGE_DAYS }
            .minOrNull()?.coerceAtLeast(0)
    }

    /**
     * Bruxelles Environnement : 2 × 15 min par jour, fenêtres grandes ouvertes,
     * 15 min minimum l'été, maximum l'hiver. Plus l'écart de température est grand,
     * plus le renouvellement est rapide → aération plus courte par temps froid.
     * En zone jaune on raccourcit, en zone rouge on se limite à une aération éclair.
     */
    fun suggestedDuration(zone: Zone, tIn: Double, tOut: Double, target: Double): Int {
        val base = when {
            tIn > target + 2 && tOut < tIn - 2 -> 30 // rafraîchir un logement trop chaud
            tOut < 5 -> 8
            tOut < 12 -> 10
            else -> 15
        }
        return when (zone) {
            Zone.BLUE -> base
            Zone.YELLOW -> minOf(base, 10)
            Zone.RED -> 5
        }
    }

    /**
     * Niveau 0 à 3 des taxons demandés (clés pollen.level.0 à 3).
     * Grains/m³, échelles indicatives distinctes : un arbre « élevé » n'est pas le même chiffre
     * qu'une herbacée. Sans taxon, ou avec un ensemble vide : 0 (le pollen ne dit rien).
     * L'ensemble par défaut est tous les taxons, pour les appelants qui n'ont pas de profil.
     */
    fun pollenLevel(p: Pollen, taxa: Set<PollenTaxon> = PollenTaxon.entries.toSet()): Int {
        val tree = peak(p, taxa.filter { it == PollenTaxon.ALDER || it == PollenTaxon.BIRCH })
        val herb = peak(p, taxa.filter { it == PollenTaxon.GRASS || it == PollenTaxon.MUGWORT || it == PollenTaxon.RAGWEED })
        return maxOf(treeLevel(tree), herbLevel(herb))
    }

    private fun treeLevel(grains: Double) = when { grains >= 400 -> 3; grains >= 100 -> 2; grains >= 20 -> 1; else -> 0 }
    private fun herbLevel(grains: Double) = when { grains >= 150 -> 3; grains >= 50 -> 2; grains >= 10 -> 1; else -> 0 }

    /**
     * Niveau 0 à 3 d'un comptage Sciensano, pour l'affichage : arbres (noisetier, aulne, frêne, bouleau,
     * chêne) sur l'échelle des arbres, herbacées (graminées, armoise) sur celle des herbacées, mêmes seuils
     * que [pollenLevel] ; Alternaria et Cladosporium sur les seuils de [Moulds] ; null pour les basidiospores.
     */
    fun measuredLevel(taxon: SciensanoTaxon, grains: Double): Int? = when (taxon) {
        SciensanoTaxon.HAZEL, SciensanoTaxon.ALDER, SciensanoTaxon.ASH, SciensanoTaxon.BIRCH, SciensanoTaxon.OAK -> treeLevel(grains)
        SciensanoTaxon.GRASS, SciensanoTaxon.MUGWORT -> herbLevel(grains)
        SciensanoTaxon.CLADOSPORIUM, SciensanoTaxon.ALTERNARIA -> Moulds.level(taxon, grains)
        SciensanoTaxon.BASIDIOSPORES -> null // pas une cause d'allergie courante : pas d'échelle ici
    }

    /** Part du pollen mesuré qui reste MAINTENANT après la pluie des dernières heures (1 = air sec). */
    fun pollenRemainingNow(s: Snapshot): Double {
        val w = s.weather
        return washoutHours(s, listOf(PollenWashout.Hour(w.precipitation, w.windSpeed, w.humidity, w.weatherCode))).last()
    }

    /** Plus forte concentration parmi les taxons demandés (grains/m³), 0 si aucun. */
    fun pollenPeak(p: Pollen, taxa: Set<PollenTaxon>): Double = peak(p, taxa)

    private fun peak(p: Pollen, taxa: Collection<PollenTaxon>): Double =
        taxa.maxOfOrNull { grains(p, it) } ?: 0.0

    private fun grains(p: Pollen, taxon: PollenTaxon): Double = when (taxon) {
        PollenTaxon.ALDER -> p.alder
        PollenTaxon.BIRCH -> p.birch
        PollenTaxon.GRASS -> p.grass
        PollenTaxon.MUGWORT -> p.mugwort
        PollenTaxon.RAGWEED -> p.ragweed
    }

    /** Index i18n de l'espèce dominante parmi les taxons cochés (`pollen.species.0` à `4`). */
    private fun dominantPollen(p: Pollen, taxa: Set<PollenTaxon>): Int =
        taxa.maxBy { grains(p, it) }.ordinal

    /**
     * Effet de l'humidité sur le conseil, selon le profil.
     *
     * « Ça me gêne » : la règle historique (jaune au-dessus de 60 %, rouge au-dessus de 70 %).
     * « Ça ne me gêne pas » et la personne peut faire redescendre l'humidité : un pic ne bloque
     * plus, le rouge n'arrive qu'à 80 %. Si elle ne peut pas la faire redescendre, on signale
     * dès 60 % (jaune) mais on ne passe au rouge qu'à 80 %.
     * « Seulement si ça n'assèche pas » : une heure qui assèche un logement déjà humide est un
     * argument pour ouvrir ; une heure qui ne l'assèche pas est jaune. Le rouge moisissure reste.
     * Acariens : tous ces seuils descendent de [MITE_RH_SHIFT].
     * En dessous de [VERY_DRY_RH], l'air entrant est très sec dans tous les profils.
     */
    private fun humidityEffect(rhAfter: Double, indoor: Indoor, settings: Settings): HumidityEffect {
        val t = settings.tr
        val shift = if (settings.dustMites) MITE_RH_SHIFT else 0.0
        val drying = rhAfter < indoor.humidity - 3
        val issues = mutableListOf<Issue>()
        val positives = mutableListOf<String>()
        fun yellow(text: String) { issues += Issue(text, Zone.YELLOW) }
        fun red(text: String) { issues += Issue(text, Zone.RED) }
        val tooHigh = t(K.ADVICE_HUMIDITY_TOO_HIGH_AFTER, t.percent(rhAfter))
        val wouldNotDry = t(K.ADVICE_HUMIDITY_WOULD_NOT_DRY, t.percent(indoor.humidity), t.percent(rhAfter))
        val slightly = t(K.ADVICE_HUMIDITY_SLIGHTLY_HUMID, t.percent(rhAfter))
        val veryDry = t(K.ADVICE_HUMIDITY_VERY_DRY, t.percent(rhAfter))
        val dries = t(K.ADVICE_HUMIDITY_DRIES, t.percent(indoor.humidity), t.percent(rhAfter))
        val ok = t(K.ADVICE_HUMIDITY_OK, t.percent(rhAfter))

        when (settings.humidityBother) {
            HumidityBother.YES -> {
                val yellowAt = COMFORT_YELLOW_RH - shift
                val redAt = COMFORT_RED_RH - shift
                when {
                    rhAfter > redAt -> red(tooHigh)
                    indoor.humidity > yellowAt && !drying -> yellow(wouldNotDry)
                    rhAfter > yellowAt -> yellow(slightly)
                    rhAfter < VERY_DRY_RH -> yellow(veryDry)
                    indoor.humidity > yellowAt -> positives += dries
                    else -> positives += ok
                }
            }
            HumidityBother.NO -> {
                val redAt = MOULD_RED_RH - shift
                val yellowAt = if (settings.canControlHumidity) null else COMFORT_YELLOW_RH - shift
                when {
                    rhAfter > redAt -> red(tooHigh)
                    yellowAt != null && indoor.humidity > yellowAt && !drying -> yellow(wouldNotDry)
                    yellowAt != null && rhAfter > yellowAt -> yellow(slightly)
                    rhAfter < VERY_DRY_RH -> yellow(veryDry)
                    indoor.humidity > COMFORT_YELLOW_RH && drying -> positives += dries
                    else -> positives += ok
                }
            }
            HumidityBother.ONLY_IF_DOES_NOT_DRY -> {
                val humidHome = COMFORT_YELLOW_RH - shift
                val redAt = MOULD_RED_RH - shift
                when {
                    rhAfter > redAt -> red(tooHigh)
                    rhAfter < VERY_DRY_RH -> yellow(veryDry)
                    indoor.humidity > humidHome && !drying -> yellow(wouldNotDry)
                    indoor.humidity > humidHome && drying -> positives += dries
                    rhAfter > COMFORT_YELLOW_RH -> yellow(slightly)
                    else -> positives += ok
                }
            }
        }
        return HumidityEffect(issues, positives)
    }

    private class HumidityEffect(val issues: List<Issue>, val positives: List<String>)

    /**
     * Conseil pour une heure de la PRÉVISION (air prévu par CAMS recalé, météo prévue). [measured] : comptage
     * Sciensano récent (voir [measuredPollen]) ; [remaining] : part qu'en laisse la pluie à cette heure.
     */
    fun forHour(
        h: HourForecast,
        indoor: Indoor,
        settings: Settings,
        measured: Pollen? = null,
        remaining: Double = 1.0,
        measuredAgeDays: Int? = null,
        moulds: SporeContext = SporeContext(),
    ): Advice = evaluate(
        OutdoorConditions(
            temperature = h.temperature,
            humidity = h.humidity,
            precipitation = h.precipitation,
            precipitationProbability = h.precipitationProbability,
            windSpeed = h.windSpeed,
            air = h.air,
            pollen = effectivePollen(h.pollen, measured, remaining),
            pollenRemaining = if (measured != null) remaining else 1.0,
            thunderstorm = PollenWashout.isThunderstorm(h.weatherCode),
            measuredAgeDays = measuredAgeDays,
            moulds = moulds,
        ),
        indoor, settings,
    )

    /**
     * Ancienneté maximale (jours) d'un comptage Sciensano pour qu'il compte dans le conseil. Les lames sont
     * lues les jours ouvrables, avec ~1 jour de retard : le lundi matin, la dernière valeur peut dater du
     * jeudi ou du vendredi. Au-delà de 4 jours, l'espèce n'est plus publiée (fin de saison) : on l'ignore.
     */
    const val MAX_MEASUREMENT_AGE_DAYS = 4

    /**
     * Pollen mesuré par Sciensano à Bruxelles, ramené aux espèces du profil : dernière valeur de chaque espèce
     * si elle date de [MAX_MEASUREMENT_AGE_DAYS] jours au plus, 0 sinon. null sans mesures du tout. L'ambroisie
     * n'est pas comptée chaque jour à Bruxelles : 0 (la prévision Copernicus la couvre).
     */
    fun measuredPollen(m: PollenMeasurements?, atMs: Long): Pollen? {
        if (m == null) return null
        val today = localDay(atMs)
        fun recent(taxon: PollenTaxon): Double = m.series
            .firstOrNull { it.taxon.taxon == taxon && today - it.lastDay <= MAX_MEASUREMENT_AGE_DAYS }
            ?.latest ?: 0.0
        return Pollen(
            alder = recent(PollenTaxon.ALDER),
            birch = recent(PollenTaxon.BIRCH),
            grass = recent(PollenTaxon.GRASS),
            mugwort = recent(PollenTaxon.MUGWORT),
            ragweed = recent(PollenTaxon.RAGWEED),
        )
    }

    /**
     * Pollen retenu pour une heure, espèce par espèce : le plus fort entre la prévision Copernicus et la
     * mesure Sciensano récente multipliée par la part qu'en laisse la pluie ([remaining]).
     *
     * Pourquoi le maximum : chaque source a son angle mort. Copernicus est un modèle à maille d'une dizaine
     * de km qui met 0 dès qu'il ne simule pas une espèce (et ne couvre pas les fins de saison locales) ;
     * Sciensano mesure vraiment à Bruxelles, mais une moyenne d'hier. Pour un allergique, ignorer celle qui
     * voit le pollen serait dangereux.
     * Pourquoi lessiver seulement la mesure : Copernicus calcule déjà le dépôt par la pluie (voir [PollenWashout]).
     */
    fun effectivePollen(forecast: Pollen?, measured: Pollen?, remaining: Double): Pollen? {
        if (measured == null) return forecast
        val m = measured.scaled(remaining)
        if (forecast == null) return m
        return Pollen(
            alder = maxOf(forecast.alder, m.alder),
            birch = maxOf(forecast.birch, m.birch),
            grass = maxOf(forecast.grass, m.grass),
            mugwort = maxOf(forecast.mugwort, m.mugwort),
            ragweed = maxOf(forecast.ragweed, m.ragweed),
        )
    }

    private fun Pollen.scaled(f: Double) = Pollen(alder * f, birch * f, grass * f, mugwort * f, ragweed * f)

    /** Météo des heures écoulées puis de la prévision, au format du modèle de lessivage. */
    private fun washoutHours(
        s: Snapshot,
        upcoming: List<PollenWashout.Hour>,
        efficiency: Double = PollenWashout.COLLECTION_EFFICIENCY,
    ): List<Double> =
        PollenWashout.remainingFractions(
            s.recentHours.map { PollenWashout.Hour(it.precipitation, it.windSpeed, it.humidity, it.weatherCode) } + upcoming,
            efficiency,
        ).drop(s.recentHours.size)

    /**
     * Conseil pour MAINTENANT : mesures réelles plutôt que prévision (air IRCELINE à la position ou à la
     * station choisie, météo actuelle, BelAQI officiel), la probabilité de pluie venant de l'heure en cours.
     */
    fun now(s: Snapshot, indoor: Indoor, settings: Settings): Advice {
        val w = s.weather
        val firstHour = s.hourly.firstOrNull()
        val measured = measuredPollen(s.pollenMeasurements, s.fetchedAtMs)
        val remaining = pollenRemainingNow(s)
        return evaluate(
            OutdoorConditions(
                temperature = w.temperature,
                humidity = w.humidity,
                precipitation = w.precipitation,
                precipitationProbability = firstHour?.precipitationProbability ?: 0.0,
                windSpeed = w.windSpeed,
                air = s.airNow(settings.stationId),
                pollen = effectivePollen(s.pollenNow, measured, remaining),
                officialBelAqi = s.officialBelAqi(settings.stationId),
                pollenRemaining = if (measured != null) remaining else 1.0,
                thunderstorm = PollenWashout.isThunderstorm(w.weatherCode),
                measuredAgeDays = measuredAgeDays(s.pollenMeasurements, settings.effectivePollenTaxa(), s.fetchedAtMs),
                moulds = sporeContexts(s, listOf(PollenWashout.Hour(w.precipitation, w.windSpeed, w.humidity, w.weatherCode))).single(),
            ),
            indoor, settings,
        )
    }

    /**
     * Prévision heure par heure. L'heure en cours utilise les mesures temps réel
     * (comme [now]) pour rester cohérente avec l'écran principal.
     */
    fun forecast(s: Snapshot, indoor: Indoor, settings: Settings): List<HourAdvice> {
        val current = now(s, indoor, settings)
        val measured = measuredPollen(s.pollenMeasurements, s.fetchedAtMs)
        val remaining = washoutHours(s, s.hourly.map { PollenWashout.Hour(it.precipitation, it.windSpeed, it.humidity, it.weatherCode) })
        val age = measuredAgeDays(s.pollenMeasurements, settings.effectivePollenTaxa(), s.fetchedAtMs)
        val moulds = sporeContexts(s, s.hourly.map { PollenWashout.Hour(it.precipitation, it.windSpeed, it.humidity, it.weatherCode) })
        return s.hourly.mapIndexed { i, h ->
            HourAdvice(h, if (i == 0 && h.timeMs <= s.fetchedAtMs) current else forHour(h, indoor, settings, measured, remaining[i], age, moulds[i]))
        }
    }

}
