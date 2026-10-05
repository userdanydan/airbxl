package com.dan.airbxl.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dan.airbxl.AppController
import com.dan.airbxl.localHour
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.HourAdvice
import com.dan.airbxl.logic.Zone
import com.dan.airbxl.nowMs
import kotlin.math.roundToInt

private const val CHART_HOURS = 36

@Composable
fun ForecastScreen(c: AppController) {
    val s = c.snapshot ?: run { Text("Pas encore de données."); return }
    val forecast = c.forecast.take(CHART_HOURS)
    if (forecast.isEmpty()) return
    val planned = c.plan?.sessions?.map { it.startMs }?.toSet() ?: emptySet()
    var selected by remember(forecast.size) {
        mutableIntStateOf(forecast.indexOfFirst { it.hour.timeMs in planned }.takeIf { it >= 0 } ?: 0)
    }

    SectionCard(
        "Qualité d'aération sur $CHART_HOURS h",
        "Touchez une barre pour le détail. Triangle = aération planifiée.",
    ) {
        ScoreChart(forecast, planned, selected) { selected = it }
        // Axe des heures : une étiquette toutes les 3 h
        Row(Modifier.fillMaxWidth()) {
            forecast.forEachIndexed { i, h ->
                Text(
                    if (i % 3 == 0) "${localHour(h.hour.timeMs, s.utcOffsetSeconds)}h" else "",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        Legend()
        ZoneSummary(forecast)
    }

    forecast.getOrNull(selected)?.let { HourDetail(it, s.utcOffsetSeconds, it.hour.timeMs in planned) }
}

@Composable
private fun ScoreChart(
    forecast: List<HourAdvice>,
    planned: Set<Long>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val colors = Zone.entries.associateWith { zoneColor(it) }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurface
    Canvas(
        Modifier.fillMaxWidth().height(190.dp).pointerInput(forecast.size) {
            detectTapGestures { pos ->
                val i = (pos.x / (size.width.toFloat() / forecast.size)).toInt()
                onSelect(i.coerceIn(0, forecast.lastIndex))
            }
        }
    ) {
        val markerSpace = 14.dp.toPx()
        val chartTop = markerSpace
        val chartH = size.height - chartTop
        val slot = size.width / forecast.size
        val gap = 2.dp.toPx()
        val radius = 3.dp.toPx()
        fun y(score: Int) = chartTop + chartH * (1f - score / 100f)

        drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1.dp.toPx())

        forecast.forEachIndexed { i, h ->
            val top = y(h.advice.score.coerceAtLeast(3))
            val left = i * slot + gap / 2
            val w = slot - gap
            val color = colors.getValue(h.advice.zone).copy(alpha = if (i == selected) 1f else 0.8f)
            drawRoundRect(color, Offset(left, top), Size(w, size.height - top), CornerRadius(radius, radius))
            drawRect(color, Offset(left, minOf(top + radius, size.height)), Size(w, maxOf(size.height - top - radius, 0f)))
            if (i == selected) {
                drawRoundRect(
                    ink, Offset(left, top), Size(w, size.height - top), CornerRadius(radius, radius),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
            if (h.hour.timeMs in planned) {
                // Triangle ▼ au-dessus de la barre
                val cx = left + w / 2
                val half = minOf(w / 2 + 2.dp.toPx(), 6.dp.toPx())
                val path = Path().apply {
                    moveTo(cx - half, top - 10.dp.toPx())
                    lineTo(cx + half, top - 10.dp.toPx())
                    lineTo(cx, top - 2.dp.toPx())
                    close()
                }
                drawPath(path, ink)
            }
        }
    }
}

@Composable
private fun Legend() {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Zone.entries.forEach { z ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(zoneColor(z), RoundedCornerShape(2.dp)))
                Text(zoneLabel(z), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZoneSummary(forecast: List<HourAdvice>) {
    val counts = Zone.entries.associateWith { z -> forecast.count { it.advice.zone == z } }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Zone.entries.forEach { z ->
            Text(
                "${zoneLabel(z)} : ${counts.getValue(z)} h",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HourDetail(h: HourAdvice, offset: Int, planned: Boolean) {
    val a = h.advice
    val f = h.hour
    SectionCard(
        "${dayAndTime(f.timeMs, nowMs(), offset)} — ${zoneLabel(a.zone)} (${a.score}/100)",
        if (planned) "Aération planifiée à cette heure (~${a.suggestedMinutes} min)" else null,
    ) {
        Row(Modifier.fillMaxWidth()) {
            Metric("Temp.", "${f.temperature.fmt1()}°", Modifier.weight(1f))
            Metric("Humidité", "${f.humidity.roundToInt()} %", Modifier.weight(1f))
            Metric("Pluie", "${f.precipitationProbability.roundToInt()} %", Modifier.weight(1f))
            Metric("Vent", "${f.windSpeed.roundToInt()}", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth()) {
            Metric("PM2.5", f.air.pm25?.roundToInt()?.toString() ?: "–", Modifier.weight(1f))
            Metric("PM10", f.air.pm10?.roundToInt()?.toString() ?: "–", Modifier.weight(1f))
            Metric("NO2", f.air.no2?.roundToInt()?.toString() ?: "–", Modifier.weight(1f))
            Metric("O3", f.air.o3?.roundToInt()?.toString() ?: "–", Modifier.weight(1f))
        }
        HorizontalDivider()
        AdviceDetails(a)
        Text(
            "${weatherDescription(f.weatherCode)} · BelAQI ${a.belAqi} (${Advisor.belAqiLabels[a.belAqi]}). " +
                "Air prévu : modèle CAMS (Copernicus) recalé sur la mesure IRCELINE à votre position.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
