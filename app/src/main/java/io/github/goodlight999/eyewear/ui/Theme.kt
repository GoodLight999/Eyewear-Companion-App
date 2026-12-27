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

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontWeight

private val Light = lightColorScheme(
    primary = Color(0xFF006B62),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC7F4EB),
    onPrimaryContainer = Color(0xFF003E38),
    secondary = Color(0xFF445F60),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDBE9E9),
    onSecondaryContainer = Color(0xFF142F30),
    tertiary = Color(0xFF435D70),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDBECFA),
    onTertiaryContainer = Color(0xFF122E40),
    background = Color(0xFFFBFCFC),
    onBackground = Color(0xFF141C20),
    surface = Color(0xFFFBFCFC),
    onSurface = Color(0xFF141C20),
    surfaceVariant = Color(0xFFE7EDED),
    onSurfaceVariant = Color(0xFF465659),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F6F6),
    surfaceContainer = Color(0xFFEDF2F2),
    surfaceContainerHigh = Color(0xFFE8EEEE),
    surfaceContainerHighest = Color(0xFFE1E8E8),
    outline = Color(0xFF6D7C7F),
    outlineVariant = Color(0xFFD9E1E1),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDFDB),
    onErrorContainer = Color(0xFF721210),
    inverseSurface = Color(0xFF233034),
    inverseOnSurface = Color(0xFFF1F6F6),
    inversePrimary = Color(0xFF80DECF),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFDCE4E4),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF77DFCD),
    onPrimary = Color(0xFF003731),
    primaryContainer = Color(0xFF104E48),
    onPrimaryContainer = Color(0xFFC0F7EC),
    secondary = Color(0xFFB6CECE),
    onSecondary = Color(0xFF1F3435),
    secondaryContainer = Color(0xFF324747),
    onSecondaryContainer = Color(0xFFD8EAEA),
    tertiary = Color(0xFFAACCE3),
    onTertiary = Color(0xFF102E40),
    tertiaryContainer = Color(0xFF284257),
    onTertiaryContainer = Color(0xFFD8EDFF),
    background = Color(0xFF101416),
    onBackground = Color(0xFFE9F0F1),
    surface = Color(0xFF101416),
    onSurface = Color(0xFFE9F0F1),
    surfaceVariant = Color(0xFF293235),
    onSurfaceVariant = Color(0xFFB0BEC1),
    surfaceContainerLowest = Color(0xFF090E10),
    surfaceContainerLow = Color(0xFF171D20),
    surfaceContainer = Color(0xFF1C2326),
    surfaceContainerHigh = Color(0xFF232B2E),
    surfaceContainerHighest = Color(0xFF30393C),
    outline = Color(0xFF859497),
    outlineVariant = Color(0xFF344043),
    error = Color(0xFFFFADA5),
    onError = Color(0xFF53110C),
    errorContainer = Color(0xFF6A221E),
    onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFE9F0F1),
    inverseOnSurface = Color(0xFF20282B),
    inversePrimary = Color(0xFF006B62),
    surfaceBright = Color(0xFF353D40),
    surfaceDim = Color(0xFF101416),
)

private val type = Typography().run {
    copy(
        titleLarge = titleLarge.copy(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontSize = 17.sp, lineHeight = 25.sp),
        bodyLarge = bodyLarge.copy(lineHeight = 25.sp),
        labelLarge = labelLarge.copy(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    )
}

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp),
)

@Composable
fun EyewearTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = type, shapes = shapes) {
        Surface(Modifier.fillMaxSize(), content = content)
    }
}
