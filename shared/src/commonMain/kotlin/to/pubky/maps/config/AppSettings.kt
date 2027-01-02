package to.pubky.maps.config

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The addresses of [service]'s servers, in order, each time they change in these settings: a change
 * of the theme or of another list emits nothing, though the settings flow holds a new value for each.
 * Takes settings that are never null, such as [SettingsRepository.stored]: the app's
 * [SettingsRepository.settings] also hold the built-in lists while the file cannot be opened.
 */
fun Flow<AppSettings>.serverUrls(service: Service): Flow<List<String>> =
    map { settings -> settings.servers[service].map { it.url } }
        .distinctUntilChanged()

/** Where data of one kind is kept. [key] is how the settings file stores it and never changes. */
enum class StorageChoice(
    val key: String,
) {
    /** On this phone only; the app never uploads it. */
    PhoneOnly("phone"),

    /** On the user's homeserver, outside `/pub`: not public, but readable by the homeserver operator. */
    HomeserverPrivate("homeserver_private"),

    /** On the user's homeserver under `/pub`: anyone can read it. */
    Public("public"),
    ;

    companion object {
        fun fromKey(key: String): StorageChoice? = entries.firstOrNull { it.key == key }
    }
}

/**
 * A kind of data the user makes, with the places it can be kept and where it goes until the user
 * chooses; [inApp] says which kinds Pubky Maps has. The reasons for each default are in the project's
 * decision log; in short: nothing is public until the user says so, and data that shows where someone
 * lives or goes stays on the phone.
 */
enum class DataKind(
    val key: String,
    val choices: List<StorageChoice>,
    val default: StorageChoice,
) {
    SavedPlaces("saved_places", listOf(StorageChoice.PhoneOnly, StorageChoice.HomeserverPrivate), StorageChoice.HomeserverPrivate),
    HomeAndWork("home_and_work", listOf(StorageChoice.PhoneOnly, StorageChoice.HomeserverPrivate), StorageChoice.PhoneOnly),
    Lists("lists", StorageChoice.entries, StorageChoice.HomeserverPrivate),
    CheckIns("check_ins", StorageChoice.entries, StorageChoice.PhoneOnly),
    RecordedTracks("recorded_tracks", StorageChoice.entries, StorageChoice.PhoneOnly),
    LocationHistory("location_history", listOf(StorageChoice.PhoneOnly, StorageChoice.HomeserverPrivate), StorageChoice.PhoneOnly),
    PhotoLocations("photo_locations", listOf(StorageChoice.PhoneOnly, StorageChoice.Public), StorageChoice.PhoneOnly),
    Tags("tags", listOf(StorageChoice.Public), StorageChoice.Public),
    ReviewsAndPosts("reviews_and_posts", listOf(StorageChoice.Public), StorageChoice.Public),
    ;

    init {
        require(default in choices) { "$this: the default must be one of its choices" }
    }

    /** The most private place this kind can be kept. */
    val mostPrivate: StorageChoice get() = choices.minBy { it.ordinal }

    /** True when the user can choose; false for kinds that are public by nature. */
    val hasChoice: Boolean get() = choices.size > 1

    /**
     * True when Pubky Maps makes or keeps this kind of data. "What is stored online" lists only these:
     * a choice for data the app does not have would change nothing. The others keep a stored choice.
     */
    val inApp: Boolean
        get() =
            when (this) {
                SavedPlaces, Lists, PhotoLocations, Tags, ReviewsAndPosts -> true
                HomeAndWork, CheckIns, RecordedTracks, LocationHistory -> false
            }

    companion object {
        fun fromKey(key: String): DataKind? = entries.firstOrNull { it.key == key }
    }
}

/** An app the place page's "Open in" menu can hand a place to, switched on or off in settings. */
enum class OpenInApp(
    val key: String,
    val onByDefault: Boolean,
) {
    GoogleMaps("google_maps", true),

    // Off: Android has no Apple Maps app, so the link only opens Apple's web map in a browser.
    AppleMaps("apple_maps", false),
    Waze("waze", true),
    OrganicMaps("organic_maps", true),
    CoMaps("comaps", true),
    OsmAnd("osmand", true),
    HereWeGo("here_wego", true),
    AnyGeoApp("geo", true),
    ;

    companion object {
        fun fromKey(key: String): OpenInApp? = entries.firstOrNull { it.key == key }
    }
}

/**
 * External site offered in the place page's "Look it up on" section for matching categories,
 * switched on or off in Settings → Open in other apps.
 */
enum class LookUpSite(
    val key: String,
    val onByDefault: Boolean = true,
) {
    BookingCom("booking_com"),
    Tripadvisor("tripadvisor"),
    GoogleMaps("google_maps"),
    ;

    companion object {
        fun fromKey(key: String): LookUpSite? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Whether the app and its map are light or dark. [key] is how the settings file stores it and never
 * changes. Google Maps, CoMaps and OsmAnd all let the user keep the map light on a phone set to dark
 * (a dark map is hard to read in sunlight) or dark on a light one.
 */
enum class ThemeChoice(
    val key: String,
    val title: String,
) {
    /** Light or dark as the phone's own dark theme is. */
    System("system", "Same as the phone"),
    Light("light", "Light"),
    Dark("dark", "Dark"),
    ;

    /** Whether the app draws dark, on a phone whose own theme is dark when [phoneDark]. */
    fun isDark(phoneDark: Boolean): Boolean =
        when (this) {
            System -> phoneDark
            Light -> false
            Dark -> true
        }

    companion object {
        fun fromKey(key: String): ThemeChoice? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Everything the user can set. Only the user's own changes are kept ([serverOverrides],
 * [storageChoices], [openInChoices]); everything else follows the defaults, so a new app version's
 * defaults reach users who never changed that setting. A storage choice, once made, stays even when
 * it equals today's default, so a later default can never make the user's data more public.
 */
data class AppSettings(
    val serverOverrides: Map<Service, List<ServerEntry>> = emptyMap(),
    val storageChoices: Map<DataKind, StorageChoice> = emptyMap(),
    val openInChoices: Map<OpenInApp, Boolean> = emptyMap(),
    val lookUpChoices: Map<LookUpSite, Boolean> = emptyMap(),
    /**
     * On days or hours when mushroom picking is banned, mark the Foraging area closed and turn off
     * sharing finds; off shows the rule without blocking sharing. Toggled in
     * Settings → Local rules → Mushroom picking bans.
     */
    val mushroomPickingBans: Boolean = true,
    /**
     * Follow each country's speed-camera rules on Car routes and warnings (hide in Switzerland
     * and Liechtenstein, group as 4 km danger zones without spots in France, mute live warnings in
     * Germany); off shows and warns for every mapped camera. Toggled in Settings → Local rules →
     * Camera rules by country.
     */
    val cameraRulesByCountry: Boolean = true,
    /**
     * Warn with a quiet line and spoken alert before fixed enforcement cameras while guiding by
     * car; toggled in Settings → Map → Camera warnings.
     */
    val cameraWarnings: Boolean = true,
    /** A route guiding the user says its turns aloud; switched on the guidance bar, kept for the next route. */
    val voiceGuidance: Boolean = true,
    /** The map draws where Panoramax has street-level photos; switched in the map's layers, off until the user turns it on. */
    val streetPhotosLayer: Boolean = false,
    /** Light or dark for the app and its map; follows the phone until the user picks one in Settings. */
    val theme: ThemeChoice = ThemeChoice.System,
    /** Distance unit for search, places, scale bar, routes, guidance, voice prompts and tracks; follows the phone's region by default. */
    val distance: DistanceChoice = DistanceChoice.Automatic,
    /** Vehicle type, sizes, fuel/plug and road avoid options for car routing; kept on this phone only. */
    val vehicle: VehicleProfile = VehicleProfile.Default,
    /**
     * Typed posts (experimental): place pages offer and show them, the sign-in asks for their folder,
     * and the app index and the Experimental Nexus list are read. Off until the user turns it on in
     * Settings > Experimental.
     */
    val typedPosts: Boolean = false,
    /**
     * Regions download only on a network Android does not count as metered, unless the user says
     * "Download now" for one; switched on Offline maps, on until the user turns it off.
     */
    val regionsWifiOnly: Boolean = true,
    /**
     * New regions are kept in the app's folder on the phone's removable storage instead of its
     * internal one; chosen on Offline maps, which offers it only on a phone that has such storage.
     */
    val regionsOnRemovable: Boolean = false,
    /** The map shows zoom in and out buttons (Settings → Zoom buttons); off until the user turns them on. */
    val zoomButtons: Boolean = false,
    /**
     * Offline mode: the app uses only what is on the phone (no map, search, places or routing
     * requests); switched on Offline maps and the map's offline icon's sheet.
     */
    val offlineMode: Boolean = false,
    /** The map's base look, picked in the Layers panel; the base map alone until the user picks another. */
    val mapType: MapType = MapType.Default,
    /**
     * The Layers panel's details the user switched away from their default (all but street-level
     * photos, kept in [streetPhotosLayer]); read through [isDetailOn].
     */
    val mapDetails: Map<MapDetail, Boolean> = emptyMap(),
    /**
     * While guiding, turning the screen off opens [LockedGuidanceActivity] over the secure lock
     * screen without unlocking first (Settings → Privacy → Show guidance on the lock screen); on by
     * default.
     */
    val guidanceOnLockScreen: Boolean = true,
    /**
     * Show other people's speed camera hazards and offer Speed camera when reporting one
     * (`speed_camera` typed posts, behind Settings → Experimental). On by default, as every feature
     * with a legal side, with its own switch in Settings → Local rules; the user's own stay on You.
     */
    val hazardSpeedCameras: Boolean = true,
    /**
     * Show other people's police hazards and offer Police when reporting one (`police` typed posts,
     * behind Settings → Experimental). On by default, as [hazardSpeedCameras].
     */
    val hazardPolice: Boolean = true,
) {
    companion object {
        /**
         * What the app starts from when the settings file was lost (unreadable): the defaults, except
         * that every kind of data is kept as privately as it can be, since what the user had chosen is
         * unknown and must not turn into an upload.
         */
        fun afterLostFile(): AppSettings =
            AppSettings(storageChoices = DataKind.entries.filter { it.hasChoice }.associateWith { it.mostPrivate })
    }

    init {
        require(serverOverrides.values.none { it.isEmpty() }) { "A server list cannot be empty" }
        require(storageChoices.all { (kind, choice) -> choice in kind.choices }) { "A storage choice the kind does not offer" }
    }

    /** The server list of every service: the user's own lists, the defaults for the rest. */
    val servers: ServerLists by lazy {
        ServerLists(Service.entries.associateWith { serverOverrides[it] ?: ServerDefaults.lists[it] })
    }

    fun isDefaultServerList(service: Service): Boolean = service !in serverOverrides

    fun storage(kind: DataKind): StorageChoice = storageChoices[kind] ?: kind.default

    fun withStorage(
        kind: DataKind,
        choice: StorageChoice,
    ): AppSettings {
        require(choice in kind.choices) { "$kind cannot be kept as $choice" }
        return copy(storageChoices = storageChoices + (kind to choice))
    }

    fun isOpenInEnabled(app: OpenInApp): Boolean = openInChoices[app] ?: app.onByDefault

    fun withOpenIn(
        app: OpenInApp,
        enabled: Boolean,
    ): AppSettings = copy(openInChoices = if (enabled == app.onByDefault) openInChoices - app else openInChoices + (app to enabled))

    fun isLookUpEnabled(site: LookUpSite): Boolean = lookUpChoices[site] ?: site.onByDefault

    fun withLookUp(
        site: LookUpSite,
        enabled: Boolean,
    ): AppSettings = copy(lookUpChoices = if (enabled == site.onByDefault) lookUpChoices - site else lookUpChoices + (site to enabled))

    // Server list edits. A list that ends up equal to the defaults stops being an override.

    /** [settings] after adding a server, or why the address was refused. */
    sealed interface AddServerResult {
        data class Added(
            val settings: AppSettings,
        ) : AddServerResult

        data class Refused(
            val reason: String,
        ) : AddServerResult
    }

    /**
     * Adds a server at the end of [service]'s list. [name] may be blank: the host is shown then. A new
     * map style credits its own host and OpenStreetMap: the app cannot know what data it draws, and
     * nearly every web map style draws OSM data, whose licence requires the credit.
     */
    fun withServerAdded(
        service: Service,
        url: String,
        name: String = "",
        departuresApi: DeparturesApi? = null,
        oauthClientId: String? = null,
    ): AddServerResult {
        val parsed = ServerUrl.parse(url)
        if (parsed is ServerUrl.Invalid) return AddServerResult.Refused(parsed.reason)
        parsed as ServerUrl.Valid
        if (service.isTileTemplate &&
            !to.pubky.maps.map
                .isValidTileTemplate(parsed.url)
        ) {
            return AddServerResult.Refused("A tile address has {z}, {x} and {y}, or {bbox-epsg-3857}, in it.")
        }
        val list = servers[service]
        if (list.any { ServerUrl.parse(it.url) == parsed }) return AddServerResult.Refused("This server is already in the list.")
        val shownName = name.trim().ifEmpty { parsed.host }
        val api = if (service == Service.Departures) (departuresApi ?: DeparturesApi.Motis) else null
        // Search and routing servers are credited like a map style: Photon indexes OpenStreetMap,
        // Valhalla routes over its roads.
        // A layer's tiles credit their host; the overlays draw OpenStreetMap data too.
        val attribution =
            when {
                service.isMapStyle || service == Service.Photon || service == Service.Valhalla ||
                    service == Service.PublicTransport -> {
                    listOf(AttributionLink(shownName, parsed.origin), ServerDefaults.openStreetMap)
                }

                service == Service.Transit || service == Service.Cycling || service == Service.Hiking ||
                    service == Service.BtcMap -> {
                    listOf(AttributionLink(shownName, parsed.origin, chipLabel = shownName), ServerDefaults.openStreetMap)
                }

                service == Service.Terrain || service == Service.Satellite || service == Service.OpenMeteo ||
                    service == Service.ChargerStatus -> {
                    listOf(AttributionLink(shownName, parsed.origin, chipLabel = shownName))
                }

                service == Service.FuelPrices -> {
                    listOf(AttributionLink(shownName, parsed.origin))
                }

                service == Service.Departures -> {
                    when (api) {
                        DeparturesApi.TransportApi -> {
                            listOf(ServerDefaults.opendataChTimetable)
                        }

                        DeparturesApi.Motis -> {
                            if (parsed.host == "api.transitous.org" || parsed.host.endsWith(".transitous.org")) {
                                listOf(ServerDefaults.transitous)
                            } else {
                                listOf(AttributionLink(shownName, parsed.origin))
                            }
                        }

                        null -> {
                            emptyList()
                        }
                    }
                }

                else -> {
                    emptyList()
                }
            }
        val clientId =
            if (service == Service.OsmApi) {
                oauthClientId?.trim()?.ifEmpty { null } ?: ServerDefaults.defaultOsmOAuthClientId(parsed.url)
            } else {
                null
            }
        return AddServerResult.Added(
            withServerList(service, list + ServerEntry(shownName, parsed.url, attribution, departuresApi = api, oauthClientId = clientId)),
        )
    }

    /**
     * Moves the server with address [url] by [steps] places (negative: towards the top) in [service]'s
     * list. Servers are named by address, not position, so a change made from an older screen state
     * (a double tap) never moves another server; a move past either end or of a server no longer in
     * the list changes nothing.
     */
    fun withServerMoved(
        service: Service,
        url: String,
        steps: Int,
    ): AppSettings {
        val from = servers[service].indexOfFirst { it.url == url }
        return if (from < 0) this else withServerMovedTo(service, url, from + steps)
    }

    /**
     * Puts the server with address [url] at [index] in [service]'s list (where a drag dropped it), the
     * others keeping their order around it. An index outside the list or a server no longer in it
     * changes nothing.
     */
    fun withServerMovedTo(
        service: Service,
        url: String,
        index: Int,
    ): AppSettings {
        val list = servers[service].toMutableList()
        val from = list.indexOfFirst { it.url == url }
        if (from < 0 || index !in list.indices || index == from) return this
        list.add(index, list.removeAt(from))
        return withServerList(service, list)
    }

    /**
     * Removes the server with address [url] from [service]'s list. The last server stays (a list is
     * never empty), and a server no longer in the list changes nothing.
     */
    fun withServerRemoved(
        service: Service,
        url: String,
    ): AppSettings {
        val list = servers[service]
        if (list.size <= 1 || list.none { it.url == url }) return this
        return withServerList(service, list.filterNot { it.url == url })
    }

    /** Puts [service]'s list back to the defaults. */
    fun withServersReset(service: Service): AppSettings = copy(serverOverrides = serverOverrides - service)

    private fun withServerList(
        service: Service,
        list: List<ServerEntry>,
    ): AppSettings =
        if (list == ServerDefaults.lists[service]) {
            withServersReset(service)
        } else {
            copy(serverOverrides = serverOverrides + (service to list))
        }
}

val Service.isMapStyle: Boolean get() = this == Service.MapStyleLight || this == Service.MapStyleDark
