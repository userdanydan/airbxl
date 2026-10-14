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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dan.airbxl.AppController
import com.dan.airbxl.i18n.K
import com.dan.airbxl.logic.AllergyStrength
import com.dan.airbxl.logic.HumidityBother
import com.dan.airbxl.logic.PollenTaxon
import com.dan.airbxl.logic.togglePollenTaxon

/*
 * Profil d'aération : les mêmes questions à la première ouverture et dans Réglages.
 * Chaque réponse est enregistrée tout de suite (AppController.updateSettings) : quitter
 * au milieu ne perd pas les coches, et le serveur reçoit le même JSON que l'appareil.
 * Aucune règle de zone ici : Advisor lit ces champs.
 */

/**
 * Introduction affichée tant que [com.dan.airbxl.logic.Settings.onboardingCompleted] est faux.
 * Passer garde les réponses déjà données et les valeurs par défaut pour le reste
 * (pas d'allergie, humidité stricte) : on n'invente pas une allergie.
 */
@Composable
fun Onboarding(c: AppController) {
    val t = LocalTr.current
    var step by remember { mutableIntStateOf(0) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(t(K.ONBOARDING_TITLE), style = MaterialTheme.typography.headlineSmall)
        Text(t(K.ONBOARDING_INTRO), style = MaterialTheme.typography.bodyMedium)
        when (step) {
            0 -> {
                Text(t(K.ONBOARDING_ALLERGENS_TITLE), style = MaterialTheme.typography.titleMedium)
                HealthAllergens(c)
            }
            1 -> {
                Text(t(K.ONBOARDING_HUMIDITY_TITLE), style = MaterialTheme.typography.titleMedium)
                HealthHumidity(c)
            }
            else -> OnboardingSummary(c)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { c.updateSettings { it.copy(onboardingCompleted = true) } }) {
                Text(t(K.ONBOARDING_SKIP))
            }
            Button(onClick = {
                if (step < 2) step += 1 else c.updateSettings { it.copy(onboardingCompleted = true) }
            }) {
                Text(if (step < 2) t(K.ONBOARDING_NEXT) else t(K.ONBOARDING_FINISH))
            }
        }
    }
}

/** Réglages → Santé : les mêmes contrôles que l'introduction, sans les étapes. */
@Composable
fun HealthProfileFields(c: AppController) {
    HealthAllergens(c)
    HealthHumidity(c)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HealthAllergens(c: AppController) {
    val t = LocalTr.current
    val selected = c.settings.effectivePollenTaxa()
    Text(
        t(K.ONBOARDING_ALLERGENS_HELP),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PollenTaxon.entries.forEach { taxon ->
            FilterChip(
                selected = taxon in selected,
                onClick = {
                    c.updateSettings { it.withPollenTaxa(togglePollenTaxon(it.effectivePollenTaxa(), taxon)) }
                },
                label = { Text(t(taxonLabel(taxon))) },
            )
        }
        FilterChip(
            selected = c.settings.dustMites,
            onClick = { c.updateSettings { it.copy(dustMites = !it.dustMites) } },
            label = { Text(t(K.ALLERGEN_DUST_MITES)) },
        )
        FilterChip(
            selected = c.settings.mouldAllergy,
            onClick = { c.updateSettings { it.copy(mouldAllergy = !it.mouldAllergy) } },
            label = { Text(t(K.ALLERGEN_MOULDS)) },
        )
    }
    // La gêne vaut pour les pollens ET les moisissures (mêmes règles dans Advisor).
    if (selected.isNotEmpty() || c.settings.mouldAllergy) {
        Text(t(K.ONBOARDING_STRENGTH_TITLE), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StrengthChip(c, AllergyStrength.MILD, t(K.ONBOARDING_STRENGTH_MILD))
            StrengthChip(c, AllergyStrength.STRONG, t(K.ONBOARDING_STRENGTH_STRONG))
        }
        val help = if (c.settings.allergyStrength == AllergyStrength.MILD) K.ONBOARDING_STRENGTH_MILD_HELP
        else K.ONBOARDING_STRENGTH_STRONG_HELP
        Text(t(help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun StrengthChip(c: AppController, strength: AllergyStrength, label: String) {
    FilterChip(
        selected = c.settings.allergyStrength == strength,
        onClick = { c.updateSettings { it.copy(allergyStrength = strength) } },
        label = { Text(label) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HealthHumidity(c: AppController) {
    val t = LocalTr.current
    Text(
        t(K.ONBOARDING_HUMIDITY_HELP),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FilterChip(
        selected = c.settings.canControlHumidity,
        onClick = { c.updateSettings { it.copy(canControlHumidity = !it.canControlHumidity) } },
        label = { Text(t(K.SETTINGS_HUMIDITY_CONTROL)) },
    )
    Text(t(K.SETTINGS_HUMIDITY_BOTHER), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BotherChip(c, HumidityBother.NO, t(K.HUMIDITY_CHOICE_NO))
        BotherChip(c, HumidityBother.YES, t(K.HUMIDITY_CHOICE_YES))
        BotherChip(c, HumidityBother.ONLY_IF_DOES_NOT_DRY, t(K.HUMIDITY_CHOICE_DRY))
    }
}

@Composable
private fun BotherChip(c: AppController, bother: HumidityBother, label: String) {
    FilterChip(
        selected = c.settings.humidityBother == bother,
        onClick = { c.updateSettings { it.copy(humidityBother = bother) } },
        label = { Text(label) },
    )
}

/** Rappel de ce qui a été coché, en réutilisant les libellés des puces (pas une phrase générée). */
@Composable
private fun OnboardingSummary(c: AppController) {
    val t = LocalTr.current
    val s = c.settings
    Text(t(K.ONBOARDING_SUMMARY_TITLE), style = MaterialTheme.typography.titleMedium)
    val taxa = s.effectivePollenTaxa()
    if (taxa.isEmpty()) {
        Text(t(K.ONBOARDING_SUMMARY_NONE))
    } else {
        Text(taxa.joinToString { t(taxonLabel(it)) })
        val strength = if (s.allergyStrength == AllergyStrength.MILD) K.ONBOARDING_STRENGTH_MILD_HELP
        else K.ONBOARDING_STRENGTH_STRONG_HELP
        Text(t(strength))
    }
    if (s.dustMites) Text(t(K.ONBOARDING_SUMMARY_MITES))
    if (s.mouldAllergy) Text(t(K.ONBOARDING_SUMMARY_MOULDS))
    Text(
        when (s.humidityBother) {
            HumidityBother.NO -> t(K.HUMIDITY_CHOICE_NO)
            HumidityBother.YES -> t(K.HUMIDITY_CHOICE_YES)
            HumidityBother.ONLY_IF_DOES_NOT_DRY -> t(K.HUMIDITY_CHOICE_DRY)
        }
    )
}

private fun taxonLabel(taxon: PollenTaxon): String = when (taxon) {
    PollenTaxon.ALDER -> K.ALLERGEN_ALDER
    PollenTaxon.BIRCH -> K.ALLERGEN_BIRCH
    PollenTaxon.GRASS -> K.ALLERGEN_GRASS
    PollenTaxon.MUGWORT -> K.ALLERGEN_MUGWORT
    PollenTaxon.RAGWEED -> K.ALLERGEN_RAGWEED
}
