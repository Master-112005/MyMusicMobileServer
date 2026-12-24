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

/** Black-glass colours shared by Compose and the system bars. */
object MyMusicPalette {
    val background = ComposeColor(0xFF171717)
    val ink = ComposeColor(0xFFF9F9F9)
    val muted = ComposeColor(0x9CF2F2F2)
    val faint = ComposeColor(0x66F2F2F2)
    val line = ComposeColor(0x2BFFFFFF)
    val lineSoft = ComposeColor(0x1AFFFFFF)
    val fill = ComposeColor(0x13FFFFFF)
    val fillSoft = ComposeColor(0x0BFFFFFF)
    val on = ComposeColor(0x24FFFFFF)
    val cardTop = ComposeColor(0x12FFFFFF)
    val cardBottom = ComposeColor(0x09FFFFFF)
    val green = ComposeColor(0xFF4ADE80)
    val amber = ComposeColor(0xFFFBBF24)
    val red = ComposeColor(0xFFF87171)
    val redSoft = ComposeColor(0xFFFECACA)
    val blue = ComposeColor(0xFF60A5FA)
    val violet = ComposeColor(0xFFA78BFA)
    val dotMuted = ComposeColor(0xFF959595)
    val modal = ComposeColor(0xFF232323)
    val primaryTop = ComposeColor(0xFFFFFFFF)
    val primaryBottom = ComposeColor(0xFFE9E9E9)
    val primaryText = ComposeColor(0xFF1C1C1C)
    val dangerSoft = ComposeColor(0x29F87171)
    val amberSoft = ComposeColor(0x12FBBF24)
}

private val MyMusicColors = darkColorScheme(
    primary = MyMusicPalette.ink,
    onPrimary = MyMusicPalette.primaryText,
    primaryContainer = MyMusicPalette.on,
    onPrimaryContainer = MyMusicPalette.ink,
    background = MyMusicPalette.background,
    onBackground = MyMusicPalette.ink,
    surface = MyMusicPalette.modal,
    onSurface = MyMusicPalette.ink,
    surfaceVariant = MyMusicPalette.line,
    onSurfaceVariant = MyMusicPalette.muted,
    outline = MyMusicPalette.line,
    error = MyMusicPalette.red,
    onError = ComposeColor(0xFF450A0A),
)

@Composable
fun MyMusicTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MyMusicColors,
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
            MyMusicTheme {
                MyMusicServerScreen()
            }
        }
    }
}
