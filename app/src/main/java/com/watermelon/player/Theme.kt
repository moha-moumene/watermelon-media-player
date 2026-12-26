package com.watermelon.player

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

enum class UiStyle(val label: String, val blurb: String) {
    CLASSIC("🍉 Classic Slice+", "Light cream, melon red (default)"),
    JUICY("🌙 Juicy dark", "Dark, easy on the eyes at night"),
    CAR("🚗 Car mode", "Dark, high contrast, extra large controls")
}

/** Palette of the active style. Set once before the UI tree is (re)built, see [WatermelonTheme]. */
object Pal {
    var melon = Color(0xFFFF4D5E); var rind = Color(0xFF2E9E3F); var ink = Color(0xFF2B1B17)
    var bg = Color(0xFFFFF6F3); var surf = Color.White; var pink = Color(0xFFFFE0E4); var mint = Color(0xFFDDF5DF)
    var muted = Color.Gray; var dark = false

    fun apply(s: UiStyle) {
        when (s) {
            UiStyle.CLASSIC -> { melon = Color(0xFFFF4D5E); rind = Color(0xFF2E9E3F); ink = Color(0xFF2B1B17); bg = Color(0xFFFFF6F3)
                surf = Color.White; pink = Color(0xFFFFE0E4); mint = Color(0xFFDDF5DF); muted = Color.Gray; dark = false }
            UiStyle.JUICY -> { melon = Color(0xFFFF5C6C); rind = Color(0xFF4CD964); ink = Color(0xFFFFF1EE); bg = Color(0xFF14100F)
                surf = Color(0xFF241B1A); pink = Color(0xFF3A2326); mint = Color(0xFF1F3A25); muted = Color(0xFFB8A5A2); dark = true }
            UiStyle.CAR -> { melon = Color(0xFFFF4D5E); rind = Color(0xFF5CE070); ink = Color.White; bg = Color.Black
                surf = Color(0xFF1C1C1C); pink = Color(0xFF3D1F24); mint = Color(0xFF1E3D24); muted = Color(0xFFD0D0D0); dark = true }
        }
    }
}

val MelonRed get() = Pal.melon
val RindGreen get() = Pal.rind
val Seed get() = Pal.ink
val Cream get() = Pal.bg
val Surf get() = Pal.surf
val Muted get() = Pal.muted
val PinkTint get() = Pal.pink
val MintTint get() = Pal.mint

@Composable
fun WatermelonTheme(style: UiStyle, content: @Composable () -> Unit) {
    Pal.apply(style)
    val d = LocalDensity.current
    val dens = if (style == UiStyle.CAR) Density(d.density * 1.15f, d.fontScale * 1.3f) else d
    key(style) {
        CompositionLocalProvider(LocalDensity provides dens) {
            MaterialTheme(
                colorScheme = (if (Pal.dark) darkColorScheme() else lightColorScheme()).copy(
                    primary = MelonRed, onPrimary = Color.White, primaryContainer = PinkTint, onPrimaryContainer = Seed,
                    secondary = RindGreen, onSecondary = Color.White, secondaryContainer = MintTint, onSecondaryContainer = Seed,
                    background = Cream, onBackground = Seed, surface = Surf, onSurface = Seed,
                    surfaceVariant = PinkTint, onSurfaceVariant = Seed, outline = RindGreen,
                    surfaceContainerHigh = Surf, surfaceContainer = Surf, surfaceContainerHighest = Surf
                ),
                shapes = Shapes(small = RoundedCornerShape(14.dp), medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(28.dp)),
                content = content
            )
        }
    }
}
