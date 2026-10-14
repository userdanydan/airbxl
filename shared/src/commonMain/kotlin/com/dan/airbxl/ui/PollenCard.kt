package com.dan.airbxl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dan.airbxl.AppController
import com.dan.airbxl.data.Particle
import com.dan.airbxl.data.PollenMeasurements
import com.dan.airbxl.data.TaxonSeries
import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.Tr
import com.dan.airbxl.localDay
import com.dan.airbxl.logic.Advisor
import com.dan.airbxl.logic.Moulds
import com.dan.airbxl.nowMs
import kotlin.math.roundToInt

/*
 * Carte « Pollens et moisissures » : les comptages de Sciensano à Bruxelles (voir core/data/Sciensano.kt),
 * une ligne par espèce. Ordre : les espèces cochées dans le profil d'abord, puis celles mesurées récemment (de la
 * plus abondante à la moins abondante), puis les autres, en gris. La source est toujours citée, avec un lien vers
 * ses courbes : ces chiffres sont ceux de Sciensano, pas les nôtres.
 */

/**
 * Au-delà, on écrit « saison terminée ». Entre « récent » ([Advisor.MAX_MEASUREMENT_AGE_DAYS]) et ce seuil, on
 * donne seulement l'ancienneté : Sciensano met parfois plus d'une semaine à publier (les moisissures sont encore
 * mesurées en octobre), et dire « saison terminée » serait faux.
 */
private const val OFF_SEASON_AFTER_DAYS = 21

/** Carte des comptages de Sciensano ; une phrase d'attente tant que notre API n'a pas répondu. */
@Composable
fun PollenCard(c: AppController) {
    val s = c.snapshot ?: return
    val t = LocalTr.current
    SectionCard(t(K.POLLEN_CARD_TITLE), t(K.POLLEN_CARD_SOURCE)) {
        val m = s.pollenMeasurements
        if (m == null) {
            Text(t(K.POLLEN_CARD_UNAVAILABLE), style = MaterialTheme.typography.bodyMedium)
        } else {
            PollenRows(m, c, t)
            val remaining = Advisor.pollenRemainingNow(s)
            if (remaining < 0.9) {
                Text(t(K.POLLEN_CARD_WASHOUT, t.percent((1 - remaining) * 100)), style = MaterialTheme.typography.bodySmall)
            }
        }
        val uri = LocalUriHandler.current
        TextButton(onClick = { uri.openUri(PollenMeasurements.SOURCE_URL) }) { Text(t(K.POLLEN_CARD_LINK)) }
    }
}

@Composable
private fun PollenRows(m: PollenMeasurements, c: AppController, t: Tr) {
    val today = localDay(nowMs())
    val profile = c.settings.effectivePollenTaxa()
    fun inSeason(s: TaxonSeries) = today - s.lastDay <= Advisor.MAX_MEASUREMENT_AGE_DAYS
    fun inProfile(s: TaxonSeries) =
        (s.taxon.taxon != null && s.taxon.taxon in profile) || (c.settings.mouldAllergy && s.taxon in Moulds.SPECIES)

    if (m.series.none { it.taxon.particle == Particle.POLLEN && inSeason(it) }) {
        Text(t(K.POLLEN_CARD_NONE_IN_SEASON), style = MaterialTheme.typography.bodyMedium)
    }
    val ordered = m.series.sortedWith(
        compareByDescending<TaxonSeries> { inProfile(it) && inSeason(it) }
            .thenByDescending { inSeason(it) }
            .thenByDescending { it.latest }
    )
    ordered.forEach { series -> PollenRow(series, inSeason(series), inProfile(series), today, t) }
}

/** Une espèce : pastille du niveau (pollens en saison), nom, valeur du dernier comptage, ancienneté. */
@Composable
private fun PollenRow(series: TaxonSeries, inSeason: Boolean, inProfile: Boolean, today: Long, t: Tr) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val level = if (inSeason) Advisor.measuredLevel(series.taxon, series.latest) else null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(level?.let { levelColor(it) } ?: Color.Transparent, CircleShape))
        Column(Modifier.padding(start = 8.dp).weight(1f)) {
            Text(
                t("sciensano.${series.taxon.name}") + if (inProfile) " · " + t(K.POLLEN_CARD_PROFILE) else "",
                fontWeight = if (inProfile) FontWeight.SemiBold else FontWeight.Normal,
                color = if (inSeason) MaterialTheme.colorScheme.onSurface else muted,
            )
            Text(
                when {
                    inSeason -> listOfNotNull(level?.let { t("pollen.level.$it") }, age(series.lastDay, today, t)).joinToString(" · ")
                    today - series.lastDay > OFF_SEASON_AFTER_DAYS -> t(K.POLLEN_CARD_OFF_SEASON) + " · " + age(series.lastDay, today, t)
                    else -> age(series.lastDay, today, t)
                },
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }
        val unit = if (series.taxon.particle == Particle.POLLEN) K.POLLEN_UNIT_POLLEN else K.POLLEN_UNIT_SPORE
        Text(
            t(unit, t.int(series.latest.roundToInt())),
            style = MaterialTheme.typography.bodyMedium,
            color = if (inSeason) MaterialTheme.colorScheme.onSurface else muted,
        )
    }
}

/** « aujourd'hui », « hier », « il y a 5 jours ». */
private fun age(day: Long, today: Long, t: Tr): String = pollenAge(today - day, t)

/** Ancienneté d'un comptage en jours → « aujourd'hui », « hier », « il y a 5 jours ». */
internal fun pollenAge(days: Long, t: Tr): String = when (days) {
    0L -> t(K.POLLEN_AGE_TODAY)
    1L -> t(K.POLLEN_AGE_YESTERDAY)
    else -> t(K.POLLEN_AGE_DAYS, t.int(days))
}

/**
 * Couleur du niveau, toujours accompagnée de son libellé (« Élevé ») : la couleur n'est jamais la seule
 * information. Vert, jaune, orange, rouge, du faible au très élevé.
 */
internal fun levelColor(level: Int): Color = when (level) {
    0 -> Color(0xFF2E9E5B)
    1 -> Color(0xFFE0A800)
    2 -> Color(0xFFE8710A)
    else -> Color(0xFFC62828)
}
