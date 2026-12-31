package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.waypointPlace
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceCredit
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePart
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.WikipediaSummary
import to.pubky.maps.tracks.Waypoint
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceAboutTest {
    @get:Rule
    val compose = createComposeRule()

    private val ref =
        PlaceRef(
            uri = "https://www.openstreetmap.org/relation/3768127",
            name = "Kunsthaus",
            point = GeoPoint(47.3702241, 8.5479797),
            osm = OsmId(OsmType.Relation, 3768127),
            source = PlaceSource.Pinakes,
        )

    private val context =
        PlacePageContext(
            now = LocalDateTime(2026, 11, 25, 13, 0),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.of("Europe/Zurich"),
            language = "en",
            distance = "790 m",
        )

    private val longExtract =
        "The Kunsthaus Zürich is an art museum in Zurich. It is the biggest art museum in Switzerland by area " +
            "and houses one of the most important art collections in Switzerland, ranging from the Middle Ages to " +
            "contemporary art, with particular emphasis on Swiss art, Dada, Edvard Munch, and modern sculpture " +
            "including Alberto Giacometti across its historic Moser building and the 2021 Chipperfield extension. " +
            "The museum traces its origins to the Zürich Art Society founded in 1787 and moved into Karl Moser's " +
            "building at Heimplatz in 1910, opposite the Schauspielhaus Zürich."

    @Test
    fun longWikipediaIntroCollapsesWithMoreExpandsInPlaceAndLinksArticleAndCredit() {
        val opened = mutableListOf<String>()
        val page =
            PlacePageState(
                place = ref,
                wikipedia =
                    WikipediaSummary(
                        extract = longExtract,
                        url = "https://en.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich",
                        lang = "en",
                        title = "Kunsthaus Zürich",
                    ),
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        page,
                        context,
                        PlacePageActions(
                            onClose = {},
                            onShare = null,
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = { opened += it },
                            onLoadMorePosts = {},
                        ),
                    )
                }
            }
        }

        compose.onNodeWithText("About").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("More").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Read on Wikipedia").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Wikipedia, CC BY-SA 4.0").performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("More").performScrollTo().performClick()
        compose.onAllNodesWithText("More").assertCountEquals(0)

        compose.onNodeWithText("Read on Wikipedia").performScrollTo().performClick()
        compose.onNodeWithText("Wikipedia, CC BY-SA 4.0").performScrollTo().performClick()
        assertEquals(
            listOf("https://en.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich", ServerDefaults.CC_BY_SA_4_URL),
            opened,
        )
    }

    @Test
    fun noAboutSectionWhenNeitherWikipediaNorCardDescriptionExists() {
        val page =
            PlacePageState(
                place = ref,
                card =
                    PlaceCardInfo(
                        id = "id",
                        uri = ref.uri,
                        name = "Kunsthaus",
                        type = "Museum",
                        category = "tourism/museum",
                        address = null,
                        lat = 47.3702241,
                        lon = 8.5479797,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = listOf(ref.uri),
                        collections = 0,
                        facts = emptyMap(),
                    ),
                wikipedia = null,
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        page,
                        context,
                        PlacePageActions(
                            onClose = {},
                            onShare = null,
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                        ),
                    )
                }
            }
        }
        compose.onAllNodesWithText("About").assertCountEquals(0)
        compose.onAllNodesWithText("Wikipedia, CC BY-SA 4.0").assertCountEquals(0)
    }

    @Test
    fun shortWikipediaIntroHasNoMoreButtonAndPinakesFallbackKeepsCredit() {
        val shortPage =
            PlacePageState(
                place = ref,
                wikipedia =
                    WikipediaSummary(
                        extract = "Art museum in Zürich.",
                        url = "https://en.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich",
                        lang = "en",
                        title = "Kunsthaus Zürich",
                    ),
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        shortPage,
                        context,
                        PlacePageActions(
                            onClose = {},
                            onShare = null,
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                        ),
                    )
                }
            }
        }
        compose.onNodeWithText("About").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("More").assertCountEquals(0)
        compose.onNodeWithText("Read on Wikipedia").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Wikipedia, CC BY-SA 4.0").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun pinakesCardDescriptionShowsWithOwnCreditBeforeWikipediaArrives() {
        val instantPage =
            PlacePageState(
                place = ref,
                card =
                    PlaceCardInfo(
                        id = "id",
                        uri = ref.uri,
                        name = "Kunsthaus",
                        type = "Museum",
                        category = "tourism/museum",
                        address = null,
                        lat = 47.3702241,
                        lon = 8.5479797,
                        description = "Instant Pinakes summary.",
                        image = null,
                        credits =
                            listOf(
                                PlaceCredit("description", null, "CC0-1.0", null, "https://www.wikidata.org/wiki/Q685038", "wikidata"),
                            ),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = listOf(ref.uri),
                        collections = 0,
                        facts = emptyMap(),
                    ),
                wikipedia = null,
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        instantPage,
                        context,
                        PlacePageActions(
                            onClose = {},
                            onShare = null,
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                        ),
                    )
                }
            }
        }
        compose.onNodeWithText("About").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Instant Pinakes summary.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Text: Wikidata\u00A0· CC0 1.0").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Wikipedia, CC BY-SA 4.0").assertCountEquals(0)
    }

    @Test
    fun travelGuideSectionCollapsesWithMoreExpandsInPlaceAndLinksArticleAndCredit() {
        val opened = mutableListOf<String>()
        val page =
            PlacePageState(
                place = ref.copy(name = "Zürich", category = "place/city"),
                wikivoyage =
                    WikipediaSummary(
                        extract =
                            "Zurich (German: Zürich, Swiss German: Züri) is the largest city in Switzerland and an " +
                                "international financial centre. Zurich is close to some excellent skiing resorts and " +
                                "many people headed for the Swiss Alps don't spend much time in Zurich itself, but " +
                                "you'd be missing a lot if you don't explore its old town, lakeside promenades, " +
                                "vibrant neighborhoods, and museums.",
                        url = "https://en.wikivoyage.org/wiki/Zurich",
                        lang = "en",
                        title = "Zurich",
                    ),
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        page,
                        context,
                        PlacePageActions(
                            onClose = {},
                            onShare = null,
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = { opened += it },
                            onLoadMorePosts = {},
                        ),
                    )
                }
            }
        }

        compose.onNodeWithText("Travel guide").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("More").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Read on Wikivoyage").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Wikivoyage, CC BY-SA 4.0").performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("More").performScrollTo().performClick()
        compose.onAllNodesWithText("More").assertCountEquals(0)

        compose.onNodeWithText("Read on Wikivoyage").performScrollTo().performClick()
        compose.onNodeWithText("Wikivoyage, CC BY-SA 4.0").performScrollTo().performClick()
        assertEquals(
            listOf("https://en.wikivoyage.org/wiki/Zurich", ServerDefaults.CC_BY_SA_4_URL),
            opened,
        )
    }

    @Test
    fun noTravelGuideSectionWhenWikivoyageIsAbsent() {
        val page =
            PlacePageState(
                place = ref.copy(name = "Zürich", category = "place/city"),
                wikivoyage = null,
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        page,
                        context,
                        PlacePageActions(
                            onClose = {},
                            onShare = null,
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                        ),
                    )
                }
            }
        }
        compose.onAllNodesWithText("Travel guide").assertCountEquals(0)
        compose.onAllNodesWithText("Read on Wikivoyage").assertCountEquals(0)
        compose.onAllNodesWithText("Wikivoyage, CC BY-SA 4.0").assertCountEquals(0)
    }

    @Test
    fun linkedCollectionWaypointHidesRepeatedSummaryOnceCardAnswersWithKindAndAddress() {
        val osm = OsmId(OsmType.Node, 1234)
        val linked =
            waypointPlace(
                Waypoint(
                    name = "Café Schober",
                    point = GeoPoint(47.37171, 8.54513),
                    description = "Café · Napfgasse 4, 8001 Zürich",
                    osm = osm,
                ),
            )
        val page =
            PlacePageState(
                place = linked,
                card =
                    PlaceCardInfo(
                        id = "id",
                        uri = linked.uri,
                        name = "Café Schober",
                        type = "CafeOrCoffeeShop",
                        category = "amenity/cafe",
                        address = "Napfgasse 4, 8001 Zürich",
                        lat = 47.37171,
                        lon = 8.54513,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = listOf(linked.uri),
                        collections = 0,
                        facts = emptyMap(),
                    ),
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        page,
                        context,
                        PlacePageActions(
                            onClose = {},
                            onShare = null,
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                        ),
                    )
                }
            }
        }
        compose.onAllNodesWithText("From the file").assertCountEquals(0)
        compose.onAllNodesWithText("Café · Napfgasse 4, 8001 Zürich").assertCountEquals(0)
    }

    @Test
    fun linkedWaypointShowsFromTheFileWhenOfflineOrNoteAddsToCardAndPlainWaypointStaysUntouched() {
        val osm = OsmId(OsmType.Node, 1234)
        val offlineLinked =
            PlacePageState(
                place =
                    waypointPlace(
                        Waypoint(
                            name = "Café Schober",
                            point = GeoPoint(47.37171, 8.54513),
                            description = "Café · Napfgasse 4, 8001 Zürich",
                            osm = osm,
                        ),
                    ),
                loading = emptySet(),
                failed = setOf(PlacePart.Card),
            )
        val noteWithCard =
            PlacePageState(
                place =
                    waypointPlace(
                        Waypoint(
                            name = "Café Schober",
                            point = GeoPoint(47.37171, 8.54513),
                            description = "Best espresso in town.",
                            osm = osm,
                        ),
                    ),
                card =
                    PlaceCardInfo(
                        id = "id",
                        uri = "https://www.openstreetmap.org/node/1234",
                        name = "Café Schober",
                        type = "CafeOrCoffeeShop",
                        category = "amenity/cafe",
                        address = "Napfgasse 4, 8001 Zürich",
                        lat = 47.37171,
                        lon = 8.54513,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = listOf("https://www.openstreetmap.org/node/1234"),
                        collections = 0,
                        facts = emptyMap(),
                    ),
                loading = emptySet(),
            )
        val plainWaypoint =
            PlacePageState(
                place = waypointPlace(Waypoint("Uto Kulm", GeoPoint(47.3497, 8.4914), "Summit of the Uetliberg.")),
                loading = emptySet(),
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
            )

        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceSections(offlineLinked, context, actions)
                    PlaceSections(noteWithCard, context, actions)
                    PlaceSections(plainWaypoint, context, actions)
                }
            }
        }
        compose.onAllNodesWithText("From the file").assertCountEquals(2)
        compose.onNodeWithText("Café · Napfgasse 4, 8001 Zürich").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Best espresso in town.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Summit of the Uetliberg.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun linkedWaypointHidesFromTheFileWhileLoadingAndWhenAboutOrCardDescriptionShows() {
        val osm = OsmId(OsmType.Node, 1234)
        val linked =
            waypointPlace(
                Waypoint(
                    name = "Café Schober",
                    point = GeoPoint(47.37171, 8.54513),
                    description = "Best espresso in town.",
                    osm = osm,
                ),
            )
        val loadingPage = PlacePageState(place = linked, loading = setOf(PlacePart.Card))
        val aboutPage =
            PlacePageState(
                place = linked,
                card =
                    PlaceCardInfo(
                        id = "id",
                        uri = linked.uri,
                        name = "Café Schober",
                        type = "CafeOrCoffeeShop",
                        category = "amenity/cafe",
                        address = "Napfgasse 4, 8001 Zürich",
                        lat = 47.37171,
                        lon = 8.54513,
                        description = "Historic café in Zürich.",
                        image = null,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = listOf(linked.uri),
                        collections = 0,
                        facts = emptyMap(),
                    ),
                loading = emptySet(),
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
            )

        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceSections(loadingPage, context, actions)
                    PlaceSections(aboutPage, context, actions)
                }
            }
        }
        compose.onNodeWithText("About").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Historic café in Zürich.").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("From the file").assertCountEquals(0)
        compose.onAllNodesWithText("Best espresso in town.").assertCountEquals(0)
    }
}
