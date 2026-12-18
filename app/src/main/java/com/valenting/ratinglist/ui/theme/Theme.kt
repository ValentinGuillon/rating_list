package com.valenting.ratinglist.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LocalRatingListColors = staticCompositionLocalOf { LightRatingListColors }

object RatingListTokens {
    val colors: RatingListColors
        @Composable
        @ReadOnlyComposable
        get() = LocalRatingListColors.current
}

private fun materialColors(colors: RatingListColors, dark: Boolean) =
    (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = colors.primary,
        onPrimary = colors.onPrimary,
        primaryContainer = colors.card,
        onPrimaryContainer = colors.text,
        secondary = colors.secondary,
        onSecondary = colors.onPrimary,
        secondaryContainer = colors.standardButton,
        onSecondaryContainer = colors.text,
        tertiary = colors.secondary,
        onTertiary = colors.onPrimary,
        tertiaryContainer = colors.input,
        onTertiaryContainer = colors.text,
        background = colors.background,
        onBackground = colors.text,
        surface = colors.background,
        onSurface = colors.text,
        surfaceVariant = colors.input,
        onSurfaceVariant = colors.text,
        surfaceContainerLowest = colors.background,
        surfaceContainerLow = colors.input,
        surfaceContainer = colors.bar,
        surfaceContainerHigh = colors.bar,
        surfaceContainerHighest = colors.standardButton,
        surfaceDim = colors.background,
        surfaceBright = colors.input,
        outline = colors.border,
        outlineVariant = colors.border,
        error = colors.duplicate,
        onError = if (dark) colors.onPrimary else Color.White,
        errorContainer = colors.input,
        onErrorContainer = colors.duplicate,
        inverseSurface = if (dark) LightRatingListColors.background else DarkRatingListColors.background,
        inverseOnSurface = if (dark) LightRatingListColors.text else DarkRatingListColors.text,
        inversePrimary = if (dark) LightRatingListColors.text else DarkRatingListColors.primary,
        surfaceTint = colors.primary,
    )

private val RatingListShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
)

/** Dynamic system colours are deliberately not used: the approved palette is fixed. */
@Composable
fun RatingListTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkRatingListColors else LightRatingListColors
    CompositionLocalProvider(LocalRatingListColors provides colors) {
        MaterialTheme(
            colorScheme = materialColors(colors, darkTheme),
            typography = Typography,
            shapes = RatingListShapes,
            content = content,
        )
    }
}
