# Directions and guidance

A place page routes you to the place by car, bike, on foot or by public transport, lists the turns
(or transit trips), and guides you along road routes with a voice.

## What you can do

- Tap **Directions** on a place page to plan the route from your position.
- Switch between Car, Bike, Walk and [Transit](transit.md), tap an alternative route on the map to
  use it instead, or swap the route to go back.
- Raise the route sheet to see each turn; tap a step to see it on the map.
- Tap an end of the route in the route panel to search for another start or another destination.
- Add up to 8 intermediate stops with **Add stop** in the route panel (or beside **Directions** on
  another place's page while a route is open), drag or use TalkBack actions to reorder them, tap
  **Best order** (with 3 or more stops) to let the server order them, and remove or reorder stops
  with **Undo**. On a long road route that is still running at 20:00 (> 15 km from the start),
  **Add stop** also offers **Overnight near 20:00** to search overnight sites around where the
  planned route reaches 20:00 before **Start**.
- Tap **Start here** on a place page to route from this place to other places.
- Tap **Start** to be guided along the route, with voice prompts.
- Tap the bookmark-add icon beside **Start** (TalkBack: "Keep route", or "Kept in Routes") to keep
  the found route under [You](you.md) → **Routes** (privately on your homeserver under
  `/priv/maps/v1/posts/` when signed in with **Typed posts (experimental)** on, else on this phone,
  with its intermediate stops as GPX waypoints), or tap again to remove it with **Undo**. A tap on a route
  shown as kept removes that route at once and never keeps it again; a tap while kept routes are
  still loading waits until they settle, keeps the route only for the pubky signed in at the tap,
  and says so when it was kept already.
- Tap **More** → **Share as GPX file** (**Share as GPX file?** asks first and offers **Cut first
  and last 200 m**) to send the route (with intermediate stops as GPX waypoints) to a watch, a bike
  computer, another map app or a message, or **Open in** to hand the route to another map app.
- Your open route and its stops are kept in `no_backup/last-route.json` and restored when the app
  reopens (unless another place link or GPX track opened on start). A restored route from your
  position never opens Android's location dialog by itself: without access it says so, with
  **Allow location**.

## Route planning

**Directions** changes the map screen to route planning. It asks for your position as the
my-location button does (the permission only then) and routes from there to the place.

- Mode: car at first, then the mode picked last.
- Routes come from the Valhalla server list: FOSSGIS' public server by default, at most one request
  a second, the next server taking over when one fails. Requests ask for `kilometers` or `miles`
  from Settings → Map → **Distance** ([Settings](settings-and-servers.md#map)), and all route, leg,
  step and guidance distances follow that setting.
- The map draws a new route's line, from its start to its end in 600 ms, and fits it into the
  part the panel and the sheet leave in view (together with any kept alternative routes). For a
  two-point **Car**, **Bike** or **Walk** route (with no intermediate stops), the same request asks
  the routing server for up to two alternatives (`alternates: 2`), dropping any that take more than
  `1.5` times the main route's time or share more than `80 %` of their way with a kept route.
  Kept alternatives draw as thinner grey lines under the chosen route with a callout pill showing
  the time difference (such as `+12 min` or `-12 min`, plus **No motorway** on Car routes when the
  server's own road flags show that route avoids motorways while another uses them). Tapping an
  alternative's line or callout pill switches the chosen route, its summary, steps, tolls and avoid
  cost without moving the camera or replaying the draw-in animation; **Start** guides the picked
  route, and any off-route reroute keeps you on that road without jumping back to another
  alternative. When a routing server refuses `alternates` (HTTP 400 without a no-route code), the
  app asks that server once more without `alternates`; if that retry returns a route or a known
  no-route refusal, the app omits `alternates` for that server on later routes while the app runs. No extra request is made to invent alternatives when the server returns none (and
  **Avoid motorways** in **Route options** asks at most once when toggled). While recalculating a
  stop edit, mode switch, swap, or route-option change on an already open road route, the existing
  line stays visible on the map and the updated line appears whole at once (as on Android's "Remove
  animations" or when coming back to the map with the route still open). An edit made while the
  first line still draws in does not start it again: the line goes on drawing from where it was,
  along the new route.
- **Back** in the route panel, the system's Back, or a drag of the route sheet down from its lowest
  stop leaves route planning: the place's page is back in the sheet, at the stop it had, and the
  search bar over the map.

### The route panel

The route panel takes the search bar's place, about 112 dp high (104 dp before Car's route options), as wide as the bar (the side panel's
width on a wide screen). It slides down from the top and fades in while the bar fades out.

| Control | What it does |
| --- | --- |
| **Back** | Leaves route planning for the place's page |
| The start and the destination ("Your location → Kunsthaus") | A tap on an end opens the search for that end ([Another start or destination](#another-start-or-destination)) |
| **Add stop** | Opens route search to add an intermediate stop between the start and the destination (up to 8 stops; not offered in **Transit**; offers **Overnight near 20:00** when a found road route reaches 20:00 more than 15 km ahead) |
| Swap | Routes the other way, reversing start, destination, and all stops ([Swap](#swap)) |
| **Car**, **Bike**, **Walk**, **Transit** | Tabs: the mode picked is in the app's colour over a line as wide as its icon and word, which slides to the next mode picked (each tab keeps at least 4 dp breathing room before a row counts as fitting, icons stack above labels at large fonts or when inline labels overflow, the tabs wrap onto two rows when even stacked tabs overflow, and 8 dp below the tabs keeps the line clear of the panel's rounded corners when no **Route options** row sits under them) |
| **Route options** | For **Car**, opens **Avoid motorways**, **Avoid tolls** and **Avoid ferries** switches (keeping 12 dp before the switch on narrow screens) and **My vehicle**; once avoids are on, the button names them instead |

- Without stops, the two ends share one line. When their names do not fit on it (a long name, a
  large font), the start is on a first line and the arrow and the destination on a second; each name
  wraps up to two lines and is cut with an ellipsis only where it does not fit two lines. When a
  word of the names does not fit beside Back, Swap and **Add stop** (a long word, a large font on a
  split screen), Swap and **Add stop** (where offered) go under the names, at the end, and Back
  stays beside the start, so "Your location" and "Kunsthaus Zürich" stay whole. In a still
  narrower window (about 240 dp at 200 % font) the arrow goes under Back, in its column, and the
  destination starts where the start does, so "Kunsthaus" does not break as "Kunstha / us".
- Once one or more stops are added, the panel expands into a bounded vertical list (up to 256 dp
  tall at normal font, up to ~333 dp at large fonts, shrinking down to 88 dp on short landscape screens) of the start, numbered stops (`1`–`8`)
  and destination, with a pinned row under it for **Add stop** (while under 8 stops) and **Best order**
  (from 3 stops, keeping the start and destination fixed via Valhalla `/optimized_route`, with an
  **Undo** snackbar when the order changes), and the swap button beside the list. Where the list is cut off at its height and goes on (the destination half below it at 200 % font on a 360 dp phone), it fades out towards that edge over up to 32 dp (at most a quarter of its height, less as it nears its end), at the top once scrolled down, and a row that keyboard focus moves to scrolls in clear of the fade. While a stop is held to drag it the fade eases away (the held row stays solid as it passes the edge) and comes back on drop. End and stop rows wrap up to two lines so names stay readable at large fonts. When a word of a stop's name does not fit beside its remove button and drag handle (200 % font on a 360 dp phone), those two go under the name, at the end; when a word of any row does not fit between Back and Swap (200 % font on a split screen), Swap goes under the list, at the end of the row with **Add stop** and **Best order**. All
  leading icons (start, stop badges, destination, **Add stop**, and **Best order**) scale with the font and share the scaled badge width. Each stop on the map is marked with its numbered pin
  (`1`–`8`), drawn above search, category, bookmark, and place pins so stop badges stay readable over
  results.
- Each stop row has a drag handle to reorder (with **Move up** and **Move down** TalkBack actions),
  taps to replace that stop via search, and has a remove button that drops the stop with an **Undo**
  snackbar.
- TalkBack reads the ends as "Start: Your location" and "Destination: Kunsthaus", each with what a
  tap does ("Choose start", "Choose destination"), each stop with its number and "Choose stop",
  and each tab as a tab, selected or not.
- The map's notice leaves routing out: a route that fails says so in the route sheet.

### The route sheet

On a phone the route takes the place's sheet; the place's parts and the route's cross-fade, and the
sheet moves to the route's stop and height. TalkBack announces it as "Directions to Kunsthaus"
("Directions from Kunsthaus" once swapped).

| Stop | What shows |
| --- | --- |
| Lowest | The handle, the route's time and length ("5 min · 1.4 km"), when you get there if you leave now ("Arrive at 14:32"), **Start**, **Keep route** and **More**. About 108 dp over the navigation bar |
| Half | Half the room under the route panel: the steps |
| Full | Its top 8 dp under the route panel, or the end of a short list |

- The sheet opens at its lowest stop, so the map shows the route.
- For **Car** routes:
  - **Route options** under the mode tabs applies an avoid switch at once and opens **My vehicle**
    for sizes, weight and fuel.
  - When Valhalla marks a road with tolls (`has_toll`) or the active vehicle is over **3.5 t**,
    Pubky Maps asks the same routing server's `/trace_attributes` (`edge_walk`) in the background
    which country owns each edge (at least `0.5 km`, or the longest tolled stretch if none reaches
    `0.5 km`), while showing the route and allowing **Start** at once and hiding the toll line
    until `/trace_attributes` answers (split into sequential stretches under `15,000` points and
    `800 km`, or only tolled stretches for vehicles up to `3.5 t`).
  - Up to `3.5 t`:
    - When every qualified tolled country is in the motorway-vignette list (`CH`, `CZ`, `SK`, `SI`,
      `HU`), the sheet shows one muted **Motorway vignette needed** line (or **Motorway vignette
      needed — could not avoid** when **Avoid tolls** is on) without tagging steps as **· Toll**.
    - When every qualified tolled country is in `CH`, `CZ`, `SK`, `SI`, `HU`, `AT`, `RO`, `BG`, `MD`
      (and includes at least one of `AT`, `RO`, `BG`, `MD`, where motorways use a vignette while
      special tunnels, passes and bridges charge per crossing), the sheet shows **Vignette or toll
      needed** (or **Vignette or toll needed — could not avoid**), again without tagging steps as
      **· Toll**.
    - When any tolled stretch lies outside those two lists (for instance France, Italy or Croatia), or
      when `/trace_attributes` does not answer, the sheet shows **Includes tolls** (or **Tolls on
      route — could not avoid**). Only steps with at least `0.5 km` or half of the step tolled
      outside those two lists carry **· Toll** (when `/trace_attributes` failed, no step carries
      **· Toll**).
  - When any avoid option (**Avoid tolls**, **Avoid ferries**, **Avoid motorways**) is active on a
    non-guiding **Car** route, Pubky Maps compares the route's displayed travel time against the
    matching un-avoided route on the same routing server (reusing the cached duration when already
    loaded, or asking only that routing server's `/route` with avoids cleared after any
    `/trace_attributes` check when no avoided toll, vignette, motorway or ferry remains on the
    route) and shows one
    muted line when avoiding adds at least a minute (for example `+2 h 33 min without tolls` or
    `+19 min without tolls or motorways`), omitting the redundant `Avoids …` wording from the
    vehicle summary while keeping active vehicle sizes (`Checked for 3.2 m`). No cost line shows
    while `/trace_attributes` is pending, when an avoided toll, vignette, motorway or ferry still
    remains on the route, during guidance, or when the baseline cannot be reached (without touching
    routing health).
  - When **Settings → My vehicle** sets dimensions, weight or avoid switches (stored on this phone
    only and sent to Valhalla in `costing_options.auto`), full-width muted lines below the header
    name what was checked (`Checked for 3.2 m` in metric or `Checked for 10.5 ft` in feet units;
    avoid switches are omitted when **Route options** in the top panel names the same avoids or an avoid cost line already
    names them), and whenever
    sizes or weight are set a short warning reads `Not every limit is in OSM — watch road signs.`. Editing
    My vehicle or an avoid switch re-routes an open car route at once, and if Valhalla refuses or fails
    a route within those sizes, route planning never silently retries without them.
  - Country-specific vehicle toll rules join on one muted line (joined with ` · ` when several
    countries apply), while keeping any remaining tolled country outside those rules visible on the
    same line (e.g. `Over 3.5 t: GO-Box or toll needed in Austria · Includes tolls` in `AT` + `IT`):
    Switzerland **Over 3.5 t: Swiss heavy vehicle charge applies** (at least `0.5 km` on any road);
    Austria **Over 3.5 t: GO-Box or toll needed in Austria** (when Austria has tolled stretches);
    France **Tolls, class 2 in France** (`> 2.0 m` and `< 3.0 m`, `<= 3.5 t`) or **Tolls, class 3
    in France** (`>= 3.0 m` or `> 3.5 t`, on French tolled stretches, Décret art. 25.2); Germany and
    Belgium for **Van** `> 3.5 t` **Over 3.5 t van: German/Belgian truck toll may apply** (at least
    `0.5 km` on any road; private motorhomes and cars are exempt).
  - **Low emission zones and urban tolls:** the app checks the route's interior crossing locally on the phone
    against a bundled boundary file (`routing/lez.tsv.gz`, built from Germany's Umweltbundesamt
    including Stuttgart's inner Euro 5 diesel ban (Euro 6+) dissolved from its eight inner districts
    with Botnang outside, France's `transport.data.gouv.fr` ZFE dataset including `vp`/`vul`/`pl`
    thresholds and future phases, the Netherlands' NDW `emissiezones.xml.gz` with transitional
    exemption end dates, Spain's Atlas ZBE / DGT dataset with per-city DGT label rules and
    scheduled phases, London Datastore's Greater London ULEZ boundary, and OpenStreetMap (a German
    zone stays while OpenStreetMap maps it, also once Umweltbundesamt lists it as repealed), with
    officially exempt through-roads—such as Berlin's `A 100` Stadtautobahn, Bordeaux's `A 630`
    rocade, Saint-Étienne's `M 201`/`N 88`/`A 47`/`A 72`, Grand Paris' `A 86`, and London LEZ and
    ULEZ's `M25`—and free-to-free connecting ramps cut out using narrow per-road carriageway widths
    while keeping city-street exits and adjacent streets inside the zone) using your vehicle's fuel, **Emissions and stickers** (Euro class, German
    sticker/E/H plates/35. BImSchV Annex 3 exemptions, Crit'Air, Spanish DGT label, registration
    country, and Brussels/Antwerp/Ghent/London registrations), kind, weight and
    each zone's local clock (`PlaceTimeZones`) across the drive up to reaching or leaving the zone. A
    route proven blocked under current rules, dates and active hours (`24/7` or a schedule active
    across the drive, or an explicit yellow/red/none German sticker or `None` Spanish DGT/Crit'Air
    label where required) shows a red error line (`Munich: diesel below Euro 5 not allowed`); a
    missing unset sticker, urban toll (`charge applies`, without stale OpenStreetMap prices; small
    toll plazas and car parks are omitted), or zone consistently outside active hours for the drive
    shows a muted note (`Berlin: green sticker needed`, `Milan Area B: outside active hours (...)`)
    regardless of whether fuel, emission class, weight, DGT label, or foreign-plate registration is
    set; German E plates need no sticker in Germany (since 1 Oct 2026), H plates and 35. BImSchV Annex 3
    exemptions need no sticker and show `Check` on German passage-ban zones (and require an emission
    class check on charge- or permit-only zones), foreign-registered vehicles without a saved city
    registration show `Check` (`foreign-plate registration needed`) in Brussels, Antwerp, Ghent
    (exempting Belgian and Dutch plates) and London, permit-based zones (`Brussels: pass needed,
    check`), zones without stated active hours (`Grand Paris: check hours`), zones without structured
    rules (such as pollution-episode-only or permit-only Spanish ZBEs, showing the zone's stored
    rule note), hours/validity boundaries crossed during the drive, public or school holidays (`PH`/`SH`) that
    could change the answer, or missing weight (including motorhomes and vans without a saved weight
    on weight-gated zones, where weight in **My vehicle** decides) or emission class show a neutral `Check` line instead of
    a ban. Spanish zones go by the Spanish DGT label set in **My vehicle**, also for a car with a
    plug: an explicit `None` label is blocked (`DGT label needed`, or `Check` when a zone allows
    local permits or public garage parking, including `es_dgt:ECO` zones whose `C`/`B` rules fall
    back to `Check`, or when Atlas ZBE says the zone is in its warning phase, with warnings and no
    fines, such as Cádiz and Cuenca), in 0-only zones (Sóller) any lower set label is blocked, in ECO
    zones `C` or `B` shows `Check`, in `C`/`B` zones a lower set label other than `None` shows
    `Check`, and with no DGT label set an
    electric or hydrogen vehicle enters while any other shows a `Check` in 0-only and ECO zones (in
    a 0-only zone `Check <zone> — DGT 0 label required`).
    A Spanish weight minimum counts itself (`12 t or more`), Spanish rules of one zone with different
    hours show `Check` rather than one of the schedules, and an OpenStreetMap ZBE stays unless Atlas
    ZBE zones in force today cover it (a suspended, planned or partly matching Atlas entry, one whose
    rules all start later, or an OpenStreetMap shape too thin to measure keeps it). London ULEZ applies up to and
    including 3.5 t: heavier motorhomes and vans get the London LEZ check only, and a motorhome or
    van without a saved weight shows `Check`. Tapping any zone line shows whether the route crosses or ends inside the zone, the rule,
    active hours, official link, source, check date and a road-sign disclaimer. Changing only fuel,
    emission class or stickers re-evaluates the route locally without asking the routing server
    again. For two-point **Car** routes, when the primary route crosses a blocked zone and one of
    the routing server's returned alternatives has neither blocked nor `Check` warnings (and does
    not cross any of the primary route's blocked zones), the app picks the first completely
    warning-free alternative (else the first remaining clear alternative) automatically (with no
    extra routing request) and labels blocked (`Emission zone`) or warning-free (`Avoids zone`) pills
    on the map. When no returned alternative clears the blocked zone and start, stops and destination all
    lie outside every blocked zone, the app sends up to four `type: "through"` requests round the
    crossed zone cluster (1.25 × box half-size in eight directions, nearest side with minimal
    straight-line zone overlap first, one request a second) and evaluates each returned route offline
    on the phone. If the quickest route with no blocked zone takes at most `1.5` times the direct route's
    time, the app takes it automatically and shows **Avoids &lt;zone&gt; zone, +&lt;N&gt; min** with
    **Use the direct route**; if it takes over `1.5` times as long, the direct route stays selected
    and the detour is offered with **Use detour**. Bypass `through` points stay invisible (no map
    dots, stops or arrival times), are dropped once passed during guidance, and keep the zone avoided
    on dragged points and off-route reroutes unless you tapped **Use the direct route**; while bypass
    points remain, **Avoids &lt;zone&gt; zone** and **Use the direct route** stay shown (re-asking the
    direct route when it is no longer in the current set), and **Best order** excludes bypass points
    and searches for a bypass again after reordering. When the destination is inside
    a blocked zone, tapping **Start** warns before starting guidance and offers **Park and ride**
    search outside the zone (also offered under the blocked zone warning). The app never says a route
    is allowed or clear of zones.
  - **Speed and red light cameras:** a muted line counts the fixed cameras on the way
    (`3 speed cameras on the way`, `5 cameras on the way: 3 speed, 1 red light, 1 average speed`),
    checked on the phone against a bundled worldwide file (`routing/cameras.tsv.gz`, OpenStreetMap
    `highway=speed_camera` and enforcement relations). A roadside camera counts within 25 m of
    the route's line, a road-snapped enforcement relation (`t:`) within 10 m, and both within 10 m
    beyond segment ends and on both sides of a turn (`>= 20°`), with the nearest segment deciding
    which road and direction a camera belongs to (an enforcement relation's travel direction one way
    only, so the other carriageway's camera does not count; a camera's `direction` tag either way).
    An average speed section with a mapped end counts once, only when the route reaches that end
    after its start (taking the stricter country rule of its two ends); one without an end counts
    as one camera. Country rules are baked into the file from exact OpenStreetMap country borders
    and apply while Settings → Local rules → **Camera rules by country** is on (the default): none
    in Switzerland (SVG Art. 98a) or Liechtenstein (SVG Art. 53a), France's (including overseas
    departments) as 4 km danger zones without the spot (`2 danger zones on the way`; Code de la route
    Art. R413-15), and every other country's as they are, Germany's included (StVO § 23 Abs. 1c bans
    warnings while driving, not seeing them on a planned route). Turning **Camera rules by country**
    off shows all mapped cameras everywhere and updates an open planned route immediately. On the
    map, from zoom 10, each counted camera has a small dark disc with a white camera at its own spot
    (on the line, or up to 25 m beside it for a roadside camera); of marks that would overlap one is
    left out, the map's labels make room for them, and a danger zone (including a cross-border
    French–German average-speed section) has no mark. Planned-route camera marks are hidden while
    guiding. No line means none is mapped or shown there, not that the road has none.
- **Start** is there for a route from your position to the place ([Guidance](#guidance)).
- **More** opens a menu: **Share as GPX file** ([Share as a GPX file](#share-as-a-gpx-file)),
  **Open in** entries for enabled map apps (including Google Maps `waypoints=` and Apple Maps
  `waypoint=` when the route has stops), **Map data** (the map's panel of credits, which names the
  routing server) and **Report a map error** (OpenStreetMap's page for a wrong road).
- While a route is asked for, grey bars stand for its time and arrival; TalkBack hears "Loading…".
  With the sheet raised to the steps (or in the side panel), grey rows hold the place of the last
  route's steps meanwhile, so the sheet stays at its stop when you pick another mode or swap; a
  route that cannot come lowers the sheet to its lowest stop.
  A new route's time is read out; the arrival, which moves on with the clock, is not. Car, bike and
  walk arrival times (for the route, each intermediate stop and guidance) use each stop or
  destination's own local time zone from the bundled boundaries (`PlaceTimeZones`), falling back to
  the phone's zone where none applies.
- At a large font **Start** and **More** go under the route's time when they do not fit beside it.
- On a wide screen the route is in the side panel under the route panel: its time, **Start** and
  **More** at the top, the steps under them.
- A line of facts on the route sheet that wraps at a large font (the route's time and length, a
  stop's arrival, a leg's heading, a step's position, length and toll, the vehicle, toll and camera
  lines, an emission zone's source) ends with the dot after a fact, so the next line never starts
  with "·" (`factsLine` in `ui/FactsLine.kt`). The route's and a leg's time and length and a step's length
  keep each number with its unit ("1.4 km", "5 min"; "1 h 5 min" breaks only between "1 h" and "5 min").
- When the route has intermediate stops, the raised sheet (and side panel) adds a **Stops** section
  listing each stop and the destination with its arrival time and leg summary (`<duration> · <distance>`),
  and groups the turn steps under each leg ("To <stop or destination> · <leg summary>"). Both the
  **Stops** rows and the leg step rows share the same leading icon slot width so their text columns
  align at every font size whenever every word fits beside the icon. Tapping a stop in **Stops**
  jumps to and marks its arrival on the map.

### Steps

The steps are the route sheet's page: Valhalla's English sentences, each with its turn's icon (scaled
with the font in the list, the lowest-stop step preview, and the loading skeleton circles) and
how far the route then goes. Where a word in a step, a **Stops** row, or the step preview does not
fit beside its leading icon (such as street names on a narrow split screen at the largest font), the
icon moves above the text so the row takes the full width.

- A tapped step is marked on the line, and the map moves to it (zoom 17, in the middle of the map
  the panel and the sheet leave in view). The step is highlighted in the list.
- On a phone the sheet goes down to its lowest stop for a tapped step. There the step takes the
  place of the route's time, with buttons to the previous and the next one ("Step 2 of 9 · 50 m");
  a new step slides in and is read out. From a font size of 130 % (or on a narrow split screen when a
  word does not fit beside the icon and buttons) the buttons go under the step, so a street's name
  is not broken to make room for them. Raised again, the sheet says the route's time over the list.
- A new route (another mode, the swap, another start) marks no step.

### Swap

The swap button in the route panel routes the other way, reversing the start, every intermediate
stop in order, and the destination. The next place starts from you again without the previous
stops.

### Start here

**Start here** on a place page (also a dropped pin, as CoMaps' "Route from") makes that place the
start of the directions to every other place until you clear it, for as long as the app runs.

- Those directions ask for no position, name the start in the route panel, and mark it on the map
  with a white dot in a dark ring.
- The start's own page says "Starting here" on its Start here button (a tap clears it) and routes
  from you. A place counts as the start when it has the same link or the same OpenStreetMap
  element (a shop next door is then another place, however near). When either has no element, such
  as a dropped pin, a place within about 5 m counts.
- Another place, or closing the page, ends those directions.

### Another start or destination

A tap on an end of the route in the route panel searches for that end without leaving route
planning, as Google Maps' start and destination fields do. It works also while your position is
missing.

- The search opens over route planning (the whole screen on a phone, the side panel's place on a
  wide screen). It fades in and rises a little. Its empty bar says which point it picks ("Choose
  start", "Choose destination", "Add stop" or "Choose stop"), with **Choose on map** (returns to
  the map with a "Tap a place or hold to drop a pin" banner), **Bookmarks** (opens your saved
  places and picks the chosen bookmark if it has a location, or says "This place has no location."),
  and your recent searches under it. It asks the same servers as the map's search, for the map in
  view, and leaves the map's search as it was. TalkBack does not reach what is under it.
- For the end that is not the place (your position, or a start you chose): a tapped result, a recent
  place or the lone result of **Search** takes that end. The route comes by the same mode and the
  same way round, and the place picked is the chosen start of the places opened next, as **Start
  here** on its page makes it. From a chosen start, the first row is **Your location**, which routes
  from your position again.
- For the place's own end: the place picked opens in the place's stead, with directions the same
  way round and from the same other end, keeping existing intermediate stops.
- While a route is open and has fewer than 8 stops, inspecting another place's page shows **Add
  stop** beside **Directions**; tapping **Add stop** appends that place as the last intermediate stop
  and returns to the route.
- Press and hold within 24 dp of the chosen road route line (**Car**, **Bike** or **Walk**, when no
  sheet covers it and with one finger) and release to shape the route through that road point
  (`type: "through"`, asked once on release, up to 5 points apart from named stops) with **Undo** in
  the snackbar. Small dots mark placed points on the line: drag a dot again or tap it to show
  **Remove** (centred over the dot within the uncovered map, keeping at least a 48 dp touch target
  without clipping its label or leaving the map at tight room, scaling its icon and size with the
  font, with **Undo**). From another place's page during road route planning, **More** → **Add
  a point the route goes through** shapes the route there with TalkBack or Switch Access. **Swap**,
  **Keep route**, GPX track export, restart restoration, and guidance reroutes keep unpassed
  shaping points (already passed ones are never revisited), while moving the map, two-finger
  gestures, and long-pressing beside the line work as usual; if no road is near the point, you are
  offline, or the server fails, the old route stays with a notice. Not offered on **Transit**.
- A shaping point keeps the stop it leads to: adding, removing or skipping a stop, and **Undo** of a
  removed stop, leave each point on the way to the same stop (a point whose stop is gone leads to the
  next one). A point takes its leg from where it was grabbed on the line, and a dragged dot moves to
  where it is let go along the route, past other points or stops. **Best order** orders the stops
  alone and drops the points (its **Undo** brings them back); already in best order, the points stay.
  Changing the shaping points or the start dismisses an open **Undo** notice for a removed stop or
  **Best order**.
  **Try again** and coming back from Settings keep the points; another destination or start keeps
  those that lead to a stop. Reordering stops by hand drops the points. A stop reached or a point
  passed while a change of stops is being asked for is never gone back to.
- On a wide screen the panels under the search fade out, so their shadows do not show past its edge.
- The place itself picked as its own start changes nothing. A result with no point (a web page) is
  no end: the list stays for another pick.
- **Back** or the bar's arrow closes the search with the route as it was. Directions that close
  close it too.

### Share as a GPX file

**More** → **Share as GPX file** asks first (**Share as GPX file?**, offering **Cut first and last
200 m** whenever trimming leaves a line outside both 200 m end circles, omitting middle parts inside
either circle as gaps between segments) and hands a found route to another app through the phone's
share sheet, as OsmAnd shares a route as a track.

- The file is one GPX 1.1 track of the route's line, as the map draws it, from its start to its end,
  with each intermediate stop written before `<trk>` as a `<wpt>` waypoint (name, coordinates, and
  OpenStreetMap/web link when known).
- It is named after the way the route goes: "To Kunsthaus by car", "From Kunsthaus on foot"
  (swapped), "Hotel Adler to Kunsthaus by bike" (from a chosen start). The file's name is the same
  with `.gpx`; characters file systems refuse become "-", and a name longer than 80 characters is
  cut there, never inside an emoji, a flag or a letter and its accent.
- It credits OpenStreetMap's contributors and the ODbL, as the route is made from OpenStreetMap.
- A route from your position starts at your position: whoever gets the file sees where you were.
- The file is kept in the app's cache for the app you picked to read; files shared over a day ago
  are deleted when the next one is shared. A file that cannot be written says so.
- The menu has no such item for a route the server gave no line.

### When something is missing

Without a position, a route or a server, the route sheet says what is in the way on one line, with
the one action that helps beside it (under it at a large font):

| Situation | The line | The action |
| --- | --- | --- |
| The position has not come yet | "Finding your location…" | |
| Location access is off for good | "Location access is off" | **Allow location**, which opens the app's settings |
| Location access was refused in the system's dialog | "Location access is needed" | **Allow location**, which asks again |
| The phone's location is off | "Location is off" | **Turn on location**; the position is asked for again when the app comes back from that setting |
| Only approximate location is allowed (saved route) | "Only approximate location is allowed" (guidance banner) | **Allow** on the map notice chip, which opens the app's settings (and **Allow location** on the route-sheet notice) |
| The position is slow to come | "No location yet" | **Try again**; the route still starts once the position comes |
| The route is too long for the mode | "Too far for a route on foot" | |
| No road or path near an end | "No road or path near one of the ends" | |
| The ends are not connected | "No route by car between these places" ("No car route within your vehicle limits" when vehicle sizes are set) | |
| The routing server fails | "Can't reach routing" | **Try again** |
| Offline mode is on | "Routes need a connection" | **Turn off Offline mode**; the route is then asked for again by itself |

Where the phone cannot open a setting, the action is left out, or is **Try again** for the phone's
location. At its lowest stop a sheet without steps (a route asked for, or none found) has one height,
that of a found route's lowest stop, so it stays where it is when the route comes; its handle takes
no tap.

When no route comes (none found, or no server answers), the map shows the start and the place
together once, in the part the panel and the sheet leave in view, so a far start's dot is not out
of sight. It does so again for Try again, another mode or the swap, not when you come back from
Settings.

## Guidance

**Start** on a route from your position to the place guides you along it, as Google Maps' Start
does. It is not offered on a route from a chosen start or back to you.

### What the screen shows

The banner slides in from the top and the bar from the bottom when guidance starts, while route
planning fades out under them; when it ends they slide out again and route planning fades back in.

- A banner on top with the next turn's icon, how far it is ("150 m", "Now" under 10 m) and
  Valhalla's sentence for it. A new turn slides up into place as the old one fades; the distance to
  the same turn changes in place. Approaching or arriving at an intermediate stop names that stop
  ("Arrive at Central.", "You have arrived at Central."), keeping "destination" for the last leg
  only; numbered pins on the map stay visible for the stops still ahead.
- Under the banner on a Car route (while Settings → Map → **Camera warnings** is on, the default),
  a quiet single strip warns before a fixed speed, red-light, or combined camera (`"Speed camera · 250 m"`
  with its limit badge such as `50 km/h` or `30 mph`), tracks an average-speed zone from start to
  end (`"Average speed zone · 1.4 km left"`), or shows `"Danger zone ahead"` / `"Danger zone"`
  in France without pinpointing a spot when Settings → Local rules → **Camera rules by country** is
  on (computed once per route using `cumulativeMeters` across any distance or the antimeridian, and
  enforced against the car's own position along bundled simplified borders `routing/camera-borders.tsv.gz`
  that must hold all four restricted countries (`CH`, `LI`, `DE`, `FR`) and err on the quiet side
  near borders: silent inside Switzerland, Liechtenstein, and Germany even when a camera or French
  danger zone lies across the border ahead, danger zones only inside France with exact neighbouring
  spots hidden, and no live warnings on cross-border French–German sections; if that border file is
  missing, unreadable, or incomplete, planned counts and marks stay unchanged while live warnings
  stay off across the whole route).
  A passed camera goes quiet immediately, and turning **Camera warnings** or **Camera rules by
  country** off/on updates the active guidance warning right away.
  The limit badge sits at the strip's end while the words fit beside it, and under them when they
  do not, so at a large font on a split screen the warning keeps the strip's width; the distance
  keeps its number and unit on one line.
- When a line of facts wraps at a large font during guidance or on a public transport trip (the
  bar's time and way left, the camera warning, the tapped-place card, along-route search rows and
  picked cards, the next departure while walking, where to board or
  get off, a trip's time and changes, "From … · Pl. 3", a change's walk, a missed connection, a
  stop's platform, a run's stops and operator, a line opened from the map, the "following the
  line" note, the guidance notification), the dot stays at the end of a line, so no line starts with "·".
  The bar's time and way left, along-route detour times and distances, and the tapped-place card's
  distance keep each number with its unit ("12 min · 3.4 km", "41 min left",
  "Arrive at 21:51 (+1 min)", "+2 min · 1.3 km").
- A bar at the bottom with the time and the way left, when you get there ("Arrive at 14:32"), and
  **End**. The place's name is in the banner when you arrive, and the bar then says only when you
  did ("Arrived at 14:31").
- Over the bar, at its start, the map's credits chip; its **Map data** names the routing server and
  **Report a map error**. At its end, the round buttons: the voice's switch, a **Search** button
  to add a stop along the route, and over them **Re-centre**, the one filled button, once you moved the map away. On top,
  far from **End**, **Report hazard** when typed posts are on and you are signed in with their
  permission ([Typed posts](typed-posts.md)); its card takes the bar's place. There is no
  search bar, Layers button or compass.
- When intermediate stops lie ahead, the bar (or a separate card beside the turn banner at the top
  end on short wide screens, beside the round buttons when room allows) shows the next stop with
  **Skip stop** (chevron pointing downward to open and upward to hide when docked at the top) and
  expands into a **Stops ahead** sheet listing each upcoming stop with **Skip stop**, remove, and
  **Add stop** (scrolling within the room left by the banner, credits, and buttons so the stops,
  **Add stop**, and **End** stay on screen).
- On a wide screen the banner and the bar are as wide as the side panel, at the start, with the
  credits beside the bar and the buttons at the screen's end.
- While guidance runs, one low-importance ongoing notification shows the next turn and distance,
  the arrival time, and an **End** action (using `VISIBILITY_PRIVATE` on the lock screen with only
  `"Turn-by-turn guidance"` shown publicly); tapping it opens the map back onto guidance.
- While all goes well the screen has four tap targets: the voice, **Search**, **End** and the
  credits (or three where the phone cannot speak or when eight stops already lie ahead).
- A missing part of the app is named in the map's notice chip under the banner, but not routing:
  when a new route cannot be had, the banner says so ("No new route", "Can't reach routing").
- At a larger font size the turn's icon grows with the distance beside it (60 dp instead of 40 dp
  at 200 %), **End**, **Skip stop** and **Add stop** on a tapped place card drop below their text
  when they do not fit beside it (keeping **Close** at top-end when stacked, and centred beside
  **Add stop** when both fit on one row), and stop rows wrap up to two lines instead of cutting off
  after one. The round buttons keep the size of the map's others.

### On the lock screen

- While Settings → Privacy → **Show guidance on the lock screen** is on (the default), pre-arrival
  guidance is running, `GuidanceService` owns the session (`GuidanceBackground.speechOwned`),
  `MainActivity` is in front with the map open, and the phone has a secure
  lock (`PIN`, pattern, or password), turning the screen off opens a separate non-exported
  `singleInstance` activity (`LockedGuidanceActivity`, empty task affinity, excluded from Recents,
  `setShowWhenLocked(true)`, never `setTurnScreenOn`) from `MainActivity.onPause()` while the screen
  is non-interactive (falling back to `ACTION_SCREEN_OFF` only if the page was not created yet) so
  waking the phone shows active guidance without unlocking first. `MainActivity` never uses
  `showWhenLocked` and stays untouched in its own task behind the OS lock screen.
- `LockedGuidancePage` shows only the live map, active route line, next turn banner (including **Find
  a new route** when off route), remaining time/distance and arrival time, **End**, voice switch,
  **Re-centre**, passive map attribution, and passive GPS/tunnel notices. It never speaks, never
  vibrates, and never collects positions on its own (`GuidanceService` owns speech and location,
  and `GuidanceRoute` handles vibration once). Tapping the map or attribution opens nothing,
  **Search**, stop editing, place cards, dialogs, links, account, and settings are absent, the
  screen is not forced awake (`KeepScreenOn` is omitted), and there is no Unlock button: swiping
  up or pressing Back shows the phone's lock screen (PIN, pattern, or password) without ending
  guidance.
- `LockedGuidanceActivity` ignores anything in its intent and finishes on unlock
  (`ACTION_USER_PRESENT` or resuming while unlocked), **End**, arrival, when the setting turns off,
  when `GuidanceService` stops owning the session, or if created without active pre-arrival guidance
  and an active service.
- Turning **Show guidance on the lock screen** off, running without `GuidanceService` (such as public
  transport without location permission or a refused service start), locking without a secure screen
  lock, leaving the map or app before screen off, or a system refusal of the background activity
  start leaves only the OS lock screen and the private ongoing notification, with no crash or retry
  loop.

### Following you

- Each position is put on the route's line. Of two parts about as near (as on a street the route
  comes back along), it takes the one closest to where you were on it, so one fix that jumped ahead
  is undone by the next.
- The map follows you at zoom 17, turned the way the route goes, with you low on the screen, until
  you move it. A light touch does not count: less than 48 dp, 0.4 zoom levels and 15°. **Re-centre**
  follows again. So does the map by itself, 10 seconds after you last moved it and once you are 25 m
  further on; standing still, or with a place's card or the search along the route open, it stays
  where you put it.
- When the map cannot follow you, the notice chip under the banner says why, and the turn stays readable
  over it: "The map can't follow you: only approximate location is allowed" or "… location access is
  off" (a tap on **Allow** opens the app's settings), "… location is off" (**Turn on** opens the phone's
  location setting; **Allow** and **Turn on** drop underneath the message when it wraps, as on
  [Map](map.md#notices)), "In a tunnel, position estimated" while estimating through a tunnel, and
  "Waiting for a GPS signal" after 15 seconds without a position outside tunnels or once an estimate
  reaches a tunnel's end without a real fix. A trip by public transport and a route you have arrived
  on say none of it.
- Each found Car, Bike, and Walk route asks the routing server's `/trace_attributes` once per leg
  slice (`edge_walk` for Car and Bike, `walk_or_snap` on foot — taking no tunnels when `walk_or_snap`
  answers with a different point count, and falling back to tracing tolled stretches on Car if
  another slice fails) for edge tunnel flags and road speeds
  (sharing the same request as Car toll and weight checks) and keeps those tunnels with the route
  when connectivity later drops. When GPS fixes stop inside or up to 250 m / 10 s before a tunnel
  for ~2.5 s while moving, guidance keeps advancing the dot (drawn hollow and paler without an
  accuracy ring), camera, distance, time left, arrival time, and spoken turns at the speed driven
  just before (capped at the road's mapped speed, or at the road speed when restarting inside a
  tunnel on a single fix), announcing exits and forks inside the tunnel and stopping at the tunnel's
  exit until a real fix returns. Outside tunnels, gaps without GPS advance for at most 10 s without
  showing the tunnel chip, then stand still and show "Waiting for a GPS signal" at 15 s. Switching
  location off or revoking location access stops estimation at once and restores the last real
  position (resuming once location returns; road fixes up to 5 s old by boot time are always
  accepted regardless of wall-clock jumps or provider offsets, while older cached fixes and exact
  duplicates of the last accepted position and timestamp are ignored, and an older initial position
  on **Start** shows on the route without starting estimation until a fresh fix arrives). Only real
  fixes advance stops or `through` points, trigger arrival announcements or vibrations, or start
  reroutes or along-route searches; if a real fix lands behind an estimate, turns spoken or felt
  early repeat once when reached again. Inside a tunnel, coarse fixes over 150 m are ignored; when a
  fix returns it replaces the estimate at once, and automatic reroutes wait for three agreeing
  fixes within 35 m accuracy over the next 20 s before resuming normal rerouting.
  No estimated position is ever written into recorded tracks, reports, or posts, and ending
  guidance restores the last real position.
- The screen stays on while the map is open, and when you turn the screen off or switch to another
  app, an Android location foreground service (`GuidanceService`) keeps GPS fixes, progress,
  reroutes, and voice instructions running. It starts only after you tap **Start** while the app
  is open, so the app never requests background location access.
- On the first **Start**, the app asks once for notification permission; if you decline, voice and
  background guidance still run without the ongoing notification, and later **Start** taps do not
  ask again. A **Start** tapped just as the screen turns, the phone folds or the theme changes goes
  on once the screen is back. If you leave the app meanwhile and are not back within 2 s, that
  **Start** is dropped, also when the phone falls asleep inside those 2 s: coming back later never
  asks or starts guidance on its own; tap **Start** again. Once the notification question shows,
  switching away does not drop it, nor does Android closing the map's screen behind it while the
  app keeps running: your answer still starts guidance. If that screen never comes back (you swipe the app away from recent apps and open it
  again), the old question's **Start** is dropped and the next **Start** works at once.
- While it guides, tapping a place on the map or long-pressing to drop a pin opens a compact card
  over the bar (or at the top end beside the round buttons on short wide screens so the banner,
  buttons, and credits stay clear, scrolling the text if needed so **Close** and **Add stop** never
  clip) with **Add stop** (keeping guidance running and hiding the guidance bar's upcoming-stop
  rows meanwhile); tapping the empty map dismisses it. Panning works.

### Adding and skipping stops while guiding

- Tap **Search** over the guidance bar to add a stop along the remaining route. It opens on eight
  one-tap tiles (**Fuel**, **Charging**, **Food**, **Coffee**, **Toilets**, **Parking**,
  **Groceries**, **Overnight**: motorhome sites, campsites and car parks that allow motorhomes to
  park, as [Search](search.md) lists and filters them, with each place's icon, a first line of
  short price or `"Free"` / `"Paid"` plus power, water and dump icons where known, hiding sites shorter or
  lower than your vehicle in **Settings → My vehicle**, and offering **Free**, **Power**, **Water**, **Dump**,
  **Toilets**, **Showers**, **Dogs allowed**, **Laundry**, **Open now**, **Open all year** and **No campsites**
  filter chips over overnight results (or text searches whose
  shown results are all overnight sites), kept visible when empty (with every search server down,
  a filter whose tags your offline maps hold nowhere says so: `"Your offline maps don't say which
  sites have showers"`) and
  re-fetching missing detour minutes at most once per stop per search when newly matched stops enter the top 8) without opening the keyboard first, plus a borderless
  search bar with voice input where supported (wrapping its empty hint cleanly at large fonts while keeping the cursor on line 1).
- On a long drive (both while planning from **Add stop** → **Overnight near 20:00** when a found road
  route is still going at the next 20:00 > 15 km ahead, and during guidance via the **Near 20:00**
  chip), overnight results search
  the 30 km of route around where you are at 20:00 (15 km before and after it) instead of the road
  ahead, keeping the query and filters, and tapping **Near 20:00** again goes back. Where you are at 20:00 comes
  from the route's remaining time (the time left guidance shows, or the planned route's total time
  before **Start**), spread over the route by its steps' own times (a motorway
  stretch goes by faster than a town) and checked along the drive in the local time zone of each place
  reached, so crossing borders into another zone finds the first 20:00 on the way. The chip shows only
  when the route is still going at the next 20:00 and that point is more than 15 km ahead; rows keep
  their distance from your start (`+4 min · 316 km`), the map frames them without your position (returning to
  follow you during guidance if turning it off finds nothing on the road ahead), and their extra minutes are measured
  from the start of that stretch per leg. Tapping **Add stop** on a place found near 20:00 places it
  after any stops earlier on the route rather than ahead of them. While planning, **Overnight near 20:00**
  opens the bottom results sheet and pins directly without the guidance turn banner or category tiles
  (leaving room on narrow screens for the floating buttons row and its 12 dp gap above the sheet,
  while keeping at least 156 dp for the sheet),
  closing back to the route panel on **Close** or system Back; during guidance, a re-plan keeps **Near 20:00**; a new
  tile or search starts on the road ahead again. Nothing found there reads
  `"Nothing found near where you are at 20:00"`, `"Nothing near 20:00 matches Free"` with filters, or
  `"1 place near 20:00 is too small for your vehicle"` / `"N places near 20:00 are too small for your vehicle"`
  when your vehicle's length or height hides all matches (a site's `maxlength` or `maxheight`, as in
  [Search](search.md)).
- Picking a tile or submitting a search switches the results to a low bottom sheet in the guidance
  bar's place (about three rows tall and at least 156 dp on compact screens, with **Back** to return to the tiles, or back to the list
  when a stop is picked, and **Close** to exit) while keeping the top turn banner visible. Up to 8 matching stops ahead draw as pins along the
  route on the map — each pin showing one value (the fresh fuel price for the active grade when
  known, else `On route` or `+N min`; capped at 1.3x font scale, with the cheapest station in the
  app's primary colour taking placement priority over pricier and unpriced stations, and the picked
  pin drawn larger on top) — and tapping a pin or row focuses that station with one **Add stop**
  button.
- Each row stays to two lines: name (falling back to brand, operator, or category when unnamed) and
  single fuel price when known (naming the fallback grade when a station lacks the active grade,
  with `(Old)` when stale and keeping currency prices such as `"14.49 kr"` / `"300.9 ISK"` on rows
  and `"300.9 ISK/L"` on the confirmation card with their unit at large fonts; stale prices leave the map pins within a minute), above `On route · <distance>` / `+N min · <distance>` and
  `Closed` or `Open 24 hours` only when it matters (plus live availability and `Old` for Dutch
  **Charging** stops; **Overnight** rows and confirmation cards also keep their price/amenity line), with no category word, full fuels list, payment cards, address, dividers,
  or search field. Stations behind the current position are excluded (as soon as your position is known), and stations on the opposite
  carriageway of a motorway (`>= 30 s` detour) are not marked `On route`.
- Places are searched only in a 2.5 km corridor along the route ahead (up to 30 km) using Overpass,
  Pinakes, Photon and kept offline places (retaining unnamed **Fuel** stations). Overpass asks in
  one request for a narrow 300 m ring in front (0–1 km, 1–3 km and 3–10 km with dense route
  samples) followed by the wider 2.5 km bands (0–3 km, 3–10 km and 10–30 km) so dense cities return
  nearby stops first. The top 8 candidates get exact extra detour minutes from the routing server,
  measured from your position to the point of the route 15 km past the farthest of them (or to the
  next stop or the destination when that is nearer), so trips of any length get minutes; they sort
  by fewest detour minutes then distance ahead. For **Fuel** in supported
  countries (`fr`, `es`, `it`, `at`, `pt`, `si`, `hr`, `dk`, `lu`, `be`, `is`, `mx`, `tw`, and Western Australia in `au`; Luxembourg and Belgium
  show `"At most: …"` legal maximums and Taiwan shows `"CPC list: …"` official retail list prices on CPC stations when a station has no own price, respecting `addr:country` first
  and withholding untagged country-wide prices within 3 km of another country's border), official prices
  attach inline with a **Cheapest** chip and fuel grade menu (defaulting to **Settings → My vehicle**'s
  fuel when no grade is named, updating if **My vehicle** changes until you pick a grade manually,
  and never showing country-wide or missing-feed prices as price pills) whenever at least one
  corridor station has a real station-level pump price (country-wide-only stations sort after real
  pump prices under **Cheapest** and never turn **Cheapest** on alone); **Map data** names the price
  feed while results are shown, and stations without loaded prices keep their OpenStreetMap details
  with no missing-price text.
  The chips over these results (**Cheapest**, the fuel grade, **Near 20:00**, the overnight filters) scroll sideways
  where they do not all fit the card and fade out towards its edge while more chips follow there;
  a chip that keyboard focus moves to scrolls in clear of the fade.
- While the along-route search is open, any tapped-place card and the guidance bar's upcoming-stop
  row stay hidden so nothing overlaps on landscape phones or at large fonts; while results are
  shown, prior search and category pins on the map hide, the map stays on the results (including
  across the 10-second auto-return), panning offers **Re-centre** to frame the results again (when
  pins are present), closing the results follows you again, a reroute or **Route again** re-runs
  the open search on the new route (keeping **Cheapest**, the chosen fuel grade, and active overnight filters), and arriving
  closes the search so the arrival banner and **End** appear.
- Tapping **Add stop** on a searched station or on a place tapped on the map inserts it as the next
- **Skip stop** or removing a stop in the **Stops ahead** sheet rebuilds the route from your
  position without that stop.

### Off the route

You are off the route when you are more than 50 m from the line, or more than the fix's own
accuracy when that is worse.

- On two positions in a row off the route (one fix that jumped is not a wrong turn), a new route
  from where you are is asked for by itself.
- The old route stays on the map and guides you until the new one comes ("Finding a new route…").
  Then guidance goes on along the new one.
- Back on the old route first, the new route is no longer asked for.
- When none comes (no route, no server reached), the banner says why and the old route still guides.
- Another route is asked by itself at most every 10 s, and only once you moved 50 m from where the
  last was asked. This also holds for one dropped on the way back, as a new route that starts on a
  road out of reach would come again.
- **Find a new route** in the banner asks at once.
- When a route has intermediate stops, stops already passed (along the line or within 50 m of
  the next stop) are left out of a new route asked while guiding and after **End** on another mode
  or **Try again**, and are dropped from the route's stops once the new route comes; if none
  comes, the old route and all its stops stay.
- On a saved route or opened GPX track, starting waits for a fresh (up to 5 s) precise (within 50 m) position—or says `"Only approximate location is allowed"` immediately when only approximate location is allowed—and does not request tunnel attributes. Your place on the line moves only along the line near
  where it was: from 50 m behind it to 1.5 times the distance you moved from it plus 30 m ahead,
  and never farther ahead than 70 m for each second since the last position on the line, so one
  wild position far ahead moves nothing and arrives nowhere. It never moves back. A position less
  accurate than 50 m changes nothing. Two positions in a row outside that are off the route.
- Off a saved route nothing is asked by itself: the banner says how far you are from it and offers
  **Continue from here** (TalkBack: "Continue the saved route from where you are"). A tap looks
  once along the whole line for the place nearest to you (grouping contiguous runs of segments within
  25 m of the nearest distance into passes, split when leaving that band or reversing direction, so
  jittered bends on a single pass are not taken for separate passes); when the line passes about as
  near more than once, as on a way there and back, a loop or a crossing, it takes the first such
  place from 50 m behind where you were on (so stepping aside keeps the pass you were on), else the
  closest one before it, and the route's last 100 m (a loop back at its trailhead) only when they
  are nearer along than that one. More than 50 m from the line, a route leads you there first when
  online (offline it goes on from that place); if that approach request fails as unreachable,
  **Try again** in the routing notice retries **Continue from here** (and walking back onto the line
  clears the routing notice). Walking back onto the line near where you left it goes on
  by itself, without a tap. Only before you first reach the line does leaving the approach ask a
  new approach to the same join point by itself. Starting or continuing at the end of a line slices
  to a zero-length segment at the end and arrives at once.
- When the line is followed without turns (offline or after a refused match), the banner shows the
  distance left and the off-route warning (not until you first reach the line, and noting
  `"This track has gaps; they are shown as straight lines."` when a multi-part track has a gap
  over 100 m); **Try again** in the notice asks the routing server to match the line again.
- On a saved route the place does not go on without positions (no tunnel estimate): it stays, and
  "Waiting for a GPS signal" shows after 15 seconds as elsewhere.
- A new route needs a connection.

### Arriving and ending

- Within 25 m of the end, the banner says you have arrived and names the place. The bar says the
  minute you first came there ("Arrived at 14:31") instead of the time and the way left, and once
  the arrival sentence finishes speaking the background service stops and clears its notification.
  A later position past 25 m shows the next step and the time left again (and restarts the
  background service); back within 25 m, the bar names the same first minute until the guidance
  ends.
- **Back**, **End** (on the bar or on the ongoing notification), or swiping the app out of
  Recents ends the guidance (stopping the foreground service and clearing the notification): route
  planning is back (or the track's sheet for a saved route, cancelling any running reroute and
  closing guidance) and the map turns north. A new route still asked for comes to the route sheet.

### Voice

Guidance speaks through the phone's speech engine, in US English, with Valhalla's spoken sentences,
and formats warning distances in the active [Distance](settings-and-servers.md#map) unit (`meters` /
`kilometers`, `feet` / `miles`, or `yards` / `miles`).

| Prompt | When | Spoken |
| --- | --- | --- |
| The way to start | At the start | once per route |
| Warning before each step, with its distance ("In 400 meters, turn left onto Rudolf-Brun-Brücke.") | About 30 s ahead at the pace of the stretch; at least 500 m by car, 250 m by bike, 100 m on foot | once per route |
| The step itself | Just before it: about 7 s ahead; at least 120 m by car, 50 m by bike, 25 m on foot | once per route |
| How long a long stretch after a step is ("Continue for 2 kilometers.") | After the step | once per route |
| Arriving | At the end | once per route |
| Going off the route | Each time; again only after coming back within 35 m of the line | each time |
| Fixed enforcement camera or danger zone (Car, **Camera warnings** on) | About 18 s ahead at the road's speed (300–700 m), held back if a turn prompt is due within ~5 s and spoken after the turn if still ahead | once per camera or zone |

- What was said is kept with the guidance, so a recreated screen does not say it again.
- For an intermediate stop, the voice says `"Arrive at <stop>."` at the step's distance when at
  least 25 m away and `"You have arrived at <stop>."` only within 25 m, spoken once per stop.
- Other sound is turned down while it speaks.
- The round speaker button over the bar switches the voice off and on (TalkBack: the switch "Voice
  guidance"). The choice is kept for the next route.
- A phone without a speech engine or an English voice shows no button.

### Vibration

Guidance also vibrates, with the voice on or off, so a turn is felt with the phone in a pocket or
on a bike mount.

- One short vibration at each turn itself: about 2 s before the point at the pace of the stretch,
  at least 30 m by car, 15 m by bike, 10 m on foot. A straight step gives none, and a turn already
  passed is not felt late.
- One longer vibration at each stop of the route and on arrival. On a transit trip, one short
  vibration as you should get off and one longer on arrival.
- Each is felt once per route; off the route there is none.
- The phone's own setting decides: guidance vibrates as notifications do, so Android's notification
  vibration setting turns it off or down, a phone set to silent does not vibrate, and Battery Saver
  may hold it back as it does for notifications. The app has no switch of its own.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `routing/DirectionsController.kt`: directions, steps, start here.
- `fuel/FuelModels.kt`, `fuel/FuelStationMatching.kt`, `fuel/FuelPriceRepository.kt`,
  `search/AlongRouteSearch.kt`: along-route fuel prices and **Cheapest** / grade sorting.
- `routing/DirectionsViews.kt`, `routing/RouteOptions.kt`, `routing/RouteTexts.kt`,
  `routing/RouteTolls.kt`, `routing/RouteEmissionZones.kt`, `routing/RouteEmissionBypass.kt`,
  `routing/RouteCameras.kt`, `routing/RouteTunnels.kt`: the route
  panel, its Car options, the route sheet's header, toll, low-emission-zone checks and bypasses,
  camera, tunnel/speed spans, and vehicle-weight/height notices, steps, and their texts.
- `place/PlaceSheet.kt`: the place's sheet and side panel, which the route takes while it is open.
- `map/StartSearchRoute.kt`, `map/StartSearchPage.kt`: the search for an end of the route.
- `map/RouteLine.kt`: the route's line and its draw-in.
- `map/RouteDrag.kt`: press-and-hold route shaping (`through` points), live finger dot, and **Remove** pill.
- `routing/Valhalla.kt`, `routing/RouteAlternatives.kt`, `routing/Routing.kt`: the Valhalla client,
  alternative route filtering/callouts, `/trace_route` matching, and server list.
- `routing/SavedRouteGuidance.kt`: saved-route / GPX track guidance, line slicing, approach
  joining, the place on the line (`SavedLineLocator`: its window), Continue from here
  (`continuePlaceOnLine`), and line-only offline fallback.
- `routing/Guidance.kt`, `routing/GuidanceEstimation.kt`, `routing/GuidanceViews.kt`,
  `routing/GuidanceSearchViews.kt`, `routing/GuidanceNotification.kt`,
  `routing/LockScreenGuidance.kt`, `map/LockedGuidancePage.kt`, `map/GuidanceRoute.kt`,
  `map/GuidanceFollow.kt`, `map/GuidancePosition.kt`, `map/GuidanceOverlay.kt`,
  `map/AlongRoutePins.kt`, `androidApp/src/main/kotlin/to/pubky/maps/android/GuidanceService.kt`,
  `androidApp/src/main/kotlin/to/pubky/maps/android/LockedGuidanceActivity.kt`,
  `androidApp/src/main/kotlin/to/pubky/maps/android/LockScreenGuidanceHost.kt`: guidance, tunnel
  dead reckoning, lock-screen activity, background foreground service, notification state, and
  along-route stop pins.
- `routing/VoicePrompts.kt`, `routing/Speaker.kt`: voice.
- `routing/GuidanceCues.kt`, `androidMain/.../routing/GuidanceCues.android.kt`: vibration.
- `routing/RouteGpx.kt`, `tracks/GpxWriter.kt`: a route (and its stops as `<wpt>`) as a GPX file;
  `androidApp/src/main/kotlin/to/pubky/maps/android/tracks/SharedFiles.kt` writes and shares it.
- `routing/LastRoute.kt`, `androidMain/.../routing/AndroidLastRoute.kt`: persists the last route and
  its stops in `no_backup/last-route.json`.

## Decisions

[Directions](../decisions/directions.md)
