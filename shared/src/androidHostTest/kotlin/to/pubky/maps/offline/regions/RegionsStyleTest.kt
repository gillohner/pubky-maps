package to.pubky.maps.offline.regions

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The style the app draws downloaded regions with (scripts/regions/regions_style.py): it names only
 * files on the phone, its tiles never go into MapLibre's map cache, and the world pack draws under
 * the regions.
 */
class RegionsStyleTest {
    private fun style(name: String): JsonObject =
        Json.parseToJsonElement(File("../androidApp/src/main/assets/regions/style/$name.json").readText()).jsonObject

    @Test
    fun bothStylesNameOnlyFilesOnThePhone() {
        for (name in listOf("liberty", "dark")) {
            val style = style(name)
            val sources = style.getValue("sources").jsonObject
            assertEquals(setOf("openmaptiles", "world"), sources.keys)
            for (source in sources.values) {
                val tiles =
                    source.jsonObject
                        .getValue("tiles")
                        .jsonArray
                        .map { it.jsonPrimitive.content }
                assertTrue(tiles.all { it.startsWith(REGIONS_ORIGIN) })
                // Not in the map cache: a replaced pack is never hidden by the old one's tiles.
                assertTrue(
                    source.jsonObject
                        .getValue("volatile")
                        .jsonPrimitive.boolean,
                )
            }
            assertTrue(
                style
                    .getValue("sprite")
                    .jsonPrimitive.content
                    .startsWith(REGIONS_ORIGIN),
            )
            assertTrue(
                style
                    .getValue("glyphs")
                    .jsonPrimitive.content
                    .startsWith(REGIONS_ORIGIN),
            )
            val layers = style.getValue("layers").jsonArray.map { it.jsonObject }
            assertTrue(layers.all { (it["source"]?.jsonPrimitive?.content ?: "openmaptiles") in sources.keys })
            // The world's ocean right above the background, under every region layer.
            assertEquals("world-ocean", layers[1].getValue("id").jsonPrimitive.content)
            // Every font the style names is bundled, in its first range.
            val fonts =
                layers
                    .mapNotNull { it["layout"]?.jsonObject?.get("text-font") }
                    .filter { runCatching { it.jsonArray }.isSuccess }
                    .flatMap { it.jsonArray.mapNotNull { f -> runCatching { f.jsonPrimitive.content }.getOrNull() } }
                    .filter { it.startsWith("Noto") }
                    .toSet()
            assertTrue(fonts.isNotEmpty())
            for (font in fonts) assertTrue(File("../androidApp/src/main/assets/regions/fonts/$font/0-255.pbf").isFile, font)
        }
    }
}
