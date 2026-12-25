package com.whisperlm.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.whisperlm.app.R

/** Night inside the head, and the gold of a signal. */
object Ink {
    val Void = Color(0xFF05060F)
    val Abyss = Color(0xFF0B0A1F)
    val Gold = Color(0xFFF4C667)
    val PaleGold = Color(0xFFFFE6B0)
    val Teal = Color(0xFF3FD0C9)
    val Violet = Color(0xFF9B7BFF)
    val Coral = Color(0xFFFF7A6B)
    val Text = Color(0xFFF0EDFB)
    val Soft = Color(0xFFB9B7D8)
    val Faint = Color(0xFF8886AE)
    val Panel = Color(0xB3101230)
    val PanelStrong = Color(0xF0101229)
    val Line = Color(0x2E9FA8FF)

    private val voices = listOf(
        Color(0xFF5FD9D2), Color(0xFFF4C667), Color(0xFFA78BFF), Color(0xFFFF9A7E), Color(0xFF7DB4FF), Color(0xFFF29BC1), Color(0xFFA5DD8B), Color(0xFFD9C9A3),
    )

    /** The colour of a voice within one conversation. */
    fun voice(index: Int): Color = voices[index.mod(voices.size)]
}

private fun commissioner(weight: FontWeight) =
    Font(R.font.commissioner, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

val BodyFont = FontFamily(commissioner(FontWeight.Light), commissioner(FontWeight.Normal), commissioner(FontWeight.Medium), commissioner(FontWeight.SemiBold))

/** For headings and everything ancient: has all accents and breathings. */
val InscriptionFont = FontFamily(Font(R.font.inscription_regular, FontWeight.Normal), Font(R.font.inscription_bold, FontWeight.Bold))

private val centered = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private fun body(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = BodyFont, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, lineHeightStyle = centered)

private fun heading(size: Int, line: Int) =
    TextStyle(fontFamily = InscriptionFont, fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight.Bold, lineHeightStyle = centered)

private val typography = Typography(
    displaySmall = heading(34, 42),
    headlineMedium = heading(27, 34),
    headlineSmall = heading(23, 30),
    titleLarge = heading(21, 28),
    titleMedium = body(16, 22, FontWeight.SemiBold),
    titleSmall = body(14, 20, FontWeight.SemiBold),
    bodyLarge = body(16, 24),
    bodyMedium = body(14, 21),
    bodySmall = body(12, 17),
    labelLarge = body(14, 20, FontWeight.Medium),
    labelMedium = body(12, 16, FontWeight.Medium),
    labelSmall = body(11, 14, FontWeight.Medium).copy(letterSpacing = 0.02.em),
)

/** Ancient words and quotations. */
val EpigraphStyle = TextStyle(fontFamily = InscriptionFont, fontSize = 17.sp, lineHeight = 26.sp, lineHeightStyle = centered)

private val colors = darkColorScheme(
    primary = Ink.Gold,
    onPrimary = Color(0xFF2A1D00),
    primaryContainer = Color(0xFF3B2F12),
    onPrimaryContainer = Ink.PaleGold,
    secondary = Ink.Teal,
    onSecondary = Color(0xFF00302D),
    secondaryContainer = Color(0xFF103B45),
    onSecondaryContainer = Color(0xFFC5F5F1),
    tertiary = Ink.Violet,
    onTertiary = Color(0xFF1B0F47),
    background = Ink.Void,
    onBackground = Ink.Text,
    surface = Ink.Abyss,
    onSurface = Ink.Text,
    surfaceVariant = Color(0xFF1A1C3D),
    onSurfaceVariant = Ink.Soft,
    surfaceContainerLowest = Ink.Void,
    surfaceContainerLow = Color(0xFF0E1026),
    surfaceContainer = Color(0xFF12142E),
    surfaceContainerHigh = Color(0xFF171A38),
    surfaceContainerHighest = Color(0xFF1E2144),
    outline = Color(0xFF55568A),
    outlineVariant = Color(0xFF2C2E58),
    error = Ink.Coral,
    onError = Color(0xFF3A0A05),
    scrim = Color(0xE605060F),
)

@Composable
fun MnemeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = typography, content = content)
}
