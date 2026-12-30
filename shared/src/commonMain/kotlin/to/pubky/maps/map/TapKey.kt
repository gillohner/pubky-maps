package to.pubky.maps.map

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The property a feature of one of the app's own tappable layers carries its item's key in ([tappedItem]). */
internal const val TAP_KEY = "key"

/** A feature's [TAP_KEY] property: the [key] of the item it is drawn for. */
internal fun tapKeyProperty(key: String): Pair<String, JsonPrimitive> = TAP_KEY to JsonPrimitive(key)

/** Extracts the [TAP_KEY] string from a tapped feature's [properties], or null when missing. */
internal fun tapKeyOf(properties: JsonObject?): String? = (properties?.get(TAP_KEY) as? JsonPrimitive)?.contentOrNull

/**
 * The item of [items] the features a tap hit (their [properties], in the order the map lists them) are drawn for: the
 * first whose [key] is a feature's [TAP_KEY]; null when none of [items] has any of them. A feature carries its item's key, not its
 * position in the list: the map draws a new list a moment after it changed, so a tap in between hits
 * a feature of the old list, and its position there can be another item's in the new one (a Pubky
 * place's dot opened a place across town at the moment the tapped place became a highlight). A stale
 * feature hit first does not hide a current one beside it.
 */
internal fun <T> tappedItem(
    properties: List<JsonObject?>,
    items: List<T>,
    key: (T) -> String,
): T? =
    properties.firstNotNullOfOrNull { feature ->
        tapKeyOf(feature)?.let { items.firstOrNull { item -> key(item) == it } }
    }
