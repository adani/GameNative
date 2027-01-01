# Settings and BYO AI Help Server

Settings and BYO AI Help Server let a user configure a custom cloud AI agent base URL (or enable the built-in offline mock agent), validate invalid URLs, test `/v1/health` connectivity, clear locally stored AI chats, and persist the configuration across screen transitions and restarts.

## Sub-features

- `settings-open` opens `Settings` from `System` and renders the `AI Help Server` section.
- `ai-server-invalid-url` rejects malformed URLs (missing scheme or containing query/fragment) without saving.
- `ai-server-byo-url-test` configures a BYO server URL (or emulator preset `http://10.0.2.2:8787` on debug builds), taps `Save` to verify `GET /v1/health`, saves when healthy, and offers `Save anyway` if verification fails.
- `ai-server-mock-toggle` toggles `Built-in mock agent` on or off on debug builds from either the Settings row or the configuration dialog (hidden on release builds).
- `ai-server-persist` preserves the saved base URL and mock setting after leaving `Settings` and across app restart.
- `ai-server-clear-chats` opens the confirmation dialog for `Clear local AI conversations` and removes local chat files on confirm.

## How to get to it (user POV)

- From the library, tap `Menu` (`contentDesc: "Menu"`), choose `Settings`, and scroll to the `AI Help Server` section.
- Inside `AI Help Server`, tap `Server base URL` or `API key (optional)` to open the `Configure AI Help Server` dialog.
- Alternatively, from `AI Help` (`SupportScreen`), tap `Configure AI Server` (when unconfigured) or the top-right `AI Help Server` gear icon (`contentDesc: "AI Help Server"`).

## Driving it with control-gamenative

Preconditions:

- GameNative is running in the library after `Skip login`.
- Start the local mock server on the host: `control-gamenative mock-server start --port 8787 --mode sync --scenario auto` (add `--reverse-device "$DEVICE"` for a USB physical device, then use `http://127.0.0.1:8787`; on an Android Emulator, use `http://10.0.2.2:8787`).

- **Open Settings and scroll to AI Help Server.** Open `System` -> `Settings`, then scroll until `AI Help Server` and `Server base URL` are visible. Run `control-gamenative tap --device "$DEVICE" --label "Menu"`, `control-gamenative tap --device "$DEVICE" --label "Settings"`, and scroll with `control-gamenative swipe --device "$DEVICE" 540 1500 540 600 500` until `control-gamenative layout --device "$DEVICE" --find "Server base URL"` succeeds.
- **Open Configure AI Help Server dialog.** Tap `Server base URL`. Run `control-gamenative tap --device "$DEVICE" --label "Server base URL"`. On debug builds, a dialog titled `Configure AI Help Server` appears with `Built-in mock agent`, `Server base URL`, `Use emulator URL (10.0.2.2:8787)`, `API key (optional)`, `Cancel`, and `Save` (on release builds, `Built-in mock agent` and `Use emulator URL (10.0.2.2:8787)` are omitted).
- **Verify invalid URL rejection.** Focus the `Server base URL` input, type `ftp://bad?x=1`, and tap `Save`. Run `control-gamenative tap --device "$DEVICE" --label "Server base URL"`, `control-gamenative type --device "$DEVICE" --text "ftp://bad?x=1"`, and `control-gamenative tap --device "$DEVICE" --label "Save"`. The dialog stays open and shows `Enter a valid http:// or https:// base URL without query or fragment.`
- **Apply emulator preset and verify on Save.** On an Android Emulator, tap `Use emulator URL (10.0.2.2:8787)` (on a USB device with `adb reverse`, clear the field and type `http://127.0.0.1:8787`), then tap `Save`. Run `control-gamenative tap --device "$DEVICE" --label "Use emulator URL (10.0.2.2:8787)"` and `control-gamenative tap --device "$DEVICE" --label "Save"`. The dialog verifies `GET /v1/health HTTP/1.1" 200` on the mock server, saves, and closes (if `/v1/health` fails, `Connection failed:` and `Save anyway` appear instead).
- **Capture persistence and health-check proof.** Leave `Settings` via `Back`, reopen `Settings` -> `AI Help Server`, and capture proof with `control-gamenative evidence --device "$DEVICE" --feature settings-ai-server --step 01-persisted`. The subtitle under `Server base URL` displays `http://10.0.2.2:8787` (or `http://127.0.0.1:8787`), `01-persisted.mock-server.log` records `GET /v1/health HTTP/1.1" 200`, and `01-persisted.app-files.txt` lists `PluviaPreferences.preferences_pb`.

## Gotchas

- Enabling `Built-in mock agent` disables the `Server base URL` and `API key (optional)` text fields and hides `Use emulator URL (10.0.2.2:8787)` inside the dialog. Turn off `Built-in mock agent` before testing HTTP URL validation or live `/v1/health` requests.
- `adb shell setprop debug.gamenative.ai_server_url <url>` acts as a fallback only when no URL is saved in `Settings`; once you save a URL in the dialog, `PrefManager.aiServerBaseUrl` takes precedence over the sysprop.
- On physical USB devices, `10.0.2.2` is unreachable; pass `--reverse-device "$DEVICE"` to `control-gamenative mock-server start` and enter `http://127.0.0.1:8787`.
- When editing an existing value inside `Server base URL`, select/delete prior characters (`KEYCODE_MOVE_END` + `KEYCODE_DEL`) before typing a new URL, because `adb shell input text` appends at the cursor.
