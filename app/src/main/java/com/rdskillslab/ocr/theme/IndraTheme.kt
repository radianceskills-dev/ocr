@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package com.rdskillslab.ocr.theme

import androidx.annotation.FontRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rdskillslab.ocr.R

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF1A3A5C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E5F7),
    onPrimaryContainer = Color(0xFF0E253D),
    secondary = Color(0xFF475B70),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE1E8F0),
    onSecondaryContainer = Color(0xFF1F2F40),
    tertiary = Color(0xFF9C5B12),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFAE6CC),
    onTertiaryContainer = Color(0xFF3E2102),
    background = Color(0xFFF6F3EC),
    onBackground = Color(0xFF171A1F),
    surface = Color(0xFFF6F3EC),
    onSurface = Color(0xFF171A1F),
    surfaceVariant = Color(0xFFEAE4D8),
    onSurfaceVariant = Color(0xFF565D67),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFBF9F4),
    surfaceContainer = Color(0xFFF0ECE3),
    surfaceContainerHigh = Color(0xFFE7E1D5),
    surfaceContainerHighest = Color(0xFFDDD6C7),
    outline = Color(0xFF838992),
    outlineVariant = Color(0xFFD3CCC0),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    inverseSurface = Color(0xFF1C242E),
    inverseOnSurface = Color(0xFFF2EFE8),
    inversePrimary = Color(0xFF8CC8FF),
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF8CC8FF),
    onPrimary = Color(0xFF0A2440),
    primaryContainer = Color(0xFF1A3C61),
    onPrimaryContainer = Color(0xFFD7E9FF),
    secondary = Color(0xFFAEC0D4),
    onSecondary = Color(0xFF1B2B3B),
    secondaryContainer = Color(0xFF283747),
    onSecondaryContainer = Color(0xFFD9E4F0),
    tertiary = Color(0xFFF5B971),
    onTertiary = Color(0xFF412302),
    tertiaryContainer = Color(0xFF56330C),
    onTertiaryContainer = Color(0xFFFCE4C4),
    background = Color(0xFF0D1116),
    onBackground = Color(0xFFEDE9E0),
    surface = Color(0xFF0D1116),
    onSurface = Color(0xFFEDE9E0),
    surfaceVariant = Color(0xFF1F2630),
    onSurfaceVariant = Color(0xFF9EA6B2),
    surfaceContainerLowest = Color(0xFF090C10),
    surfaceContainerLow = Color(0xFF131820),
    surfaceContainer = Color(0xFF181E27),
    surfaceContainerHigh = Color(0xFF212935),
    surfaceContainerHighest = Color(0xFF2A3442),
    outline = Color(0xFF66707D),
    outlineVariant = Color(0xFF2E3642),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
    inverseSurface = Color(0xFFEDE9E0),
    inverseOnSurface = Color(0xFF171A1F),
    inversePrimary = Color(0xFF1A3A5C),
)

@Immutable
data class IndraExtendedColors(
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val mathSurface: Color,
    val codeSurface: Color,
    val tableHeaderBg: Color,
    val tableRowAlt: Color,
    val tableBorder: Color,
    val atmosphereTop: Color,
    val atmosphereBottom: Color,
    val overlayHeader: Color,
    val overlayTable: Color,
    val overlayList: Color,
    val overlayText: Color,
)

private val LightExtendedColors = IndraExtendedColors(
    success = Color(0xFF1B6E41),
    successContainer = Color(0xFFDDF3E6),
    onSuccessContainer = Color(0xFF0B3B21),
    mathSurface = Color(0xFFF8F4EA),
    codeSurface = Color(0xFFEEE9DF),
    tableHeaderBg = Color(0xFFE7EEF6),
    tableRowAlt = Color(0xFFFAF8F3),
    tableBorder = Color(0xFFD0C9BB),
    atmosphereTop = Color(0xFFEAEFF5),
    atmosphereBottom = Color(0xFFF6F3EC),
    overlayHeader = Color(0xFF9C5B12),
    overlayTable = Color(0xFF1B6E41),
    overlayList = Color(0xFF6D4C9E),
    overlayText = Color(0xFF1A3A5C),
)

private val DarkExtendedColors = IndraExtendedColors(
    success = Color(0xFF7AD69E),
    successContainer = Color(0xFF153A26),
    onSuccessContainer = Color(0xFFC8F5D9),
    mathSurface = Color(0xFF1B212A),
    codeSurface = Color(0xFF161B23),
    tableHeaderBg = Color(0xFF1D2938),
    tableRowAlt = Color(0xFF151B23),
    tableBorder = Color(0xFF313B49),
    atmosphereTop = Color(0xFF111B28),
    atmosphereBottom = Color(0xFF0D1116),
    overlayHeader = Color(0xFFF5B971),
    overlayTable = Color(0xFF7AD69E),
    overlayList = Color(0xFFC5A8F7),
    overlayText = Color(0xFF8CC8FF),
)

val LocalIndraExtendedColors = staticCompositionLocalOf { LightExtendedColors }

private fun variableFontFamily(
    @FontRes resId: Int,
    weight: Int,
    opticalSize: TextUnit? = null,
    vararg extraAxes: FontVariation.Setting,
): FontFamily {
    val settings = buildList {
        add(FontVariation.weight(weight))
        if (opticalSize != null) {
            add(FontVariation.opticalSizing(opticalSize))
        }
        addAll(extraAxes)
    }.toTypedArray()
    return FontFamily(
        Font(
            resId = resId,
            weight = FontWeight(weight),
            variationSettings = FontVariation.Settings(*settings),
        )
    )
}

private fun frauncesStyle(
    size: TextUnit,
    lineHeight: TextUnit,
    weight: Int,
    letterSpacing: TextUnit = 0.sp,
): TextStyle {
    return TextStyle(
        fontFamily = variableFontFamily(
            R.font.fraunces,
            weight = weight,
            opticalSize = size,
            FontVariation.Setting("SOFT", 30f),
            FontVariation.Setting("WONK", 0f),
        ),
        fontWeight = FontWeight(weight),
        fontSize = size,
        lineHeight = lineHeight,
        letterSpacing = letterSpacing,
    )
}

private fun sansStyle(
    size: TextUnit,
    lineHeight: TextUnit,
    weight: Int,
    letterSpacing: TextUnit = 0.sp,
): TextStyle {
    return TextStyle(
        fontFamily = variableFontFamily(R.font.plus_jakarta_sans, weight = weight),
        fontWeight = FontWeight(weight),
        fontSize = size,
        lineHeight = lineHeight,
        letterSpacing = letterSpacing,
    )
}

val IndraMonoFontFamily = FontFamily(
    Font(
        resId = R.font.jetbrains_mono,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(400)),
    ),
    Font(
        resId = R.font.jetbrains_mono,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500)),
    ),
)

val IndraMathFontFamily = FontFamily(
    Font(
        resId = R.font.fraunces,
        weight = FontWeight.Normal,
        style = FontStyle.Normal,
        variationSettings = FontVariation.Settings(
            FontVariation.weight(400),
            FontVariation.Setting("SOFT", 20f),
        ),
    )
)

val IndraTypography = Typography(
    displayLarge = frauncesStyle(40.sp, 46.sp, 600, (-0.5).sp),
    displayMedium = frauncesStyle(34.sp, 40.sp, 600, (-0.3).sp),
    displaySmall = frauncesStyle(28.sp, 34.sp, 600, (-0.2).sp),
    headlineLarge = frauncesStyle(26.sp, 32.sp, 600, (-0.2).sp),
    headlineMedium = frauncesStyle(22.sp, 28.sp, 600, (-0.1).sp),
    headlineSmall = frauncesStyle(20.sp, 26.sp, 600),
    titleLarge = frauncesStyle(19.sp, 25.sp, 600),
    titleMedium = sansStyle(16.sp, 22.sp, 600, 0.1.sp),
    titleSmall = sansStyle(14.sp, 20.sp, 600, 0.1.sp),
    bodyLarge = sansStyle(16.sp, 25.sp, 400),
    bodyMedium = sansStyle(14.sp, 21.sp, 400),
    bodySmall = sansStyle(12.5.sp, 18.sp, 400),
    labelLarge = sansStyle(14.sp, 20.sp, 600, 0.1.sp),
    labelMedium = sansStyle(12.sp, 16.sp, 600, 0.3.sp),
    labelSmall = sansStyle(11.sp, 14.sp, 600, 0.5.sp),
)

val IndraTabularStyle = TextStyle(
    fontFamily = IndraMonoFontFamily,
    fontWeight = FontWeight.Medium,
    fontSize = 12.sp,
    lineHeight = 16.sp,
    fontFeatureSettings = "tnum",
)

val IndraMonoCodeStyle = TextStyle(
    fontFamily = IndraMonoFontFamily,
    fontWeight = FontWeight.Normal,
    fontSize = 12.5.sp,
    lineHeight = 19.sp,
)

val IndraShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

object IndraTheme {
    val extended: IndraExtendedColors
        @Composable get() = LocalIndraExtendedColors.current
}

@Composable
fun IndraOcrTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkColorScheme else LightColorScheme
    val extended = if (darkTheme) DarkExtendedColors else LightExtendedColors
    CompositionLocalProvider(LocalIndraExtendedColors provides extended) {
        MaterialTheme(
            colorScheme = colors,
            typography = IndraTypography,
            shapes = IndraShapes,
            content = content,
        )
    }
}
