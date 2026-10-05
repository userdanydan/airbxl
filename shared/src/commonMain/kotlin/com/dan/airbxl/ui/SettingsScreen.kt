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
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(c: AppController) {
    val s = c.settings

    AccountSection(c)

    SectionCard("Alertes") {
        if (!c.notificationsAllowed) {
            Text("Les notifications ne sont pas autorisées.")
            Button(onClick = c::requestNotifications) { Text("Autoriser les notifications") }
        }
        ToggleRow("Alerte au début de chaque aération planifiée", s.openAlerts) { v -> c.updateSettings { it.copy(openAlerts = v) } }
        ToggleRow("Alerte « fermez » si l'air passe en zone rouge", s.closeAlerts) { v -> c.updateSettings { it.copy(closeAlerts = v) } }
        ToggleRow("Rappel de fermeture après la durée conseillée", s.closeReminder) { v ->
            c.updateSettings { it.copy(closeReminder = v) }
        }
        LabeledSlider("Aération possible à partir de", s.wakeStartHour.toFloat(), 5f..11f, "${s.wakeStartHour}h") { v ->
            c.updateSettings { it.copy(wakeStartHour = v.roundToInt()) }
        }
        LabeledSlider("Aération possible jusqu'à", s.wakeEndHour.toFloat(), 18f..23f, "${s.wakeEndHour}h") { v ->
            c.updateSettings { it.copy(wakeEndHour = v.roundToInt()) }
        }
        Text(
            if (c.platform.supportsBackgroundAlerts)
                "Vérification en arrière-plan toutes les 15 min environ, même appli fermée."
            else
                "Version web : les alertes fonctionnent tant que l'onglet reste ouvert (vérification toutes les 10 min).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = c::testNotification, enabled = c.notificationsAllowed) { Text("Envoyer une notification test") }
    }

    SectionCard("Intérieur", "Utilisées pour calculer l'humidité après aération.") {
        val hasSensor = c.sensorIndoor != null
        ToggleRow(
            if (hasSensor) "Utiliser les capteurs du téléphone" else "Utiliser les capteurs du téléphone (aucun détecté)",
            s.useDeviceSensors,
        ) { v -> c.updateSettings { it.copy(useDeviceSensors = v) } }
        LabeledSlider("Température intérieure", s.manualIndoorTemperature.toFloat(), 10f..32f, "${s.manualIndoorTemperature.fmt1()}°") { v ->
            c.updateSettings { it.copy(manualIndoorTemperature = (v * 2).roundToInt() / 2.0) }
        }
        LabeledSlider("Humidité intérieure", s.manualIndoorHumidity.toFloat(), 20f..90f, "${s.manualIndoorHumidity.roundToInt()} %") { v ->
            c.updateSettings { it.copy(manualIndoorHumidity = v.roundToInt().toDouble()) }
        }
        LabeledSlider("Température souhaitée", s.targetTemperature.toFloat(), 16f..26f, "${s.targetTemperature.fmt1()}°") { v ->
            c.updateSettings { it.copy(targetTemperature = (v * 2).roundToInt() / 2.0) }
        }
    }

    SectionCard("Santé") {
        ToggleRow("Je suis allergique au pollen", s.pollenAllergy) { v -> c.updateSettings { it.copy(pollenAllergy = v) } }
    }

    StationPicker(c)

    SectionCard("Comment ça marche") {
        Text(
            "Chaque heure est classée en 3 zones :\n" +
                "• Bleu (idéal) : TOUS les critères sont réunis — BelAQI ≤ 3, PM2.5 ≤ 10, PM10 ≤ 20, NO2 ≤ 20, O3 ≤ 80 µg/m³ " +
                "(nettement sous les seuils OMS 2021), pas de pluie, vent modéré, humidité après aération entre 30 et 60 %, " +
                "pas plus chaud dehors que dedans.\n" +
                "• Jaune (acceptable) : jusqu'à ~les seuils OMS (PM2.5 20, PM10 40, NO2 40, O3 120), BelAQI ≤ 5.\n" +
                "• Rouge (à éviter) : au-delà, pluie, vent fort, chaleur entrante ou air trop humide.\n\n" +
                "Plan : 2 aérations par jour à ~12 h d'intervalle (recommandation de Bruxelles Environnement), " +
                "aux meilleurs moments. Si la 2e tomberait en zone rouge, une seule aération est conseillée. " +
                "Mais toujours au moins une par 24 h : l'air intérieur se dégrade (CO2, humidité, COV), " +
                "donc même en épisode de pollution on aère brièvement au moment le moins pollué.\n\n" +
                "Durée : 15 min par temps doux, 8–10 min par temps froid (le renouvellement est plus rapide), " +
                "raccourcie en zone jaune, 5 min en zone rouge.",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StationPicker(c: AppController) {
    val stations = c.snapshot?.stations ?: return
    SectionCard(
        "Station IRCELINE de référence",
        "Auto : carte RIO-IFDM d'IRCELINE lue à votre position exacte (comme l'app BelAir). " +
            "En secours : stations à moins de ${STATION_RADIUS_KM.roundToInt()} km, pondérées par la distance.",
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = c.settings.stationId == null,
                onClick = { c.updateSettings { it.copy(stationId = null) } },
                label = { Text("Auto (carte à ma position)") },
            )
            stations.forEach { st ->
                FilterChip(
                    selected = c.settings.stationId == st.stationId,
                    onClick = { c.updateSettings { it.copy(stationId = st.stationId) } },
                    label = { Text("${st.stationLabel.substringAfter(" - ")} · ${st.distanceKm.fmt1()} km") },
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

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
