package com.sambhavjain.gallery

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

val Brand = Color(0xFFF2674A)
val BrandTeal = Color(0xFF22B59A)

private val Light = lightColorScheme(
    primary = Color(0xFFF2674A), onPrimary = Color.White, primaryContainer = Color(0xFFFFDACE), onPrimaryContainer = Color(0xFF5A1A0C),
    secondary = Color(0xFF22B59A), onSecondary = Color.White, secondaryContainer = Color(0xFFCDF3E9), tertiary = Color(0xFFE8A91F),
    background = Color(0xFFFFF2EA), onBackground = Color(0xFF4A2A22), surface = Color(0xFFFFF8F3), onSurface = Color(0xFF4A2A22),
    surfaceVariant = Color(0xFFFBE3D6), onSurfaceVariant = Color(0xFF8A6A5E), outline = Color(0xFFE2C5B6), outlineVariant = Color(0xFFF1DCD0),
    surfaceContainer = Color(0xFFFFF8F3), surfaceContainerHigh = Color(0xFFFFFAF6), surfaceContainerHighest = Color(0xFFFFFAF6), error = Color(0xFFD93B3B),
)
private val Dark = darkColorScheme(
    primary = Color(0xFFB9A6FF), onPrimary = Color(0xFF2A1485), primaryContainer = Color(0xFF42309F), onPrimaryContainer = Color(0xFFE6DEFF),
    secondary = Color(0xFF5ED8E6), tertiary = Color(0xFFFF8AB0),
    background = Color(0xFF0E1018), surface = Color(0xFF0E1018), surfaceVariant = Color(0xFF23242F),
    surfaceContainer = Color(0xFF181A24), surfaceContainerHigh = Color(0xFF212330),
)

@Composable
fun GalleryTheme(content: @Composable () -> Unit) {
    val dark = false
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && Prefs.dynamicColor -> if (dark) dynamicLightColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> Dark
        else -> Light.copy(primary = Look.accent)
    }
    MaterialTheme(colorScheme = scheme, shapes = Shapes(extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(18.dp), medium = RoundedCornerShape(24.dp), large = RoundedCornerShape(30.dp), extraLarge = RoundedCornerShape(36.dp)), content = content)
}
