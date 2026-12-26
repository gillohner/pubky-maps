# pubky-maps-specs

Sub-spec crate for Pubky Maps under the `maps` namespace, built on
`pubky_social_specs::subspec`.

## Paths

- Public posts: `/pub/maps/v1/posts/{id}/{editId}.json`
- Private posts (used for `route` until shared): `/priv/maps/v1/posts/{id}/{editId}.json`
- Versionless references: `pubky://{owner}/{pub|priv}/maps/v1/posts/{id}`

## Kinds

| Kind | Root | Parent | Embed | Purpose |
| --- | --- | --- | --- | --- |
| `payment` | `public` | Place URI | None | Bitcoin payment accepted or refused, with methods |
| `condition` | `public` | Place URI | None | Current state of an OSM amenity or path (`key=value`), with `expires_at` |
| `hazard` | `public` | Place URI | None | Temporary road/cycleway hazard with optional `heading` and `expires_at` |
| `facts` | `public` | Place URI | None | Checked OSM tags (`tags` map) |
| `found` | `public` | Place URI | Optional species URI (Wikidata) | Species sighting with Darwin Core fields |
| `route` | `private` / `public` | None | None | Planned route or recorded track with waypoints and 5-decimal encoded polyline |

Places use canonical OpenStreetMap object URLs (`https://www.openstreetmap.org/{node|way|relation}/{id}`),
`geo:<lat>,<lon>` with at most 5 fraction digits and no parameters (no `;u=`), or another non-OSM,
non-geo URI through `pubky_social_specs::places`.

## Reading and writing versions

Call `pubky_maps_specs::{read_version, create_version, edit_version}` (or call
`check_post_times(&post, id)` alongside `pubky_social_specs::subspec::read_version`), because
`PostKind::validate_content` does not receive the post's `id` timestamp needed to enforce the
relative `observed_at` (`<= id + 2h`) and `expires_at` (`id < expires_at <= id + 365d / 30d`)
bounds.

- `vectors/maps.jsonl`: conformance vectors checked directly via `subspec::vectors::check_vectors`.
- `vectors/maps_times.jsonl`: conformance vectors for relative `observed_at` and `expires_at`
  bounds checked via `pubky_maps_specs::read_version`.

## Shared social primitives used instead of copies

- **Tags**: `/pub/social/v1/tags/{hash}.json` (including confirming conditions with `still-there` / `gone`)
- **Posts / replies**: social posts with `parent`
- **Ratings**: social `rating` (1 to 10 half stars)
- **Bookmarks & collections**: social bookmarks and `collection` posts
- **Events & RSVPs**: social `event` and `rsvp`
- **Files & attachments**: social files under `/.../social/v1/files/` and `attachments`
