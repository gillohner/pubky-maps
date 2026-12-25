# Maps data model

Status: Draft. Typed posts in the app still use the [experimental format](../features/typed-posts.md).

Everything a user adds in Pubky Maps can be stored on their own homeserver, in a form other apps can
read. This page says where each kind of input goes and which fields it has.

## Rules

1. **Use a social object when one fits.** Tags, posts, photos, bookmarks, collections, ratings and
   events are not map-specific. They follow the social specs unchanged.
2. **Only facts about the world get a maps kind.** They live in the `maps` namespace, on the same post
   envelope: `/pub/maps/v1/posts/{postId}/{editId}.json`.
3. **One post states one fact.** A visit with a payment, a rating and a photo is three objects, so each
   can be read, corrected and deleted alone.
4. **Borrow names, don't invent them.** OpenStreetMap tags describe places, Darwin Core describes
   species, and the social specs describe time, places and money.
5. **Pick from a list where a reader must act on the value.** Free text goes only in `note`.
6. **The place is the post's `parent`.** What the post is about at that place, such as a species, is its
   `embed`. Neither is repeated in the content, so an indexer finds posts by place and by subject without
   reading the content.

The namespace follows the social specs' rules for app sub-specs, which are a draft for version 1.1.

## Where each input goes

| The user adds | Stored as | Visibility |
| --- | --- | --- |
| A label on a place | Social tag | Public |
| A comment or a photo | Social post, `parent` the place | Public |
| Stars, with or without a text | Social `rating` (1.1) | Public |
| A saved place | Social bookmark | Private |
| A list of places | Social `collection` | User's choice |
| An event at a place, or an answer to one | Social `event`, `rsvp` (1.1) | User's choice |
| "I paid with Bitcoin here", or "they refused it" | Maps `payment` | Public |
| "This tap is dry", "this path is icy" | Maps `condition` | Public |
| "Accident here", "road closed" | Maps `hazard` | Public |
| "The entrance has no steps", "opens at 9" | Maps `facts` | Public |
| A plant, mushroom or animal | Maps `found` | Public |
| A planned route or a recorded track | Maps `route` | Private until shared |
| Home, work and settings | App data under `/priv/pubky.maps/` | Private |

Live location is not stored. Private data on a homeserver is readable by its operator.

## Places

A place is written one way, so everything about it lands together:

- **An OpenStreetMap object:** `https://www.openstreetmap.org/{node|way|relation}/{id}`.
- **A point:** `geo:47.0502,8.3093`, with at most five decimals, no trailing zeros and no parameters.
- **A rough spot:** the same with fewer decimals. Two decimals are about 1 km.

Use the OpenStreetMap object when there is one.

## Members every kind shares

| Member | Type | Rule |
| --- | --- | --- |
| `note` | String | Optional, 1 to 280 characters. |
| `observed_at` | Integer | Optional. When it was seen, in microseconds since 1970. Without it, the post's own time counts. At most two hours after the post's time. |
| `expires_at` | Integer | Only in `condition` and `hazard`, required there. Later than the post's time. |

Unknown members are kept. An unknown value in a fixed list makes the post invalid, so a reader skips it.
Photos are the post's `attachments`. Writers remove location data from them first.

## Kinds

### `payment`

Whether Bitcoin worked at this place. One post per payment or attempt.

| Member | Type | Rule |
| --- | --- | --- |
| `accepted` | Boolean | Required. `false` means the user tried and could not pay. |
| `methods` | List | Required, 1 to 3 different values: `lightning`, `lightning_contactless`, `onchain`. |

The values are the endings of OpenStreetMap's `payment:*` tags. Never store the amount or the invoice.

```json
{ "accepted": true, "methods": ["lightning"] }
```

### `condition`

The current state of an amenity or a path. A new state is a new post.

| Member | Type | Rule |
| --- | --- | --- |
| `about` | String | Required. One OpenStreetMap tag, `key=value`, such as `amenity=drinking_water` or `highway=path`. |
| `state` | String | Required: `ok`, `closed`, `broken`, `dirty`, `dry`, `blocked`, `muddy`, `icy` or `snow`. |
| `expires_at` | Integer | Required, at most 365 days after the post's time. |

`about` is needed because one place can have several things, such as a toilet and a tap in a station.

```json
{ "about": "amenity=drinking_water", "state": "dry", "expires_at": 1798761600000000 }
```

### `hazard`

Something on a road or cycleway that people should know now.

| Member | Type | Rule |
| --- | --- | --- |
| `type` | String | Required: `accident`, `closure`, `roadworks`, `obstacle`, `congestion`, `ice`, `flooding`, `poor_visibility`, `police`, `speed_camera` or `other`. |
| `heading` | Integer | Optional. The direction of travel it affects, 0 to 359 degrees. Without it, both directions. |
| `expires_at` | Integer | Required, at most 30 days after the post's time. |

`other` needs a `note`. A road closed for longer belongs in OpenStreetMap.

```json
{ "type": "obstacle", "heading": 120, "note": "Tree on the right lane", "expires_at": 1798203600000000 }
```

### `facts`

What the user checked about a place, as OpenStreetMap tags. One post per person and place: a correction
is an edit.

| Member | Type | Rule |
| --- | --- | --- |
| `tags` | Object | Required, 1 to 30 entries. Keys and values are strings of 1 to 255 characters. Keys have no spaces and no `=`. |

This one kind covers accessibility, opening hours, diet options and contact details without a new format
for each. On a `geo:` point, `name` and a main tag such as `amenity=cafe` describe a place that is missing
from the map. Values come from the user's own knowledge, never copied from another map.

```json
{ "tags": { "wheelchair": "yes", "toilets:wheelchair": "no", "opening_hours": "Mo-Fr 09:00-18:00" } }
```

The post does not change OpenStreetMap by itself. See
[Updating OpenStreetMap](#updating-openstreetmap).

### `found`

A species the user found. The post's `embed` is the species, as its Wikidata page:
`https://www.wikidata.org/wiki/Q188749`. Two names with one page are one species. A find without `embed`
has a name the app could not match yet. Member names are Darwin Core's.

| Member | Type | Rule |
| --- | --- | --- |
| `scientificName` | String | Required, 1 to 100 characters. |
| `vernacularName` | String | Optional, 1 to 100 characters. |
| `individualCount` | Integer | Optional, 1 to 10,000. |
| `eventDate` | String | Optional. The day, `YYYY-MM-DD`. Replaces `observed_at` in this kind. |

Writers use a rough spot or an area by default, because anyone can read the post.

```json
{ "scientificName": "Cantharellus cibarius", "vernacularName": "Chanterelle", "individualCount": 12, "eventDate": "2026-09-12" }
```

### `route`

A planned route or a recorded track. It has no `parent`.

| Member | Type | Rule |
| --- | --- | --- |
| `name` | String | Required, 1 to 100 characters. |
| `activity` | String | Required, as OpenStreetMap's `route` values: `hiking`, `foot`, `running`, `bicycle`, `mtb`, `horse`, `ski` or `road`. |
| `waypoints` | List | Required, 2 to 100 of `{ "uri", "name"? }`. Each `uri` is a place as above. |
| `line` | String | Required. The path as an encoded polyline with five decimals. |
| `distance_m`, `ascent_m`, `descent_m` | Integer | Optional, metres. |
| `duration_s` | Integer | Optional, seconds. |
| `recorded` | Boolean | Optional. `true` for a track that was travelled. |

The content is at most 200,000 characters. Longer tracks are simplified before saving. GPX stays the
format for import and export. Before a track is shared, the app offers to cut its first and last 200 m.

```json
{ "name": "Old town walk", "activity": "foot", "waypoints": [{ "uri": "geo:38.5,-120.2" }, { "uri": "geo:43.252,-126.453", "name": "End" }], "line": "_p~iF~ps|U_ulLnnqC_mqNvxq`@", "distance_m": 4200, "recorded": false }
```

## How readers combine posts

| Kind | What counts |
| --- | --- |
| `rating`, `facts` | The newest version per person and place |
| `payment` | Every post. The newest one says when Bitcoin last worked or failed. |
| `condition` | The newest per place and `about`, until it expires |
| `hazard` | Every one that has not expired |
| `found`, `route` | Every post |

**Confirming** uses social tags on the post, not a new kind: `still-there` or `gone`. The app shows how
many people said each and puts people the user follows first.

## Privacy

A public post about a place says that its author was there, and when. The app says so before the first
one, never posts by itself, and asks before each `hazard` while driving. A user can delete any post.

## Updating OpenStreetMap

Users can sign in with their OpenStreetMap account to change the map itself. The app asks for it only when
they first do something that needs it.

| What the user does | Homeserver | OpenStreetMap |
| --- | --- | --- |
| Corrects a detail or adds a missing place | No | An edit under their name |
| Checks a place (`facts`) | Yes | Only when they choose **Also update OpenStreetMap** |
| Reports a map problem | No | A note, under their name or anonymous |
| Rates, tags, posts, pays, or reports a condition, hazard or species | Yes | Never |

- The app shows the old and new values before it sends an edit, and never sends one by itself.
- When someone else changed the place in the meantime, the app shows both values and asks.
- Neither account names the other. The app warns that sending the same facts to both at once can still
  link them.

## Changes from the experiment

| Now | Becomes |
| --- | --- |
| `review`, 1 to 5 stars | Social `rating`, 1 to 10 half stars |
| `paid`, `method: both` | `payment` with `accepted` and `methods` |
| `access` | `facts` with `wheelchair`, `toilets:wheelchair` and other tags |
| `condition.subject` | `condition.about`, an OpenStreetMap tag |
| `found.taxon`, `common`, `count` | Darwin Core names, and the species in `embed` |
| `geo:47.38,8.54;u=1000` | `geo:47.38,8.54` |

Posts in the old format are skipped. They only came from the experiment.

## Order of work

1. A `pubky-maps-specs` crate in this repository: the kinds, their rules and test vectors, built on the
   social specs' sub-spec helpers.
2. The changed kinds in the app: `payment`, `condition`, `facts`, `found`, and `rating`.
3. `route`, private first, with GPX import and export.
4. `hazard`, with its privacy step.

The app keeps all of this behind **Settings → Experimental** until social specs 1.1 is released.
