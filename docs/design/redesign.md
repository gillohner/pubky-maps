# Redesign: a clean, calm, animated map-first UI

Status: Draft.

This is the spec for the redesign of Pubky Maps. It is built in seven slices, one pull request
each (two for the first), in the order of [Slices](#slices). Each slice moves the behaviour it
builds into the matching `docs/features/*.md`; this file then keeps only what is still to build.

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
- **Stacked status lines.** The missing-services line grows from a pill to a block of two lines,
  three at the largest font ("Can't reach your homeserver · Can't reach Pinakes · Search is
  offline"), under a second notice with another radius.

## Map chrome

### Controls on the idle map

| Control | Place | Size and look | Shows |
| --- | --- | --- | --- |
| Search bar | Top, 16 from the edges and the status bar | 56 high, full width, pill. Search icon, hint "Search", Settings icon button (48) at its end. While the field has focus or holds text, Back and clear take the place of the search icon, the offline icon and Settings | Always |
| Offline icon | In the search bar, before Settings | 48 target, `cloud_off` | Only in Offline mode or without a connection ([Offline](#offline-mode-and-regions)) |
| Layers | Bottom end, over My location, 12 apart | 48 round. Opens the Layers sheet: a switch per layer, and the **Offline mode** switch | Always |
| My location | Bottom end, 16 from the edges | 48 round, icon in `primary`; filled icon while the map follows you | Always |
| Credits | Bottom start, 16 from the edges | One chip with the copyright credits of the map style on screen, from its server-list entry ("© OpenMapTiles © OpenStreetMap" on the default style), `labelSmall`, one 48 high touch target. A tap opens **Map data**, a sheet with every credit of what is on screen in full, as links (the map's provider, search, routing), and **Report a map error** | Always |
| Compass | Bottom end, at the top of the buttons' column | 48 round | Only while the map is turned or tilted |
| Scale bar | Bottom start, 8 over the credits | Text and bar, not tappable | While the zoom changes and 1.5 s after |
| Zoom in, zoom out | Bottom end, over Layers | One 48 x 96 pill | Off by default. On with Settings → Map → **Zoom buttons**, and always while an assistive service is on (see below) |
| Notice | Top centre, 8 under the search bar, at most 480 wide | One chip ([Notices](#notices)) | Only when there is one |

Every round button is 48, on one vertical axis, 12 apart: from the top the compass, the zoom
buttons, Layers, My location. The 56 dp My location and the 4 dp shift of Layers go. Settings shows
the update dot as today.

An assistive service is on when touch exploration is on (TalkBack), or an enabled accessibility
service can perform gestures (Switch Access, Voice Access:
`AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES`). A password manager's service does not
count. One `rememberAssistiveService()` in `ui/` answers it.

### When controls fade and hide

| When | What happens |
| --- | --- |
| You move the map (a pan, zoom or turn by gesture that lasts 250 ms) | Layers, My location, the zoom buttons and the notice fade out. They fade in 400 ms after the map rests. The search bar, the credits and the compass stay. A move the app makes (a search result, My location) fades nothing |
| You tap the map where there is no place, with nothing open | The search bar slides up and the buttons fade: only the map and the credits are left. Another tap or Back brings them back |
| A sheet is at its lowest or half height | The whole column of round buttons and the credits ride on the sheet's top edge, 12 over it |
| A sheet rises over half | They fade over the 64 dp before the top of their column would reach the search bar (in route planning, the route panel), and are gone from there up (today's rule, with a fade) |
| Route planning | The route panel takes the search bar's place; the buttons stay |
| Guidance | The banner takes the search bar's place. Bottom end: voice, and **Re-centre** only after you moved the map. No Layers, no compass, and nothing fades while you move the map. On a wide screen the banner and the bar are as wide as the side panel, at the start |
| Area picker | Only the picker's bar and card, as today |
| An assistive service is on, or animations are removed | Nothing fades on a move and a tap hides nothing |

A faded control takes no tap (alpha under 0.5).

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
Map data and the offline sheet.

### Heights

| Sheet | Lowest | Half | Full |
| --- | --- | --- | --- |
| Place | Handle, name (2 lines at most), one line "Café · 790 m · Open", **Directions** (filled, with its word) and Bookmark. Measured, about 160 plus the navigation bar, at most 40 % of the screen | Half the screen: adds Share and **More** (every other action), then the first details | Its top stops 8 under the search bar: the whole page scrolls |
| Results | Handle and the first result | Half the screen | Its top stops 8 under the search bar |
| Route | Handle, "5 min · 1.4 km", arrival time, **Start**, **More** (Share as GPX file, credits, Report a map error). About 128 | Half the screen: the steps | Its top stops 8 under the route panel |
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

Slice 1b puts these in `ui/Theme.kt` (colours, shapes), `ui/Tokens.kt` (spacing, sizes) and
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
| Touch target | 48 at least | Everything tappable. This includes the credits chip, the sheet handle and the "Add tag" pill, which are under 48 today |
| Page width | 720; 640 | Full pages on a wide screen; write pages, as today |

Today 88 % of spacing literals are already 4, 8, 12, 16 or 24. The others move up: 2 to 4, 6 to 8,
10 to 12.

### Corner radii

Material 3's shapes, always through `MaterialTheme.shapes`.

| Shape | dp | Use |
| --- | --- | --- |
| `extraSmall` | 4 | The area picker's frame, chart marks |
| `small` | 8 | Tag pills, badges, chips |
| `medium` | 12 | Photos and cards inside a sheet or page |
| `large` | 16 | Cards that float over the map (guidance banner and bar, picker card) |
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
| `labelLarge` | 14 | Buttons, chips |
| `labelMedium` | 12 | Badges, a row's distance |
| `labelSmall` | 11 | The credits chip |

### Elevation and containers

| Level | Light | Dark | Use |
| --- | --- | --- | --- |
| Page | `surface`, no shadow | `surface` | Full pages |
| Over the map | `surfaceContainerLowest`, 3 dp shadow | `surfaceContainerHigh`, 1 dp `outlineVariant` edge, no shadow | Search bar, round buttons, floating cards |
| Sheet and side panel | `surfaceContainerLow`, 3 dp shadow | `surfaceContainerLow`; the side panel has the edge | Every sheet |
| Inside a sheet | `surfaceContainerHigh`, no shadow | the same | Cards, the step preview. Skeleton bars are `surfaceContainerHighest`, so they show inside a card too |
| Notice chip | `surfaceContainerHighest`; `errorContainer` when the map cannot load; `primaryContainer` for the download chip | the same, with the edge | [Notices](#notices) |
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
| `secondary` / `onSecondary` | `#4A635E` / `#FFFFFF` | `#B1CCC6` / `#1C3531` | |
| `secondaryContainer` / on | `#CCE8E2` / `#06201C` | `#334B47` / `#CCE8E2` | Selected chips, rows and tabs, tonal buttons, badges |
| `tertiary` / `onTertiary` | `#456179` / `#FFFFFF` | `#ADCAE5` / `#143349` | |
| `tertiaryContainer` / on | `#CBE6FF` / `#001E31` | `#2D4A60` / `#CBE6FF` | The "Public" badge |
| `error` / `onError` | `#BA1A1A` / `#FFFFFF` | `#FFB4AB` / `#690005` | Errors, "Closed" |
| `errorContainer` / on | `#FFDAD6` / `#410002` | `#93000A` / `#FFDAD6` | The "map could not load" notice |
| `surface` / `onSurface` | `#F7FAF8` / `#191C1B` | `#101413` / `#E0E3E1` | Pages and text. `background` / `onBackground` are the same |
| `surfaceVariant` / `onSurfaceVariant` | `#DAE5E1` / `#3F4946` | `#3F4946` / `#BEC9C5` | Supporting text, icons |
| `surfaceDim` / `surfaceBright` | `#D8DBD9` / `#F7FAF8` | `#101413` / `#363A39` | |
| `surfaceContainerLowest` | `#FFFFFF` | `#0B0F0E` | |
| `surfaceContainerLow` | `#F2F4F2` | `#191C1B` | |
| `surfaceContainer` | `#ECEEEC` | `#1D201F` | |
| `surfaceContainerHigh` | `#E6E9E7` | `#272B2A` | |
| `surfaceContainerHighest` | `#E0E3E1` | `#323534` | |
| `outline` / `outlineVariant` | `#6F7976` / `#BEC9C5` | `#899390` / `#3F4946` | Field borders / hairlines and the dark edge |
| `inverseSurface` / on / `inversePrimary` | `#2D3130` / `#EFF1EF` / `#70D8C8` | `#E0E3E1` / `#2D3130` / `#006B5F` | Snackbars and their action |
| `surfaceTint`, `scrim` | `primary`, `#000000` | the same | |
| `success` (the app's own) | `#066026` | `#88D990` | "Open" |

Contrast (WCAG 2.1, computed for these values): `onSurface`, `onSurfaceVariant`, `primary`, `error`
and `success` are at least 4.5:1 on `surface` and on every `surfaceContainer` role, and every "on"
colour is at least 4.5:1 on its container, in light and dark. The lowest pairs are 4.97:1 (light
`primary` on `surfaceContainerHighest`; dark `inversePrimary` on `inverseSurface`). `outline` is at
least 3:1 on `surface` and every `surfaceContainer` role. This meets AA for text and for the borders
that mark a control (a text field). The 1 dp dark edge uses `outlineVariant`, under 3:1: it only
sets a floating control off from a dark map; the control's icon or text is what marks it. White on
the seed `#00897B` is only 4.32:1, which is why `primary` is the darker `#006B5F`. Slice 1b adds a
unit test that computes these pairs.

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

Springs have the values of Material 3's standard motion scheme, written out in `ui/Motion.kt`.
Material 3 1.4.0, which the pinned compose material3 1.9.0 builds on, keeps `MotionScheme` and
`MaterialTheme.motionScheme` internal; they are public from Material 3 1.5.0, and `ui/Motion.kt`
can read them once the app is on it.

| Name in this spec | `ui/Motion.kt` | Spring | Feels like |
| --- | --- | --- | --- |
| spatial | `Motion.spatial` | damping 0.9, stiffness 700 | about 300 ms |
| spatial fast | `Motion.spatialFast` | 0.9, 1400 | about 200 ms |
| spatial slow | `Motion.spatialSlow` | 0.9, 300 | about 450 ms |
| effects | `Motion.effects` | 1.0, 1600 | about 200 ms |
| effects fast | `Motion.effectsFast` | 1.0, 3800 | about 100 ms |
| sheet | `Motion.sheet` | 0.8, 380 | about 400 ms, 1.5 % overshoot |

Spatial springs move and size things; effects springs fade and tint them.

### Transitions

| Transition | Motion | Compose API |
| --- | --- | --- |
| Buttons fade when you move the map | Out: effects fast. In: effects, 400 ms after the map rests | `animateFloatAsState` into `Modifier.graphicsLayer { alpha }` (no layout, no recomposition). A move is yours while `mapState.isCameraMoving` and `cameraMoveReason` is `CameraMoveReason.Gesture` |
| Map alone (tap on the map) | Search bar slides up by its height and fades: spatial. Buttons: effects | `AnimatedVisibility(slideInVertically + fadeIn)` |
| Compass and scale bar | Fade: effects | maplibre-compose's `DisappearingCompassButton`, `DisappearingScaleBar(visibilityDuration = 1.5.seconds)` |
| Sheet opens (place preview in) | Hidden → lowest or half: sheet spring. Content fades in over the first 64 dp | `AnchoredDraggableState.animateTo` |
| Sheet settles after a drag | Sheet spring from the finger's speed | `AnchoredDraggableState.animateTo(stop, Motion.sheet)`, the stop picked by `ui/SheetFling.kt` (`AnchoredDraggableDefaults.flingBehavior` has no speed threshold of its own) |
| A result row becomes the place sheet | The row's bounds grow into the sheet's header: spatial slow | `SharedTransitionLayout`, `Modifier.sharedBounds` |
| A map pin becomes the place sheet | The place's pin grows from nothing to its size in 250 ms while the sheet opens. MapLibre draws the pin, so it cannot share bounds with Compose | `CircleLayer(radiusTransition = …)` |
| Search opens | The search bar grows into the search page: spatial slow. The 8 category tiles fade and scale from 0.92, 20 ms apart | `SharedTransitionLayout` + `sharedBounds`; `Modifier.animateEnterExit` |
| Results come in | Skeleton rows cross-fade to results: effects. Rows that move or join: spatial fast | `AnimatedContent`; `LazyColumn` + `Modifier.animateItem()` |
| Route panel in | The panel slides down from the top and fades in as the search bar fades out: spatial | `AnimatedContent(slideInVertically + fadeIn togetherWith fadeOut)` |
| Route line draws in | Start to end in 600 ms, standard easing | `LineLayer(gradient = …)` on a source made with `GeoJsonOptions { lineMetrics = true }`, the gradient's stop driven by `Animatable` (a gradient has no transition of its own) |
| Marker drops or scales in | Result pins fade in and settle 8 dp down into place in 200 ms; the picked result gets a ring that grows in 250 ms. A dropped pin grows in as a place's pin does | `SymbolLayer(iconOpacityTransition, iconTranslateTransition)`; `CircleLayer(radiusTransition)`. An icon's size is a layout property and has no transition, so no pin animates its icon size |
| Camera to a place in view | 350 ms, easing (0.2, 0, 0, 1) | `mapState.animateCamera(update, CameraAnimation.Ease { duration = 350.milliseconds; easing = CubicBezier(0.2, 0.0, 0.0, 1.0) })` |
| Camera to a place out of view | Fly: zooms out, moves, zooms in. 600 ms when the place is within three screens, 1200 ms beyond | `CameraAnimation.Fly { duration = … }` |
| Camera to a fit (results, route, track, area) | 500 ms, the same easing | `animateCameraToBounds(…, CameraAnimation.Ease { … })` |
| Notice chip in and out | In: fade and slide down 8 dp, effects. Out: effects fast. A changed text cross-fades and resizes | `AnimatedVisibility`; `AnimatedContent` with `SizeTransform` |
| Snackbar | Material's own | `SnackbarHost` |
| A list item expands (opening hours, steps, a licence) | Height: spatial fast. The chevron turns 180° | `AnimatedVisibility(expandVertically + fadeIn)`; `animateFloatAsState` |
| A value changes in place (Bookmark set, My location following, a layer on) | Icon cross-fade and scale from 0.8: spatial fast | `AnimatedContent(scaleIn + fadeIn)` |
| A download's progress | The ring follows the value: effects | `animateFloatAsState` |
| Guidance's next turn | The new turn slides up as the old fades: spatial | `AnimatedContent(slideInVertically + fadeIn)` |
| A screen enters or leaves (Settings and its pages, write pages, Bookmarks, Account) | Forward: slides in from the end by a tenth of the width and fades, spatial; the old fades. Back: the reverse | `NavHost(enterTransition, exitTransition, popEnterTransition, popExitTransition)` |

Only the camera, a sheet, the two shared-bounds transitions and the route line take longer than
300 ms.

Loading: content with a known shape shows static skeleton bars in `surfaceContainerHighest` and
cross-fades to the content (the place page's hours, card, Tags, Posts and photos; result rows;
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
- Two rules are the app's own, through one `reducedMotion()` in `ui/Motion.kt` that reads
  `MotionDurationScale`: controls do not fade when you move the map, and a tap on the map hides
  nothing. A control that blinks in and out is worse than one that stays.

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

A notice is one chip under the search bar: an icon, a short text and at most one action. Each text
fits one line at the normal font and wraps, never cut, at a larger one. One chip shows at a time,
with one exception below; the chip never lists parts.

| Priority | Notice | Text | A tap |
| --- | --- | --- | --- |
| 1 | The map cannot load, with a connection and Offline mode off | "The map could not load" | Retry |
| 1 | The phone holds no map of this view, in Offline mode or without a connection, and the download chip does not apply | "No map of this area on this phone" | Without a connection: tries again, as Retry does. In Offline mode: opens Offline maps |
| 2 | The region of this view is not on the phone, in Offline mode or without a connection | "Download Zürich · 180 MB" | Downloads ([Offline](#offline-mode-and-regions)) |
| 3 | Results are open and you moved the map | "Search this area" | Searches |
| 4 | A service is missing | One part: its text. More than one: "Some services can't be reached" | Opens a sheet that lists each part with its text and **Try again** |
| 5 | An update is ready | "Update ready" | Installs. The chip replaces the snackbar; the dot on Settings and the card in Settings stay |

Rules:

- A chip waits while one of a higher priority shows, and shows when that one leaves. The exception:
  "Search this area" is an action, so it shows under a priority 1 notice, 8 apart, as today.
- The two priority 1 notices never meet. A blank map always says why: when the download chip does
  not apply (no list of regions on the phone, the map is further out than zoom 7, or the chip was
  dismissed), "No map of this area on this phone" shows. It cannot be dismissed and leaves when the
  map draws.
- Slice 7 builds both priority 1 notices and keeps today's sentence without a connection ("The map
  could not load. Check your connection.", with Retry). The region downloads change that case to
  "No map of this area on this phone" and add the download chip.
- A chip of priority 2, 4 or 5 is dismissed by a swipe to the side (TalkBack: the action Dismiss).
  A dismissed download chip stays away for that region, and a dismissed update chip, until the app
  starts again. A dismissed "service is missing" chip covers only the parts missing at that
  moment: another part that goes missing raises the chip again.
- In Offline mode or without a connection, priority 4 shows nothing: the offline icon in the
  search bar says it once.
- A part's text names no server software. Five of the six stay ("Can't reach your homeserver",
  "Search is offline", "Can't reach routing", "Can't reach street-level photos", "Can't reach
  departures"); "Can't reach Pinakes" becomes "Can't reach Pubky places" (slice 7). The results'
  own lines change in slice 4: "Photon is not answering" becomes "Search is not answering", and
  "Pinakes is not answering" becomes "Pubky places are not answering".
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
today's square areas. The region packs (source, format, list of regions) are a design of their own,
[Offline regions](offline-regions.md); this section is their screens. They are built with the
region downloads, not by a slice: the offline icon's sheet, the switch in the Layers sheet, the
download chip (in slice 7's notice place once that is there), and the Offline maps page.

### Offline mode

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
- No sheet is over its lowest height, and neither guidance nor the area picker is open.

| State | Chip | A tap |
| --- | --- | --- |
| Not on the phone | Download icon, "Download Zürich · 180 MB" | Does what the row's Download button does, with its question on mobile data |
| Waiting | "Zürich waits for Wi-Fi", or "for a connection" | Opens Offline maps |
| Downloading | A progress ring, "Zürich · 42 %" | Opens Offline maps |
| Done | "Zürich is ready" for 2 s, then the chip leaves | |

Online with Offline mode off, the map never shows this chip.

### Settings → Offline maps

Built, except the Offline mode switch, which comes with the map drawing the regions; the page as it
is: [Offline maps](../features/offline.md#the-offline-maps-page).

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

Each slice is one pull request; the first is two. It records new reference screenshots for the
screens it changes (phone and tablet, light and dark, and the largest font), adds tests for the
behaviour, updates the feature docs and the emulator scripts in `scripts/ci/` that tap or read the
changed texts, and gives in its description the numbers of its row in [Measuring](#measuring)
(1a and 1b: every row).

### 1. Theme tokens

Two pull requests, in this order.

**1a. Frame timing.** Files: the `:baselineprofile` module (`FrameTimingBenchmark`),
`settings.gradle.kts`, `gradle/libs.versions.toml`, `androidApp/build.gradle.kts` and a
`benchmarkRelease` source set, `scripts/ci/frame_timing.py`, `.github/workflows/android.yml`,
`docs/development.md`.

- Adds the harness of [Measuring](#measuring) and runs it on today's UI, unchanged.

Checks: the job is green three times on the same commit; the baseline and spread columns of
[Measuring](#measuring) are filled in.

**1b. Tokens and icons.** Files: `ui/Theme.kt`, new `ui/Tokens.kt`, `ui/Motion.kt`,
`ui/MapColors.kt`, `ui/AppIcons.kt` (merges `write/WriteIcons.kt`, `place/PlaceIcons.kt`,
`routing/RoutingIcons.kt`), every file with a colour, radius or shadow literal.

- Before: four blue roles on Material's violet defaults; 34 colour literals, 10 radii.
  After: the scheme, shapes and tokens above; Rounded icons; map colours in one file.
- Before: no motion tokens, nothing reads "Remove animations". After: `ui/Motion.kt` with the
  springs, the camera animations, `reducedMotion()` and `rememberAssistiveService()`. No transition
  yet.

Checks: every reference screenshot recorded again and looked at. A unit test computes the contrast
pairs. A check fails the build on `Color(0x` outside `ui/Theme.kt` and `ui/MapColors.kt`, and on
`RoundedCornerShape(` outside `ui/`. Every path meets the gate of [Measuring](#measuring).

### 2. Map chrome

Files: `map/MapScreen.kt`, `map/MapRoute.kt`, `search/SearchViews.kt` (the bar), `map/MapLayers.kt`,
new `map/MapChrome.kt` (what shows when), `map/CameraMoves.kt` (every camera move with its
animation) and `map/MapData.kt` (the credits sheet; slice 3 moves it onto `MapSheet`),
`settings/SettingsScreen.kt` and
`config/SettingsCodec.kt` (Zoom buttons).

- Before: search bar and Settings as two shapes; 48 and 56 dp buttons; a credits line of three
  links. After: [Controls on the idle map](#controls-on-the-idle-map).
- Before: nothing fades, 12 camera moves with the library's default. After: the fade and hide
  rules, the compass and scale bar in their new places, the three camera animations.
- Before: three credit links on the map, and credits again in the results, the route card and
  guidance. After: the credits chip and **Map data**.
- The offline icon shows for "no connection", with the hint "Search offline"; a tap says so in a
  snackbar. The region downloads add Offline mode and the icon's sheet.
- The Layers panel slides in and its scrim fades (`AnimatedVisibility`); slice 3 moves it onto
  `MapSheet`.

Checks: the idle count is 5 tap targets and 2 texts (a test counts the clickable nodes of the idle
screen). Unit tests for `MapChrome`'s rules, with TalkBack and with animations removed. Benchmarks
`mapPan` and `mapAlone`.

### 3. Place sheet

Files: new `ui/MapSheet.kt`, `place/PlaceSheet.kt`, `place/PlaceSheetState.kt`,
`place/PlacePage.kt`, `place/PlaceActionRow.kt`, `place/PlaceCard.kt` (the place card goes: one
design for a place; "Opening the link…" becomes the sheet's skeleton), `tracks/TrackCard.kt` and
`map/MapLayers.kt` and `map/MapData.kt` (onto `MapSheet`), `map/KeepInView.kt`, `map/ShowPlace.kt`,
`map/PlacePin.kt`, `map/DroppedPin.kt`.

- Before: 10 tap targets at the lowest height; the sheet appears in one frame; drag does not close
  it. After: [Heights](#heights) and [Drag, fling and spring](#drag-fling-and-spring).
- Before: up to 10 section titles at 22 sp with dividers; empty Tags, Photos, Posts and Collections
  sections always shown when signed in. After: `titleMedium` titles, no dividers, and one
  **Add** row in place of the empty sections.
- Before: parts pop in and push the page down. After: skeletons for every part that loads.
- Before: sync state told four ways. After: one clock icon on what waits, explained once.
- The map follows the sheet through `viewportInsets`; the pin scales in.
- Wide screens: the side panel becomes one container (new `ui/SidePanel.kt`, 360 or 400 wide)
  with the place page's header kept at its top. Slice 4 moves search and results into it, slice 5
  route planning.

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
- A picked result row grows into the place sheet's header (shared bounds); result pins fade in.

Checks: unit tests for the grid's kinds (each is a `SearchCategory`). Benchmark `searchOpen`.

### 5. Route planning and guidance

Files: `routing/DirectionsViews.kt`, `routing/GuidanceViews.kt`, `map/RouteLine.kt`,
`map/DirectionsRoute.kt`, `map/GuidanceRoute.kt`, `map/StartSearchRoute.kt`, `place/PlacePage.kt`
(the card leaves the header).

- Before: 18 tap targets in the place sheet's header, 12 of them in the card. After:
  **Directions** changes the
  screen to route planning. A top panel (about 112 high) in the search bar's place: Back, one line
  "Your location → Kunsthaus" (a tap on an end opens the search for that end), swap, and the tabs
  Car, Bike, Walk. The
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
`write/WriteComponents.kt`, `write/ListPage.kt`, `ui/PageBar.kt`, `App.kt` (screen transitions),
and the files that hold the other copies of a section title, badge or radio row
(`place/PlacePage.kt`, `place/TypedPostsSection.kt`, `place/DeparturesSection.kt`,
`search/SearchViews.kt`).

- Before: rows that open a page, a dialog or a link, clear data or do nothing look the same.
  After: one row family (leading icon 24 in `onSurfaceVariant`, `bodyLarge` headline, one
  supporting line, 16 padding, text starting at 56; only the signed-in Account row, with its
  avatar, starts at 72): a chevron for a page, `open_in_new` for a link, a switch, or nothing for a
  row that only informs.
- Before: 9 section titles for 15 Settings rows. After: 5 groups. Account. Map: Theme, Zoom buttons,
  Offline maps, Open in other apps, Map data (opens the same sheet). Privacy: What is stored online,
  Clear search history, Notes waiting. Servers: Server lists, Experimental. About.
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

- Before: two notices that stack, a line that wraps to two or three, a pill that jumps down under
  them.
  After: [Notices](#notices).
- Before: an update is a dot, a snackbar and a card. After: the chip, the dot and the card.
- Without a connection, "The map could not load. Check your connection." and Retry stay as the
  priority 1 chip until the region downloads ship.

Checks: unit tests for the priority order and for "one at a time". The Synonym-blocked test reads
each missing part in the sheet. Benchmark `notices`.

## Measuring

Frame timing uses Macrobenchmark (`androidx.benchmark:benchmark-macro-junit4` 1.5.0) in a
`:baselineprofile` test module, the one that generates the Baseline Profile; slice 1a adds the
module if it is not on main by then. It runs on CI's emulator (API 35, Pixel 6 profile, software
GPU), as a `frame-timing` job of `android.yml` for changes to the app.

Why Macrobenchmark and not JankStats: it measures the minified build people install, not the debug
build an instrumented JankStats test would run; it records every frame of a run without measuring
code in the app; and its module is where the Baseline Profile, which removes most first-run jank,
comes from.

- **Build.** The `benchmarkRelease` build type that the `androidx.baselineprofile` plugin makes
  (minified, not debuggable). `run-as` cannot push a
  settings file into it as the emulator tests do for the debug build, so the test starts the app
  with its settings as an intent extra, which only a `benchmarkRelease` source set reads. The app
  then runs on the recorded answers of `scripts/ci/*_fixture_server.py`, never on public servers.
- **Runs.** `FrameTimingBenchmark`, one test per path, `FrameTimingMetric`, 5 iterations. On an
  emulator this needs `skipBenchmarksOnEmulator = false` in the module's `baselineProfile` block
  and the runner argument `androidx.benchmark.suppressErrors=EMULATOR`.
- **Numbers.** `scripts/ci/frame_timing.py` reads the JSON's frame values per iteration
  (`frameDurationCpuMs`: the UI and render threads' time for a frame), leaves the first iteration
  out as warm-up, and prints P50, P90, P99, the longest frame and the frame count into the job
  summary.
- **Baseline and spread.** Slice 1a runs each path three times on one commit. A path's baseline is
  the median of the three P90 and P99 values; its spread is the highest minus the lowest.
- **Gate.** P99 is at most 32 ms plus the path's spread, and the spread counts for 4 ms at most: in
  steady state no more than one frame in a hundred runs over two 60 Hz frames. The longest frame is
  reported, not gated, because CI's emulator stalls single frames. Slice 1a does not merge with a
  path whose P99 spread is over 4 ms: it makes that path's run steadier first (a longer path, more
  iterations). A path whose baseline is already over 32 ms must not get worse at P90 and P99 by
  more than its spread (4 ms at most), or 10 % if that is larger, until a slice brings it under.
  Until slice 1a has recorded baseline and spread, the numbers are reported, not gated.
- **Limit.** An emulator's numbers are not a phone's. They compare one change with the last on the
  same emulator.
- **What it does not see.** MapLibre renders the map on its own thread, so the time to draw a
  camera move, the route line and the pins is not in these numbers. Their check is the emulator
  tests' screenshots at the start and the end of each move.

| Benchmark | Path | Slice | Baseline P50 / P90 / P99, spread (slice 1a fills these in) |
| --- | --- | --- | --- |
| `mapPan` | 6 swipes over the idle map | 2 | |
| `mapAlone` | 6 taps on the empty map | 2 | new in slice 2 |
| `placeSheet` | Open a place; drag lowest → half → full → lowest; close | 3 | |
| `searchOpen` | Tap search, type "cafe", wait for results, drag the sheet, Back | 4 | |
| `routePlan` | Directions on a place, each mode, the steps, Start, 10 s of a replayed drive, End | 5 | |
| `settingsLists` | Settings, scroll, Offline maps, Back, Back | 6 | |
| `notices` | A service goes missing and comes back | 7 | |

Each slice's description also gives the tap-target counts of [Today, measured](#today-measured) for
the screens it changes, counted by a test, with the before and after screenshots.
