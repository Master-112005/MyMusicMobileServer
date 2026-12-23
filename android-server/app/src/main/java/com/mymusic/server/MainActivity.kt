package com.mymusic.server

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color as ComposeColor

object HomeTunesPalette {
    val background = ComposeColor(0xFF0B0F16)
    val card = ComposeColor(0xFF151B26)
    val cardBorder = ComposeColor(0xFF232C3D)
    val accent = ComposeColor(0xFF34D399)
    val accentSoft = ComposeColor(0xFF10291F)
    val textPrimary = ComposeColor(0xFFF1F5F9)
    val textSecondary = ComposeColor(0xFF94A3B8)
    val danger = ComposeColor(0xFFF87171)
    val dangerSoft = ComposeColor(0xFF2A1417)
    val warning = ComposeColor(0xFFFBBF24)
    val warningSoft = ComposeColor(0xFF2A2112)
    val blue = ComposeColor(0xFF60A5FA)
    val blueSoft = ComposeColor(0xFF132238)
}

private val HomeTunesColors = darkColorScheme(
    primary = HomeTunesPalette.accent,
    onPrimary = ComposeColor(0xFF052E22),
    primaryContainer = HomeTunesPalette.accentSoft,
    onPrimaryContainer = HomeTunesPalette.accent,
    background = HomeTunesPalette.background,
    onBackground = HomeTunesPalette.textPrimary,
    surface = HomeTunesPalette.card,
    onSurface = HomeTunesPalette.textPrimary,
    surfaceVariant = HomeTunesPalette.cardBorder,
    onSurfaceVariant = HomeTunesPalette.textSecondary,
    outline = HomeTunesPalette.cardBorder,
    error = HomeTunesPalette.danger,
    onError = ComposeColor(0xFF450A0A),
)

@Composable
fun HomeTunesTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = HomeTunesColors,
        content = content,
    )
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            HomeTunesTheme {
                HomeTunesScreen()
            }
        }
    }
}
