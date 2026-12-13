package io.github.goodlight999.eyewear.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// 黒板と白墨。強調色は一色（琥珀）だけ。
private val Board = Color(0xFF1C2326)
private val BoardRaised = Color(0xFF263034)
private val Chalk = Color(0xFFE8E3D8)
private val ChalkDim = Color(0xFF9FA7A3)
private val Amber = Color(0xFFE0A84A)
private val Rust = Color(0xFFD9785B)

@Composable
fun EyewearTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Amber,
            onPrimary = Board,
            secondary = ChalkDim,
            background = Board,
            onBackground = Chalk,
            surface = Board,
            onSurface = Chalk,
            surfaceVariant = BoardRaised,
            onSurfaceVariant = ChalkDim,
            outline = Color(0xFF3B474C),
            error = Rust,
        ),
        content = content,
    )
}
