# Redesign: a clean, calm, animated map-first UI

Status: Draft.

This is the spec for the redesign of Pubky Maps. It is built in seven slices, one pull request
each, in the order of [Slices](#slices). Each slice moves the behaviour it builds into the matching
`docs/features/*.md`; this file then keeps only what is still to build.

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
6. Plain words. Server names (Pinakes, Photon, homeserver) stay in Settings, not on the map.
7. Everything works with animations removed, with TalkBack and at the largest font.

## Today, measured

Counted from the reference screenshots (`androidApp/screenshots/`), the emulator screenshots of CI
and the code.

| Screen | Tap targets today | After |
| --- | --- | --- |
| Idle map | 7: search bar, Settings, Layers, My location, 3 credit links. Plus 2 always-on texts, 66 characters: the search hint and the credits line | 5: search bar, Settings in the bar, Layers, My location, credits. Plus 2 texts, 21 characters |
| Idle map while you move it | 7 | 3: search bar, Settings, credits |
| Place sheet at its lowest height, signed in | 10: handle, Close, 8 icon actions | 3: handle, Directions, Bookmark |
| Directions at the sheet's lowest height | 18 in the sheet (46 % of the screen, 76 % at the largest font) | 3 in the sheet (handle, Start, More), 6 in the top panel |
| Guidance | 7, with 5 credit links | 3: voice, End, credits |

The idle map is already sparse. The clutter is in the states that add to it:

- **Nothing is animated.** Outside the two sheets, the licence list and a dragged server row, every
  notice, card, panel and overlay appears in one frame. No camera move sets a duration, and no code
  reads Android's "Remove animations".
- **Two sheet components.** The results sheet (`map/ResultsSheet.kt`, `AnchoredDraggableState`,
  24 dp handle, 3 dp shadow) and the place sheet (`place/PlaceSheet.kt`, `Animatable`, 20 dp handle,
  6 dp shadow). The map does not follow either.
- **A theme of four colours.** `ui/Theme.kt` sets the primary roles to blue; every other role is
  Material's violet default, so buttons are blue on pink-white sheets. The Pubky teal (`#00897B`) is
  only a map constant.
- **Many values for one thing.** 10 corner radii (2 of 53 uses go through `MaterialTheme.shapes`),
  8 container fills over the map, 8 section-title styles, 5 badge styles, 3 page widths, row text
  that starts at 5 different x positions, 34 colour literals outside the theme.
- **Things said more than once.** Credits twice on the results, directions and guidance screens; two
  Close buttons and two share icons in the directions sheet; a routing failure said twice during
  guidance; an update announced by a dot, a snackbar and a card.
- **Stacked status lines.** The missing-services line grows from a pill to a three-line block
  ("Can't reach your homeserver · Can't reach Pinakes · Search is offline") under a second notice
  with another radius.

## Map chrome

### Controls on the idle map

| Control | Place | Size and look | Shows |
| --- | --- | --- | --- |
| Search bar | Top, 16 from the edges and the status bar | 56 high, full width, pill. Search icon, hint "Search", Settings icon button (48) at its end | Always |
| Offline icon | In the search bar, before Settings | 48 target, `cloud_off` | Only in Offline mode or without a connection ([Offline](#offline-mode-and-regions)) |
| Layers | Bottom end, over My location, 12 apart | 48 round | Always |
| My location | Bottom end, 16 from the edges | 48 round, icon in `primary`; filled icon while the map follows you | Always |
| Credits | Bottom start, 16 from the edges | One chip, "© OpenStreetMap", `labelSmall`, 48 high touch target. A tap opens **Map data**: every credit of what is on screen (map, search, routing) and **Report a map error** | Always |
| Compass | Top end, 8 under the search bar | 48 round | Only while the map is turned or tilted |
| Scale bar | Bottom start, 8 over the credits | Text and bar, not tappable | While the zoom changes and 1.5 s after |
| Zoom in, zoom out | Bottom end, over Layers | One 48 x 96 pill | Off by default. On with Settings → Display → **Zoom buttons**, and always while TalkBack or Switch Access is on |
| Notice | Top centre, 8 under the search bar, at most 480 wide | One chip ([Notices](#notices)) | Only when there is one |

Every round button is 48, on one vertical axis. The 56 dp My location and the 4 dp shift of Layers
go. Settings shows the update dot as today.

### When controls fade and hide

| When | What happens |
| --- | --- |
| You move the map (a pan, zoom or turn by gesture that lasts 250 ms) | Layers, My location, the zoom buttons and the notice fade out. They fade in 400 ms after the map rests. The search bar, the credits and the compass stay. A move the app makes (a search result, My location) fades nothing |
| You tap the map where there is no place, with nothing open | The search bar slides up and the buttons fade: only the map and the credits are left. Another tap or Back brings them back |
| A sheet is at its lowest or half height | Layers, My location and the credits ride on the sheet's top edge, 12 over it |
| A sheet rises over half | They fade with the sheet's last 64 dp and are gone at full height |
| Route planning | The route panel takes the search bar's place; the buttons stay |
| Guidance | The banner takes the search bar's place. Bottom end: voice, and **Re-centre** only after you moved the map. No Layers, no compass, and nothing fades while you move the map |
| Area picker | Only the picker's bar and card, as today |
| TalkBack or Switch Access is on, or animations are removed | Nothing fades on a move and a tap hides nothing |

A faded control takes no tap (alpha under 0.5) and TalkBack never meets one, because nothing fades
while TalkBack is on.

### Landscape and tablets

| Screen | Layout |
| --- | --- |
| 600 to 839 wide (a phone in landscape) | A side panel 360 wide at the start, 16 from the edges, takes the place of every bottom sheet. The search bar is the panel's top |
| 840 or wider (a tablet) | The same panel, 400 wide |
| Both | Round buttons bottom end. Credits and the scale bar at the bottom start of the map beside the panel. The notice at the top centre of the map beside the panel |

The panel is one container (corner 28, as a sheet): search, results, the place page and route
planning change inside it. A place page's header and Close stay at the panel's top while the page
scrolls.

## Bottom sheets

One component, `ui/MapSheet.kt`, for every sheet on a phone: results, place, route, layers.

### Heights

| Sheet | Lowest | Half | Full |
| --- | --- | --- | --- |
| Place | Handle, name (2 lines at most), one line "Café · 790 m · Open", **Directions** (filled, with its word) and Bookmark. Measured, about 160 plus the navigation bar, at most 40 % of the screen | Half the screen: adds Share and **More** (every other action), then the first details | Its top stops 8 under the search bar: the whole page scrolls |
| Results | Handle and the first result | Half the screen | Its top stops 8 under the search bar |
| Route | Handle, "5 min · 1.4 km", arrival time, **Start**, **More** (Share as GPX file, credits, Report a map error). About 128 | Half the screen: the steps | Its top stops 8 under the route panel |
| Layers | The panel's content, one height, with a 32 % scrim | none | none |

### Drag, fling and spring

- Stops are `AnchoredDraggableState` anchors: hidden, lowest, half, full.
- A release at 400 dp/s or faster goes to the next stop in its direction and never skips one. A
  slower release goes to the nearest stop (`ui/SheetFling.kt`, unchanged).
- The sheet settles with `spring(dampingRatio = 0.8f, stiffness = 380f)`, started at the finger's
  speed. This is the one spring in the app that overshoots (about 1.5 %).
- The handle is a 48 high touch strip with a 32 x 4 pill. A tap steps lowest → half → full →
  half.
- The page or list drags the sheet too: up raises the sheet before the list scrolls; down with the
  list at its top lowers it (as today).
- Dragging down from the lowest stop closes a place, route or layers sheet. A phone sheet has no
  Close button; Back closes it too. The side panel keeps Close. The results sheet stays at its
  lowest stop: the search bar's Back closes search.
- A stop whose height changes (a route arrives, the hours load) is animated to, not jumped to.
- Top corners are 28. The sheet's content fades in with the sheet's first 64 dp.

### The map under a sheet

- `MaplibreMap`'s `viewportInsets` follow the sheet up to half height, and the side panel's width,
  so "the middle of the map" is the middle of what you see. Above half they stay at half.
- The insets change when the sheet settles, not on each frame of a drag.
- A place opened from the map is moved only when the sheet would cover it; a search result or a
  link's place goes to the middle of the map left in view (as today).

### A sheet with TalkBack

The handle says its state ("Collapsed", "Half open", "Open") and has the actions Expand, Collapse
and Close. A sheet is a pane with the place's name or "Search results" as its title, so TalkBack
announces it when it opens.

## Tokens

Slice 1 puts these in `ui/Theme.kt` (colours, shapes), `ui/Tokens.kt` (spacing, sizes) and
`ui/Motion.kt`. After it, UI code holds no colour, radius or duration literal.

### Spacing and sizes

| Token | dp | Use |
| --- | --- | --- |
| `Space.xs` | 4 | Icon to its label's baseline gap, chip inner gaps |
| `Space.sm` | 8 | Between a control and the next element, between chips |
| `Space.md` | 12 | Between stacked map buttons, inside chips |
| `Space.lg` | 16 | Screen margin, list row padding, inside cards and sheets |
| `Space.xl` | 24 | Over a section title |
| `Space.xxl` | 32 | Between groups on an empty or intro page |
| Touch target | 48 at least | Everything tappable, 8 apart at least. This includes the credits chip, the sheet handle and the "Add tag" pill, which are under 48 today |
| Page width | 720 | Every full page on a wide screen (the write pages' 640 goes) |

Today 88 % of spacing literals are already 4, 8, 12, 16 or 24; the 2, 6 and 10 dp ones move to the
nearest token.

### Corner radii

Material 3's shapes, always through `MaterialTheme.shapes`.

| Shape | dp | Use |
| --- | --- | --- |
| `extraSmall` | 4 | The area picker's frame, chart marks |
| `small` | 8 | Tag pills, badges, chips |
| `medium` | 12 | Photos and cards inside a sheet or page |
| `large` | 16 | Cards that float over the map (guidance banner and bar, track card, picker card) |
| `extraLarge` | 28 | Sheets (top corners), the side panel, dialogs |
| full | pill | Search bar, round buttons, buttons, the notice chip, the credits chip |

### Type

Material 3's type scale in the system font (Roboto on most phones): no font file in the APK, and
every script the map shows is covered. No text sets a size or a weight of its own.

| Role | sp | Use |
| --- | --- | --- |
| `headlineSmall` | 24 | Guidance's distance ("150 m") |
| `titleLarge` | 22 | A place's name, a route's time and length, page titles |
| `titleMedium` | 16 | Section titles inside a sheet or page (today 22 sp SemiBold), card titles, guidance's street |
| `titleSmall` | 14 | List section titles, in `primary` |
| `bodyLarge` | 16 | List headlines, the search field, Post text |
| `bodyMedium` | 14 | Supporting lines, the notice chip, descriptions |
| `bodySmall` | 12 | Dates, step distances, counters |
| `labelLarge` | 14 | Buttons, chips, the download chip |
| `labelMedium` | 12 | Badges, a row's distance |
| `labelSmall` | 11 | The credits chip |

### Elevation and containers

| Level | Light | Dark | Use |
| --- | --- | --- | --- |
| Page | `surface`, no shadow | `surface` | Full pages |
| Over the map | `surfaceContainerLowest`, 3 dp shadow | `surfaceContainerHigh`, 1 dp `outlineVariant` edge, no shadow | Search bar, round buttons, floating cards |
| Sheet and side panel | `surfaceContainerLow`, 3 dp shadow | `surfaceContainerLow`; the side panel has the edge | Every sheet |
| Inside a sheet | `surfaceContainerHigh`, no shadow | the same | Cards, the step preview, skeleton bars |
| Notice chip | `surfaceContainerHighest`; `errorContainer` when the map cannot load | the same, with the edge | [Notices](#notices) |
| Selected | `secondaryContainer` | the same | Picked chips, rows, mode tabs |

Shadows are 0 or 3 dp; only a row being dragged has 6 dp. The dark edge is the rule of
[UI and UX decisions](../decisions/ui-ux.md#dark-theme), kept.

### Colour

A full Material 3 scheme from the Pubky teal `#00897B` (hue 185, chroma 42 in HCT). The surfaces are
neutral greys with a trace of teal (chroma 4), so the map stays the most colourful thing on screen.

| Role | Light | Dark | Use |
| --- | --- | --- | --- |
| `primary` / `onPrimary` | `#006B5F` / `#FFFFFF` | `#70D8C8` / `#003731` | Filled buttons, links, section titles, the guidance banner |
| `primaryContainer` / on | `#BCECE2` / `#00201C` | `#204E47` / `#BCECE2` | The update card, the download chip |
| `secondary` / `onSecondary` | `#4A635E` / `#FFFFFF` | `#B1CCC6` / `#1C3531` | Rarely: a second filled button |
| `secondaryContainer` / on | `#CCE8E2` / `#06201C` | `#334B47` / `#CCE8E2` | Selected chips, rows and tabs, tonal buttons, badges |
| `tertiary` / `onTertiary` | `#456179` / `#FFFFFF` | `#ADCAE5` / `#143349` | Not used alone |
| `tertiaryContainer` / on | `#CBE6FF` / `#001E31` | `#2D4A60` / `#CBE6FF` | The "Public" badge |
| `error` / `onError` | `#BA1A1A` / `#FFFFFF` | `#FFB4AB` / `#690005` | Errors, "Closed" |
| `errorContainer` / on | `#FFDAD6` / `#410002` | `#93000A` / `#FFDAD6` | The "map could not load" notice |
| `surface` / `onSurface` | `#F7FAF8` / `#191C1B` | `#101413` / `#E0E3E1` | Pages and text |
| `onSurfaceVariant` | `#3F4946` | `#BEC9C5` | Supporting text, icons |
| `surfaceContainerLowest` | `#FFFFFF` | `#0B0F0E` | |
| `surfaceContainerLow` | `#F2F4F2` | `#191C1B` | |
| `surfaceContainer` | `#ECEEEC` | `#1D201F` | |
| `surfaceContainerHigh` | `#E6E9E7` | `#272B2A` | |
| `surfaceContainerHighest` | `#E0E3E1` | `#323534` | |
| `outline` / `outlineVariant` | `#6F7976` / `#BEC9C5` | `#899390` / `#3F4946` | Field borders / hairlines and the dark edge |
| `inverseSurface` / on / `inversePrimary` | `#2D3130` / `#EFF1EF` / `#70D8C8` | `#E0E3E1` / `#2D3130` / `#006B5F` | Snackbars and their action |
| `success` (the app's own) | `#066026` | `#88D990` | "Open" |

Contrast (WCAG 2.1, computed for these values): `onSurface`, `onSurfaceVariant`, `primary`, `error`
and `success` are at least 4.5:1 on `surface` and on every `surfaceContainer` role, and every "on"
colour is at least 4.5:1 on its container, in light and dark. The lowest pairs are 4.97:1 (light
`primary` on `surfaceContainerHighest`; dark `inversePrimary` on `inverseSurface`). `outline` is
at least 3:1 on every surface. This meets AA for text and for the edges of controls. White on the
seed `#00897B` is only 4.32:1, which is why `primary` is the darker `#006B5F`. Slice 1 adds a unit
test that computes these pairs.

What the map itself draws keeps its colours, in one file (`ui/MapColors.kt`): Pubky places teal
`#00897B`, pins red `#D93025`, the route blue `#1A73E8`, Bookmarks `#7B1FA2`, tracks `#8E24AA`,
street-level photos `#FF6F00`. The route stays blue so it reads apart from the teal Pubky places.

### Icons

Material Symbols Rounded (weight 400, optical size 24, unfilled; filled only for "on": a Bookmark
set, My location following, a layer shown). Rounded, not Outlined, because its round ends match the
round buttons, pills and 28 dp sheet corners, and it stays readable at the 18 sp label size. The
icons stay hand-written vectors with no icon library, in one object (`ui/AppIcons.kt`; the four
objects with 77 vectors and their duplicates merge). One icon has one meaning:

| Icon | Only for |
| --- | --- |
| `close` | Close or dismiss. Clearing the search text is `cancel`; ending guidance is a button with the word "End" |
| `share` | Share. The iOS-style share icon goes; "Share as GPX file" is a menu item |
| `cloud_off` | Offline. The second offline icon in search goes |
| `navigation` | Start and Re-centre. The off-route banner uses `wrong_location` |

## Motion

Springs are Material 3's standard motion scheme, read from `MaterialTheme.motionScheme` (Material 3
1.4.0, which Compose Multiplatform's material3 1.9.0 builds on):

| Name in this spec | Compose | Spring | Feels like |
| --- | --- | --- | --- |
| spatial | `defaultSpatialSpec()` | damping 0.9, stiffness 700 | about 300 ms |
| spatial fast | `fastSpatialSpec()` | 0.9, 1400 | about 200 ms |
| spatial slow | `slowSpatialSpec()` | 0.9, 300 | about 450 ms |
| effects | `defaultEffectsSpec()` | 1.0, 1600 | about 200 ms |
| effects fast | `fastEffectsSpec()` | 1.0, 3800 | about 100 ms |
| sheet | `ui/Motion.kt` | 0.8, 380 | about 400 ms, 1.5 % overshoot |

Spatial springs move and size things; effects springs fade and tint them.

### Transitions

| Transition | Motion | Compose API |
| --- | --- | --- |
| Buttons fade when you move the map | Out: effects fast. In: effects, 400 ms after the map rests | `animateFloatAsState` into `Modifier.graphicsLayer { alpha }` (no layout, no recomposition) |
| Map alone (tap on the map) | Search bar slides up by its height and fades: spatial. Buttons: effects | `AnimatedVisibility(slideInVertically + fadeIn)` |
| Compass and scale bar | Fade: effects | maplibre-compose's `DisappearingCompassButton`, `DisappearingScaleBar` |
| Sheet opens (place preview in) | Hidden → lowest or half: sheet spring. Content fades in over the first 64 dp | `AnchoredDraggableState.animateTo` |
| Sheet settles after a drag | Sheet spring from the finger's speed | `AnchoredDraggableDefaults.flingBehavior` with the sheet spring |
| A result row becomes the place sheet | The row's bounds grow into the sheet's header: spatial | `SharedTransitionLayout`, `Modifier.sharedBounds` |
| A map pin becomes the place sheet | The place's pin grows from nothing to its size in 250 ms while the sheet opens. MapLibre draws the pin, so it cannot share bounds with Compose | `CircleLayer(radiusTransition = …)` |
| Search opens | The search bar grows into the search page: spatial. The 8 category tiles fade and scale from 0.92, 20 ms apart | `SharedTransitionLayout` + `sharedBounds`; `Modifier.animateEnterExit` |
| Results come in | Skeleton rows cross-fade to results: effects. Rows that move or join: spatial fast | `AnimatedContent`; `LazyColumn` + `Modifier.animateItem()` |
| Route panel in | The panel slides down from the top and fades in as the search bar fades out: spatial | `AnimatedContent(slideInVertically + fadeIn togetherWith fadeOut)` |
| Route line draws in | Start to end in 600 ms, standard easing | `LineLayer(gradient = …)` on a source with `lineMetrics`, the gradient's stop driven by `Animatable` |
| Marker drops or scales in | Result pins fade in and settle 8 dp down into place in 200 ms; the picked result gets a ring that grows in 250 ms. A dropped pin grows in as a place's pin does | `SymbolLayer(iconOpacityTransition, iconTranslateTransition)`; `CircleLayer(radiusTransition)`. An icon's size is a layout property and has no transition, so no pin animates its icon size |
| Camera to a place in view | 350 ms, easing (0.2, 0, 0, 1) | `mapState.animateCamera(update, CameraAnimation.Ease { … })` |
| Camera to a place out of view | Fly: zooms out, moves, zooms in. At most 1200 ms | `CameraAnimation.Fly { … }` |
| Camera to a fit (results, route, track, area) | 500 ms, the same easing | `animateCameraToBounds(…, CameraAnimation.Ease { … })` |
| Notice chip in and out | In: fade and slide down 8 dp, effects. Out: effects fast. A changed text cross-fades and resizes | `AnimatedVisibility`; `AnimatedContent` with `SizeTransform` |
| Snackbar | Material's own | `SnackbarHost` |
| A list item expands (opening hours, steps, a licence) | Height: spatial fast. The chevron turns 180° | `AnimatedVisibility(expandVertically + fadeIn)`; `animateFloatAsState` |
| A value changes in place (Bookmark set, My location following, a layer on) | Icon cross-fade and scale from 0.8: spatial fast | `AnimatedContent(scaleIn + fadeIn)` |
| A download's progress | The ring follows the value: effects | `animateFloatAsState` |
| Guidance's next turn | The new turn slides up as the old fades: spatial | `AnimatedContent(slideInVertically + fadeIn)` |
| A screen enters or leaves (Settings and its pages, write pages, Bookmarks, Account) | Forward: slides in from the end by a tenth of the width and fades, spatial; the old fades. Back: the reverse | `NavHost(enterTransition, exitTransition, popEnterTransition, popExitTransition)` |

The camera, the sheet, the search bar's shared bounds and the place sheet's shared bounds are the
only transitions over 300 ms.

Loading: content with a known shape shows static skeleton bars in `surfaceContainerHigh` and
cross-fades to the content (the place page's hours, card, Tags, Posts and photos; result rows;
departures). Skeletons do not shimmer. A spinner is only for a wait with no shape (signing in).

`SharedTransitionLayout`, `AnchoredDraggableState` and `MotionScheme` are stable, not experimental,
in the versions the app pins (Compose Multiplatform 1.12.2, which builds on AndroidX Compose 1.12.1,
and Material 3 1.4.0).

### Remove animations

Android's "Remove animations" sets the animator duration scale to 0. Compose passes it on as
`MotionDurationScale`, so every Compose animation above ends in its first frame. The rest follows
by hand, through one `reducedMotion()` in `ui/Motion.kt` that reads `MotionDurationScale`:

- The camera jumps (`setCameraPosition`), the route line shows whole, and pins show at full size.
- Controls do not fade when you move the map, and a tap on the map hides nothing.
- A skeleton changes to its content without a cross-fade.

A test runs each animated screen with the scale at 0 and checks that one frame later it shows its
end state.

### TalkBack

- Every control has a label; a control with a state says it (My location: "Following", the sheet's
  handle, a download's row).
- A new notice is a polite live region. A sheet is a pane with a title.
- Nothing is hidden only for the eye: what fades out is removed from the semantics tree, and while
  TalkBack is on nothing fades by itself.
- The zoom buttons show, since TalkBack takes the map's gestures.

## Notices

A notice is one chip under the search bar: an icon, one line of text (two at the largest font) and
at most one action. One chip shows at a time. A second waits; the chip never grows a second line of
parts.

| Priority | Notice | Text | Action |
| --- | --- | --- | --- |
| 1 | The map cannot load | "The map could not load" | Retry |
| 2 | No map of this area on the phone, in Offline mode or without a connection | "Download Zürich · 180 MB" | Tap downloads ([Offline](#offline-mode-and-regions)) |
| 3 | Results are open and you moved the map | "Search this area" | Tap searches |
| 4 | A service is missing | One part: its text in plain words ("Can't reach your Pubky data", "Can't reach places"). More: "Some services can't be reached" | Tap opens a sheet that lists each part with its own text and **Try again** |
| 5 | An update is ready | "Update ready" | Install. Replaces the snackbar; the dot on Settings and the card in Settings stay |

Rules:

- Without a connection, priority 4 shows nothing: the offline icon in the search bar says it once.
- A failure is said where it happens and only there: a route that fails says so in the route
  sheet, a search that fails in the results. The chip does not repeat it.
- What answers something you just did is a snackbar at the bottom, over the sheet: "Copied", a
  failed write, location refused (with its action). Material shows one at a time and queues the
  rest.
- Today's status line under the search bar, the "map could not load" card and the "Search this area"
  pill become this one chip.

## Offline mode and regions

The online map stays the default. Downloaded regions serve **Offline mode**, and the phone falls
back to them by itself when it has no connection. [Offline maps](../features/offline.md) describes
today's square areas; the region packs themselves are specified with the pack format.

### Offline mode

- The switch is the first row of Settings → Offline maps: **Offline mode**, "Use only what is on
  this phone: the map, search and place details of your regions." It is off by default.
- On, the app asks no server for the map, search, places or routes. Downloading and updating
  regions still use the network.
- On the map, Offline mode and a phone without a connection look the same: a `cloud_off` icon in
  the search bar and the hint "Search offline". There is no banner. A tap on the icon opens a small
  sheet: what is on ("Offline mode is on" or "No connection: showing your regions"), the same
  switch, and **Offline maps**.

### The download chip on the map

"Download Zürich · 180 MB" shows in the notice's place when all of these hold:

- Offline mode is on, or the phone has no connection.
- The map rests at zoom 7 or closer, and the smallest region around its centre is not on the phone.
- No sheet is over its lowest height, and neither guidance nor the area picker is open.

| State | Chip |
| --- | --- |
| Not on the phone | Download icon, "Download Zürich · 180 MB". A tap starts the download; on mobile data it asks first |
| Waiting | "Zürich waits for Wi-Fi" |
| Downloading | A progress ring, "Zürich · 42 %". A tap opens Offline maps |
| Done | "Zürich is ready" for 2 s, then the chip leaves |

Online with Offline mode off, the map never shows this chip.

### Settings → Offline maps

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
| Not on the phone | "312 MB" | Download button | Downloads; asks first on mobile data |
| Waiting | "Waits for Wi-Fi · 312 MB" | Cancel button | |
| Downloading | "128 of 312 MB" | Progress ring with Pause in it | |
| Paused | "Paused · 128 of 312 MB" | The ring, stopped, with Resume in it | |
| Checking | "Checking the download…" | Ring without a value | |
| On this phone | "312 MB · December 2026" | Menu: Show on map, Delete | Show on map |
| Update waits | "Update · 318 MB" | Menu: Update, Show on map, Delete | Show on map |
| Failed, after 3 tries | The reason, in `error` | Try again button | |

Progress shows once, as the ring; the sizes show once, in the line. Not enough room on the phone is
a snackbar that names both sizes. Delete asks first. With TalkBack, the row says its state and the
button its action with the region's name ("Download Zürich").

## Slices

Each slice is one pull request. It records new reference screenshots for the screens it changes
(phone and tablet, light and dark, and the largest font), adds tests for the behaviour, updates the
feature docs, the emulator scripts in `scripts/ci/` that tap or read the changed texts, and gives
in its description the numbers of its row in [Measuring](#measuring).

### 1. Theme tokens

Files: `ui/Theme.kt`, new `ui/Tokens.kt`, `ui/Motion.kt`, `ui/MapColors.kt`, `ui/AppIcons.kt`
(merges `write/WriteIcons.kt`, `place/PlaceIcons.kt`, `routing/RoutingIcons.kt`), every file with a
colour, radius or shadow literal, the `:baselineprofile` module, `.github/workflows/android.yml`.

- Before: four blue roles on Material's violet defaults; 34 colour literals, 10 radii.
  After: the scheme, shapes and tokens above; Rounded icons; map colours in one file.
- Before: no motion tokens, nothing reads "Remove animations". After: `ui/Motion.kt` with the
  springs, the camera animations and `reducedMotion()`. No transition yet.
- Adds the frame-timing benchmarks and records today's numbers, before any other change.

Checks: every reference screenshot recorded again and looked at. A unit test computes the contrast
pairs. A check fails the build on `Color(0x` outside `ui/Theme.kt` and `ui/MapColors.kt`, and on
`RoundedCornerShape(` outside `ui/`. The baseline table is filled in.

### 2. Map chrome

Files: `map/MapScreen.kt`, `map/MapRoute.kt`, `search/SearchViews.kt` (the bar), `map/MapLayers.kt`,
new `map/MapChrome.kt` (what shows when) and `map/CameraMoves.kt` (every camera move with its
animation), `settings/SettingsScreen.kt` and `config/SettingsCodec.kt` (Zoom buttons).

- Before: search bar and Settings as two shapes; 48 and 56 dp buttons; a credits line of three
  links. After: [Controls on the idle map](#controls-on-the-idle-map).
- Before: nothing fades, 13 camera moves with the library's default. After: the fade and hide
  rules, the compass and scale bar in their new places, the three camera animations.
- The Layers panel slides in and its scrim fades (`AnimatedVisibility`); slice 3 moves it onto
  `MapSheet`.

Checks: the idle count is 5 tap targets and 2 texts (a test counts the clickable nodes of the idle
screen). Unit tests for `MapChrome`'s rules, with TalkBack and with animations removed. Benchmarks
`mapPan` and `mapAlone`.

### 3. Place sheet

Files: new `ui/MapSheet.kt`, `place/PlaceSheet.kt`, `place/PlaceSheetState.kt`,
`place/PlacePage.kt`, `place/PlaceActionRow.kt`, `place/PlaceCard.kt` (goes: one design for a
place), `map/MapLayers.kt` (onto `MapSheet`), `map/KeepInView.kt`, `map/ShowPlace.kt`,
`map/PlacePin.kt`, `map/DroppedPin.kt`.

- Before: 10 tap targets at the lowest height; the sheet appears in one frame; drag does not close
  it. After: [Heights](#heights) and [Drag, fling and spring](#drag-fling-and-spring).
- Before: up to 10 section titles at 22 sp with dividers; empty Tags, Photos, Posts and Collections
  sections always shown when signed in. After: `titleMedium` titles, no dividers, and one
  **Add** row in place of the empty sections.
- Before: parts pop in and push the page down. After: skeletons for every part that loads.
- Before: sync state told four ways. After: one clock icon on what waits, explained once.
- The map follows the sheet through `viewportInsets`; the pin scales in.

Checks: unit tests for the stops, the fling rule and close-by-drag. A test for the handle's
TalkBack actions. Benchmark `placeSheet`. Tap targets at the lowest height: 3.

### 4. Search

Files: `search/SearchViews.kt`, `map/ResultsSheet.kt` (onto `MapSheet`), `map/MapScreen.kt` (the
search page), `search/SearchCategories.kt`, `map/SearchPins.kt`, `map/CategoryPins.kt`.

- Before: a tap on the bar cuts to a full page of Bookmarks and recent searches; the bar changes
  colour. After: the bar grows into the page, which opens on a grid of 8 kinds of place (4 x 2:
  Restaurants, Cafés, Bars, Supermarkets, Bakeries, Hotels, Pharmacies, Petrol stations), then
  Bookmarks, then recent searches. A tile runs today's search for that kind.
- Before: up to 5 rows before the first result; the scope said three ways; "Photon is not
  answering". After: results first; the chips only when they change the list; one status line in
  plain words.
- Before: a result row with two small labels at its end. After: icon in a 40 dp tonal circle, name,
  "Café · 790 m · Open", and a small Pubky mark for a place people referenced.
- Search credits move to **Map data**.

Checks: unit tests for the grid's kinds (each is a `SearchCategory`). Benchmark `searchOpen`.

### 5. Route planning and guidance

Files: `routing/DirectionsViews.kt`, `routing/GuidanceViews.kt`, `map/RouteLine.kt`,
`map/DirectionsRoute.kt`, `map/GuidanceRoute.kt`, `map/StartSearchRoute.kt`, `place/PlacePage.kt`
(the card leaves the header).

- Before: a card of 18 tap targets in the place sheet's header. After: **Directions** changes the
  screen to route planning. A top panel (about 112 high) in the search bar's place: Back, one line
  "Your location → Kunsthaus" (a tap chooses the start), swap, and the tabs Car, Bike, Walk. The
  route sheet at the bottom ([Heights](#heights)).
- Before: status sentences of 2 to 4 lines. After: one line and one action in the route sheet.
- Guidance: the banner (turn icon, distance, street), a bottom bar with the time left, the arrival
  time and **End**. Voice and Re-centre are round buttons. The destination's name, the routing
  credit and **Report a map error** leave the bar (the last two are in **Map data**).
- The route line draws in; the turn changes with a slide.

Checks: unit tests for the panel's states. Benchmark `routePlan`. Tap targets: 3 in the route sheet,
3 in guidance.

### 6. Settings, Offline maps and Bookmarks lists

Files: `settings/SettingsComponents.kt` and every `settings/*Screen.kt`,
`offline/OfflineMapsScreen.kt`, `write/SavedScreen.kt`, `account/AccountScreen.kt`,
`write/WriteComponents.kt`, `ui/PageBar.kt`, `App.kt` (screen transitions).

- Before: rows that open a page, a dialog or a link, clear data or do nothing look the same.
  After: one row family (leading icon 24 in `onSurfaceVariant`, `bodyLarge` headline, one
  supporting line, 16 padding, text always starting at 56): a chevron for a page, `open_in_new` for
  a link, a switch, or nothing for a row that only informs.
- Before: 9 section titles for 15 Settings rows. After: 5 groups (Account, Map, Privacy, Servers,
  About).
- Before: an area row with four heights, the progress as text and as a bar, a text button pulled
  left. After: the row of [Settings → Offline maps](#settings--offline-maps), for today's areas.
- Before: every Bookmarks row has a badge line. After: the page says once where its rows are kept;
  a row shows a mark only when it differs or waits.
- One section title, one intro paragraph, one badge and one radio row, in place of the 8, 4, 5 and
  3 copies. Screens slide.

Checks: a screenshot of each page; unit tests for the row states' texts. Benchmark `settingsLists`.

### 7. Notices

Files: new `map/MapNotices.kt` (the queue and its priorities), `map/DegradedBanner.kt` (goes),
`map/MapScreen.kt`, `status/ServiceHealth.kt` (texts), `update/UpdateViews.kt`,
`search/SearchViews.kt`, `AGENTS.md` and `scripts/ci/synonym-blocked.py` (they name the status
line).

- Before: two notices that stack, a line that wraps to three, a pill that jumps down under them.
  After: [Notices](#notices).
- Before: an update is a dot, a snackbar and a card. After: the chip, the dot and the card.

Checks: unit tests for the priority order and for "one at a time". The Synonym-blocked test reads
each missing part in the sheet. Benchmark `notices`.

## Measuring

Frame timing uses Macrobenchmark (`androidx.benchmark:benchmark-macro-junit4` 1.5.0) in the
`:baselineprofile` test module, which also generates the Baseline Profile; slice 1 adds the module
if it is not on main yet. It runs on CI's emulator (API 35, Pixel 6 profile, software GPU), as a
`frame-timing` job of `android.yml` for changes to the app.

Why Macrobenchmark and not JankStats: it measures the minified build people install, not the debug
build an instrumented JankStats test would run; it gives the 50th, 90th, 95th and 99th percentile
per run without measuring code in the app; `frameDurationCpuMs` leaves out the emulator's software
GPU; and the same module makes the Baseline Profile, which removes most first-run jank.

- **Build.** The `benchmarkRelease` variant (minified, not debuggable). It reads its server lists
  from a settings file the test pushes, so it runs on the recorded answers of
  `scripts/ci/*_fixture_server.py`, never on public servers.
- **Runs.** `FrameTimingBenchmark`, one test per path, `FrameTimingMetric`, 5 iterations, the first
  left out as warm-up. A script (`scripts/ci/frame_timing.py`) reads the JSON, prints the table into
  the job summary and applies the gate.
- **Numbers.** `frameDurationCpuMs` P50, P90 and P99 (the median of the iterations) and the frame
  count.
- **Gate.** P99 is at most 32 ms: in steady state no more than one frame in a hundred runs over two
  60 Hz frames. `FrameTimingMetric` reports no maximum, and CI's emulator stalls single frames. A
  path whose baseline is already over 32 ms must not get worse by more than 10 % at P90 and P99
  until a slice brings it under.
- **Limit.** An emulator's numbers are not a phone's. They compare one change with the last on the
  same emulator.
- **What it does not see.** MapLibre renders the map on its own thread, so the time to draw a
  camera move, the route line and the pins is not in these numbers. Their check is the emulator
  tests' screenshots at the start and the end of each move. Slice 2 adds a count of the map's own
  frames during `mapPan` and a camera flight (reported, not gated) and writes down how it reads it.

| Benchmark | Path | Slice | Baseline (slice 1 fills this in) |
| --- | --- | --- | --- |
| `mapPan` | 6 swipes over the idle map | 2 | |
| `mapAlone` | 6 taps on the empty map | 2 | new in slice 2 |
| `placeSheet` | Open a place; drag lowest → half → full → lowest; close | 3 | |
| `searchOpen` | Tap search, type "cafe", wait for results, drag the sheet, Back | 4 | |
| `routePlan` | Directions on a place, each mode, the steps, close | 5 | |
| `settingsLists` | Settings, scroll, Offline maps, Back, Back | 6 | |
| `notices` | A service goes missing and comes back | 7 | |

Each slice's description also gives the tap-target counts of [Today, measured](#today-measured) for
the screens it changes, counted by a test, with the before and after screenshots.
