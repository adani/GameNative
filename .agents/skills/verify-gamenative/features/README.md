# GameNative verification map

This directory is the maintained source for verifying the user-facing behavior of GameNative (`app.gamenative`). Read this index before driving the app, then use the matching feature file as the recipe.

## Baseline preconditions

- Initialize `iq80-leveldb/upstream` and `snappy-java/upstream`, then build the default `legacyDebug` APK with `control-gamenative build`. The `modernDebug`, `legacyXrDebug`, and `modernXrDebug` variants are unmaintained in this fork and are built only when checking a shared-module break.
- Set `GAMENATIVE_VERIFY_RUN_ID=<unique-id>` so scratch state (`/tmp/gamenative-verify-$GAMENATIVE_VERIFY_RUN_ID`) and evidence (`/tmp/gamenative-verify-evidence/$GAMENATIVE_VERIFY_RUN_ID`) are isolated per run.
- Target one explicit Android device or emulator via `--device <serial>` (or `GAMENATIVE_VERIFY_DEVICE`). Never drive a shared device with another active run.
- Put `.agents/skills/verify-gamenative/scripts/control-gamenative` on `PATH` (or invoke it by relative path).
- Run `control-gamenative doctor --device <serial> --require-device` and confirm the expected commit, debug APK, device serial, and `doctor_status: OK`.
- Launch from a clean app state (`control-gamenative launch --device <serial>`), which clears `app.gamenative` data, grants `POST_NOTIFICATIONS` on API 33+, and waits until `Skip login` or the library toolbar is interactive.

## Driving conventions

- Start every recipe from the clean baseline state unless its preconditions say otherwise.
- Prefer accessible text and `contentDesc` labels (`control-gamenative tap --label "..."`) over raw coordinates.
- Treat every command as literal. Keep quoted labels and flags unchanged.
- Wait for the expected UI element in `control-gamenative layout` rather than relying on blind sleeps when screens transition or network replies arrive.
- For AI Help end-to-end recipes that exercise HTTP transport, run the repo's local mock server via `control-gamenative mock-server start` (`tools/ai-agent-mock-server/server.py`) rather than external production endpoints.
- Always run `control-gamenative cleanup` at the end of a run (and after failed attempts). Cleanup removes scratch state and stops only tracked processes/emulators; it never deletes evidence.

## Proof and skip reporting

- Capture the user action and the resulting state, not only the final screen.
- UI proof includes a PNG screenshot (`*.png`), normalized UI accessibility tree (`*.layout.json`), resumed activity/package metadata (`*.activity.txt`), and app logcat tail (`*.logcat.txt`) produced by `control-gamenative evidence`.
- Persistence proof includes a second user-facing read after leaving and returning (or restarting with `--no-clear`) plus debug-build device file checks (`run-as app.gamenative ls files/datastore` and `files/ai_help/conversations`).
- Local AI mock-server proof includes the captured `*.mock-server.log` showing the actual `/v1/health` and `/v1/handoff` requests.
- Record the feature ID and entry point used with every artifact.
- Report any unreachable path with the attempted command and the unmet precondition (for example, no connected Android device, no `/dev/kvm`, or no installed PC game for in-game/per-game container tests).
- Never report a skipped entry point as verified through a different path.

## Feature entry contract

Each feature file starts with an H1 title and one paragraph describing the user-visible behavior. It then uses exactly four H2 sections in this order.

1. `Sub-features` lists short IDs with one line for each behavior.
2. `How to get to it (user POV)` lists every user entry point.
3. `Driving it with control-gamenative` starts with `Preconditions:` and uses labeled bullets that pair each user action with an exact command and observable result.
4. `Gotchas` lists traps that can waste or invalidate a verification run.

Keep implementation details out of the map. Name only user paths, stable handles, required state, commands, and observable proof.

## Features

- [App launch and navigation shell](./app-launch-navigation.md) covers cold launch, `Skip login` offline entry, `System` drawer navigation (`Settings`, `AI Help`, `Downloads & Storage`, `Themes`), and back navigation.
- [Library search, tabs, and options](./library-search-filters.md) covers library tabs, live search with clear/close, and the `Options` drawer (`Sort By`, `App Type`, `App Status`, `Layout`).
- [Settings and BYO AI Help Server](./settings-ai-server.md) covers opening `Settings`, configuring a BYO AI server URL or built-in mock agent, URL validation, `/v1/health` connection testing, clearing local AI chats, and persistence across reopen.
- [Local AI Help chat](./ai-help-chat.md) covers the unconfigured setup prompt, starting a new chat, sending messages to the local BYO mock server, verifying AI responses and action cards, deleting conversations, and local conversation persistence.
- [Container configuration](./container-config.md) covers opening `Default Container Config` from `Settings` (and `Edit container` on an installed game), switching across the 9 configuration tabs, dirty-state `Save *` / `Unsaved Changes` guard, and saving changes.
