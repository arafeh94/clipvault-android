// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Every colour of the app's own screens. Values are those of Designs/clipvault-android/ClipVault Android.figcraft. */
data class Look(val page: Color, val card: Color, val text: Color, val quiet: Color, val muted: Color, val line: Color, val accent: Color, val onAccent: Color, val soft: Color, val onSoft: Color, val alert: Color, val good: Color)

val DarkLook = Look(Color(0xFF171717), Color(0xFF2C2C2C), Color.White, Color(0xFFCFCFCF), Color(0xFFA6A6A6), Color(0xFF383838), Color(0xFFB9A8D3), Color(0xFF2A2038), Color(0xFF443A54), Color(0xFFE9DFF8), Color(0xFFFF9C94), Color(0xFF81C995))
val LightLook = Look(Color(0xFFF5F5F6), Color.White, Color(0xFF1B1B1B), Color(0xFF474747), Color(0xFF626262), Color(0xFFDCDCE0), Color(0xFF66527F), Color.White, Color(0xFFDFD5EC), Color(0xFF372651), Color(0xFFB3261E), Color(0xFF188038))

private fun Look.colors(dark: Boolean) = (if (dark) darkColorScheme() else lightColorScheme()).copy(
    primary = accent, onPrimary = onAccent, primaryContainer = soft, onPrimaryContainer = onSoft, secondary = accent, onSecondary = onAccent, secondaryContainer = soft, onSecondaryContainer = onSoft,
    tertiary = accent, onTertiary = onAccent, background = page, onBackground = text, surface = page, onSurface = text, surfaceVariant = card, onSurfaceVariant = quiet, surfaceTint = accent,
    surfaceContainer = card, surfaceContainerLow = card, surfaceContainerLowest = page, surfaceContainerHigh = card, surfaceContainerHighest = card, outline = muted, outlineVariant = line, error = alert)

val DarkScheme = DarkLook.colors(true)
val LightScheme = LightLook.colors(false)

val look: Look @Composable get() = if (isSystemInDarkTheme()) DarkLook else LightLook
