# App launch and navigation shell

App launch and navigation shell takes a user from cold launch through the login gate (`Skip login` for offline use) into the main library and lets them reach `Settings`, `AI Help`, `Downloads & Storage`, and `Themes` from the `System` drawer.

## Sub-features

- `launch-cold` starts `app.gamenative` from empty app data and renders the login screen.
- `launch-skip-login` enters the offline library via `Skip login` without Steam, GOG, Epic, or Amazon credentials.
- `nav-system-menu` opens and closes the `System` drawer from the library top bar.
- `nav-destinations` navigates from `System` to `Settings`, `AI Help`, `Downloads & Storage`, and back to the library.

## How to get to it (user POV)

- Tap the `GameNative` launcher icon on the home screen (or launch `app.gamenative/.MainActivityAliasDefault`).
- Choose `Skip login` at the bottom of the login screen to enter the library offline.
- Tap the `Menu` icon (`contentDesc: "Menu"`) at the top right of the library bar to open the `System` drawer.
- Inside `System`, choose `Settings`, `AI Help`, `Downloads & Storage`, or `Themes`.

## Driving it with control-gamenative

Preconditions:

- `control-gamenative doctor --device "$DEVICE" --require-device` reports `doctor_status: OK`.
- The debug APK is built (`modernDebug` or `legacyDebug`).
- `app.gamenative` starts from cleared app data (no stored Steam/GOG/Epic/Amazon credentials).

- **Cold launch.** Install, clear data, and launch GameNative. Run `control-gamenative launch --device "$DEVICE"`. The resumed activity is `app.gamenative/.MainActivity` and `control-gamenative layout --device "$DEVICE" --find "Skip login"` locates the `Skip login` button.
- **Capture login state.** Record the login screen before entering the library. Run `control-gamenative evidence --device "$DEVICE" --feature app-launch-navigation --step 01-login`. The screenshot and layout JSON show `Skip login` and the store sign-in buttons (`Epic`, `GOG`, `Amazon`).
- **Skip login.** Enter offline library mode. Run `control-gamenative tap --device "$DEVICE" --label "Skip login"`. The login screen closes and `control-gamenative layout --device "$DEVICE" --find "Menu"` finds the library top bar `Menu` button alongside `Options` and `Search`.
- **Open System menu.** Tap `Menu`. Run `control-gamenative tap --device "$DEVICE" --label "Menu"`. The `System` drawer slides in with `Settings`, `Themes`, `AI Help`, and `Downloads & Storage`.
- **Visit Settings and return.** Choose `Settings`, verify its header, and tap `Back`. Run `control-gamenative tap --device "$DEVICE" --label "Settings"`, `control-gamenative layout --device "$DEVICE" --find "Customize your experience"`, and `control-gamenative tap --device "$DEVICE" --label "Back"`. The library returns.
- **Visit Downloads & Storage and return.** Reopen `System`, choose `Downloads & Storage`, verify `Storage Manager` and `Downloads`, and press back. Run `control-gamenative tap --device "$DEVICE" --label "Menu"`, `control-gamenative tap --device "$DEVICE" --label "Downloads & Storage"`, `control-gamenative layout --device "$DEVICE" --find "Storage Manager"`, and `control-gamenative key --device "$DEVICE" KEYCODE_BACK`. The library returns.
- **Proof.** Reopen `System` and capture evidence. Run `control-gamenative tap --device "$DEVICE" --label "Menu"` and `control-gamenative evidence --device "$DEVICE" --feature app-launch-navigation --step 02-system-menu`. The screenshot and layout JSON show the `System` drawer with `Settings`, `AI Help`, and `Downloads & Storage`.

## Gotchas

- On Android 13+ (API 33+), `MainActivity` requests `POST_NOTIFICATIONS` on first launch. `control-gamenative launch` pre-grants it by default; pass `--keep-permission-prompt` only if you want to verify the permission dialog itself.
- If any store (Steam, GOG, Epic, Amazon) already has stored credentials on the device, cold launch skips `UserLoginScreen` and opens directly in the library. Always launch with cleared data (`control-gamenative launch`, without `--no-clear`) when proving `launch-cold` and `launch-skip-login`.
- While on the login screen without internet access, `Connecting to Steam...` may wait ~3 seconds before switching to a disconnected state, but `Skip login` at the bottom remains tappable immediately.
- Pressing `KEYCODE_BACK` from the library root triggers the exit confirmation (when `Warn before exiting` is enabled) or exits the app; use the on-screen `Back` / `Close options` controls to stay inside the app.
