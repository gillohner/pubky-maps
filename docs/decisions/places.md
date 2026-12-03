# Decisions: place pages

Format and how to add one: [README](README.md).

## Layout and opening

- 2026-11-25 **On a phone the place page is a bottom sheet with three stops (header and actions, half, full); on a wide screen (600 dp and more) a 400 dp panel under the search bar.** Google Maps and CoMaps use exactly this pair, and search's panel already set the tablet pattern.
- 2026-11-25 **The sheet opens at half for a search pick or a link, and at its lowest stop for a tapped point of interest or Pubky pin.** You asked for that place in the first case; in the second, the map around it matters.
- 2026-11-26 **The sheet's lowest stop is measured from the header at its own height.** A header measured inside the shorter starting sheet cut the actions row and, at 200 % font, the hours line.
- 2026-11-26 **The header stays pinned while header and handle take at most half the sheet, and scrolls with the page above that.** In a short window (split screen, large font) a pinned header left the sections a strip or nothing.
- 2026-11-26 **While the card loads, the sheet's stops are not capped by the page's length.** A picked place then opens at the height its loaded page has and does not jump when the card arrives; only the card counts, as Nexus parts can wait out a timeout with Synonym blocked.
- 2026-11-25 **The phone sheet's top stop is capped at the page's height; images that fail to load are left out, and so is a photos row whose photos all failed; avatars show an initial or a person icon instead of a placeholder.** A short page then has no empty sheet under its end, and no grey boxes.
- 2026-11-26 **A place tapped on the map that its page would hide moves to the middle of the map left in view, once per tap, never after you moved the map or the sheet; the room counts once every part of the page answered.** Google Maps moves a tapped place clear of its card, while the room you dragged the sheet to is yours; the header grows as parts arrive, so the first settle was too early. A visible place stays still (32 dp margin).
- 2026-11-26 **The map left in view starts under the map's notices and banner.** They cover the map under the bar, mostly when Synonym is blocked.
- 2026-11-26 **A camera that rests where keep-in-view did not move it (My location, a cluster zoom) counts as your move; it is compared on centre, zoom, bearing and tilt with a small tolerance.** Your move must not be undone, and a restored camera comes back a few bits off.
- 2026-11-26 **A search pick or a link's place moves in one camera move to the middle of the map its page leaves in view, worked out in Web Mercator, not with camera padding.** Two moves look like a jump, and padding stays on the camera for every later move.
- 2026-11-27 **The coordinates row shows over a cached card while the fresh card loads.** Hiding it pushed every section under Details down when Pinakes answered.

## Actions

- 2026-11-25 **Open in is an action with the app list in a menu (installed apps first, "(web)" for browser links), not a page section.** It is an action like Share; CoMaps has no equivalent and Google only Share.
- 2026-11-28 **On a phone the actions are one row of 40 dp icon buttons in 48 dp slots, with their words as long-press tooltip and TalkBack label; what does not fit goes under More. The wide panel keeps labelled buttons.** The maintainer asked for labels at medium and expanded width, and the sheet is chosen by the same 600 dp width. (Replaces: a labelled row scrolling sideways everywhere.)
- 2026-11-28 **As icons, only Directions is filled and only an on state (Bookmarked, Starting here) is tonal.** Without words, a tonal Bookmark looked already bookmarked.
- 2026-11-28 **More takes the last slot only when the actions do not fit.** A fixed icon count would hide actions on wide phones or overflow narrow ones.
- 2026-11-28 **The wide panel shows its labelled actions on at most two lines, the rest under a labelled More.** The 400 dp panel showed half of Bookmark with nothing saying Share and Open in were there.
- 2026-11-28 **The route card, the photo page and the Bookmarks page keep their labelled buttons.** They are two or three buttons that fit one row at 360 dp.
- 2026-11-30 **The action order is Directions, Bookmark, Start here, Tag, Post, Add to collection, Share, Open in.** CoMaps and OsmAnd put saving before routing from a place, a place is bookmarked far more often than routed from, and Bookmark now stays shown when the rest go under More. (Replaces: Start here before Bookmark; earlier, no Directions before routing existed.)
- 2026-11-25 **Add photo sits in the Photos section, Write a post and Add to collection beside their section titles, Add tag after the Tag chips, shown also when the section is empty.** Every write has an entry point.
- 2026-12-01 **A section's action sits beside its title only while the title fits on one line there, else under it.** At 200 % font a long title got a word's width and broke inside words.
- 2026-12-03 **The line under a place page's category holds the address (else the district and town) and a link's source; the coordinates only while the card loads, then they are the Details row.** A waypoint, a link's point or a place with no address showed them twice, both in view on a tablet; the place card over the map, which has no Details, still shows them. Details waits for the card, so while it loads the line keeps the coordinates: a place tapped on the map has no address until its card brings one, and a line that appeared then would raise the sheet's lowest stop. A card with no address takes the coordinates off the line, so the header gets shorter by them.
- 2026-11-26 **Coordinates copy from a Details row; the address copies by a long press on the line under the category; "Copied" shows for 2 s.** CoMaps and OsmAnd do it this way, and Android 12 and older show nothing when an app copies.

## Content

- 2026-11-25 **OSM details are read from the Pinakes card's facts by OSM tag name; when a card brings none, the details an offline area keeps are shown.** Photon has none, the OSM editing API forbids read-only use, and public Overpass is at capacity and asks apps to host their own; per-area Overpass for offline areas came later. (Replaces: the details section hidden until Pinakes serves them.)
- 2026-11-25 **Opening hours are parsed with osm-opening-hours (StreetComplete's parser) and evaluated in app code; rules the app cannot evaluate (sunrise, week numbers, Easter) make the day unknown and show the raw text. Holidays are not known, so the page says hours may differ on holidays; the week starts today, in the 24-hour clock.** The parser understands nearly all real strings, and times follow the phone's zone as OSM cards carry none.
- 2026-11-26 **A category reads as the noun people use ("Bakery", "Bookshop", "ATM"), in British English; `railway=station` stays "Station" and `tourism=information` "Information"; OpenMapTiles' shop subclasses are named as shops.** Those two tags also cover metro stations and signposts, and search already calls them "Clothes shop".
- 2026-11-25 **Nexus is asked for every link of the place (the link you had, its OSM element, the card's URI, its refs and other links); Tags are merged per label, your own first, people you follow first among taggers.** One place has many URIs on Pubky.
- 2026-11-25 **"Tagged by A, B and N others" takes N from the larger of the listed people and the largest label, and says "at least N" when unlisted taggers could add more; you are said apart.** Nexus lists 5 taggers per label, and its resource count counts person-label pairs, not people. (Replaces: N from Nexus' taggers count.)
- 2026-11-25 **Tags are labelled chips with counts and the taggers' names.** Who tagged is the social point of Pubky, and the counts are real.
- 2026-11-25 **Posts are Nexus replies of kinds note, article, image, link, video and file, newest first, 20 per page; rating replies are left out.** Ratings wait for social specs 1.1. Photos are image attachments of embedding posts and of replies.
- 2026-11-25 **No star rating or review count in the header.** Ratings wait for social specs 1.1 and Nexus.
- 2026-11-25 **Collections holding the place come from Pinakes, named through Nexus; "Also on" shows each service once and one Wikipedia (the phone's language, else English).** Pinakes lists about 30 Wikipedias per landmark.
- 2026-11-25 **The header shows one card image with its credit, not a carousel; Pubky photos come further down.** Only the card image has licence credits to show beside it.
- 2026-11-25 **The card photo's credit is a one-line strip over the image's bottom; the text credit sits with the data credits at the end.** The credits must stay but should not interrupt the page; CC BY-SA asks for author, licence and source, not their place.
- 2026-11-25 **Collection rows on a place page stay plain text, without a chevron.** A chevron would promise a screen that is not there.
- 2026-12-02 **Every tap on the place page tells TalkBack what it does, and the hours row also says whether the week is shown, as the licence rows in Settings do.** TalkBack said only "double-tap to activate" on the rows, photos and credits, read the chevron's words after the row's, and never called the pills and tiles buttons.

## Kept copy and points

- 2026-11-25 **What a page showed is kept in its own database (`place-cache.db`), the newest 300 places, kept at sign-out; a fully failed load never overwrites it.** The account cache is wiped at sign-out, and public data stays useful offline.
- 2026-11-25 **The kept copy stores whose page it was; for anyone else, own Tags, own Collections and follows are dropped.** The public part stays useful, and the flags are true for one account only.
- 2026-11-26 **The kept copy has three dates: one for eviction, one for the card, Posts and Collections, one for Tags; the offline note names the oldest shown.** One date for all three let a just-opened page be evicted first and older Tags replace newer ones.
- 2026-11-25 **Base map taps open the element from the tile feature id (`osm_id × 10 + 1/2/3` for node, way, relation) with a 12 dp tap slop; the page shows the map's name and class until Pinakes answers.** OpenMapTiles and Shortbread both use this id, checked on Zürich tiles against OSM.
- 2026-11-27 **A long-press anywhere on the map (also on a point of interest) drops a pin whose page is named by its coordinates and asks no server; it opens at the lowest stop with haptic feedback, and does nothing while the area picker is open.** Google Maps' dropped pin works the same, and a pressed point can be your home.
- 2026-11-27 **A Bookmarked `geo:` point reopens as a private point only when this phone marked it as Bookmarked from a dropped pin or typed coordinates.** `geo:` links from other apps and Pubky places with `geo:` URIs are public places whose card and Tags you expect back, and the homeserver's bookmark has no room for the mark.

## Map notes

- 2026-11-27 **OpenStreetMap work starts with anonymous notes ("Report a map problem" at the end of the place page).** The OSM API takes notes without an account, while OSM sign-in and edits need an OAuth app registration.
- 2026-11-27 **A note carries "Place: <name>, <OSM element link>" and `#PubkyMaps`.** Mappers need the element to act on, and the hashtag is how other apps mark their notes.
- 2026-11-27 **There is no note button on a page whose point is a map view or a search centre.** A note there would land where the problem is not.
- 2026-11-27 **A failed note is not put in `ServiceHealth`; a 4xx stops the list, while 5xx, 429 and no connection hand over.** It is your action, answered on its own page, and another server would refuse the same request.
- 2026-11-27 **A server's 2xx counts as sent only when its body is a GeoJSON Feature.** A wrong address's site or a proxy's empty answer made no note, and calling it sent loses the report silently.
- 2026-11-27 **A note no server could be reached for waits in its own outbox (`note-outbox.db`, kept at sign-out); a note with no answer is never queued.** Nothing reached a server, so it cannot become two, and a note written without signal is the common case. (Replaces: send at once only.)
- 2026-11-27 **Waiting notes go when the network returns, at start, and through the existing outbox job, not a second job.** One job already has the back-off, guard and expedited handling.
- 2026-11-27 **A waiting note a server later refuses, or that gets no answer, leaves the outbox.** Sending a refused or maybe-sent note again would fail again or duplicate a public note.
- 2026-11-27 **A note page keeps how far its note got over process death, and a restored maybe-sent page shows the no-answer text.** The request may have arrived, and a public anonymous note cannot be taken back.
- 2026-11-27 **On Android a plain socket timeout of a note counts as a connect timeout, with the read timeout pinned at 4 times the request timeout.** Ktor's Android engine connects a request with a body before it wraps timeouts.
- 2026-11-27 **Notes read the OSM API list only once the settings were read.** A waiting note goes as the app starts, and the built-in defaults could send it to a server you removed.
- 2026-11-27 **Waiting notes have a "Notes waiting" page in Settings, shown only while some wait, not on the Bookmarks page.** Notes are anonymous and need no account; OsmAnd keeps waiting OSM notes in its own list.
- 2026-11-27 **A waiting note can be deleted (asked first) until its try starts.** A request under way may reach a server, and the dialog promises the note never goes.
- 2026-12-01 **The page names a dropped pin's point once, in the top bar; a named place keeps its point in the text.** The note is public at that point, and the name alone does not say where it goes.
- 2026-12-01 **The note page counts characters only from 200 left on; the Post page keeps its "n / 2000" counter.** A count from the start read an odd number (the app adds lines), and Google Maps' report page shows none.

## Street-level photos

- 2026-11-28 **Panoramax photos are one row after "Also on".** They come from outside Pubky, like "Also on", and the Pubky sections stay together.
- 2026-11-28 **The photos are Panoramax' place search: 3-40 m, 60° tolerance, nearest first, one per sequence, at most 6.** The default 30° and 3-15 m left out most photos taken along a street, and one sequence's frames look nearly the same.
- 2026-11-28 **The Panoramax list starts with the federation index, then the OpenStreetMap France and IGN instances; an empty answer is final, and the last 32 places' answers are kept in memory.** The index covers every instance, and a failure should not cost a request per reopening.
- 2026-11-28 **Thumbnails load from the instance that holds each photo, and Settings says so, rather than filtering to listed hosts.** Photos from every instance are the index's point; you can list one instance to keep to it.
- 2026-11-28 **A photo opens in the app's own viewer, with Open in Panoramax inside it.** Google Maps and CoMaps keep a place's photos in the app, and the browser hop loses the place. (Replaces: open the instance's web viewer.)
- 2026-11-28 **The viewer's stage is dark in both themes while its bars keep the app's theme.** Photos read best on dark, and a forced-dark bar would leave dark status icons on black in light.
- 2026-11-28 **A 360° photo is shown flat at the least size covering the stage, turned so the place is in the middle, using the 2048 px copy.** A sphere renderer is a dependency of its own, and full-size 360° photos decode to about 66 MB.
- 2026-11-28 **The viewer switches photos by a thumbnail row, not swipes.** A 360° photo's drag turns it and would fight a pager.

## Departures

- 2026-12-01 **A stop's departures come from Opendata.ch's Transport API, a server list of its own (Departures, in Settings' Directions group), only inside the box around Switzerland and Liechtenstein.** It is keyless and serves the Swiss national timetable with real-time data; no keyless, stable source covers Germany yet.
- 2026-12-01 **The departures are the page's first section under the actions (after an open route's steps).** Google Maps puts them first on a stop's page; they are what a stop is opened for.
- 2026-12-01 **The stop is the nearest within 300 m named as the place (one name ending the other counts, as the timetable puts the town first), else the nearest within 50 m, else none.** A big station's middle lies far from its map point, and its tram stop is a stop of its own: Zürich HB and Bahnhofplatz/HB are 124 m apart.
- 2026-12-01 **Only places the card, the map or search name a transit stop are asked; airports are not.** The timetable has an airport's railway station, which is a stop of its own on the map.
- 2026-12-01 **Twelve departures are asked and six shown, and an open stop is asked again every 60 s only while the map is on screen.** The API asks apps to cache and not repeat a question every few seconds; twelve keep the list full for a few minutes between questions.
- 2026-12-01 **The page's clock (and the search rows' open or closed) ticks as each minute of the phone's clock begins, not every 60 s from the page's opening; the minutes until a departure are those between the clock times, and a departure drops off when its minute ends.** A tick from the opening left "Now" on a tram that had left up to a minute before; whole clock minutes match the times on the list and on the stop's signs.
- 2026-12-01 **Each server's matched stop is kept for the last stop asked, so a refresh asks only `/v1/stationboard`; a failing departures question hands over to the next server and keeps it, and only an answer with `"station": null` (an id the server does not know) matches the stop again, at once.** It halves the questions to the API, which asks apps not to repeat them; DiDok ids are stable, so matching again after a failure (or a 429) would find the same id at the cost of a second question.
- 2026-12-01 **A departure's time is told in Europe/Zurich, not in the phone's zone.** Every stop the app asks for, in the box around Switzerland, is in that zone, the stop's signs show it, and Google Maps tells a stop's times in the stop's zone; the minutes until a departure stay the same either way.
- 2026-12-01 **A delay shows in red after the timetable's time ("12:03 +3").** The SBB app shows it this way, and the planned time is the one on the stop's signs.
- 2026-12-02 **An answer with no stop for a place whose departures were shown keeps them with a plain "Not updated", not "can't reach the timetable".** A server further down the list, or a moment's empty answer, is not believed over the departures shown; it did answer, so saying the timetable is out of reach would be wrong. (Replaces: the outage's words for this case.)
- 2026-12-02 **A place's opening hours are judged at the place's local time, known from a few boxes over Central Europe that hold only land on CET/CEST (told as Europe/Zurich); elsewhere the phone's zone.** OSM's hours are the place's own clock times and Google Maps judges them there, so a user planning a visit from abroad is told the truth; boxes need no data file and no request, cover the regions the app is used in most, and leave out any land on another clock (Britain, Portugal, North Africa, Kaliningrad, Greece, Romania and east) so a wrong zone is never guessed, only today's phone zone kept.
- 2026-12-01 **The timetable's credit sits under the departures, not on the server entry.** Any server of this API serves the same Swiss timetable, whose terms ask for the source to be named.
