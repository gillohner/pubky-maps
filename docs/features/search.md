# Search

The search bar at the top of the map finds places, addresses, streets and towns as you type. It
asks [Photon](https://github.com/komoot/photon) (OpenStreetMap data) and Pinakes (places people
referenced on Pubky). Without a connection, and in Offline mode, it answers from your
[offline maps](offline.md): a downloaded region is searched whole, with its addresses.

## What you can do

- Tap the search bar and pick one of eight kinds of place (Restaurants, Cafés, Bars, Supermarkets,
  Bakeries, Hotels, Pharmacies, Petrol stations) to see them around the map.
- Type a name, address, street or town and pick a result. Its [place page](places.md) opens.
- Tap **Events** on the search page, or type "events", to see what is on around the map, soonest
  first ([Events](#events)).
- Search by Pubky tag (`#coffee`, `#coffee #cake`, `schober #coffee`, `events #meetup`).
- Narrow the list to **This area**, **Places**, **Events**, overnight options (**Free**, **Power**,
  **Water**, **Dump**, **Toilets**, **Showers**, **Dogs allowed**, **Laundry**, **Quiet**, **Open now**,
  **Open all year**, **No campsites**) or a `#tag`, or widen it to **Everywhere**.
- Move the map and tap **Search this area** to search the new view.
- Type coordinates, a `geo:` URI or a plus code to open a pin without any request. Paste a plus code
  with its town (`9G8F+6X Zürich` or `Zürich 9G8F+6X`) to open it near that town.
- Clear your recent searches in Settings → Privacy → Clear search history.

## The search page

A tap on the bar opens search. On a phone the bar grows into a page over the map, in the bar's own
fill, with Back, the field and the clear button where the bar was. On a wide screen the bar stays
and the list is in the side panel under it.

With an empty field the page shows, in this order:

1. A grid of shortcuts, four in a row: eight kinds of place (Restaurants, Cafés, Bars,
   Supermarkets, Bakeries, Hotels, Pharmacies, Petrol stations), then **Overnight** (opens the
   Overnight view directly on the map for motorhome stops, campsites, and camper-friendly car parks
   without adding "Overnight" to your recent searches), **Events** (searches at once for upcoming
   events around the map ([Events](#events)) without adding "Events" to your recent searches), and
   **Bookmarks** (stays on the search page and opens your Bookmarks and Collections, also reachable
   directly from [You](you.md)), and **Nature** (opens the Nature theme on the map, [Nature theme](map.md#nature-theme-and-foraging)). Each tile is its icon in a tonal circle over its word. Where the
   longest word ("Supermarkets") does not fit a quarter of the width, as from a font size of about
   130 % on a phone, the grid is two tiles wide, and one where it does not fit half: no word is
   broken.
2. **Recent searches**.

- The tile of a kind of place searches its word at once, as if you had typed it and pressed Search, and shows the results
  on the map ([A kind of place](#a-kind-of-place)). A tile's search is not added to the recent
  searches: the grid is always there.
- Typed text takes the grid (the kinds, **Overnight**, **Events**, **Bookmarks** and **Nature**) away. Under 3 characters the list shows the recent
  searches that start with the text; from 3 on, the results.
- The search for an end of a route ([Another start or destination](directions.md#another-start-or-destination))
  has the same page without the grid (**Overnight** and **Events** are omitted, while **Bookmarks** stays as its own row): an end is a place, not a kind of place or an event.
- Under the page nothing of the map is in reach, for a finger or for TalkBack. The page's field has
  the focus, so the keyboard stays up while the bar grows into the page.
- An empty search bar's hint ("Search", "Search offline", "Choose start", "Choose destination",
  "Add stop", "Choose stop") wraps up to three lines at large font sizes or narrow widths instead
  of clipping, and notices, the wide side panel, and full result sheets sit below the grown bar.

## How a search runs

- Typing is debounced (300 ms). Nothing is asked under 3 characters.
- Photon results are biased to the map's centre. Pinakes is asked for places near the map.
- For a kind of place ([A kind of place](#a-kind-of-place)), Pinakes is asked for the places of its
  OpenStreetMap tag (`category=amenity/cafe`), not for the word: "cafes" finds the Pubky cafés
  whatever their name, and Pinakes no longer looks for the word in names. A kind of several tags
  ("bars": bars and pubs) asks once per tag and lists up to 10 places of each.
- Words starting with `#` and containing a letter (`#coffee`, `#24h`, `#coffee #cake`, up to three) ask Pinakes alone
  for places and upcoming events with all of those Pubky tags (`tags=`, `match=all` when several,
  `type=Place,Event`, or `type=Event&from=now-1d&sort=start` with `events`), keeping any other words
  or category as the text or OSM tag filter; digits-only `#4` stays plain text.
- Each source is asked both for the map in view and near its centre.
- Signed in, places the people you follow referenced on Pubky rank higher.
- Requests carry `User-Agent: PubkyMaps/<version>`.
- Either source failing never holds back the other. With both unreachable, the list says search is
  offline (the map's notice leaves search out), and pressing Search asks again.
- Each server list is used in order: the next server takes over on an error, a timeout or "too many
  requests" (see [Settings and servers](settings-and-servers.md#server-lists)).

## Results

- The same OpenStreetMap place from both sources is one result. A stop and the platforms, stop
  positions, poles and stops of the same kind with its name within 150 m are one stop, also when
  the stop's tag lists more values (`highway=bus_stop;crossing`, or `highway=crossing;bus_stop`,
  which is labelled "Bus stop" rather than "Crossing"); farther away they are rows of
  their own. When kept offline details tag a street-level stop with vehicle modes (`tram`,
  `light_rail`, `bus`, `monorail`, ...), the result row and saved recent search show that kind
  (`"Tram stop"` instead of `"Bus stop"`) without a new request.
- The list starts with a result. The places on screen come first, with no title; what you may have
  meant further away follows under "Elsewhere", which keeps at least five rows when there are that
  many. A list wholly on screen, or wholly elsewhere (the map goes to those), has no title.
- A row is the icon of the place's kind in a 40 dp tonal circle (with dedicated icons for
  caravan/motorhome sites, campsites and car parks), its name, for overnight/camping/motorhome
  places an optional first line showing the price (or `"Free"` / `"Paid"` when a tariff is long,
  keeping the full text on the place page) followed by small
  power hookup, fresh water and dump station icons where known, then one line of facts
  ("Café · 790 m · Open · Closes 18:00": its kind, how far it is from you in the active
  [Distance](settings-and-servers.md#map) unit, and whether it is open), optional EV charging or
  fuel facts ("2× CCS 300 kW · Fastned · Paid · Contactless", **"Plug not known"** where the source
  asked for plugs, or "Diesel, Petrol 95, LPG, AdBlue"; also on a place whose `amenity` is a `;`
  list such as `parking;charging_station` or `fuel;car_wash`, which gets its charger status and
  fuel prices too, and a car park first, such as `parking;charging_station`, keeps its price and icons line),
  and its address (repeating price, power, fresh water or dump labels is omitted when shown above). A place people referenced on Pubky has a small teal mark at the row's end, the
  badge such a place has on the map; TalkBack says "On Pubky". Fuel prices, EV/motorhome details,
  and facts wrap in full (`factsLine`, `keepFactSeparators`, `unbrokenFact` and `keepUnitSpaces`
  in `ui/FactsLine.kt` keep each dot at the end of its line and each number with its unit on
  results, recent searches and Overnight cards); a name takes up to two lines, and an address takes
  up to two lines (four from 130 % font), so at Android's largest font a row still shows its
  details and its town whole.
- The facts line says whether a place is open, and when that changes, when its OpenStreetMap element
  has opening hours kept by an [offline area](offline.md#place-details-without-a-connection):
  "Open · Closes 18:00" in green, "Closed · Opens Thu 10:00" in red.
  This works online too, as Photon's and Pinakes' answers carry no hours. Each answer's elements are
  looked up in the kept details before its rows show, so a row has its hours from the start.
  The line turns as the minute it names begins: at 18:00 the row says closed. As on the place
  page, a row is judged at the place's own time, not the phone's
  ([Places](places.md#what-the-page-shows)).
- While a search runs with nothing listed yet, four grey rows hold the results' place and
  cross-fade to them; TalkBack says "Loading…" once. Results already listed stay while the next text
  is asked.
- What is missing is said once, in one line under the results, or alone when there are none. It
  names no server software:

  | When | The line |
  | --- | --- |
  | Neither source answers | With a connection "Search is offline. Check the server lists in Settings.", without one "Search is offline. Check your connection.", in Offline mode "Search is offline: Offline mode is on" |
  | Neither answers, your offline maps do | "Search is offline: places from your offline maps" |
  | Photon does not answer | "Search is not answering: no addresses or streets", or with your offline maps "Search is not answering: places from your offline maps" |
  | Pinakes does not answer | "Pubky places are not answering" |
  | Live charger status does not answer (in Netherlands EV charging search) | "Live charger status is not answering" |
  | Nothing found | "No results for “…”", in **This area** "Nothing in this area matches “…”", in your offline maps "Nothing in your offline maps matches “…”", in offline maps that lack the required tag (such as `LPG`) "Your offline maps don't say who sells LPG" (or "Your offline maps don't hold those details"), when every site is shorter or lower than **My vehicle** "1 place here is too small for your vehicle" / "N places here are too small for your vehicle", for a kind of place "Nothing to list for “cafe”: the map marks any in view" (with the map further out than zoom 14: "Nothing to list for “cafe”: zoom in to see any on the map", tappable on the results) |
  | A search for events | Pinakes not answering: "Events are not answering. Check the server lists in Settings.", without a connection "Events need a connection. Check your connection.", in Offline mode "Events need a connection: Offline mode is on"; none found: "No upcoming events nearby", in **This area** "No upcoming events in this area" |
  | A `#tag` search | Pinakes not answering: "Pubky tags are not answering. Check the server lists in Settings.", without a connection "Pubky tags need a connection. Check your connection.", in Offline mode "Pubky tags need a connection: Offline mode is on"; none found: "No results for “…”" or "Nothing in this area matches “…”" |

- Cafés (a cup), bars and pubs (a glass), bakeries (a croissant), supermarkets (a cart), hotels (a
  bed), pharmacies and petrol stations have their own icon, the one their tile of the search page
  has; other places to eat (restaurants, fast food, ice cream) share the fork and knife. The map's
  badges for a kind of place use the same icons, as does a highlighted Pubky place whose map style
  has no icon for it ([Pubky places on the map](map.md)).
- Picking a result opens its place page and moves the map so the place is in the middle of the map
  the page leaves in view.

### The results over the map

Results show in the list and as pins with an icon of their kind.

- On a phone the list is a sheet at the bottom (`ui/MapSheet.kt`, the one sheet of the map) with
  three stops: its lowest shows the handle and the whole first result, then half the room under the
  search bar, then all of it. The handle, a 48 dp strip, and the list (by touch, trackpad pan or
  mouse wheel, settling to a stop once scrolling ends) drag it; a tap on the handle
  steps it. It does not close by a drag: the search bar's Back closes search.
- It opens at half. When there is nothing to list, it holds only the line saying so and the chips
  over it, and sits at its lowest stop, so the map above it stays in view. Results that come in
  later raise it to half. While the search still runs, and for a kind of place until the map has
  read the places it marks, the sheet stays where it is; a slide already on its way still ends at
  the stop it was going to. Once you drag the sheet or tap its handle, it stays where you put it.
- At the lowest stop the list is put back at its start, so the row shown is the first result.
- A picked result's row grows into the header of its place page. On a phone the place's sheet takes
  the results' place where it rests, without rising from the bottom edge again; Back slides it out
  and the results' sheet rises. On a wide screen search, the results and the place change inside
  the one panel beside the map.
- The sources of the listed results are credited in the map's Map data panel while results are on
  the map and under the results on a search page that covers the map; Settings → Map data names
  Photon with the map's other credits. Each listed row's source is credited: Photon for its rows,
  the map's credits for rows from the offline maps or the map's marks (also any row that shows
  opening hours or tags the offline maps keep for its place), OpenStreetMap for kinds of place from
  Overpass and for OpenStreetMap places people referenced on Pubky, a fuel station's price feed,
  Overture and live charger feeds for theirs. Rows with no source to credit (typed coordinates,
  Pubky web pages) add none. Rows from a downloaded region listed while Photon still loads credit
  the map, not Photon. A fuel station or live charger opened again from the recent places, which
  comes without its prices or status, is credited with the fuel price or charger servers' credits.
  A feed's own credit is shown only with a name and a web (`http(s)`) address; a fuel feed that
  names anything else is credited with the fuel price servers' credits instead.
- The pins fade in and settle 8 dp down into place in 200 ms when the results come on the map
  (the first pins of a search, and each time a phone's search page uncovers them). The picked
  result's pin is larger, on a ring that grows in under it in 250 ms.

### Motion and TalkBack

| What changes | How it moves |
| --- | --- |
| Search opens or closes on a phone | The bar grows into the page and back (`Motion.spatialSlow()`, about 450 ms) while their contents cross-fade |
| The page's tiles | Each fades in and grows from 92 %, 20 ms after the one before |
| Rows join, leave or move | They fade (`Motion.effects()`) and slide into place (`Motion.spatialFast()`) |
| A result is picked | Its row grows into the place's header (`Motion.spatialSlow()`); the sheets or panels cross-fade |
| The results' sheet | As every sheet of the map ([Place pages](places.md#layout)) |

With Android's "Remove animations" each of these shows its end state at once. TalkBack announces
the search page ("Search") and the results ("Search results") as panes; the sheet's handle says
"Collapsed", "Half open" or "Open" and has the actions Expand and Collapse. On the results, the status
line under the list is a polite live region, so TalkBack reads updates such as zooming in to see
marks on the map without interrupting while you type.

### This area, Everywhere and filter chips

The chips in a horizontal row over the list narrow it to **This area** (only what is in view),
widen it to **Everywhere** (the best matches wherever they are, as one list), or filter it by type
(**Places**, **Events**) and Pubky tags (`#coffee`, `#brunch`). Where the chips do not all fit (a
motorhome search's filters on a phone, or a large font), the row scrolls sideways and fades out
towards a side while more chips follow there, as the Overnight filter row does. A chip that
keyboard focus moves to scrolls in clear of the fade, in both rows.

- **This area** and **Everywhere** do not ask again and do not move the map. The pick holds until
  search closes. A search for a kind of place lists **This area** without a tap (see
  [A kind of place](#a-kind-of-place)).
- **Places** and **Events** show when the list holds both places and upcoming events (such as a
  `#tag` search) or while one of them is picked; **Places** filters to places (`type=Place`) and
  **Events** asks Pinakes alone for upcoming events (`type=Event&from=now-1d&sort=start`).
- Tag chips come from Pinakes' tag counts (`facet=tags`) for the current results, up to five
  suggestions besides any picked chips (and up to three tags in all, typed `#tag`s included).
  Tapping a tag chip or **Events** re-asks Pinakes alone (`tags=`, `type=`), and **Places**
  re-asks with `type=Place` (Pinakes alone when `#tag` is in the bar), without moving the map;
  chips stay across **Search this area** and reset when you change the text or close search. While
  a tag or **Events** filter chip is picked, category searches do not add untagged map badges to
  the list.

### Search this area

Move the map with results open and **Search this area** shows under the bar, as the map's notice
chip ([Map](map.md#notices)). Its tap asks again for the new view and leaves the map where you put it;
for a kind of place (including the Overnight view), cards, rows and pins stay limited to places in
the area searched even while slower sources still answer or when none are there, dropping any
Overnight focus outside it while keeping one inside, and the map never moves on its own (including
when toggling filters or closing **Add a spot**). In the Overnight view, an empty area shows one
card **"No places to stay in this area"**, with **`"Show nearest: <name>, <distance>"`**
(name alone when location is unknown) when a nearby spot elsewhere is known; only tapping that
button moves the map.
It takes the place of a lower notice (a missing service, an update), waits under the download chip,
and shows 8 dp under "The map could not load". With the results sheet raised to full height the chip
is under it, and TalkBack skips it there.

The empty card says "No places to stay in this area" only when the places to stay could be read:
online when Pubky places and map places did not fail, offline when the offline maps answered. With
one of them down, the card names that outage instead ("Pubky places are not answering", "Map
places are not answering") and keeps **Show nearest**. A filter or **This area** / **Everywhere**
tapped before the new area answers lists the places already found again for the new area. Whether
the text is a kind of place is decided with the new area's languages: "apotheke" stays in the area
in Berlin but is searched as a name in Tokyo, "薬局" the other way round.

### A kind of place

A search for a kind of place ("cafe", "restaurants", "apotheke", "farmacia", "薬局", "ATM", "toilet")
matches words and phrases naming a kind in the phone's language, English, or the official
language(s) of the country in view (using OpenStreetMap iD preset translations and bundled country
language boundaries), beside English extra words such as "ATM" and "toilet". It queries Overpass
and downloaded offline areas/regions by OpenStreetMap tag in addition to Pinakes (`category=<key>/<value>`),
Photon, and the base map's tiles, and marks every place of that kind in view beyond the list's pins.
Downloaded regions and downloaded areas also find a place by any value of a `;` list (`restaurant;cafe`
is a café and a restaurant); Overpass finds only a place whose tag is that value alone.

- Places of that kind in view come first, then the nearest nearby places (`85%` distance + `15%`
  Pubky collections); Overpass queries from the map's centre outward (300 m, 1 km, then the box)
  and keeps the nearest 200 places (when a busy server stops early after finishing an inner ring,
  the finished rings are kept for that search without caching the partial answer); name-only matches
  follow, while far matches (beyond the local
  radius) appear only under **Everywhere** (except a Photon settlement such as a city or town whose
  whole name equals the typed word, which stays in the list). A place counts as a settlement by
  Photon's type or by any value of its `place` tag (`place=hamlet;village`).
- For EV charging (`charging_station`) and petrol station (`fuel`) category searches, Overpass and
  kept offline details also carry plug counts and output power (`socket:*`, `socket:*:output`),
  fuel types (`fuel:*` including `lpg` and `adblue`), `operator`, `fee`/`charge`, and `payment:*`
  tags into the search list (and along-route search) and onto the opened place page while the card
  loads or when Pinakes has no card. Inside the Netherlands, EV charging category searches,
  charging along-route searches, and opened charger pages also fetch the country's live availability
  feed (`Service.ChargerStatus`, NDW Open Data, cached in memory for 5 minutes on Wi-Fi or 15
  minutes on metered networks, rechecked across server-list edits (and dropped if its server is
  removed), revalidated with the `ETag` or `Last-Modified` of the server that sent it, released under Android memory pressure, and skipped in Offline mode
  except to read cached data — never loaded for plain name searches), show live counts (`"4 of 6
  available"`, with check time `HH:mm` past 5 minutes or `"Old"` past 30 minutes), fill in missing
  plug and operator summaries, credit `NDW Open Data` in Map data when shown, match OpenStreetMap stations
  1-to-1 off the main thread without re-matching on chip toggles, include unmatched NDW stations in
  the searched box, and never request the feed for points outside the Netherlands. Charging station searches also offer **Plug** (`Any plug`,
  `CCS`, `Type 2`, `Type 2 cable`, `CHAdeMO`, `Tesla Supercharger`, `Schuko`, `CEE blue`, `Type 1`,
  `CCS1`, `NACS`), **Min kW** (`Any power`, `11+`, `22+`, `50+`, `100+`, `150+`, `300+ kW`), and
  (when live charger status is available for any station in the list) **Available now**
  dropdown/filter chips that filter results
  and the visible list locally without re-asking Overpass. Petrol station searches (`fuel`) and
  named fuel station results in supported countries (`fr`, `es`, `it`, `at`, `pt`, `si`, `hr`, `dk`,
  `lu`, `be`, `is`, `mx`, `tw`, and Western Australia in `au`)
  also attach official fuel prices off the main thread from a per-country spatial grid, matching
  OpenStreetMap stations 1-to-1 by distance and brand (without repeating OpenStreetMap fuel grade
  names underneath the price line while keeping operator/payment facts) and adding
  unmatched feed stations in view as their own pins. They offer a **Cheapest** chip and a **Fuel** grade
  dropdown chip (`Diesel`, `Petrol 95`, `E10`, `Petrol 98`, `Petrol 91`, `Petrol 92`, `Petrol 87`, `LPG`, `CNG`, etc.) when at least one
  station in the results has a real station-level pump price (remembering the last picked grade on
  the phone for ambient [map fuel price pills](map.md#fuel-prices-on-the-map); a number names Petrol 91 only
  with its fuel word, `ULP`, `ULP91`, `unleaded 91`, `petrol 91`, `octane 91` or `RON 91`, or `premium` where Petrol 87
  coexists, and only where a station sells it, so a postcode or road number such as `91000` or `N91` picks no
  grade; Petrol 92 matches `92無鉛`, qualified `92`, or `92` beside petrol station words where Petrol 92 or 91 is sold; similarly Petrol 87 matches `magna`, `regular`, or qualified `87` only where sold, and Petrol 95 and 98
  match as fuel words, such as `super 98`, `SP95`, `Euro 95`, `sin plomo 95`, `98 octane`, `95 unleaded`,
  `98 super`, `95 gas` or `E5`, or as the number alone beside words for petrol stations or "near me"
  (`95 near me`, `fuel 95`, `Tankstelle 98`), so `98000 Monaco`, `A95`, `I-95`, `I 95 gas`, `Shell Route 98`,
  `Rua Augusta 95 SP` or `95 Gas Street` picks none; `unleaded`, `petrol`, `essence`, `gasolina`, `sin plomo`,
  `sans plomb` or `bleifrei` without a grade pick the **My vehicle** petrol grade where it is sold, else the regular
  petrol: Petrol 87 in Mexico, Petrol 91 in Western Australia, Petrol 92 in Taiwan, else Petrol 95 or E10; `ULP` without a number or
  `premium` (`ULP`, `ulp Perth`) is Petrol 91 wherever a station sells it, whatever the car (it is that grade's name
  in Australia), and elsewhere reads as `unleaded`; `ULP 98` and `95 ULP` are that grade, and `PULP`, `premium unleaded` or `premium ULP` pick Petrol 95, except in Mexico, where `premium` is Petrol 91; any space, also a no-break one, counts as a space between fuel words, and a fuel word with a number or a second word (`super 98`, `sans plomb`, `ULP`) ends only where the word ends in any script, so `sans plombé` is no `sans plomb`), re-sorting before
  truncating to the 15-result list without re-matching or extra network requests; Luxembourg (`lu`) and
  Belgium (`be`) show their official legal maximum prices as `"At most: …"` when a station has no own
  station-level price and Taiwan (`tw`) shows CPC Corporation's official retail list prices as `"CPC list: …"`
  only on stations whose `brand`, `operator`, or `name` matches CPC (`CPC`, `中油`, `台灣中油`, `臺灣中油`,
  `中國石油`), while non-CPC and unbranded stations show no price and no missing-price message (filtered by known `fuel:*` tags when present, respecting `addr:country` first
  and withholding country-wide prices within 3 km of another country when `addr:country` is absent, while
  sorting country-wide-only stations after real pump prices under **Cheapest** and never enabling
  **Cheapest** alone); from zoom 13 on
  the map, stations with a fresh station-level price for the active grade draw one-line price pills (`€1.679`,
  `13.49 kr`, `232.1 ISK`, `A$1.677` or `MX$23.99` with a pump icon, scaled up to `1.3x` font scale and capped in size; no price pill when
  the searched or vehicle fuel has no prices in the feed) with the cheapest station in view (compared
  across currencies) highlighted in the app's primary colour and cheapest pins plus the picked pill
  taking part in symbol placement over pricier and unpriced stations (below zoom 13 all pins keep
  overlapping); prices older than their source's rhythm show `(Old)` in the list and leave pins
  within a minute on the map, active fuel searches update when **My vehicle** changes, **Map data**
  keeps naming the price feed while priced pins remain on the map (including when a station is
  tapped), and stations without loaded prices keep their OpenStreetMap details with no missing-price
  message.
  When a plug, power or **Available now**
  filter omits stations that lack live status or plug/kW tags (`"No available charging stations
  in this area"` or `"No available charging stations match your filter"` when nothing matches
  **Available now**, excluding stations whose OpenStreetMap tags already rule out a selected plug or
  power filter), one short line under the list (`"N more without plug or power data"`, `"N more
  without live status"`, or `"N more without live status or plug data"` — hidden when **Available
  now** is active and the live status feed could not be reached) shows
  how many were hidden, and tapping it appends them after the matching results (empty filter
  messages appear before `"Pubky places are not answering"` when Overpass or offline maps answered).
- If an EV plug is saved in **Settings → My vehicle**, charging station searches pre-select its
  **Plug** chip (clearing the chip keeps all plugs until you clear or change the query); if a fuel
  type is saved there, fuel station searches rank matching stations higher without hiding others.
- Motorhome searches (`tourism=caravan_site`, `tourism=camp_site`, `amenity=sanitary_dump_station`,
  `amenity=water_point`) match specific motorhome and campervan terms (`Stellplatz`, `Wohnmobilstellplatz`,
  `aire de camping car`, `aire de service`, `area sosta`, `area autocaravanas`, `camper stop`,
  `rv park`, `rv site`, `dump station`, `camper service`, `campervan`, `motorhome`, and
  `campsite`/`camping` for campsites) while leaving
  general words such as `caravan`, `camper` or `fresh water` as plain name searches, and carry
  motorhome access, power supply, fresh/drinking water, dump station, max length, max height (not on
  the row of a car park or petrol station that says nothing else for motorhomes), season and fee
  into search result rows and opened place pages. Searching for `LPG` (`autogas`, `GPL`, `GLP`)
  narrows `amenity=fuel` queries in Overpass and offline regions/areas by `fuel:lpg=yes|only`
  (a station whose list also says `no`, such as `yes;no`, is not an LPG station),
  skips asking Pinakes for all petrol stations by category, hides base-map tile fuel badges that
  lack LPG tags, and reports `"Your offline maps don't say who sells LPG"` when offline maps lack
  kept `fuel:lpg` details.
- Search **Overnight** (also `overnight stay`, `overnight parking`, `overnight stop`; `Übernachten`
  when the phone or map language is German; `aire`/`aires` in French) to see motorhome sites,
  campsites (except `access=private|no`, `motorhome=no`, `caravans=no` or `caravan=no`; a campsite
  that says nothing stays in), and car parks that allow motorhomes to park (`motorhome=yes` or
  `designated`, except `access=private|no|customers`, `overnight=no` or `camping=no`; a car park
  whose `motorhome` list also says `no`, such as `yes;no`, or that says nothing about motorhomes
  is left out from every source including Pinakes and active `#tag` filters, and offline a region or area
  lists a car park only when its kept details carry that tag). List rows and search pins draw
  each place's own kind icon (motorhome site, campsite or parking, also when `tourism` or
  `amenity` is a `;` list such as `caravan_site;camp_site`, where category labels take the first
  tag, **No campsites** excludes any site carrying `camp_site`, client-side category matching, tag
  admission rules (including Pinakes admission and `;`-delimited fact values) and Overpass CSV
  parsing evaluate every value in the list, as do downloaded regions and areas, while Overpass and
  map-tile tag queries ask for exact single tag values, and the Motorhomes map layer prioritizes caravan sites over campsites), show price or `"Free"` and
  small power, water and dump icons on the first line where known (short prices inline, long tariffs
  shown as `"Paid"` while the full text stays on the place page), and hide overnight/camping
  sites whose OpenStreetMap `maxlength` is shorter than the length in **Settings → My vehicle**, or
  whose `maxheight` (such as a car park's barrier) is lower than its height (sites with no,
  unparseable or mixed `maxlength` or `maxheight`, or a `maxheight` of `below_default` or `no_sign`,
  stay in). Only places to stay or stop with the vehicle are checked (motorhome sites, campsites, car
  parks, dump stations, water points, also in a `;` list such as `parking;sanitary_dump_station`, and
  rest areas, motorway services and farms with `motorhome=yes|designated|permissive`): a road,
  building, shop or petrol station the search finds by its name stays in whatever its `maxheight` or
  `maxlength` says, also with `motorhome=yes`. Overnight, motorhome and campsite
  category searches (and free-text searches, also along a route, whose listed results are all
  overnight sites, a site tagged `caravan_site;camp_site` among them) also offer
  **Free**, **Power**, **Water**, **Dump**, **Toilets** (`toilets=yes`, also for customers),
  **Showers** (`shower=yes|hot|cold`, also for customers), **Dogs allowed** (`dog=yes|leashed|unleashed|designated|permissive`;
  a café's `dog=outside` is no pitch for a dog), **Laundry** (a washing machine, `washing_machine=yes`, also
  seasonal, limited, for a fee, a count or for customers, or `laundry=yes|self_service|machine|customers`; a hand-wash
  `laundry=sink` is none), **Open now** (places open now by `opening_hours`
  unless out of season, or in season by `seasonal` when no `opening_hours` are given, using the
  place's own time zone and hemisphere, excluding closed, out-of-season, unreadable or untagged
  sites; tapping **Open now** finishes loading bundled time zones when needed and re-filters),
  **Open all year** (`seasonal=no`, or `opening_hours=24/7` with no `seasonal`; a site whose tags
  say nothing about toilets, showers, dogs, a laundry or the season is left out by those filters; the season
  values are those the place page reads as "Open all year", such as `year_round`),
  **Nature** (stay spots most of whose answered stays say `In nature` and OpenStreetMap campsites tagged `backcountry=yes|designated`; when stays could not be read online it says `"Can't reach stays on Pubky for Nature"`) and
  **No campsites** (omitted when searching strictly for campsites) filter chips that narrow the
  results locally without extra server calls while hiding untagged base-map badges and clear when
  switching to **Events** or a `#tag` (when all in-view results are filtered out, the list falls
  back to nearby matches or reports `"Nothing in this area matches …"` / `"No overnight places
  match …"`; offline, when the offline maps hold none of the tags a chosen **Power**, **Water**,
  **Dump**, **Toilets**, **Showers**, **Dogs allowed**, **Laundry** or **Nature** filter reads, such as an area saved before
  showers were kept, the line says so instead: `"Your offline maps don't say which sites have
  showers"` or `"Your offline maps don't say which sites are in nature"`, also along the route). The map marks only the motorhome
  sites of its base tiles (the tiles hold no motorhome tags); the list and its pins have the
  campsites and car parks too, with the same motorhome details as other motorhome results. Tapping
  **Overnight** on the search page opens the dedicated Overnight map view directly from the map:
  instead of a draggable results list, pins show price (`"Free"`, short fee, or `"Paid"`) or kind,
  a single horizontal row of 48 dp filters (**Free** as a round-ended pill, plus icons for
  **Power**, **Water**, **Dump**, **Toilets**, **Showers**, **Dogs allowed**, **Laundry**, **Quiet** (a moon), **Nature** (trees), **Open now**,
  **Open all year**, **No campsites**, each named for TalkBack and on a long press) sits under the bar on a
  phone and beside it on a wide screen (all in view on a landscape tablet); where they do not all
  fit it scrolls sideways out to the screen's edge, fading out towards a side while more filters
  follow there (the fade shrinks to nothing as you reach the row's end), and a
  swipeable bottom card shows each spot's photo (from cached place data or Pinakes; until it is
  known, or when there is none or it fails to load, a tile with its kind icon in the photo's place,
  so the card keeps its size when a photo comes late or fails), name, star rating (from cached reviews or saved ratings, or from Mangrove once
  after resting for one second on a card you swiped or tapped to — never on the unchosen first
  card), price or kind, distance, service icons, opening status, max length and max height, and a **Directions**
  button into route planning when the spot has coordinates (three taps from the idle map), with a
  muted status line above the card when Pubky places, map places, or offline search sources leave
  results incomplete. Tapping the card opens its place page, and tapping a pin or swiping cards
  focuses that spot and moves the map to keep it in view (unlike **Search this area**, filter
  changes, slower source updates, or closing **Add a spot**); once a first card is shown, it stays
  in view while slower sources add nearer spots ahead of it, until you swipe, tap a pin, filter it
  out, or run another search.
  A name with a word too wide for the room beside the photo (such as "Wohnmobilstellplatz" at a
  large font), or a name that would need more than the card's two lines there (three at a large
  font), goes above the photo on the card's whole width, where it has more room; the same name goes
  above the tile that stands in for the photo.
- **Add a spot**, a round button with a pin and a plus above **My location** in the Overnight view,
  is for a place to sleep that the map does not have. It puts a red pin in the middle of
  the map, and the bar says "Move the map to put the pin on the spot" with **Back**; the filters and
  the card make room for **Pick this spot**. Move the map under the pin (or tap **My location** to
  bring the pin to where you are), then tap **Pick this spot**: the point's page opens, the same
  page a long-press opens, with **Slept here** and **Add a missing place**
  ([Places](places.md#dropped-pins); from here the latter lists the overnight place types first,
  [OpenStreetMap account](osm-account.md#adding-a-missing-place)). The page opens over the Overnight
  view as a result's page does, at the zoom you chose, with the pin moved into the map the page leaves, and closing it brings
  the view back with its filters and card.
  While the pin is placed, a tap or long-press on the map or on a foraging pin opens nothing, no
  result's pin is drawn as the chosen one and **Search this area** is not offered. Back or the bar's
  **Back** goes back to the Overnight view; a panel open over the pin (such as Layers, Offline,
  what is missing or Map data) closes first. Leaving the view takes the pin away, and so does a page that
  opens meanwhile, such as a place from a link: that page shows.
- An Overnight, motorhome or campsite search of the map in view also lists the spots people logged
  a **Slept here** stay on that no map has, such as a quiet lay-by: a row, pin and card named
  **Stay spot** with a bed icon and how many stays it holds ("2 stays"); a spot Pubky places list
  themselves is one row under the name they give it (if any), with the same stays. Its Overnight card also
  has the mean of the stays' stars with how many gave any when more than one ("4.3 (2)"), the
  newest night slept there ("Last stay 30 Dec 2026"), how quiet, how level and what surroundings it has as most stays
  that said so said ("Quiet", "Some noise" or "Noisy"; "Level ground" or "Sloped"; "In nature" or "Town or road"; a tie goes to
  the newest answer) and the photo of the newest stay that has one, all read from the same Posts
  with no request of their own. **Quiet**, offered where the search lists stay spots (an Overnight,
  motorhome or campsite search of the map in view and the Overnight view; not along a route, nor
  for a name whose results are all overnight sites), keeps the stay spots most of whose
  stays said "Quiet": maps say nothing of noise, so it lists no OpenStreetMap site, and when the
  stays could not be read (offline, also over map places kept from an earlier search, or a Pubky
  server that did not answer in time) it says
  `"Quiet comes from stays on Pubky, which need a connection"`. They come before the photo and stars
  the card has from elsewhere (the place's cached page, Mangrove), and with stars from its stays
  the card asks Mangrove for none.
  Its page has those stays
  and **Slept here** for yours ([Places](places.md#dropped-pins)). Such a spot is a bare `geo:`
  point among the most active Pubky places of the view (Pinakes, up to 500), read only when it is one of
  the first 10 there: Nexus is asked for their Posts (one request for all, then the newest 20
  replies and photo posts of each spot that has any, 4 spots at a time), and only a Post exactly as
  the app writes a stay counts. The spots are added once Pinakes' own places in view are shown,
  so a slow Nexus holds none of them back: the rows, tag chips, map framing and offline answer come
  as they do without spots. While the spots are read the list still counts as searching, so a view
  with no campsite says "nothing found" only once they are in; the search waits for them at most
  8 seconds, and spots that cannot be read add no line of their own. A card you chose or the first
  card already shown in the Overnight view stays when a spot comes in. A stay spot says nothing of
  fees, services or hours, so **Free**, **Power** and the other filters except **Quiet**, **Nature**
  and **No campsites** leave it out: with one of them on no spot is asked, and taking the last
  such filter off asks for them then.
- Kinds that are often unnamed on OpenStreetMap (`atm`, `toilets`, `drinking_water`, `bench`,
  `post_box`, `recycling`, `parking`, `bicycle_parking`, `charging_station`, `caravan_site`,
  `sanitary_dump_station`, `water_point`, `shelter`,
  `picnic_site`, `information`, `viewpoint`) include unnamed nodes, ways and relations, naming them
  from their `brand`, `operator`, or category label.
- The marks are smaller red badges with the kind's icon. They need no request, so they also show
  offline in a [downloaded area](offline.md).
- Where they crowd, the better-known places stay and the others show on zooming in.
- Bookmarked places and highlighted Pubky places keep their own marks, and are in the list only
  when Pinakes, Overpass, Photon, or offline search lists them.
- Tapping a badge opens that place as a result; closing its card goes back to the list and its
  badges.
- The list has only the places in the area searched, as if **This area** were picked, once it has
  one there: a result in view or a badge. The chips show when that leaves places elsewhere out, or
  when far matches were omitted for **Everywhere**. While the map's badges in the area have not
  been read yet (for up to three seconds after the sources finish), or once **This area** has a
  badge in view, the map does not zoom out to places elsewhere. With nothing in the area once the
  map's badges have been read or that wait ends, an initial search lists the nearby places elsewhere
  and the map goes to them; they stay listed when a slower answer or a badge then finds one in the
  area, and the map stays where it is. **Search this area** on a kind of place stays in **This area**
  even when nothing is there until **Everywhere** is picked or **This area** is unpicked.
- Unpicking **This area** lists those elsewhere too until the text is searched again (also with
  **Search this area**). **Everywhere**, or **This area** tapped, holds as any pick does.
- The badges in the area searched are also in the list, after the close or Pubky-referenced results
  there (non-Pubky Photon matches farther than 500 m from the searched centre are ordered by distance
  with the badges so closer badges come first, and before "Elsewhere" when the list has results
  elsewhere), nearest the middle of the map first, up to 30.
  They have no address, as the tiles give none. **Everywhere** lists only the results.
- The list gains the badges the map draws as it fits the results, until it lists 30, and keeps
  them when you move the map or pick a place; **Search this area** lists the new view's.
- The text is a kind of place only when it is the whole text: "cafe odeon", "Tokyo Tower",
  "10 Downing Street", and "Torstrasse 100" search for one place or address.
- A search for a kind of place does not open a lone result at once, unlike a search for a name.
- With nothing to list, not even a badge, the list's line says the map marks any in view. With the
  map further out than zoom 14, where its tiles hold few or no places of a kind, it says to zoom in
  to see them on the map instead, and changes as you zoom. On the results (the sheet or the panel
  beside the map) tapping that line zooms the map past 14 around the middle of the map you see (or
  in place on a phone while the sheet leaves the screen's middle clear or covers the map at full
  height; when raised over the middle with room above it, around the middle of that uncovered
  space), so the places of that kind are marked there; on a phone the sheet's lowest stop shows the
  line whole.

### Events

Tap **Events** on the search page, or type "events" (or "event", "upcoming events"), to list the events
people referenced on Pubky around the map, soonest first: concerts, meetups, talks, with a place
and a start time.

- Only Pinakes is asked, for the events (`type=Event`, with its kinds such as concerts) around the
  map's centre and in view, from a day back (`from=now-1d&sort=start`), up to 30 each. Events that
  are over are left out: those past their end time, or three hours past their start when no end is
  given. An event that began more than a day before is not listed, even while it runs. Photon and
  the offline maps are not asked, as they would list places named "Event". Pinakes not answering is
  not search missing on the map's notice; the list says it.
- The places in view come first, then "Elsewhere", as for any search; within each, the soonest
  first. **This area** and **Everywhere** work as for places.
- A row has the calendar icon, the event's name, when it is in the zone its card names (else the
  place's own clock, else the phone's: "Now", "Now, until 22:00", "Tomorrow, 19:00–22:00", "Wed 16 Dec, 20:00–00:00", an evening ending before 06:00 as
  "Today, 22:00–02:00", "Sat 19 Dec, 10:00 – Sun 20 Dec", the year added from 300 days ahead,
  "Ended" once it is over while the list is open), how far it is, and the service it is listed on
  ("Meetup", "Songkick"). The line turns each minute. The map pins it with the same icon.
- Tapping a row opens the event's page from its Pinakes card, never its venue's page, also when
  the card links the venue, keeping the row's timing while the card loads or if it cannot be read. The page says when the event is, whether it was cancelled or postponed,
  and its venue ([the place page](places.md#what-the-page-shows)). Search leaves a lone event in
  the list, and closing its page goes back to its row.
- Only the word as the whole text asks for events: "events zürich" searches for places. An event
  without a point (a calendar's holidays) is on no map and is not listed.
- Events need a connection; offline the list says so.

## Coordinates and codes

Coordinates (`47.37, 8.54`, `47°22'N 8°32'E`), `geo:` URIs and plus codes open a pin without any
request. A `geo:` URI whose `q=` holds coordinates in any of these forms or a plus code is that
point too, also with a label after it in brackets (`q=8FVC9G8F+6X(Home)`, `q=47.37N+8.54E(Home)`),
which names the pin. A full plus code keeps its `+` there (`geo:0,0?q=8FVC9G8F+6X`, also
`q=8FVC9G8F+` with nothing after it, as in the bar: its area of about 275 m), or may carry a
space in place of `+` (`q=8FVC9G8F 6X`, `q=8FVC9G8F%206X`, when its first eight characters include
a letter). In a short one write the
`+` as `%2B` (`q=9G8F%2B6X`): a URI's `+` is a space, and `q=3584+CX` is a postcode, searched when
you press Search.

A short plus code (`9G8F+6X`) is placed near the map's centre. With a town after it, as Google Maps
copies a plus code (`9G8F+6X Zürich`, `9G8F+6X, Zürich, Switzerland`), or before it (`Zürich 9G8F+6X`,
`Zürich, Switzerland, 9G8F+6X`, also with the country or a label after the code: `Zürich 9G8F+6X,
Switzerland`, `Zürich 9G8F+6X (Home)`), also in a `geo:` URI's `q=` with the `+` as `%2B` and with
or without a label (`q=Lugano+2X32%2BXJ(Home)`), it is placed near that town: only the town is
looked up, with Photon, or in your offline maps when Photon is not answering, and the code itself
never leaves the phone. A full code with a town after or before it
(`8FVC9G8F+6X Zürich`, `Zürich 8FVC9G8F+6X`, `Zürich 8FVC9G8F+6X Switzerland`, also in a `geo:` URI's
`q=` with its `+` typed or as `%2B`: `q=8FVC9G8F+6X+Zürich`, `q=Zürich+8FVC9G8F+6X+Switzerland`), or
with only its postcode (`8FVC9G8F+6X 8001`), is the code's own point, with no lookup. A code with a
label after it (`9G8F+6X (Home)`, `8FVC9G8F+6X (Home)`) is its point with that label, in the bar as
in a `geo:` URI.

The town is looked up once it has 3 characters. While you type, the pin shows only for a place named
exactly as the town typed so far (`Zurich` finds Zürich, `Zür` shows nothing yet); Search takes the
first town found, else the first answer. With no town found Search says so: "No town “Atlantis”
found to place the plus code 9G8F+6X.", or, when search is not answering, that the town cannot be
looked up and that searching the code alone places it near the map's centre. Photon is the only
server a town is asked of, so when Photon does not answer (also when your offline maps place the
code), pressing Search asks Photon again and opens the point once Photon or your offline maps
answer.

Degrees, minutes and seconds open their pin once the first coordinate is whole: `47° 22` and
`47°22'1` are still being typed (a bare number of up to 2 digits after `47°` is its minutes, after
`47°22'` its seconds), so no pin at 47, 22 or 47.37, 1 shows on the way. The first coordinate is
whole with a hemisphere letter, its seconds or decimals (`47°22'12" 8`, `47° 22.5' 8`), or with a
comma or semicolon after it; a second number with a sign, 3 digits, a degree sign or a hemisphere
letter is the longitude (`47°22', 8`, `47° -8`, `-33° 151`, `47° 8°`, and `47°22'N 8` on Search).
One number is never split into two coordinates: `47°` is no point at 4, 7, nor `47.37698.54` one at
47.3769, 8.54. A sign right after a digit joins a range, not two coordinates: `12.05-14.30`
(opening hours) and `1.5-2.5` are searched as text, also as you type once the sign is typed. Write a
space or a comma before the longitude's sign (`47.37 -8.54`, `47.37,-8.54`).

A latitude with its hemisphere letter after it, then a longitude with no letter and no sign
(`40.446 N 79.982`, `47°22'N 8`), shows no pin and asks no server while you type: its ` W` or ` E`
may still follow, and without it the longitude reads as east, so `40.446 N 79.982` would show a pin
in China on the way to Pittsburgh. The pin shows once the letter is typed; Search opens it as it is,
east of Greenwich. The same holds for such a point at the end of a `geo:` URI's `q=`.

Text that may be the start of coordinates or of a plus code is not searched as you type, also when
you pause: digits with a decimal point, a comma, a semicolon, a degree, minute or second sign or a
leading `+`/`-` (`47.37,`, `47.37, 8.`, `47°22'`, `-33`), and 3 to 8 plus-code characters with a letter
(`9G8`, `CFG`, `8FVC9G`), also a whole code with the comma before its town (`8FVC9G8F+6X,`) or with
a postcode after it, before its town (`9G8F+6X 8001`, `9G8F+6X 00-950`; in a `geo:` URI's `q=` a short
code's `+` as `%2B`): the town is looked up from its first letter on. A code edited before its town
(`9G8F+6 Zürich`, `9G8+6X Zürich`), before a label (`9G8F+6(H`, `9G8F+ (Home)`, `Zürich 9G8F+6(Ho`;
text after the label's `)` on a code alone is searched as you type), or after its town with text after it
(`Zürich 9G8F+6, Switzerland`), waits too. Typed after its town, a code waits from its 4th
character (`Zürich 9G8F`) until it is whole (`Zürich 9G8F+6X`), also with a comma after it; the town
and the code's first 3 characters are searched as you type until then, as house numbers and the end
of a postcode look the same (`Musterstraße 23c`, `London EC1V 9HX`). In a `geo:` URI's `q=` a short
code with a town and its `+` as typed (`q=Zürich+9G8F+6X`, `q=9G8F+6X+Zürich`,
`q=Zürich+9G8F+6X+Switzerland`) waits for Search, as the code does alone, and a full code typed
past a space (`q=8FVC9G8F 6`, `q=8FVC9G8F%206`, `q=Zürich 8FVC9G8F 6`) waits too. The same holds for the text after `q=` in a `geo:` URI you type, also
while a percent escape is not typed to its end (`q=47.37%2`, the start of `%2C`, a comma, or
`q=47%C2`, the start of `%C2%B0`, a degree sign) and while a label is typed after it: a short plus
code with its `+` as typed (`q=9G8F+6X(Ho`) or any start of a point before the `(` (or `%28`) waits for Search
(text after the label's `)` is searched as you type), and
`geo:0,0?q=47.37,8.54(Ho` or `geo:0,0?q=8FVC9G8F+6X(Ho` already shows the point. Press Search to look such text up as a name.
Some road names, postcodes and short words are made of plus-code characters (`M25`, `WC2H`,
`3584CX`, `CHF`): they also wait for Search, also as the last word from 4 characters on
(`London WC2H`) until you type the next one. Whole numbers (`8001`) and other words (`E35`, `N47`,
`A12`) are searched as you type, so a plus code that starts with digits only (`2222+22`) is searched
until its first letter or `+`.

When you pause on such text as long as a search would wait (300 ms), the list says what to do
instead of staying empty: "Press Search to look up “WC2H”". The line goes as soon as you type more
than spaces, clear the bar or press Search. A `geo:` URI
the app cannot read gets no line, as Search does nothing with it.

## Recent searches

Recent searches stay on the phone. Clear them in Settings → Privacy → Clear search history.
The route panel's search for an end of the route
([Another start or destination](directions.md#another-start-or-destination)) lists the same recent
searches, and a place picked there is one of them.

A recent search's row has a result row's shape with the history icon: a place's kind and distance,
then its address; a text alone has one line. Its name takes up to two lines, its category and
distance wrap in full, and its address takes up to two lines (four from 130 % font), so at
Android's largest font a usual address keeps its town. A long press opens a menu with **Remove
from recent searches**; only TalkBack's action removes it at once.

## Ranking

`SearchRanking` ranks the merged answers by text match, distance, each source's order, prominence,
preferred fuel from **Settings → My vehicle** on `amenity=fuel` searches, and Pubky collections. A
landmark (a museum, a peak, a town) ranks higher and a stop or signpost named after a place lower; a
tag that lists several values counts each of them, and a landmark value wins, so
`tourism=museum;information` is a museum and `highway=bus_stop;crossing` a stop. The
ranking is checked against a fixed Zürich query set with recorded answers
(`shared/src/commonTest/fixtures/search/`, refreshed by `scripts/search/record-fixtures.py`).

## Search without a connection

When Photon cannot be reached, and in [Offline mode](offline.md#offline-mode), search answers from
what is on the phone: the search files of your downloaded regions, and the named places of your
custom areas.

| | A downloaded region | A custom area |
| --- | --- | --- |
| Where the places come from | The region's search file, built with its map from the same OpenStreetMap data | The area's zoom 14 map tiles, read on the phone |
| Named places | Every named place of the region | Those the tiles draw |
| Streets | One row for a street in each town it passes through | A piece per tile, the pieces near each other as one row |
| Addresses | By street and house number | None |
| Other names | "Geneva" and "Genf" find Genève | The name on the map only |
| A place's address line | Its street address where OpenStreetMap has one, else its district and town | Its district and town |

### A region's search file

A region's search file (`<region>.search.db`) downloads with the region and is checked, updated and
deleted with it ([Downloading a region](offline.md#downloading-a-region)). The app opens it
read-only at the first search or place page that needs it.

- **Places:** every named place of the region with what it is ("Café", "Peak", "Street"), its
  point, the district and town it lies in, and its street address where OpenStreetMap has one.
- **Kinds:** "cafe", "pharmacy", "apotheke", "post" or "bus stop" find the places of that
  kind by the OpenStreetMap tag in the phone's language, English or the country's languages,
  alongside places whose name has the word (places of the kind first); the file holds the
  OpenStreetMap tag.
- **Other names:** a place is also found by its short, official, alternative and English names, and
  a town or district by its name in every language. A place found so ranks as one whose name has
  the words: "geneva" lists Genève before a street that only starts with the word.
- **Houses:** a street and a house number ("Bahnhofstrasse 12", "12 rue de Berne") find the house,
  the nearest first, up to 10 from a region. A town, district or postcode with them
  ("Hauptstrasse 5 Olten", "4600 Hauptstrasse 5") narrows the houses to it. Umlauts typed as
  "ae", "oe" and "ue" work in street and town names by the same rules as for places
  ("muehlestrasse 5", "bahnhofstrasse 5 zuerich"); the houses found with the letters as typed
  come first. The number must be
  whole: "1" does not find "10". A number with a dot, a dash or letters is found as typed
  ("11.1", "4-6", "12a" or "12 a", "12bis" or "12 bis"), and "4.1" does not find 41. A house whose number takes more
  of the typed words comes first: "Hauptstrasse 5 a" lists 5a before a house 5 in a town that
  starts with "a". A street without a number lists the street, as before. Any typed word may be
  the street: each word that is not in thousands of street names is looked up, and the 100 streets
  that fit best are read. A street fits by the typed words that start a word of its name, a rare
  word more than a common one. So "Grand-Rue 5" reads Grand-Rue and not the first hundred of the
  streets that start with "Grand", and "Hofstr 1 Küssnacht am Rigi" reads Hofstrasse and not the
  streets named after the Rigi.
  A house opens with its OpenStreetMap element. A house that OpenStreetMap has only as the address
  of a named place (a museum) opens as a pin there, and is listed once however many places have
  that address (the nearest within 300 m).
- **With the houses:** the named places whose own address is that of one of the first 3 houses
  ("Heimplatz 1" lists the house and the museum there, the museum's page being the museum's), and
  the street of the first house. So an address typed in full lists what stands there, not the
  house alone.
- A file in a format the app does not read, or one SQLite finds damaged, is left out until its
  region changes: the region still draws, and search answers from the other regions and areas. A
  file that cannot be opened or read for another reason (its SD card is out of the phone) is tried
  again at a search or place page 10 seconds later or more. The app never deletes or changes a
  region's file by reading it, also not one SQLite finds damaged.

Regions and custom areas answer together:

- A place both have is listed once, as the region's row.
- A custom area's piece of a street gives way to the region's street of that name within 1.5 km.
- Places in view come first, then those elsewhere, each part with the places named exactly as
  typed first and the others nearest the map's centre first, up to 30 each.
- When a downloaded region also carries an Overture Maps places file (`<region>.overture.db`),
  offline search queries it after the OpenStreetMap places and lists matching places that you
  have not marked "Not here?" below OpenStreetMap and Pubky results, drawn on the map as smaller,
  plainer grey pins underneath them.

### The offline place index

The custom areas' places are read from their map tiles on the phone.

Once an area is ready, and again after every update that fetched tiles (the area's `newDataAt`,
kept with its places), the app reads the named places of its zoom 14 tiles into its own database
(`no_backup/offline-places.db`): points of interest, towns and districts, streets, peaks and lakes.
Deleting an area deletes its places.

- It reads only the newest tile of each source at each place, as the release before's tiles stay
  linked to an area whose packs could not be replaced.
- It reads from a copy of MapLibre's database, taken while no download or update check fetches
  tiles. MapLibre's own SQLite writes the file, and a second SQLite in the process must not open it.
  A copy taken during a write is refused and taken again later.

Each place gets the district and town it lies in from the area's own place labels: the nearest of
each, its distance divided by how far a label of its kind reaches.

| Label kind | Reach |
| --- | --- |
| City | 12 km |
| Town | 5 km |
| Village | 2 km |
| Suburb | 2.5 km |
| Quarter | 1.2 km |

So a place near a boundary can be named after the neighbour.

### How offline search matches

These rules hold for regions and custom areas alike.

- Every typed word starts a word of the name, the category or the district and town
  ("bahnhofstrasse winterthur"); in a region also a word of the place's other names.
- When Photon cannot be reached, a word that names a kind of place asks the offline maps both by
  its OpenStreetMap tag and by text, listing each element once with places of that kind first and
  matching names after them (ranked and bounded by distance like online name matches).
- At least one word must match the name or category, so a town's name finds the town and its
  streets, not every shop in it.
- Umlauts typed as "ae", "oe" and "ue", as on a keyboard without them, find the places and
  addresses written with them: "baeckerei" finds Bäckerei, "zuerich" finds Zürich, "coop
  kuessnacht" the Coops of Küssnacht, and "muehlestrasse 5" the house there. A place must have the
  umlaut where the letters were typed, so "blue" does not find Blumen; a place spelled with "ue"
  ("Mueller Optik") is found as well. Words of fewer than 4 letters stay as typed ("rue" is no
  Rüti), and so does a "ue" after "a", "e" or "q" ("feuer", "quelle"). A region keeps a place's
  other names without accents, so there the letters count as the plain vowel ("backerei"). The
  results' ranking reads them the same way, online too: "zuerich" puts Zürich above a place named
  "Zuerich Apotheke".
- The rarest word, and every other word that is not in thousands of places, looks them up nearest
  first.
- A word in more than 5,000 places ("s" as you start typing "street") is looked up within a box
  around the point. The box grows until it holds the nearest few hundred, while it holds fewer
  places than the word. So it does not read every place with the word: under 100 ms for a word of
  all 60,000 places of `OfflinePlaceIndexDatabaseTest`, where reading them took more. While a box
  has no place with the word, it grows by the largest step (eight times): in the mountains the
  next street is kilometres away. A region's file keeps its places in the order of a grid, so a
  box reads only the places in it, however large the region.
- When the query names a town or district, the other words are looked up around it too ("cafe
  uster" from Zürich). The town is the label whose whole name is typed: "coop bern" is the Coops
  of Bern. A city or a town is also told by one whole word of its name or, in a region, of its
  other names, of 4 letters or more: "coop biel" is the Coops of Biel/Bienne. When the nearest
  place named in full is a city or town, another city or town within 10 km of it counts only by a
  whole part of its name or a word of its other names if the cities and towns named in full beside
  it (within 10 km) hold every typed word of its names. So "restaurant bern" lists the restaurants
  of Bern, not those of Muri bei Bern, which lie nearer Zürich ("coop bern ostermundigen" does
  not look around Muri bei Bern either), while "coop bern muri" lists the Coops of Muri bei Bern
  (not when a town named Muri lies beside it too). "coop zurich bern" looks around Zürich and Muri
  bei Bern: Muri bei Bern lies far from Zürich, the town looked around. A word of another
  name stands for the town only when no place has the words as typed: "coop genf" is the Coops
  of Genève, whose rows say "Genève", while "restaurant felix" stays the restaurant named Felix
  and not the restaurants of Arbon (Arbor Felix). Umlauts typed as "ae", "oe" and "ue" count in
  other names too: "coop muenster" is the Coops of Moutier, whose German name is Münster. Alone,
  "berne", "geneva" or "muenster" finds the city or town itself, listed with the places named
  exactly as typed.
- The map in view is read as well, up to a region's size (as the online sources are asked for it):
  its places nearest the centre first, the same way, with the boxes cut to the view. A view that
  holds all of the nearest few hundred has them as its own and reads nothing more.
- Up to 30 places in view go to the ranking, then up to 30 elsewhere. So **This area** lists an
  upright phone's places near its top and bottom also when others just beside the view lie nearer
  its centre. A street's piece in view stands for its pieces beside it.
- A place named exactly as typed passes also when farther than the others, and a town's label comes
  before the places named after it.
- The offline places are merged with Pinakes when it answers.

### How offline results show

- A result shows its street address where it has one (a region's place with an address, a house),
  else its district and town; so does its page until its Pinakes card gives the street address.
- A house's row is its street and number ("Bahnhofstrasse 12") over its postcode and town.
- The list says under them that the places are from your offline maps. The map's credits stand
  under that on a search page; on the map, Map data names them.

### District and town on place pages

A place opened from the map (a tapped point of interest, a Pubky pin, a bookmarked place, a link),
a dropped pin or typed coordinates without an address get the same line on their page, unless a
card kept on the phone gives the street address.

Where a downloaded region has places around the point (within 500 m), the line is the district
and town the region's place labels give it. Elsewhere, also under the part of a region's box that
reaches over a neighbouring country, it is:

- the district and town a custom area stored with its OpenStreetMap element, else
- those the areas' labels around its point give (a town's page is not named after the town),

when the region or the areas have a place within 500 m north, south, east or west of it. Farther
out, a nearer label may lie outside their data.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `search/SearchController.kt`: debounce, asking both sources, publishing answers.
- `search/SearchRanking.kt`: ranking.
- `search/Photon.kt`, `search/Pinakes.kt`, `search/SearchSources.kt`: the sources.
- `search/GeoInput.kt`: coordinates, `geo:` and plus codes.
- `search/KeptHours.kt`: opening hours from offline areas.
- `search/SearchViews.kt`: the bar, the list (grid, rows, grey rows, the line on what is missing).
- `map/MapScreen.kt`: the search page and panel; `map/ResultsSheet.kt`: the results' sheet.
- `search/SearchCategories.kt`, `search/CategoryPresets.kt`, `search/CountryLanguages.kt`,
  `search/OverpassCategory.kt`, `map/CategoryPins.kt`: kinds of place, multilingual presets, Overpass
  category search, the grid's eight, and their badges.
- `fuel/FuelModels.kt`, `fuel/FuelStationMatching.kt`, `fuel/FuelPriceRepository.kt`: official fuel prices per country, distance/brand matching, and cached offline lookup.
- `search/SearchEvents.kt`: a search for events, its Pinakes ask and the row's time.
- `search/SearchTags.kt`: `#tag` query parsing and Pinakes `tags=` / `type=` filters.
- `search/PlaceKind.kt`, `search/KindIcons.kt`: a place's kind and its icon, pin and badge.
- `map/SearchPins.kt`: the results' pins.
- `ui/SharedBounds.kt`: what grows into what it opens.
- `search/RecentSearches.kt`: recent searches (`recent-searches.json`, no-backup folder).
- `offline/OfflinePlaceIndex.kt`, `offline/OfflinePlaceIndexer.kt`, `offline/Localities.kt`:
  the custom areas' index and district and town.
- `offline/WordSearch.kt`: how offline search matches, for areas and regions.
- `offline/regions/RegionSearchFile.kt`, `offline/regions/RegionSearch.kt`: a region's search file,
  the files of the regions on the phone, and regions and areas together (`OfflineSources`).

## Decisions

[Search](../decisions/search.md), [Offline](../decisions/offline.md)
