# Design

The UI rules for every screen. Exact values (colours, corners, spacing, type, icons, motion) are in
[Look and motion](features/theme.md); the reasons are in [UI and UX decisions](decisions/ui-ux.md);
designs for work not built yet are in [docs/design/](design/).

## Principles

1. **The map is the screen.** Nothing sits on it that the current task does not need.
2. **One place for each kind of thing.** Search at the top, the task's sheet at the bottom, round
   buttons at the bottom end, one notice under the search bar.
3. **Fewer taps win.** Do it where the user is: a tag is typed on the place page, not on a page of
   its own.
4. **Say it once.** A credit, a state or a failure shows in one place per screen.
5. **One look.** Take values from the tokens, never from literals.
6. **Remove rather than add.** One main action per screen, one way to do a thing, no line that
   repeats what the screen already shows, no outline round something that spacing or fill already
   groups, and secondary facts or actions behind plain rows or a tap.

## The map

- Layers and My location are always there on the idle map: no hiding on a tap, no fading on a pan.
  They ride on a sheet's top edge, and leave only when a sheet, a page, guidance or the area picker
  takes their room. ([When the controls show](features/map.md#when-the-controls-show))
- One notice at a time, as a chip under the search bar with a fixed priority
  ([Notices](features/map.md#notices)). The answer to something the user just did is a snackbar.
- The copyright credits of the map style stay visible without a tap.
- What the map draws has its own colours in `ui/MapColors.kt`. The main marks keep theirs on every map
  style: teal for Pubky places, blue for the route and the user's position, red for a found or opened
  place, purple for Bookmarks. A new layer adds its colours there and must read apart from these.
- Look at a layer over the light, dark and satellite map before you call it done.

## Sheets and pages

- Every sheet over the map is `ui/MapSheet.kt`. It closes by Back or a drag down and has no Close
  button; the side panel of a wide screen has one. The results sheet does not close by a drag.
- Tagging happens on the place page. Posts, photos and star ratings share one composer sheet over it,
  which keeps its draft when swiped away.
- Lists and settings are full pages. They take their rows, group titles, badges and radio rows from
  `ui/ListParts.kt`. A row's end says what a tap does.
- From 600 dp wide, the task moves into a side panel; full pages stay a centred column.
- A screen is a composable that takes plain state, plus a route that wires the live map. Only the
  first can be drawn in a screenshot test.

## Everyone can use it

- Tap targets are at least 48 dp (`TouchTarget`).
- Text and its background meet WCAG AA in both themes, and AAA (7:1) when the phone asks for more
  contrast, because that setting is how a user with low vision says the standard colours are not
  enough; `ThemeContrastTest` computes the pairs.
- What guidance says aloud at a turn or on arrival is also felt as a vibration, so it reaches a user
  who cannot hear it or has the voice off.
- At 200 % font size, text wraps instead of being cut after one line. Add a large-font screenshot when
  a text can wrap.
- TalkBack hears what each control does and its state, and cannot reach what a sheet or page covers.
- A drag always has another way, such as TalkBack's Move up and Move down.
- With "Remove animations" on, every state is there at once.

## Loading and failing

- Grey bars stand in for what loads. They do not shimmer.
- A failure is said where it happened, in plain words, with **Try again** when trying again can help.
- Something that waits to be sent carries a clock.

## What enforces it

| Rule | Check |
| --- | --- |
| No colour or corner literal outside the theme files | `ThemeLiteralsTest` |
| Contrast of the colour pairs | `ThemeContrastTest` |
| Screens look as recorded | `verifyRoborazziDirectDebug` ([Screenshot rule](../AGENTS.md#screenshot-rule)) |
| Animations removed | `MapSheetWithoutAnimationsTest`, `SearchWithoutAnimationsTest` |
| Every UI change | The PR states what it removed or why nothing could go |
| The map itself | Your eyes, on the emulator screenshots ([verify skill](../.agents/skills/verify/SKILL.md)) |
