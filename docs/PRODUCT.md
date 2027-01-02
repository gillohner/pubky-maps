# Product

What Pubky Maps is for and the rules a change must respect. What each feature does is in
[docs/features/](features/); how it should look is in [DESIGN.md](DESIGN.md); why a single choice was
made is in [docs/decisions/](decisions/README.md).

## Who it is for

- People who want search, directions and offline maps from open data, without an account.
- People on Pubky who want to Bookmark, Tag and Post about places and keep that data on their own
  homeserver.

## What it should be best at

- **Everyday map use.** Compare a screen with Google Maps, CoMaps and OsmAnd before you call it done,
  by what a user does: how many taps and screens an action takes.
- **Working without a connection.** The map, search and place details of a downloaded area work in
  flight mode; writes wait and are sent later.
- **Working without any one company.** With every Synonym server blocked, the app starts and shows the map.
- **Places with people in them.** Tags, Posts and photos sit on the place page itself.

## Rules

### Servers and sources

- Every service is an editable, ordered list of servers with fallbacks, so no single server can stop
  the app. ([Server lists](features/settings-and-servers.md#server-lists))
- The update feeds are the exception: fixed per build, because a build's channel is.
- A missing service makes one feature say so. It never stops the app or blocks the screen.
- Data comes from public sources that need no key, each credited where it shows.
  ([Data sources](data-sources.md))
- Overture places fill gaps in offline search. They rank and draw below OpenStreetMap's.

### The user's data

- Nothing with a choice is public by default. Tags and Posts are public by nature, and the app says so.
- A new version never makes existing data more public: a choice the user made stays, even when it
  equals the default.
- Changing where new data goes does not move old data. A move would be a surprise upload or deletion.
- A point of the user's own (typed coordinates, a dropped pin, a GPX waypoint with no OpenStreetMap
  link) opens without asking a server about it, because it can be their home. Only what the user then asks for sends it, such as
  Directions.
- The link a user had stays the place's address. Tags and Posts go on it, not on a rewritten one.
- Bookmarks, Collections and Tags show only what can be a place, because other Pubky apps share the
  same folders.

### Behaviour

- Search, places and directions work signed out. Sign-in is asked for when a write needs the homeserver.
- A write made offline is kept and sent later, also with the app closed.
- A control is shown only when it works. No stubs, no "coming soon".
- A rule that depends on the country (closed days for picking mushrooms) follows **Mushroom picking
  bans** under Settings → Local rules: on by default, and the rule stays shown with a Change link
  when off.
- A forecast says it is one. Nature's foraging forecast never suggests that a mushroom is safe to eat, and
  shares a find only as a grid cell of about 1 km.
- Experimental features are off until switched on in Settings → Experimental, and change nothing
  while off.

### Words

- Use the Pubky terms in [AGENTS.md](../AGENTS.md#wording): Bookmarks, not "Saved"; Collections, not
  "lists".
- Name a missing service by what the user misses ("Can't reach Pubky places"), not by its server
  software. Settings may name the software.

## What it does not do

- **OpenStreetMap corrections only.** You can correct place details (opening hours, phone,
  website, wheelchair access, diet, payment, closed for good) under your OpenStreetMap account, or
  leave a map note—anonymously by default, or under your OpenStreetMap account when signed in
  ([Map notes](features/map-notes.md), [OpenStreetMap account](features/osm-account.md)). Moving
  or deleting objects and drawing lines or areas are out.
- **No live location sharing and no location history.**
- **No analytics or crash reporting.** What each server learns is listed in
  [Privacy](features/privacy.md#what-servers-learn).
- **No iOS build.** The shared code declares the targets; Android comes first.
- **No updater in the store build.** The store updates it.
