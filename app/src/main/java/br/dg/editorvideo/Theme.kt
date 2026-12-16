package br.dg.editorvideo

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Tema dg.engenhar.ia: laranja terracota sobre cinza-escuro; teal da Coelho Guedes como apoio.
val Bg = Color(0xFF1A1F23)
val PanelBg = Color(0xFF232A30)
val PanelHi = Color(0xFF2D363E)
val Terra = Color(0xFFD9774F)
val Teal = Color(0xFF1B7F7F)
val TextHi = Color(0xFFE8EBF0)
val TextLo = Color(0xFF8B949E)
val AudioCol = Color(0xFF6B5BD6)

private val scheme = darkColorScheme(
    primary = Terra,
    onPrimary = Color(0xFF2A1208),
    secondary = Teal,
    background = Bg,
    surface = PanelBg,
    onBackground = TextHi,
    onSurface = TextHi,
    surfaceVariant = PanelHi,
    onSurfaceVariant = TextLo,
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
