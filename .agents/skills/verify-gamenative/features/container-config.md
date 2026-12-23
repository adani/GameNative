# Container configuration

Container configuration lets a user inspect and modify Wine/Proton, graphics driver, DX wrapper, emulation, controller, environment, drive, and advanced settings either as the global `Default Container Config` or per-game via `Edit container`, with dirty-state tracking and an unsaved-changes discard guard.

## Sub-features

- `container-open-default` opens `Default Container Config` from `Settings` -> `Emulation` -> `Modify Default Config` without requiring an installed game.
- `container-tabs` navigates across the 9 configuration tabs (`General`, `Graphics`, `Emulation`, `Controller`, `Wine`, `Win Components`, `Environment`, `Drives`, `Advanced`).
- `container-dirty-discard` marks edits with `Save *`, shows `Unsaved Changes` when cancelling with edits, and discards edits when confirmed.
- `container-save-persist` saves edited settings and displays the updated value when reopening `Default Container Config`.
- `container-open-per-game` opens `Configure Container` for a specific installed game via `GameOptionsPanel` -> `Edit container`.

## How to get to it (user POV)

- From the library, tap `Menu` (`contentDesc: "Menu"`), choose `Settings`, find the `Emulation` section, and tap `Modify Default Config`.
- From an installed game in the library, open the game options panel (`Game Options`) and choose `Edit container` under `Container`.

## Driving it with control-gamenative

Preconditions:

- GameNative is running in the library after `Skip login`.
- For `container-open-per-game` only: at least one game is present in the library (skip and report as unmet precondition on an empty offline library).

- **Open Default Container Config.** Navigate to `Settings` -> `Emulation` -> `Modify Default Config`. Run `control-gamenative tap --device "$DEVICE" --label "Menu"`, `control-gamenative tap --device "$DEVICE" --label "Settings"`, and `control-gamenative tap --device "$DEVICE" --label "Modify Default Config"`. The full-screen dialog opens with title `Default Container Config`, tabs starting at `General`, and `Save` / `Cancel` controls.
- **Capture initial tabs.** Record the opened dialog. Run `control-gamenative evidence --device "$DEVICE" --feature container-config --step 01-general-tab`. The screenshot and layout JSON confirm `Default Container Config`, `General`, `Graphics`, and `Save` (without `*`).
- **Switch configuration tabs.** Switch to `Graphics`, `Emulation`, and `Environment` tabs. Run `control-gamenative tap --device "$DEVICE" --label "Graphics"`, verify graphics driver controls appear in `control-gamenative layout --device "$DEVICE"`, then run `control-gamenative tap --device "$DEVICE" --label "Emulation"` and verify Box64/FEXCore controls appear.
- **Trigger dirty state and test Unsaved Changes guard.** Toggle any switch or change a dropdown value (for example, on `General` or `Graphics`), verify the save button text updates to `Save *` via `control-gamenative layout --device "$DEVICE" --find "Save *"`, then tap `Cancel` with `control-gamenative tap --device "$DEVICE" --label "Cancel"`. The `Unsaved Changes` dialog appears asking `Are you sure you'd like to discard your changes?`.
- **Save and confirm persistence.** Dismiss `Unsaved Changes` (stay in dialog), tap `Save *`, and reopen `Modify Default Config`. Run `control-gamenative tap --device "$DEVICE" --label "Save *"`, then `control-gamenative tap --device "$DEVICE" --label "Modify Default Config"`, and capture proof with `control-gamenative evidence --device "$DEVICE" --feature container-config --step 02-reopened`. The saved value persists when reopened, `Save` has no `*`, and `02-reopened.app-files.txt` shows `PluviaPreferences.preferences_pb`.

## Gotchas

- `Modify Default Config` edits the default template for newly created containers and does not retroactively overwrite containers of already-installed games; use `Edit container` on a specific game to test per-game container overrides.
- On compact portrait screens, the 9 tab labels scroll horizontally; tabs such as `Environment`, `Drives`, and `Advanced` require swiping the tab strip horizontally before tapping.
- The `Save` button changes its exact text from `Save` to `Save *` as soon as any field differs from `initialConfig`; query `"Save *"` after modifying a setting.
- Opening `Default Container Config` triggers manifest/driver option resolution; wait briefly for `layout` to populate dropdown entries rather than tapping immediately during dialog animation.
