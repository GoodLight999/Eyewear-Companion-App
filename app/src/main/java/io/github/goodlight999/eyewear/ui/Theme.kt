package io.github.goodlight999.eyewear.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

// 暗いとき: 黒板と白墨。明るいとき: 生成りの紙と墨。強調色は一色（琥珀）だけ。
private val Board = Color(0xFF1C2326)
private val BoardRaised = Color(0xFF263034)
private val Chalk = Color(0xFFE8E3D8)
private val ChalkDim = Color(0xFF9FA7A3)
private val Amber = Color(0xFFE0A84A)
private val Rust = Color(0xFFD9785B)

private val Paper = Color(0xFFF4F1EA)
private val PaperRaised = Color(0xFFE8E3D8)
private val Ink = Color(0xFF1C2326)
private val InkDim = Color(0xFF4A5458)
private val AmberDeep = Color(0xFF8A5A0F)
private val RustDeep = Color(0xFFA8432A)

private val Dark = darkColorScheme(
    primary = Amber,
    onPrimary = Board,
    secondary = ChalkDim,
    onSecondary = Board,
    primaryContainer = Color(0xFF4A3A1C),
    onPrimaryContainer = Chalk,
    secondaryContainer = Color(0xFF34424A),
    onSecondaryContainer = Chalk,
    tertiary = ChalkDim,
    onTertiary = Board,
    tertiaryContainer = Color(0xFF34424A),
    onTertiaryContainer = Chalk,
    background = Board,
    onBackground = Chalk,
    surface = Board,
    onSurface = Chalk,
    surfaceVariant = BoardRaised,
    onSurfaceVariant = ChalkDim,
    surfaceContainer = BoardRaised,
    surfaceContainerHigh = BoardRaised,
    surfaceContainerHighest = Color(0xFF2E393E),
    outline = Color(0xFF55636A),
    outlineVariant = Color(0xFF3B474C),
    error = Rust,
    onError = Board,
)

private val Light = lightColorScheme(
    primary = AmberDeep,
    onPrimary = Paper,
    secondary = InkDim,
    onSecondary = Paper,
    primaryContainer = Color(0xFFF0DDB8),
    onPrimaryContainer = Ink,
    secondaryContainer = Color(0xFFD9D3C6),
    onSecondaryContainer = Ink,
    tertiary = InkDim,
    onTertiary = Paper,
    tertiaryContainer = Color(0xFFD9D3C6),
    onTertiaryContainer = Ink,
    background = Paper,
    onBackground = Ink,
    surface = Paper,
    onSurface = Ink,
    surfaceVariant = PaperRaised,
    onSurfaceVariant = InkDim,
    surfaceContainer = PaperRaised,
    surfaceContainerHigh = PaperRaised,
    surfaceContainerHighest = Color(0xFFDDD7CA),
    outline = Color(0xFF7A8488),
    outlineVariant = Color(0xFFC9C3B6),
    error = RustDeep,
    onError = Paper,
)

/**
 * 端末の表示（ライト / ダーク）に合わせる。
 * 画面全体を Surface で包み、文字の色と下地の色を必ずテーマから取る
 * （包まないと文字が既定の黒になり、ダークの下地で読めなくなる）。
 */
@Composable
fun EyewearTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
    }
}
