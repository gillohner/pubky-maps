# Departures

The page of a public transport stop (tram, bus, train, metro, light rail, monorail, ferry) starts
with its next departures, as Google Maps lists them on a stop's page.

## What you can do

- Open a stop (from the map, search or a link) anywhere in the world and see when the next trams,
  buses, subways, trains or boats leave, and where to.
- Tap any departure to see the vehicle's full run in the same sheet (halfway up on a phone) and on
  the map, tap any stop in the list or on the line to move the map there, or open any stop's page.

## Which pages show departures

- A place counts as a stop by its Pinakes card's OpenStreetMap category or schema.org type, else by
  the kind the map or search named it (including `railway=subway`, `railway=light_rail`,
  `railway=monorail`, `railway=funicular` and `aerialway=station`). Airports do not count.
- Inside the box around Switzerland and Liechtenstein (`45.81°..47.81° N`, `5.95°..10.50° E`, which
  takes in border towns such as Konstanz, Lörrach and Annecy), the app asks Opendata.ch's Transport
  API first and falls back to Transitous (MOTIS 2) when Opendata.ch fails or has no stop there.
- Elsewhere in the world, the app skips Transport API servers without a request and asks Transitous
  (or any custom MOTIS 2 server on the list). A place where the timetable has no stops or no
  departures has no section.
- Candidate matching within 300 m prefers named matches over stops within 50 m (handling town
  prefixes such as `"Zürich, Central"`, semicolon bilingual names such as `"BTS สยาม;BTS Siam"`,
  non-Latin + Latin pairs such as `"東京 Tōkyō"`, standard station, street, avenue, park and
  compass abbreviations, German `-straße`/`-str.` compounds, and Berlin feed prefixes/suffixes
  `(Berlin)`, `[Tram]`, `S+U`/`S`/`U` and `Bhf`); both among named stops and within 50 m, stops
  whose modes do not fit the place (such as a bus stop for a `railway=*` station) sort after
  fitting or mode-less stops, followed by exact name before boundary name, fitting modes before
  mode-less stops, and nearest distance. When OpenStreetMap facts tag a platform with `tram`,
  `light_rail`, `bus`, `trolleybus`, `subway`, `train`, `monorail`, `funicular`, `ferry` = `yes` or
  `aerialway` = `yes` / `station`, matching follows all tagged modes
  rather than forcing `Bus stop` on combined platforms. MOTIS platforms sharing a `parentId` merge
  into one candidate using the same order, and a stop whose departures list is empty (including
  rows with `pickupType: NOT_ALLOWED` that only set down) is skipped for the next candidate.
- On street-level stops and platforms (`Bus stop`, `Tram stop`, `Stop`, `Platform`, `Stop position`,
  `Pole`), the kind line under the stop name reads `tram`, `light_rail`, `bus`, `trolleybus`,
  `subway`, `train`, `monorail`, `funicular` and `ferry` = `yes` (and `aerialway` = `yes` /
  `station`) tags from the card, or from kept offline details and search-carried tags when
  the card brings no vehicle tags (`"Tram and bus stop"`, even when the card carries partial
  OpenStreetMap details such as `wheelchair`). Search rows, reopened recent searches and saved
  place summaries read those same kept details (and loaded departures on the open page) so they
  carry the specific stop kind too. When
  those tags are absent or list only a single mismatched mode (such as a `highway=bus_stop`
  platform serving trams or cable cars), the modes of the loaded departures update the kind on the page once
  they arrive, and vehicles seen while the stop stays open keep their place in it. Rail, bus and
  ferry stations (`Station`, `Halt`, `Bus station`, `Ferry terminal`)
  keep their station category.
- When the page calls the stop by another name, the timetable's name shows under the section's
  title ("From Zürich, Bahnhofplatz/HB").
- A point of your own (typed coordinates, a dropped pin) asks nothing.

## What the section shows

- Up to six departures. Each has its line badge with a small vehicle icon (tram, bus, subway,
  train or ferry from the departure's mode, scaling with the font size; badge width is measured from
  the scaled icon and text and capped so long line labels never crowd the destination; internal
  numeric feed route IDs of 5 or more digits show the mode name such as `"Train"` instead), where it
  goes, its timetable time (prefixed with the short weekday such as
  `"Sat 08:18"` when on another calendar day in the stop's time zone) with delay in red
  (`"12:03 +3"`), `"Live"` in green when live real-time data is present (`realTime` on MOTIS or
  non-null `delay` on Opendata.ch), its platform (`Pl. 32` for trains and subways, `Stop C` for
  trams, buses, ferries and cable cars), and in how many minutes it leaves (`"Now"` in the
  clock minute it leaves; none an hour or more ahead). When a line badge does not fit in the capped
  inline width or the middle column (with a fixed worst-case minutes width) would break a
  destination word, time or platform mid-word (such as at 200 % font or on narrow split screens),
  the board places the badge and minutes on one line with the destination (up to three lines at large
  font sizes) and details full-width below; inline loading or failure notices appear on their own
  full-width line below the row and stay out of that choice so the board never jumps as minutes
  pass or a row is tapped.
- Times are shown in the stop's own time zone (`tz` returned by the server, falling back to the
  place's local zone or the phone's zone), regardless of the phone's time zone.
- Each departure is a 48 dp+ button whose TalkBack label says the vehicle and line (without
  repeating the vehicle when the line already starts with it), destination, time (with short weekday
  on another calendar day), delay, `"live"` when live, platform (`platform 32` or `stop C`),
  minutes until departure and `"show route"`.
- A stop with no departure left in its answer says "No departures soon".
- Under the list: the source attribution for the server that answered (`"Timetable:
  opentransportdata.swiss"` or `"Timetable: Transitous sources"`, opening `https://transitous.org/sources/`);
  on a narrow window at a large font a host name in it breaks after its dot, as in [transit](transit.md#servers-and-caching).
- Until the first answer, a placeholder row per departure holds the list's room.

## Viewing a departure's route and stops

- Tapping a departure on a MOTIS board asks `/api/v5/trip` once for that row (never for rows only
  shown, reusing the 2-minute cache in [Transit routing](transit.md#servers-and-caching)) and opens
  the vehicle's run in the same sheet (resting halfway up on a phone so map and stop list show
  together, wrapping long destination headsigns and stacking the title below the line badge when a
  narrow screen or large font would squeeze it); when `/api/v5/trip` omits `legGeometry`, only the stops are drawn with `"Stops only"`.
- On the map, the view fits the part of the route from this stop to the end (walking sequentially
  along the shape so loop lines that pass the same stop twice split at the tapped departure), draws
  the line in its feed colour or mode fallback, dims stops already passed before this stop, and
  marks this stop; stops earlier on the timeline are muted too, with `"This stop"` on the tapped
  stop and `"Cancelled"` in red when a run or stop is cancelled. On a narrow window at a large font
  the times go on their own line above each stop, as on a [trip page](transit.md), so stop names
  keep their words whole.
- Tapping a stop in the timeline or on the map line moves the map there; tapping a stop's arrow
  opens that stop's place page with its departures (where **Directions** targets that stop).
  Pressing **Back** returns to the run, and pressing **Back** again returns to the first stop's
  page at the same scroll position with the map camera restored as it was (kept across process
  death).
- In Switzerland, Opendata.ch's `stationboard` provides `passList` stops without a `tripId` or route
  shape: the app looks up the departure on configured MOTIS servers (Transitous) by stop, line,
  direction and planned minute, using the full shape only on a single unambiguous match; when two
  or more trips fit, or when MOTIS cannot be reached or is offline, the sheet shows the `passList`
  stops and dots on the map with `"Stops only"` and no invented line between them.
- While a departure run is open on screen, it refreshes every 60 seconds (via `/api/v5/trip` or
  the open board's own refresh for `passList` runs, without showing `"Not updated"` once the
  departure has left), pausing whenever the screen goes to the background or while browsing another
  stop's page.
- When no trip or stop list is available (`"Route not available"`), Offline mode is on (`"Needs a
  connection"`) or the server is unreachable (`"Can't reach the timetable"`), the board stays on
  screen and that row states the reason on a full-width line below the departure. The departure run's
  source credit link is a 48 dp touch target.

## Refreshing and caching

- The stop's next 12 departures are asked at once, and again every 60 s while the page stays open on
  screen. Previously fetched answers are cached in memory per stop name, point and server list for
  60 s across closing and reopening the page, so a card or kept details arriving with a refined stop
  kind reuses the running question, the cached board and the kept station match without a second
  request.
- A refresh asks only for the departures of the stop matched before (`/v1/stationboard` or
  `/api/v1/stoptimes`), one request instead of two. When a kept stop is no longer known (e.g. HTTP
  404 from MOTIS or null station from Opendata.ch), the stop is matched again at once.
- Nothing is asked while the app is in the background, Settings is open, or Offline mode is on; a
  missed refresh is asked on return.

## When the timetable is not reachable

- When every applicable server of the Departures list fails, the section is left out, or keeps the
  departures already shown with `"Not updated: can't reach the timetable"`. The map's notice leaves
  departures out: a missing timetable is said only on the stop's page.
- When all configured servers are skipped solely because none covers the area (for example, after
  removing Transitous outside Switzerland), the page shows no departures and no outage.
- A later answer with no stop for the place keeps the departures shown with `"Not updated"`, as the
  timetable was reached.

## Servers and requests

Departures come from the Departures server list (Settings → Server lists → Directions), where each
server declares its protocol (`Transport API (Switzerland)` or `Transitous / MOTIS (worldwide)`):

1. Opendata.ch's [Transport API](https://transport.opendata.ch) (`https://transport.opendata.ch`),
   serving Switzerland and border towns with data from
   [opentransportdata.swiss](https://opentransportdata.swiss).
2. [Transitous](https://transitous.org) (`https://api.transitous.org`), a keyless MOTIS 2
   instance covering stops worldwide, sent with `User-Agent: PubkyMaps/<version>
   (+https://github.com/gillohner/pubky-maps)`.

Users can remove, reorder or replace either server, and choose the server type when adding a new
Departures server. Requests are suppressed when Offline mode is on. The server learns only the point
and name match of the transit stop opened, never your position.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `place/Departures.kt`: `departuresHttpClient`, `HttpDepartures`, Transport API (including `passList`)
  and MOTIS 2 parsers (including vehicle `mode`), `StopVehicle`, stop matching, Swiss-to-MOTIS
  disambiguation, platform merging and `DeparturesController` with 60 s board and run refreshing.
- `place/DeparturesSection.kt`: the section on the place page (vehicle icons, `Live` indicator,
  local zone clock, capped badge width, inline run-lookup feedback, source link).
- `place/PlaceTexts.kt`: `PlacePageState.categoryText` stop-vehicle naming from OSM tags and
  loaded departures.
- `routing/TransitViews.kt` and `map/TransitRouteLine.kt`: `DepartureRunHeader`, `DepartureRunBody`
  and `TransitRouteLine` (dimmed passed stops, marked boarding stop, map stop taps).
- `map/DepartureRunRoute.kt`: `MapRouteUiState` saveable restoration, stop-browsing Back stack, and
  scroll/camera restoration.
- `config/ServerConfig.kt`, `config/ServerDefaults.kt`, `config/SettingsCodec.kt`: `DeparturesApi`
  per server entry.
- `settings/AddServerScreen.kt`, `settings/ServerListScreen.kt`: server type picker and row label.
- `map/MapRoute.kt`, `map/MapRouteOverlays.kt`, `place/PlaceSheet.kt`: `PlacePageState.departureStop`
  and sheet/panel integration.

The readers and international matching are tested against recorded answers
(`shared/src/commonTest/fixtures/transport/`).

## Decisions

[Places](../decisions/places.md#departures)
