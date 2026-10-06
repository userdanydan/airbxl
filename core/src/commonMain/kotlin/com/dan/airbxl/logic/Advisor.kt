package com.dan.airbxl.logic

import com.dan.airbxl.data.AirValues
import com.dan.airbxl.data.HourForecast
import com.dan.airbxl.data.Pollen
import com.dan.airbxl.data.Pollutant
import com.dan.airbxl.data.Snapshot
import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.tr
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
    val pollen: Pollen?,
    /** BelAQI officiel IRCELINE (interpolation RIO-IFDM) ; sinon calculé à partir de [air]. */
    val officialBelAqi: Int? = null,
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
)

/** Une heure de prévision avec son conseil (une barre du graphique, un créneau candidat du Planner). */
data class HourAdvice(val hour: HourForecast, val advice: Advice)

/**
 * Critères stricts, fondés sur :
 *  - les lignes directrices OMS 2021 (24 h : PM2.5 15, PM10 45, NO2 25 ; O3 100 sur 8 h) ;
 *  - l'indice BelAQI d'IRCELINE ;
 *  - l'humidité intérieure cible 40–60 % (moisissures / acariens au-dessus, inconfort en dessous).
 *
 * Le BLEU exige des valeurs nettement SOUS les seuils OMS ; le JAUNE tolère jusqu'à ~les seuils OMS ;
 * au-delà, c'est ROUGE.
 */
object Advisor {

    /**
     * Limites (µg/m³) : idéal (bleu) / acceptable (jaune) ; au-delà de « jaune », rouge.
     * Jaune ≈ lignes directrices OMS 2021 (exprimées en moyennes 24 h ou 8 h) ; bleu ≈ la moitié.
     * Elles sont appliquées ici à des valeurs HORAIRES : c'est volontairement exigeant (une pointe
     * d'une heure suffit à déclasser l'heure en question), puisque c'est précisément l'air de cette
     * heure-là qui entre dans le logement.
     */
    private class Limit(val blue: Double, val yellow: Double)

    private val limits = mapOf(
        Pollutant.PM25 to Limit(blue = 10.0, yellow = 20.0),
        Pollutant.PM10 to Limit(blue = 20.0, yellow = 40.0),
        Pollutant.NO2 to Limit(blue = 20.0, yellow = 40.0),
        Pollutant.O3 to Limit(blue = 80.0, yellow = 120.0),
    )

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

        // 2. Humidité : ce que l'air extérieur deviendra une fois à la température de la pièce
        val ahOut = absoluteHumidity(out.temperature, out.humidity)
        val ahIn = absoluteHumidity(indoor.temperature, indoor.humidity)
        val rhAfter = relativeHumidityAt(out.temperature, out.humidity, indoor.temperature)
        when {
            rhAfter > 70 -> red(t(K.ADVICE_HUMIDITY_TOO_HIGH_AFTER, t.percent(rhAfter)))
            indoor.humidity > 60 && rhAfter >= indoor.humidity - 3 ->
                yellow(t(K.ADVICE_HUMIDITY_WOULD_NOT_DRY, t.percent(indoor.humidity), t.percent(rhAfter)))
            rhAfter > 60 -> yellow(t(K.ADVICE_HUMIDITY_SLIGHTLY_HUMID, t.percent(rhAfter)))
            rhAfter < 30 -> yellow(t(K.ADVICE_HUMIDITY_VERY_DRY, t.percent(rhAfter)))
            indoor.humidity > 60 -> positives += t(K.ADVICE_HUMIDITY_DRIES, t.percent(indoor.humidity), t.percent(rhAfter))
            else -> positives += t(K.ADVICE_HUMIDITY_OK, t.percent(rhAfter))
        }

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

        // 5. Pollen (si allergie)
        if (settings.pollenAllergy && out.pollen != null) {
            val level = pollenLevel(out.pollen)
            val text = t(K.ADVICE_POLLEN, t("pollen.level.$level").lowercase(), t("pollen.species.${dominantPollen(out.pollen)}"))
            if (level >= 2) red(text) else if (level == 1) yellow(text)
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
        )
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

    /** Niveau 0 à 3 (libellés : clés pollen.level.0 à 3). */
    fun pollenLevel(p: Pollen): Int {
        // grains/m³ — échelles indicatives (arbres ≠ graminées/herbacées)
        val tree = maxOf(p.alder, p.birch)
        val herb = maxOf(p.grass, p.mugwort, p.ragweed)
        val treeLevel = when { tree >= 400 -> 3; tree >= 100 -> 2; tree >= 20 -> 1; else -> 0 }
        val herbLevel = when { herb >= 150 -> 3; herb >= 50 -> 2; herb >= 10 -> 1; else -> 0 }
        return maxOf(treeLevel, herbLevel)
    }

    /** Index de l'espèce dominante, clés pollen.species.0 à 4 : aulne, bouleau, graminées, armoise, ambroisie. */
    private fun dominantPollen(p: Pollen): Int =
        listOf(p.alder, p.birch, p.grass, p.mugwort, p.ragweed).withIndex().maxBy { it.value }.index

    /** Conseil pour une heure de la PRÉVISION (air prévu par CAMS recalé, météo prévue). */
    fun forHour(h: HourForecast, indoor: Indoor, settings: Settings): Advice = evaluate(
        OutdoorConditions(
            temperature = h.temperature,
            humidity = h.humidity,
            precipitation = h.precipitation,
            precipitationProbability = h.precipitationProbability,
            windSpeed = h.windSpeed,
            air = h.air,
            pollen = h.pollen,
        ),
        indoor, settings,
    )

    /**
     * Conseil pour MAINTENANT : mesures réelles plutôt que prévision (air IRCELINE à la position ou à la
     * station choisie, météo actuelle, BelAQI officiel), la probabilité de pluie venant de l'heure en cours.
     */
    fun now(s: Snapshot, indoor: Indoor, settings: Settings): Advice {
        val w = s.weather
        val firstHour = s.hourly.firstOrNull()
        return evaluate(
            OutdoorConditions(
                temperature = w.temperature,
                humidity = w.humidity,
                precipitation = w.precipitation,
                precipitationProbability = firstHour?.precipitationProbability ?: 0.0,
                windSpeed = w.windSpeed,
                air = s.airNow(settings.stationId),
                pollen = s.pollenNow,
                officialBelAqi = s.officialBelAqi(settings.stationId),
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
        return s.hourly.mapIndexed { i, h ->
            HourAdvice(h, if (i == 0 && h.timeMs <= s.fetchedAtMs) current else forHour(h, indoor, settings))
        }
    }

}
