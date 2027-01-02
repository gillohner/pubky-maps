package to.pubky.maps.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.TemperatureUnit

/**
 * The app's colours: a full Material 3 scheme from the Pubky teal #00897B (hue 185, chroma 42 in
 * HCT). The surfaces are neutral greys with a trace of teal, so the map stays the most colourful
 * thing on screen. `primary` is darker than the seed in light, as white on #00897B is only 4.32:1.
 * Every text role is at least 4.5:1 on each surface it is used on, and `outline` at least 3:1
 * (ThemeContrastTest computes the pairs).
 */
internal val LightColors =
    lightColorScheme(
        primary = Color(0xFF006B5F),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFBCECE2),
        onPrimaryContainer = Color(0xFF00201C),
        inversePrimary = Color(0xFF70D8C8),
        secondary = Color(0xFF4A635E),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFCCE8E2),
        onSecondaryContainer = Color(0xFF06201C),
        tertiary = Color(0xFF456179),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFCBE6FF),
        onTertiaryContainer = Color(0xFF001E31),
        background = Color(0xFFF7FAF8),
        onBackground = Color(0xFF191C1B),
        surface = Color(0xFFF7FAF8),
        onSurface = Color(0xFF191C1B),
        surfaceVariant = Color(0xFFDAE5E1),
        onSurfaceVariant = Color(0xFF3F4946),
        surfaceTint = Color(0xFF006B5F),
        inverseSurface = Color(0xFF2D3130),
        inverseOnSurface = Color(0xFFEFF1EF),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        outline = Color(0xFF6F7976),
        outlineVariant = Color(0xFFBEC9C5),
        scrim = Color(0xFF000000),
        surfaceBright = Color(0xFFF7FAF8),
        surfaceDim = Color(0xFFD8DBD9),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF2F4F2),
        surfaceContainer = Color(0xFFECEEEC),
        surfaceContainerHigh = Color(0xFFE6E9E7),
        surfaceContainerHighest = Color(0xFFE0E3E1),
    )

internal val DarkColors =
    darkColorScheme(
        primary = Color(0xFF70D8C8),
        onPrimary = Color(0xFF003731),
        primaryContainer = Color(0xFF204E47),
        onPrimaryContainer = Color(0xFFBCECE2),
        inversePrimary = Color(0xFF006B5F),
        secondary = Color(0xFFB1CCC6),
        onSecondary = Color(0xFF1C3531),
        secondaryContainer = Color(0xFF334B47),
        onSecondaryContainer = Color(0xFFCCE8E2),
        tertiary = Color(0xFFADCAE5),
        onTertiary = Color(0xFF143349),
        tertiaryContainer = Color(0xFF2D4A60),
        onTertiaryContainer = Color(0xFFCBE6FF),
        background = Color(0xFF101413),
        onBackground = Color(0xFFE0E3E1),
        surface = Color(0xFF101413),
        onSurface = Color(0xFFE0E3E1),
        surfaceVariant = Color(0xFF3F4946),
        onSurfaceVariant = Color(0xFFBEC9C5),
        surfaceTint = Color(0xFF70D8C8),
        inverseSurface = Color(0xFFE0E3E1),
        inverseOnSurface = Color(0xFF2D3130),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        outline = Color(0xFF899390),
        outlineVariant = Color(0xFF3F4946),
        scrim = Color(0xFF000000),
        surfaceBright = Color(0xFF363A39),
        surfaceDim = Color(0xFF101413),
        surfaceContainerLowest = Color(0xFF0B0F0E),
        surfaceContainerLow = Color(0xFF191C1B),
        surfaceContainer = Color(0xFF1D201F),
        surfaceContainerHigh = Color(0xFF272B2A),
        surfaceContainerHighest = Color(0xFF323534),
    )

/**
 * The higher-contrast sets, for a phone that asks for more contrast (Android's contrast setting above
 * Standard, or high contrast text): the same surfaces, so the app keeps its look, with darker text,
 * links and lines in light and lighter ones in dark. Every text role is at least 7:1 (AAA) on each
 * surface it is used on, every "on" colour on its container, and `outline` at least 4.5:1
 * (ThemeContrastTest computes the pairs).
 */
internal val HighContrastLightColors =
    LightColors.copy(
        primary = Color(0xFF00463E),
        inversePrimary = Color(0xFFA0F0E2),
        secondary = Color(0xFF2F4743),
        tertiary = Color(0xFF2A455C),
        onBackground = Color(0xFF0E1110),
        onSurface = Color(0xFF0E1110),
        onSurfaceVariant = Color(0xFF252E2B),
        surfaceTint = Color(0xFF00463E),
        error = Color(0xFF8C0009),
        outline = Color(0xFF4B5552),
        outlineVariant = Color(0xFF8E9895),
    )

internal val HighContrastDarkColors =
    DarkColors.copy(
        primary = Color(0xFFA0F0E2),
        onPrimary = Color(0xFF00201C),
        onPrimaryContainer = Color(0xFFD6F8F0),
        inversePrimary = Color(0xFF00463E),
        secondary = Color(0xFFC8E3DD),
        onSecondary = Color(0xFF06201C),
        onSecondaryContainer = Color(0xFFE2F6F1),
        tertiary = Color(0xFFC6E0FA),
        onTertiary = Color(0xFF001E31),
        onTertiaryContainer = Color(0xFFE3F1FF),
        onBackground = Color(0xFFF4F7F5),
        onSurface = Color(0xFFF4F7F5),
        onSurfaceVariant = Color(0xFFDDE8E4),
        surfaceTint = Color(0xFFA0F0E2),
        inverseOnSurface = Color(0xFF191C1B),
        error = Color(0xFFFFD2CC),
        onError = Color(0xFF410002),
        onErrorContainer = Color(0xFFFFEDEA),
        outline = Color(0xFFB8C3BF),
        outlineVariant = Color(0xFF6F7976),
    )

/** The app's own "it is fine" colour ("Open"), which Material's scheme has no role for. */
internal val SuccessLight = Color(0xFF066026)
internal val SuccessDark = Color(0xFF88D990)
internal val SuccessHighContrastLight = Color(0xFF004A1A)
internal val SuccessHighContrastDark = Color(0xFFA6F0AC)

/**
 * The scrims behind the navigation bar of 3-button navigation, light and dark: those of
 * `enableEdgeToEdge` (androidx.activity's DefaultLightScrim and DefaultDarkScrim), set again when the
 * app's theme differs from the phone's.
 */
val SystemBarScrimLight = Color(0xE6FFFFFF)
val SystemBarScrimDark = Color(0x801B1B1B)

/**
 * The corner radii, Material 3's: 4 for the area picker's frame and chart marks, 8 for pills, badges
 * and chips, 12 for photos and cards inside a sheet or page, 16 for cards that float over the map
 * and the notices, 28 for sheets, the side panel and dialogs. Round buttons and handles are
 * `CircleShape`, a bar that may wrap a [pillShape]. No other file makes a `RoundedCornerShape`
 * (ThemeLiteralsTest).
 */
private val AppShapes =
    Shapes(
        extraSmall = RoundedCornerShape(4.dp),
        small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )

/** A bottom sheet's corner radius: the theme's extraLarge, at its top only. */
internal val SheetCorner = 28.dp

/** A bottom sheet's shape: the theme's 28 dp corners at its top, none where it meets the screen's edge. */
val SheetShape: Shape = RoundedCornerShape(topStart = SheetCorner, topEnd = SheetCorner)

/**
 * A pill's ends for something that is [lineHeight] high on one line and may wrap to more: the
 * radius of one line, where `CircleShape` would round a wrapped one as a whole.
 */
fun pillShape(lineHeight: Dp): Shape = RoundedCornerShape(lineHeight / 2)

/**
 * The containers of what floats over the map: [control] for the search bar (and the area picker's bar
 * in its place), the round buttons and the cards that float (a place's card, the guidance bar, the
 * picker's and a track's card), [notice] for the lines saying what is missing (a step apart from the
 * controls above them), [sheet] for the bottom sheets and the side panels of a wide screen, and
 * [edge] around each of them and dropdown menus ([AppDropdownMenu]). [skeleton] fills the bars that
 * stand in for what still loads.
 *
 * Light, a white control and its shadow stand out from the light map, so there is no edge. Dark, a
 * shadow does not show, and the default dark styles' land ranges from nearly black (OpenFreeMap
 * Dark rgb(12,12,12)) to dark grey (VersaTiles Colorful Dark rgb(40,39,37)): a container tone
 * matched to one land fades on the other. So dark draws a 1 dp outlineVariant edge, as Material
 * 3's outlined containers do: 2.10:1 and 1.60:1 on those lands. Over VersaTiles' woods, grass and
 * buildings it is fainter (1.3-1.5:1); the outline role (4.72:1 and more) would frame every control
 * in a bright line. Dark takes a higher container role than light for the controls
 * (surfaceContainerHigh); notices are surfaceContainerHighest in both.
 *
 * [skeleton] is outlineVariant: surfaceContainerHighest could not be seen on a card
 * (surfaceContainerHigh, 1.06:1). outlineVariant is at least 1.32:1 on `surface` and on every
 * `surfaceContainer` role, light and dark (1.39:1 and 1.54:1 on a card); a bar is drawn on those only.
 */
@Immutable
data class MapSurfaceStyle(
    val control: Color,
    val notice: Color,
    val sheet: Color,
    val skeleton: Color,
    val edge: BorderStroke?,
)

internal fun mapSurfaceStyle(
    scheme: ColorScheme,
    dark: Boolean,
) = MapSurfaceStyle(
    control = if (dark) scheme.surfaceContainerHigh else scheme.surfaceContainerLowest,
    notice = scheme.surfaceContainerHighest,
    sheet = scheme.surfaceContainerLow,
    skeleton = scheme.outlineVariant,
    edge = if (dark) BorderStroke(1.dp, scheme.outlineVariant) else null,
)

private val LocalMapSurfaceStyle = staticCompositionLocalOf { mapSurfaceStyle(LightColors, dark = false) }

/** The containers of the controls and notices over the map, for the current theme. */
val MapSurfaces: MapSurfaceStyle
    @Composable
    @ReadOnlyComposable
    get() = LocalMapSurfaceStyle.current

private val LocalDarkTheme = staticCompositionLocalOf { false }

private val LocalHighContrast = staticCompositionLocalOf { false }

private val LocalDistanceUnit = staticCompositionLocalOf { DistanceUnit.Kilometres }

private val LocalTemperatureUnit = staticCompositionLocalOf { TemperatureUnit.Celsius }

/**
 * Whether the app draws dark: the [PubkyMapsTheme] it is in, which is the user's Settings > Theme
 * choice, not the phone's own (isSystemInDarkTheme). The map picks its light or dark style by it.
 */
val isAppDark: Boolean
    @Composable
    @ReadOnlyComposable
    get() = LocalDarkTheme.current

/** Whether the app draws its higher-contrast colours: the phone asks for more contrast ([rememberPhoneHighContrast]). */
val isAppHighContrast: Boolean
    @Composable
    @ReadOnlyComposable
    get() = LocalHighContrast.current

/** Active distance unit from Settings → Distance (and the phone's region when Automatic). */
val currentDistanceUnit: DistanceUnit
    @Composable
    @ReadOnlyComposable
    get() = LocalDistanceUnit.current

/** Active temperature unit: the phone's temperature preference (Android 14 Regional preferences, else its region). */
val currentTemperatureUnit: TemperatureUnit
    @Composable
    @ReadOnlyComposable
    get() = LocalTemperatureUnit.current

/** The app's "it is fine" colour for the current theme: "Open". */
val successColor: Color
    @Composable
    @ReadOnlyComposable
    get() =
        when {
            isAppHighContrast -> if (isAppDark) SuccessHighContrastDark else SuccessHighContrastLight
            isAppDark -> SuccessDark
            else -> SuccessLight
        }

private val DefaultTypography = Typography()

private fun Typography.withDirection(rtl: Boolean): Typography {
    // Pair ContentOrLtr with explicit layout-start alignment in both directions so start-aligned
    // text stays at the layout's start (left in LTR, right in RTL) regardless of script, while
    // explicit TextAlign overrides (such as TextAlign.Center) still take precedence.
    val align = if (rtl) TextAlign.Right else TextAlign.Left

    fun TextStyle.directed() = copy(textDirection = TextDirection.ContentOrLtr, textAlign = align)
    return Typography(
        displayLarge = displayLarge.directed(),
        displayMedium = displayMedium.directed(),
        displaySmall = displaySmall.directed(),
        headlineLarge = headlineLarge.directed(),
        headlineMedium = headlineMedium.directed(),
        headlineSmall = headlineSmall.directed(),
        titleLarge = titleLarge.directed(),
        titleMedium = titleMedium.directed(),
        titleSmall = titleSmall.directed(),
        bodyLarge = bodyLarge.directed(),
        bodyMedium = bodyMedium.directed(),
        bodySmall = bodySmall.directed(),
        labelLarge = labelLarge.directed(),
        labelMedium = labelMedium.directed(),
        labelSmall = labelSmall.directed(),
    )
}

private val LtrTypography = DefaultTypography.withDirection(rtl = false)
private val RtlTypography = DefaultTypography.withDirection(rtl = true)

/** The colour set for [dark] or light, in its higher-contrast form when the phone asks for more contrast ([highContrast]). */
internal fun appColorScheme(
    dark: Boolean,
    highContrast: Boolean,
): ColorScheme =
    when {
        highContrast -> if (dark) HighContrastDarkColors else HighContrastLightColors
        dark -> DarkColors
        else -> LightColors
    }

/**
 * The app's Material 3 theme; light or dark as [darkTheme], with the higher-contrast colours when
 * [highContrast]. Production code enters through `AppTheme` so Settings > Theme and the phone's
 * contrast apply everywhere (enforced by `ThemeLiteralsTest`); tests may rely on the system-theme
 * default.
 */
@Composable
fun PubkyMapsTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    distanceUnit: DistanceUnit = DistanceUnit.Kilometres,
    highContrast: Boolean = false,
    temperatureUnit: TemperatureUnit = TemperatureUnit.Celsius,
    content: @Composable () -> Unit,
) {
    val scheme = appColorScheme(darkTheme, highContrast)
    val typography = if (LocalLayoutDirection.current == LayoutDirection.Rtl) RtlTypography else LtrTypography
    CompositionLocalProvider(
        LocalMapSurfaceStyle provides mapSurfaceStyle(scheme, darkTheme),
        LocalDarkTheme provides darkTheme,
        LocalHighContrast provides highContrast,
        LocalDistanceUnit provides distanceUnit,
        LocalTemperatureUnit provides temperatureUnit,
    ) {
        // The type scale is Material 3's in the system font: no font file, every script covered.
        MaterialTheme(colorScheme = scheme, shapes = AppShapes, typography = typography, content = content)
    }
}
