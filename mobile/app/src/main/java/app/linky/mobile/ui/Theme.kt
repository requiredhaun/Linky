package app.linky.mobile.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.linky.mobile.R

// Exact Linky Ambient Dark Minimalism design tokens
object LinkyColors {
    val Base = Color(0xFF0B0B0B)
    val Rail = Color(0xFF000000)
    val Panel = Color(0xFF111111)
    val Pop = Color(0xFF191919)
    val Control = Color(0xFF242424)
    val Hover = Color(0xFF303030)
    val Mint = Color(0xFFC2FAE7)
    val Soft = Color(0xFFA2CEBF)
    val Text = Color(0xFFF5F5F5)
    val Dim = Color(0xFFA0A0A0)
    val Muted = Color(0xFF757575)
    val Line = Color(0xFF222222)
    val Danger = Color(0xFFFF8A8A)
}

val UnboundedFamily = FontFamily(
    Font(R.font.unbounded_bold, FontWeight.Bold),
    Font(R.font.unbounded_extrabold, FontWeight.ExtraBold),
    Font(R.font.unbounded_extrabold, FontWeight.Black)
)

val ManropeFamily = FontFamily(
    Font(R.font.manrope_regular, FontWeight.Normal),
    Font(R.font.manrope_medium, FontWeight.Medium),
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold)
)

private val LinkyColorScheme = darkColorScheme(
    primary = LinkyColors.Mint,
    onPrimary = LinkyColors.Base,
    secondary = LinkyColors.Soft,
    onSecondary = LinkyColors.Base,
    background = LinkyColors.Base,
    onBackground = LinkyColors.Text,
    surface = LinkyColors.Panel,
    onSurface = LinkyColors.Text,
    surfaceVariant = LinkyColors.Pop,
    onSurfaceVariant = LinkyColors.Dim,
    outline = LinkyColors.Line,
    error = LinkyColors.Danger
)

// Leave Color.Unspecified on primary/label styles so Material3 LocalContentColor
// (dark #0B0B0B on #C2FAE7 mint buttons, #F5F5F5 on dark surfaces) always applies!
private val LinkyTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = UnboundedFamily,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 36.sp,
        lineHeight = 42.sp,
        letterSpacing = (-0.8).sp
    ),
    headlineLarge = TextStyle(
        fontFamily = UnboundedFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 29.sp,
        letterSpacing = (-0.4).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = UnboundedFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 23.sp
    ),
    titleMedium = TextStyle(
        fontFamily = ManropeFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 15.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = ManropeFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = ManropeFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = LinkyColors.Dim
    ),
    labelLarge = TextStyle(
        fontFamily = ManropeFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 13.5.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = ManropeFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = LinkyColors.Dim
    ),
    labelSmall = TextStyle(
        fontFamily = ManropeFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        color = LinkyColors.Muted
    )
)

@Composable
fun LinkyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LinkyColorScheme,
        typography = LinkyTypography
    ) {
        CompositionLocalProvider(LocalContentColor provides LinkyColors.Text) {
            content()
        }
    }
}
