package com.windstrom5.rebit.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The Android app's palette (app/.../presentation/theme/Color.kt).
val BackgroundInk = Color(0xFF090B10)
val SurfaceInk = Color(0xFF0F1218)
val SurfacePanel = Color(0xFF171B24)
val SurfacePanelHigh = Color(0xFF212736)
val TextPrimary = Color(0xFFF2F4F8)
val TextSecondary = Color(0xFFA4ACBC)
val TextTertiary = Color(0xFF636B7A)
val TextOnAccent = Color(0xFF06090D)
// One accent. Status colours below are only for real status (bit-perfect, processed, errors).
val Accent = Color(0xFFF2B866)
val AccentDim = Color(0xFF4A3A22)
val StatusGood = Color(0xFF4CC38A)
val StatusWarn = Color(0xFFE0A73E)
val StatusError = Color(0xFFE8654F)
val OutlineSubtle = Color(0xFF1E2430)
val OutlineStrong = Color(0xFF2D3446)

private val scheme = darkColorScheme(
    primary = Accent,
    onPrimary = TextOnAccent,
    primaryContainer = AccentDim,
    onPrimaryContainer = TextPrimary,
    secondary = Accent,
    onSecondary = TextOnAccent,
    secondaryContainer = AccentDim,
    onSecondaryContainer = TextPrimary,
    tertiary = Accent,
    onTertiary = TextOnAccent,
    background = BackgroundInk,
    onBackground = TextPrimary,
    surface = SurfaceInk,
    onSurface = TextPrimary,
    surfaceVariant = SurfacePanel,
    onSurfaceVariant = TextSecondary,
    surfaceContainer = SurfacePanel,
    surfaceContainerHigh = SurfacePanelHigh,
    surfaceContainerHighest = SurfacePanelHigh,
    outline = OutlineStrong,
    outlineVariant = OutlineSubtle,
    error = StatusError,
)

@Composable
fun ReBitTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme, content = content)

/** A settings group: one flat fill, sentence-case title. */
@Composable
fun Panel(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .background(SurfaceInk, RoundedCornerShape(12.dp))
            .padding(20.dp),
    ) {
        if (title != null) {
            Text(title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Box(Modifier.padding(top = 12.dp))
        }
        content()
    }
}

/** Small outlined label for a format or capability. Neutral unless [color] marks something that matters. */
@Composable
fun Chip(text: String, color: Color = TextSecondary) {
    Box(
        Modifier
            .border(1.dp, OutlineStrong, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(text, color = color, fontSize = 12.sp, style = Tabular)
    }
}

/** A small filled status dot (signed in, bit-perfect, processed). */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(7.dp).background(color, androidx.compose.foundation.shape.CircleShape))
}

/** Tabular figures so rates, bit depths and dB values don't jitter as they change. */
val Tabular = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum")

fun formatTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
