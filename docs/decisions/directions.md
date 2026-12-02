# Decisions: directions and guidance

Format and how to add one: [README](README.md).

## Directions

- 2026-11-26 **Routing starts with online directions on the place page, before offline region packs.** Signed region packs need a pack-building server, and directions were the largest gap to Google Maps, CoMaps and OsmAnd.
- 2026-11-26 **The Valhalla list starts with FOSSGIS' public server alone; its terms are met by 1 s between requests per server, the app's User-Agent, credits and a fix-the-map link under each route, and an editable list.** It is the only public keyless Valhalla for apps.
- 2026-11-26 **Directions show as a card on the place page and a line on the map, not a separate screen.** There was no turn-by-turn or start editing yet; a screen of its own would come with navigation.
- 2026-11-26 **The first mode is car, then the one picked last while the app runs.** Car is Google Maps' and CoMaps' default, and people who walk pick Walk once.
- 2026-11-26 **A Valhalla 400 with an error code (too far, no road near, not connected) hands over to the next server and is the answer only when none finds a route; a 400 without one is a failing server.** Servers differ in limits and regions.
- 2026-11-26 **The route starts at the position when Directions was tapped and is not asked again as you move.** Outside guidance, a moving start only costs requests on a 1-request-a-second server.
- 2026-11-30 **A missing position names its reason (access off for good, refused in the dialog, location off, no fix yet), read when the 30 s wait ends.** The app knows which it is, and asking "Is location on?" sends people to the wrong setting; a refused dialog need not change the permission value. (Replaces: a 30 s timeout that called every case a location problem.)
- 2026-11-28 **Access refused for good reads "Allow location" (to the app's settings); refused in the dialog, "Allow location" asks again; location off offers "Turn on location" with "Try again".** A label should say what the tap is for, and before, leaving the app was the only way out.
- 2026-11-27 **A route's steps are Valhalla's own English sentences behind a Steps button, with their open state in `DirectionsController`.** Valhalla's narrative covers roundabout exits, ramps and ferries, and the state then survives Settings and recreation.
- 2026-11-27 **The step list is the first section under the place header, and opening it raises the phone sheet to the top.** A list inside the header stretched the lowest stop over the map, and at lower stops the list would open out of sight.
- 2026-11-27 **A step tapped with the sheet at its top lowers it to the lowest stop, and the route card shows the step with previous and next buttons.** At half, the header took nearly all the room; Google Maps' step preview works the same.
- 2026-11-27 **A tapped step is shown at zoom 17 in the middle of the map left in view, once per tap.** A street crossing reads at 17, and coming back from Settings must keep your pan.
- 2026-11-27 **A route is fitted once the room holds it and stays the same for 250 ms, waiting up to 600 ms for a page that has reported no room; it waits only while the sheet is at its top with under 160 dp of map, and margins shrink in a small room.** The room is reported every frame of the sheet's move, and at the largest font the lowest stop leaves about 120 dp.
- 2026-11-27 **A route is fitted once per route, held in `DirectionsController`, not again after Settings or a recreated activity.** The map jumped back over your pan otherwise.
- 2026-12-02 **A route that did not come (none found, no server) brings its start and place into view once per request, with about 100 m around each, as a found route is fitted.** With no line drawn, a chosen start 100 km away (too far on foot, offline) was out of sight of the place.
- 2026-12-02 **A found route is shared as a GPX file from an icon button beside its time, not a labelled button among Start, Steps and Choose start.** A fourth label wraps the card onto another line, which on a phone takes the map's height at the sheet's lowest stop; the icon is Material's arrow out of a box (`ios_share`), not the place's Share, which sends a link. It sits beside the swap, or above it when that does not make the card taller (the way text decides, so it can move with the mode): at 200 % font two buttons side by side wrapped "By bike from your location" onto a second line (38 dp more card, the map's credits and my-location button pushed off), while stacked they add 11 dp.
- 2026-12-02 **A shared route is one GPX track (`trk`), not a route (`rte`), named after its way and mode, with OpenStreetMap's copyright in its metadata.** Watches, bike computers and map apps show a track as drawn, while some take a route's points as points to route between again; the data is ODbL.
- 2026-11-27 **The swap turns the route around and is not kept for the next place.** A new place's directions are most often to it from where you are.
- 2026-11-27 **The swap button sits beside the time and length, and the mode chips wrap.** At 200 % font the swap cut "Walk" to "Wa".
- 2026-11-27 **The Arrive step of a route back to your position shows the my-location crosshair.** That route ends at you, and the crosshair is the app's icon for your location.

## Start here

- 2026-12-02 **A chosen start comes from "Start here" on a place page or from Choose start in the route card, a search page of its own; a start picked there is the chosen start, as Start here makes it.** Replaces: a chosen start from Start here only, with a start field later on the same model (2026-11-27). Start here reuses the place page every way of finding a place ends on (CoMaps' "Route from", OsmAnd's "Directions from"), but a start not open yet (a hotel, a station) took a search, its page and a search again for the place; Google Maps' start field searches in place. One kind of chosen start keeps one rule for every route card; swapped, the place picked is the route's other end as a swapped chosen start is, so it serves the next places the same way.
- 2026-12-02 **The start search is a second search controller over the same sources and recent searches, on a page over the place page, without the Bookmarks row.** Bookmarks open their own page, which would leave the place whose directions the start is for. The map's search keeps its text and results, often what opened the place, so Back from the start search lands where the user was. The start controller reports no outage to the map's line: its page covers the map and says itself that search is offline, and closing it would tell the line search is back while the map's search still fails.
- 2026-12-02 **Choose start is in the route card also while the position is missing.** Another start is the way on without one (location off, no fix indoors).
- 2026-11-27 **The chosen start serves every other place until cleared, for the run of the app; every route card names it.** A day out starts at one hotel or station for several places, and a start left set must be seen.
- 2026-11-27 **The start's own page routes from your position.** A route from a place to itself is empty.
- 2026-12-02 **A place is the chosen start by its link; else, when both know their OpenStreetMap element, by that element; else by its point within about 5 m.** Two shops side by side are a few metres apart, so a point alone made both read "Starting here" and routed the second from the user; one place's sources (Photon, a map tap) can put its point tens of metres apart but name the same element.

## Guidance

- 2026-11-28 **Guidance follows the user on Valhalla's own route line in common Kotlin (`Guidance.kt`), not Ferrostar.** The app already has the shape and each step's start index, so the next turn, distance and time left are about 100 lines testable on the JVM and shared with iOS; Ferrostar needs OSRM-format answers and a native library per platform.
- 2026-11-28 **Start is offered only on a route from your position to the place.** Guidance follows your live position, which is neither end of the other routes.
- 2026-11-28 **Off the route past 50 m from the line (or the fix's accuracy when worse); arrived within 25 m of the end.** A city fix is often 10-30 m off.
- 2026-11-28 **The map follows you at zoom 17, heading-up, flat, with 40 % of the map above you; a gesture stops following and Re-centre resumes it; End turns the map north and removes the padding.** As Google Maps' and OsmAnd's navigation views; padding left on the camera would offset every later move.
- 2026-11-28 **The time left is the route's time for the share of its line left.** Valhalla's summary time is for the whole route.
- 2026-11-28 **A position goes on the line's nearest stretch; of stretches about as near (5 m), on the one closest to where you last were on the route.** One fix that jumped ahead would otherwise leave you off the route for good.
- 2026-11-28 **A new route is asked by itself after two positions in a row off the route; the old route guides until it comes, and stays when none comes.** Google Maps and OsmAnd reroute without a tap, and one jumped fix is not a wrong turn. (Replaces: a new route only on Find a new route.)
- 2026-11-28 **Automatic reroutes are at most one every 10 s, and only after you moved 50 m from where the last was asked; Find a new route asks at once.** FOSSGIS allows one request a second, and Valhalla starts on the nearest road, so a user in a park would get the same route again and again.
- 2026-11-28 **Back on the old route, a pending new route is cancelled; Back or End while it runs hands it to the route card.** A route from a point you already left would put you off it again.
- 2026-11-28 **While guiding, map taps open no place, but a place opened by a link ends guidance; the routing credits stand under the guidance bar.** The guidance screen has no place page, and FOSSGIS' terms ask for the report link while its route shows.
- 2026-11-28 **Guidance's Back is composed after the place page's, and ending guidance clears the camera padding at once.** It must get the system back also after recreation, and a cut-short animation would leave padding.
- 2026-12-01 **The guidance bar leaves out credits the map's line right under it already shows.** OpenStreetMap was named twice, and FOSSGIS' terms ask for the credit on screen, not twice. The route card keeps all its credits, as the sheet covers the map's line.

## Voice

- 2026-11-28 **Guidance speaks Valhalla's verbal instructions in US English; the app adds only "In <distance>, <alert>".** They are written for a voice, and the app's texts are English.
- 2026-11-28 **A step's warning comes about 30 s ahead and its own sentence about 7 s ahead at the pace of the stretch, with minimum distances per mode and the warning capped at 2 km.** Fixed distances are too late on a motorway and too early on foot.
- 2026-11-28 **Voice is on by default, with a round speaker switch over the guidance bar that stays off for later routes once switched off; hidden without a speech engine or an English voice.** Google Maps, CoMaps and OsmAnd all speak by default, and a control is shown only when it works.
- 2026-11-28 **Prompts are queued, not flushed, and audio focus is held (ducking others) until every queued sentence is done.** The way to start and the first warning are both said, and music ducks once, not per sentence.
