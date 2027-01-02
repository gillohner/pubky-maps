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
    val PubkyPlaceCluster = Color(0xFF00695C)
    val PubkyPlaceNameLight = Color(0xFF00695C)
    val PubkyPlaceNameDark = Color(0xFF4DB6AC)

    /** The ring that sets a Pubky place's dot off from a dark map. */
    val PubkyPlaceRingDark = Color(0xFF263238)

    /** A place's pin, search's result pins and the marks of a kind of place. */
    val Pin = Color(0xFFD93025)

    /** Search result pins from Overture Maps: smaller and plainer than OpenStreetMap's [Pin]. */
    val OverturePin = Color(0xFF5F6368)

    /** Bookmarked places. */
    val Bookmark = Color(0xFF7B1FA2)

    /** The route: blue, so it reads apart from the teal Pubky places. */
    val Route = Color(0xFF1A73E8)
    val RouteCasing = Color(0xFF0B4FB3)
    val RouteThroughDragHalo = Color(0x4D000000)

    /** Alternative routes under the chosen one: thinner neutral grey lines and high-contrast callout pills. */
    val RouteAlternative = Color(0xFF9AA0A6)
    val RouteAlternativeCasing = Color(0xFF444746)
    val RouteAlternativeLabelLight = Color(0xFFFFFFFF)
    val RouteAlternativeLabelBorderLight = Color(0xFF747775)
    val RouteAlternativeLabelTextLight = Color(0xFF191C1B)
    val RouteAlternativeLabelSubtextLight = Color(0xFF3F4946)
    val RouteAlternativeLabelDark = Color(0xFF272B2A)
    val RouteAlternativeLabelBorderDark = Color(0xFF899390)
    val RouteAlternativeLabelTextDark = Color(0xFFE0E3E1)
    val RouteAlternativeLabelSubtextDark = Color(0xFFBEC9C5)

    /** The user's location dot, heading arrow, and soft accuracy circle. */
    val LocationDot = Route
    val LocationAccuracyFill = Route.copy(alpha = 0.08f)
    val LocationAccuracyBorder = Route.copy(alpha = 0.22f)
    val LocationBearingAccuracy = Route.copy(alpha = 0.22f)

    /** Estimated user position in a tunnel or short GPS gap: hollow pale dot, no accuracy halo. */
    val LocationDotEstimated = Route.copy(alpha = 0.70f)
    val LocationDotEstimatedCenter = Color(0xFFFFFFFF).copy(alpha = 0.85f)
    val LocationBearingEstimated = Route.copy(alpha = 0.65f)

    /** The ring of the route's start. */
    val RouteStartRing = Color(0xFF3C4043)

    /** Dark grey of the camera marks on a planned route, as maps draw a speed camera. */
    val RouteCamera = Color(0xFF3C4043)

    /** Public transport routes: walk legs, fallback line colours per mode, and casings. */
    val TransitWalk = Color(0xFF5F6368)
    val TransitRail = Color(0xFF1565C0)
    val TransitSubway = Color(0xFF00796B)
    val TransitTram = Color(0xFFC62828)
    val TransitBus = Color(0xFF6A1B9A)
    val TransitFerry = Color(0xFF0277BD)
    val TransitBadgeDarkText = Color(0xFF191C1B)
    val TransitBadgeLightText = Color(0xFFFFFFFF)
    val TransitCasingLight = Color(0xFFFFFFFF)
    val TransitCasingDark = Color(0xFF263238)
    val TransitStopStroke = Color(0xFF202124)

    /** Dark sheet and side panel surface (`surfaceContainerLow` dark), used to keep transit lines >= 3:1 in dark mode. */
    val TransitDarkSurface = Color(0xFF191C1B)

    /** A track from a GPX file, its line's edge and its waypoints. */
    val Track = Color(0xFF8E24AA)
    val TrackCasing = Color(0xFF4A148C)
    val TrackNameLight = Color(0xFF6A1B9A)
    val TrackNameDark = Color(0xFFE1BEE7)

    /** The track's height profile on a dark card, where [Track] is too dark. */
    val TrackProfileDark = Color(0xFFCE93D8)

    /** Where street-level photos were taken: street view's blue, as Google Maps draws its coverage. */
    val StreetPhoto = Color(0xFF1E88E5)

    /**
     * Places that take bitcoin: an amber close to Bitcoin's orange, dark enough for the white glyph on it
     * (3.2:1; Bitcoin's own #F7931A is 2.3:1).
     */
    val Bitcoin = Color(0xFFD97706)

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

    /** Labels the app draws over Satellite imagery, in both light and dark themes. */
    val SatelliteLabel = Color.White
    val SatelliteLabelHalo = Color(0xD9000000)

    /** Street view's arrows on the road: dark glass with a light edge, readable on any photo in both themes. */
    val StreetArrow = Color(0x99000000)
    val StreetArrowEdge = Color(0xCCFFFFFF)

    /** Behind a street-level photo in its viewer: near black in both themes, as a photo viewer's stage. */
    val PhotoStage = Color(0xFF111111)

    /** The Terrain map type's hillshade: a warm grey shadow and a soft light, readable under both styles' labels. */
    val HillShadow = Color(0xFF473B24)
    val HillHighlight = Color(0x66FFFFFF)

    /** The Layers panel's details, each in the colour its lines have on the map. */
    val TransitLayer = Color(0xFF1565C0)
    val CyclingLayer = Color(0xFF6A1B9A)
    val HikingLayer = Color(0xFFC62828)

    /**
     * Drinking water, toilets, shelters and picnic sites: a water blue that gives the white glyph on it
     * 3.9:1 (3:1 is what a graphic needs) and stays apart from [TransitLayer]'s darker blue.
     */
    val OutdoorLayer = Color(0xFF0288D1)

    /**
     * Wheelchair access, as Wheelmap colours it: green for accessible, yellow for partly, red for not.
     * The green and the red give the white glyph on them 5.0:1 and 4.8:1; the yellow is too light for
     * white and carries a dark glyph ([WheelchairLimitedGlyph], 8.3:1). The panel's toggle takes the green.
     */
    val WheelchairYes = Color(0xFF188038)
    val WheelchairLimited = Color(0xFFF9AB00)
    val WheelchairLimitedGlyph = Color(0xFF202124)
    val WheelchairNo = Color(0xFFD93025)
    val WheelchairLayer = WheelchairYes

    /**
     * Places that cater for vegans: deep forest green for vegan-only (white glyph 7.9:1), leaf green
     * for vegan options (white glyph 4.1:1), and amber for limited options (dark glyph 8.3:1).
     */
    val VeganOnly = Color(0xFF1B5E20)
    val VeganYes = Color(0xFF558B2F)
    val VeganLimited = WheelchairLimited
    val VeganLimitedGlyph = WheelchairLimitedGlyph
    val VeganLayer = VeganOnly

    /**
     * Mushrooms and foraging: warm chanterelle brown for the layer toggle, and a yellow-to-crimson
     * heat palette for cell fruiting forecasts (low, fair, good, peak). Good (#D03E12, 4.8:1) and
     * Peak (#C62828, 5.6:1) pass WCAG AA with white pill text.
     */
    val ForagingLayer = Color(0xFF8D4E2A)
    val ForagingLow = Color(0xFF9E9D24)
    val ForagingFair = Color(0xFFFBC02D)
    val ForagingGood = Color(0xFFD03E12)
    val ForagingPeak = Color(0xFFC62828)
    val ForagingDarkGlyph = WheelchairLimitedGlyph

    /**
     * Forest leaf types on the foraging layer (`landuse=forest` / `natural=wood` + `leaf_type`):
     * broadleaf green (5.1:1), deep conifer pine (8.0:1) and mixed olive (5.8:1), all WCAG AA with white glyphs.
     */
    val ForestBroadleaved = Color(0xFF2E7D32)
    val ForestNeedleleaved = Color(0xFF165B4A)
    val ForestMixed = Color(0xFF5F6B17)

    /**
     * S2 Pubky foraging finds (~1 km snapped grid cells): deep Pubky teal (6.4:1 with white
     * glyph/text), distinct from weather ratings and forest leaf types.
     */
    val ForagingFind = Color(0xFF00695C)

    /**
     * Mountain trail conditions (`sac_scale`, shown as part of Hiking): Swiss SAC trail colours on
     * the map (yellow T0–T1, red T2–T3, blue T4–T6), each with a dark casing.
     */
    val TrailEasy = Color(0xFFFBC02D)
    val TrailEasyCasing = Color(0xFF5D4037)
    val TrailMountain = Color(0xFFE53935)
    val TrailMountainCasing = Color(0xFF7F0000)
    val TrailAlpine = Color(0xFF1E88E5)
    val TrailAlpineCasing = Color(0xFF0D47A1)

    /**
     * Motorhome sites, camp sites and service points (dump stations, water points): deep cyan-slate
     * for caravan/motorhome sites (7.7:1 with white glyph), pine green for camp sites (6.4:1 with
     * white glyph) and warm brown for dump/water service points (9.2:1 with white glyph).
     */
    val MotorhomeSite = Color(0xFF0E5A6A)
    val MotorhomeCamp = Color(0xFF2E6B3E)
    val MotorhomeService = Color(0xFF5D4037)
    val MotorhomesLayer = MotorhomeSite

    /** Low emission and urban-toll zones on the optional map layer: indigo tile, red/amber/green zones. */
    val EmissionZonesLayer = Color(0xFF283593)
    val EmissionZoneBlocked = WheelchairNo
    val EmissionZoneCheck = WheelchairLimited
    val EmissionZoneAllowed = WheelchairYes

    /** Active hazard typed-post markers on the map (amber warning dot, distinct from Condition green/red). */
    val HazardDot = Color(0xFFEF6C00)

    /**
     * The little maps of the Layers panel's map types, drawn by the app (no screenshot of a map):
     * land, water, a park and roads for Default; shaded hills for Terrain; fields and forest for
     * Satellite. One set for both themes, as a map's thumbnail is a picture.
     */
    val PreviewLand = Color(0xFFF2EFE9)
    val PreviewWater = Color(0xFFA9D3F2)
    val PreviewPark = Color(0xFFCDE8C0)
    val PreviewRoad = Color(0xFFFFFFFF)
    val PreviewRoadMajor = Color(0xFFF6CF65)
    val PreviewHillLight = Color(0xFFE9E3D2)
    val PreviewHillMid = Color(0xFFC9BE9F)
    val PreviewHillDark = Color(0xFF9C8E6C)
    val PreviewFieldLight = Color(0xFF8A9A5B)
    val PreviewFieldDark = Color(0xFF4F6B3A)
    val PreviewForest = Color(0xFF2F4A2A)
    val PreviewBare = Color(0xFFA48E6A)
}
