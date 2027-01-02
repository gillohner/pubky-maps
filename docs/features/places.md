# Place pages

A place page shows what a place is, where it is, how to get there, and what people wrote about it
on Pubky. It opens from search, from the map, and from links of other apps.

## What you can do

- Open a place from a search result, a link from another app, a point of interest tapped on the
  base map (by its OpenStreetMap element), a Pubky place on the map, or a long-press anywhere on the
  map.
- Get [directions](directions.md) to it, or start directions from it (**Start here**).
- Share it or open it in another map app (**Open in**).
- Signed in: Bookmark it, Tag it, log an overnight stay (**Slept here** on any motorhome site,
  campsite or car park, on a point of its own for a spot no map has, and on a spot someone else put
  on Pubky), write a Post, add a photo, add it to a collection (see
  [Pubky social](pubky-social.md)).
- [Correct this place](osm-account.md#correcting-a-place) (for OpenStreetMap places) or
  [Report a map problem](map-notes.md) to OpenStreetMap's mappers (for OpenStreetMap places,
  links and dropped pins; Overture Maps places offer **Not here?** instead).
- See [street-level photos](street-level-photos.md) of it.
- At a public transport stop, see its next [departures](departures.md).

## Layout

On a phone the page is a sheet over the map (`ui/MapSheet.kt`, the one sheet of the map) with three
stops:

| Stop | What shows |
| --- | --- |
| Lowest | The handle, the name (two lines at most), one line ("Café · 790 m · Open · Closes 18:00", the hours in green when open and red when closed), and **Directions** (filled, with its word) and Bookmark. About 160 dp over the navigation bar |
| Half | Half the room under the search bar: Share and **More** join the actions, then the page |
| Full | Its top under the search bar, or the end of a shorter page: the whole page scrolls |

- A place tapped on the map opens at the lowest stop, a search result or a link's place at half.
  The sheet rises from the bottom edge with the sheet spring (`Motion.sheet()`, about 400 ms, the
  one spring that overshoots, about 1.5 %); the place's pin on the map grows from nothing to its
  size in 250 ms meanwhile.
- A place picked from the results takes the place of the results' sheet where it rests, without
  rising again: the two cross-fade while the picked row grows into the page's header
  ([Search](search.md#the-results-over-the-map)). Back slides it out, and the results' sheet rises.
- The handle, the header and the page drag it. Let go, it goes to the nearest stop, or after a
  flick of 400 dp/s or faster to the next stop in the flick's direction, never past it; the spring
  starts at the finger's speed. A tap on the handle steps lowest → half → full → half. The page
  drags it before it scrolls (by touch, trackpad pan or mouse wheel, settling to a stop once
  scrolling ends): up until the sheet is at its top, down once the page is at its start.
- Dragged down from the lowest stop, the sheet slides off and the place closes. Back does the same.
  A phone's sheet has no Close button.
- A stop whose height changes (the hours come, the route arrives) is moved to, not jumped to. A
  stop less than 24 dp under the next is left out, and the top stop is never higher than the page.
  While the card loads, the top stop is the whole room, so half does not move when it comes.
- The sheet's content fades in over its first 64 dp. At the lowest stop the page under the header
  is not shown, takes no touch and TalkBack does not reach it: the room under the header there is
  the navigation bar's. The page fades in over the first 64 dp above that stop. (A sheet with one
  stop shows its page whole.) A header taller than half the room (a large font in a small window,
  the route's card) scrolls with the page; the sheet's lowest height is then the header's, and the
  page is cut off at the header's end there, the cut opening over the same 64 dp.
- The handle and the header follow the finger by where it is on the screen, so the sheet stays under
  a finger also when frames are slow.
- When the map comes back with a place still open (Back from a page opened over it, a turned phone),
  the sheet stands at its stop and the pin at its size at once: only a place that opens rises.
- **Directions** changes the screen to route planning: the route takes the sheet, its parts
  cross-fading with the place's, and the route panel the search bar's place
  ([Directions](directions.md#route-planning)). Leaving route planning brings the place's page back
  at the stop it had.
- Layers, My location and the credits ride on the sheet's top edge (see [Map](map.md#when-the-controls-show)).

Without a signed-in account there is no Bookmark: the lowest stop has Directions alone, and a place
with neither Directions nor Bookmark has Share there.

On a wide screen (600 dp or wider) the page is one side panel at the start of the map, 360 dp wide
under 840 dp and 400 dp from there, with the corner of a sheet. Its header (the name, Close, the line
and every action) stays at its top while the page under it scrolls; the panel is as high as the page,
at most down to 16 dp over the bottom edge.

With TalkBack the sheet is a pane titled with the place's name. Its handle is "Drag handle" and says
the sheet's state ("Collapsed", "Half open" or "Open"); its actions are Expand, Collapse and Close.
A link still being read opens the same sheet at its lowest stop with grey bars where the name, the
line and the actions come: the pane is "Opening the link…" and the bars say "Loading…" once.
A page with several parts still loading says "Loading…" once too, on the first of them; at the
lowest stop, where the page is out of reach, the place's name says it.

With Android's animations removed the sheet stands at each stop on the frame after it is asked for.

### Keeping the place in view

- A place tapped on the map that its sheet or panel would hide moves to the middle of the map left
  in view (also under the notices below the search bar). It moves once the sheet has opened, or,
  while the page loads, once its growing header covers it. It does not move after you moved the map
  or the sheet.
- A search result or a link's place goes there in one move as its page opens.
- The map left in view is measured from where the sheet rests (the stop it goes to), and changes
  when the sheet settles, not on each frame of a drag. A sheet that settles at another stop moves
  nothing on the map: the camera moves only to show a place.

## What the page shows

1. The name, and one line: what the place is, the distance (in the active
   [Distance](settings-and-servers.md#map) unit), and whether it is open now ("Open · Closes 18:00"). While the card of an OpenStreetMap place loads, a grey bar holds the hours'
   place on that line, so it does not grow when they come. A card with no hours takes the bar
   away. Places that have no hours hold no bar: a stop, a town or district, a street, an address,
   a building, or a natural feature (a peak, a pass, a lake, a river, a forest). A point's
   coordinates are listed once, under Details, where a tap copies them and "Copied" shows in their
   place for 2 s (TalkBack says "Coordinates copied"), so the row keeps its size (at large fonts on narrow
   screens the row drops its leading pin and moves the copy mark underneath when a coordinate would
   otherwise break inside a number or after a minus sign, or "Copied" would not fit on one line beside them, keeping the copied text plain ASCII). While the Pinakes card
   loads (Details waits for it), the line under the actions shows the coordinates of a place with
   no address yet (unless its name is them); once the card is in, or has failed, they move to
   Details and the card's address, if it has one, takes their place.
   When this line, the address line or another line of facts on the page wraps at a large font
   (a fuel price's age, currency fuel prices, EV/CEE plugs, power hookups, fees, Mangrove's
   rating, a photo's credit, a post's kind and relative age, a condition's time), the dot stays at
   the end of a line, so no line starts with "·", and numbers stay with their units (`km`, `m`,
   `mi`, `ft`, `yd`, `min`, `h`, `day`/`days`, `kW`, `kWh`, `VA`, `kVA`, `VAC`, `VDC`, `Hz`, `amp`, `volt` in any case,
   `A`, `V`, `W`, `kr`, and the ISO 4217 currency codes such as `EUR` or `JPY`). Other capitals
   after a number keep a normal space: a plug or fuel name ("Type 2 CCS", "2 LPG pumps") or a
   month in a raw OSM value ("15 MAI 2026").
   An event's line says when it is in place of what it is, as its row in
   [search](search.md#events) does: "Today, 19:00–22:00 · 850 m", in the zone its card names (else
   the place's own clock, else the phone's). When opened from search or recent searches, it keeps
   the row's timing while the card loads and if the card cannot be read, then updates to the card's
   status, days or time zone once it arrives. It is green while the event is under way ("Now, until
   22:00", or "Now" for three hours when no end is given) and red once it is over ("Ended"),
   cancelled ("Cancelled · Wed 6 Jan, 19:00–22:00", just "Cancelled" once its time has begun) or
   postponed ("Postponed", with no time: the card's is the old one). One moved online says
   "Online · …"; an all-day event says only its days ("Sat 19 Dec – Sun 20 Dec"). Its venue as its
   card names it ("Löwenstrasse 64", "Hallenstadion") stands where an address goes, and its
   organiser, when its card names one ("Organised by Bitcoin Switzerland"), stands under Details and
   opens its web page when the card gives one.
2. The actions (see below), then inline Pubky Tags (chips with counts, your own filled, long-press
   for who used a tag; a final **+ Tag** chip that turns into a text field in place with suggestion
   chips below while focused, scrolled into view above the keyboard, or asks you to sign in first
   when signed out). Tags include those on the same place's other links
   that someone on Pubky referenced and that Pinakes groups with it (such as its OpenStreetMap
   element or its Wikidata item), under up to five ways people wrote each of those links.
3. The address (else its district and town, and for a link the app it came from; a long press copies
   the address), the offline note, and "Directions to other places start here." while the place is
   the chosen start.
4. At a public transport stop, its next [departures](departures.md).
5. A horizontally scrollable row of quick action buttons for what the place offers (**Book** from
   `website:booking` or **Reserve** from `reservation:website`, **Menu** from `website:menu`,
   **Call**, **Website**, **Instagram** from `contact:instagram` / `instagram`, and **Facebook**
   from `contact:facebook` / `facebook`), showing only the links the place has (plus any missing
   links from your own typed `facts` posts while Experimental typed posts are on) and sending nothing
   before you tap. While more buttons lie past a side of the row (a narrow panel or a large font), the
   buttons fade out over the last 32 dp towards that side. A button that keyboard focus moves to scrolls in clear of the fade.
6. The photo strip: the Pinakes card's photo first (and its credit), followed by public Nexus
   photos for the place when present (when only the card's photo is present it sits in the wide
   16:9 card frame; multiple photos sit in a horizontal strip). When the place has neither a card
   photo nor Pubky photos, a non-generic photo from the place's own website preview fills the photo
   strip, credited to the site. A photo's credit (author, licence, source) is a one-line strip over
   the photo's bottom edge; at a large font (`fontScale >= 1.3`) it sits whole below the photo instead,
   as wide as the photo, with a 48 dp tap height when it links somewhere.
7. **About** introduction and **Travel guide**, with their credits:
   - Where the place has an explicit Wikipedia or Wikidata link (from the Pinakes card's "Also on",
     its card's OpenStreetMap `wikipedia` or `wikidata` tag, or kept OpenStreetMap details),
     **About** fetches the full introduction from Wikipedia's `w/api.php` extracts API in
     the phone's language (else English), collapsed to four lines with **More** to expand in place,
     **Read on Wikipedia** as a text button, and the credit **Wikipedia, CC BY-SA 4.0**. Disambiguation pages and
     missing articles leave no section, and the app never guesses an article from the place's name.
     (Custom offline areas store OpenStreetMap `wikipedia`, `wikidata` and `wikivoyage` tags with
     their kept place details; downloaded regions do not store them yet.)
   - Pinakes' own summary shows immediately while Wikipedia loads (and stays when Wikipedia cannot
     be reached, with its own credit).
   - For towns, districts, sights, airports and unclassified places (or any place with an explicit
     Wikivoyage link or `wikivoyage` tag), **Travel guide** fetches the Wikivoyage introduction
     through the Wikivoyage server list (from an explicit Wikivoyage link or tag, else via its
     Wikidata item or Wikipedia's `wikibase_item`) in the phone's language (else English),
     collapsed to four lines with **More**, **Read on Wikivoyage** as a text button, and the credit
     **Wikivoyage, CC BY-SA 4.0**. Disambiguation pages and missing articles leave no section, and
     a cached same-language summary stays if the phone's language fails and only English answers.
   - An OpenStreetMap place nobody on Pubky has referenced yet has no card in Pinakes: the page
     then asks Pinakes to read its OpenStreetMap element (`POST /v1/resolve`, a few seconds at most;
     only servers of the Places list that [say they read them](settings-and-servers.md#server-lists)
     are asked) and shows the card it makes, with what the place is and its address, under the card's
     grey lines meanwhile. Pinakes adds the place's photo and description from Wikidata within a
     minute or so, so they show the next time the page opens.
   - A place Pinakes cannot read in time, or a link that is no OpenStreetMap element (a web page, a
     map link), has no card, and the page shows no offline note: Pinakes did answer. Such a place is
     read again the next time its page opens; a card kept from an earlier visit stays on the page
     while it is.
8. OpenStreetMap details: opening hours with open or closed now, phone, website, wheelchair access,
   cuisine, vegan options, operator, fee (`charge=free`, `none`, or `0` is shown as `"Free"` unless
   `fee=yes`), payment methods (contactless, cards, cash, app, RFID,
   DKV, UTA, Bitcoin/Lightning), EV charging sockets with plug counts and output power in kW
   (each power, as in Live availability and each size limit below, keeps its number and unit on one line
   at large fonts; **"Plug not known"** shows on a charging station when socket tags are missing, no live
   charger status is attached, and the active source queried plug tags), fuel types
   (diesel, petrol grades, LPG, CNG, AdBlue, E85), live or cached fuel prices (`Fuel prices` with
   price per unit, fuel grade, update time, **`Old`** badge on stale grade rows and `Old · …` on the
   summary timestamp when the feed or latest timestamp itself is older than that source's own
   rhythm, and a tappable `Source: …` link) in supported countries (`fr`, `es`, `it`, `at`,
   `pt`, `si`, `hr`, `dk`, `lu`, `be`, `is`, `mx` (where the feed has no time per price, so a station's price keeps the
   time it first appeared (the feed's date, else the fetch) until that price changes, and turns `Old` after a week unchanged), `tw` (where CPC Corporation's weekly official retail list prices show on CPC stations — matching `CPC`, `中油`, `台灣中油`, `臺灣中油`, or `中國石油` in `brand`, `operator`, or `name` — as `CPC reference price · Updated …`, while non-CPC and unbranded stations show no price and no missing-price note), and Western Australia in `au` (where a FuelWatch day's prices
   hold from 06:00 to 06:00 Perth time and are `Old` after it) when the station matches a feed entry by 1-to-1 distance and brand (or an
   unambiguous single unbranded feed station within 100 m with none within 200 m), falls back to the
   country's legal maximum price (`at most €…/L` and `Legal maximum · Updated …`) or national company retail list price (`NT$…/L` and `CPC reference price · Updated …` on matching company stations, filtered by the
   station's known `fuel:*` tags when present, respecting `addr:country` first and withholding
   untagged country-wide prices within 3 km of another country while checking neighbouring station-level
   feeds first) when the station has no own price in Luxembourg, Belgium or Taiwan, or opens from its own pin (`PlaceSource.FuelPrice`, which hides OpenStreetMap edit/report and Pubky write
   actions), motorhome facts (`caravans`/`motorhome` and
   caravan access, power hookup, fresh or drinking water on motorhome/camping/service sites, dump
   station and grey water / chemical toilet support, max length and max height (`maxheight`, such as a
   car park's barrier: "Max height 2.1 m", "Max height 6.8 ft", "Max height 2.5–3.5 m" when the tag lists
   several; both in the unit of **Settings → Distance** as My vehicle shows its sizes, rounded down so a
   limit never reads higher than it is; read in metres (a bare number too), centimetres (`200cm`) or feet and
   inches (`7'6"`, `7’6”`, `6′2″`, `7 ft 5 in`; a no-break space reads as a space), and left out when the value
   does not read as a size, such as `low`, one under 10 cm, a height over 50 m or a length over 100 m
   (`maxheight=210`, centimetres without their unit)) and seasonal opening, toilets
   (`toilets`), showers (`shower`: hot, cold) and dogs (`dog`: allowed, on a lead, outside only, none;
   a plain yes is left out where it repeats the kind: public toilets, showers, dog parks), a laundry
   (`washing_machine`, `laundry`: "Washing machine", "Laundry", "No laundry"; left out on a launderette or dry cleaner),
   and backcountry campsites (`backcountry=yes|designated`: "Backcountry"),
   on any place that has them; overnight
   and camping searches compare single or all-numeric `maxlength` in metric (`m`, `cm`) or imperial (`ft`/`'`/`"`, `in`) against **Settings → My vehicle** length, and `maxheight` the same way against its height, leaving mixed `none`/`unlimited`/`default` or unparseable parts in), and trail difficulty (`sac_scale`), trail visibility and surface when the
   place is a trail. When the website row comes into view online (from OpenStreetMap `website`/
   `contact:website` or from Overture, unless the page's own card is already that website), Pinakes
   reads it on demand (`GET /v1/resources/by-uri`, else `POST /v1/resolve` on servers listing
   `web`) and shows a preview card under the row with the site name and
   text, two lines each (four and six at a large font), and
   a small picture (omitted when it has neither text nor a usable picture, and ignoring generic
   logos, favicons, tracking pixels and extreme banner shapes); nothing is fetched from the site's
   HTML directly before a tap, and previews are cached in `place-cache.db` for offline reopening.
   They come from the card's facts when Pinakes serves them, or, when the
   card brings none, from those a downloaded region or a custom area
   [keeps on the phone](offline.md#place-details-without-a-connection), merged per tag with
   search-carried tags (`PlaceRef.facts` winning per tag), together with any missing
   wheelchair access, vegan options, motorhome details or trail conditions that a newer answer of the
   [Wheelchair access](map.md#wheelchair-access), [Vegan](map.md#vegan),
   [Motorhomes](map.md#motorhomes) or
   [Hiking](map.md#hiking) layer got for the place. When a public transport
   stop's card carries partial OpenStreetMap details without vehicle tags (`tram`, `light_rail`,
   `bus`, `trolleybus`, `subway`, `train`, `monorail`, `funicular`, `ferry` or `aerialway`), kept
   offline and search-carried vehicle tags are still
   preserved for the stop's kind line and [departures](departures.md) matching.
   Open or closed is judged at the place's own time: a Zürich café looked at from a phone set to
   New York, or a New York or Tokyo shop looked at from Zürich, says whether it is open there
   now. The app looks up the place's IANA time zone worldwide offline from bundled simplified
   timezone boundaries (`place/timezones.tsv.gz`), falling back to the phone's zone over open
   ocean or when no point is known (and to Central European boxes while the file finishes loading at
   start). Tapping the opening-hours row expands the seven-day week (starting today, in aligned day
   and hours columns at least 112 dp wide and widened for larger fonts, or stacked day-above-hours
   on narrow screens when a time range would otherwise split across lines).
   In **Details**, when Experimental [typed posts](typed-posts.md) are switched on, **Add a link**
   opens **Facts** directly on a link picker (`Website`, `Menu`, `Booking`, `Instagram`, `Facebook`,
   `Tripadvisor`) so you can attach a normalized link under its OpenStreetMap key (`website`,
   `website:menu`, `website:booking`, `contact:instagram`, `contact:facebook`, `contact:tripadvisor`)
   as a public `facts` typed post.
   For EV charging stations inside the Netherlands, a **Live availability** section shows real-time
   available vs. total connectors per plug kind and power rating (from NDW Open Data, green when
   any connector of that group is free and red at 0, scaling its bolt icon with the font and moving
   the count onto a second line below the plug label at large fonts or narrow widths; where a plug
   name or availability count word would not fit beside the bolt, as "CHAdeMO" or "available" at
   200 % on a narrow split screen, every row drops the bolt so the names and counts read whole and
   start together), matched 1-to-1 against nearby OpenStreetMap
   chargers (or reusing the resolved match from search so unmatched neighbors never grab a neighbor's
   station), with its checked timestamp (`Checked HH:mm`),
   an `"Old"` tag when the cached feed is more than 30 minutes old, and a link to NDW Open Data.
   Stations present only in the live feed open as standalone live-charger pins (`Live charger status:
   NDW Open Data` in Map data) without OpenStreetMap edits, map-problem reports, Pinakes resolve,
   or Nexus lookups.
9. **Sleeping in a vehicle** (car parks only): shows the jurisdiction's rule on sleeping in a
   parked vehicle in covered countries (`DE`, `FR`, `BE`, `NO`, `IT`, `PT`, `SE`, `JP`, and the
   26 Swiss cantons) from offline country and Swiss canton boundaries (`place/ch-cantons.tsv.gz`
   from swisstopo `swissBOUNDARIES3D`, plus `addr:country` and `addr:state` / `is_in:state` when
   present), never claiming sleeping is allowed at that spot, keeping signs and local rules first,
   and naming the linked source and check date. Without explicit tags, no jurisdiction rule is shown
   near a national border (`CountryLanguages`) or within 400 m of another Swiss canton with a
   different rule, or in foreign enclaves (`Büsingen`, `Campione`); uncovered countries show no
   section unless restricting OpenStreetMap tags are present. Any restricting OpenStreetMap tags
   (`overnight`, `camping`, `motorhome`, `caravan`, `caravans`, `access`, `motor_vehicle`, `vehicle`
   and their `:conditional` forms with `no`, `private`, `customers`, `permit`, `residents`,
   `discouraged`, `destination`, `employees`/`staff`, `guests`, `members`) show as a one-line
   warning even where no country rule is listed (with `camping=no` beside `overnight=yes` noting
   no camping rather than no overnight stays), and the section appears only once the boundary
   tables have finished loading so the page never jumps.
10. **Posts**: a single section holding a **Slept here** row on any motorhome site, campsite, car
   park, point of its own or bare `geo:` point Pinakes knows (see [Dropped pins](#dropped-pins); when signed in, opening the stay sheet for night date, quietness, levelness, surroundings (`In nature` / `Town or road`), legal signs
   seen, half-star rating, photos and optional note), followed by a borderless **Share your
   experience** prompt row at the top (opening the composer bottom sheet when signed in, or sign-in
   when signed out) and the posts about the place from Nexus and your own posts written here, with
   your own posts and posts from people you follow shown first (newest first within each group).
   Each post card shows its author's picture and name, date (always shown as a calendar date on
   stay reports and on posts on overnight sites and car parks; otherwise relative until a week old),
   stay details (star rating, quiet, level, surroundings, legal signs seen) when present, text, and attached photos
   in one card. Collections stay under **Bookmark** / **Bookmarks** and **More → Add to collection**.
11. The same place on other services ("Also on"), as full-width rows.
12. **Look it up on**: for hotels (Booking.com, Tripadvisor, Google Maps) and for food places and
    sights (Tripadvisor, Google Maps), once the place card has settled, as full-width rows. When an exact link is known
    from Pinakes "Also on", OpenStreetMap tags, or your own typed `facts` posts (`contact:tripadvisor`,
    `tripadvisor`, or a `booking.com` link in `website:booking` or `reservation:website`), the row
    names the site
    (**Booking.com**, **Tripadvisor**, **Google Maps**) and opens that page. Otherwise it opens the
    site's search for the place's name and town and reads **Search on Booking.com**, **Search on
    Tripadvisor**, or **Search on Google Maps** (never shown as an exact match, and omitted when the
    place has no name). No ratings, prices or review texts are read from those sites; nothing is sent
    before a tap; links carry no affiliate codes; and each site can be switched off in Settings →
    [Open in other apps](settings-and-servers.md#open-in-other-apps). At large fonts on a narrow
    screen, when a word would break beside the rows' icons ("Search on Tripadvis" / "or"), the
    rows of "Look it up on" drop their icons together and stay aligned; "Also on" does the same. A
    site name too long for its line breaks after its dot, so with only Booking.com switched on,
    its row keeps its icon ("Booking." / "com" on a 200 dp
    split screen), and TalkBack still reads it whole.
13. **Reviews from Mangrove**, read-only when open reviews exist for the place on
    [Mangrove](https://mangrove.reviews): average 5-star rating and review count, up to three cards
    at first (**Show all N reviews** opens the rest in place), each showing reviewer name (or
    "Anonymous"), date, 5-star rating, review text, attached photos (auto-loading thumbnails
    only from `files.mangrove.reviews`; images on other HTTPS hosts show a **Load photo** tile with
    a font-scaled gallery icon, up to two centered label lines, and up to two centered host lines,
    loading only when tapped; all review photos refuse HTTP redirects to another
    host), **Read on Mangrove** as a text button and
    clickable licence credits (such as CC BY 4.0 or CC BY-SA 4.0). Only publicly known places
    (OpenStreetMap places, Photon results, Pinakes places, Overture places with a stored
    `place.uri`, and web links with a Pinakes card) ask Mangrove; dropped pins, typed coordinates,
    foraging grid cells, uncarded `geo:` links, uncarded web links and Overture places without a
    stored `place.uri` never ask. Reviews are cached in `place-cache.db` for offline reopening
    and off in Offline mode.
14. [Street-level photos](street-level-photos.md), after "Also on", "Look it up on" and any Mangrove reviews.
15. **Correct this place** (for OpenStreetMap places), **Add a missing place** (for dropped pins
    and typed coordinates, after checking nearby OpenStreetMap places), and **Report a map
    problem**, as full-width rows at the end. After sending or queuing an edit or new place, the
    page shows the updated values immediately with **"The map updates later."**

Each part loads on its own. While it loads, static grey bars of its shape stand in its place (the
card's photo, text and details; the Tags row; **Posts**), and they cross-fade to it when it comes;
a part that comes with nothing leaves (except **Posts**, which keeps **Share your experience** at its
top). Section titles are `titleMedium`, without dividers.

What waits to be sent (a Tag or a Post) shows a small clock on the chip or post card without an
extra legend line; TalkBack reads the clock with its status ("Waiting for a connection",
"Waiting: your homeserver is busy", or "Sending…").

With TalkBack, a tap on the opening hours says "Show the week" or "Hide the week" and the row says
"Expanded" or "Collapsed". The phone, website, email and event organiser rows say "Call",
"Open the website", "Write an email" and "Open the organiser's page". The Tag pills,
the **+ Tag** chip ("Add tag"), suggestion chips and **Share your experience** are buttons; a
Tag pill also offers "See who tagged" when people are known for it; a sent photo is a
button that says "Open the photo", and "More posts" is a button. A credit line says "Open the
licence", or "Open the source" when it has no licence page.

### Actions

The page has Directions, Start here, Share and Open in. Open in lists the apps switched on in
Settings, installed ones first. For writes, Bookmark comes after Directions, and Post and Add
to collection after Start here; tagging is inline below the action row (`+ Tag`).

One line of actions, on a phone and beside the map alike: **Directions** as a filled button with
its word, tonal **Add stop** beside it while another route is open with room for more stops
(dropping to a compact icon, or into **More** on a narrow screen at a large font), Bookmark as an icon
(filled while the place is bookmarked; the change cross-fades), then Share and More. More holds
every other action by its words: Start here, Post, Add to collection, and "Open in" each app.
On a phone Share and More fade in once the sheet is over its lowest stop, so the lowest stop has
three tap targets: the handle, Directions and Bookmark (plus **Add stop** when a route is open).
Each icon says its words on a long press and to TalkBack.

## The page offline and fallbacks

When Pinakes cannot be reached, the page still asks Nexus directly for Tags and Posts on the
place's own links, and shows a short note under the address when the card could not load (or dates
the saved details when a copy is shown).
When Nexus cannot be reached either and you are signed in, `FollowedPlaceIndex` reads the public
place Tags, Posts (newest 30 per person) and profile names directly from the homeservers of up to
30 people you follow (rotating across refreshes, up to 4 seconds per person in the core with a
4.5-second safety limit within a 12-second total budget, cached for 15 minutes). Partial or cut-off
scans keep what already arrived and resume from the last complete Tag round on the next refresh;
a Tag, Post or profile file that fails with a server, validation or auth error rather than a
connection, timeout or rate-limit failure is skipped so later items still load and the Tag cursor
moves past it. Because
Tag files are keyed by content hash rather than time, each scan reads up to 100 Tag files per
person continuing from the previous cursor on the next refresh. It shows them with a note and the
credit "Tags and posts: Pubky (people you follow)".

What a page showed is kept on the phone (`place-cache.db`, no-backup folder), so a place reopens
offline with a note saying when its copy is from. Your own Tags in it are shown only
to the account that saw them.

## Dropped pins

A long-press anywhere on the map drops a pin there, also on a point of interest. It does nothing
while an area is picked for download or the pin of the Overnight view's **Add a spot** is placed;
**Pick this spot** there opens the same page for the point under that pin ([Search](search.md)). The pin's page is named by its coordinates and says
"Dropped pin".

A spot to sleep that no map has, such as a quiet lay-by, is logged from its pin: **Slept here**
under **Posts** writes a public stay Post on a `geo:` point. Its sheet asks where the stay goes:
**Within about 100 m** (the default: the point rounded to three decimals of a degree, at most
about 80 m away, named under the choice as "Posted at …") or **Exact point**. A rounded stay's
photos go without their GPS spot, even with Photo locations set to Public. A rounded stay shows
on the pin's page too; the rounded point's other Tags, Posts and Bookmarks do not. Typed
coordinates, a saved point and a GPX waypoint offer the same. The page of a point of its own asks
no server, so it shows only your own stays, not other people's; the Post is public for any Pubky
app to read. Posts on a point of its own show their relative time
("2 h ago") unless a stay is among them.

Other people's spots show on the map as [Pubky places](map.md#pubky-places-on-the-map), and an
Overnight search lists the ones in view as **Stay spot** ([Search](search.md)). The page of
a bare `geo:` point that Pinakes knows (one that names a point and nothing else, such as
"geo:-33.711,150.312") has **Slept here** too, with their stays under **Posts** (dated by night).
Your stay there goes on the same link, so the stays of one spot gather on one page: the sheet has
no Spot choice, as the point is already public, and its photos go without their GPS spot whatever
Photo locations says. No **Slept here** row is added to a `geo:` link that names a place (`?q=` a
café, or any other part after the point), nor to a position another app shared that Pinakes does
not know: it could be where you stand, to the metre; drop a pin there for the Spot choice.

## Overture Maps places

Places opened from a downloaded region's Overture Maps places file (`<region>.overture.db`) show
**"From Overture, may be out of date"** under the address, any website, phone number and email
address stored in the file, and **Not here?** at the end of the page instead of **Report a map
problem** (Overture data is never sent to OpenStreetMap). Tapping **Not here?** hides that place
from offline search and map pins on this phone only, with an **Undo** snackbar.

Tags, Posts, Bookmarks and Collections on an Overture place use the unique target stored in the
region's Overture file: its website when unique across the Overture release, else its `geo:` URI
when no other place in the release shares the same rounded point. Places that share both website
and point with other places in the release open read-only (Directions, Share, details and **Not
here?**, without Tag, Post, Bookmark, photo or collection actions) and ask Pinakes and Nexus
nothing. Reopening a bookmarked or collected Overture place resolves it back to its Overture page
(with **Not here?** and no **Report a map problem**) while the region's file is on the phone.
The data credits at the end of the page credit Overture Maps Foundation (CDLA-Permissive-2.0),
Foursquare OS Places (Apache-2.0) and AllThePlaces (CC0-1.0).

Typed coordinates, a dropped pin and a GPX file's waypoint ([Tracks](tracks.md); one linked to an
OpenStreetMap place opens as that place) open a page without any request. This holds also when they were
bookmarked or added to a collection from that page and reopened from their pin or the Bookmarks
page. The map's Pubky places wait until the map is next moved: by a gesture while the page is open,
or by any move after it closes.

The phone that bookmarked such a point keeps which `geo:` places were bookmarked so, because the
homeserver's bookmark has no room for it. On another phone, or after the app's data was cleared,
such a bookmark reopens as a `geo:` link from another app or a Pubky place with a `geo:` URI does: a
public place, read with its card and Tags.

## How the page loads

`PlacePageController` loads each part on its own: the Pinakes card (read on demand when Pinakes
does not know the place yet), the Wikipedia introduction and Wikivoyage travel guide from
`HttpWikipedia`, read-only open reviews from `HttpMangrove` (both off in [Offline mode](offline.md#offline-mode)),
and Nexus Tags, Posts and
people for every link of the place (collections are not loaded on place open and stay under
**Bookmark** / **Bookmarks**). The links of the place are the one the user had, its OpenStreetMap element, the
card's own link and the spellings people referenced for it, the card's "Also on" links people
referenced (the other members of its Pinakes group) and the spellings each of those carries, at
most 100. Pinakes names a group's members and their spellings on the card, so the page reads no
`/v1/groups/{id}`. Reads on demand have their own rate limit on Pinakes (30 a minute on the
development server); a server that refuses more of them for a while (429) still answers card reads
and searches, and one without them (404) hands over to the next server of the list. A card read
that finds only a read on demand that is still running or came to nothing, for a place nobody
referenced, counts as no card. It caches what was shown in its own SQLite
database (`place-cache.db`, never in a backup). `OpeningSchedule` evaluates OSM opening hours parsed
by osm-opening-hours.

The readers are tested against recorded answers (`shared/src/commonTest/fixtures/place/`, refreshed
by `scripts/place/record-fixtures.py`).

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `place/PlacePageController.kt`, `place/PlacePage.kt`, `place/PlaceSheet.kt`, `place/WebsitePreview.kt`, `write/SleptHere.kt`, `write/PlaceComposer.kt`: loading, website preview resolution/filtering, stay reports (**Slept here**) and layout.
- `fuel/FuelModels.kt`, `fuel/FuelStationMatching.kt`, `fuel/FuelPriceRepository.kt`: per-country official fuel prices, station matching, and freshness checks.
- `place/FollowedPlaces.kt`: bounded direct homeserver fallback for followed users' public Tags and Posts.
- `place/Wikipedia.kt`: Wikipedia introductions and Wikivoyage travel guides in the phone's language (else English).
- `place/MangroveReviews.kt`, `net/ImageLoading.kt`: read-only open reviews from Mangrove (`mangrove.reviews`), same-origin redirect enforcement for review photos, and `photoLink` hop validation for card images, website preview images and street-level photos.
- `ui/MapSheet.kt`, `ui/SheetStops.kt`: the sheet, its stops and its rules; `ui/SidePanel.kt`: the
  panel beside the map; `ui/Skeleton.kt`: the grey bars.
- `place/PlaceActionRow.kt`: the actions.
- `place/PlaceQuickLinks.kt`: the Book/Reserve, Menu, Call, Website, Instagram and Facebook quick-action buttons.
- `place/PlaceLookUp.kt`: **Look it up on** rows (exact links or **Search on …** links for Booking.com, Tripadvisor and Google Maps).
- `place/PlaceCache.kt`: the kept copy.
- `place/OpeningHours.kt`, `place/OsmDetails.kt`: details and opening hours.
- `place/PlaceClock.kt`, `place/PlaceTimeZones.kt`, `place/PolygonBoundary.kt`: worldwide offline
  time zones for opening hours and events.
- `place/SwissCantons.kt`, `place/OvernightSleepingRule.kt`: offline Swiss canton polygons and
  per-country/canton sleeping-in-a-vehicle rules on car parks.
- `map/KeepInView.kt`, `map/ShowPlace.kt`, `map/DroppedPin.kt`, `map/PlacePin.kt`: moving the map,
  dropped pins, the open place's pin.

## Decisions

[Places](../decisions/places.md), [UI and UX](../decisions/ui-ux.md)
