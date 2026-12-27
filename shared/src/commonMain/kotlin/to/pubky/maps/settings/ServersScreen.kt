package to.pubky.maps.settings

import androidx.compose.runtime.Composable
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.Service
import to.pubky.maps.config.SynonymHosts
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.SectionHeader

/** The groups of Server lists, in order; every listed service is in exactly one (ServersScreenGroupsTest). */
internal val serviceGroups =
    listOf(
        "Map" to listOf(Service.MapStyleLight, Service.MapStyleDark, Service.Regions),
        "Map layers" to
            listOf(Service.Terrain, Service.Satellite, Service.Transit, Service.Cycling, Service.Hiking, Service.BtcMap, Service.OpenMeteo),
        "Search and places" to
            listOf(
                Service.Photon,
                Service.Pinakes,
                Service.Wikipedia,
                Service.Wikivoyage,
                Service.Mangrove,
                Service.Overpass,
                Service.ChargerStatus,
                Service.Panoramax,
                Service.FuelPrices,
            ),
        "Directions" to listOf(Service.Valhalla, Service.PublicTransport, Service.Departures),
        "OpenStreetMap" to listOf(Service.OsmApi),
        "Pubky" to listOf(Service.Nexus, Service.PkarrRelay, Service.AuthRelay, Service.Passport),
    )

/** Every service with its server list in short; a tap opens the list. */
@Composable
fun ServersScreen(
    settings: AppSettings,
    onOpenService: (Service) -> Unit,
    onBack: () -> Unit,
) {
    SettingsPage(title = "Server lists", onBack = onBack) {
        item { PageIntro("Each list holds a service's servers in the order they are tried.") }
        if (Service.listed.any { service -> settings.servers[service].any { SynonymHosts.isSynonymServer(it.url) } }) {
            item { PageIntro(SYNONYM_EXPLANATION) }
        }
        for ((group, services) in serviceGroups) {
            item { SectionHeader(group) }
            for (service in services) {
                item { ServiceRow(service, settings, onClick = { onOpenService(service) }) }
            }
        }
    }
}

@Composable
internal fun ServiceRow(
    service: Service,
    settings: AppSettings,
    onClick: () -> Unit,
) {
    val list = settings.servers[service]
    val usesSynonym = list.any { SynonymHosts.isSynonymServer(it.url) }
    val summary =
        buildString {
            append(list.first().name)
            if (list.size > 1) append(", then ${list.size - 1} more")
            if (!settings.isDefaultServerList(service)) append(". Changed by you")
        }
    ListRow(
        title = service.title,
        summary = summary,
        end = RowEnd.Page,
        onClick = onClick,
        onClickLabel = "Open",
        headline = if (usesSynonym) ({ TitleWithBadge(service.title, SYNONYM_BADGE) }) else null,
    )
}
