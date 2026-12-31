package tw.kuies.block.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Extra semantic colours the product spec needs beyond the Material 3 roles: card borders,
 * highlighted rows, the glowing shield and the amber mode note. Every value has a light and a
 * dark variant so both themes keep the same hierarchy and readable contrast.
 */
@Immutable
data class KuiesExtendedColors(
    val card: Color,
    val cardBorder: Color,
    val cardHighlight: Color,
    val cardHighlightBorder: Color,
    val iconTile: Color,
    val onIconTile: Color,
    val divider: Color,
    val heroButtonContainer: Color,
    val heroButtonContent: Color,
    val heroButtonBorder: Color,
    val shieldGlow: Color,
    val shieldRing: Color,
    val waveBack: Color,
    val waveFront: Color,
    val warning: Color,
    val warningContainer: Color,
    val warningBorder: Color,
    // v0.7.4: 個別 App 防護 is the app's key entry; a cool teal tint separates it from ordinary
    // cards without borrowing the error red or the bright primary start/stop button colour.
    val appEntryContainer: Color,
    val appEntryBorder: Color,
    val appEntryIconTile: Color,
    val appEntryIconTint: Color,
    val appEntryChevron: Color
)

private val LightExtendedColors = KuiesExtendedColors(
    card = Color(0xFFFFFFFF),
    cardBorder = Color(0xFFD6E6E1),
    cardHighlight = Color(0xFFD2F3E9),
    cardHighlightBorder = Color(0xFF0B7A6B),
    iconTile = Color(0xFFD2F3E9),
    onIconTile = Color(0xFF07564B),
    divider = Color(0xFFDCEAE5),
    heroButtonContainer = Color(0xFFD2F3E9),
    heroButtonContent = Color(0xFF053B33),
    heroButtonBorder = Color(0xFF0B7A6B),
    shieldGlow = Color(0x330B7A6B),
    shieldRing = Color(0x550B7A6B),
    waveBack = Color(0xFFDCEFE8),
    waveFront = Color(0xFFC6E6DC),
    warning = Color(0xFF7A5208),
    warningContainer = Color(0xFFFFF4DD),
    warningBorder = Color(0xFFE6D1A1),
    appEntryContainer = Color(0xFFE1F4F1),
    appEntryBorder = Color(0xFF14857C),
    appEntryIconTile = Color(0xFFC4ECE7),
    appEntryIconTint = Color(0xFF06554B),
    appEntryChevron = Color(0xFF0B6B62)
)

private val DarkExtendedColors = KuiesExtendedColors(
    card = Color(0xFF142126),
    cardBorder = Color(0xFF22353B),
    cardHighlight = Color(0xFF143B36),
    cardHighlightBorder = Color(0xFF2ED9BE),
    iconTile = Color(0xFF163B36),
    onIconTile = Color(0xFF45E6C8),
    divider = Color(0xFF1F3136),
    heroButtonContainer = Color(0xFF14423C),
    heroButtonContent = Color(0xFFF4F8F9),
    heroButtonBorder = Color(0xFF45E6C8),
    shieldGlow = Color(0x5545E6C8),
    shieldRing = Color(0x6645E6C8),
    waveBack = Color(0xFF0E2427),
    waveFront = Color(0xFF102C2B),
    warning = Color(0xFFE8BC62),
    warningContainer = Color(0xFF23221C),
    warningBorder = Color(0xFF4A4333),
    appEntryContainer = Color(0xFF123139),
    appEntryBorder = Color(0xFF4FD6E0),
    appEntryIconTile = Color(0xFF1B4650),
    appEntryIconTint = Color(0xFF8CE8F0),
    appEntryChevron = Color(0xFF7FDDE6)
)

val LocalKuiesExtendedColors = staticCompositionLocalOf { LightExtendedColors }

/** Access the extended palette from any screen: `MaterialTheme.kuies.card`. */
val MaterialTheme.kuies: KuiesExtendedColors
    @Composable
    @ReadOnlyComposable
    get() = LocalKuiesExtendedColors.current

private val LightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightOnPrimaryContainer,
    secondary = LightSecondary,
    onSecondary = LightOnSecondary,
    secondaryContainer = LightSecondaryContainer,
    onSecondaryContainer = LightOnSecondaryContainer,
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    secondary = DarkSecondary,
    onSecondary = DarkOnSecondary,
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSecondaryContainer,
    background = DarkBackground,
    onBackground = DarkOnBackground,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer
)

/** Rounded corners everywhere. No animated effects, only static glows. */
private val KuiesBlockShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp)
)

@Composable
fun KuiesBlockTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(
        LocalKuiesExtendedColors provides if (darkTheme) DarkExtendedColors else LightExtendedColors
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
            typography = KuiesBlockTypography,
            shapes = KuiesBlockShapes,
            content = content
        )
    }
}
