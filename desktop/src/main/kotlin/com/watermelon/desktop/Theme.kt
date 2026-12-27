package com.watermelon.desktop

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// "Classic Slice" theme, same palette as the Android app.
val MelonRed = Color(0xFFFF4D5E)
val RindGreen = Color(0xFF2E9E3F)
val Seed = Color(0xFF2B1B17)
val Cream = Color(0xFFFFF6F3)
val PinkTint = Color(0xFFFFE0E4)
val MintTint = Color(0xFFDDF5DF)

@Composable
fun WatermelonTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = lightColorScheme(
        primary = MelonRed, onPrimary = Color.White, primaryContainer = PinkTint, onPrimaryContainer = Seed,
        secondary = RindGreen, onSecondary = Color.White, secondaryContainer = MintTint, onSecondaryContainer = Seed,
        background = Cream, onBackground = Seed, surface = Color.White, onSurface = Seed,
        surfaceVariant = PinkTint, onSurfaceVariant = Seed, outline = RindGreen
    ),
    shapes = Shapes(small = RoundedCornerShape(14.dp), medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(28.dp)),
    content = content
)
