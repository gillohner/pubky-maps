# Decisions

This folder records the product, UX and technical decisions behind Pubky Maps, each with its
reason. The reason is what lets the next person change a decision safely.

## Topics

| File | Covers |
| --- | --- |
| [toolchain-and-build.md](toolchain-and-build.md) | Kotlin, Gradle, Android SDK levels, libraries, the Rust core's build and bindings, advisory checks |
| [ci-and-tests.md](ci-and-tests.md) | CI workflows, caches, emulator tests, StrictMode, unit, host and screenshot tests |
| [releases-and-updates.md](releases-and-updates.md) | Flavours, signing, versionCodes, edge releases, the update feed and the in-app updater |
| [privacy-and-servers.md](privacy-and-servers.md) | Settings storage, server lists, working without Synonym, what is stored online, phone-only data, secrets |
| [pubky-and-sign-in.md](pubky-and-sign-in.md) | The core's objects, sign-in, the outbox, Tags, Posts, Bookmarks, Collections, Pinakes checks |
| [map-and-tiles.md](map-and-tiles.md) | Styles, credits, location, the opening view, Pubky places on the map, points of interest, taps, layers |
| [search.md](search.md) | Sources, ranking, layout, scope chips, category searches, offline search |
| [offline.md](offline.md) | Downloads, region packs, updates, freeing old tiles, Pubky places and details of areas, district and town, Offline mode and the region screens |
| [places.md](places.md) | Place pages, actions, content, the kept copy, map notes, street-level photos, departures |
| [directions.md](directions.md) | Directions, Start here, guidance, voice |
| [map-links.md](map-links.md) | Reading, following and building map links, Open in |
| [tracks.md](tracks.md) | Opening GPX files, the track on the map |
| [ui-ux.md](ui-ux.md) | Settings layout, sheets, large fonts, dark theme, the [redesign](../design/redesign.md) |
| [typed-posts.md](typed-posts.md) | Typed posts (experimental): the switch, the format, the sign-in, writing and reading them |

## Format

One decision per line, under the matching heading of its topic file:

```markdown
- YYYY-MM-DD **The decision, stated as what is now true.** Why. (Replaces: what it replaced.)
```

- Keep it to one or two sentences of reason. Put details in the code or the feature doc.
- Add `(Replaces: …)` when the decision changes an earlier one, and edit the earlier line into
  this one instead of keeping both. The file then always shows what is true now.
- Write for a public repository: no machine names, internal paths, agent or tool names, chat
  references, run ids or secrets.
- Use the Pubky terms the app uses: pubky, homeserver, Pubky Ring, Profile, Tags, Posts, Bookmarks,
  Collections.

## Add a decision

1. Make the change.
2. In the same pull request, add one line to the topic file under the matching heading. If no topic
   fits, add a heading; add a new file only for a new area, and list it in the table above.
3. When the decision replaces an older one, merge the old line into the new one with
   `(Replaces: …)`.

`.gitattributes` sets `docs/decisions/*.md merge=union` (not for this README), so lines that parallel branches add to the
same file merge without conflicts. After such a merge, check that the new lines sit under the right
heading.
