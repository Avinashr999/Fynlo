package app.fynlo.ui.theme

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.core.view.WindowCompat
import androidx.compose.ui.unit.dp

// -- Graphite + Fynlo Light - Light -------------------------------------------------
internal val LightColorScheme = lightColorScheme(
    primary                  = LedgerBlue,
    onPrimary                = Color.White,
    primaryContainer         = Color(0xFFE3F3ED),
    onPrimaryContainer       = Color(0xFF064F42),
    secondary                = LedgerBlue,
    onSecondary              = Color.White,
    secondaryContainer       = Color(0xFFE3F3ED),
    onSecondaryContainer     = Color(0xFF064F42),
    tertiary                 = SemanticBlue,
    onTertiary               = Color.White,
    background               = LightBackground,
    onBackground             = Carbon900,
    surface                  = LightSurface,
    onSurface                = Carbon900,
    surfaceVariant           = Color(0xFFEBEEF4),
    onSurfaceVariant         = Carbon600,
    surfaceContainer         = Color(0xFFEDF0F5),
    surfaceContainerHigh     = Color(0xFFE8EBF1),
    surfaceContainerHighest  = Color(0xFFDFE4ED),
    surfaceContainerLow      = Color(0xFFF1F3F4),
    surfaceContainerLowest   = Color.White,
    outline                  = Color(0xFF727B87),
    outlineVariant           = Carbon200,
    error                    = Color(0xFFB32640),
    onError                  = Color.White,
    inverseSurface           = Carbon900,
    inverseOnSurface         = Carbon50,
    inversePrimary           = LedgerBlueDark,
    scrim                    = Color.Black
)

// -- Graphite + Fynlo Light - Dark --------------------------------------------------
internal val DarkColorScheme = darkColorScheme(
    primary                  = LedgerBlueDark,
    onPrimary                = Carbon950,
    primaryContainer         = Color(0xFF15453B),
    onPrimaryContainer       = Color(0xFFD2F8EA),
    secondary                = LedgerBlueDark,
    onSecondary              = Carbon950,
    secondaryContainer       = Color(0xFF15453B),
    onSecondaryContainer     = Color(0xFFD2F8EA),
    tertiary                 = Color(0xFF9EDCCD),
    onTertiary               = Carbon950,
    background               = DarkBackground,
    onBackground             = Color(0xFFF3F5F7),
    surface                  = DarkSurface,
    onSurface                = Color(0xFFF3F5F7),
    surfaceVariant           = Color(0xFF2A3038),
    onSurfaceVariant         = Color(0xFFBDC6D0),
    surfaceContainer         = Color(0xFF23272C),
    surfaceContainerHigh     = Color(0xFF2C3138),
    surfaceContainerHighest  = Color(0xFF353B44),
    surfaceContainerLow      = Color(0xFF1D2024),
    surfaceContainerLowest   = Color(0xFF1B2230),
    outline                  = Color(0xFF8995A2),
    outlineVariant           = Color(0xFF48515A),
    error                    = Color(0xFFFFAAB5),
    onError                  = Color(0xFF690005),
    errorContainer           = Color(0xFF4A1719),
    onErrorContainer         = Color(0xFFFFDAD6),
    inverseSurface           = Color(0xFFE5ECE7),
    inverseOnSurface         = Carbon900,
    inversePrimary           = LedgerBlue,
    scrim                    = Color.Black
)

private val FynloShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

@Composable
fun FynloTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        ThemeController.darkModeOverride == true  -> DarkColorScheme
        ThemeController.darkModeOverride == false -> LightColorScheme
        darkTheme                                  -> DarkColorScheme
        else                                       -> LightColorScheme
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context as? ComponentActivity ?: return@SideEffect
            val systemBarColor = colorScheme.background.toArgb()
            val useDarkIcons = colorScheme.background == LightBackground
            activity.enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.auto(
                    lightScrim = systemBarColor,
                    darkScrim = systemBarColor,
                    detectDarkMode = { !useDarkIcons }
                ),
                navigationBarStyle = SystemBarStyle.auto(
                    lightScrim = systemBarColor,
                    darkScrim = systemBarColor,
                    detectDarkMode = { !useDarkIcons }
                )
            )
            WindowCompat.getInsetsController(activity.window, view).apply {
                isAppearanceLightStatusBars = useDarkIcons
                isAppearanceLightNavigationBars = useDarkIcons
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography  = Typography,
        shapes      = FynloShapes,
        content     = content
    )
}
