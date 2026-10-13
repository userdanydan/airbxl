package com.dan.airbxl.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dan.airbxl.AppController
import com.dan.airbxl.PlatformServices
import com.dan.airbxl.data.LOCATION_NAME
import com.dan.airbxl.i18n.K

/*
 * Racine de l'interface, commune à Android et au web : crée le contrôleur, fournit la langue à tous les
 * écrans (LocalTr), et dessine le cadre : en-tête, onglets, message d'erreur éventuel, écran choisi.
 */

/**
 * Point d'entrée de l'UI, appelé par MainActivity (Android) et main.kt (web) avec leur [platform].
 * `remember` garde le même contrôleur tant que l'appli est ouverte ; `start()` est lancé une seule fois.
 * Quand la langue change, on prévient la plateforme (titre de l'onglet web, attribut lang).
 */
@Composable
fun App(platform: PlatformServices) {
    val scope = rememberCoroutineScope()
    val controller = remember { AppController(platform, scope) }
    val language = controller.settings.language
    LaunchedEffect(language) { controller.platform.languageChanged(language ?: "fr", controller.tr(K.APP_TITLE)) }
    DisposableEffect(controller) {
        controller.start()
        onDispose { }
    }

    CompositionLocalProvider(LocalTr provides controller.tr) { AirTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                    Header(controller)
                    val onboarding = !controller.settings.onboardingCompleted
                    var tab by remember { mutableIntStateOf(0) }
                    if (!onboarding) {
                        PrimaryTabRow(selectedTabIndex = tab) {
                            val t = LocalTr.current
                            listOf(t(K.TAB_NOW), t(K.TAB_FORECAST), t(K.TAB_SETTINGS)).forEachIndexed { i, label ->
                                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(label) })
                            }
                        }
                    }
                    if (controller.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else Spacer(Modifier.height(4.dp))
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        controller.error?.let { ErrorCard(it) }
                        if (onboarding) {
                            // Première ouverture : les questions avant le conseil, pour ne pas
                            // afficher une zone calculée avec un profil que la personne n'a pas encore choisi.
                            Onboarding(controller)
                        } else when (tab) {
                            0 -> NowScreen(controller)
                            1 -> ForecastScreen(controller)
                            else -> SettingsScreen(controller)
                        }
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    } }
}

/** En-tête : nom de l'appli (traduit), sources des données et plateforme, bouton « Actualiser ». */
@Composable
private fun Header(controller: AppController) {
    val t = LocalTr.current
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(t(K.APP_TITLE), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                t(K.APP_SUBTITLE, LOCATION_NAME, controller.platform.name),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = controller::refreshAsync, enabled = !controller.loading) { Text(t(K.APP_REFRESH)) }
    }
}

/** Bandeau d'erreur (source indisponible…), au-dessus de l'écran, qui continue d'afficher les données précédentes. */
@Composable
private fun ErrorCard(message: String) {
    Box(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, MaterialTheme.shapes.medium)
            .padding(12.dp)
    ) {
        Text(message, color = MaterialTheme.colorScheme.onErrorContainer)
    }
}
