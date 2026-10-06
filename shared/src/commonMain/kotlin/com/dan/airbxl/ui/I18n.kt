package com.dan.airbxl.ui

import androidx.compose.runtime.staticCompositionLocalOf
import com.dan.airbxl.i18n.Lang
import com.dan.airbxl.i18n.Tr

/**
 * Traducteur courant de l'interface : `val t = LocalTr.current` puis `t(K.TAB_NOW)`.
 * Fourni par App() à partir de la langue des réglages ; changer de langue recompose tout l'écran.
 * Les textes sont dans i18n/messages_*.properties (voir i18n.Lang).
 */
val LocalTr = staticCompositionLocalOf { Tr(Lang.FR) }
