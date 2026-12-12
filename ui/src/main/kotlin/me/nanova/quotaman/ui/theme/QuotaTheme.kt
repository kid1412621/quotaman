package me.nanova.quotaman.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

object MdSpacing {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 16.dp
    val md = 24.dp
    val lg = 32.dp
    val xl = 48.dp
}

private val light = lightColorScheme(
    primary = Color(0xFF5846A6), onPrimary = Color.White,
    primaryContainer = Color(0xFFE8DEFF), onPrimaryContainer = Color(0xFF25155D),
    secondary = Color(0xFF625780), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEAE0FC), onSecondaryContainer = Color(0xFF251D3E),
    tertiary = Color(0xFF366654), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFBCEBD5), onTertiaryContainer = Color(0xFF102F24),
    background = Color(0xFFFBF8FF), onBackground = Color(0xFF1F1B2B),
    surface = Color(0xFFFBF8FF), onSurface = Color(0xFF1F1B2B),
    surfaceContainerLow = Color(0xFFF5F0FC), surfaceContainer = Color(0xFFEFE9F7),
    surfaceContainerHigh = Color(0xFFE9E3F1), surfaceContainerHighest = Color(0xFFE3DDED),
    surfaceContainerLowest = Color.White, surfaceVariant = Color(0xFFE8E1F1),
    onSurfaceVariant = Color(0xFF4A4558), outlineVariant = Color(0xFFCAC3D4),
)

private val dark = darkColorScheme(
    primary = Color(0xFFCEBFFF), onPrimary = Color(0xFF36246F),
    primaryContainer = Color(0xFF49358B), onPrimaryContainer = Color(0xFFE8DEFF),
    secondary = Color(0xFFD0C3ED), onSecondary = Color(0xFF35294E),
    secondaryContainer = Color(0xFF4B3F65), onSecondaryContainer = Color(0xFFEAE0FC),
    tertiary = Color(0xFFA1CFB9), onTertiary = Color(0xFF13372B),
    tertiaryContainer = Color(0xFF244F40), onTertiaryContainer = Color(0xFFBCEBD5),
    background = Color(0xFF15121D), onBackground = Color(0xFFE9E2F3),
    surface = Color(0xFF15121D), onSurface = Color(0xFFE9E2F3),
    surfaceContainerLow = Color(0xFF1D1927), surfaceContainer = Color(0xFF221E2C),
    surfaceContainerHigh = Color(0xFF2C2737), surfaceContainerHighest = Color(0xFF373241),
    surfaceContainerLowest = Color(0xFF100E17), surfaceVariant = Color(0xFF494355),
    onSurfaceVariant = Color(0xFFCEC5D8), outlineVariant = Color(0xFF494355),
)

private val base = Typography()
private val typography = Typography(
    displayLarge = base.displayLarge.copy(fontWeight = FontWeight.Black),
    displayMedium = base.displayMedium.copy(fontWeight = FontWeight.Black),
    displaySmall = base.displaySmall.copy(fontWeight = FontWeight.ExtraBold),
    headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.ExtraBold),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.Bold),
    titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    labelMedium = base.labelMedium.copy(fontWeight = FontWeight.SemiBold),
    labelSmall = base.labelSmall.copy(fontWeight = FontWeight.SemiBold),
)

@Composable
fun QuotaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= 31 && darkTheme -> dynamicDarkColorScheme(context)
        dynamicColor && Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
        darkTheme -> dark
        else -> light
    }
    MaterialExpressiveTheme(
        colorScheme = colors,
        typography = typography,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(4.dp),
            small = RoundedCornerShape(8.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp),
            extraLarge = RoundedCornerShape(28.dp),
        ),
        content = content,
    )
}
