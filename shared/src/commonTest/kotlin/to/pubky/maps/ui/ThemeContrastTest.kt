package to.pubky.maps.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import to.pubky.maps.map.ClusterLayerKind
import to.pubky.maps.map.FORAGING_MUTED_SPECIES_ALPHA
import to.pubky.maps.map.FORAGING_MUTED_SPECIES_ALPHA_HIGH_CONTRAST
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The colour scheme's contrast, computed as WCAG 2.1 does: every text colour is at least 4.5:1 (AA)
 * on each surface it is used on, the border that marks a control at least 3:1, and a skeleton bar
 * can be seen on every surface, in light and dark.
 */
class ThemeContrastTest {
    private data class Theme(
        val name: String,
        val scheme: ColorScheme,
        val success: Color,
        val dark: Boolean,
    )

    private val themes =
        listOf(
            Theme("light", LightColors, SuccessLight, dark = false),
            Theme("dark", DarkColors, SuccessDark, dark = true),
        )

    /** The sets for a phone that asks for more contrast: text at 7:1 (AAA). */
    private val highContrastThemes =
        listOf(
            Theme("high-contrast light", HighContrastLightColors, SuccessHighContrastLight, dark = false),
            Theme("high-contrast dark", HighContrastDarkColors, SuccessHighContrastDark, dark = true),
        )

    private fun composite(
        fg: Color,
        alpha: Float,
        bg: Color,
    ): Color =
        Color(
            red = fg.red * alpha + bg.red * (1f - alpha),
            green = fg.green * alpha + bg.green * (1f - alpha),
            blue = fg.blue * alpha + bg.blue * (1f - alpha),
            alpha = 1f,
        )

    private fun contrast(
        a: Color,
        b: Color,
    ): Double {
        val (light, dark) = listOf(a.luminance().toDouble(), b.luminance().toDouble()).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    /** Pages, and every container a text can sit on. */
    private fun ColorScheme.surfaces(): Map<String, Color> =
        mapOf(
            "surface" to surface,
            "background" to background,
            "surfaceContainerLowest" to surfaceContainerLowest,
            "surfaceContainerLow" to surfaceContainerLow,
            "surfaceContainer" to surfaceContainer,
            "surfaceContainerHigh" to surfaceContainerHigh,
            "surfaceContainerHighest" to surfaceContainerHighest,
        )

    /** (name, text, what it is on) of every text pair: the text roles on each surface, each "on" colour on its container. */
    private fun Theme.textPairs(): List<Triple<String, Color, Color>> {
        val s = scheme
        val onSurfaces =
            listOf(
                "onSurface" to s.onSurface,
                "onSurfaceVariant" to s.onSurfaceVariant,
                "primary" to s.primary,
                "error" to s.error,
                "success" to success,
            ).flatMap { (text, colour) -> s.surfaces().map { (surface, fill) -> Triple("$text on $surface", colour, fill) } }
        val onContainers =
            listOf(
                Triple("onPrimary on primary", s.onPrimary, s.primary),
                Triple("onPrimaryContainer on primaryContainer", s.onPrimaryContainer, s.primaryContainer),
                Triple("onSecondary on secondary", s.onSecondary, s.secondary),
                Triple("onSecondaryContainer on secondaryContainer", s.onSecondaryContainer, s.secondaryContainer),
                Triple("onTertiary on tertiary", s.onTertiary, s.tertiary),
                Triple("onTertiaryContainer on tertiaryContainer", s.onTertiaryContainer, s.tertiaryContainer),
                Triple("onError on error", s.onError, s.error),
                Triple("onErrorContainer on errorContainer", s.onErrorContainer, s.errorContainer),
                Triple("onBackground on background", s.onBackground, s.background),
                Triple("onSurfaceVariant on surfaceVariant", s.onSurfaceVariant, s.surfaceVariant),
                Triple("inverseOnSurface on inverseSurface", s.inverseOnSurface, s.inverseSurface),
                Triple("inversePrimary on inverseSurface", s.inversePrimary, s.inverseSurface),
            )
        return onSurfaces + onContainers
    }

    @Test
    fun everyTextPairMeetsAa() {
        for (theme in themes) {
            val low = theme.textPairs().filter { (_, text, fill) -> contrast(text, fill) < 4.5 }
            assertTrue(low.isEmpty(), "${theme.name}: under 4.5:1: " + low.joinToString { "${it.first} ${contrast(it.second, it.third)}" })
        }
    }

    @Test
    fun everyTextPairMeetsAaaWhenThePhoneAsksForMoreContrast() {
        for (theme in highContrastThemes) {
            val low = theme.textPairs().filter { (_, text, fill) -> contrast(text, fill) < 7.0 }
            assertTrue(low.isEmpty(), "${theme.name}: under 7:1: " + low.joinToString { "${it.first} ${contrast(it.second, it.third)}" })
            for ((surface, fill) in theme.scheme.surfaces()) {
                val ratio = contrast(theme.scheme.outline, fill)
                assertTrue(ratio >= 4.5, "${theme.name}: outline on $surface is $ratio")
                // Hairlines, the dark edge and skeleton bars stay visible, and stronger than in the standard set.
                assertTrue(contrast(theme.scheme.outlineVariant, fill) >= 2.0, "${theme.name}: outlineVariant on $surface")
            }
        }
        // The same surfaces as the standard sets: only text, links and lines change.
        assertEquals(LightColors.surfaces(), HighContrastLightColors.surfaces())
        assertEquals(DarkColors.surfaces(), HighContrastDarkColors.surfaces())
    }

    @Test
    fun theSchemeFollowsThemeAndThePhonesContrast() {
        assertEquals(LightColors, appColorScheme(dark = false, highContrast = false))
        assertEquals(DarkColors, appColorScheme(dark = true, highContrast = false))
        assertEquals(HighContrastLightColors, appColorScheme(dark = false, highContrast = true))
        assertEquals(HighContrastDarkColors, appColorScheme(dark = true, highContrast = true))
    }

    @Test
    fun theLowestTextPairsAreTheOnesTheDesignNames() {
        val lowest = themes.associate { theme -> theme.name to theme.textPairs().minBy { (_, text, fill) -> contrast(text, fill) } }
        assertEquals("primary on surfaceContainerHighest", lowest.getValue("light").first)
        assertEquals("inversePrimary on inverseSurface", lowest.getValue("dark").first)
        for ((_, pair) in lowest) assertEquals(4.97, contrast(pair.second, pair.third), 0.005)
    }

    @Test
    fun aBorderThatMarksAControlIsAtLeastThreeToOne() {
        for (theme in themes) {
            for ((surface, fill) in theme.scheme.surfaces()) {
                val ratio = contrast(theme.scheme.outline, fill)
                assertTrue(ratio >= 3.0, "${theme.name}: outline on $surface is $ratio")
            }
        }
    }

    @Test
    fun whiteOnThePubkyTealItselfIsUnderAaSoPrimaryIsDarker() {
        assertEquals(4.32, contrast(Color.White, MapColors.PubkyPlace), 0.005)
        assertTrue(contrast(LightColors.onPrimary, LightColors.primary) >= 4.5)
    }

    /**
     * What a skeleton bar is drawn on: a page, a sheet, a card inside one, a floating control
     * (`surface` and the `surfaceContainer` roles; on `surfaceVariant` or a tinted container it would
     * not show, and none is drawn there).
     */
    @Test
    fun aSkeletonBarShowsOnEverySurface() {
        val ratios =
            themes.flatMap { theme ->
                val skeleton = mapSurfaceStyle(theme.scheme, theme.dark).skeleton
                theme.scheme.surfaces().map { (surface, fill) -> "${theme.name} $surface" to contrast(skeleton, fill) }
            }
        val (where, lowest) = ratios.minBy { it.second }
        assertEquals("light surfaceContainerHighest", where)
        assertEquals(1.32, lowest, 0.005)
        // On a card (surfaceContainerHigh), where the fill before could not be seen (1.06:1).
        assertEquals(1.39, contrast(LightColors.outlineVariant, LightColors.surfaceContainerHigh), 0.005)
        assertEquals(1.54, contrast(DarkColors.outlineVariant, DarkColors.surfaceContainerHigh), 0.005)
        assertEquals(1.06, contrast(LightColors.surfaceContainerHighest, LightColors.surfaceContainerHigh), 0.005)
    }

    @Test
    fun locationAccuracyCircleIsLighterWithoutAHardBorder() {
        assertEquals(MapColors.Route, MapColors.LocationDot)
        assertTrue(MapColors.LocationAccuracyFill.alpha <= 0.10f)
        assertTrue(MapColors.LocationAccuracyBorder.alpha <= 0.30f)
        assertTrue(MapColors.LocationBearingAccuracy.alpha <= 0.30f)
    }

    @Test
    fun theContainersOverTheMapFollowTheElevationTable() {
        val light = mapSurfaceStyle(LightColors, dark = false)
        assertEquals(LightColors.surfaceContainerLowest, light.control)
        assertEquals(LightColors.surfaceContainerHighest, light.notice)
        assertEquals(LightColors.surfaceContainerLow, light.sheet)
        assertEquals(null, light.edge)
        val dark = mapSurfaceStyle(DarkColors, dark = true)
        assertEquals(DarkColors.surfaceContainerHigh, dark.control)
        assertEquals(DarkColors.surfaceContainerHighest, dark.notice)
        assertEquals(DarkColors.surfaceContainerLow, dark.sheet)
        // A shadow does not show on a dark map: a 1 dp edge in outlineVariant instead.
        assertEquals(BorderStroke(1.dp, DarkColors.outlineVariant), dark.edge)
        for (surface in listOf("surface", "surfaceContainerLow", "surfaceContainer", "surfaceContainerHigh")) {
            val fill = DarkColors.surfaces().getValue(surface)
            val ratio = contrast(DarkColors.outlineVariant, fill)
            assertTrue(ratio >= 1.5, "dark outlineVariant on $surface is $ratio, needs >= 1.5:1")
        }
    }

    @Test
    fun foragingMutedSpeciesTextMeetsAaInBothThemesAndAaaInHighContrast() {
        val sets =
            themes.map { Triple(it, FORAGING_MUTED_SPECIES_ALPHA, 4.5) } +
                highContrastThemes.map { Triple(it, FORAGING_MUTED_SPECIES_ALPHA_HIGH_CONTRAST, 7.0) }
        for ((theme, alpha, needed) in sets) {
            val sheet = mapSurfaceStyle(theme.scheme, theme.dark).sheet
            val surfaces = mapOf("sheet" to sheet) + theme.scheme.surfaces()
            for ((name, bg) in surfaces) {
                for ((role, fg) in listOf("onSurface" to theme.scheme.onSurface, "onSurfaceVariant" to theme.scheme.onSurfaceVariant)) {
                    val ratio = contrast(composite(fg, alpha, bg), bg)
                    assertTrue(ratio >= needed, "${theme.name}: muted $role on $name is $ratio, needs >= $needed:1")
                }
            }
        }
        // Still muted in the higher-contrast colours.
        assertTrue(FORAGING_MUTED_SPECIES_ALPHA_HIGH_CONTRAST < 1f)
    }

    @Test
    fun motorhomesLayerAndBadgesMeetAaWithWhiteGlyphs() {
        for (color in listOf(MapColors.MotorhomesLayer, MapColors.MotorhomeSite, MapColors.MotorhomeCamp, MapColors.MotorhomeService)) {
            assertTrue(contrast(Color.White, color) >= 4.5, "$color contrast ${contrast(Color.White, color)} < 4.5")
        }
    }

    @Test
    fun alternativeRouteLabelsMeetAaInLightAndDarkThemes() {
        assertTrue(contrast(MapColors.RouteAlternativeLabelTextLight, MapColors.RouteAlternativeLabelLight) >= 4.5)
        assertTrue(contrast(MapColors.RouteAlternativeLabelSubtextLight, MapColors.RouteAlternativeLabelLight) >= 4.5)
        assertTrue(contrast(MapColors.RouteAlternativeLabelBorderLight, MapColors.RouteAlternativeLabelLight) >= 3.0)
        assertTrue(contrast(MapColors.RouteAlternativeLabelTextDark, MapColors.RouteAlternativeLabelDark) >= 4.5)
        assertTrue(contrast(MapColors.RouteAlternativeLabelSubtextDark, MapColors.RouteAlternativeLabelDark) >= 4.5)
        assertTrue(contrast(MapColors.RouteAlternativeLabelBorderDark, MapColors.RouteAlternativeLabelDark) >= 3.0)
    }

    @Test
    fun clusterBadgesMeetAaInBothThemesAndSatellite() {
        for (kind in ClusterLayerKind.entries) {
            val ratio = contrast(kind.foregroundColor, kind.fillColor)
            assertTrue(ratio >= 4.5, "${kind.name} cluster contrast $ratio < 4.5")
        }
    }

    @Test
    fun fuelPricePinPalettesMeetAaInLightDarkAndSatellite() {
        val pairs =
            listOf(
                "normal light" to (MapColors.TransitBadgeDarkText to Color.White),
                "normal dark/satellite" to (Color.White to MapColors.TransitDarkSurface),
                "cheapest light" to (LightColors.onPrimary to LightColors.primary),
                "cheapest dark" to (DarkColors.onPrimary to DarkColors.primary),
                "selected" to (Color.White to MapColors.Pin),
            )
        for ((name, pair) in pairs) {
            val ratio = contrast(pair.first, pair.second)
            assertTrue(ratio >= 4.5, "$name fuel price pin contrast $ratio < 4.5")
        }
    }
}
