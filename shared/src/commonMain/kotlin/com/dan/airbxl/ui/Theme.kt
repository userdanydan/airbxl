package com.dan.airbxl.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.dan.airbxl.logic.AlertEngine
import com.dan.airbxl.i18n.Tr
import com.dan.airbxl.logic.Zone

/*
 * Apparence : couleurs de l'appli (clair / sombre selon le système) et couleurs qui portent un sens
 * (zones, indice BelAQI). Règle d'accessibilité : une couleur n'est jamais la seule information,
 * elle accompagne toujours un libellé (« Idéal », « BelAQI 6 Tamelijk slecht »…).
 */

// Bleu de l'appli (comme la zone idéale) et vert secondaire ; fonds légèrement teintés pour les cartes.
private val Light = lightColorScheme(
    primary = Color(0xFF1F6FB2),
    secondary = Color(0xFF3D7A5A),
    background = Color(0xFFF6F8FA),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE8EDF2),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF8CC4F2),
    secondary = Color(0xFF8FD1AC),
    background = Color(0xFF101418),
    surface = Color(0xFF181D22),
    surfaceVariant = Color(0xFF242B32),
)

/** Thème Material 3 de l'appli, clair ou sombre comme le téléphone / le navigateur. */
@Composable
fun AirTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

/** Couleurs des zones (toujours accompagnées d'un libellé). */
@Composable
fun zoneColor(z: Zone): Color {
    val dark = isSystemInDarkTheme()
    return when (z) {
        Zone.BLUE -> if (dark) Color(0xFF5FA8F5) else Color(0xFF1C6FD1)
        Zone.YELLOW -> if (dark) Color(0xFFF2C94C) else Color(0xFFE0A800)
        Zone.RED -> if (dark) Color(0xFFEF6F63) else Color(0xFFC62828)
    }
}

/** « Idéal », « Acceptable », « À éviter » (clés zone.*). */
fun zoneLabel(z: Zone, t: Tr) = AlertEngine.zoneName(z, t)

/** Titre de la carte « Maintenant » (clés zone.headline.*). */
fun zoneHeadline(z: Zone, t: Tr) = t("zone.headline.${z.name.lowercase()}")

/** Palette officielle BelAQI (IRCELINE), niveaux 1 à 10. */
fun belAqiColor(level: Int): Color = when (level) {
    1 -> Color(0xFF0000FF)
    2 -> Color(0xFF0099FF)
    3 -> Color(0xFF009900)
    4 -> Color(0xFF00FF00)
    5 -> Color(0xFFFFFF00)
    6 -> Color(0xFFFFBB00)
    7 -> Color(0xFFFF6600)
    8 -> Color(0xFFFF0000)
    9 -> Color(0xFFCC0000)
    else -> Color(0xFF990099)
}

/** Texte lisible sur la pastille BelAQI : noir sur les jaunes / verts clairs (4 à 6), blanc ailleurs. */
fun belAqiTextColor(level: Int): Color = if (level in 4..6) Color.Black else Color.White
