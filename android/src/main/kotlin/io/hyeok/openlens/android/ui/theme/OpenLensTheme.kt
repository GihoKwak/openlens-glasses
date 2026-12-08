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

/**
 * Apple HIG / iOS-native calm visual tokens so Android Compose and future iOS SwiftUI
 * share an identical, understated companion aesthetic.
 */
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
    val tintGreen: Color,
    val tintOrange: Color,
    val tintRed: Color,
    val pillBackground: Color,
    val floatingBarBg: Color,
)

private val LightTokens = OpenLensColors(
    groupedBackground = Color(0xFFF2F2F7),
    cardSurface = Color(0xFFFFFFFF),
    elevatedSurface = Color(0xFFFFFFFF),
    separator = Color(0x1F3C3C43),
    labelPrimary = Color(0xFF000000),
    labelSecondary = Color(0x993C3C43),
    labelTertiary = Color(0x663C3C43),
    tintBlue = Color(0xFF007AFF),
    tintGreen = Color(0xFF34C759),
    tintOrange = Color(0xFFFF9500),
    tintRed = Color(0xFFFF3B30),
    pillBackground = Color(0x14767680),
    floatingBarBg = Color(0xEBFFFFFF),
)

private val DarkTokens = OpenLensColors(
    groupedBackground = Color(0xFF000000),
    cardSurface = Color(0xFF1C1C1E),
    elevatedSurface = Color(0xFF2C2C2E),
    separator = Color(0x47545458),
    labelPrimary = Color(0xFFFFFFFF),
    labelSecondary = Color(0x99EBEBF5),
    labelTertiary = Color(0x66EBEBF5),
    tintBlue = Color(0xFF0A84FF),
    tintGreen = Color(0xFF30D158),
    tintOrange = Color(0xFFFF9F0A),
    tintRed = Color(0xFFFF453A),
    pillBackground = Color(0x3D767680),
    floatingBarBg = Color(0xEB1C1C1E),
)

val LocalOpenLensColors = staticCompositionLocalOf { LightTokens }

private val OpenLensTypography = Typography(
    headlineLarge = TextStyle(
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.15).sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.1.sp,
    ),
    labelSmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.2.sp,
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
