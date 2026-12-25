package to.pubky.maps.config

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import to.pubky.maps.update.UpdateChannel

/**
 * A credit the map must show for the data or tiles it draws. [chipLabel] gives a short name for the
 * map's credits chip when the full [label] has no leading "©" or is too long for the chip.
 */
data class AttributionLink(
    val label: String,
    val url: String,
    val chipLabel: String? = null,
) {
    /**
     * [label] as a line of credits shows it: a no-break space after "©", so a wrapped line (a narrow
     * screen, a large font) never leaves "©" at its end with what it credits on the next line.
     */
    val lineLabel: String get() = label.replace("© ", "©\u00A0")

    /** The shorter form for the map's credits chip. */
    internal val chipText: String get() = (chipLabel ?: lineLabel).replace("© ", "©\u00A0").removeSuffix(" contributors")
}

/** One server of a [Service]: its address, a name to show, and (for map styles) the credits for what it draws. */
data class ServerEntry(
    val name: String,
    val url: String,
    val attribution: List<AttributionLink> = emptyList(),
)

/**
 * Every kind of server the app talks to. Each one has its own ordered list of servers: the first is
 * used, the next ones take over when it fails. [key] names the list in the settings file and never
 * changes.
 */
enum class Service(
    val key: String,
) {
    MapStyleLight("map_style_light"),
    MapStyleDark("map_style_dark"),

    /**
     * The signed list of the regions that can be downloaded (`regions.json`). Every address of the
     * list is a mirror: a region's files are asked for beside it first, then where the list says.
     */
    Regions("regions"),
    Photon("photon"),
    Pinakes("pinakes"),
    Wikipedia("wikipedia"),
    Wikivoyage("wikivoyage"),

    /** Open reviews on Mangrove (`mangrove.reviews`), shown read-only on place pages. */
    Mangrove("mangrove"),
    Nexus("nexus"),
    Overpass("overpass"),
    Valhalla("valhalla"),
    OsmApi("osm_api"),
    Panoramax("panoramax"),

    /** Elevation tiles (Terrarium PNG or WebP) the Terrain map type shades hills from. */
    Terrain("terrain"),

    /** Imagery tiles of the Satellite map type. */
    Satellite("satellite"),

    /** Raster overlays of the Layers panel's details: railways and stations, cycle routes, hiking trails. */
    Transit("transit"),
    Cycling("cycling"),
    Hiking("hiking"),

    /**
     * BTC Map's places API, for the Bitcoin layer: the whole set of places that take bitcoin, kept on
     * the phone, then what changed since, never asked for an area.
     */
    BtcMap("btcmap"),

    /**
     * Open-Meteo weather forecast API, for the Foraging layer: the last 14 days of rain and
     * temperature per 0.1° grid cell centroid.
     */
    OpenMeteo("open_meteo"),
    Departures("departures"),
    PkarrRelay("pkarr_relay"),
    AuthRelay("auth_relay"),

    /**
     * Pubky Passport, the web signer a sign-in can be approved in instead of Pubky Ring. A web page
     * the browser opens, not a server the app talks to: only the first address of the list opens,
     * since the pubky Passport holds lives in that address's browser storage.
     */
    Passport("passport"),

    /**
     * The Nexus fork that indexes typed posts (experimental). Asked only while Settings > Experimental >
     * "Typed posts (experimental)" is on, and listed only on that page, not under Server lists.
     */
    ExperimentalNexus("experimental_nexus"),
    ;

    /**
     * A list of tile addresses with `{z}`, `{x}` and `{y}` in them (a map layer's tiles), not of
     * servers: an address added to it must have the three.
     */
    val isTileTemplate: Boolean get() = this == Terrain || this == Satellite || this == Transit || this == Cycling || this == Hiking

    /** Shown on Experimental, not on Server lists, and not counted there. */
    val experimental: Boolean get() = this == ExperimentalNexus

    companion object {
        fun fromKey(key: String): Service? = entries.firstOrNull { it.key == key }

        /** The services of Server lists: every one but the experimental ones. */
        val listed: List<Service> get() = entries.filterNot { it.experimental }
    }
}

/** The server list of every [Service], each one non-empty and in the order the app tries them. */
data class ServerLists(
    private val lists: Map<Service, List<ServerEntry>>,
) {
    init {
        for (service in Service.entries) {
            require(!lists[service].isNullOrEmpty()) { "At least one server is needed for $service" }
        }
    }

    operator fun get(service: Service): List<ServerEntry> = lists.getValue(service)

    /** The map styles for the light or the dark theme. */
    fun mapStyles(darkTheme: Boolean): List<ServerEntry> = get(if (darkTheme) Service.MapStyleDark else Service.MapStyleLight)

    /**
     * Every credit of every configured map style and search server, each once, in list order; the
     * OpenStreetMap credit is always there, also when the user replaced every default style.
     */
    fun allAttribution(): List<AttributionLink> =
        (
            (get(Service.MapStyleLight) + get(Service.MapStyleDark)).flatMap { it.attribution } +
                searchAttribution() +
                ServerDefaults.openStreetMap +
                ServerDefaults.overtureAttribution
        ).distinct()

    /** The credits of the map styles of both themes, with OpenStreetMap's, each once. */
    fun mapAttribution(): List<AttributionLink> =
        ((get(Service.MapStyleLight) + get(Service.MapStyleDark)).flatMap { it.attribution } + ServerDefaults.openStreetMap).distinct()

    /** The credits of the search servers (Photon's data is OpenStreetMap's), each once. */
    fun searchAttribution(): List<AttributionLink> = get(Service.Photon).flatMap { it.attribution }.distinct()
}

/** Update feed addresses per channel, in the order the updater tries them. */
data class UpdateFeedServers(
    val edge: List<String>,
    val stable: List<String>,
    val dev: List<String>,
) {
    fun forChannel(channel: UpdateChannel): List<String> =
        when (channel) {
            UpdateChannel.Edge -> edge
            UpdateChannel.Stable -> stable
            UpdateChannel.Dev -> dev
        }

    /** The same servers with [channel]'s list replaced by [urls]. */
    fun withChannel(
        channel: UpdateChannel,
        urls: List<String>,
    ): UpdateFeedServers =
        when (channel) {
            UpdateChannel.Edge -> copy(edge = urls)
            UpdateChannel.Stable -> copy(stable = urls)
            UpdateChannel.Dev -> copy(dev = urls)
        }
}

/**
 * The servers that are fixed per build rather than kept in the user's settings ([AppSettings]): the
 * signed update feeds. The update probe's build replaces its channel's feed for the process.
 */
data class ServerConfig(
    val updateFeeds: UpdateFeedServers,
)

/** Holds the current [ServerConfig] for the life of the process. */
interface ServerConfigRepository {
    val config: StateFlow<ServerConfig>

    fun update(transform: (ServerConfig) -> ServerConfig)
}

/** A [ServerConfigRepository] that keeps the configuration for the life of the process. */
class InMemoryServerConfigRepository(
    initial: ServerConfig = ServerDefaults.config,
) : ServerConfigRepository {
    private val state = MutableStateFlow(initial)

    override val config: StateFlow<ServerConfig> = state.asStateFlow()

    override fun update(transform: (ServerConfig) -> ServerConfig) {
        state.update(transform)
    }
}
