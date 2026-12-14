# Directions and guidance

A place page routes you to the place by car, bike or on foot, lists the turns, and guides you along
the route with a voice.

## What you can do

- Tap **Directions** on a place page to see the route from your position.
- Switch between car, bike and on foot, or swap the route to go back.
- Open **Steps** to see each turn; tap a step to see it on the map.
- Tap **Start here** to route from this place to other places, or **Choose start** in the route
  card to search for the start.
- Tap **Start** to be guided along the route, with voice prompts.
- Tap the share-file button beside the route's time to send the route as a GPX file to a watch, a
  bike computer, another map app or a message.

## Directions

**Directions** asks for your position as the my-location button does (the permission only then)
and routes from there to the place.

- Mode: car at first, then the mode picked last.
- Routes come from the Valhalla server list: FOSSGIS' public server by default, at most one request
  a second, the next server taking over when one fails.
- The page shows the route's time and length. The server's credits and a link to report a map
  error are in the map's Map data panel while the route is on the map.
- The map draws the line and fits it into the part the page leaves in view.

### Steps

**Steps** under the route opens its list of turns under the place's header: Valhalla's English
sentences, each with its turn's icon and how far the route then goes.

- On a phone the sheet rises to the top for them and, lowered again, keeps the map with the route in
  view.
- A tapped step is marked on the line, and the map moves to it (zoom 17, in the middle of the map the
  page leaves in view). The route card shows the step with buttons to the previous and the next one.
  On a phone the sheet goes down to its lowest stop for it.
- The list stays open for the other modes. A new route marks no step.

### Swap

The swap button beside the modes routes the other way, from the place back to your position, and
again to the place. The next place starts from you again.

### Start here

**Start here** on a place page (also a dropped pin, as CoMaps' "Route from") makes that place the
start of the directions to every other place until you clear it, for as long as the app runs.

- Those directions ask for no position, say "By car from" the start's name, and mark the start with
  a white dot in a dark ring.
- **From your location** in the route card routes from your position again.
- The start's own page says "Starting here" on its Start here button (a tap clears it) and routes
  from you. A place counts as the start when it has the same link or the same OpenStreetMap
  element (a shop next door is then another place, however near). When either has no element, such
  as a dropped pin, a place within about 5 m counts.
- Another place, or closing the page, ends those directions.

### Choose start

**Choose start** in the route card searches for the start without leaving the place, as Google
Maps' start field does. It is there also while your position is missing.

- It opens a search page over the place page (the whole screen on a phone, the panel's side of a
  wide screen), with the empty bar saying what the button says and your recent searches under it. It asks
  the same servers as the map's search, for the map in view, and leaves the map's search as it was.
- A tapped result, a recent place or the lone result of **Search** is the start: the route comes from
  it by the same mode and the same way round, and it is the chosen start of the places opened next,
  as **Start here** on its page makes it.
- Swapped, the button reads **Choose destination**: the route goes from the place to the one picked,
  and the places opened next route from it, as from a swapped chosen start.
- The place itself picked as its own start changes nothing. A result with no point (a web page) is
  no start: the list stays for another pick.
- **Back** or the bar's arrow closes the page with the start as it was. Directions that close close
  it too.

### Share as a GPX file

The button beside a found route's time (TalkBack: "Share route as GPX file") hands the route to
another app through the phone's share sheet, as OsmAnd shares a route as a track. It sits left of
the swap, or above it when that does not make the card taller: at a large font, where the way line
would not fit beside both buttons.

- The file is one GPX 1.1 track of the route's line, as the map draws it, from its start to its end.
- It is named after the way the route goes: "To Kunsthaus by car", "From Kunsthaus on foot"
  (swapped), "Hotel Adler to Kunsthaus by bike" (from a chosen start). The file's name is the same
  with `.gpx`; characters file systems refuse become "-", and a name longer than 80 characters is
  cut there, never inside an emoji, a flag or a letter and its accent.
- It credits OpenStreetMap's contributors and the ODbL, as the route is made from OpenStreetMap.
- A route from your position starts at your position: whoever gets the file sees where you were.
- The file is kept in the app's cache for the app you picked to read; files shared over a day ago
  are deleted when the next one is shared. A file that cannot be written says so.
- There is no button while no route is found, or for a route the server gave no line.

### When something is missing

Without a position, a route or a server, the page says which is missing and why, without asking you
to guess:

| Situation | What the page offers |
| --- | --- |
| Location access is off for good | **Allow location**, which opens the app's settings |
| Location access was refused in the system's dialog | **Allow location**, which asks again |
| The phone's location is off | **Turn on location** and **Try again**; asked again when the app comes back from that setting |
| The position is slow to come | **Try again**; the route still starts once the position comes |
| The routing server fails | **Try again** |

When every server fails, the map's line of missing parts names routing.

When no route comes (none found, or no server answers), the map shows the start and the place
together once, in the part the page leaves in view, so a far start's dot is not out of sight. It
does so again for Try again, another mode or the swap, not when you come back from Settings.

## Guidance

**Start** on a route from your position to the place guides you along it, as Google Maps' Start
does. It is not offered on a route from a chosen start or back to you.

### What the screen shows

- A banner on top with the next turn's icon, how far it is ("150 m", "Now" under 10 m) and
  Valhalla's sentence for it.
- A bar at the bottom with the time and the way left, when you get there, and **End**.
- The map's credits chip under the bar; its **Map data** names the routing server and **Report a
  map error**.
- At a larger font size the turn's icon grows with the distance beside it (60 dp instead of 40 dp
  at 200 %), and the icons of **Re-centre** and **End** grow with their words, as the route card's
  travel modes', **Start**'s and **Steps**' do. The voice button stays the size of the map's other
  round buttons.

### Following you

- Each position is put on the route's line. Of two parts about as near (as on a street the route
  comes back along), it takes the one closest to where you were on it, so one fix that jumped ahead
  is undone by the next.
- The map follows you at zoom 17, turned the way the route goes, with you low on the screen, until
  you move it. **Re-centre** follows again.
- The screen stays on.
- While it guides, a tap or long-press on the map opens no place. Panning works.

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
- A new route needs a connection.

### Arriving and ending

- Within 25 m of the end, the banner says you have arrived.
- **Back** or **End** ends the guidance: the route card is back and the map turns north. A new route
  still asked for comes to the card.

### Voice

Guidance speaks through the phone's speech engine, in US English, with Valhalla's spoken sentences.

| Prompt | When | Spoken |
| --- | --- | --- |
| The way to start | At the start | once per route |
| Warning before each step, with its distance ("In 400 meters, turn left onto Rudolf-Brun-Brücke.") | About 30 s ahead at the pace of the stretch; at least 500 m by car, 250 m by bike, 100 m on foot | once per route |
| The step itself | Just before it: about 7 s ahead; at least 120 m by car, 50 m by bike, 25 m on foot | once per route |
| How long a long stretch after a step is ("Continue for 2 kilometers.") | After the step | once per route |
| Arriving | At the end | once per route |
| Going off the route | Each time; again only after coming back within 35 m of the line | each time |

- What was said is kept with the guidance, so a recreated screen does not say it again.
- Other sound is turned down while it speaks.
- The round speaker button over the bar switches the voice off and on. The choice is kept for the
  next route.
- A phone without a speech engine or an English voice shows no button.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `routing/DirectionsController.kt`, `routing/DirectionsViews.kt`: directions, steps, start here.
- `routing/Valhalla.kt`, `routing/Routing.kt`: the Valhalla client and server list.
- `routing/Guidance.kt`, `routing/GuidanceViews.kt`, `map/GuidanceRoute.kt`: guidance.
- `routing/VoicePrompts.kt`, `routing/Speaker.kt`: voice.
- `routing/RouteGpx.kt`, `tracks/GpxWriter.kt`: a route as a GPX file;
  `androidApp/src/main/kotlin/to/pubky/maps/android/tracks/SharedFiles.kt` writes and shares it.

## Decisions

[Directions](../decisions/directions.md)
