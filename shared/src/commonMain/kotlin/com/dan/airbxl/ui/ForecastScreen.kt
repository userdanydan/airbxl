package com.dan.airbxl.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import com.dan.airbxl.i18n.K
import com.dan.airbxl.localHour
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.HourAdvice
import com.dan.airbxl.logic.Zone
import com.dan.airbxl.nowMs
import kotlin.math.roundToInt

/*
 * Écran « Prévisions » : la qualité d'aération heure par heure sur 36 h, pour voir d'un coup d'œil
 * les bons et les mauvais moments, et comprendre pourquoi le plan a choisi tel créneau.
 */

private const val CHART_HOURS = 36

/**
 * Écran « Prévisions » : une barre par heure sur 36 h (hauteur = score, couleur = zone, triangle = aération
 * planifiée), puis le détail de l'heure touchée. Par défaut, la première aération planifiée est sélectionnée.
 */
@Composable
fun ForecastScreen(c: AppController) {
    val t = LocalTr.current
    val s = c.snapshot ?: run { Text(t(K.NOW_NO_DATA)); return }
    val forecast = c.forecast.take(CHART_HOURS)
    if (forecast.isEmpty()) return
    val planned = c.plan?.sessions?.map { it.startMs }?.toSet() ?: emptySet()
    var selected by remember(forecast.size) {
        mutableIntStateOf(forecast.indexOfFirst { it.hour.timeMs in planned }.takeIf { it >= 0 } ?: 0)
    }

    SectionCard(
        t(K.FORECAST_TITLE, CHART_HOURS),
        t(K.FORECAST_SUBTITLE),
    ) {
        ScoreChart(forecast, planned, selected) { selected = it }
        HourAxis(forecast)
        Legend()
        ZoneSummary(forecast)
    }

    forecast.getOrNull(selected)?.let { HourDetail(it, it.hour.timeMs in planned) }
}

/**
 * Graphique dessiné à la main sur un Canvas (pas de bibliothèque de graphiques : une dépendance de moins,
 * et le même rendu sur Android et le web). Toucher le graphique sélectionne la barre sous le doigt.
 */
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

/**
 * Axe des heures sous le graphique. L'heure est au format de la langue (« 14:00 ») : trop large pour
 * une seule barre. Chaque étiquette occupe donc [step] barres, avec le plus petit pas (3, 6 ou 12 h)
 * qui laisse au moins [MIN_LABEL_WIDTH] par étiquette sur la largeur disponible (téléphone ou écran large).
 */
@Composable
private fun HourAxis(forecast: List<HourAdvice>) {
    val t = LocalTr.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val perHour = maxWidth / forecast.size
        val step = listOf(3, 6, 12).firstOrNull { perHour * it >= MIN_LABEL_WIDTH } ?: 12
        Row(Modifier.fillMaxWidth()) {
            for (start in forecast.indices step step) {
                val span = minOf(step, forecast.size - start)
                Text(
                    t.hour(localHour(forecast[start].hour.timeMs)),
                    Modifier.weight(span.toFloat()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/** Largeur minimale d'une étiquette d'heure (« 14:00 » en labelSmall + marge). */
private val MIN_LABEL_WIDTH = 40.dp

/** Légende des couleurs, avec le nom de chaque zone (la couleur seule ne suffit pas). */
@Composable
private fun Legend() {
    val t = LocalTr.current
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Zone.entries.forEach { z ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(zoneColor(z), RoundedCornerShape(2.dp)))
                Text(zoneLabel(z, t), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** Résumé : combien d'heures idéales, acceptables et à éviter sur la période. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZoneSummary(forecast: List<HourAdvice>) {
    val t = LocalTr.current
    val counts = Zone.entries.associateWith { z -> forecast.count { it.advice.zone == z } }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Zone.entries.forEach { z ->
            Text(
                t(K.FORECAST_ZONE_COUNT, zoneLabel(z, t), counts.getValue(z)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Détail d'une heure : titre (« Demain 07:00 — Idéal (82/100) »), météo et polluants prévus, raisons du
 * conseil, et rappel que l'air prévu est le modèle CAMS recalé sur la mesure IRCELINE.
 */
@Composable
private fun HourDetail(h: HourAdvice, planned: Boolean) {
    val t = LocalTr.current
    val a = h.advice
    val f = h.hour
    SectionCard(
        t(K.FORECAST_HOUR_TITLE, dayAndTime(f.timeMs, nowMs(), t), zoneLabel(a.zone, t), a.score),
        if (planned) t(K.FORECAST_PLANNED, a.suggestedMinutes) else null,
    ) {
        Row(Modifier.fillMaxWidth()) {
            Metric(t(K.METRIC_TEMPERATURE_SHORT), "${t.num(f.temperature)}°", Modifier.weight(1f))
            Metric(t(K.METRIC_HUMIDITY), t.percent(f.humidity), Modifier.weight(1f))
            Metric(t(K.METRIC_RAIN), t.percent(f.precipitationProbability), Modifier.weight(1f))
            Metric(t(K.METRIC_WIND), t.int(f.windSpeed.roundToInt()), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth()) {
            Metric("PM2.5", f.air.pm25?.let { t.int(it.roundToInt()) } ?: "–", Modifier.weight(1f))
            Metric("PM10", f.air.pm10?.let { t.int(it.roundToInt()) } ?: "–", Modifier.weight(1f))
            Metric("NO2", f.air.no2?.let { t.int(it.roundToInt()) } ?: "–", Modifier.weight(1f))
            Metric("O3", f.air.o3?.let { t.int(it.roundToInt()) } ?: "–", Modifier.weight(1f))
        }
        HorizontalDivider()
        AdviceDetails(a)
        Text(
            t(K.FORECAST_FOOTER, weatherDescription(f.weatherCode, t), a.belAqi, t("belaqi.${a.belAqi}")),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
