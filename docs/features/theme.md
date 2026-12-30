# Look and motion

Pubky Maps has one look: the Pubky teal on calm grey surfaces, in light and dark, with rounded
icons. Every screen takes its colours, corners, spacing, shadows and motion from the tokens on this
page, so a screen never sets a colour or a radius of its own. The theme follows the phone, or
Settings → Theme ([Settings and servers](settings-and-servers.md)).

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`. The screens that are still to be
rebuilt on these tokens are listed in the [redesign](../design/redesign.md).

## Colour

A full Material 3 scheme from the Pubky teal `#00897B` (hue 185, chroma 42 in HCT), in
`ui/Theme.kt`. The surfaces are neutral greys with a trace of teal (chroma 4), so the map stays the
most colourful thing on screen.

| Role | Light | Dark | Use |
| --- | --- | --- | --- |
| `primary` / `onPrimary` | `#006B5F` / `#FFFFFF` | `#70D8C8` / `#003731` | Filled buttons, links, section titles, the guidance banner |
| `primaryContainer` / on | `#BCECE2` / `#00201C` | `#204E47` / `#BCECE2` | The update card |
| `secondary` / `onSecondary` | `#4A635E` / `#FFFFFF` | `#B1CCC6` / `#1C3531` | |
| `secondaryContainer` / on | `#CCE8E2` / `#06201C` | `#334B47` / `#CCE8E2` | Selected chips, rows and tabs, tonal buttons, badges |
| `tertiary` / `onTertiary` | `#456179` / `#FFFFFF` | `#ADCAE5` / `#143349` | |
| `tertiaryContainer` / on | `#CBE6FF` / `#001E31` | `#2D4A60` / `#CBE6FF` | The "Public" badge |
| `error` / `onError` | `#BA1A1A` / `#FFFFFF` | `#FFB4AB` / `#690005` | Errors, "Closed" |
| `errorContainer` / on | `#FFDAD6` / `#410002` | `#93000A` / `#FFDAD6` | |
| `surface` / `onSurface` | `#F7FAF8` / `#191C1B` | `#101413` / `#E0E3E1` | Pages and text. `background` / `onBackground` are the same |
| `surfaceVariant` / `onSurfaceVariant` | `#DAE5E1` / `#3F4946` | `#3F4946` / `#BEC9C5` | Supporting text, icons |
| `surfaceDim` / `surfaceBright` | `#D8DBD9` / `#F7FAF8` | `#101413` / `#363A39` | |
| `surfaceContainerLowest` | `#FFFFFF` | `#0B0F0E` | |
| `surfaceContainerLow` | `#F2F4F2` | `#191C1B` | |
| `surfaceContainer` | `#ECEEEC` | `#1D201F` | |
| `surfaceContainerHigh` | `#E6E9E7` | `#272B2A` | |
| `surfaceContainerHighest` | `#E0E3E1` | `#323534` | |
| `outline` / `outlineVariant` | `#6F7976` / `#BEC9C5` | `#899390` / `#3F4946` | Field borders / hairlines, the dark edge, skeleton bars |
| `inverseSurface` / on / `inversePrimary` | `#2D3130` / `#EFF1EF` / `#70D8C8` | `#E0E3E1` / `#2D3130` / `#006B5F` | Snackbars and their action |
| `surfaceTint`, `scrim` | `primary`, `#000000` | the same | |
| `successColor` (the app's own) | `#066026` | `#88D990` | "Open" |

Contrast (WCAG 2.1): `onSurface`, `onSurfaceVariant`, `primary`, `error` and `successColor` are at
least 4.5:1 on `surface` and on every `surfaceContainer` role, and every "on" colour is at least
4.5:1 on its container, in light and dark. The lowest pairs are 4.97:1 (light `primary` on
`surfaceContainerHighest`; dark `inversePrimary` on `inverseSurface`). `outline` is at least 3:1 on
`surface` and every `surfaceContainer` role. This meets AA for text and for the borders that mark a
control. White on the seed `#00897B` is only 4.32:1, which is why `primary` is the darker `#006B5F`.
`ThemeContrastTest` computes these pairs.

### More contrast

When the phone asks for more contrast, the app draws a higher-contrast set of both themes: Android's
contrast setting at Medium or High (Color contrast, Android 14+), or high contrast text
(Android 16+); Increase Contrast on iOS. On both Android and iOS it follows changes made while the
app is open, and refreshes when returning to the app. The surfaces stay the same; text, links,
icons and lines are darker in light and lighter in dark.

| Role | Light | Dark |
| --- | --- | --- |
| `primary` / `onPrimary` | `#00463E` / `#FFFFFF` | `#A0F0E2` / `#00201C` |
| `onSurface` / `onBackground` | `#0E1110` | `#F4F7F5` |
| `onSurfaceVariant` | `#252E2B` | `#DDE8E4` |
| `error` / `onError` | `#8C0009` / `#FFFFFF` | `#FFD2CC` / `#410002` |
| `secondary` / `tertiary` | `#2F4743` / `#2A455C` | `#C8E3DD` / `#C6E0FA` |
| `outline` / `outlineVariant` | `#4B5552` / `#8E9895` | `#B8C3BF` / `#6F7976` |
| `inversePrimary` | `#A0F0E2` | `#00463E` |
| `successColor` | `#004A1A` | `#A6F0AC` |

Dark also changes `onSecondary` (`#06201C`), `onTertiary` (`#001E31`) and the "on" colours of its
containers (`onPrimaryContainer` `#D6F8F0`,
`onSecondaryContainer` `#E2F6F1`, `onTertiaryContainer` `#E3F1FF`, `onErrorContainer` `#FFEDEA`,
`inverseOnSurface` `#191C1B`). Every text pair above is at least 7:1 (AAA) and `outline` at least
4.5:1 on every surface; a muted species in the foraging sheet is drawn at 88 % instead of 82 % to
stay at 7:1. What the map itself draws keeps its colours.

### What the map draws

What the map itself draws keeps colours of its own, in one file (`ui/MapColors.kt`): a pin must
read on any map style, and the same thing has the same colour everywhere.

| Colour | For |
| --- | --- |
| Teal `#00897B` | Pubky places (their names `#00695C` light, `#4DB6AC` dark) |
| Red `#D93025` | A place's pin, search's result pins, the marks of a kind of place, a problem |
| Blue `#1A73E8` | The route (edge `#0B4FB3`) and the user's location dot (accuracy circle 8 % fill, 22 % edge). Blue, so it reads apart from the teal Pubky places |
| Purple `#7B1FA2` | Bookmarks |
| Purple `#8E24AA` | A track and its waypoints (edge `#4A148C`) |
| Blue `#1E88E5` | Where street-level photos were taken |
| Green `#188038` | A place in working order |

## Containers and shadows

| Level | Light | Dark | Use |
| --- | --- | --- | --- |
| Page | `surface`, no shadow | `surface` | Full pages |
| Over the map (`MapSurfaces.control`) | `surfaceContainerLowest`, 3 dp shadow | `surfaceContainerHigh`, 1 dp `outlineVariant` edge | The search bar, round buttons, floating cards (the guidance bar, the area picker's card) |
| Sheet and side panel (`MapSurfaces.sheet`) | `surfaceContainerLow`, 3 dp shadow | `surfaceContainerLow`, with the edge | The place, track and results sheets, the Layers, Map data and offline sheets, the search, place and track panels of a wide screen |
| Notice (`MapSurfaces.notice`) | `surfaceContainerHighest` | the same, with the edge | The lines that say what is missing |
| Dropdown menu (`AppDropdownMenu`) | `surfaceContainer`, 3 dp shadow | `surfaceContainer`, with the edge | Context and overflow menus |
| Skeleton (`MapSurfaces.skeleton`) | `outlineVariant` | the same | The bars that stand in for what still loads |
| Selected | `secondaryContainer` | the same | Picked chips, rows, mode tabs |

- Shadows are `Elevation.none` (0 dp) or `Elevation.raised` (3 dp); only a row being dragged has
  6 dp.
- In dark, a shadow does not show on the map and the dark styles' lands differ, so what floats over
  the map has a 1 dp `outlineVariant` edge instead: 1.6:1 to 2.1:1 on the default dark lands, where
  a sheet's own fill is within 1.2:1. A phone's sheet has it along its rounded top only, as it meets
  the screen's edges elsewhere. It is under 3:1: it only sets a floating control off from a dark map;
  the control's icon or text is what marks it.
- A skeleton bar is `outlineVariant`, at least 1.32:1 on `surface` and on every `surfaceContainer`
  role in both themes (1.39:1 light and 1.54:1 dark on a card, `surfaceContainerHigh`); bars are
  drawn on those only. It is a placeholder, not a control, so it needs to be seen, not to reach 3:1.

## Corners

Material 3's shapes, always through `MaterialTheme.shapes`.

| Shape | dp | Use |
| --- | --- | --- |
| `extraSmall` | 4 | The area picker's frame, chart marks |
| `small` | 8 | Tag pills, badges, chips, photo tiles |
| `medium` | 12 | Photos and cards inside a sheet or page |
| `large` | 16 | Cards that float over the map, the notices |
| `extraLarge` | 28 | Sheets (`SheetShape`, top corners), the side panel, dialogs |
| `CircleShape` | pill | Round buttons, buttons, a sheet's handle, skeleton bars |
| `pillShape(height)` | pill | The search bar, the credits chip, the zoom buttons and other bars that may wrap: the radius of one line, also on two |

## Spacing and sizes

`ui/Tokens.kt`.

| Token | dp | Use |
| --- | --- | --- |
| `Space.xs` | 4 | An icon to its label, a chip's inner gaps |
| `Space.sm` | 8 | A control to the next element, between chips |
| `Space.md` | 12 | Between stacked map buttons, inside chips |
| `Space.lg` | 16 | The screen's margin, a list row's padding, inside cards and sheets |
| `Space.xl` | 24 | Over a section title |
| `Space.xxl` | 32 | Between groups on an empty or intro page |
| `TouchTarget` | 48 | The smallest side of anything tappable |

## Type

Material 3's type scale in the system font (Roboto on most phones): no font file in the APK, and
every script the map shows is covered. In `ui/Theme.kt`, `PubkyMapsTheme` sets `LtrTypography`
or `RtlTypography` on `MaterialTheme`, giving every role `TextDirection.ContentOrLtr` paired with
layout-start alignment (`TextAlign.Left` in left-to-right, `TextAlign.Right` in right-to-left).
Start-aligned text stays at the layout's start in both layouts, whatever script it is in: English
and number-leading strings keep their left-to-right order without flipping numbers, and
right-to-left scripts still read right-to-left.

| Role | sp | Use |
| --- | --- | --- |
| `headlineSmall` | 24 | Guidance's distance ("150 m") |
| `titleLarge` | 22 | A place's name, a route's time and length, page titles |
| `titleMedium` | 16 | Card titles, guidance's street |
| `titleSmall` | 14 | List section titles, in `primary` |
| `bodyLarge` | 16 | List headlines, the search field, Post text |
| `bodyMedium` | 14 | Supporting lines, notices, descriptions |
| `bodySmall` | 12 | Dates, step distances, counters |
| `labelLarge` | 14 | Buttons, chips |
| `labelMedium` | 12 | Badges, a row's distance |
| `labelSmall` | 11 | The credits |

## Icons

Material Symbols Rounded (weight 400, optical size 24), each written out as its path in one object
(`ui/AppIcons.kt`), so the app ships no icon library. Icons are unfilled; a filled one says "on" (a
Bookmark set, a star given). One icon has one meaning:

| Icon | Only for |
| --- | --- |
| `close` | Close, dismiss or remove (a tag's chip, a recent search). Clearing the search text is `cancel` |
| `share` | Share. A file handed to another app by a button (the Bookmarked places or a track as a GPX file) is `file_export` |
| `cloud_off` | Offline: no connection, or something that waits for one |
| `navigation` | Start and Re-centre. Off the route, the guidance banner shows `wrong_location` |
| `schedule` | Opening hours, and what waits to be sent |

A place's kind (a café, a hotel, a street) has its symbol in `search/KindIcons.kt`: unfilled in rows
and on the search page's tiles, filled on the map's pins and badges, where a 12 dp outline would
not read as a shape.

## Motion

`ui/Motion.kt` holds the springs and the camera animations, so a screen sets no duration of its
own. The springs have the values of Material 3's standard motion scheme, written out: Material 3
1.4.0, which the pinned compose material3 1.9.0 builds on, keeps `MaterialTheme.motionScheme`
internal. Spatial springs move and size things; effects springs fade and tint them.

The licence list (a row unfolding), a server row lifted for a drag, the map's controls (every
camera move, the Layers and Map data panels: see
[Map](map.md#motion)), the map's sheet ([Place pages](places.md#layout)), search
([Search](search.md#motion-and-talkback)) and route planning and guidance
([Directions](directions.md)) use them.

A screen opened from another (Settings and its pages, Offline maps, Bookmarks, Account, the write
pages) slides in from the end by a tenth of its width with `spatial()` and fades with `effects()`;
Back is the reverse (`ui/ScreenTransitions.kt`, see
[Settings](settings-and-servers.md#moving-between-screens)). A download's ring follows its share
with `effects()`.

| Token | Spring | Feels like |
| --- | --- | --- |
| `Motion.spatial()` | damping 0.9, stiffness 700 | about 300 ms |
| `Motion.spatialFast()` | 0.9, 1400 | about 200 ms |
| `Motion.spatialSlow()` | 0.9, 300 | about 450 ms |
| `Motion.effects()` | 1.0, 1600 | about 200 ms |
| `Motion.effectsFast()` | 1.0, 3800 | about 100 ms |
| `Motion.sheet()` | 0.8, 380 | about 400 ms, 1.5 % overshoot |

`Motion.staggered(index)` is a timed curve: 200 ms, started 20 ms times `index` late, for
things that come in one after the other (the search page's tiles). A spring cannot wait for its turn.

Two things grow into what they open, with `Motion.spatialSlow()` while their contents cross-fade
(`ui/SharedBounds.kt`, `Modifier.sharedBoundsOf`): the search bar into the search page, and a
result's row into its place's header. The content keeps its width and is not measured again on each
frame of the move.

| Token | Camera move |
| --- | --- |
| `Motion.cameraToPlace` | To a place in view: 350 ms, easing (0.2, 0, 0, 1) |
| `Motion.cameraToFit` | To a fit (results, a route, a track, an area): 500 ms, the same easing |
| `Motion.cameraFly(far)` | To a place out of view: it zooms out, moves and zooms in, 600 ms within three screens, 1200 ms beyond |

`Motion.routeLine` is the other timed animation of the app's own: a route's line draws in from its
start to its end in 600 ms on Material's standard curve (0.2, 0, 0, 1). MapLibre draws the line, and
a line's gradient has no transition, so an animation moves the gradient's stop
([Directions](directions.md#route-planning)).

Two checks tell a screen when not to move things by itself:

- `reducedMotion()` is true while Android's "Remove animations" is on (the animator duration scale
  is 0, which Compose hands down as `MotionDurationScale`). Compose ends its own animations on their
  first frame then; the check is for what the app decides itself.
- `rememberAssistiveService()` is true while touch exploration is on (TalkBack) or an enabled
  accessibility service can perform gestures (Switch Access, Voice Access). A service that only
  reads the screen, as a password manager's, does not count. It follows the change as it happens
  (from Android 13 also a service switched on beside another), and reads again whenever the screen
  comes back.

## Checks

- `ThemeContrastTest`: the contrast pairs above, standard and higher-contrast.
- `ThemeLiteralsTest`: no colour literal (`Color(0x…)`, `Color.argb(…)`, `Color.rgb(…)`,
  `Color.parseColor(…)`) outside `ui/Theme.kt` and
  `ui/MapColors.kt`, and no `RoundedCornerShape(…)` outside `ui/Theme.kt`, in the app's own Kotlin.
- `AppIconsTest`: which icons are mirrored where the phone reads from the right.
- `MotionTokensTest`, `MotionTest`: the springs and camera animations, `reducedMotion()` and
  `rememberAssistiveService()`.
- `MapSheetWithoutAnimationsTest`, `SearchWithoutAnimationsTest`: with animations removed, each
  state shows at once.
- `ScreenTransitionsTest`: a screen slides in from the end (from the left where the phone reads from
  the right) by a tenth of the width and out again on Back, and is in place at once with animations
  removed.

## Decisions

[UI and UX](../decisions/ui-ux.md#redesign)
