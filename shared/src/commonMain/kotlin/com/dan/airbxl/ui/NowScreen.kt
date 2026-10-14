package com.dan.airbxl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dan.airbxl.AppController
import com.dan.airbxl.data.LOCATION_NAME
import com.dan.airbxl.data.Pollutant
import com.dan.airbxl.formatTime
import com.dan.airbxl.localDay
import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.Tr
import com.dan.airbxl.logic.Advice
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.MouldStatus
import com.dan.airbxl.logic.PollenSource
import com.dan.airbxl.logic.PollenStatus
import com.dan.airbxl.logic.Zone
import com.dan.airbxl.nowMs
import kotlin.math.roundToInt

/*
 * Écran « Maintenant » et petits composants d'affichage partagés avec les autres écrans
 * (SectionCard, Metric, ZoneDot, AdviceDetails, dayAndTime, countdown, weatherDescription).
 * Aucun calcul métier ici : tout vient de l'AppController (advice, plan, snapshot).
 */

/** Carte de section réutilisée par tous les écrans : titre, sous-titre facultatif (source, explication), contenu. */
@Composable
fun SectionCard(title: String, subtitle: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
}

/** Une valeur avec son libellé au-dessus (« Humidité / 55 % »), alignée en colonnes dans les cartes. */
@Composable
fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
    }
}

/**
 * Écran « Maintenant », de haut en bas par ordre d'importance : la décision (zone + pourquoi + bouton
 * fenêtres), le plan de la journée, puis le détail des données (air, météo, intérieur) pour qui veut
 * comprendre ou vérifier.
 */
@Composable
fun NowScreen(c: AppController) {
    val t = LocalTr.current
    val s = c.snapshot
    val advice = c.advice
    if (s == null || advice == null) {
        Text(if (c.loading) t(K.NOW_LOADING) else t(K.NOW_NO_DATA))
        return
    }
    ZoneCard(c, advice)
    PlanCard(c)
    AirCard(c)
    PollenCard(c)
    WeatherCard(c, advice)
    IndoorCard(c, advice)
}

/** Pastille de couleur d'une zone (toujours à côté d'un texte : la couleur seule ne suffit pas). */
@Composable
fun ZoneDot(zone: Zone, size: Int = 12) {
    Box(Modifier.size(size.dp).background(zoneColor(zone), CircleShape))
}

/** Liste des critères : ce qui empêche l'idéal, ou ce qui est réuni. */
@Composable
fun AdviceDetails(advice: Advice) {
    val t = LocalTr.current
    if (advice.issues.isEmpty()) {
        Text(t(K.ADVICE_ALL_IDEAL), fontWeight = FontWeight.Medium)
        advice.positives.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
    } else {
        Text(
            if (advice.zone == Zone.RED) t(K.ADVICE_WHY_RED) else t(K.ADVICE_WHY_NOT_IDEAL),
            fontWeight = FontWeight.Medium,
        )
        advice.issues.forEach { issue ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                ZoneDot(issue.zone, 8)
                Text(issue.text, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (advice.pollen == null && advice.mould == null) {
        // Aucune allergie cochée : on dit comment les faire compter plutôt que de ne rien montrer.
        Text(t(K.POLLEN_STATUS_NOT_COUNTED), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    advice.pollen?.let { PollenLine(it) }
    advice.mould?.let { MouldLine(it) }
}

/**
 * Ligne « Pollen » de chaque conseil, affichée même quand le pollen ne change rien : l'allergique voit qu'il
 * est pris en compte, à quel niveau (espèces cochées), d'où vient le chiffre (comptage Sciensano et son âge,
 * prévision Copernicus ou rien) et ce que la pluie récente en a rabattu (modèle [com.dan.airbxl.logic.PollenWashout]).
 * Sans aucune allergie cochée, [AdviceDetails] dit comment les activer plutôt que de ne rien montrer.
 */
@Composable
fun PollenLine(status: PollenStatus) {
    val t = LocalTr.current
    val level = t("pollen.level.${status.level}") + (status.dominantSpecies?.let { " (" + t("pollen.species.$it") + ")" } ?: "")
    val source = when (status.source) {
        PollenSource.MEASURED -> t(K.POLLEN_STATUS_MEASURED, pollenAge((status.measuredAgeDays ?: 0).toLong(), t))
        PollenSource.FORECAST -> t(K.POLLEN_STATUS_FORECAST)
        PollenSource.NONE -> t(K.POLLEN_STATUS_NONE)
    }
    val washout = if (status.remaining < 0.9) t(K.POLLEN_STATUS_WASHOUT, t.percent((1 - status.remaining) * 100)) else null
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(levelColor(status.level), CircleShape))
        Text(
            listOfNotNull(t(K.POLLEN_STATUS_TITLE, level), source, washout).joinToString(" · "),
            Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/**
 * Ligne « Moisissures » (allergie cochée) : niveau d'Alternaria et de Cladosporium comptés par Sciensano, âge du
 * comptage, part rabattue par la pluie. Sans comptage récent, dit de quand date le dernier (ou qu'il n'y en a pas).
 */
@Composable
fun MouldLine(status: MouldStatus) {
    val t = LocalTr.current
    val age = status.measuredAgeDays
    val parts = if (age != null) {
        listOfNotNull(
            t(K.MOULD_STATUS_TITLE, t("pollen.level.${status.level}") + (status.dominantSpecies?.let { " (" + t("mould.species.$it") + ")" } ?: "")),
            t(K.POLLEN_STATUS_MEASURED, pollenAge(age.toLong(), t)),
            if (status.remaining < 0.9) t(K.POLLEN_STATUS_WASHOUT, t.percent((1 - status.remaining) * 100)) else null,
        )
    } else {
        listOf(t(K.MOULD_STATUS_TITLE, status.lastAgeDays?.let { t(K.MOULD_STATUS_STALE, pollenAge(it.toLong(), t)) } ?: t(K.MOULD_STATUS_NONE)))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(if (status.measuredAgeDays != null) levelColor(status.level) else MaterialTheme.colorScheme.outlineVariant, CircleShape))
        Text(parts.joinToString(" · "), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

/** La carte principale : zone actuelle en grand, score 0–100, raisons et bouton fenêtres, sur fond teinté de la zone. */
@Composable
private fun ZoneCard(c: AppController, advice: Advice) {
    val t = LocalTr.current
    val color = zoneColor(advice.zone)
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.12f)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(t(K.TAB_NOW), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                ZoneDot(advice.zone, 14)
                Text(
                    zoneHeadline(advice.zone, t),
                    Modifier.padding(start = 10.dp).weight(1f),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text("${advice.score}", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text("/100", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LinearProgressIndicator(
                progress = { advice.score / 100f },
                modifier = Modifier.fillMaxWidth(),
                color = color,
                trackColor = color.copy(alpha = 0.2f),
            )
            AdviceDetails(advice)
            WindowStateRow(c, advice)
        }
    }
}

/**
 * Fenêtres fermées : bouton « J'ouvre les fenêtres (~N min) » avec la durée conseillée pour ce moment.
 * Ouvertes : depuis quand, heure du rappel de fermeture, et bouton « J'ai fermé ». Déclarer l'ouverture
 * active la surveillance (alerte si l'air passe au rouge) et décale le plan suivant de ~12 h.
 */
@Composable
private fun WindowStateRow(c: AppController, advice: Advice) {
    val t = LocalTr.current
    val openSince = c.alertState.windowsOpenSinceMs
    if (openSince == null) {
        Button(onClick = { c.markWindowsOpened(advice.suggestedMinutes) }) {
            Text(t(K.WINDOWS_OPEN_BUTTON, advice.suggestedMinutes))
        }
    } else {
        val minutes = ((nowMs() - openSince) / 60_000).toInt()
        Text(
            t(K.WINDOWS_OPEN_SINCE, formatTime(openSince, t), minutes) +
                (c.alertState.plannedCloseAtMs?.let { " · " + t(K.WINDOWS_REMINDER_AT, formatTime(it, t)) } ?: ""),
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(
            onClick = c::markWindowsClosed,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
        ) { Text(t(K.WINDOWS_CLOSED_BUTTON)) }
    }
}

/** « Aujourd'hui 14h00 », « Morgen 7:00 »… (clés day.*). */
fun dayAndTime(ms: Long, nowMs: Long, t: Tr): String {
    val key = when (localDay(ms) - localDay(nowMs)) {
        0L -> K.DAY_TODAY
        1L -> K.DAY_TOMORROW
        else -> K.DAY_AFTER_TOMORROW
    }
    return t(key, formatTime(ms, t))
}

/** « dans 45 min », « over 2 u 05 »… (clés countdown.*). */
fun countdown(ms: Long, nowMs: Long, t: Tr): String {
    val min = ((ms - nowMs) / 60_000).toInt()
    return when {
        min <= 0 -> t(K.COUNTDOWN_NOW)
        min < 60 -> t(K.COUNTDOWN_MINUTES, min)
        else -> t(K.COUNTDOWN_HOURS, min / 60, (min % 60).toString().padStart(2, '0'))
    }
}

/** Carte « Plan d'aération » : les 1 ou 2 aérations prévues (jour, heure, durée, zone, compte à rebours) et l'explication du choix. */
@Composable
private fun PlanCard(c: AppController) {
    val s = c.snapshot ?: return
    val plan = c.plan ?: return
    val t = LocalTr.current
    val now = nowMs()
    SectionCard(t(K.PLAN_TITLE), t(K.PLAN_SUBTITLE)) {
        plan.sessions.forEach { session ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                ZoneDot(session.zone, 12)
                Column(Modifier.padding(start = 10.dp).weight(1f)) {
                    Text(
                        "${dayAndTime(session.startMs, now, t)} · ~${session.minutes} min",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        zoneLabel(session.zone, t) + (session.slot.advice.issues.firstOrNull()?.let { " — ${it.text}" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(countdown(session.startMs, now, t), style = MaterialTheme.typography.labelLarge)
            }
        }
        plan.notes.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

/**
 * Carte « Qualité de l'air » : source utilisée (carte interpolée, station choisie ou stations proches),
 * heure de la mesure, BelAQI avec sa couleur officielle, et les 4 polluants. Un astérisque signale une
 * valeur venant du modèle CAMS faute de mesure récente.
 */
@Composable
private fun AirCard(c: AppController) {
    val s = c.snapshot ?: return
    val t = LocalTr.current
    val station = c.settings.stationId
    val measured = s.measuredAir(station)
    val air = s.airNow(station)
    val aqi = s.officialBelAqi(station) ?: Advisor.belAqi(air)
    val stationLabel = when {
        station != null -> s.stations.firstOrNull { it.stationId == station }?.stationLabel ?: t(K.AIR_SOURCE_STATION_CHOSEN)
        s.usesInterpolation(station) -> t(K.AIR_SOURCE_INTERPOLATED)
        else -> t(K.AIR_SOURCE_STATIONS, s.stations.size, LOCATION_NAME)
    }
    val ts = s.measured.values.mapNotNull { it.timestampFor(station) }.maxOrNull()
    SectionCard(
        t(K.AIR_TITLE),
        t(K.AIR_SOURCE, stationLabel) + (ts?.let { " · " + t(K.AIR_MEASURED_AT, formatTime(it, t)) } ?: ""),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.background(belAqiColor(aqi), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("BelAQI $aqi", color = belAqiTextColor(aqi), fontWeight = FontWeight.Bold)
            }
            Text(t("belaqi.$aqi"), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
        }
        Row(Modifier.fillMaxWidth()) {
            PollutantMetric(Pollutant.PM25, air.pm25, measured.pm25 != null, Modifier.weight(1f))
            PollutantMetric(Pollutant.PM10, air.pm10, measured.pm10 != null, Modifier.weight(1f))
            PollutantMetric(Pollutant.NO2, air.no2, measured.no2 != null, Modifier.weight(1f))
            PollutantMetric(Pollutant.O3, air.o3, measured.o3 != null, Modifier.weight(1f))
        }
        Text(
            t(K.AIR_UNITS_NOTE),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val taxa = c.settings.effectivePollenTaxa()
        if (taxa.isNotEmpty()) {
            s.pollenNow?.let { p ->
                val level = Advisor.pollenLevel(p, taxa)
                Text(t(K.AIR_POLLEN, t("pollen.level.$level"), t.int(Advisor.pollenPeak(p, taxa).roundToInt())))
            }
        }
    }
}

/** Un polluant : pastille de son sous-indice BelAQI, nom, valeur en µg/m³ (avec * si valeur du modèle). */
@Composable
private fun PollutantMetric(p: Pollutant, value: Double?, measured: Boolean, modifier: Modifier) {
    val idx = Advisor.subIndex(p, value)
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (idx != null) Box(Modifier.size(8.dp).background(belAqiColor(idx), CircleShape))
            Text(
                p.label,
                Modifier.padding(start = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            (value?.let { LocalTr.current.int(it.roundToInt()) } ?: "–") + if (measured) "" else "*",
            style = MaterialTheme.typography.titleLarge,
        )
    }
}

/** Carte « Météo extérieure » (Open-Meteo) : les grandeurs qui entrent dans le conseil, plus le ciel en clair. */
@Composable
private fun WeatherCard(c: AppController, advice: Advice) {
    val s = c.snapshot ?: return
    val w = s.weather
    val t = LocalTr.current
    SectionCard(t(K.WEATHER_TITLE), t(K.WEATHER_SUBTITLE, formatTime(w.timeMs, t))) {
        Row(Modifier.fillMaxWidth()) {
            Metric(t(K.METRIC_TEMPERATURE), "${t.num(w.temperature)}°", Modifier.weight(1f))
            Metric(t(K.METRIC_HUMIDITY), t.percent(w.humidity), Modifier.weight(1f))
            Metric(t(K.METRIC_DEW_POINT), "${t.num(w.dewPoint)}°", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth()) {
            Metric(t(K.METRIC_FEELS_LIKE), "${t.num(w.apparentTemperature)}°", Modifier.weight(1f))
            Metric(t(K.METRIC_WIND), "${t.int(w.windSpeed.roundToInt())} km/h", Modifier.weight(1f))
            Metric(t(K.METRIC_ABS_HUMIDITY), "${t.num(advice.absoluteHumidityOut)} g/m³", Modifier.weight(1f))
        }
        Text(
            weatherDescription(w.weatherCode, t) + if (w.precipitation > 0) " · ${t.num(w.precipitation)} mm" else "",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/**
 * Carte « Intérieur » : valeurs utilisées (capteurs ou saisie) et humidité attendue après aération.
 * Compare les humidités ABSOLUES pour dire si aérer va assécher ou humidifier le logement.
 */
@Composable
private fun IndoorCard(c: AppController, advice: Advice) {
    val t = LocalTr.current
    val sensorIndoor = c.sensorIndoor
    val source = when {
        c.settings.useDeviceSensors && sensorIndoor != null -> t(K.INDOOR_SOURCE_SENSORS)
        else -> t(K.INDOOR_SOURCE_MANUAL)
    }
    SectionCard(t(K.INDOOR_TITLE), t(K.INDOOR_SOURCE, source)) {
        Row(Modifier.fillMaxWidth()) {
            Metric(t(K.METRIC_TEMPERATURE), "${t.num(c.indoor.temperature)}°", Modifier.weight(1f))
            Metric(t(K.METRIC_HUMIDITY), t.percent(c.indoor.humidity), Modifier.weight(1f))
            Metric(t(K.METRIC_AFTER_AIRING), t.percent(advice.indoorHumidityAfter), Modifier.weight(1f))
        }
        Text(
            t(K.INDOOR_ABS_HUMIDITY, t.num(advice.absoluteHumidityIn), t.num(advice.absoluteHumidityOut)) + " " +
                if (advice.absoluteHumidityOut < advice.absoluteHumidityIn) t(K.INDOOR_AIRING_DRIES)
                else t(K.INDOOR_AIRING_ADDS),
            style = MaterialTheme.typography.bodySmall,
        )
        c.sensor.pressure?.let {
            Text(t(K.INDOOR_BAROMETER, t.int(it.roundToInt())), style = MaterialTheme.typography.bodySmall)
        }
        if (sensorIndoor == null) {
            Text(
                t(K.INDOOR_NO_SENSOR),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Codes météo WMO d'Open-Meteo → description (clés weather.*). */
fun weatherDescription(code: Int, t: Tr): String = when (code) {
    0 -> t(K.WEATHER_CLEAR)
    1, 2 -> t(K.WEATHER_PARTLY_CLOUDY)
    3 -> t(K.WEATHER_OVERCAST)
    45, 48 -> t(K.WEATHER_FOG)
    in 51..57 -> t(K.WEATHER_DRIZZLE)
    in 61..67 -> t(K.WEATHER_RAIN)
    in 71..77 -> t(K.WEATHER_SNOW)
    in 80..82 -> t(K.WEATHER_SHOWERS)
    85, 86 -> t(K.WEATHER_SNOW_SHOWERS)
    in 95..99 -> t(K.WEATHER_THUNDERSTORM)
    else -> "—"
}
