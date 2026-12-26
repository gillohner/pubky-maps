# Nature

Status: Draft. Today the app has a [Foraging layer](../features/map.md#foraging) with four mushrooms.

Nature is a small app inside Pubky Maps for finding out what grows where and when, and for sharing finds.
It is the first **theme**: a topic with its own search, pages and reports on the same map.

## What a theme is

A theme opens from **Layers** or from search, and can be pinned to the map. While it is open:

- the search bar searches the theme, such as species instead of places;
- the map shows the theme's layers, and the other pins step back;
- the bottom sheet holds the theme's pages;
- **Close** returns to the normal map as it was.

A theme uses the app's own map, sign-in, offline regions, tags, posts and bookmarks. Some examples of
later themes: Bitcoin, hiking, and water and toilets.

## What people can do in Nature

| Screen | What it shows |
| --- | --- |
| **Around here** | Species recorded near the map's centre in this season, most records first. Filters: mushrooms, plants, trees, berries, animals. |
| **Search** | Species by common name in any language, or by scientific name. |
| **Species** | Photos, names, description, months it is seen here, where it grows, finds, comments and tags. |
| **Map** | Where the chosen species was recorded, as coarse cells, with finds of people you follow on top. |
| **Forecast** | Today's weather and season forecast for species that have one. |
| **My finds** | Your finds by date and species, with export. |

**Report a find** takes a photo, a species and a place. The place is rounded to about 1 km by default.

## Where the data comes from

| Data | Source |
| --- | --- |
| Species identity, names in many languages | Wikidata |
| Description and photos | Wikipedia and iNaturalist, through Pinakes cards |
| What was recorded here, by month | GBIF occurrence search |
| Coarse cells on the map | GBIF map tiles |
| Finds, comments, tags | Users' homeservers, through Nexus |
| Offline | A species list with names in the region download |

GBIF counts say where people looked, not where a species is common. The page says "142 records", never
"common here".

## How social data ties to a species

A species is an external resource: one web address that everyone's posts point to. For a species picked
in the app, Nature writes the Wikidata page, because it is stable, has names in many languages, and links
to GBIF, iNaturalist and Wikipedia. A link the user pasted is kept as it is.

| The user | Object | Points to the species with |
| --- | --- | --- |
| Comments on a species, or answers a question | Social post | `parent` |
| Tags it, for example `edible-spring` | Social tag | `uri` |
| Saves it, or adds it to a list | Social bookmark or collection | The target |
| Reports a find | Maps `found`, `parent` the place | `embed` |
| Comments on someone's find | Social post, `parent` the find | |

People may also comment on the same species from another app, using its Wikipedia, GBIF or iNaturalist
page. Pinakes knows which pages are the same species. The Species screen asks Nexus about the exact matches,
at most 10 pages, and shows one list, with the page each comment was written on. Nothing is rewritten.
Comments need a Nexus that serves replies to external resources. Finds need one that indexes the `maps`
namespace.

## Safety

- The app never says that something is safe to eat, and never identifies a species for the user. Every
  mushroom page says so.
- Known poisonous look-alikes come before the description.
- Finds of threatened species, nests and orchids stay on the phone.
- Local picking bans show on the find form and in the forecast.

## Order of work

1. The theme frame, with today's Foraging forecast moved into it.
2. Species search, **Around here** and the Species page.
3. Comments, tags and bookmarks on a species.
4. **Report a find** with the species in `embed`, and **My finds**.
5. Map cells, then the offline species list.
