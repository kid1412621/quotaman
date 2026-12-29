package me.nanova.quotaman.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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

// Porcelain uses the logo indigo and porcelain directly. Coral has darker and
// lighter tones for legible labels and progress indicators on each surface.
private val indigo = Color(0xFF3743AD)
private val porcelain = Color(0xFFE6ECFF)


private val light = lightColorScheme(
    primary = indigo, onPrimary = Color.White,
    primaryContainer = porcelain, onPrimaryContainer = Color(0xFF16216F),
    inversePrimary = Color(0xFFBBC3FF),
    secondary = Color(0xFF47577E), onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE5FF), onSecondaryContainer = Color(0xFF1E305B),
    tertiary = Color(0xFFA6341D), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDBD2), onTertiaryContainer = Color(0xFF641807),
    background = Color(0xFFFAFAFF), onBackground = Color(0xFF191C2C),
    surface = Color(0xFFFAFAFF), onSurface = Color(0xFF191C2C),
    surfaceDim = Color(0xFFD9DCEA), surfaceBright = Color(0xFFFAFAFF),
    surfaceContainerLow = Color(0xFFF1F4FF), surfaceContainer = Color(0xFFEBEFFF),
    surfaceContainerHigh = Color(0xFFE4E9FA), surfaceContainerHighest = Color(0xFFDCE2F5),
    surfaceContainerLowest = Color.White, surfaceVariant = Color(0xFFE1E5F5),
    onSurfaceVariant = Color(0xFF42475D), outline = Color(0xFF70758C),
    outlineVariant = Color(0xFFC3C8DD), surfaceTint = indigo,
    error = Color(0xFFBA1A1A), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    inverseSurface = Color(0xFF2D3145), inverseOnSurface = Color(0xFFF0F2FF),
    primaryFixed = porcelain, primaryFixedDim = Color(0xFFBBC3FF),
    onPrimaryFixed = Color(0xFF10165B), onPrimaryFixedVariant = Color(0xFF2D389A),
    secondaryFixed = Color(0xFFDCE5FF), secondaryFixedDim = Color(0xFFBAC9F0),
    onSecondaryFixed = Color(0xFF102144), onSecondaryFixedVariant = Color(0xFF34456B),
    tertiaryFixed = Color(0xFFFFDBD2), tertiaryFixedDim = Color(0xFFFFB4A2),
    onTertiaryFixed = Color(0xFF400B00), onTertiaryFixedVariant = Color(0xFF83250F),
)

private val dark = darkColorScheme(
    primary = light.inversePrimary, onPrimary = Color(0xFF182378),
    primaryContainer = Color(0xFF2D3895), onPrimaryContainer = porcelain,
    inversePrimary = indigo,
    secondary = light.secondaryFixedDim, onSecondary = Color(0xFF1E305B),
    secondaryContainer = Color(0xFF34456B), onSecondaryContainer = light.secondaryContainer,
    tertiary = light.tertiaryFixedDim, onTertiary = Color(0xFF5F1605),
    tertiaryContainer = Color(0xFF75240F), onTertiaryContainer = light.tertiaryContainer,
    background = Color(0xFF101321), onBackground = Color(0xFFE5E8FA),
    surface = Color(0xFF101321), onSurface = Color(0xFFE5E8FA),
    surfaceDim = Color(0xFF101321), surfaceBright = Color(0xFF363B50),
    surfaceContainerLow = Color(0xFF181C2D), surfaceContainer = Color(0xFF1E2234),
    surfaceContainerHigh = Color(0xFF272C40), surfaceContainerHighest = Color(0xFF32374E),
    surfaceContainerLowest = Color(0xFF0A0D18), surfaceVariant = Color(0xFF40465D),
    onSurfaceVariant = Color(0xFFC3C8DD), outline = Color(0xFF8D94AF),
    outlineVariant = Color(0xFF434960), surfaceTint = light.inversePrimary,
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFE5E8FA), inverseOnSurface = Color(0xFF272C40),
    primaryFixed = light.primaryFixed, primaryFixedDim = light.primaryFixedDim,
    onPrimaryFixed = light.onPrimaryFixed, onPrimaryFixedVariant = light.onPrimaryFixedVariant,
    secondaryFixed = light.secondaryFixed, secondaryFixedDim = light.secondaryFixedDim,
    onSecondaryFixed = light.onSecondaryFixed, onSecondaryFixedVariant = light.onSecondaryFixedVariant,
    tertiaryFixed = light.tertiaryFixed, tertiaryFixedDim = light.tertiaryFixedDim,
    onTertiaryFixed = light.onTertiaryFixed, onTertiaryFixedVariant = light.onTertiaryFixedVariant,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val base = Typography()
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val typography = Typography(
    displayLargeEmphasized = base.displayLargeEmphasized.copy(fontWeight = FontWeight.Black),
    displayMediumEmphasized = base.displayMediumEmphasized.copy(fontWeight = FontWeight.Black),
    displaySmallEmphasized = base.displaySmallEmphasized.copy(fontWeight = FontWeight.ExtraBold),
    headlineLargeEmphasized = base.headlineLargeEmphasized.copy(fontWeight = FontWeight.ExtraBold),
    headlineMediumEmphasized = base.headlineMediumEmphasized.copy(fontWeight = FontWeight.Bold),
    headlineSmallEmphasized = base.headlineSmallEmphasized.copy(fontWeight = FontWeight.Bold),
    titleLargeEmphasized = base.titleLargeEmphasized.copy(fontWeight = FontWeight.Bold),
    titleMediumEmphasized = base.titleMediumEmphasized.copy(fontWeight = FontWeight.Bold),
    titleSmallEmphasized = base.titleSmallEmphasized.copy(fontWeight = FontWeight.SemiBold),
    labelLargeEmphasized = base.labelLargeEmphasized.copy(fontWeight = FontWeight.SemiBold),
    labelMediumEmphasized = base.labelMediumEmphasized.copy(fontWeight = FontWeight.SemiBold),
    labelSmallEmphasized = base.labelSmallEmphasized.copy(fontWeight = FontWeight.SemiBold),
)

@Composable
fun QuotaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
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
