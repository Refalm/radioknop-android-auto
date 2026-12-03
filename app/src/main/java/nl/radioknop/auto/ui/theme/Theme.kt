package nl.radioknop.auto.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightColors = lightColorScheme(
    primary = Color(0xFF1B3B5A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E3F0),
    onPrimaryContainer = Color(0xFF0B2238),
    secondary = Color(0xFFC84B09),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDBCC),
    onSecondaryContainer = Color(0xFF3A1300),
    background = Color(0xFFF8F9FA),
    onBackground = Color(0xFF1A1C1E),
    surface = Color(0xFFF8F9FA),
    onSurface = Color(0xFF1A1C1E),
    surfaceVariant = Color(0xFFE7ECF2),
    onSurfaceVariant = Color(0xFF42474E)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFA8C8E8),
    onPrimary = Color(0xFF0A243C),
    primaryContainer = Color(0xFF1B3B5A),
    onPrimaryContainer = Color(0xFFD6E3F0),
    secondary = Color(0xFFFFB596),
    onSecondary = Color(0xFF5A1D00),
    secondaryContainer = Color(0xFF832E00),
    onSecondaryContainer = Color(0xFFFFDBCC),
    background = Color(0xFF121417),
    onBackground = Color(0xFFE3E6EA),
    surface = Color(0xFF121417),
    onSurface = Color(0xFFE3E6EA),
    surfaceVariant = Color(0xFF1E242B),
    onSurfaceVariant = Color(0xFFC2C7CE)
)

@Composable
fun RadioknopTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
