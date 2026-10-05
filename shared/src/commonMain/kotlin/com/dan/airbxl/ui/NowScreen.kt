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
import com.dan.airbxl.logic.Advice
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.Zone
import com.dan.airbxl.nowMs
import kotlin.math.roundToInt

fun Double.fmt1(): String = ((this * 10).roundToInt() / 10.0).toString()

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

@Composable
fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun NowScreen(c: AppController) {
    val s = c.snapshot
    val advice = c.advice
    if (s == null || advice == null) {
        Text(if (c.loading) "Chargement des données…" else "Pas encore de données.")
        return
    }
    ZoneCard(c, advice)
    PlanCard(c)
    AirCard(c)
    WeatherCard(c, advice)
    IndoorCard(c, advice)
}

@Composable
fun ZoneDot(zone: Zone, size: Int = 12) {
    Box(Modifier.size(size.dp).background(zoneColor(zone), CircleShape))
}

/** Liste des critères : ce qui empêche l'idéal, ou ce qui est réuni. */
@Composable
fun AdviceDetails(advice: Advice) {
    if (advice.issues.isEmpty()) {
        Text("Tous les critères de l'idéal sont réunis :", fontWeight = FontWeight.Medium)
        advice.positives.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
    } else {
        Text(
            if (advice.zone == Zone.RED) "Pourquoi c'est à éviter :" else "Ce qui empêche l'idéal :",
            fontWeight = FontWeight.Medium,
        )
        advice.issues.forEach { issue ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                ZoneDot(issue.zone, 8)
                Text(issue.text, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun ZoneCard(c: AppController, advice: Advice) {
    val color = zoneColor(advice.zone)
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.12f)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Maintenant", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                ZoneDot(advice.zone, 14)
                Text(
                    zoneHeadline(advice.zone),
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

@Composable
private fun WindowStateRow(c: AppController, advice: Advice) {
    val openSince = c.alertState.windowsOpenSinceMs
    val offset = c.snapshot?.utcOffsetSeconds ?: 0
    if (openSince == null) {
        Button(onClick = { c.markWindowsOpened(advice.suggestedMinutes) }) {
            Text("J'ouvre les fenêtres (~${advice.suggestedMinutes} min)")
        }
    } else {
        val minutes = ((nowMs() - openSince) / 60_000).toInt()
        Text(
            "Fenêtres ouvertes depuis ${formatTime(openSince, offset)} ($minutes min)" +
                (c.alertState.plannedCloseAtMs?.let { " · rappel de fermeture à ${formatTime(it, offset)}" } ?: ""),
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(
            onClick = c::markWindowsClosed,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
        ) { Text("J'ai fermé les fenêtres") }
    }
}

/** "Aujourd'hui 14h00", "Demain 7h00"… */
fun dayAndTime(ms: Long, nowMs: Long, offset: Int): String {
    fun day(t: Long) = (t / 1000 + offset).floorDiv(86_400L)
    val prefix = when (day(ms) - day(nowMs)) {
        0L -> "Aujourd'hui"
        1L -> "Demain"
        else -> "Après-demain"
    }
    return "$prefix ${formatTime(ms, offset)}"
}

fun countdown(ms: Long, nowMs: Long): String {
    val min = ((ms - nowMs) / 60_000).toInt()
    return when {
        min <= 0 -> "maintenant"
        min < 60 -> "dans $min min"
        else -> "dans ${min / 60} h ${(min % 60).toString().padStart(2, '0')}"
    }
}

@Composable
private fun PlanCard(c: AppController) {
    val s = c.snapshot ?: return
    val plan = c.plan ?: return
    val now = nowMs()
    SectionCard("Plan d'aération", "Objectif : 2 aérations par jour, à environ 12 h d'intervalle") {
        plan.sessions.forEach { session ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                ZoneDot(session.zone, 12)
                Column(Modifier.padding(start = 10.dp).weight(1f)) {
                    Text(
                        "${dayAndTime(session.startMs, now, s.utcOffsetSeconds)} · ~${session.minutes} min",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        zoneLabel(session.zone) + (session.slot.advice.issues.firstOrNull()?.let { " — ${it.text}" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(countdown(session.startMs, now), style = MaterialTheme.typography.labelLarge)
            }
        }
        plan.notes.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun AirCard(c: AppController) {
    val s = c.snapshot ?: return
    val station = c.settings.stationId
    val measured = s.measuredAir(station)
    val air = s.airNow(station)
    val aqi = s.officialBelAqi(station) ?: Advisor.belAqi(air)
    val stationLabel = when {
        station != null -> s.stations.firstOrNull { it.stationId == station }?.stationLabel ?: "station choisie"
        s.usesInterpolation(station) -> "carte RIO-IFDM interpolée à votre position (comme BelAir)"
        else -> "${s.stations.size} stations proches de $LOCATION_NAME (pondérées par distance)"
    }
    val ts = s.measured.values.mapNotNull { it.timestampFor(station) }.maxOrNull()
    SectionCard(
        "Qualité de l'air",
        "IRCELINE, $stationLabel" + (ts?.let { " · mesure de ${formatTime(it, s.utcOffsetSeconds)}" } ?: ""),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.background(belAqiColor(aqi), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("BelAQI $aqi", color = belAqiTextColor(aqi), fontWeight = FontWeight.Bold)
            }
            Text(Advisor.belAqiLabels[aqi], Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
        }
        Row(Modifier.fillMaxWidth()) {
            PollutantMetric(Pollutant.PM25, air.pm25, measured.pm25 != null, Modifier.weight(1f))
            PollutantMetric(Pollutant.PM10, air.pm10, measured.pm10 != null, Modifier.weight(1f))
            PollutantMetric(Pollutant.NO2, air.no2, measured.no2 != null, Modifier.weight(1f))
            PollutantMetric(Pollutant.O3, air.o3, measured.o3 != null, Modifier.weight(1f))
        }
        Text(
            "µg/m³ · * = modèle CAMS (pas de mesure IRCELINE récente)",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (c.settings.pollenAllergy) {
            s.pollenNow?.let { p ->
                val level = Advisor.pollenLevel(p)
                Text("Pollen : ${Advisor.pollenLabels[level]} (max ${p.max.roundToInt()} grains/m³)")
            }
        }
    }
}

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
            (value?.roundToInt()?.toString() ?: "–") + if (measured) "" else "*",
            style = MaterialTheme.typography.titleLarge,
        )
    }
}

@Composable
private fun WeatherCard(c: AppController, advice: Advice) {
    val s = c.snapshot ?: return
    val w = s.weather
    SectionCard("Météo extérieure", "Open-Meteo, mise à jour ${formatTime(w.timeMs, s.utcOffsetSeconds)} (pas de 15 min)") {
        Row(Modifier.fillMaxWidth()) {
            Metric("Température", "${w.temperature.fmt1()}°", Modifier.weight(1f))
            Metric("Humidité", "${w.humidity.roundToInt()} %", Modifier.weight(1f))
            Metric("Point de rosée", "${w.dewPoint.fmt1()}°", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth()) {
            Metric("Ressenti", "${w.apparentTemperature.fmt1()}°", Modifier.weight(1f))
            Metric("Vent", "${w.windSpeed.roundToInt()} km/h", Modifier.weight(1f))
            Metric("Hum. absolue", "${advice.absoluteHumidityOut.fmt1()} g/m³", Modifier.weight(1f))
        }
        Text(
            weatherDescription(w.weatherCode) + if (w.precipitation > 0) " · ${w.precipitation.fmt1()} mm" else "",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun IndoorCard(c: AppController, advice: Advice) {
    val sensorIndoor = c.sensorIndoor
    val source = when {
        c.settings.useDeviceSensors && sensorIndoor != null -> "capteurs du téléphone"
        else -> "valeurs saisies dans Réglages"
    }
    SectionCard("Intérieur", "Source : $source") {
        Row(Modifier.fillMaxWidth()) {
            Metric("Température", "${c.indoor.temperature.fmt1()}°", Modifier.weight(1f))
            Metric("Humidité", "${c.indoor.humidity.roundToInt()} %", Modifier.weight(1f))
            Metric("Après aération", "${advice.indoorHumidityAfter.roundToInt()} %", Modifier.weight(1f))
        }
        Text(
            "Humidité absolue : dedans ${advice.absoluteHumidityIn.fmt1()} g/m³, dehors ${advice.absoluteHumidityOut.fmt1()} g/m³. " +
                if (advice.absoluteHumidityOut < advice.absoluteHumidityIn) "Aérer fait baisser l'humidité intérieure."
                else "Aérer fait entrer de l'humidité.",
            style = MaterialTheme.typography.bodySmall,
        )
        c.sensor.pressure?.let {
            Text("Baromètre du téléphone : ${it.roundToInt()} hPa", style = MaterialTheme.typography.bodySmall)
        }
        if (sensorIndoor == null) {
            Text(
                "Aucun capteur d'humidité/température ambiante détecté sur cet appareil : " +
                    "réglez vos valeurs (hygromètre) dans l'onglet Réglages.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

fun weatherDescription(code: Int): String = when (code) {
    0 -> "Ciel dégagé"
    1, 2 -> "Partiellement nuageux"
    3 -> "Couvert"
    45, 48 -> "Brouillard"
    in 51..57 -> "Bruine"
    in 61..67 -> "Pluie"
    in 71..77 -> "Neige"
    in 80..82 -> "Averses"
    85, 86 -> "Averses de neige"
    in 95..99 -> "Orage"
    else -> "—"
}
