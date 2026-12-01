# Decisions: UI and UX

Format and how to add one: [README](README.md). Most UI decisions are compared with how Google
Maps, CoMaps and OsmAnd handle the same screen.

## Settings

- 2026-11-25 **Settings is a grouped list with section headers (the CoMaps and OsmAnd pattern), not Google Maps' flat list; a topic with more than one control opens its own page; pages are at most 720 dp wide and centred on tablets.** A switch then stays next to its label on a wide screen.
- 2026-11-25 **Adding a server is a page of its own (address, optional name, Add), not a dialog.** A dialog with text fields never settled under Robolectric at phone width, and a full page keeps the fields usable with the keyboard up and 200 % fonts, like Android's Add network screen.
- 2026-11-26 **The Settings account row's subtitle wraps without a line limit and its headline to 2 lines.** At 200 % font the text hid what signing in is for.
- 2026-12-01 **A licence row tells TalkBack "Expanded" or "Collapsed", and its link buttons say whose they are ("Source code of pubky") while showing only "Source code".** TalkBack reaches the buttons after the row, and four "Licence, button" in a row could belong to any library; the spoken label starts with the shown word, so Voice Access still finds it.
- 2026-12-01 **A library under several licences gets one licence button per licence, named as its badge; one licence keeps "Licence". A licence shows its text from the list in the app, and opens its web page only when the list has no text.** One button opened only the first licence, so Java Native Access never showed its Apache-2.0 licence and JavaCPP two of its three; text first keeps the Apache-2.0 text of the core's Rust crates readable offline once it has a button of its own.

## Sheets and pages

- 2026-11-25 **Write pages (Tag, Write a post, Add a photo, Add to collection) and the Bookmarks screen are full pages over the map, not modal sheets.** Each has a text field (keyboard, 200 % fonts), Robolectric screenshots of dialogs with text fields never settle, and Google Maps' review and label pages are full pages too.
- 2026-11-25 **The phone results sheet has a handle and three heights: lowest, half (opens there) and full (up to under the search bar); my location and the credits ride on its top edge and hide when full.** Google Maps' result sheet works this way.
- 2026-11-25 **On the phone sheets, my location and the credits are left out whenever they would reach under the search bar, also while dragging.** They would sit under the bar, out of reach.
- 2026-11-26 **The results sheet is also dragged by its list: up raises it before the list scrolls, down with the list at its top lowers it.** Google Maps' and CoMaps' result sheets do this, and a handle-only sheet felt stuck.
- 2026-11-26 **The results sheet's lowest height is the handle plus the measured first result plus the navigation bar, at most half the screen; the sheet keeps its height when heights change.** Google Maps' collapsed results show exactly one whole result, and a fixed 120 dp cut it at 200 % font.
- 2026-11-26 **The lowest height exists only when it lies at least 24 dp below half; a sheet settled there scrolls its list to the start.** A lowest height next to half looked the same, so the handle's tap seemed to do nothing, and a scrolled list there showed a cut row.
- 2026-11-27 **Every phone sheet settles by one rule: a release at 400 dp/s or faster goes to the next height in its direction, a slower one to the nearest (`ui/SheetFling.kt`).** The sheets used different speeds, some in pixels, so a flick that moved a sheet on one phone fell back on another.
- 2026-12-01 **The map's notices and the "Search this area" pill leave TalkBack's reach while a phone's results or place sheet reaches over them (its top edge at or above theirs), and come back once it is lowered; decided by the edges, not by the sheet's stop.** The sheet covers them there, but Compose's own check of covered nodes counts only the sheet's handle and rows, not the empty part under a short list, so TalkBack read lines no one sees and the Retry button under the sheet. A short place page's top stop ends below the notices, where they are seen and must stay readable.

## Large fonts

- 2026-11-26 **The photo page's Choose and Take buttons sit in a FlowRow, with no line limit on the labels.** In a Row the second button got the leftover width and broke into one syllable per line at 200 %.
- 2026-11-26 **The area picker's top bar grows with its text (at least 48 dp).** At 200 % font the fixed bar cut the instruction.
- 2026-11-26 **While the area picker is open, the scale bar and compass start under its frame, not hidden.** The scale helps judge the area's size and the compass stays reachable.
- 2026-11-26 **A note's action ("Try now", "Retry") sits beside its text only when the text fits there on one line, else under it at the end (`NoteWithAction`).** Beside a wrapped note the text got a narrow column, and Material puts an action that does not fit beside long text under it.
- 2026-11-26 **A kept-copy note puts its sentence under the badge when beside it would take more lines than on the whole width (`KeptNote`); badge and count lines elsewhere share the rule (`KeptLine`).** At 200 % font a badge takes a third of a phone, and narrow ragged lines are what hurts reading. Normal-font screenshots stay pixel-identical.
- 2026-11-27 **Icons inside a line of text are sized in sp (`TextIcon`); button and standalone icons stay in dp.** Inline icons then keep their ratio with the label at every font scale, while Material sizes buttons in dp.
- 2026-11-27 **The Add photo tile centres its label with 8 dp side padding; the tile stays 120 dp.** At 200 % the label wraps and read as pushed to the side; the size matches the thumbnails beside it.
- 2026-11-30 **Offline maps' Pause and Resume keep the text button's padding and move left by it.** A narrow label is centred in the button's minimum width, so it started off the status text.
- 2026-12-01 **The licence list draws its own rows: a name wraps, the version stays at the end of the name's line only while the name fits there, and the links are Material buttons "Source code", "Website", "Sponsor", "Licence".** AboutLibraries' row cut a quarter of the names and, at 200 %, authors and links; the screen spells it "licences". Colours and paddings still come from AboutLibraries.
- 2026-12-01 **A settings row's Public or Synonym badge sits at the end of the row's title line, or under a title too long to share that line (`TitleWithBadge`); it is not the row's trailing content.** A trailing badge took its width from every line of the description below, and at 200 % font left two or three words a line ("Pinakes / (development)").
- 2026-12-01 **On the Account and Bookmarks pages a place's or collection's name wraps to 2 lines and a place's summary to 3 (`ROW_LINES`, `SUMMARY_LINES`), not 1.** At 200 % font one line cut "OpenStreetMap relation 1682248" to "OpenStreetMap relation…" and "Supermarket · Bahnhofbrü…", so two such places read the same; Google Maps' saved lists wrap a name to 2 lines, and a summary breaks after its kind at 200 %, which put the street on the cut line at 2.

## Dark theme

- 2026-11-27 **In dark, the map's floating controls and the place card use `surfaceContainerHigh`, its notices `surfaceContainerHighest`.** A shadow does not show on a dark map, and the near-black container was 1.01:1 on OpenFreeMap Dark's land.
- 2026-11-27 **In dark, the map's floating containers draw a 1 dp `outlineVariant` edge; the area picker's bar takes the search bar's container.** The default dark styles' lands differ, so a tone matched to one fades on the other, and the full outline role would frame every control in a bright line.
- 2026-11-27 **The wide screen's search and place panels take the same edge in dark; the phone sheets have none.** The panels float over the map like the search bar, while the sheets are anchored to the screen's bottom, as Google Maps' dark sheets.
