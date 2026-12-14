# Place pages

A place page shows what a place is, where it is, how to get there, and what people wrote about it
on Pubky. It opens from search, from the map, and from links of other apps.

## What you can do

- Open a place from a search result, a link from another app, a point of interest tapped on the
  base map (by its OpenStreetMap element), a Pubky place on the map, or a long-press anywhere on the
  map.
- Get [directions](directions.md) to it, or start directions from it (**Start here**).
- Share it or open it in another map app (**Open in**).
- Signed in: Bookmark it, Tag it, write a Post, add a photo, add it to a collection (see
  [Pubky social](pubky-social.md)).
- [Report a map problem](map-notes.md) to OpenStreetMap's mappers.
- See [street-level photos](street-level-photos.md) of it.
- At a public transport stop in and around Switzerland, see its next [departures](departures.md).

## Layout

On a phone the page is a sheet over the map with three heights: header only, half the screen, or
the whole screen. On a wide screen it is a panel beside the map.

### Keeping the place in view

- A place tapped on the map that its sheet or panel would hide moves to the middle of the map left
  in view (also under the notices below the search bar). It moves once the sheet has opened, or,
  while the page loads, once its growing header covers it. It does not move after you moved the map
  or the sheet.
- A search result or a link's place goes there in one move as its page opens.

## What the page shows

1. The name, what the place is, the distance and the address (else its district and town), and for a
   link the app it came from ("From a Google Maps link"). A point's coordinates are not repeated
   there: they are listed once, under Details, where a tap copies them. While the Pinakes card
   loads (Details waits for it), that line shows the coordinates of a place with no address yet
   (unless its name is them); once the card is in, or has failed, they move to Details and the
   card's address, if it has one, takes their place. Under it, whether the place is open now
   ("Open · Closes 18:00"); while the card of an OpenStreetMap place loads, a grey bar holds that
   line, so the actions do not move up when the hours come. A card with no hours takes the bar
   away. Places that have no hours hold no bar: a stop, a town or district, a street, an address,
   a building, or a natural feature (a peak, a pass, a lake, a river, a forest).
2. The actions (see below).
3. At a public transport stop, its next [departures](departures.md).
4. The Pinakes card's photo and text, with their credits. An OpenStreetMap place nobody on Pubky
   has referenced yet has no card in Pinakes: the page then asks Pinakes to read its OpenStreetMap
   element (`POST /v1/resolve`, a few seconds at most) and shows the card it makes, with what the
   place is and its address, under the card's grey lines meanwhile. Pinakes adds the place's photo
   and description from Wikidata within a minute or so, so they show the next time the page opens.
   A place Pinakes cannot read in time, or a link that is no OpenStreetMap element (a web page, a
   map link), has no card, and the page shows no offline note: Pinakes did answer. Such a place is
   read again the next time its page opens; a card kept from an earlier visit stays on the page
   while it is.
5. OpenStreetMap details: opening hours with open or closed now, phone, website, wheelchair access,
   cuisine. They come from the card's facts when Pinakes serves them, or, when the card brings none,
   from those an [offline area](offline.md#place-details-without-a-connection) keeps.
   Open or closed is judged at the place's own time: a Zürich café looked at from a phone set to
   New York says whether it is open in Zürich now. The app knows the zone of most places on Central
   European Time: Switzerland, Germany, Austria, Italy, France, most of Spain, the Benelux, Czechia,
   western Poland and Hungary, Slovenia and Croatia. Elsewhere, including Denmark, Sweden, Galicia,
   eastern Poland and Belgrade, it uses the phone's zone.
6. Pubky Tags with their counts and who tagged. People you follow come first, and your own Tags are
   marked.
7. Photos and Posts about the place from Nexus, newest first.
8. The public collections that hold it, each with how many places it holds. Other apps' objects in
   a collection, such as pubky.app posts, are not counted, and no count is shown when none of its
   items can be a place.
9. The same place on other services ("Also on").
10. [Street-level photos](street-level-photos.md), after "Also on".
11. **Report a map problem**, at the end.

Each part loads on its own and is hidden while it has nothing.

With TalkBack, a tap on the opening hours says "Show the week" or "Hide the week" and the row says
"Expanded" or "Collapsed". The phone, website and email rows say "Call", "Open the website" and
"Write an email". When signed in, the Tag pills, "Add tag" and "Add photo" are buttons; a sent photo
is a button that says "Open the photo", and "More posts" is a button. A credit line says "Open the
licence", or "Open the source" when it has no licence page.

### Actions

The page has Directions, Start here, Share and Open in. Open in lists the apps switched on in
Settings, installed ones first. For writes, Bookmark comes between Directions and Start here, and
Tag, Post and Add to collection come after Start here.

| Screen | How the actions show |
| --- | --- |
| Phone | One row of icon buttons (Directions filled). Each says its words on a long press and to TalkBack. The ones that do not fit go under More. |
| Wide screen, beside the map | Labelled buttons on at most two lines. The rest go under a labelled More. |

## The page offline

What a page showed is kept on the phone (`place-cache.db`, no-backup folder), so a place reopens
offline with a note saying when its copy is from. Your own Tags and collections in it are shown only
to the account that saw them.

## Dropped pins

A long-press anywhere on the map drops a pin there, also on a point of interest. It does nothing
while an area is picked for download. The pin's page is named by its coordinates and says
"Dropped pin".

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
does not know the place yet), then Nexus Tags, Posts and people for every link of the place, then
the collections. Reads on demand have their own rate limit on Pinakes (30 a minute on the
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

- `place/PlacePageController.kt`, `place/PlacePage.kt`, `place/PlaceSheet.kt`: loading and layout.
- `place/PlaceActionRow.kt`: the actions.
- `place/PlaceCache.kt`: the kept copy.
- `place/OpeningHours.kt`, `place/OsmDetails.kt`: details and opening hours.
- `place/PlaceClock.kt`: the time at a place, for its opening hours.
- `map/KeepInView.kt`, `map/ShowPlace.kt`, `map/DroppedPin.kt`: moving the map, dropped pins.

## Decisions

[Places](../decisions/places.md), [UI and UX](../decisions/ui-ux.md)
