package com.dan.airbxl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dan.airbxl.AppController
import com.dan.airbxl.data.LOCATION_NAME
import com.dan.airbxl.data.STATION_RADIUS_KM
import com.dan.airbxl.i18n.K
import com.dan.airbxl.i18n.Lang
import com.dan.airbxl.i18n.lang
import kotlin.math.roundToInt

/**
 * Écran « Réglages », du plus courant au plus rare : langue, compte, alertes, valeurs intérieures,
 * santé, station de référence, puis l'explication complète des règles (« Comment ça marche »).
 * Chaque modification est appliquée et enregistrée immédiatement (AppController.updateSettings).
 */
@Composable
fun SettingsScreen(c: AppController) {
    val s = c.settings
    val t = LocalTr.current

    LanguagePicker(c)

    AccountSection(c)

    SectionCard(t(K.SETTINGS_ALERTS_TITLE)) {
        if (!c.notificationsAllowed) {
            Text(t(K.SETTINGS_NOTIFICATIONS_DENIED))
            Button(onClick = c::requestNotifications) { Text(t(K.SETTINGS_ALLOW_NOTIFICATIONS)) }
        }
        ToggleRow(t(K.SETTINGS_ALERT_OPEN), s.openAlerts) { v -> c.updateSettings { it.copy(openAlerts = v) } }
        ToggleRow(t(K.SETTINGS_ALERT_CLOSE), s.closeAlerts) { v -> c.updateSettings { it.copy(closeAlerts = v) } }
        ToggleRow(t(K.SETTINGS_CLOSE_REMINDER), s.closeReminder) { v ->
            c.updateSettings { it.copy(closeReminder = v) }
        }
        LabeledSlider(t(K.SETTINGS_WAKE_START), s.wakeStartHour.toFloat(), 5f..11f, t.hour(s.wakeStartHour)) { v ->
            c.updateSettings { it.copy(wakeStartHour = v.roundToInt()) }
        }
        LabeledSlider(t(K.SETTINGS_WAKE_END), s.wakeEndHour.toFloat(), 18f..23f, t.hour(s.wakeEndHour)) { v ->
            c.updateSettings { it.copy(wakeEndHour = v.roundToInt()) }
        }
        Text(
            if (c.platform.supportsBackgroundAlerts) t(K.SETTINGS_BACKGROUND_ANDROID) else t(K.SETTINGS_BACKGROUND_WEB),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = c::testNotification, enabled = c.notificationsAllowed) { Text(t(K.SETTINGS_TEST_NOTIFICATION)) }
    }

    SectionCard(t(K.SETTINGS_INDOOR_TITLE), t(K.SETTINGS_INDOOR_SUBTITLE)) {
        val hasSensor = c.sensorIndoor != null
        ToggleRow(
            if (hasSensor) t(K.SETTINGS_USE_SENSORS) else t(K.SETTINGS_USE_SENSORS_NONE),
            s.useDeviceSensors,
        ) { v -> c.updateSettings { it.copy(useDeviceSensors = v) } }
        LabeledSlider(t(K.SETTINGS_INDOOR_TEMPERATURE), s.manualIndoorTemperature.toFloat(), 10f..32f, "${t.num(s.manualIndoorTemperature)}°") { v ->
            c.updateSettings { it.copy(manualIndoorTemperature = (v * 2).roundToInt() / 2.0) }
        }
        LabeledSlider(t(K.SETTINGS_INDOOR_HUMIDITY), s.manualIndoorHumidity.toFloat(), 20f..90f, t.percent(s.manualIndoorHumidity)) { v ->
            c.updateSettings { it.copy(manualIndoorHumidity = v.roundToInt().toDouble()) }
        }
        LabeledSlider(t(K.SETTINGS_TARGET_TEMPERATURE), s.targetTemperature.toFloat(), 16f..26f, "${t.num(s.targetTemperature)}°") { v ->
            c.updateSettings { it.copy(targetTemperature = (v * 2).roundToInt() / 2.0) }
        }
    }

    SectionCard(t(K.SETTINGS_HEALTH_TITLE), t(K.SETTINGS_HEALTH_SUBTITLE)) {
        HealthProfileFields(c)
    }

    StationPicker(c)

    SectionCard(t(K.SETTINGS_HOW_TITLE)) {
        Text(t(K.SETTINGS_HOW_TEXT), style = MaterialTheme.typography.bodyMedium)
    }

    // Comment les pollens, les moisissures, la pluie et le vent entrent dans le conseil (core/logic/PollenWashout.kt,
    // Moulds.kt) : visible par l'utilisateur, avec ses chiffres et ses limites.
    SectionCard(t(K.SETTINGS_WASHOUT_TITLE)) {
        Text(t(K.SETTINGS_WASHOUT_TEXT), style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Choix de la langue, en tête des réglages et libellé dans les trois langues (« Langue · Taal ·
 * Language ») pour qu'on le trouve même dans une langue qu'on ne lit pas. Chaque langue est écrite
 * dans sa propre langue.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguagePicker(c: AppController) {
    val t = LocalTr.current
    SectionCard(t(K.SETTINGS_LANGUAGE_TITLE)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Lang.entries.forEach { lang ->
                FilterChip(
                    selected = c.settings.lang == lang,
                    onClick = { c.setLanguage(lang) },
                    label = { Text(lang.nativeName) },
                )
            }
        }
    }
}

/**
 * Choix de la source de mesure : « Auto » (carte IRCELINE interpolée à l'adresse, le plus précis) ou une
 * station proche précise. Affiché seulement quand les stations sont connues (après un chargement).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StationPicker(c: AppController) {
    val t = LocalTr.current
    val stations = c.snapshot?.stations ?: return
    SectionCard(
        t(K.SETTINGS_STATION_TITLE),
        t(K.SETTINGS_STATION_SUBTITLE, STATION_RADIUS_KM.roundToInt()),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = c.settings.stationId == null,
                onClick = { c.updateSettings { it.copy(stationId = null) } },
                label = { Text(t(K.SETTINGS_STATION_AUTO)) },
            )
            stations.forEach { st ->
                FilterChip(
                    selected = c.settings.stationId == st.stationId,
                    onClick = { c.updateSettings { it.copy(stationId = st.stationId) } },
                    label = { Text("${st.stationLabel.substringAfter(" - ")} · ${t.num(st.distanceKm)} km") },
                )
            }
        }
    }
}

/** Ligne « libellé + interrupteur » pour un réglage oui/non. */
@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Curseur avec son libellé et la valeur actuelle mise en forme (« 21,5° », « 07:00 »). */
@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f))
            Text(display, style = MaterialTheme.typography.titleSmall)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}
