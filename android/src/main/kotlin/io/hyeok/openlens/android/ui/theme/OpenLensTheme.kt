package io.hyeok.openlens.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Immutable
data class OpenLensColors(
    val groupedBackground: Color,
    val cardSurface: Color,
    val elevatedSurface: Color,
    val separator: Color,
    val labelPrimary: Color,
    val labelSecondary: Color,
    val labelTertiary: Color,
    val tintBlue: Color,
    val tintBlueSoft: Color,
    val tintGreen: Color,
    val tintGreenSoft: Color,
    val tintOrange: Color,
    val tintOrangeSoft: Color,
    val tintRed: Color,
    val pillBackground: Color,
    val floatingBarBg: Color,
)

private val LightTokens = OpenLensColors(
    groupedBackground = Color(0xFFF5F6F8),
    cardSurface = Color(0xFFFFFFFF),
    elevatedSurface = Color(0xFFFFFFFF),
    separator = Color(0x140F172A),
    labelPrimary = Color(0xFF111318),
    labelSecondary = Color(0xFF646A78),
    labelTertiary = Color(0xFF98A0B0),
    tintBlue = Color(0xFF007AFF),
    tintBlueSoft = Color(0x14007AFF),
    tintGreen = Color(0xFF22A055),
    tintGreenSoft = Color(0x1622A055),
    tintOrange = Color(0xFFD97706),
    tintOrangeSoft = Color(0x17D97706),
    tintRed = Color(0xFFE53935),
    pillBackground = Color(0xFFECEEF2),
    floatingBarBg = Color(0xF5FFFFFF),
)

private val DarkTokens = OpenLensColors(
    groupedBackground = Color(0xFF0B0C0F),
    cardSurface = Color(0xFF16181D),
    elevatedSurface = Color(0xFF323746),
    separator = Color(0x2EFFFFFF),
    labelPrimary = Color(0xFFF5F6F8),
    labelSecondary = Color(0xFF9EA6B6),
    labelTertiary = Color(0xFF6B7384),
    tintBlue = Color(0xFF3B9BFF),
    tintBlueSoft = Color(0x293B9BFF),
    tintGreen = Color(0xFF34D37B),
    tintGreenSoft = Color(0x2934D37B),
    tintOrange = Color(0xFFFBBF24),
    tintOrangeSoft = Color(0x26FBBF24),
    tintRed = Color(0xFFFF5A54),
    pillBackground = Color(0xFF1F232C),
    floatingBarBg = Color(0xF516181D),
)

val LocalOpenLensColors = staticCompositionLocalOf { LightTokens }

private val OpenLensTypography = Typography(
    headlineLarge = TextStyle(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.15).sp,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.05.sp,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    ),
    labelMedium = TextStyle(
        fontSize = 13.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.05.sp,
    ),
    labelSmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.1.sp,
    ),
)

@Composable
fun OpenLensTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val tokens = if (darkTheme) DarkTokens else LightTokens
    val m3Scheme = if (darkTheme) {
        darkColorScheme(
            primary = tokens.tintBlue,
            onPrimary = Color.White,
            background = tokens.groupedBackground,
            surface = tokens.cardSurface,
            surfaceContainerHigh = tokens.cardSurface,
            surfaceContainer = tokens.cardSurface,
            onBackground = tokens.labelPrimary,
            onSurface = tokens.labelPrimary,
            outline = tokens.separator,
            error = tokens.tintRed,
        )
    } else {
        lightColorScheme(
            primary = tokens.tintBlue,
            onPrimary = Color.White,
            background = tokens.groupedBackground,
            surface = tokens.cardSurface,
            surfaceContainerHigh = tokens.cardSurface,
            surfaceContainer = tokens.cardSurface,
            onBackground = tokens.labelPrimary,
            onSurface = tokens.labelPrimary,
            outline = tokens.separator,
            error = tokens.tintRed,
        )
    }

    CompositionLocalProvider(LocalOpenLensColors provides tokens) {
        MaterialTheme(
            colorScheme = m3Scheme,
            typography = OpenLensTypography,
            content = content,
        )
    }
}
