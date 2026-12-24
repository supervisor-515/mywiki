package com.supervisor515.mywiki.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.supervisor515.mywiki.R

/** docs/design/tokens.json과 같은 값. 다르면 DesignTokensTest가 실패한다. */
@Immutable
data class WikiColors(
    val bg: Color,
    val fill: Color,
    val box: Color,
    val sheet: Color,
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    val line: Color,
    val accent: Color,
    val onAccent: Color,
    val linkMissing: Color,
    val added: Color,
    val mark: Color,
    val button: Color,
    val grip: Color,
    val dark: Boolean,
)

val LightColors = WikiColors(
    bg = Color(0xFFFFFFFF), fill = Color(0xFFF4F5F7), box = Color(0xFFF7F8F9), sheet = Color(0xFFFFFFFF),
    ink = Color(0xFF17191C), ink2 = Color(0xFF5B626C), ink3 = Color(0xFF6A717B), line = Color(0xFFECEEF1),
    accent = Color(0xFF1B64DA), onAccent = Color(0xFFFFFFFF), linkMissing = Color(0xFFC62F2F),
    added = Color(0xFF13763F), mark = Color(0xFFE9F1FE), button = Color(0xFFF0F2F5), grip = Color(0xFFD5D9DF),
    dark = false,
)

val DarkColors = WikiColors(
    bg = Color(0xFF121316), fill = Color(0xFF1E2024), box = Color(0xFF191B1F), sheet = Color(0xFF1E2024),
    ink = Color(0xFFF2F3F5), ink2 = Color(0xFFB0B6BF), ink3 = Color(0xFF959CA6), line = Color(0xFF26292E),
    accent = Color(0xFF7FB0FF), onAccent = Color(0xFF0E1626), linkMissing = Color(0xFFFF8A84),
    added = Color(0xFF6FD39B), mark = Color(0xFF1B2A44), button = Color(0xFF2E3238), grip = Color(0xFF4A4F57),
    dark = true,
)

/** @param boost 글꼴 굵기에 더할 값. 폰의 굵은 글꼴 설정이 켜져 있을 때 쓴다. */
@OptIn(ExperimentalTextApi::class)
private fun wantedSans(boost: Int) = FontFamily(
    listOf(400, 500, 600, 700).map {
        Font(
            R.font.wanted_sans,
            FontWeight(it),
            variationSettings = FontVariation.Settings(FontVariation.weight(it + boost)),
        )
    },
)

private val RegularFamily = wantedSans(boost = 0)
private val BoldFamily = wantedSans(boost = 100)

@Immutable
class WikiType(private val family: FontFamily) {
    val docTitle = style(28, 1.35, 700, -0.025)
    val screenTitle = style(24, 1.3, 700, -0.02)
    val section = style(21, 1.4, 700, -0.02)
    val barTitle = style(19, 1.35, 700, -0.01)
    val subsection = style(17, 1.45, 700, -0.01)
    val body = style(17, 1.7, 400, -0.01)
    val bodyCompact = style(15, 1.65, 400, -0.01)
    val item = style(16, 1.45, 600, -0.01)
    val support = style(14, 1.45, 400, -0.01)
    val meta = style(13, 1.4, 400, -0.01)
    val tab = style(12, 1.3, 500, -0.01)

    private fun style(size: Int, lineHeight: Double, weight: Int, spacing: Double) = TextStyle(
        fontFamily = family,
        fontSize = size.sp,
        lineHeight = lineHeight.em,
        fontWeight = FontWeight(weight),
        letterSpacing = spacing.em,
        lineBreak = LineBreak.Paragraph.copy(wordBreak = LineBreak.WordBreak.Phrase),
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )
}

private val RegularType = WikiType(RegularFamily)
private val BoldType = WikiType(BoldFamily)

object Space {
    val x1 = 4.dp
    val x2 = 8.dp
    val x3 = 12.dp
    val x4 = 16.dp

    /** 화면 좌우 여백. 모든 화면에서 고정 */
    val x5 = 20.dp
    val x6 = 30.dp
    val touch = 48.dp
    val button = 50.dp
}

private val LocalType = staticCompositionLocalOf { RegularType }

val type: WikiType
    @Composable get() = LocalType.current

private val LocalColors = staticCompositionLocalOf { LightColors }

val colors: WikiColors
    @Composable get() = LocalColors.current

@Composable
fun WikiTheme(boldText: Boolean = false, content: @Composable () -> Unit) {
    val c = if (isSystemInDarkTheme()) DarkColors else LightColors
    val base = if (c.dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = c.accent, onPrimary = c.onAccent, background = c.bg, onBackground = c.ink,
        surface = c.bg, onSurface = c.ink, onSurfaceVariant = c.ink2, surfaceContainerLow = c.sheet,
        outline = c.line, error = c.linkMissing,
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalColors provides c,
            LocalType provides if (boldText) BoldType else RegularType,
            content = content,
        )
    }
}
