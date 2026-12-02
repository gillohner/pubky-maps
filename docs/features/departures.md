# Departures

The page of a public transport stop in and around Switzerland starts with its next departures, as
Google Maps lists them on a stop's page.

## What you can do

- Open a tram or bus stop, a station or a ferry terminal (from the map, search or a link) and see
  when the next trams, buses, trains or boats leave, and where to.

## Which pages show departures

- A place counts as a stop by its Pinakes card's OpenStreetMap category or schema.org type, else by
  the kind the map or search named it. Airports do not count.
- The place must be in the box around Switzerland and Liechtenstein. The box takes in border towns
  such as Konstanz or Annecy, where only stops of lines the Swiss timetable holds have departures.
- The app asks the timetable for the stops near the place's own point and takes the nearest one
  within 300 m named as the place (the timetable puts the town first: "Zürich, Central" is the map's
  "Central"), else the nearest within 50 m, else none. A place the timetable has no stop for has no
  section.
- When the page calls the stop by another name, the timetable's name shows under the section's
  title ("From Zürich, Bahnhofplatz/HB").
- A point of your own (typed coordinates, a dropped pin) asks nothing.

## What the section shows

- Up to six departures. Each has its line ("S2", "IR 36", "Tram 3", "Bus 31"), where it goes, its
  time by the timetable with the minutes it is late in red ("12:03 +3"), its platform, and in how
  many minutes it leaves ("Now" in the clock minute it leaves; none for an hour or more ahead).
- The times are Swiss time, as on the stop's signs, also on a phone set to another time zone.
- Each departure is one TalkBack stop that says all of it.
- A stop with no departure left in its answer says "No departures soon".
- Under the list: "Timetable: opentransportdata.swiss", which opens its terms.
- Until the first answer, a placeholder row per departure holds the list's room.

## Refreshing

- The stop's next 12 departures are asked at once, and again every minute while the page stays
  open on screen. A refresh asks only for the departures of the stop the server matched before,
  one question instead of two. When that question fails, the next server of the list answers;
  the stop is matched again when the server no longer knows it, or when another stop opens. Nothing is asked while the app is
  in the background or Settings is open; a missed minute is asked on return.
- The minutes count by the clock, as the stop's signs do: at 14:05 the 14:07 tram leaves in
  2 min. The page's clock moves on as each minute begins, so a departure that has left drops off
  and "Now" moves to the next one with the phone's clock.

## When the timetable is not reachable

- When every server of the Departures list fails, the section is left out, or keeps the
  departures already shown with "Not updated: can't reach the timetable". The map's line of
  missing parts names departures.
- A later answer with no stop for the place keeps the departures shown with "Not updated": the
  timetable was reached, so the map's line of missing parts no longer names departures.

## Servers and requests

Departures come from the Departures server list (Settings → Server lists → Directions): Opendata.ch's
[Transport API](https://transport.opendata.ch), which serves the Swiss national timetable and its
real-time data from [opentransportdata.swiss](https://opentransportdata.swiss). A failing server
hands over to the next one, also between the stop question and the departures question.

The server learns the point of each stop opened, never your position.

## Code

Paths are under `shared/src/commonMain/kotlin/to/pubky/maps/`.

- `place/Departures.kt`: the Transport API reader, stop matching, line names and the controller
  that refreshes every minute.
- `place/DeparturesSection.kt`: the section on the place page.
- `map/MapRoute.kt`: which pages ask (`PlacePageState.departureStop`).
- `config/ServerDefaults.kt`: the Departures list's default.

The reader is tested against recorded answers (`shared/src/commonTest/fixtures/transport/`).

## Decisions

[Places](../decisions/places.md#departures)
