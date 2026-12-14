# Decisions: map and tiles

Format and how to add one: [README](README.md).

## Styles, controls and credits

- 2026-11-25 **Light style OpenFreeMap Liberty, dark OpenFreeMap Dark, with VersaTiles Colorful and Colorful Dark as fallbacks.** These are the matching light and dark pairs of each provider; "fiord" is a blue-tinted dark that clashes with the Material dark UI.
- 2026-11-25 **When every style fails, the map switches to an empty style and shows "The map could not load" with Retry; the position in the style list survives Settings.** A retry must change the base style to make MapLibre load again, you must see why the map is blank, and coming back must not retry a style that already failed.
- 2026-12-13 **The credits chip sits in the bottom-start corner on the line of My location, the round buttons above My location at the end.** At 412 dp the copyright credits take under half the line, and the round buttons stand on one axis over My location. (Replaces: the credits on their own line under My location, 2026-11-25.)
- 2026-12-01 **Every line of credits joins "©" to its name with a no-break space.** At 200 % font "©" was left alone at a line's end.
- 2026-12-13 **Controls: Settings at the end of the 56 dp search bar; at the bottom end, from the top, the compass (while turned or tilted), the zoom buttons (by setting), Layers and My location, all 48 dp round, 12 dp apart; the scale bar at the bottom start over the credits; no MapLibre logo.** One shape at the top and one column at the bottom end, as maps.me and Organic Maps lay theirs out; mixed 48 and 56 dp buttons read as unaligned; MapLibre's BSD licence needs no logo. (Replaces: Settings top right with the compass under it and a 56 dp My location, 2026-11-25; the Layers button above My location, 2026-11-28.)
- 2026-12-13 **The compass is the app's own round button with a north needle, in the buttons' column, not maplibre-compose's `DisappearingCompassButton`; the scale bar stays the library's `DisappearingScaleBar`, shown 1.5 s after the zoom stops.** The library's compass draws inside the map's own box with its own look, so it could not stand at the top of the column as one of the round buttons; the needle reads the bearing only where it is drawn, so a turn recomposes nothing. The spec named the library's button; it changes with this line.
- 2026-12-13 **My location follows you: after its move each new position moves the map along (eased), until a gesture or any other move of the app's camera, also one that comes during its own move (maplibre-compose ends a move cut short as if it had arrived, so every gesture and move counts); the zoom buttons and the compass keep it; while it follows the icon is filled and TalkBack says "Following".** The spec gives My location a filled icon "while the map follows you", and a filled icon with nothing that follows would claim a mode the app does not have; ending it at any other move keeps a search's or a place's move from being pulled back at the next fix.
- 2026-11-25 **A soft status-bar scrim (surface colour 70 % to 0 %) lies over the map in both themes.** Map colours under the system icons made them hard to read.
- 2026-12-01 **Settings → Map → Theme (Same as the phone, Light, Dark) sets the app, the map's style list and the system bars' icons; until the settings file is read, the blank window keeps the phone's theme.** Google Maps, CoMaps and OsmAnd let a phone kept dark show a light map in daylight, and the window is drawn before Compose.

## Location and the opening view

- 2026-11-25 **My location uses maplibre-compose's framework location provider, not Google Play services; the permission is asked only on a tap; refused for good shows a snackbar with a Settings action.** The app must work on de-Googled phones and F-Droid.
- 2026-11-25 **Once location access is granted, the blue dot shows whenever the map is open.** Google Maps, CoMaps and OsmAnd do the same.
- 2026-11-25 **A my-location tap while location is unavailable retries and waits 3 s before saying location is off.** The retry usually works right after you turn location on.
- 2026-11-30 **The location snackbar says "Location is off on this phone." with Turn on.** It shows only when the provider is disabled.
- 2026-11-26 **The map opens at the view where its camera last rested (stored after a 1 s rest in `no_backup/map-view.json`, phone only), and waits for that read.** Google Maps, CoMaps and OsmAnd do, and a world view at every start makes every user zoom in again. (Replaces: open on a world view.)
- 2026-11-26 **When the map leaves the screen, it saves where it last rested or where your own gesture moved it, also mid-pan or mid-fling, but not a view the app's own move passes through.** The map reports a pan as moving for a moment after the finger lifts, so about half of the leaves right after a pan stored nothing. (Replaces: save nothing while moving.)

## Pubky places layer

- 2026-11-25 **The Pubky places layer asks Pinakes for referenced places of the view grown by half and widened to a 1/16° grid, from zoom 12, at most 1,000 places, when the camera rests 400 ms.** Pinakes has no cluster endpoint yet and a budget of 120 requests a minute, and a box centred on the view would tell Pinakes a typed point.
- 2026-11-27 **The layer and offline areas ask Pinakes with `referenced=true&sort=activity`; an older Pinakes answering 400 hands over to the next server.** Pinakes' OSM import will hold every point of interest, and only places with Pubky data should show; an unfiltered retry would badge every point.
- 2026-11-25 **Clustering is MapLibre's GeoJSON clustering (radius 50 px, up to zoom 15); clusters are larger teal dots without numbers, and a tap zooms in 2 levels.** The native code clusters on its worker, and glyph font names differ per base style so a number could draw nothing. Teal sets Pubky places apart from search's red pins and the blue location dot.
- 2026-11-30 **A Pinakes places page asked with a cursor that gets no answer starts its area again from the first page, once, dropping the earlier pages.** Pinakes' cursor is invalid after a restart, a cursor of one server means nothing to the next, and one restart bounds the extra requests.
- 2026-11-26 **Bookmarked places show as round purple bookmark badges (22 dp, no text).** Google Maps, CoMaps and OsmAnd show saved places on the map, and purple is the one colour apart from red, teal and blue.

## Highlighted Pubky places

- 2026-11-27 **A Pubky place that the base map has as a point of interest is drawn with the style's own sprite icon in a 24 dp teal ring, or a teal badge with its kind's glyph where the style has none; its name is teal.** The style's icon names the place more exactly than about a dozen kind glyphs, and the maintainer asked for "its own icon with a ring". (Replaces: always the app's own badge.)
- 2026-11-27 **Which Pubky places are base points of interest is asked of the loaded tiles on every map Idle, not guessed from the place's OSM URI.** A Pinakes place can be an element the point-of-interest layer does not hold, such as a street, and must then stay a dot.
- 2026-11-27 **The icon choice is rebuilt from the style JSON and sprite index the app fetches, once per style URL.** maplibre-compose exposes a layer's properties but not its filter, and the filters pick the icon.
- 2026-11-27 **Sprite icons are drawn at 17 dp (own disc) or 14 dp (SDF) from the sprite's median size.** OpenFreeMap's are 19-21 dp and VersaTiles' 32 dp, and both must fit inside the ring.
- 2026-11-27 **A highlight's icon allows overlap while its placement stays, so base labels still give way.** A highlighted place has no dot, and a badge hidden by another would leave it unmarked.
- 2026-11-27 **A style filter taken into the icon choice has its order comparisons guarded by type.** One feature without a compared property would otherwise fail the whole choice.
- 2026-11-27 **A Pinakes place's kind uses its type path; places kept offline keep only the leaf type and fall back to the tile's kind.** Adding the path offline needs a migration for a glyph the tile nearly always gives.
- 2026-11-28 **Highlights start at zoom 12, below 14 under the style's lowest place names; a route, its start and the location dot draw over a station's ring there.** The tiles hold stations, halts and ferry terminals from 12, and zoomed out the names of towns and districts matter more. (Replaces: from zoom 14.)
- 2026-12-01 **A failed read of the style's point-of-interest sources is read again on each map Idle until it works or the style changes; the map's Idles are listened to before the first read of the sources or of the tiles, so an Idle during that read brings one more read once it ends.** One failed read used to leave that style without highlights and added points until the next style, and both reads wait on the map's render loop, so an Idle during them was lost until the user moved the map. (Replaces: Idles listened to only after the first read, as the reads were taken to never suspend.)

## Points of interest

- 2026-11-30 **The app edits Liberty's own point-of-interest layers at runtime (minzoom, filter, layout) instead of adding its own.** Liberty's layers already have the right icons, fonts, colours and order, and the zoom 14 tiles hold every point; only the style's zooms keep them off the map.
- 2026-11-30 **Liberty zooms: named rank under 20 from 15, every named point from 16, unnamed (icon 0.8×) from 17, street furniture from 18; rank as `symbol-sort-key`, text optional.** City-centre shops are rank 40 and more (Liberty: zoom 17 only), while Google Maps and Organic Maps show them at 16, and street furniture would crowd out the shops.
- 2026-11-30 **From each Liberty layer's own minzoom on, it draws what it drew, minus street furniture.** Rank is per grid cell, and a sparse cell's top point is often unnamed; no point shows later than Liberty had it.
- 2026-11-30 **The zoom bands are a top-level `step` on zoom in each layer's filter.** MapLibre evaluates filters at the tile's integer zoom, and one filter per layer keeps 3 layers instead of 12.
- 2026-11-30 **OpenFreeMap Dark gets points of interest by the app adding Liberty's four layers over Dark's source with the same zooms, under its road names, names in light grey on a dark halo.** Dark loads the same sprite and its tiles hold every point, but it showed none, which most night-time users see first. Dark's own label colours were too dim for names.
- 2026-11-30 **The rule is "an OpenMapTiles style with no layer of its own on a point-of-interest source", not Dark's URL; layers with ids `pubky-` are the app's.** A user-added OpenMapTiles style without points gets them too.
- 2026-11-30 **VersaTiles' styles get every point by editing their own 9 `poi-*` layers: named from 16, unnamed from 17, street furniture (with fire hydrants and cameras) from 18, named placed first.** Their tiles hold every point and the style only fades them in; with no rank, named-first is the only importance the tile tells.
- 2026-11-30 **On VersaTiles the points are opaque in the style's own greys, names 11 sp from 16, icons 0.55 of the sprite at 16 up to 1.2 at 20; below 16 the layers draw nothing.** Pale icons and names did not read at a glance, and invisible points still took label room.

## Taps

- 2026-11-30 **An unhandled tap opens the nearest base point whose icon or name covers the tap's exact point, else the nearest touching the 12 dp box; a highlighted Pubky node within 12 dp competes by its point, and a tie goes to the Pubky place.** A tap on a name is often nearer the neighbour's icon, and a highlight whose ring is not laid out yet is covered by a neighbour's name.
- 2026-12-03 **A tapped Pubky dot, bookmark badge or search pin finds its item by the uri its map feature carries, not by its position in the list.** The map draws a changed list a moment later, so a tap in between hit an old feature whose position named another item: on CI a dot tapped as the Schober became a highlight opened a Pubky place 670 m away (android run 47018493164).
- 2026-12-03 **A Pubky dot still drawn after its place became a highlight opens that place; highlights by their point keep the 12 dp.** The dot reaches 16 dp along each axis from its point (19 dp at a corner), so a tap on its edge (anywhere on a way's dot: only nodes count by their point) opened the base map's neighbour or nothing. The old dot then takes the tap before a name under the finger, as any dot does; widening every highlight to the dot's reach would let a ring beat that name long after.

## Layers

- 2026-11-28 **The street-level photo layer is off by default and switched in a Layers panel.** It sends the shown tiles' area to Panoramax and draws over the base map; Google Maps' Street View layer is off by default too.
- 2026-11-28 **The layer finds its tiles from each server's `/api/map/style.json` (the first that names vector tiles with sequences), not a built tile URL.** An instance may serve its tiles elsewhere; a server that later fails tiles is not noticed, as MapLibre draws what it gets.
- 2026-11-28 **Lines in Panoramax' orange from zoom 7 and photo points from 16; the grid below 7 is left out.** People know Panoramax' colour, it differs from the route blue and Pubky teal, and below 7 a country's coverage is a smear.
- 2026-11-28 **The panel is drawn in the map screen's own layout, not a ModalBottomSheet window.** It then shows in the Roborazzi capture and tests like the other overlays.
- 2026-11-28 **The layer and the place page share one missing part, "Can't reach street-level photos"; each takes back only an outage it named.** The map's line names a missing part, not which screen found it.
- 2026-11-30 **While the panel is open, snackbars show just above it, and a phone's results sheet, place sheet or search page closes it.** Under the shade a snackbar is out of sight and TalkBack's reach.
