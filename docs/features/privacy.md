# Privacy

You choose where your Bookmarks, Collections and photo locations are kept. This page also lists
what stays on the phone and what each server learns from the app.

## What is stored online

Settings → **What is stored online** has a choice per kind of data the app has:

| Kind | Choices | Default |
| --- | --- | --- |
| Bookmarks | Phone only, homeserver private | Homeserver private |
| Collections | Phone only, homeserver private, public | Homeserver private (a new collection asks) |
| Photo locations | Phone only (the GPS spot is removed), public | Phone only |
| Tags, Posts | Always public, by nature | Public |
| Typed posts (experimental, off by default) | Always public, by nature; a find's spot rounded to about 1 km unless you pick the exact point; an in-drive hazard asks before each post with its coordinates and heading, uses only a fresh measured position (never an estimate) and is dropped unsent once it expired | Public |

The defaults and choices are in `DataKind` (`config/AppSettings.kt`).

Kinds the app does not have (home and work, check-ins, tracks, location history) are not listed,
since a choice for them would change nothing. A choice stored for them stays in the settings file.

"Homeserver, private" means on your homeserver, not public, but readable by the homeserver
operator: `/priv` is alpha in Pubky.

## What stays on the phone

These are kept in the no-backup folder, so they are never in an Android backup:

- the map's last view (`map-view.json`);
- whether the one-time guidance notification permission prompt has already been shown
  (`guidance-notifications-asked`);
- recent searches (`recent-searches.json`; Settings → Privacy → Clear search history);
- the Pubky session, OpenStreetMap OAuth token, and a running sign-in, encrypted with an Android Keystore key;
- what you chose to keep on the phone only (`phone-data.db`, kept at sign-out);
- the GPX file of the track shown, until you close it (`open-track.txt`; see [Tracks](tracks.md));
- planned routes and GPX tracks you saved on the phone (`saved-routes/`, kept at sign-out; see [You](you.md#what-you-shows));
- the names, points and summaries of your Bookmarked places (never sent).

Your settings, custom server lists, **Show guidance on the lock screen** toggle (on by default), and **My vehicle** profile (kind, dimensions, weight, fuel or EV
plug, emissions, first registration, country, plates, stickers, city-zone registrations, and avoid toggles) are stored in `filesDir` (`datastore/settings.json`,
never synced online) and excluded from Android backups and device transfers by the manifest's backup
rules. When **Show guidance on the lock screen** is on, anyone holding the locked phone during
active pre-arrival guidance can see your live position, active route, destination, upcoming banner
turn/stop names, remaining time and distance, and arrival time in `LockedGuidanceActivity`, while
`MainActivity` (bookmarks, collections, tracks, searches, stop editing, place sheets, account
screens, settings, and opened links) stays behind the OS lock screen; turning it off keeps guidance
behind the lock screen with only the private ongoing notification. Emission details, stickers, plates,
registration country, city registrations and low emission zone checks run strictly offline on this phone and
are never sent to Valhalla or any external LEZ server; when Car routing automatically bypasses a
blocked zone using `through` points around it, only those coordinates go to Valhalla, though points
placed round a zone can hint that the vehicle is restricted there.

A file you share (a route's GPX, your Bookmarks, a Collection, the track shown) is copied to its
own random subfolder in the app's cache (`shared/<id>/<filename>`, not in an Android backup) for
the app you picked to read; copies over a day old are deleted at the next share.

Typed coordinates, dropped pins and a GPX file's waypoints open a page without any request; a
waypoint linked to an OpenStreetMap place opens as that place ([Tracks](tracks.md)). See
[Place pages](places.md#dropped-pins).

Quick-action link buttons on a place page (**Book**, **Reserve**, **Menu**, **Call**, **Website**,
**Instagram**, **Facebook**) are built from tags already on the card, kept offline details, or
(when Experimental typed posts are on) your own public `facts` posts and send
nothing until you tap one to open it in another app. Adding a link via **Add a link** writes a
public `facts` typed post to your homeserver (`/pub/maps/v1/posts/`).

For every file, see [Architecture](../architecture.md#data-on-the-phone).

## What servers learn

| Server | Learns |
| --- | --- |
| Map style servers | The tiles the map shows |
| Satellite imagery servers | Tiles for the view while Satellite is on; national and regional aerial sources (IGN France, Flanders, Geoportal Berlin, Geobasis NRW, Bavaria, basemap.at, swisstopo, PDOK, PNOA, Poland GUGiK, Japan GSI, New South Wales, USGS) are asked only inside their region bounds from zoom 12, never outside (most sources also ask a strip beyond their border: Swiss border towns such as Geneva, Lausanne and Basel sit inside IGN France's border box so IGN is asked there too, eastern Swiss border towns near Austria can ask basemap.at, and Flanders, Berlin, NRW, Bavaria and Poland ask a strip past their borders; New South Wales follows its border in stepped boxes) |
| Photon, Pinakes | What you search, near the map's view; Photon also learns the middle of a foraging forecast's area (0.1°, about 11 km across) that you open in Nature (never your exact point or view); when signed in, Pinakes search requests also send your public key (`viewer`) with `boost=following` so results from people you follow can rank higher |
| Pinakes | The map's view (widened to a 1/16° grid); which areas are downloaded (the area widened to a 1/16° grid); the links of your Bookmarked and Tagged web pages and of places it names for you; a place's own website URL when its Details section comes into view online (for its preview card; generic image URLs are skipped before loading and decoded tiny or banner images are discarded, off in Offline mode) |
| Wikipedia and Wikivoyage (and Wikidata when resolving a place's Wikidata link) | Which Wikipedia article, Wikivoyage guide or Wikidata item a place you open has, when fetched (off in Offline mode; cached texts stay on the phone) |
| Mangrove | Which publicly known named place (OpenStreetMap, Photon, Pinakes, Overture with a stored `place.uri`, or a web link with a Pinakes card) you open, when fetched — and in the Overnight map view, a spot whose card you swipe or tap to after it has rested for one second, once per spot including when it has no reviews, while the initial unchosen first card never asks (off in Offline mode; cached reviews stay on the phone; attached review thumbnails auto-load only from `files.mangrove.reviews`, photos on other HTTPS hosts load only when tapped, and review photos refuse HTTP redirects to another host; dropped pins, typed coordinates, foraging grid cells, uncarded `geo:` links, uncarded web links and Overture places without a stored `place.uri` never ask) |
| Booking.com, Tripadvisor, Google Maps (**Look it up on**) | Nothing before a tap; tapping opens the place's link or a search for its name and town in your browser or installed app, with no affiliate codes |
| Nexus | The places you open; which places are in your downloaded areas; and, when signed in, your public key (`viewer_id`) on resource and user profile reads |
| Overpass | Which areas you keep; the kind of place you search for and the part of the map around it; online, from zoom 14, with the Transit (fallback outside published regions), Wheelchair access, Vegan or Hiking (`sac_scale` trail conditions) layer on or Nature open or pinned (forest leaf types), the map's view (widened to a 1/64° grid), and from zoom 11 with the Motorhomes layer on, the map's view (widened to a 1/8° grid); outside published regions, tapping a public transport line also sends that OpenStreetMap relation ID to Overpass for its stops (cached 7 days, off in Offline mode) |
| Offline regions (and the servers its list names) | That you opened Offline maps, at most once a day, and which regions you download and update |
| Valhalla | The start and end of each route, travel mode, unit preference, any shaping or LEZ-bypass `through` coordinates (points placed round a blocked low emission zone can hint at a vehicle restriction there, though emission class, fuel and stickers are never sent), and — for car routes when set in **My vehicle** — vehicle height, width, length, weight and road avoid flags (`use_tolls`, `use_ferry`, `use_highways`); each found Car, Bike, and Walk route also sends its encoded shape (or leg stretches) to the same server's `/trace_attributes` (`edge_walk` for car and bike, `walk_or_snap` on foot) without vehicle sizes to fetch tunnel stretches and road speeds alongside car toll/weight attributes; when you tap **Start** on a saved route or GPX track online, the chosen routing servers receive the whole line on `/trace_route` (downsampled past 15,000 points) with your travel mode and vehicle profile (off in Offline mode) |
| Transit routes (Transitous) and, in Switzerland, Departures (`/v1/connections`) | The start and end coordinates and the chosen departure or arrival time of each public transport search |
| Departures | The point of each public transport stop opened (Opendata.ch only inside the Swiss box; Transitous / MOTIS worldwide), never your position; when you tap a departure, its trip ID (or stop, line, direction and planned minute on MOTIS for a Swiss departure) to load its vehicle run; off in Offline mode |
| OpenStreetMap API | The notes you send (public, anonymous unless signed in to OpenStreetMap with Stay anonymous off), the OpenStreetMap places you open in **Correct this place**, the pin box (`/api/0.6/map?bbox=...`) checked in **Add a missing place**, the edits, new nodes and changesets you send (public under your OpenStreetMap name), and `/api/0.6/user/details.json` at sign-in or Refresh |
| Panoramax | The point of each place opened; with the layer on, the tiles the map shows |
| BTC Map (Bitcoin layer on) | That the layer is on, when the map shows it online and the list on the phone is a day old (again after a failed try); nothing about where you are or look (the whole list comes to the phone) |
| Fuel prices | That a fuel search, along-route fuel search, or fuel place page ran in one of the covered countries (`fr`, `es`, `it`, `at`, `pt`, `si`, `hr`, `dk`, `lu`, `be`, `is`, `au`, `mx`, `tw`), or that the map rested from zoom 15 in one with station prices (not `lu`, `be`, `tw`; not while it shows typed coordinates or a dropped pin you have not moved from, nor with an electric **My vehicle**), when online and the manifest cache (`30 min` in memory) refreshes or the country bundle changed: the phone fetches only `fuel-manifest.json` and the whole `<country>-<hash>.json.gz` file, never coordinates, tiles, or search queries (off in Offline mode) |
| Live charger status (NDW Netherlands, EV charging only) | That the phone asked the configured Charger status feed while running an EV charging category search, charging along-route search, or opening a charging station inside the Netherlands (off in Offline mode); the whole country feed is cached for five minutes on Wi-Fi (fifteen minutes on metered networks) and nothing about your point, station or query is sent |
| Open-Meteo (Foraging layer on) | Online from zoom 10 (off in Offline mode), the 0.1° grid cell centres (~11 km) in view, never your exact point or view |
| Experimental Nexus (typed posts on) | The places you open, the addresses of the condition posts shown on them, and your public key (`viewer_id`) when signed in |
| The homeservers of people you follow, and of any author the Experimental Nexus lists for a place you open (typed posts on); the Pkarr relays that find them | That this phone reads their typed posts, so which places you open |

Details are on each feature page: [Search](search.md), [Offline maps](offline.md),
[Pubky social](pubky-social.md), [Street-level photos](street-level-photos.md).

## Code

- `shared/src/commonMain/kotlin/to/pubky/maps/settings/StoredOnlineScreen.kt`
- `shared/src/commonMain/kotlin/to/pubky/maps/config/AppSettings.kt`

## Decisions

[Privacy and servers](../decisions/privacy-and-servers.md)
