package com.miniwhatnot.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Lime = Color(0xFFB8F35A)
val Ink = Color(0xFF0E0F13)
val Panel = Color(0xFF171920)
val Panel2 = Color(0xFF1E2129)
val Line = Color(0xFF2A2E38)
val Muted = Color(0xFF8B91A1)
val Danger = Color(0xFFF87171)
val Warn = Color(0xFFFB923C)
val Info = Color(0xFF60A5FA)
val LiveRed = Color(0xFFEF4444)

@Composable
fun MiniWhatnotTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Lime, onPrimary = Color(0xFF11140B),
            background = Ink, onBackground = Color(0xFFECEEF3),
            surface = Panel, onSurface = Color(0xFFECEEF3),
            surfaceVariant = Panel2, onSurfaceVariant = Muted,
            outline = Line, error = Danger,
        ),
        content = content,
    )
}
