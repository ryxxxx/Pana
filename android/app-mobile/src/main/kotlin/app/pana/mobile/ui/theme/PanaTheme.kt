package app.pana.mobile.ui.theme

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette

/**
 * Locked AMOLED base palette + warm terracotta-coral fallback accent (#E88778).
 * Dynamically computes `accentFg` by perceptual luminance so primary controls
 * always maintain crisp WCAG contrast against bright or saturated album accents.
 */
@Immutable
data class PanaColors(
    val bg: Color = Color(0xFF000000),
    val surface: Color = Color(0xFF111114),
    val chrome: Color = Color(0xFF0A0A0C),
    val border: Color = Color(0xFF222228),
    val text: Color = Color(0xFFFFFFFF),
    val muted: Color = Color(0xFF8A8A94),
    val disabled: Color = Color(0xFF484852),
    val accent: Color = Color(0xFFE88778),
    val accentFg: Color = Color(0xFF0A0A0C)
) {
    val accentSoft: Color
        get() = accent.copy(alpha = 0.16f)
}

val DefaultPanaFallbackAccent = Color(0xFFE88778)

val LocalPanaColors = staticCompositionLocalOf { PanaColors() }

/** Soft rounded corners (10dp–14dp) locked for Pana. */
val PanaShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(14.dp)
)

object AlbumAccentExtractor {

    /**
     * Extracts a vibrant accent from an album cover bitmap with perceptual guardrails:
     * - Low-saturation/monochrome covers fall back to #E88778 so buttons stay unmistakable.
     * - Dark swatches are lifted to L >= 0.60 so active controls pop cleanly on #000000.
     */
    fun extractAccentOrFallback(
        bitmap: Bitmap?,
        fallback: Color = DefaultPanaFallbackAccent
    ): Color {
        if (bitmap == null) return fallback
        val palette = Palette.from(bitmap).maximumColorCount(16).generate()
        val rawRgb = palette.vibrantSwatch?.rgb
            ?: palette.lightVibrantSwatch?.rgb
            ?: palette.mutedSwatch?.rgb
            ?: palette.dominantSwatch?.rgb
            ?: return fallback

        return clampForAmoledLegibility(Color(rawRgb), fallback)
    }

    fun clampForAmoledLegibility(
        candidate: Color,
        fallback: Color = DefaultPanaFallbackAccent
    ): Color {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(candidate.toArgb(), hsl)
        val saturation = hsl[1]
        if (saturation < 0.14f) {
            return fallback
        }
        hsl[1] = saturation.coerceIn(0.32f, 0.78f)
        hsl[2] = hsl[2].coerceIn(0.60f, 0.74f)
        return Color(ColorUtils.HSLToColor(hsl))
    }

    fun foregroundForAccent(accent: Color): Color {
        val luminance = ColorUtils.calculateLuminance(accent.toArgb())
        return if (luminance > 0.34) Color(0xFF0A0A0C) else Color(0xFFFFFFFF)
    }
}

@Composable
fun PanaTheme(
    dynamicAccent: Color = DefaultPanaFallbackAccent,
    content: @Composable () -> Unit
) {
    val animatedAccent by animateColorAsState(
        targetValue = dynamicAccent,
        animationSpec = tween(durationMillis = 420),
        label = "pana_dynamic_accent"
    )
    val animatedAccentFg by animateColorAsState(
        targetValue = AlbumAccentExtractor.foregroundForAccent(animatedAccent),
        animationSpec = tween(durationMillis = 280),
        label = "pana_dynamic_accent_fg"
    )

    val panaColors = PanaColors(accent = animatedAccent, accentFg = animatedAccentFg)

    val materialScheme = darkColorScheme(
        primary = panaColors.accent,
        onPrimary = panaColors.accentFg,
        background = panaColors.bg,
        onBackground = panaColors.text,
        surface = panaColors.surface,
        onSurface = panaColors.text,
        surfaceVariant = panaColors.chrome,
        onSurfaceVariant = panaColors.muted,
        outline = panaColors.border
    )

    CompositionLocalProvider(LocalPanaColors provides panaColors) {
        MaterialTheme(
            colorScheme = materialScheme,
            shapes = PanaShapes,
            content = content
        )
    }
}
