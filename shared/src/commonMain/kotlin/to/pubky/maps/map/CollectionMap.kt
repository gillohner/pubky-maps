package to.pubky.maps.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkedPlaceState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.formatDistance
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.osmIdFromUrl
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.LazySidePanel
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SidePanelMinWidth
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.sidePanelWidth
import to.pubky.maps.write.BOOKMARKED_PLACES
import to.pubky.maps.write.BookmarkSort
import to.pubky.maps.write.Kept
import to.pubky.maps.write.KeptLine
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.ROW_LINES
import to.pubky.maps.write.RowText
import to.pubky.maps.write.SUMMARY_LINES
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.collectionPointOf
import to.pubky.maps.write.filterAndSortBookmarks
import to.pubky.maps.write.placeText
import to.pubky.maps.write.rowsToTellApart
import to.pubky.maps.write.savedLine
import to.pubky.maps.write.whereText

/** Which filtered and sorted Bookmarks view the user asked to show on the map. */
@Immutable
data class BookmarksMapRequest(
    val sort: BookmarkSort = BookmarkSort.Newest,
    val kindFilter: String? = null,
    val query: String = "",
    val referencePoint: GeoPoint? = null,
) {
    companion object {
        val Saver: Saver<BookmarksMapRequest?, Any> =
            listSaver(
                save = { req ->
                    if (req == null) {
                        emptyList()
                    } else {
                        listOf(
                            req.sort.name,
                            req.kindFilter ?: "",
                            req.query,
                            req.referencePoint?.lat?.toString() ?: "",
                            req.referencePoint?.lon?.toString() ?: "",
                        )
                    }
                },
                restore = { raw ->
                    if (raw.size != 5) {
                        null
                    } else {
                        val sort = BookmarkSort.entries.firstOrNull { it.name == raw[0] } ?: BookmarkSort.Newest
                        val kindFilter = raw[1].takeIf { it.isNotEmpty() }
                        val query = raw[2]
                        val lat = raw[3].toDoubleOrNull()
                        val lon = raw[4].toDoubleOrNull()
                        val point = if (lat != null && lon != null) geoPointOrNull(lat, lon) else null
                        BookmarksMapRequest(sort = sort, kindFilter = kindFilter, query = query, referencePoint = point)
                    }
                },
            )
    }
}

/** Which collection or bookmarks view the user asked to show on the map, with a unique [requestId] per Show-on-map tap. */
@Immutable
data class CollectionMapConfig(
    val shownUri: String? = null,
    val bookmarks: BookmarksMapRequest? = null,
    val requestId: Long = 0L,
    val onClose: () -> Unit = {},
) {
    val isActive: Boolean get() = shownUri != null || bookmarks != null
}

/** One place of a collection or bookmarks view shown on the map and in its sheet/panel. */
data class CollectionMapPlace(
    val place: String,
    val name: String,
    val line: String?,
    val point: GeoPoint?,
    val number: Int?,
    val pointPage: Boolean,
)

/** The live collection shown on the map: its metadata, its places in order, and how many have a point. */
data class ShownCollection(
    val list: OwnList,
    val places: List<CollectionMapPlace>,
    val placedCount: Int,
)

/** The live bookmarked places shown on the map: active filter/sort, places in order, and how many have a point. */
data class ShownBookmarks(
    val request: BookmarksMapRequest,
    val places: List<CollectionMapPlace>,
    val placedCount: Int,
)

/** Either a collection or bookmarked places shown on the map. */
internal sealed interface ShownPlaceList {
    val mapKey: String
    val title: String
    val countText: String
    val places: List<CollectionMapPlace>
    val placedCount: Int
    val description: String?
    val kept: Kept?
    val otherItems: Int
    val otherItemsText: String?
    val closeDescription: String

    data class Collection(
        val shown: ShownCollection,
    ) : ShownPlaceList {
        override val mapKey: String get() = shown.list.uri
        override val title: String get() = shown.list.name
        override val countText: String get() = collectionMapCountText(shown)
        override val places: List<CollectionMapPlace> get() = shown.places
        override val placedCount: Int get() = shown.placedCount
        override val description: String? get() = shown.list.description
        override val kept: Kept get() = shown.list.kept
        override val otherItems: Int get() = shown.list.otherItems
        override val otherItemsText: String get() = shown.list.otherItemsText
        override val closeDescription: String get() = "Close collection"
    }

    data class Bookmarks(
        val shown: ShownBookmarks,
    ) : ShownPlaceList {
        override val mapKey: String get() = BOOKMARKS_MAP_KEY
        override val title: String get() = BOOKMARKED_PLACES
        override val countText: String get() = bookmarksMapCountText(shown)
        override val places: List<CollectionMapPlace> get() = shown.places
        override val placedCount: Int get() = shown.placedCount
        override val description: String? get() = null
        override val kept: Kept? get() = null
        override val otherItems: Int get() = 0
        override val otherItemsText: String? get() = null
        override val closeDescription: String get() = "Close bookmarked places"
    }
}

internal const val BOOKMARKS_MAP_KEY = "bookmarks-map"
internal const val BOOKMARKS_MAP_LAYER_ID = "bookmarks-map-pins"
internal const val COLLECTION_PIN_LAYER_PREFIX = "collection-pin-"
const val NO_COLLECTION_LOCATION_TEXT = "No location on this phone"
private const val PIN_NUMBER = "n"
private const val COLLECTION_FIT_MARGIN_DEGREES = 0.001
private const val COLLECTION_FIT_MAX_LAT_DEGREES = 85.0
private val COLLECTION_PIN_SIZE = DpSize(28.dp, 28.dp)
private val COLLECTION_BADGE_SIZE = 28.dp
private val COLLECTION_FIT_TOP = 136.dp
private val COLLECTION_FIT_SIDE = 48.dp
private val COLLECTION_PIN_TOP_MARGIN = COLLECTION_PIN_SIZE.height + Space.sm
private val COLLECTION_MIN_ROOM = 120.dp

/**
 * Builds the [ShownCollection] for [uri] from [own], assigning sequential 1-based numbers to places
 * with a known location and preserving collection order for every place.
 */
internal fun shownCollectionOf(
    uri: String?,
    own: OwnData,
): ShownCollection? {
    if (uri == null) return null
    val list = own.lists.firstOrNull { it.uri == uri } ?: return null
    val names = list.items.associateWith { list.names[it] ?: own.names[it] }
    val entriesToTellApart = rowsToTellApart(list.items.map { RowText(it, names[it], own.summaries[it]) })
    var nextNumber = 1
    val places =
        list.items.map { place ->
            val point =
                collectionPointOf(
                    place = place,
                    list = list,
                    accountPoints = own.points,
                    savedPoint = { p -> own.saved.firstNotNullOfOrNull { row -> row.point.takeIf { row.place == p } } },
                )
            val number = if (point != null) nextNumber++ else null
            val name = names[place]
            val summary = own.summaries[place]
            val where = whereText(place, point).takeIf { RowText(place, name, summary).key() in entriesToTellApart }
            CollectionMapPlace(
                place = place,
                name = name ?: placeText(place),
                line = if (point == null) NO_COLLECTION_LOCATION_TEXT else savedLine(summary, where),
                point = point,
                number = number,
                pointPage = place in own.pointPlaces,
            )
        }
    return ShownCollection(list = list, places = places, placedCount = nextNumber - 1)
}

/** Count line under the collection title: "3 places" when all are placed, else "2 of 3 places on map". */
internal fun collectionMapCountText(shown: ShownCollection): String =
    if (shown.placedCount == shown.places.size) {
        shown.list.placesText
    } else {
        "${shown.placedCount}\u00A0of\u00A0${shown.places.size} places on map"
    }

/**
 * Builds the [ShownBookmarks] for [request] from [own], preserving the filtered and sorted order
 * and deduplicating places kept both on the phone and homeserver.
 */
internal fun shownBookmarksOf(
    request: BookmarksMapRequest?,
    own: OwnData,
    distanceUnit: DistanceUnit = DistanceUnit.Kilometres,
): ShownBookmarks? {
    if (request == null) return null
    val mergedPoints =
        buildMap {
            putAll(own.points)
            own.saved.forEach { entry ->
                val point = entry.point
                if (point != null && entry.place !in this) put(entry.place, point)
            }
        }
    val rows =
        own.saved.map {
            SavedRow(
                it.place,
                it.name ?: own.names[it.place],
                it.kept,
                it.pending,
                it.point,
                it.summary ?: own.summaries[it.place],
                it.savedAt,
                it.pointPage,
            )
        }
    val filtered =
        filterAndSortBookmarks(
            places = rows,
            sort = request.sort,
            kindFilter = request.kindFilter,
            query = request.query,
            referencePoint = request.referencePoint,
            points = mergedPoints,
        ).distinctBy { it.row.place }
    if (filtered.isEmpty()) return null
    val entriesToTellApart = rowsToTellApart(filtered.map { RowText(it.row.place, it.row.name, it.row.summary) })
    var placedCount = 0
    val places =
        filtered.map { item ->
            val row = item.row
            val point = item.point
            if (point != null) placedCount += 1
            val where = whereText(row.place, point).takeIf { RowText(row.place, row.name, row.summary).key() in entriesToTellApart }
            val distance =
                if (request.sort == BookmarkSort.Nearest) {
                    item.distanceMeters?.let { formatDistance(it, distanceUnit) }
                } else {
                    null
                }
            val details = factsLine(distance, savedLine(row.summary, where)).ifEmpty { null }
            CollectionMapPlace(
                place = row.place,
                name = row.name ?: placeText(row.place),
                line = if (point == null) NO_COLLECTION_LOCATION_TEXT else details,
                point = point,
                number = null,
                pointPage = row.pointPage || row.place in own.pointPlaces,
            )
        }
    return ShownBookmarks(request = request, places = places, placedCount = placedCount)
}

/** Builds the active [ShownPlaceList] for [config] from [own]. */
internal fun shownPlaceListOf(
    config: CollectionMapConfig?,
    own: OwnData,
    distanceUnit: DistanceUnit = DistanceUnit.Kilometres,
): ShownPlaceList? =
    when {
        config?.shownUri != null -> shownCollectionOf(config.shownUri, own)?.let(ShownPlaceList::Collection)
        config?.bookmarks != null -> shownBookmarksOf(config.bookmarks, own, distanceUnit)?.let(ShownPlaceList::Bookmarks)
        else -> null
    }

/** Count and active filter/sort line under the Bookmarked places header on the map. */
internal fun bookmarksMapCountText(shown: ShownBookmarks): String {
    val count =
        if (shown.placedCount == shown.places.size) {
            if (shown.places.size == 1) "1 place" else "${shown.places.size} places"
        } else {
            "${shown.placedCount}\u00A0of\u00A0${shown.places.size} places on map"
        }
    val filters =
        listOfNotNull(
            shown.request.kindFilter,
            shown.request.query
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.let { "“$it”" },
            shown.request.sort
                .takeIf { it != BookmarkSort.Newest }
                ?.label,
        )
    return if (filters.isEmpty()) count else (listOf(count) + filters).joinToString(FACT_SEPARATOR)
}

/** The map's bookmark badge features for [places] that have a location. */
internal fun bookmarksPinFeatures(places: List<CollectionMapPlace>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        places.mapNotNull { item ->
            val point = item.point ?: return@mapNotNull null
            Feature(
                geometry = Point(Position(longitude = point.lon, latitude = point.lat)),
                properties = JsonObject(mapOf(tapKeyProperty(item.place))),
            )
        },
    )

/** Finds the [CollectionMapPlace] whose bookmark badge was tapped from [properties]. */
internal fun bookmarksPlaceOfPin(
    properties: List<JsonObject?>,
    places: List<CollectionMapPlace>,
): CollectionMapPlace? = tappedItem(properties, places.filter { it.point != null }) { it.place }

/** The map's numbered pin features for [places] that have a location. */
internal fun collectionPinFeatures(places: List<CollectionMapPlace>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        places.mapNotNull { item ->
            val point = item.point ?: return@mapNotNull null
            val number = item.number ?: return@mapNotNull null
            Feature(
                geometry = Point(Position(longitude = point.lon, latitude = point.lat)),
                properties =
                    JsonObject(
                        mapOf(
                            tapKeyProperty(number.toString()),
                            PIN_NUMBER to JsonPrimitive(number.toString()),
                        ),
                    ),
            )
        },
    )

/** Finds the [CollectionMapPlace] whose numbered pin was tapped from [properties]. */
internal fun collectionPlaceOfPin(
    properties: List<JsonObject?>,
    places: List<CollectionMapPlace>,
): CollectionMapPlace? = tappedItem(properties, places.filter { it.number != null }) { it.number.toString() }

/** Bounding box framing every placed item of [places], or null when none has a location. */
internal fun collectionFitBounds(places: List<CollectionMapPlace>): BoundingBox? =
    fitBoundingBox(
        points = places.mapNotNull { it.point },
        marginDegrees = COLLECTION_FIT_MARGIN_DEGREES,
        maxLatDegrees = COLLECTION_FIT_MAX_LAT_DEGREES,
    )

/** Builds the [PlaceRef] to open when tapping [item] on the map or in the collection sheet. */
internal fun collectionPlaceRef(item: CollectionMapPlace): PlaceRef =
    (if (item.pointPage) savedPointPlace(item.place, item.name, item.point) else null)
        ?: PlaceRef(
            uri = item.place,
            name = item.name,
            point = item.point,
            osm = osmIdFromUrl(item.place),
            source = PlaceSource.Map,
        )

/**
 * Draws the collection's numbered purple pins on the map (`1`, `2`, ...) using the same circle+border
 * pin painter as route stops so numbers render cleanly offline without glyph-server fonts.
 */
@Composable
internal fun CollectionPins(
    places: List<CollectionMapPlace>,
    onSelect: (CollectionMapPlace) -> Unit,
) {
    val placed = remember(places) { places.filter { it.point != null && it.number != null } }
    if (placed.isEmpty()) return
    val features = remember(placed) { collectionPinFeatures(placed) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    val textMeasurer = rememberTextMeasurer()
    val oneDigitStyle = numberedPinTextStyle(13.dp)
    val twoDigitStyle = numberedPinTextStyle(12.dp)
    val threeDigitStyle = numberedPinTextStyle(10.dp)
    placed.forEach { item ->
        val number = item.number ?: return@forEach
        val label = number.toString()
        val textStyle =
            when {
                label.length >= 3 -> threeDigitStyle
                label.length == 2 -> twoDigitStyle
                else -> oneDigitStyle
            }
        key(number, item.place, item.point) {
            val painter =
                remember(label, textMeasurer, textStyle) {
                    NumberedPinPainter(
                        label = label,
                        textMeasurer = textMeasurer,
                        textStyle = textStyle,
                        fillColor = MapColors.Bookmark,
                        borderColor = Color.White,
                    )
                }
            SymbolLayer(
                id = "$COLLECTION_PIN_LAYER_PREFIX$number",
                source = source,
                filter = feature[PIN_NUMBER].asString() eq const(label),
                iconImage = image(painter, COLLECTION_PIN_SIZE),
                iconAllowOverlap = const(true),
                iconIgnorePlacement = const(true),
                onClick = { clicked ->
                    val tapped = collectionPlaceOfPin(clicked.map { it.properties }, placed)
                    if (tapped != null) {
                        onSelect(tapped)
                        ClickResult.Consume
                    } else {
                        ClickResult.Pass
                    }
                },
            )
        }
    }
}

/** Draws all placed bookmarks on the map in one [SymbolLayer] using the purple bookmark badge. */
@Composable
internal fun BookmarksMapPins(
    places: List<CollectionMapPlace>,
    onSelect: (CollectionMapPlace) -> Unit,
) {
    val placed = remember(places) { places.filter { it.point != null } }
    if (placed.isEmpty()) return
    val features = remember(placed) { bookmarksPinFeatures(placed) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    val painter = rememberVectorPainter(remember { savedPinIcon() })
    SymbolLayer(
        id = BOOKMARKS_MAP_LAYER_ID,
        source = source,
        iconImage = image(painter, SavedPinSize),
        iconAllowOverlap = const(true),
        iconIgnorePlacement = const(true),
        onClick = { clicked ->
            val tapped = bookmarksPlaceOfPin(clicked.map { it.properties }, placed)
            if (tapped != null) {
                onSelect(tapped)
                ClickResult.Consume
            } else {
                ClickResult.Pass
            }
        },
    )
}

/**
 * The phone bottom sheet showing a collection's places on the map: opens at half height, drags up
 * to full to browse long lists, lowers to header + first row (returning to the top of the list),
 * and closes on drag down, Back, or TalkBack Close (no Close button on phone sheets per design rule).
 */
@Composable
fun CollectionSheet(
    shown: ShownCollection,
    stop: SheetStop,
    onStopChange: (SheetStop) -> Unit,
    onClosed: () -> Unit,
    onSelectPlace: (CollectionMapPlace) -> Unit,
    frame: SheetFrame,
    modifier: Modifier = Modifier,
) {
    PlaceListSheet(
        shown = ShownPlaceList.Collection(shown),
        stop = stop,
        onStopChange = onStopChange,
        onClosed = onClosed,
        onSelectPlace = onSelectPlace,
        frame = frame,
        modifier = modifier,
    )
}

/** Phone bottom sheet showing the filtered/sorted bookmarked places on the map. */
@Composable
fun BookmarksSheet(
    shown: ShownBookmarks,
    stop: SheetStop,
    onStopChange: (SheetStop) -> Unit,
    onClosed: () -> Unit,
    onSelectPlace: (CollectionMapPlace) -> Unit,
    frame: SheetFrame,
    modifier: Modifier = Modifier,
) {
    PlaceListSheet(
        shown = ShownPlaceList.Bookmarks(shown),
        stop = stop,
        onStopChange = onStopChange,
        onClosed = onClosed,
        onSelectPlace = onSelectPlace,
        frame = frame,
        modifier = modifier,
    )
}

@Composable
private fun PlaceListSheet(
    shown: ShownPlaceList,
    stop: SheetStop,
    onStopChange: (SheetStop) -> Unit,
    onClosed: () -> Unit,
    onSelectPlace: (CollectionMapPlace) -> Unit,
    frame: SheetFrame,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    var restsAt by remember { mutableStateOf(SheetStop.Hidden) }
    LaunchedEffect(listState) { keepListStartAtLowest(listState) { restsAt == SheetStop.Lowest } }
    var firstRowEnd by remember { mutableIntStateOf(0) }
    val firstKey =
        if (shown.places.isNotEmpty()) {
            "item:0"
        } else if (shown.description != null) {
            "desc"
        } else {
            null
        }
    LaunchedEffect(listState, firstKey) {
        if (firstKey == null) {
            firstRowEnd = 0
            return@LaunchedEffect
        }
        snapshotFlow { firstCollectionRowEnd(listState.layoutInfo, firstKey) }.filterNotNull().collect { firstRowEnd = it }
    }
    MapSheet(
        stop = stop,
        onStopChange = onStopChange,
        paneTitle = shown.title,
        topSpace = frame.topSpace,
        bottomInset = frame.bottomInset,
        modifier = modifier,
        heights = SheetHeights.Three,
        onClosed = onClosed,
        sheetModifier = frame.sheetModifier,
        above = frame.above,
        ride = frame.ride,
        snackbars = frame.snackbars,
        snackbarSpace = frame.snackbarSpace,
        onMapBottom = frame.onMapBottom,
        onRestStop = { restsAt = it },
        listBody = true,
        lowestBody = firstRowEnd,
        header = { PlaceListMapHeader(shown, onClose = null) },
        body = {
            val badgeSize = collectionBadgeSize()
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = Space.sm),
            ) {
                shown.description?.let { desc ->
                    item(key = "desc") { CollectionDescription(desc) }
                }
                itemsIndexed(shown.places, key = { index, _ -> "item:$index" }) { _, item ->
                    CollectionPlaceRow(item, badgeSize = badgeSize, onClick = { onSelectPlace(item) })
                }
                shown.otherItemsText?.takeIf { shown.otherItems > 0 }?.let { text ->
                    item(key = "others") { CollectionOtherItemsNote(shown.otherItems, text) }
                }
            }
        },
    )
}

/**
 * Where [key] ends from the collection list's top while at scroll 0, or null while scrolled away so
 * scrolling never shrinks [CollectionSheet]'s lowest stop.
 */
internal fun firstCollectionRowEnd(
    layout: LazyListLayoutInfo,
    key: String,
): Int? {
    val shown = layout.visibleItemsInfo
    val top = shown.firstOrNull() ?: return null
    if (top.index != 0 || top.offset != 0) return null
    val row = shown.firstOrNull { it.key == key }
    val end = (row ?: shown.last()).let { it.offset + it.size - layout.viewportStartOffset }
    return if (row == null) end + layout.afterContentPadding + 1 else end
}

/** Wide-screen side panel showing a collection's places on the map, with Close in its header. */
@Composable
fun CollectionPanel(
    shown: ShownCollection,
    onClose: () -> Unit,
    onSelectPlace: (CollectionMapPlace) -> Unit,
    modifier: Modifier = Modifier,
) {
    PlaceListPanel(
        shown = ShownPlaceList.Collection(shown),
        onClose = onClose,
        onSelectPlace = onSelectPlace,
        modifier = modifier,
    )
}

/** Wide-screen side panel showing the filtered/sorted bookmarked places on the map, with Close in its header. */
@Composable
fun BookmarksPanel(
    shown: ShownBookmarks,
    onClose: () -> Unit,
    onSelectPlace: (CollectionMapPlace) -> Unit,
    modifier: Modifier = Modifier,
) {
    PlaceListPanel(
        shown = ShownPlaceList.Bookmarks(shown),
        onClose = onClose,
        onSelectPlace = onSelectPlace,
        modifier = modifier,
    )
}

@Composable
private fun PlaceListPanel(
    shown: ShownPlaceList,
    onClose: () -> Unit,
    onSelectPlace: (CollectionMapPlace) -> Unit,
    modifier: Modifier = Modifier,
) {
    val badgeSize = collectionBadgeSize()
    LazySidePanel(
        title = shown.title,
        modifier = modifier,
        header = { PlaceListMapHeader(shown, onClose = onClose) },
    ) {
        shown.description?.let { desc ->
            item(key = "desc") { CollectionDescription(desc) }
        }
        itemsIndexed(shown.places, key = { index, _ -> "item:$index" }) { _, item ->
            CollectionPlaceRow(item, badgeSize = badgeSize, onClick = { onSelectPlace(item) })
        }
        shown.otherItemsText?.takeIf { shown.otherItems > 0 }?.let { text ->
            item(key = "others") { CollectionOtherItemsNote(shown.otherItems, text) }
        }
    }
}

@Composable
private fun CollectionDescription(description: String) {
    Text(
        description,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.xs),
    )
}

@Composable
private fun PlaceListMapHeader(
    shown: ShownPlaceList,
    onClose: (() -> Unit)?,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(
                start = Space.lg,
                end = if (onClose != null) Space.xs else Space.lg,
                top = Space.sm,
                bottom = Space.sm,
            ),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f).padding(top = if (onClose != null) Space.sm else 0.dp)) {
            Text(
                text = shown.title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.size(Space.xs))
            val kept = shown.kept
            if (kept != null) {
                KeptLine(kept) {
                    Text(shown.countText)
                }
            } else {
                Text(
                    text = shown.countText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onClose != null) {
            IconButton(onClick = onClose) {
                Icon(AppIcons.Close, contentDescription = shown.closeDescription)
            }
        }
    }
}

@Composable
private fun CollectionOtherItemsNote(
    otherItems: Int,
    otherItemsText: String,
) {
    val why = if (otherItems == 1) "it is not a place" else "they are not places"
    PageIntro("$otherItemsText not shown: $why.")
}

@Composable
private fun collectionBadgeSize(): Dp =
    maxOf(
        COLLECTION_BADGE_SIZE,
        COLLECTION_BADGE_SIZE * LocalDensity.current.fontScale.coerceIn(1f, 1.8f),
    )

@Composable
private fun CollectionPlaceRow(
    item: CollectionMapPlace,
    badgeSize: Dp,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .clickable(onClickLabel = "Open place", onClick = onClick)
            .padding(horizontal = Space.lg, vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CollectionBadge(item, badgeSize)
        Spacer(Modifier.width(Space.lg))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = ROW_LINES,
                overflow = TextOverflow.Ellipsis,
            )
            item.line?.let { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = SUMMARY_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CollectionBadge(
    item: CollectionMapPlace,
    badgeSize: Dp,
) {
    when {
        item.number != null -> {
            val label = item.number.toString()
            val style =
                if (label.length >= 3) {
                    MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                } else {
                    MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                }
            Box(
                Modifier
                    .defaultMinSize(minWidth = badgeSize, minHeight = badgeSize)
                    .clip(CircleShape)
                    .background(MapColors.Bookmark)
                    .padding(horizontal = if (label.length >= 3) Space.xs else 0.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = style,
                    color = Color.White,
                    maxLines = 1,
                )
            }
        }

        item.point != null -> {
            Box(
                Modifier
                    .size(badgeSize)
                    .clip(CircleShape)
                    .background(MapColors.Bookmark),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    AppIcons.Bookmark,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(badgeSize * 0.58f),
                )
            }
        }

        else -> {
            Box(Modifier.size(badgeSize), contentAlignment = Alignment.Center) {
                Icon(
                    AppIcons.Place,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Whether an active [LinkedPlaces] opening came from outside the collection (an incoming link or
 * Bookmarks/Account) rather than from tapping an unplaced item inside the collection itself.
 */
internal fun isExternalLinkedPlaceOpening(
    linkedPlaceOpening: Boolean,
    linkedPlaceGeneration: Int,
    collectionLinkedGeneration: Int?,
): Boolean = linkedPlaceOpening && linkedPlaceGeneration != collectionLinkedGeneration

/**
 * The map pin location for the open place, falling back to [openCardPoint] when a place without
 * a known location on the phone loads its card point via Pinakes resolve.
 */
fun resolvedPinnedPoint(
    pickingMapEnd: Boolean,
    linkedPlace: LinkedPlaceState,
    tapped: PlaceRef?,
    shownPlace: PlaceRef?,
    openCardPoint: Pair<String, GeoPoint>?,
): GeoPoint? {
    if (pickingMapEnd) return null
    linkedPlace.place
        ?.takeIf { linkedPlace.route == null && it.pinned }
        ?.point
        ?.let { return it }
    tapped?.point?.let { return it }
    val shown = shownPlace ?: return null
    if (shown.point != null || shown.pointIsView || shown.query != null) return null
    return openCardPoint?.takeIf { it.first == shown.uri }?.second
}

/**
 * Padding for fitting a collection's places into the map left in view: under the search bar (plus
 * safe-area inset, any active notice via [roomTop], and room for a pin at the top edge), above the
 * half-height sheet on a phone or beside the side panel on a wide screen.
 */
internal fun collectionFitPadding(
    size: DpSize?,
    roomTop: Dp = 0.dp,
    safeTop: Dp = 0.dp,
): DpPadding {
    val topClearance = maxOf(roomTop, uncoveredMapTop(safeTop, 0.dp))
    val wantedTop = maxOf(COLLECTION_FIT_TOP, topClearance + COLLECTION_PIN_TOP_MARGIN)
    if (size != null && size.width >= SidePanelMinWidth) {
        val left = sidePanelWidth(size.width) + COLLECTION_FIT_SIDE
        val wantedBottom = 120.dp
        val room = size.height - minOf(size.height / 2, COLLECTION_MIN_ROOM)
        val wanted = wantedTop + wantedBottom
        val scale = if (wanted > room) room / wanted else 1f
        return DpPadding(
            left = left,
            top = wantedTop * scale,
            right = COLLECTION_FIT_SIDE,
            bottom = wantedBottom * scale,
        )
    }
    val wantedBottom = (size?.height ?: 800.dp) / 2 + 120.dp
    if (size == null) {
        return DpPadding(left = COLLECTION_FIT_SIDE, top = wantedTop, right = COLLECTION_FIT_SIDE, bottom = wantedBottom)
    }
    val minRoom = minOf(size.height / 2, COLLECTION_MIN_ROOM)
    val available = (size.height - minRoom).coerceAtLeast(0.dp)
    val (top, bottom) =
        when {
            wantedTop + wantedBottom <= available -> {
                wantedTop to wantedBottom
            }

            wantedTop <= available -> {
                wantedTop to (available - wantedTop)
            }

            else -> {
                val scale = available / (wantedTop + wantedBottom)
                (wantedTop * scale) to (wantedBottom * scale)
            }
        }
    val across = if (size.width < COLLECTION_FIT_SIDE * 4) size.width / 4 else COLLECTION_FIT_SIDE
    return DpPadding(
        left = across,
        top = top,
        right = across,
        bottom = bottom,
    )
}

/**
 * Wires the collection or bookmarks map state, one-shot bounds fit, Back handling, and sheet/panel
 * slot for [MapRoute], keeping the register count out of [MapRoute].
 */
@Composable
internal fun rememberCollectionMapUi(
    config: CollectionMapConfig?,
    own: OwnData?,
    shown: ShownPlaceList?,
    findOverturePlace: (suspend (uri: String) -> PlaceRef?)?,
    searchOpen: Boolean,
    linkedPlaceOpening: Boolean,
    linkedPlaceGeneration: Int,
    latestLinkedPlaceGeneration: () -> Int,
    trackOpenedAt: Long?,
    mapTaken: Boolean,
    hasPlacePage: Boolean,
    onPrepareFit: () -> Unit,
    openTapped: (PlaceRef) -> Unit,
    openLinkedPlace: ((String) -> Int)?,
    showLinkedPlace: ((PlaceRef) -> Int)? = null,
    onPinSelect: ((CollectionMapPlace) -> Unit) -> Unit,
    mapState: MapState,
    moves: CameraMoves,
    latestRoomTop: () -> Dp = { 0.dp },
    linkedGenerationState: MutableState<Int?>? = null,
): PlacePageSlot? {
    val safeTop = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    return rememberPlaceListMapSlot(
        config = config,
        own = own,
        shown = shown,
        findOverturePlace = findOverturePlace,
        searchOpen = searchOpen,
        linkedPlaceOpening = linkedPlaceOpening,
        linkedPlaceGeneration = linkedPlaceGeneration,
        latestLinkedPlaceGeneration = latestLinkedPlaceGeneration,
        trackOpenedAt = trackOpenedAt,
        mapTaken = mapTaken,
        hasPlacePage = hasPlacePage,
        onPrepareFit = onPrepareFit,
        openTapped = openTapped,
        openLinkedPlace = openLinkedPlace,
        showLinkedPlace = showLinkedPlace,
        onPinSelect = onPinSelect,
        awaitViewportSize = { snapshotFlow { mapState.viewport?.size }.filterNotNull().first() },
        fitList = { current, size ->
            val bounds = collectionFitBounds(current.places) ?: return@rememberPlaceListMapSlot
            moves.toFit(bounds, CameraFit(fitPadding = collectionFitPadding(size, roomTop = latestRoomTop(), safeTop = safeTop)))
        },
        linkedGenerationState = linkedGenerationState,
    )
}

/**
 * Builds the [PlacePageSlot] for a shown collection on the map, keeping the collection open
 * behind places it opens itself while closing on searches or external link openings.
 */
@Composable
fun rememberCollectionMapSlot(
    config: CollectionMapConfig?,
    own: OwnData?,
    shown: ShownCollection?,
    findOverturePlace: (suspend (uri: String) -> PlaceRef?)?,
    searchOpen: Boolean,
    linkedPlaceOpening: Boolean,
    linkedPlaceGeneration: Int,
    latestLinkedPlaceGeneration: () -> Int,
    trackOpenedAt: Long?,
    mapTaken: Boolean,
    hasPlacePage: Boolean,
    onPrepareFit: () -> Unit,
    openTapped: (PlaceRef) -> Unit,
    openLinkedPlace: ((String) -> Int)?,
    onPinSelect: ((CollectionMapPlace) -> Unit) -> Unit,
    awaitViewportSize: suspend () -> DpSize,
    fitCollection: suspend (ShownCollection, DpSize) -> Unit,
    showLinkedPlace: ((PlaceRef) -> Int)? = null,
    linkedGenerationState: MutableState<Int?>? = null,
    linkedGenerationToken: Long = linkedGenerationProcessToken,
): PlacePageSlot? =
    rememberPlaceListMapSlot(
        config = config,
        own = own,
        shown = shown?.let(ShownPlaceList::Collection),
        findOverturePlace = findOverturePlace,
        searchOpen = searchOpen,
        linkedPlaceOpening = linkedPlaceOpening,
        linkedPlaceGeneration = linkedPlaceGeneration,
        latestLinkedPlaceGeneration = latestLinkedPlaceGeneration,
        trackOpenedAt = trackOpenedAt,
        mapTaken = mapTaken,
        hasPlacePage = hasPlacePage,
        onPrepareFit = onPrepareFit,
        openTapped = openTapped,
        openLinkedPlace = openLinkedPlace,
        onPinSelect = onPinSelect,
        awaitViewportSize = awaitViewportSize,
        fitList = { list, size ->
            if (list is ShownPlaceList.Collection) fitCollection(list.shown, size)
        },
        showLinkedPlace = showLinkedPlace,
        linkedGenerationState = linkedGenerationState,
        linkedGenerationToken = linkedGenerationToken,
    )

/** Builds the [PlacePageSlot] for a shown bookmarks view on the map. */
@Composable
fun rememberBookmarksMapSlot(
    config: CollectionMapConfig?,
    own: OwnData?,
    shown: ShownBookmarks?,
    findOverturePlace: (suspend (uri: String) -> PlaceRef?)?,
    searchOpen: Boolean,
    linkedPlaceOpening: Boolean,
    linkedPlaceGeneration: Int,
    latestLinkedPlaceGeneration: () -> Int,
    trackOpenedAt: Long?,
    mapTaken: Boolean,
    hasPlacePage: Boolean,
    onPrepareFit: () -> Unit,
    openTapped: (PlaceRef) -> Unit,
    openLinkedPlace: ((String) -> Int)?,
    onPinSelect: ((CollectionMapPlace) -> Unit) -> Unit,
    awaitViewportSize: suspend () -> DpSize,
    fitBookmarks: suspend (ShownBookmarks, DpSize) -> Unit,
    showLinkedPlace: ((PlaceRef) -> Int)? = null,
    linkedGenerationState: MutableState<Int?>? = null,
    linkedGenerationToken: Long = linkedGenerationProcessToken,
): PlacePageSlot? =
    rememberPlaceListMapSlot(
        config = config,
        own = own,
        shown = shown?.let(ShownPlaceList::Bookmarks),
        findOverturePlace = findOverturePlace,
        searchOpen = searchOpen,
        linkedPlaceOpening = linkedPlaceOpening,
        linkedPlaceGeneration = linkedPlaceGeneration,
        latestLinkedPlaceGeneration = latestLinkedPlaceGeneration,
        trackOpenedAt = trackOpenedAt,
        mapTaken = mapTaken,
        hasPlacePage = hasPlacePage,
        onPrepareFit = onPrepareFit,
        openTapped = openTapped,
        openLinkedPlace = openLinkedPlace,
        onPinSelect = onPinSelect,
        awaitViewportSize = awaitViewportSize,
        fitList = { list, size ->
            if (list is ShownPlaceList.Bookmarks) fitBookmarks(list.shown, size)
        },
        showLinkedPlace = showLinkedPlace,
        linkedGenerationState = linkedGenerationState,
        linkedGenerationToken = linkedGenerationToken,
    )

internal val linkedGenerationProcessToken: Long = kotlin.random.Random.nextLong()

@Composable
private fun rememberPlaceListMapSlot(
    config: CollectionMapConfig?,
    own: OwnData?,
    shown: ShownPlaceList?,
    findOverturePlace: (suspend (uri: String) -> PlaceRef?)?,
    searchOpen: Boolean,
    linkedPlaceOpening: Boolean,
    linkedPlaceGeneration: Int,
    latestLinkedPlaceGeneration: () -> Int,
    trackOpenedAt: Long?,
    mapTaken: Boolean,
    hasPlacePage: Boolean,
    onPrepareFit: () -> Unit,
    openTapped: (PlaceRef) -> Unit,
    openLinkedPlace: ((String) -> Int)?,
    onPinSelect: ((CollectionMapPlace) -> Unit) -> Unit,
    awaitViewportSize: suspend () -> DpSize,
    fitList: suspend (ShownPlaceList, DpSize) -> Unit,
    showLinkedPlace: ((PlaceRef) -> Int)? = null,
    linkedGenerationState: MutableState<Int?>? = null,
    linkedGenerationToken: Long = linkedGenerationProcessToken,
): PlacePageSlot? {
    val active = config?.isActive == true
    val listsKnown = own?.listsKnown == true
    val bookmarksKnown = own?.take != null || listsKnown
    LaunchedEffect(config?.shownUri, config?.bookmarks, shown == null, listsKnown, bookmarksKnown) {
        val gone =
            when {
                config?.shownUri != null -> shown == null && listsKnown
                config?.bookmarks != null -> shown == null && bookmarksKnown
                else -> false
            }
        if (gone) config?.onClose?.invoke()
    }
    var seenTrackAt by remember { mutableStateOf(trackOpenedAt) }
    LaunchedEffect(trackOpenedAt) {
        if (trackOpenedAt != null && trackOpenedAt != seenTrackAt && active) {
            config.onClose()
        }
        seenTrackAt = trackOpenedAt
    }
    val scope: CoroutineScope = rememberCoroutineScope()
    var overtureJob by remember { mutableStateOf<Job?>(null) }
    val fallbackLinkedGenState = rememberSaveable(linkedGenerationToken) { mutableStateOf<Int?>(null) }
    var collectionLinkedGen by (linkedGenerationState ?: fallbackLinkedGenState)
    LaunchedEffect(config?.shownUri, config?.bookmarks) {
        overtureJob?.cancel()
        if (!active) collectionLinkedGen = null
    }
    val linkedPlaceFromElsewhere =
        isExternalLinkedPlaceOpening(
            linkedPlaceOpening = linkedPlaceOpening,
            linkedPlaceGeneration = linkedPlaceGeneration,
            collectionLinkedGeneration = collectionLinkedGen,
        )
    LaunchedEffect(searchOpen, linkedPlaceFromElsewhere) {
        if ((searchOpen || linkedPlaceFromElsewhere) && active) {
            config.onClose()
        }
    }
    var fittedRequestId by rememberSaveable { mutableLongStateOf(0L) }
    val requestId = config?.requestId ?: 0L
    LaunchedEffect(requestId, shown != null, mapTaken) {
        val current = shown ?: return@LaunchedEffect
        if (mapTaken || requestId <= 0L || requestId == fittedRequestId) return@LaunchedEffect
        collectionLinkedGen = null
        onPrepareFit()
        val size = awaitViewportSize()
        fittedRequestId = requestId
        fitList(current, size)
    }
    val visible = shown?.takeIf { !searchOpen && !linkedPlaceFromElsewhere && !mapTaken }

    fun openFallback(item: CollectionMapPlace) {
        if (item.point == null && openLinkedPlace != null) {
            collectionLinkedGen = openLinkedPlace(item.place)
        } else {
            openTapped(collectionPlaceRef(item))
        }
    }
    val onSelectPlace: (CollectionMapPlace) -> Unit = select@{ item ->
        if (mapTaken) return@select
        val lookup = findOverturePlace?.takeIf { !item.pointPage && osmIdFromUrl(item.place) == null }
        if (lookup == null) {
            overtureJob?.cancel()
            openFallback(item)
        } else {
            val startGen = latestLinkedPlaceGeneration()
            overtureJob?.cancel()
            overtureJob =
                scope.launch {
                    val ovRef = lookup(item.place)
                    if (latestLinkedPlaceGeneration() != startGen) return@launch
                    if (ovRef == null) {
                        openFallback(item)
                    } else if (item.point == null && showLinkedPlace != null) {
                        collectionLinkedGen = showLinkedPlace(ovRef)
                    } else {
                        openTapped(ovRef)
                    }
                }
        }
    }
    SideEffect { onPinSelect(onSelectPlace) }
    val closeList = { config?.onClose?.invoke() ?: Unit }
    var sheetStop by rememberSaveable(visible?.mapKey, requestId) { mutableStateOf(SheetStop.Half) }
    var sheetShown by remember { mutableStateOf(false) }
    SystemBack(enabled = visible != null && !hasPlacePage) {
        if (sheetShown) sheetStop = SheetStop.Hidden else closeList()
    }
    return visible?.takeIf { !hasPlacePage }?.let { open ->
        PlacePageSlot(
            shows = open.mapKey,
            full = sheetStop == SheetStop.Full,
            sheet = { frame ->
                DisposableEffect(Unit) {
                    sheetShown = true
                    onDispose { sheetShown = false }
                }
                key(open.mapKey, requestId) {
                    PlaceListSheet(
                        shown = open,
                        stop = sheetStop,
                        onStopChange = { sheetStop = it },
                        onClosed = closeList,
                        onSelectPlace = onSelectPlace,
                        frame = frame,
                    )
                }
            },
            panel = { modifier ->
                PlaceListPanel(
                    shown = open,
                    onClose = closeList,
                    onSelectPlace = onSelectPlace,
                    modifier = modifier,
                )
            },
        )
    }
}
