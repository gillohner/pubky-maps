# Redesign: a clean, calm, animated map-first UI

Status: Draft.

This is the spec for the redesign of Pubky Maps. It is built in seven slices, one pull request
each, in the order of [Slices](#slices). Each slice moves the behaviour it builds into the matching
`docs/features/*.md`; this file then keeps only what is still to build. Built so far: the tokens are
in [Look and motion](../features/theme.md), the frame timing in
[Frame timing in CI](../development.md#frame-timing-in-ci), the map's controls, their fades,
the map alone, the credits chip and the camera moves in [Map](../features/map.md#controls), the
one sheet with the place page on it in [Place pages](../features/places.md#layout), the search
page, the results and their sheet in [Search](../features/search.md#the-search-page), route
planning and guidance in [Directions and guidance](../features/directions.md), the list pages'
rows and groups in [Settings and servers](../features/settings-and-servers.md#the-rows), and the
notices in [Map](../features/map.md#notices).

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/` unless they start with another folder.
Sizes are in dp, on a phone in portrait (412 x 915) unless a wide screen is named. A wide screen is
600 dp or wider, as today (`SidePanelMinWidth`).

## Principles

1. The map is the screen. Nothing sits on it that the current task does not need.
2. One place for each kind of thing: search at the top, the task's sheet at the bottom, round
   buttons at the bottom end, one notice under the search bar.
3. Every change of state moves: nothing appears or disappears in one frame.
4. One look: colours, shapes, type and spacing come from the tokens below, never from literals.
5. Say it once. A credit, a close button, a state or a failure shows in one place per screen.
6. Plain words. The names of server software (Pinakes, Photon, Nexus) stay in Settings.
7. Everything works with animations removed, with TalkBack and at the largest font.

## Today, measured

Counted from the reference screenshots (`androidApp/screenshots/`), the emulator screenshots of CI
and the code.

| Screen | Tap targets today | After |
| --- | --- | --- |
| Idle map | 7: search bar, Settings, Layers, My location, 3 credit links. Plus 2 always-on texts, 66 characters: the search hint and the credits line | 5: search bar, Settings in the bar, Layers, My location, credits. Plus 2 texts, 36 characters |
| Idle map while you move it | 7 | 3: search bar, Settings, credits |
| Place sheet at its lowest height, signed in | 10: handle, Close, 8 icon actions | 3: handle, Directions, Bookmark |
| Directions at the sheet's lowest height | 18 in the sheet, 12 of them in the directions card (46 % of the screen, 76 % at the largest font) | 3 in the sheet (handle, Start, More), 7 in the top panel (Back, the two ends, swap, three tabs) |
| Guidance | 7, with 4 credit links and Report a map error | 3: voice, End, credits |

The idle map is already sparse. The clutter is in the states that add to it:

- **Nothing is animated.** Outside the two sheets, the licence list and a dragged server row, every
  notice, card, panel and overlay appears in one frame. No camera move sets a duration, and no
  screen asks whether Android's "Remove animations" is on.
- **Two sheet components.** The results sheet (`map/ResultsSheet.kt`, `AnchoredDraggableState`,
  24 dp handle) and the place sheet (`place/PlaceSheet.kt`, `Animatable`, 20 dp handle). The map
  does not follow either.
- **Many values for one thing.** 8 section-title styles, 5 badge styles, 3 page widths, row text
  that starts at 5 different x positions, and spacings off the grid (2, 6 and 10 dp).
- **Things said more than once.** Credits twice on the results, directions and guidance screens; two
  Close buttons and two share icons in the directions sheet; a routing failure said twice during
  guidance; an update announced by a dot, a snackbar and a card.
- **Stacked status lines.** The missing-services line grows from a pill to a block of two lines,
  three at the largest font ("Can't reach your homeserver · Can't reach Pinakes · Search is
  offline"), under a second notice with another radius.

## Map chrome

Built: the controls on the idle map, when they fade and hide, the credits chip and **Map data**,
the zoom buttons and the camera moves, and what route planning and guidance show
([Map](../features/map.md#controls)), and since slice 7 the one notice chip, which fades with the
buttons while you move the map, a priority 1 chip staying in the map alone
([Map](../features/map.md#notices)).

"Without a connection" is one state everywhere (the offline icon, the notices, the download chip):
Android has no default network, or its default network lacks `NET_CAPABILITY_INTERNET`; a network
Android has not validated counts as a connection. `rememberConnected()` in `net/Connection.kt`
(built in slice 2) gives it; the notices, the download chip and the region downloads read it too.

### Layers

Built, an owner ask after the slices ([Map](../features/map.md#layers)). The Layers sheet is Google
Maps' panel on the one-height sheet: **Offline mode**, then **Map type** (Default, Terrain,
Satellite: three little maps drawn by the app, each a third of the row less 12, 1.3 wide for 1 high,
corner 12, the name under it in `labelLarge`) and **Map details** (a 56 square per layer, corner 16,
its name under it in `labelMedium`, four to a row on a phone and fewer from a 76 dp tile times the
font scale). Both rows are at most 384 wide, a phone's, so on a wide panel they line up at its start. Section titles are `titleMedium`. Every tile is a tap target of at least 48.

| State | Look | Motion |
| --- | --- | --- |
| A map type picked | A 2 dp `primary` frame, the name in `primary`; others a 1 dp `outlineVariant` frame | Frame colour and name: effects; frame width: spatial fast |
| A detail on | Filled with its layer's colour, a white icon, a 2 dp `primary` ring, the name in `primary` | Icon cross-fade and scale from 0.8 (spatial fast), fill and ring: effects |
| Needs a connection (Offline mode, no connection) | 38 % opacity, not tappable; one line above the map types: "Greyed-out layers need a connection." | None |
| A layer's servers do not answer | One line in `error` under the toggles, "Can't reach …", with **Try again** | Polite live region |

New tiles of a layer fade in over 300 ms on the map (MapLibre's raster fade); with animations
removed they show at once. The panel has 10 tap targets besides its handle: 2 before (Offline mode,
Street-level photos), now Offline mode, 3 map types and 6 details, counted by `MapLayersTest`.

### Street view

Built, an owner ask after the slices ([Street view](../features/street-level-photos.md#street-view)):
a walk through Panoramax' photos in the app, opened from a place's photo or a tap on the blue
coverage of the Layers detail **Street view**. A full-screen page on the dark `MapColors.PhotoStage`,
nothing over the photo but what walking needs:

| Part | Where | Look |
| --- | --- | --- |
| Back | Top start, 16 in | The map's 48 round button |
| Arrows | On the road: 7 tenths down the room above the bottom row, at their direction across the view; out of view at the edge of their side (8 % in); behind a row 56 under | 48 circles, 60 % black with a 1.5 white edge, a white `Navigation` arrow turned the way the step lies; `primary` while its step loads |
| Minimap | Bottom start, 16 in | 112 square, corner `large`, the map's style north up at zoom 17, a `primary` cone at 35 % and a dot with a white ring |
| Card | Beside the minimap, at most 360 wide | `MapSurfaces.control`, corner `large`: the author in `titleSmall`, the month (and "360° photo") in `bodySmall`, the licence as a 48 high link in `labelLarge` `primary`, a flag **Report** button at its end |
| A failed step | Beside Back | A chip in `surfaceContainerHighest`, "Couldn't reach Panoramax" with **Try again** |

| Transition | Motion |
| --- | --- |
| A step | The new photo fades in (effects); the old fades out (effects) as it grows to 1.08 (spatial): the walk forward |
| The minimap after a step | The camera eases to the new point (`Motion.cameraToPlace`) |
| An arrow tapped | Its circle turns `primary` until the photo is there |
| A failed step's chip | In: effects; out: effects fast |

With animations removed a step shows on the next frame and the minimap jumps. TalkBack: the photo is
one stop ("Street view, photo by Koreller, Jul 2025, looking north-east"), a polite live region with
the actions Turn left and Turn right; each arrow names its step, its distance and its side ("Next
photo, 6 m ahead"); the minimap is left out, the photo saying the direction. Tap targets: Back, one
per step (2 to 6) and the licence and Report: 6 with three steps (`StreetViewerTest`), against 7 in
the one-photo viewer before (Back, the licence, Open in Panoramax and four photos), which could not
walk.

### Landscape and tablets

| Screen | Layout |
| --- | --- |
| 600 to 839 wide (a phone in landscape) | The search bar is 360 wide at the top start. A side panel of the same width, 8 under it and 16 from the edges, takes the place of the results, place and route sheets |
| 840 or wider (a tablet) | The same, 400 wide |
| Both | Round buttons bottom end. Credits and the scale bar at the bottom start of the map beside the panel. The notice at the top centre of the map beside the panel |

The panel is one container (corner 28, as a sheet). On the idle map there is no panel, only the
search bar. Search, results, the place page, a track and route planning change inside the panel; it
is as high as its content, at most down to 16 over the bottom edge. A place page's header and Close
stay at the panel's top while the page scrolls. Layers, **Map data** and the offline sheet are
bottom sheets at most 640 wide, centred, on every screen.

## Bottom sheets

One component, `ui/MapSheet.kt`, for every sheet on a phone: results, place, route, track, layers,
Map data and the offline sheet. Built in slice 3, with the place, track, Layers and Map data sheets
on it ([Place pages](../features/places.md#layout)), the results on it since slice 4
([Search](../features/search.md#the-results-over-the-map)), and the route in the place's sheet
([Directions and guidance](../features/directions.md#the-route-sheet)). What follows is what they
take from it.

### Heights

| Sheet | Lowest | Half | Full |
| --- | --- | --- | --- |
| Place | Handle, name (2 lines at most), one line "Café · 790 m · Open", **Directions** (filled, with its word) and Bookmark. Measured, about 160 plus the navigation bar, at most 40 % of the screen | Half the screen: adds Share and **More** (every other action), then the first details | Its top stops 8 under the search bar: the whole page scrolls |
| Results | Handle and the first result | Half the screen | Its top stops 8 under the search bar |
| Route | Handle, "5 min · 1.4 km", arrival time, **Start**, **More** (Share as GPX file, Map data, Report a map error). About 108 plus the navigation bar | Half the room under the route panel: the steps | Its top stops 8 under the route panel |
| Track | Handle, name, "4.3 km · 1 h 35 min · ↑ 468 m". About 112 | Half the screen: the elevation chart, the other facts, the source | none |
| Layers, Map data, the offline sheet | Their content, one height, with a 32 % scrim | none | none |

### Drag, fling and spring

- Stops are `AnchoredDraggableState` anchors: hidden, lowest, half, full. A page shorter than a
  stop ends there: full is never higher than the content, and a stop less than 24 under the next
  is left out (as today).
- A release at 400 dp/s or faster goes to the next stop in its direction and never skips one. A
  slower release goes to the nearest stop (`ui/SheetFling.kt`, unchanged).
- The sheet settles with `spring(dampingRatio = 0.8f, stiffness = 380f)`, started at the finger's
  speed. This is the one spring in the app that overshoots (about 1.5 %).
- The handle is a 48 high touch strip with a 32 x 4 pill. A tap steps lowest → half → full →
  half.
- The page or list drags the sheet too: up raises the sheet before the list scrolls; down with the
  list at its top lowers it (as today).
- Dragging down from the lowest stop closes a place, route, track or one-height sheet. A phone sheet
  has no Close button; Back closes it too. The side panel keeps Close. The results sheet stays at
  its lowest stop: the search bar's Back closes search.
- A stop whose height changes (a route arrives, the hours load) is animated to, not jumped to.
- Top corners are 28. The sheet's content fades in with the sheet's first 64 dp.

### The map under a sheet

- The map left in view is measured from where the sheet rests (the stop it goes to), beside the
  side panel on a wide screen, and the app's camera moves (a place, a fit, a step) put "the middle
  of the map" in its middle. Built in slice 3 without `MaplibreMap`'s `viewportInsets`: maplibre-compose
  0.20 applies new insets as a jump that keeps the camera's centre, so the map would shift by half the
  change at each settle (see the decision in [UI and UX](../decisions/ui-ux.md#sheets-and-pages)).
- The room changes when the sheet settles, not on each frame of a drag, and a sheet that settles
  moves nothing on the map; an emulator check compares the map above the sheet before and after.
- A place opened from the map is moved only when the sheet would cover it; a search result or a
  link's place goes to the middle of the map left in view (as today).

### A sheet with TalkBack

The handle ("Drag handle") says its state ("Collapsed", "Half open", "Open") and has the actions
Expand, Collapse and Close. A sheet is a pane with the place's name or "Search results" as its
title, so TalkBack announces it when it opens. While something loads, its grey bars say "Loading…"
once, on their container; a sheet whose title is not known yet (a link being read) is titled by
what it does ("Opening the link…").

## Tokens

The colour scheme, the containers and shadows, the corner shapes, the spacing steps, the type
roles, the icon set and the motion tokens are built: [Look and motion](../features/theme.md) lists
them with their uses, and `ThemeLiteralsTest` keeps colour and corner literals out of the screens.
What a slice still does with them on the screens it rebuilds:

- **Spacing.** Every gap and padding comes from `Space`. Today 88 % of spacing literals are already
  4, 8, 12, 16 or 24; the others move up: 2 to 4, 6 to 8, 10 to 12.
- **Type.** No text sets a size or a weight of its own. Section titles inside a sheet or page are
  `titleMedium` (today 22 sp SemiBold).
- **Touch targets.** Everything tappable is at least `TouchTarget` (48 dp). This includes the
  credits chip, the sheet handle and the "Add tag" pill, which are under 48 today.
- **Page width.** Full pages on a wide screen are 720 wide, write pages 640, as today.
- **Containers.** A notice chip is `surfaceContainerHighest`; `errorContainer` when the map cannot
  load and `primaryContainer` for the download chip ([Notices](#notices)). The download chip and the
  update card are `primaryContainer`.
- **Icons.** A filled icon says "on": My location while the map follows you and a layer shown join
  the Bookmark and the star. Ending guidance is a button with the word "End", without the cross.
  "Share as GPX file" becomes a menu item.

## Motion

The springs and the camera animations are tokens in `ui/Motion.kt`
([Look and motion](../features/theme.md#motion)): `Motion.spatial()` (about 300 ms),
`spatialFast()` (200 ms), `spatialSlow()` (450 ms), `effects()` (200 ms), `effectsFast()` (100 ms)
and `sheet()` (400 ms, the one that overshoots). Spatial springs move and size things; effects
springs fade and tint them. Each slice builds its rows of this table. Built in slice 2 (see
[Map](../features/map.md#motion)): the buttons' fade while you move the map, the map alone, the
compass (the app's own round button, so it stands in the buttons' column) and the scale bar, the
three camera moves, My location's icon, and the Layers panel's slide. Built in slice 3 (see
[Place pages](../features/places.md#layout)): the sheet opening and settling, a map pin becoming the
place sheet, Bookmark's icon changing in place, and the loading parts' cross-fade. Built in slice 4
(see [Search](../features/search.md#motion-and-talkback)): search opening, the results coming in,
a result row becoming the place sheet, and the result pins. Built in slice 5
(see [Directions and guidance](../features/directions.md)): the route panel sliding in, the route
line drawing in, and guidance's next turn. Built in slice 7 (see [Map](../features/map.md#notices)):
the notice chip coming in, leaving and changing.

### Transitions

| Transition | Motion | Compose API |
| --- | --- | --- |
| Sheet opens (place preview in) | Hidden → lowest or half: sheet spring. Content fades in over the first 64 dp | `AnchoredDraggableState.animateTo` |
| Sheet settles after a drag | Sheet spring from the finger's speed | `AnchoredDraggableState.animateTo(stop, Motion.sheet())`, the stop picked by `ui/SheetFling.kt` (`AnchoredDraggableDefaults.flingBehavior` has no speed threshold of its own) |
| A result row becomes the place sheet | The row's bounds grow into the sheet's header: spatial slow | `SharedTransitionLayout`, `Modifier.sharedBounds` |
| A map pin becomes the place sheet | The place's pin grows from nothing to its size in 250 ms while the sheet opens. MapLibre draws the pin, so it cannot share bounds with Compose | `CircleLayer(radiusTransition = …)` |
| Search opens | The search bar grows into the search page: spatial slow. The 8 category tiles fade and scale from 0.92, 20 ms apart | `SharedTransitionLayout` + `sharedBounds`; `Modifier.animateEnterExit` |
| Results come in | Skeleton rows cross-fade to results: effects. Rows that move or join: spatial fast | `LazyColumn` + `Modifier.animateItem()` for both: the grey rows and the results are rows of one list, as the sheet scrolls and measures it by one list state |
| Route panel in | The panel slides down from the top and fades in as the search bar fades out: spatial | Two `AnimatedVisibility` side by side (the panel: `slideInVertically + fadeIn`; the bar keeps its own exit, which also serves the map alone) |
| Route line draws in | Start to end in 600 ms, standard easing | `LineLayer(gradient = …)` on a source made with `GeoJsonOptions { lineMetrics = true }`, the gradient's stop driven by `Animatable` (a gradient has no transition of its own) |
| Marker drops or scales in | Result pins fade in and settle 8 dp down into place in 200 ms; the picked result gets a ring that grows in 250 ms. A dropped pin grows in as a place's pin does | `SymbolLayer(iconOpacityTransition, iconTranslateTransition)`; `CircleLayer(radiusTransition)`. An icon's size is a layout property and has no transition, so no pin animates its icon size |
| Notice chip in and out | In: fade and slide down 8 dp, effects. Out: effects fast. A changed text cross-fades and resizes | `AnimatedVisibility`; `AnimatedContent` with `SizeTransform` |
| Snackbar | Material's own | `SnackbarHost` |
| A list item expands (opening hours, steps, a licence) | Height: spatial fast. The chevron turns 180° | `AnimatedVisibility(expandVertically + fadeIn)`; `animateFloatAsState` |
| A value changes in place (Bookmark set, My location following, a layer on) | Icon cross-fade and scale from 0.8: spatial fast | `AnimatedContent(scaleIn + fadeIn)` |
| A download's progress | The ring follows the value: effects | `animateFloatAsState` |
| Guidance's next turn | The new turn slides up as the old fades: spatial | `AnimatedContent(slideInVertically + fadeIn)` |
| A screen enters or leaves (Settings and its pages, write pages, Bookmarks, Account) | Forward: slides in from the end by a tenth of the width and fades, spatial; the old fades. Back: the reverse | `NavHost(enterTransition, exitTransition, popEnterTransition, popExitTransition)` |

Only the camera, a sheet, the two shared-bounds transitions and the route line take longer than
300 ms.

Loading: content with a known shape shows static skeleton bars in `MapSurfaces.skeleton`
(`outlineVariant`, at least 1.32:1 on `surface` and every `surfaceContainer` role, so a bar shows
inside a card too)
and cross-fades to the content (the place page's hours, card, Tags, Posts and photos; result rows;
departures). Skeletons do not shimmer. A spinner is only for a wait with no shape (signing in).

`SharedTransitionLayout`, `sharedBounds`, `AnchoredDraggableState`, `animateItem` and `NavHost`'s
transitions are stable, not experimental, and in common code in the versions the app pins (Compose
Multiplatform 1.12.2, which builds on AndroidX Compose 1.12.1; navigation-compose 2.10.0).

### Remove animations

Android's "Remove animations" sets the animator duration scale to 0.

- Compose passes it on as `MotionDurationScale`: every transition in the table that Compose runs
  ends on its first frame, the sheet's settle and the route line included.
- maplibre-compose follows the same scale for camera animations and layer transitions: the camera
  jumps and pins show at full size.
- Two rules are the app's own, through `reducedMotion()` in `ui/Motion.kt`, which reads
  `MotionDurationScale` (built and used by the map's controls): controls do not fade when you move
  the map, and a tap on the map hides nothing. A control that blinks in and out is worse than one
  that stays.

A test runs each animated screen with the scale at 0 and checks that one frame later it shows its
end state; the emulator test does the same for a camera move.

### TalkBack

- Every control has a label; a control with a state says it (My location: "Following", the sheet's
  handle, a download's row).
- A new notice is a polite live region. A sheet is a pane with a title.
- Nothing is hidden only for the eye: what fades out is removed from the semantics tree, and while
  an assistive service is on nothing fades by itself.
- The zoom buttons show, since TalkBack takes the map's gestures.

## Notices

Built: one chip under the search bar, by priority, with "Search this area" under a priority 1 chip,
the list of missing parts with **Try again**, and the update chip
([Map](../features/map.md#notices)). Details that changed while building it, each with its decision
line in [UI and UX](../decisions/ui-ux.md#redesign):

- The chip names only the parts about the app at large (your homeserver, Pubky places, street-level
  photos, and the map layers you chose: "Can't reach map layers"). Search, routing and departures fail where they are shown and are said only there, so
  "Search is offline" is no chip's text any more.
- **Try again** asks each missing part's owner to ask its servers again; the list follows the parts
  as they answer.
- The update chip stays until the update is installed from it or offered in a dialog; a swipe puts
  it away until the app starts again ([Releases and updates](../decisions/releases-and-updates.md)).
- The region downloads had shipped: without a connection, a map whose styles failed says "No map of
  this area on this phone" and loads again by itself with the connection; only a build without
  regions keeps "The map could not load. Check your connection." ([Offline](../decisions/offline.md)).
- Of the download chip's states, only "Download …" goes with a swipe: the waiting, the progress and
  the failure answer a download the user started.

## Offline mode and regions

The online map stays the default. Downloaded regions serve **Offline mode**, and the phone falls
back to them by itself when it has no connection. [Offline maps](../features/offline.md) describes
today's square areas. The region packs (source, format, list of regions) are a design of their own,
[Offline regions](offline-regions.md); this section is their screens. They are built with the
region downloads, not by a slice: the offline icon's sheet, the switch in the Layers sheet, the
download chip (in the notice place under the search bar), and the Offline maps page.

### Offline mode

Built (Offline mode, the offline icon and its sheet, the Layers row, the download chip, and the
route sheet's "Routes need a connection"): [Offline maps](../features/offline.md#offline-mode).

- The switch is **Offline mode**, "Use only what is on this phone: the map, search and place
  details of your regions." It is off by default. It is in three places, as one setting: a row of
  the map's Layers sheet (one tap from the map, also while online), the first row of Settings →
  Offline maps, and the sheet of the offline icon.
- On, the app asks no server for the map, search, places or routes, and does not look for an app
  update. Tags, Posts and Bookmarks you write wait, as they do without a connection. A region
  still downloads when you start it, and regions fetch their updates by themselves on Wi-Fi; on
  mobile data a region's row shows "Update · 318 MB" until you tap Update.
- **Directions** uses the region's routing data once regions carry it. Until then the route sheet
  says "Routes need a connection" with **Turn off Offline mode**.
- On the map, Offline mode and a phone without a connection look the same: a `cloud_off` icon in
  the search bar and the hint "Search offline". There is no banner. A tap on the icon opens a small
  sheet: what is on ("Offline mode is on" or "No connection: showing your regions"), the same
  switch, and **Offline maps**.

### The download chip on the map

"Download Zürich · 180 MB" shows in the notice's place when all of these hold:

- Offline mode is on, or the phone has no connection.
- The map rests at zoom 7 or closer, and the smallest region around its centre is not on the phone.
- Neither guidance nor the area picker is open. A sheet raised up to it covers it (and TalkBack does not reach it then); below that it stays in sight.

| State | Chip | A tap |
| --- | --- | --- |
| Not on the phone | Download icon, "Download Zürich · 180 MB" | Does what the row's Download button does, with its question on mobile data |
| Waiting | "Zürich waits for Wi-Fi", or "for a connection" | Opens Offline maps |
| Downloading | A progress ring, "Zürich · 42 %" | Opens Offline maps |
| Done | "Zürich is ready" for 2 s, then the chip leaves | |

Online with Offline mode off, the map never shows this chip.

### Settings → Offline maps

Built; the page as it is: [Offline maps](../features/offline.md#the-offline-maps-page).

1. **Offline mode** (switch) and **Download on Wi-Fi only** (switch, on by default).
2. **On this phone**, with the total size in its title ("On this phone · 1.4 GB"): downloaded and
   downloading regions, then **Custom areas** (the square areas, shown only when there are any).
   **Update all · 1.2 GB** shows when an update waits.
3. **All regions**: the continents. A tap opens a page of its countries, and a country with parts a
   page of its regions (continent > country > region). Pages, not an expanding tree: three levels
   of indents do not fit a phone. A country's page offers **Download all**, with the number of
   regions and the size, in its menu.
4. The search icon in the bar searches every region by name; a result's supporting line names its
   country.
5. The last row is **Custom area**, "Frame a small area on the map (up to 50 MB)", which opens
   today's picker.

A region's row is two lines, 72 high, with one control at its end:

| State | Supporting line | At the end | A tap on the row |
| --- | --- | --- | --- |
| A continent or a country with parts | "3 of 16 on this phone · 4.1 GB" | Chevron | Opens the page |
| Not on the phone | "312 MB" | Download button | Downloads |
| Waiting | "Waits for Wi-Fi · 312 MB", or "Waits for a connection · 312 MB" | Cancel button | Menu: Download now (only with a connection), Cancel download |
| Downloading | "128 of 312 MB" | Progress ring with Pause in it | Menu: Pause, Cancel download |
| Paused | "Paused · 128 of 312 MB" | The ring, stopped, with Resume in it | Menu: Resume, Cancel download |
| Checking | "Checking the download…" | Ring without a value | |
| On this phone | "312 MB · December 2026" | Menu: Show on map, Delete | Show on map |
| Update waits | "Update · 318 MB" | Menu: Update, Show on map, Delete | Show on map |
| Failed, after 3 tries | "Failed:" and the reason, in `error` | Try again button | Menu: Try again, Cancel download |

- Progress shows once, as the ring; the sizes show once, in the line.
- A download started on mobile data, with **Download on Wi-Fi only** on, asks: **Wait for Wi-Fi** or
  **Download now**. With the switch off it starts at once. Without a connection it waits.
- Cancel download removes what was fetched. Delete asks first.
- Not enough room on the phone is a snackbar that names both sizes.
- With TalkBack, the row says its state and the button its action with the region's name
  ("Download Zürich").

## Slices

Each slice is one pull request. It records new reference screenshots for the screens it changes
(phone and tablet, light and dark, and the largest font), adds tests for the behaviour, updates the
feature docs, and gives in its description the numbers of its row in [Measuring](#measuring).

A slice that renames or moves a control also changes, in the same pull request, everything that
finds the app's controls by their texts and labels:

- the emulator tests in `scripts/ci/` that tap or read them;
- the frame timing paths (`FrameTimingBenchmark` in `baselineprofile/`);
- the Baseline Profile generator (`BaselineProfileGenerator` in `baselineprofile/`, which finds
  "Settings", "What is stored online", "Show my location", and since slice 4 "Search" and
  "Restaurants"). `check` only compiles it: after such
  a change, and after any change to what the start runs (slices 2 and 6 at least), run the
  `baseline-profile` workflow on the branch and commit the profile it makes
  ([Baseline Profile](../development.md#baseline-profile)).

### 1. Theme tokens

Built: the colour scheme, shapes, spacing and elevation tokens, `ui/Motion.kt`, the Rounded icons in
one object and the map's colours in one file ([Look and motion](../features/theme.md)), and the
frame timing harness with today's baseline ([Measuring](#measuring)).

### 2. Map chrome

Built ([Map](../features/map.md#controls)): Settings in the 56 dp search bar, the 48 dp round
buttons on one axis, the credits chip and **Map data**, the fades and the map alone, the compass and
scale bar, the zoom buttons with Settings → Map → **Zoom buttons**, the three camera moves and My
location following you, the offline icon without a connection, and the Layers panel's slide. The
idle map has 5 tap targets and 2 texts of 36 characters (`MapChromeTest`). Two details changed while
building it, each with its decision line: the compass is the app's own button, not maplibre-compose's
(it must stand in the buttons' column), and My location follows you, so its filled icon has a state
to say.

### 3. Place sheet

Built ([Place pages](../features/places.md#layout)): `ui/MapSheet.kt` on `AnchoredDraggableState`
with its stops, spring, fling rule, close by a drag and the handle's TalkBack actions; the place
sheet's lowest stop with 3 tap targets (handle, Directions, Bookmark; 10 before, counted by
`PlaceIconActionsTest`), Share and More over it; `titleMedium` section titles without dividers, one
**Add** row, grey bars for every part that loads, one clock; the place card gone, a link read in
the same sheet with grey bars; the track, Layers and Map data on the sheet; one side panel
(`ui/SidePanel.kt`, 360 or 400 wide) with the header at its top; the pin growing in. Two details
changed while building it, each with its decision line: the map's camera takes no `viewportInsets`
(see [The map under a sheet](#the-map-under-a-sheet)), and a signed-out place has Directions alone
at the lowest stop.

### 4. Search

Built ([Search](../features/search.md#the-search-page)): the bar growing into the search page, which
opens on the grid of 8 kinds (each a `SearchCategory`, with its own icon) over Bookmarks and the
recent searches; the result row (icon in a 40 dp tonal circle, name, "Café · 790 m · Open", address,
Pubky mark); a list that starts with a result, with the chips only while they change it, one
"Elsewhere" title and one line in plain words on what is missing; grey rows while a search runs;
the results sheet on `ui/MapSheet.kt`; a picked row growing into the place sheet's header; the pins
fading in. The search page has 16 tap targets (10 before: 8 of its own and 2 of the map under it,
which are out of reach now), the results over the map 11 as before, the sheet at its lowest stop 2
(`SearchTapTargetsTest`). Details that changed while building it, each with its decision line: the
address keeps a line of its own under the facts; a list wholly elsewhere has no title; the grey rows
and the results cross-fade as rows of one list; the place sheet takes the results sheet's place at
once instead of rising again; the grid is two tiles wide where its longest word does not fit a
quarter of the width; a tile's search is no recent search.

### 5. Route planning and guidance

Built ([Directions and guidance](../features/directions.md)): **Directions** changes the screen to
route planning, with the route panel in the search bar's place (Back, the two ends on one line,
swap, the tabs Car, Bike, Walk: 7 tap targets) and the route in the place's sheet or side panel
(its time, the arrival time, **Start** and **More** at the lowest stop: 3 tap targets, 12 before,
counted by `RoutePlanningTest`; the steps as its page); one line and one action for what stands in
a route's way; a tap on an end searching for that end; guidance with the banner, a bar with the
time left, the arrival time and **End** (a tonal button), and round Voice and Re-centre buttons (3 tap targets,
`GuidanceViewsTest`); the route line drawing in and the turn changing with a slide. Details that
changed while building it, each with its decision line: the route shares the place's sheet instead
of a sheet of its own, the panel is 104 dp high and the sheet's lowest stop 108 dp (the panel's
rows are the search bar's 56 dp and a 48 dp tab row), the panel and the bar are two
`AnimatedVisibility` instead of one `AnimatedContent`, a tapped step shows in the sheet's lowest
stop in the time's place, and **More** opens **Map data** for the credits.

### 6. Settings, Offline maps and Bookmarks lists

Built ([Settings and servers](../features/settings-and-servers.md#the-rows),
[Offline maps](../features/offline.md#the-list-of-areas),
[Pubky social](../features/pubky-social.md#the-bookmarks-screen)): one row family, group title,
intro paragraph, badge and radio row for every list page (`ui/ListParts.kt`); Settings in five
groups with an icon on each row and an end that says what a tap does, and Map data opening the
map's own sheet; a custom area's row as a region's row, with the download's ring following its
share; the Bookmarks page saying once where its rows are kept; screens that slide
(`ui/ScreenTransitions.kt`). Tap targets, counted by `ListTapTargetsTest` on the same fixtures before
and after: Settings 20 → 16, Offline maps 19 → 21 (each custom area's row now has its one control
and a tap that opens its menu), Bookmarks 4 → 4 and its Bookmarked places 6 → 6, with 5 → 3 badges.
Details that changed while building it, each with its decision line:

- A row that opens a dialog (Theme, Map data, Clear search history) ends in nothing, as Android's
  own Settings does: a chevron promises a page.
- A page that lists one kind of thing (the regions, the servers, the apps) has no icons; only
  Settings' own rows have one each.
- The Bookmarks page says where its rows are kept only when more than half of them are kept there;
  without such a majority each row keeps its badge.
- A custom area's line names what it fetched so far ("6.3 MB so far"): MapLibre does not know an
  area's whole size ahead.
- A sheet's and a place page's section titles stay `titleMedium`; the one title is a list page's.
  The licence list keeps AboutLibraries' tinted badges, and a departure keeps its line's badge.

### 7. Notices

Built ([Map](../features/map.md#notices)): `map/MapNotices.kt` with the priorities and the one chip
in place of the status line (`map/DegradedBanner.kt`), the "could not load" card and the "Search
this area" pill; the list of missing parts with **Try again** (`ServiceHealth.tryAgain`); the update
chip in place of the snackbar; "Can't reach Pubky places". With two missing parts and an update the
map has 6 tap targets and 66 characters of text (7 and 122 before), with the map unable to load as
well 6 and 63 (8 and 173), counted by `NoticesTapTargetsTest`. The Synonym-blocked test opens the
list and reads the homeserver in it. Details that changed while building it are under
[Notices](#notices).

## Measuring

Frame timing is measured by the `frame-timing` job of CI: Macrobenchmark runs each path on the
shrunk build on CI's emulator, against recorded answers.
[Frame timing in CI](../development.md#frame-timing-in-ci) says how, what the numbers are and how
they are gated.

- **Baseline and spread.** Each path ran three times on one commit of the UI before the redesign
  (the table below). A path's baseline is the median of the three P50, P90 and P99 values; its spread
  is the highest minus the lowest of the three, for P90 and for P99. The gate reads the baseline
  recorded the same way on main after the slices that changed the paths, from five runs of main
  9cf7d141 (`scripts/ci/frame-timing-baseline.json`), its spread with each run's runner speed taken
  out for the paths over 32 ms.
- **Gate.** P99 is at most 32 ms plus the path's P99 spread, and the spread counts for 4 ms at most:
  in steady state no more than one frame in a hundred runs over two 60 Hz frames. The longest frame
  is reported, not gated, because CI's emulator stalls single frames. A path whose baseline is
  already over 32 ms must not get worse at P90 by more than 30 %, nor at P99 where its baseline P99
  is steady (spread at most 15 % of it) and the path or its baseline drew at least 300 frames, until
  a slice brings it under; an unsteady or thin P99 is reported. Those 30 % count from the baseline
  scaled by the runner's speed, read from the other paths' P50 (between 1.0 and 1.25).
  Every path is over 32 ms on CI's emulator today (the gate's baseline P50 27 to 99 ms, P99 117 to 600 ms: the
  emulator draws in software), and runs of one commit on different runners differ by about a quarter, so the 32 ms
  rule and its 4 ms cap apply only once a path gets under it. More iterations would steady P99 but
  cost about 3 minutes each: 15 would make the job about 55 minutes instead of 24.
- **A slice's part.** A slice that animates a path keeps it within the gate, extends the path in
  `FrameTimingBenchmark` when it adds a state to it; the gate's baseline is recorded again on main
  after a slice that changed a path, and the table here when a slice brings a path under 32 ms.
  Slice 2 adds `mapAlone`.
- **What it does not see.** MapLibre renders the map on its own thread, so the time to draw a
  camera move, the route line and the pins is not in these numbers. Their check is the emulator
  tests' screenshots at the start and the end of each move.

Baseline on CI's emulator (API 35, software GPU), three runs of one commit before the theme changed,
`frameDurationCpuMs` in ms. Spread is the highest minus the lowest of the three runs.

| Benchmark | Path | Slice | Baseline P50 / P90 / P99 | Spread P90 / P99 |
| --- | --- | --- | --- | --- |
| `mapPan` | 6 swipes over the idle map, a pinch out and in | 2 | 99.8 / 157.2 / 198.1 | 13.5 / 24.8 |
| `mapAlone` | 6 taps on the empty map | 2 | new in slice 2: no path before it (a tap on the empty map did nothing) | |
| `placeSheet` | Open a place at half; drag to lowest, half, full, half, lowest; drag down to close | 3 | 77.2 / 125.6 / 347.3 | 20.2 / 38.7 |
| `searchOpen` | Tap search, type "kunsthaus", wait for results, drag the sheet, Back (since slice 4 also: pick a result and go back to the results) | 4 | 108.9 / 167.3 / 439.8 | 23.0 / 208.2 |
| `routePlan` | Directions on a place, each mode, the steps, Start, 10 s of a replayed drive, End | 5 | 97.9 / 171.9 / 462.3 | 18.4 / 163.8 |
| `settingsLists` | Settings, scroll, Offline maps, Back, Back | 6 | 32.1 / 124.8 / 235.5, with the region list (see below) | 15.8 / 22.7 |
| `notices` | Before slice 7: a search no server answers on the map ("Search is offline"), then leaving search; twice. Since slice 7: no Pinakes answers ("Can't reach Pubky places"); twice the chip's list, Try again, Back; then a swipe puts the chip away. These numbers are the old path's; the gate's baseline is the chip's | 7 | 113.5 / 200.5 / 265.4 | 39.3 / 56.1 |
| `layersPanel` | Open Map layers, switch street-level photos on and off, Back; three times | Layers | none: one run on the old panel gave 122.1 / 159.2 / 273.1 (700 frames), the new panel 114.9 / 147.1 / 247.8 (738 frames); reported, not gated | |
| `streetView` | A place's photo opened in street view, four turns, a pinch, a step, two turns, Back twice | Street view | new with street view: the viewer before could not walk (see the pull request) | |
| `streetViewDrag` | Street view opened before the measurement; eight turns, a pinch in and out | Street view | new with street view: the viewer before turned a 360° photo in a scroll view (see the pull request) | |

`settingsLists`' first baseline (28.9 / 130.0 / 231.2, spread 7.6 / 78.8) predated the region list
on Offline maps. Its row is the page with the region list: three runs of main commits with the same
Settings and Offline maps code, each divided by its runner's factor (1.18), 573 frames. It is no
slower than before the region list (P90 124.8 against 130.0 ms).

Each slice's description also gives the tap-target counts of [Today, measured](#today-measured) for
the screens it changes, counted by a test, with the before and after screenshots.
