# Settings and servers

Settings opens from the gear at the top of [You](you.md) and holds your account, the server lists
of every service, privacy choices, which apps a place opens in, the theme, offline maps, and
information about the app.

## What you can do

Settings has six groups. Each row has an icon, a title and one line under it, and its end says
what a tap does: a chevron opens a page, `open_in_new` opens a link in the browser, a switch flips,
and a row without an end opens a dialog (its line shows the current choice) or only informs.
Confirmation, reset, and vehicle dimension dialogs scroll vertically on short or large-font screens.

| Group | Row | What it does | Details |
| --- | --- | --- | --- |
| Accounts | Your name, or **Sign in with Pubky Ring** | Sign in with Pubky Ring or Pubky Passport, see Profile and homeserver status, refresh or sign out ([You](you.md) holds your Bookmarks, Collections, Posts and Tags) | [Pubky social](pubky-social.md#the-account-page) |
| Accounts | **OpenStreetMap** (or your OpenStreetMap name) | Optional: sign in with OpenStreetMap (OAuth 2) to put your name on map notes, or sign out | [OpenStreetMap account](osm-account.md) |
| Map | Theme | Same as the phone, Light or Dark (a dialog) | [Map](#map) |
| Map | Distance | Automatic (from the phone's region), Kilometres or Miles (a dialog) | [Map](#map) |
| Map | Zoom buttons | Zoom in and out buttons on the map, off by default (a switch) | [Map](#map) |
| Map | My vehicle | Vehicle type, height/width/length/weight, fuel or EV plug, **Emissions and stickers** (Euro class, year, particle filter, country, E/H plates, German/Crit'Air/DGT stickers, city registrations), and avoid toggles, on this phone only | [Map](#map) |
| Map | Camera warnings | Quiet banner line and spoken warning before fixed enforcement cameras while guiding by car, on by default (a switch) | [Directions](directions.md#what-the-screen-shows) |
| Map | Offline maps | Download and manage regions and custom areas | [Offline maps](offline.md) |
| Map | Open in other apps | Choose which apps **Open in** and which sites **Look it up on** offer | [Open in other apps](#open-in-other-apps) |
| Map | Map data | Opens the map's own **Map data** sheet over Settings, with the credits of every server list and **Report a map error**; Back closes it, and TalkBack reaches only the sheet while it is open | [Map](map.md#controls), [Data sources](../data-sources.md) |
| Privacy | Show guidance on the lock screen | Show only active turn-by-turn guidance over Android's secure lock screen (on by default) | [Directions](directions.md#on-the-lock-screen) |
| Privacy | What is stored online | Choose where Bookmarks, Collections and photo locations go | [Privacy](privacy.md#what-is-stored-online) |
| Privacy | Clear search history | Delete recent searches (asks first, scrolling on short screens). With none, the row only says so | [Search](search.md#recent-searches) |
| Privacy | Notes waiting | Map notes not sent yet (shown only while some wait) | [Report a map problem](map-notes.md#notes-waiting-in-settings) |
| Local rules | Mushroom picking bans | Opens its page: switch whether banned days or hours mark an area closed and turn off sharing finds (on by default), list covered countries and cantons with sources and check dates | [Map](map.md#nature-theme-and-foraging) |
| Local rules | Camera rules by country | Opens its page: switch whether country rules hide cameras in Switzerland and Liechtenstein, group cameras in France into 4 km danger zones, and mute live warnings in Germany (on by default), list countries with sources and check dates | [Directions](directions.md#the-route-sheet) |
| Local rules | Speed camera hazards, Police hazards | Shown when **Typed posts (experimental)** is on: separate switches (each on by default) for whether other people's `speed_camera` and `police` hazards are shown and whether **Report hazard** offers them; your own reports stay on **You** and under **Yours** with a switch off | [Typed posts](typed-posts.md) |
| Servers | Server lists | Add, remove, reorder and reset the servers of each service | [Server lists](#server-lists) |
| Servers | Experimental | Typed posts (experimental), off by default, and the Experimental Nexus server list | [Typed posts](typed-posts.md) |
| About | Pubky Maps, Check for updates, Check automatically, Licence, Source code, Open-source licences | Version, updates, licence, source code, open-source licences | [About](#about) |
| About | Reset settings | Every setting back to its default (asks first, then offers Undo). Its line says how many are changed; with none, the row only says so | [Reset settings](#reset-settings) |

An update ready to install shows as a card above the groups, with **Install**.

### The rows

Settings and its pages, Offline maps, Bookmarks, Account and the write pages are made of the same
parts (`ui/ListParts.kt`):

- **The row** (`ListRow`): a 24 dp icon in `onSurfaceVariant` (or a caller's leading avatar or
  thumbnail whose width is passed as `leadingWidth`), the title in `bodyLarge`, one line in
  `bodyMedium` (or custom `supporting` text whose lines are passed for measurement), 16 dp padding,
  the text starting at 56 dp (or 72 dp with Settings' 40 dp Account avatar; 80 dp with **You**'s and
  **Bookmarks**' 48 dp avatars and collection thumbnails). A page that lists one kind of thing
  (the regions, the servers of a list, the apps, a collection's places) has no icons, or the kind's
  icon on every row. The end is one of the four above; the chevron and the link mark are not read
  by TalkBack, the row's action is ("Double-tap to open", "Double-tap to open in the browser"). A
  switch row is one switch with its state; a row that only informs is read as one text and takes no
  tap. When a word of the title, the line, or measured supporting lines (including monospace shortened
  pubkys) does not fit beside the leading part and the chevron, link mark or switch (200 % font on a
  split screen), that end goes under the text, at the end, so no word breaks ("Experimental",
  "Typed posts (experimental)", signed-in profile names, collection descriptions).
- **The group title** (`SectionHeader`): `titleSmall` in `primary`, 24 dp over it and 8 dp under it,
  a heading for TalkBack (Search's "Recent searches" and "Elsewhere" use it too).
- **The intro paragraph** (`PageIntro`): `bodyMedium` in `onSurfaceVariant`, for what explains a page
  or stands in for an empty list.
- **The badge** (`Badge`): `labelMedium` on `secondaryContainer` ("Synonym", "Private", "On this
  phone"), or on `tertiaryContainer` for "Public", with an icon for where something is kept.
- **The radio row** (`RadioRow`): the button, a `bodyLarge` title and an optional line, 12 dp above
  and below; Theme, a kind of data's place and a new collection's place use it.

### Moving between screens

A screen opened from another (Settings and its pages, Offline maps, Bookmarks, Account, the write
pages) slides in from the end by a tenth of the width and fades in, while the screen it leaves
fades out; Back is the reverse (`ui/ScreenTransitions.kt`, about 300 ms). The end is the right on a
phone that reads from the left and the left on one that reads from the right. With Android's
"Remove animations", the next screen is there at once.

On a screen wider than 720 dp (a tablet, a phone in landscape) Settings and each of its pages are a
720 dp column in the middle, the bar too: the back arrow sits over the rows' start and the title
beside it, not at the screen's edge. With a navigation bar at the screen's side, the column and its
bar are centred in the room the navigation bar leaves. When a page bar's navigation button and
actions leave less room than the title's longest word (for example on a narrow split screen at
200 % font), the title moves onto its own full-width row below them so words never break mid-word;
search fields stay on the button row beside Back and Clear. Open-source licences too: a library's
version sits at the end of its name's line in the column, not at the screen's far edge.

## Server lists

Every service has an ordered list of servers:

- map styles
- Offline regions (the signed list of regions to download)
- Photon
- Pinakes
- Wikipedia
- Wikivoyage
- Mangrove reviews
- Nexus
- Place details and map layers (Overpass)
- Live charger status (NDW Netherlands)
- Valhalla
- Transit routes (Transitous / MOTIS)
- OpenStreetMap API
- Panoramax
- Terrain map, Satellite map, Transit layer, Cycling layer, Hiking layer (the Layers panel's tiles)
- Bitcoin layer (BTC Map)
- Fuel prices (`fuel-manifest.json` and per-country gzipped bundles built by CI for `fr`, `es`, `it`, `at`, `pt`, `si`, `hr`, `dk`, `lu`, `be`, `is`, `au`, `mx`, `tw`)
- Foraging forecast (Open-Meteo)
- Departures (Transport API and Transitous / MOTIS)
- Pkarr relays
- sign-in relay
- Pubky Passport (the web page that approves a sign-in without Ring)

Server lists shows them in groups: Map, Map layers (the five lists of the Layers panel's tiles,
the Bitcoin layer's and the Foraging forecast's),
Search and places (including Fuel prices), Directions, OpenStreetMap and Pubky. You can add, remove, reorder and reset them (the reset dialog scrolls on short screens). A server you add to the Places (Pinakes) list is
asked for its `/v1/info` first, with the search timeouts (5 s to connect, 8 s in all), while the
button says "Checking…":

- it is added when it answers as a Pinakes whose cards are in the shape the app reads (`api_shape` 2);
- it is refused, with the reason under the address, when it answers as something else (an error
  page, another service, a page that is not Pinakes' info) or as a Pinakes in another card shape
  ("This Pinakes (version 0.1.0) sends places in a form Pubky Maps cannot read (card shape 1, not 2).");
- when it does not answer (no connection, a timeout, a server error, "too many requests"), the page
  says so and offers **Add anyway** beside Add (wrapping underneath on narrow screens at large
  fonts), as the phone may be offline or the server down for a
  while. Add asks again, and a refusal then hides Add anyway. Changing the address or leaving the
  page stops a running check: its answer adds nothing.

Each server already on the Places list is asked for its `/v1/info` once per run too, in the
background, when search first starts and for a server new to the list after a change (the built-in
list while the settings file cannot be read); nothing waits
for the answers. A server that answers as a Pinakes in another card shape is not used for the rest of
the run: search, place pages, the map's Pubky places, naming Bookmarks and Tags, and opened links
skip it and ask the next server of the list. Its row on the list says why under its address, in red
("Not used. This Pinakes (version 0.3.0) sends places in a form Pubky Maps cannot read (card shape
3, not 2)."). A server that does not answer is asked again at the next change of the list, and one
that answers as no Pinakes (no `/v1/info`) stays in use; both are tried in their place, as before.
When every server of the list is in another card shape, search, place pages and the map's Pubky
places say Pinakes is unreachable, and an opened link shows what its text holds. A server removed and
added again is asked again.

A Pinakes in the app's card shape also says in its `/v1/info` how much it takes in one request
(`limits`), and the app keeps to it for that server: a card lookup (naming Bookmarks, Tags and
collection items) goes in turns of its `lookup` size, and the map's Pubky places and those of a
downloaded area are asked in pages of its `search_page` size. The number of pages stays the same
(two for the map, 20 for an area), so such a server gives fewer places than one with pages of 500.
When one turn of a lookup fails, the whole lookup goes to the next server of the list. A limit
above the app's own (500 links in a lookup, 500 places on a page) changes nothing, and a server
that names none, a limit that is no whole number above 0, or a server whose info is not read yet
gets the app's own.

It also says which kinds of link it reads on demand (`resolves`). A place page asks a server to
read a place's OpenStreetMap element only when that server lists `osm`, and a place's own website
for its preview card only when that server lists `web`; one that lists other kinds only is skipped
for those reads, and the next server of the list is asked. A server whose info has no
`resolves` (an older Pinakes), or whose info is not read yet, is asked; one whose `resolves` is
empty reads none and is skipped. When no server of the list
reads them, the page asks nothing and shows no card.

Servers of the other lists are added as typed (Map notes servers also accept an optional OAuth client ID; built-in OpenStreetMap servers use their own ID, and each field reserves top clearance so wrapped floating labels stay clear of the helper text above at large fonts). An address added to a list of the Layers panel's
tiles must have `{z}`, `{x}` and `{y}`, or `{bbox-epsg-3857}`, in it ("A tile address has {z}, {x} and {y}, or {bbox-epsg-3857}, in it."); it is
credited by its host, and the Transit, Cycling and Hiking ones by OpenStreetMap too. Servers run by
Synonym are marked: on Server lists a service that uses one has a Synonym badge right after its
title (under the title when both
do not fit on one line), and on a list page the server has the badge under its address.

### How each list is used

| Feature | Lists used | Behaviour |
| --- | --- | --- |
| Map | map styles | In order; the next style takes over when one fails to load |
| Sign-in | Pkarr relays, sign-in relay | From the next start after a change |
| Sign-in with Pubky Passport | Pubky Passport | Only the first address opens, read at each tap; it is a page in the browser, so the app cannot see it fail, and each address keeps its own identities |
| Opening a map link | Pinakes | In order |
| Search | Photon, Pinakes, Place details and map layers (Overpass), Nexus | The next server takes over on an error, a timeout or "too many requests"; kind-of-place searches ask Overpass for the kind of place and the part of the map around it; an Overnight search in view asks Nexus for the Posts of the stay spots there |
| Place pages, the map's Pubky places | Pinakes, Nexus, Wikipedia, Wikivoyage, Mangrove reviews | Pinakes and Nexus in order; Wikipedia fetches place introductions, Wikivoyage travel guides for towns, districts, sights and airports, and Mangrove read-only open reviews on page open, all off in Offline mode |
| Foraging local rules | Photon | When a foraging forecast is opened online in Nature, `/reverse` is asked once per session for the middle of its 0.1° area (about 11 km across): its country and state/canton |
| Offline areas' place details | Place details and map layers (Overpass) | The same way |
| Search for a kind of place | Place details and map layers (Overpass) | The same way for the kind of place and the part of the map around it (choosing the matching continent endpoint on `dresel.systems`, backing off on errors, cached 1 h) |
| The Layers panel's [Wheelchair access](map.md#wheelchair-access), [Vegan](map.md#vegan), [Motorhomes](map.md#motorhomes), [Hiking](map.md#hiking) (`sac_scale` trail conditions) and global [Transit](map.md#layers) fallback | Place details and map layers (Overpass) | Online, the same way for each cell in view (Hiking `sac_scale` trails and outside-pack Transit fallback from zoom 14, serialized across layers, kept 7 days in memory and on disk); a server with no map of the cell hands over too; repeated cell failures are named in the panel with Try again (badge layers wait for two failed cells before showing a notice), Wheelchair access, Vegan and Motorhomes fall back to kept regions and areas offline without asking, and outside-pack Transit draws any 7-day cached cells offline without asking |
| Offline regions | Offline regions | Every server is asked; the newest signed list wins. A region's files are asked for beside each address first (a mirror), then where the list names them |
| Directions | Routes (Valhalla), [Transit routes](transit.md), [Departures](departures.md) | Valhalla routes by car, bike and on foot in order; Transit routes plans public transport trips (with Departures enriching Swiss trips with occupancy and fallback platforms/delays) and caches answers for two minutes |
| Map notes | OpenStreetMap API | Anonymous notes fall back across the list in order; signed-in notes go only to the OpenStreetMap server you signed in on (see [Map notes](map-notes.md)) |
| A place page's street-level photos | Panoramax | The same way |
| A stop's [departures](departures.md) | Departures | Each server is marked as Transport API (Switzerland; skipped outside the Swiss box) or Transitous / MOTIS (worldwide); when Transport API fails or has no stop in its border box, later MOTIS servers are asked; adding a Departures server picks its server type |
| The [Layers panel](map.md#layers)'s Terrain, Transit (custom server only), Cycling and Hiking | Terrain map, Transit layer, Cycling layer, Hiking layer | While the layer is on (for Transit, only when you replace the default list; by default Transit uses region packs and Overpass outside them): the first server that serves a tile (zoom 2 over Europe) draws it for the rest of the run, or until its list changes; none answering is said in the panel with Try again |
| The [Layers panel](map.md#layers)'s Satellite | Satellite map | Bounded regional and national aerial entries draw inside their boxes (from zoom 12, or 14 in Veneto and 16 in Hesse: IGN France, Flanders, all 16 German states, Veneto, South Tyrol, Lombardy, Finland MML, Stockholm, Gothenburg, basemap.at, swisstopo, PDOK, PNOA, Poland, Japan GSI, ACT Canberra, New South Wales, Queensland, Melbourne, Tasmania, Toronto, São Paulo, Rio de Janeiro, Curitiba, USGS) over the first global server answering zoom 2 (Sentinel-2); no request leaves the phone for a regional source outside its box, and if the global layer fails or is removed, regional sources are probed inside their own boxes |
| The Layers panel's Bitcoin | Bitcoin layer | When the map shows the layer online and the list on the phone is a day old: the first server that answers with a list of places; none answering, with no list on the phone yet, is said in the panel with Try again |
| [Nature](map.md#nature-theme-and-foraging)'s foraging forecast (Nature open, or pinned to the map) | Foraging forecast, Place details and map layers (Overpass) | Online from zoom 10 with Offline mode off: Open-Meteo is asked once per batch of uncached 0.1° cell centres in view (up to 96), kept 6 hours; from zoom 14, Overpass is asked per 1/64° cell for forest `leaf_type`, kept 7 days; repeated failures are said in the Nature sheet, and in the Layers panel while Nature is pinned, with Try again |

The update feeds are a server list too (`ServerDefaults.updateFeeds`), but they are fixed per
build and not part of your settings (see [Updates](updates.md)).

The Experimental Nexus list (for [typed posts](typed-posts.md#servers)) is on Settings →
Experimental, not under Server lists, and not counted in Server lists' "5 of 25 lists use Synonym
servers". It is asked only while typed posts are on.

The defaults live in `shared/src/commonMain/kotlin/to/pubky/maps/config/ServerDefaults.kt`. The
rule for adding servers is in [AGENTS.md](../../AGENTS.md#server-list-rule).

### When a service is missing

A part that is missing because every server of its list failed goes into `ServiceHealth`, and the
map names it in its notice chip under the search bar or the guidance banner: one part in its own
words ("Can't reach your homeserver"), more than one as "Some services can't be reached", whose tap
lists each part with **Try again** ([Map](map.md#notices)). The chip names no server software:
Pinakes is "Pubky places". A failed search, route or stop's departures is said where it happened,
not on the chip.

## Open in other apps

Switches for the map apps in a place page's **Open in** menu (`links/OpenIn.kt`), and for the sites
(**Booking.com**, **Tripadvisor**, **Google Maps**) offered under **Look it up on** for hotels, food
and sights (`place/PlaceLookUp.kt`).

## Map

**Zoom buttons**: zoom in and out buttons over Layers on the map. Off by default; they show anyway
while TalkBack, Switch Access or Voice Access is on (see [Map](map.md#controls)).

**My vehicle**: Car (default), Motorhome or Van, plus optional height, width, length and weight
limits (edited in the active Distance unit), preferred fuel or EV plug, one **Emissions and stickers**
row opening its page, and Avoid tolls, Avoid ferries and Avoid motorways switches, stored on this phone
only. The avoid switches are also under **Route options** while planning a car route, whose **My vehicle**
row opens this page. Car routing checks the active sizes and avoids against mapped OpenStreetMap limits
(`costing_options.auto`), low emission zones are checked offline on this phone using fuel, emissions,
plates, stickers, vehicle kind, weight and city registrations (without sending them to Valhalla, routing
around blocked zones via `through` coordinates when start and destination lie outside and warning with
Park &amp; Ride outside the zone when the destination is inside), an EV plug pre-selects the matching **Plug**
filter on charging station searches, and a fuel preference ranks stations offering that fuel higher without
hiding others.

**Emissions and stickers** (inside **My vehicle**): **Emission class** (`Euro 1`–`6`, `Euro 6d`, or
`Not known`), **First registration** year (`1900`–`2035`), **Particle filter**, **Country of
registration**, **German E plate** (needs no German sticker since 1 Oct 2026), **Historic H plate** and
**Exempt under 35. BImSchV Annex 3**, **German sticker** (`Green (4)`, `Yellow (3)`, `Red (2)`,
`None`), **French Crit'Air** (`0`–`5`, `None`), **Spanish DGT label** (`0`, `ECO`, `C`, `B`, `None`),
and **Registered for city zones** (**Brussels**, **Antwerp**, **Ghent**, **London**). Its **First
registration** and **Country of registration** dialogs scroll on short or large-font screens (with
a wrapped-placeholder search field in the country picker). Only values
you pick are stored or used for route and map zone checks; when an unset field can be worked out from
your fuel, year, particle filter or German plate, the page shows it live (`Not known · Probably …`,
keeping the dot with the label before it when wrapped) with one-tap
**Use** — your vehicle papers count. Belgian and Dutch plates are shown as exempt from separate
registration in Brussels, Antwerp and Ghent.

**Theme**: Same as the phone (the default), Light or Dark (in a scrollable dialog on short or
large-font screens). It sets the app, its map style and the
system bars' icons, as Google Maps, CoMaps and OsmAnd let a dark phone keep a light map in daylight.

**Distance**: Automatic (the default), Kilometres or Miles. **Automatic** follows the phone's region:
miles and feet in the US, miles and yards in the UK, kilometres and metres elsewhere. **Miles** uses
miles and yards when the phone's region does, else miles and feet. It sets search rows, place pages,
the map's scale bar, route and leg summaries, turn steps, transit walk distances, guidance, voice
prompts, street view step labels, track lengths and heights (heights in feet when Miles is active)
and the sizes of areas on the Nature / Foraging sheet, its picker and the Foraging forecast server list's page.

The app draws its theme's background under every screen. Only the blank window before the settings
file is read at start-up is in the phone's theme.

## About

- Version.
- Updates: in the APK from GitHub releases, which updates itself from a signed update feed. See
  [Updates](updates.md).
- Licence, source code.
- The open-source licences of the bundled libraries and of the Rust crates in the core, each with
  its whole name, version, author and licences at every font size. A tap shows its source code,
  website, sponsor and licence links; a library under several licences has a button for each,
  named as the licence. A Rust crate under "MIT OR Apache-2.0" shows "MIT" (its own licence file,
  with its copyright lines) and "Apache License 2.0". When a crate's own files also hold or point
  to Apache-2.0 (its terms with their own copyright lines, a notice, an exception), their button
  keeps the whole expression; an "Apache License 2.0" button comes too unless those files hold the
  terms and the crate ships no standard Apache-2.0 text. A licence name that wraps stays whole in
  its badge, from the first frame on. A licence shows its text in the app when the list carries it
  (most do, so it works offline), else opens its web page. TalkBack hears whether a library's
  links are shown, and each link with the library's name ("Website of pubky"). See
  [Architecture](../architecture.md#licence-list).

## Reset settings

The last row of Settings, **Reset settings**, puts every setting back to its default, as on a new
phone. Its line says how many settings you changed ("3 settings changed"); when every setting is at
its default, or while the settings file could not be read from the phone, it says so and takes no
tap.

A tap asks first. The dialog lists what goes back, and only what is not at its default: Theme, Distance, Zoom buttons, My vehicle, Camera warnings, the map's type and layers, Offline mode, Download on Wi-Fi only,
Keep new regions on the SD card, Open in other apps, Show guidance on the lock screen, What is stored online (naming where each kind
goes, "Bookmarks to Homeserver, private"), Mushroom picking bans, Camera rules by country, Speed camera hazards, Police hazards, Voice guidance, the server lists you changed ("2 server
lists"), Typed posts (experimental) and Check for updates automatically (About's Check automatically). It also says what stays:
your sign-in, Bookmarks, Collections, Tags and Posts, downloaded maps, recent searches and what waits
to be sent. **Reset** resets, **Cancel** changes nothing. If saving the reset fails, nothing changes
(Check automatically included) and the app says so without offering Undo.

After a reset, "Settings reset" shows at the bottom for 10 s with **Undo**, which puts back the
settings you had. Leaving Settings or changing a setting (including Check automatically) ends the
offer, so Undo never takes back a change made after the reset.

A kind of data whose place you had chosen on What is stored online keeps today's default as your
choice, so a later version's default cannot change where it goes. A kind the app does not make yet
(home and work, check-ins) goes back to Phone only.

## How settings are stored

Settings are one JSON file with a schema version, written by AndroidX DataStore
(`config/SettingsRepository.kt`, `config/SettingsCodec.kt`).

- Only your own changes are stored, so new defaults reach everyone who did not change that setting.
- A file from an older version is migrated step by step.
- A file from a newer version is read as far as it is understood.
- A file that cannot be read becomes the defaults with every kind of data at its most private
  choice, and is stored so.
- While the file cannot be opened at all (failing storage), the app goes on with those settings and
  tries again after 1 s, waiting 1 s longer each time, up to 30 s. They are not taken as yours: a
  waiting map note is sent only to your own OpenStreetMap API list, so it waits until the file is
  read, and your own Pinakes list, once read, is not taken as a change of it. Sign-in, your
  account's data and writes, and opening a short map link wait up to 5 s for the file (the reads
  tried again after 1 s and 3 s); after that they use the built-in Pkarr and sign-in relays until
  the next start. So what the built-in
  Pinakes list answered meanwhile is kept: a page it did not know as a place stays hidden for up to
  1 h, also after a restart; a page it knew as a place stays shown until the app restarts; a place
  it knew no name or point for is not asked for one again for 7 days.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `settings/SettingsScreen.kt`, `settings/MyVehicleScreen.kt`, `settings/EmissionsAndStickersScreen.kt`, `settings/SettingsReset.kt`, `settings/MushroomPickingBansScreen.kt`, `settings/CameraRulesScreen.kt`, `settings/ServersScreen.kt`, `settings/ServerListScreen.kt`,
  `settings/AddServerScreen.kt`, `settings/StoredOnlineScreen.kt`, `settings/OpenInAppsScreen.kt`,
  `settings/ExperimentalScreen.kt`.
- `ui/ListParts.kt` (the rows, group titles, intro paragraphs, badges and radio rows of every list
  page), `ui/ScreenTransitions.kt` (how one screen gives way to the next).
- `config/AppSettings.kt`, `config/VehicleProfile.kt`, `config/RegistrationCountries.kt`, `config/SettingsCodec.kt`, `config/ServerDefaults.kt`, `config/ServerUrl.kt`, `config/SynonymHosts.kt`.
- `config/ServerCheck.kt` (asking an address before it is added), `search/PinakesInfo.kt` (Pinakes'
  `/v1/info`), `search/PinakesCardShapes.kt` (the list's servers in another card shape, left out).
- `status/ServiceHealth.kt`.

## Decisions

[Privacy and servers](../decisions/privacy-and-servers.md), [UI and UX](../decisions/ui-ux.md),
[Places](../decisions/places.md) (checking a Pinakes server before it is added)
