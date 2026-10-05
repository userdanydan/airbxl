package com.dan.airbxl.logic

import com.dan.airbxl.data.AirValues
import com.dan.airbxl.data.HourForecast
import com.dan.airbxl.data.Pollen
import com.dan.airbxl.data.Pollutant
import com.dan.airbxl.data.Snapshot
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * BLEU   = idéal : quasiment parfait sur TOUS les critères.
 * JAUNE  = acceptable : on peut aérer, mais un critère au moins n'est pas idéal.
 * ROUGE  = à éviter : au moins un critère est franchement mauvais.
 */
enum class Zone { BLUE, YELLOW, RED }

/** Un critère non rempli, et la zone (jaune ou rouge) qu'il impose. */
data class Issue(val text: String, val zone: Zone)

/** Conditions intérieures (capteur du téléphone ou saisie manuelle). */
data class Indoor(val temperature: Double, val humidity: Double)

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

    /** Limites (µg/m³) : idéal (bleu) / acceptable (jaune). */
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

    val belAqiLabels = listOf(
        "", "Excellent", "Très bon", "Bon", "Assez bon", "Moyen",
        "Médiocre", "Très médiocre", "Mauvais", "Très mauvais", "Exécrable",
    )

    fun subIndex(p: Pollutant, value: Double?): Int? {
        if (value == null) return null
        val t = thresholds.getValue(p)
        val i = t.indexOfFirst { value <= it }
        return if (i == -1) 10 else i + 1
    }

    fun belAqi(air: AirValues): Int = listOfNotNull(
        subIndex(Pollutant.PM25, air.pm25),
        subIndex(Pollutant.PM10, air.pm10),
        subIndex(Pollutant.NO2, air.no2),
        subIndex(Pollutant.O3, air.o3),
    ).maxOrNull() ?: 5

    /** Pression de vapeur saturante (hPa), formule de Magnus. */
    private fun saturationVaporPressure(t: Double) = 6.112 * exp(17.62 * t / (243.12 + t))

    /** Humidité absolue en g/m³. */
    fun absoluteHumidity(t: Double, rh: Double): Double =
        216.7 * (rh / 100.0 * saturationVaporPressure(t)) / (273.15 + t)

    /** HR qu'aurait l'air (t, rh) une fois amené à la température tTarget. */
    fun relativeHumidityAt(t: Double, rh: Double, tTarget: Double): Double =
        (absoluteHumidity(t, rh) / absoluteHumidity(tTarget, 100.0) * 100.0).coerceIn(0.0, 100.0)

    private fun AirValues.valueOf(p: Pollutant) = when (p) {
        Pollutant.PM25 -> pm25
        Pollutant.PM10 -> pm10
        Pollutant.NO2 -> no2
        Pollutant.O3 -> o3
    }

    fun evaluate(out: OutdoorConditions, indoor: Indoor, settings: Settings): Advice {
        val issues = mutableListOf<Issue>()
        val positives = mutableListOf<String>()
        fun yellow(text: String) { issues += Issue(text, Zone.YELLOW) }
        fun red(text: String) { issues += Issue(text, Zone.RED) }

        // 1. Qualité de l'air : indice global + chaque polluant
        val aqi = out.officialBelAqi ?: belAqi(out.air)
        when {
            aqi > 5 -> red("Indice BelAQI $aqi (${belAqiLabels[aqi]})")
            aqi > 3 -> yellow("Indice BelAQI $aqi (${belAqiLabels[aqi]}) — idéal : 3 ou moins")
            else -> positives += "Air ${belAqiLabels[aqi].lowercase()} (BelAQI $aqi)"
        }
        var load = 0.0
        for ((p, limit) in limits) {
            val v = out.air.valueOf(p) ?: continue
            load = maxOf(load, v / limit.blue)
            when {
                v > limit.yellow -> red("${p.label} ${v.roundToInt()} µg/m³ (max acceptable ${limit.yellow.roundToInt()})")
                v > limit.blue -> yellow("${p.label} ${v.roundToInt()} µg/m³ (idéal ≤ ${limit.blue.roundToInt()})")
            }
        }

        // 2. Humidité : ce que l'air extérieur deviendra une fois à la température de la pièce
        val ahOut = absoluteHumidity(out.temperature, out.humidity)
        val ahIn = absoluteHumidity(indoor.temperature, indoor.humidity)
        val rhAfter = relativeHumidityAt(out.temperature, out.humidity, indoor.temperature)
        when {
            rhAfter > 70 -> red("L'air entrant ferait monter l'humidité intérieure à ~${rhAfter.roundToInt()} %")
            indoor.humidity > 60 && rhAfter >= indoor.humidity - 3 ->
                yellow("N'assècherait pas l'intérieur humide (${indoor.humidity.roundToInt()} % → ~${rhAfter.roundToInt()} %)")
            rhAfter > 60 -> yellow("Air entrant un peu humide (~${rhAfter.roundToInt()} % une fois réchauffé)")
            rhAfter < 30 -> yellow("Air entrant très sec (~${rhAfter.roundToInt()} % une fois réchauffé)")
            indoor.humidity > 60 -> positives += "Assèche l'intérieur humide (${indoor.humidity.roundToInt()} % → ~${rhAfter.roundToInt()} %)"
            else -> positives += "Humidité après aération ~${rhAfter.roundToInt()} % (cible 40–60 %)"
        }

        // 3. Température
        val tOut = out.temperature
        val tIn = indoor.temperature
        val target = settings.targetTemperature
        when {
            tOut > target && tOut > tIn + 3 -> red("Plus chaud dehors (${fmt(tOut)}°) que dedans (${fmt(tIn)}°)")
            tOut > target + 1 && tOut > tIn -> yellow("Un peu plus chaud dehors (${fmt(tOut)}°) que dedans")
            tOut < -5 -> yellow("Très froid (${fmt(tOut)}°) : aération éclair uniquement")
            tIn > target + 2 && tOut < tIn - 2 -> positives += "Rafraîchit le logement (${fmt(tOut)}° dehors)"
            else -> Unit
        }

        // 4. Météo
        when {
            out.precipitation > 0.2 || out.precipitationProbability >= 50 ->
                red("Pluie (${out.precipitationProbability.roundToInt()} % de risque)")
            out.precipitation > 0 || out.precipitationProbability >= 20 ->
                yellow("Risque d'averse (${out.precipitationProbability.roundToInt()} %)")
        }
        when {
            out.windSpeed > 50 -> red("Vent très fort (${out.windSpeed.roundToInt()} km/h)")
            out.windSpeed > 30 -> yellow("Vent soutenu (${out.windSpeed.roundToInt()} km/h)")
        }

        // 5. Pollen (si allergie)
        if (settings.pollenAllergy && out.pollen != null) {
            val level = pollenLevel(out.pollen)
            val text = "Pollen ${pollenLabels[level].lowercase()} (${dominantPollen(out.pollen)})"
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

    val pollenLabels = listOf("Faible", "Modéré", "Élevé", "Très élevé")

    fun pollenLevel(p: Pollen): Int {
        // grains/m³ — échelles indicatives (arbres ≠ graminées/herbacées)
        val tree = maxOf(p.alder, p.birch)
        val herb = maxOf(p.grass, p.mugwort, p.ragweed)
        val treeLevel = when { tree >= 400 -> 3; tree >= 100 -> 2; tree >= 20 -> 1; else -> 0 }
        val herbLevel = when { herb >= 150 -> 3; herb >= 50 -> 2; herb >= 10 -> 1; else -> 0 }
        return maxOf(treeLevel, herbLevel)
    }

    private fun dominantPollen(p: Pollen): String = listOf(
        "aulne" to p.alder, "bouleau" to p.birch, "graminées" to p.grass,
        "armoise" to p.mugwort, "ambroisie" to p.ragweed,
    ).maxBy { it.second }.first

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

    private fun fmt(d: Double) = ((d * 10).roundToInt() / 10.0).toString()
}
