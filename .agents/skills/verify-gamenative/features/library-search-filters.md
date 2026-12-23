# Library search, tabs, and options

Library search, tabs, and options let a user switch game source tabs, search their library by title with clear/close controls, and open the `Options` drawer to change sort order, filters, and layout mode.

## Sub-features

- `library-tabs` switches between library tabs (`All`, `Custom`, `Steam`, `GOG`, `Epic`, `Amazon`, `Favorites`, `Recommended`).
- `library-search` opens the search bar, filters on typed text, clears the query, and closes search.
- `library-options-sort` opens the `Options` drawer and switches `Sort By` options (`Installed First`, `Name (A-Z)`, `Name (Z-A)`, `Recently Played`).
- `library-options-filter` toggles `App Type` (`Game`, `Application`, `Tool`, `Demo`, `Playtest`) and `App Status` (`Installed`, `Compatible`, `Playable (30+ FPS)`) filters.
- `library-options-layout` switches the library `Layout` (`List`, `Capsule`, `Hero`, `Carousel`, `Shelf`) and retains the choice across reopening `Options`.

## How to get to it (user POV)

- Tap any tab in the library top bar (`All`, `Steam`, `GOG`, `Epic`, `Amazon`, `Custom`, or the `Favorites` / `Recommended` icons).
- Tap the `Search` icon (`contentDesc: "Search"`) in the library top bar.
- Tap the `Options` icon (`contentDesc: "Options"`) on the left side of the library top bar.

## Driving it with control-gamenative

Preconditions:

- GameNative is running in the library after `Skip login` (or signed in).
- No modal dialog or drawer is currently open.

- **Switch library tab.** Select the `Custom` tab and confirm it is visible in the active tab strip. Run `control-gamenative tap --device "$DEVICE" --label "Custom"` and `control-gamenative layout --device "$DEVICE" --find "Custom"`. Then return to `All` with `control-gamenative tap --device "$DEVICE" --label "All"`.
- **Open search and enter query.** Tap `Search` and type `portal`. Run `control-gamenative tap --device "$DEVICE" --label "Search"`, `control-gamenative layout --device "$DEVICE" --find "Search your games…"`, and `control-gamenative type --device "$DEVICE" --text "portal"`. The search bar displays `portal` and a results count (`0 results` on an empty offline library, or matching count when games exist) plus the `Clear search` icon (`contentDesc: "Clear search"`).
- **Capture search state.** Record the active search state. Run `control-gamenative evidence --device "$DEVICE" --feature library-search-filters --step 01-search-active`. Both screenshot and layout JSON show `portal` and the `Clear search` button.
- **Clear and close search.** Clear the query and close the bar. Run `control-gamenative tap --device "$DEVICE" --label "Clear search"` and `control-gamenative tap --device "$DEVICE" --label "Close search"`. The search bar collapses and the top bar `Search` icon returns.
- **Open Options drawer.** Tap `Options`. Run `control-gamenative tap --device "$DEVICE" --label "Options"`. The `Options` drawer opens showing `Sort By`, `Installed First`, `Name (A-Z)`, and `Close options`.
- **Change sort and layout.** Select `Name (A-Z)`, scroll the drawer down to `Layout`, and select `List`. Run `control-gamenative tap --device "$DEVICE" --label "Name (A-Z)"`, scroll the left drawer downward with `control-gamenative swipe --device "$DEVICE" 240 1200 240 400 500` until `List` appears in `control-gamenative layout --device "$DEVICE" --find "List"`, then run `control-gamenative tap --device "$DEVICE" --label "List"`.
- **Confirm persistence.** Close and reopen `Options`. Run `control-gamenative tap --device "$DEVICE" --label "Close options"`, `control-gamenative tap --device "$DEVICE" --label "Options"`, and capture proof with `control-gamenative evidence --device "$DEVICE" --feature library-search-filters --step 02-options-persisted`. The reopened drawer retains `Name (A-Z)` selected and `files/datastore/PluviaPreferences.preferences_pb` exists in `02-options-persisted.app-files.txt`.

## Gotchas

- `Recommended` and `Favorites` tabs render icons without visible text labels; match them by `contentDesc` (`"Recommended"` / `"Favorites"`).
- On narrow screens, the tab strip scrolls horizontally; tabs such as `Custom`, `EA`, or `Ubisoft` may be off-screen until scrolled horizontally or reached with `KEYCODE_BUTTON_R1`.
- An offline library with no imported custom games has `0` titles, so search returns `0 results` and `Steam Collections` / `Curated Lists` sections are hidden in `Options`. Do not report non-empty title matching as verified unless at least one game is seeded or signed in.
- In `Options`, the `Layout` section sits below `Sort By`, `App Type`, and `App Status`; scroll slowly inside the left drawer panel (`x` within the left ~300dp panel) rather than the dimmed scrim on the right, which dismisses the drawer.
