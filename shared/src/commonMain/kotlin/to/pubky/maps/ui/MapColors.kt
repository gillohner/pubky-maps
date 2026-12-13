package to.pubky.maps.ui

import androidx.compose.ui.graphics.Color

/**
 * What the map itself draws keeps colours of its own, apart from the theme: a pin must read on any
 * map style, light or dark, and the same thing has the same colour everywhere. All of them are here;
 * no other file but `Theme.kt` holds a colour literal (ThemeLiteralsTest).
 */
object MapColors {
    /** Pubky places: the Pubky teal, the seed of the app's colour scheme. */
    val PubkyPlace = Color(0xFF00897B)
    val PubkyPlaceNameLight = Color(0xFF00695C)
    val PubkyPlaceNameDark = Color(0xFF4DB6AC)

    /** The ring that sets a Pubky place's dot off from a dark map. */
    val PubkyPlaceRingDark = Color(0xFF263238)

    /** A place's pin, search's result pins and the marks of a kind of place. */
    val Pin = Color(0xFFD93025)

    /** Bookmarked places. */
    val Bookmark = Color(0xFF7B1FA2)

    /** The route: blue, so it reads apart from the teal Pubky places. */
    val Route = Color(0xFF1A73E8)
    val RouteCasing = Color(0xFF0B4FB3)

    /** The ring of the route's start. */
    val RouteStartRing = Color(0xFF3C4043)

    /** A track from a GPX file, its line's edge and its waypoints. */
    val Track = Color(0xFF8E24AA)
    val TrackCasing = Color(0xFF4A148C)
    val TrackNameLight = Color(0xFF6A1B9A)
    val TrackNameDark = Color(0xFFE1BEE7)

    /** The track's height profile on a dark card, where [Track] is too dark. */
    val TrackProfileDark = Color(0xFFCE93D8)

    /** Where street-level photos were taken. */
    val StreetPhoto = Color(0xFFFF6F00)

    /** The dots of a place's condition: open or fine, and closed or a problem. */
    val ConditionOk = Color(0xFF188038)
    val ConditionProblem = Color(0xFFD93025)

    /** Names the app adds for points of interest and stations the style leaves out, as the styles colour theirs. */
    val PoiNameLight = Color(0xFF666666)
    val PoiNameDark = Color(0xFF9E9E9E)
    val StationNameLight = Color(0xFF2E5A80)
    val StationNameDark = Color(0xFF8AB4D8)

    /** The halo around a name the app draws on the map: the land of the light and the dark styles. */
    val NameHaloLight = Color(0xFFFFFFFF)
    val NameHaloDark = Color(0xFF121212)

    /** The halo of the added names on OpenFreeMap Dark, whose land is darker still. */
    val PoiNameHaloDark = Color(0xFF0C0C0C)

    /** Behind a street-level photo in its viewer: near black in both themes, as a photo viewer's stage. */
    val PhotoStage = Color(0xFF111111)
}
