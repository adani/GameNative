---
name: verify-gamenative
description: "Verify the GameNative Android app (`app.gamenative`) and its local BYO AI Help mock server end to end — build a debug APK, run read-only environment/device doctor checks, launch and drive real Jetpack Compose screens via `android` CLI and `adb`, capture screenshots/layout/logcat/on-device state evidence, and clean up safely without deleting proof artifacts."
---

# Verify GameNative

GameNative is a Jetpack Compose Android app (`app.gamenative`) that runs Steam, Epic, GOG, Amazon, EA, Ubisoft, and custom PC games on Android via Wine/Proton/Box64/FEXCore, paired with a local BYO AI Help client (`tools/ai-agent-mock-server/server.py` implements the v1 BYO cloud agent protocol locally for development and verification).

Primary user surface: Android UI (`app.gamenative/.MainActivity`, launcher alias `app.gamenative/.MainActivityAliasDefault`). Secondary local verification surface: the Python BYO AI agent mock server (`tools/ai-agent-mock-server/server.py`) and Gradle JVM/Robolectric unit tests.

Use the helper script `.agents/skills/verify-gamenative/scripts/control-gamenative` and the feature map in [`features/README.md`](./features/README.md) for all verification runs.

## Launch

1. Initialize the two submodules required by Gradle (if not already checked out):
   ```bash
   git submodule update --init --recursive iq80-leveldb/upstream snappy-java/upstream
   ```
2. Set a unique run ID so scratch state and evidence stay isolated:
   ```bash
   export GAMENATIVE_VERIFY_RUN_ID="run-$(date +%Y%m%d-%H%M%S)"
   ```
3. Build the default `legacyDebug` APK (pass `--variant modern|legacyXr|modernXr` only when checking a shared-module break in an unmaintained flavor):
   ```bash
   .agents/skills/verify-gamenative/scripts/control-gamenative build
   ```
   - `secrets-gradle-plugin` requires a root `local.properties` file. If `local.properties` does not exist, `control-gamenative build` creates a minimal verification-scaffolding `local.properties` (`sdk.dir`, dummy `POSTHOG_API_KEY`, `POSTHOG_HOST`), records a marker in `/tmp/gamenative-verify-$GAMENATIVE_VERIFY_RUN_ID/`, and `cleanup` deletes it.
   - Google's Maven Central mirror (`https://maven-central.storage-download.googleapis.com/maven2`) is configured ahead of `mavenCentral()` in `settings.gradle.kts` and defaulted for Robolectric in `app/build.gradle.kts`. `--google-maven-mirror` remains accepted as a no-op.
   - On a cold cloud VM with a 10-minute command timeout, warm the build in separate bounded calls via `./tools/gradle-legacy.sh prepare`, `compile`, `native`, and `apk` before running `control-gamenative launch`. Both `tools/gradle-legacy.sh` and `control-gamenative build` automatically raise `kotlin.daemon.jvmargs=-Xmx6g` on Java 21+ hosts with at least 12 GB RAM.
   - Output APK path is `app/build/outputs/apk/legacy/debug/app-legacy-debug.apk` by default.
4. Install, clear app data, grant `POST_NOTIFICATIONS` on API 33+, launch, and wait for the Compose UI to become interactive:
   ```bash
   export DEVICE="<adb-serial>"   # required if >1 device/emulator is connected
   .agents/skills/verify-gamenative/scripts/control-gamenative launch --device "$DEVICE"
   ```
   - To boot a local AVD as part of launch (requires `/dev/kvm` on Linux): pass `--avd <avd-name>` without `--device`. `launch` records the started emulator serial/PID so `cleanup` stops only that emulator.
   - Ready criteria: `dumpsys activity activities` reports `app.gamenative/.MainActivity` resumed AND the UI tree contains `"Skip login"` (fresh launch) or `"Options"` / `"Menu"` (returning session).
   - **Isolation:** Two runs must never share the same Android device/emulator serial because `app.gamenative` has a single on-device DataStore (`files/datastore/PluviaPreferences.preferences_pb`) and local AI Help directory (`files/ai_help/conversations/`). `control-gamenative` refuses to guess when multiple devices are connected without `--device <serial>`.
   - **ABI note.** The default `legacy` flavor packages `arm64-v8a` and `armeabi-v7a`. The unmaintained `modern` flavor packages `arm64-v8a` only. Use an ARM64 physical device, an ARM64 emulator, or an x86_64 Google APIs or Play Store emulator image with ARM translation (API 30+).
5. Optional — for AI Help BYO server verification, start the repo's local mock server:
   ```bash
   # Android Emulator connects via http://10.0.2.2:8787
   .agents/skills/verify-gamenative/scripts/control-gamenative mock-server start --port 8787 --mode sync --scenario auto

   # Physical USB device: forward port and connect via http://127.0.0.1:8787
   .agents/skills/verify-gamenative/scripts/control-gamenative mock-server start --port 8787 --mode sync --scenario auto --reverse-device "$DEVICE"
   ```

## Doctor

Run the read-only health check first and whenever a step looks off:

```bash
.agents/skills/verify-gamenative/scripts/control-gamenative doctor
# Or require an online device/emulator:
.agents/skills/verify-gamenative/scripts/control-gamenative doctor --device "$DEVICE" --require-device
```

`doctor` checks and prints without mutating state:
- Git HEAD commit and branch
- Required submodules (`iq80-leveldb/upstream`, `snappy-java/upstream`)
- Java, `ANDROID_HOME`, NDK `27.3.13750724`, CMake `3.22.1`, `android` CLI, `adb`, `aapt2`, `/dev/kvm`
- `local.properties` presence
- Built debug APK path, size, `aapt2 dump badging` package/version/launchable-activity/debuggable flag
- Tracked local mock server PID and `GET /v1/health` response (if started by this run)
- Connected `adb` devices, target device model/API/ABI, whether `app.gamenative` is installed, foreground resumed activity, and `debug.gamenative.ai_server_url` sysprop

## Drive

Read [`features/README.md`](./features/README.md) and follow the matching feature file in `features/`. Prefer stable accessibility labels (`text` and `contentDesc`) over coordinates:

- Inspect layout tree (uses `android layout --flat` when `android` CLI is installed, falling back to `adb exec-out uiautomator dump`):
  ```bash
  .agents/skills/verify-gamenative/scripts/control-gamenative layout --device "$DEVICE"
  .agents/skills/verify-gamenative/scripts/control-gamenative layout --device "$DEVICE" --find "Skip login"
  ```
- Tap by accessible text or `contentDesc` (real GameNative handles include `"Skip login"`, `"Menu"`, `"Options"`, `"Search"`, `"Add Game"`, `"Settings"`, `"AI Help"`, `"Downloads & Storage"`, `"Back"`, `"Close options"`, `"Server base URL"`, `"Configure AI Server"`, `"New chat"`, `"Send"`, `"Modify Default Config"`, `"Save"`, `"Save *"`, `"Cancel"`):
  ```bash
  .agents/skills/verify-gamenative/scripts/control-gamenative tap --device "$DEVICE" --label "Skip login"
  ```
- Type into a focused text field (spaces encoded as `%s`, metacharacters escaped):
  ```bash
  .agents/skills/verify-gamenative/scripts/control-gamenative type --device "$DEVICE" --text "Smoke Test Game"
  ```
- Send key events or scroll slowly:
  ```bash
  .agents/skills/verify-gamenative/scripts/control-gamenative key --device "$DEVICE" KEYCODE_BACK
  .agents/skills/verify-gamenative/scripts/control-gamenative swipe --device "$DEVICE" 540 1500 540 600 500
  ```
- Visual fallback when an animation or WebView blocks accessibility dumps (requires `android` CLI):
  ```bash
  .agents/skills/verify-gamenative/scripts/control-gamenative screenshot --device "$DEVICE" --annotate --out /tmp/annotated.png
  ```

## Evidence

Evidence is written under `GAMENATIVE_VERIFY_EVIDENCE_DIR` (default: `/tmp/gamenative-verify-evidence/$GAMENATIVE_VERIFY_RUN_ID/<feature-id>/`).

Capture device proof at both the action state and resulting state:

```bash
.agents/skills/verify-gamenative/scripts/control-gamenative evidence \
  --device "$DEVICE" \
  --feature settings-ai-server \
  --step 01-connected-dialog
```

Each device evidence capture saves:
- `<step>.png` — PNG screenshot (`android screen capture` or `adb screencap`)
- `<step>.layout.json` — normalized UI accessibility tree
- `<step>.activity.txt` — resumed activity and installed `app.gamenative` package version metadata
- `<step>.logcat.txt` — recent `app.gamenative` PID logcat tail
- `<step>.app-files.txt` — debug `run-as app.gamenative` listing of `files/datastore` and `files/ai_help/conversations`
- `<step>.mock-server.log` — copy of the tracked local mock server HTTP access log (when running)
- `<step>.meta.txt` — UTC timestamp, run ID, feature ID, step name, and git SHA

For host-only verification (APK build/badging + mock server + doctor when no Android device/KVM is available):

```bash
.agents/skills/verify-gamenative/scripts/control-gamenative evidence \
  --host-only \
  --feature host-build-and-mock \
  --step 01-verified
```

Proof standards:
- Drive real user paths (UI taps/typing, real HTTP requests to `tools/ai-agent-mock-server/server.py`); never claim UI verification from internal setters or unit tests alone.
- Capture both the action/intermediate screen and the resulting state after leaving and returning (or restarting with `--no-clear`) to prove persistence.
- Confirm side effects alongside visible UI: `PluviaPreferences.preferences_pb`, `files/ai_help/conversations/*.json`, and mock server HTTP logs (`GET /v1/health`, `POST /v1/handoff`).
- Never mark a skipped or blocked entry point (for example, per-game flows requiring an installed PC game, or device UI steps on a non-KVM host) as verified.

## Cleanup

Always run cleanup at the end of a verification run and after failed iterations:

```bash
.agents/skills/verify-gamenative/scripts/control-gamenative cleanup
```

`cleanup` tracks only resources recorded under `/tmp/gamenative-verify-$GAMENATIVE_VERIFY_RUN_ID/`:
- Kills the exact PID of `mock-server` started by this run (never blanket-kills `python3` or `emulator`).
- Removes only `adb reverse` rules recorded by this run.
- Clears `debug.gamenative.ai_server_url` if set by this run.
- Force-stops and clears `app.gamenative` on the tracked device (pass `--keep-app-data` to retain data).
- Stops only an emulator serial/AVD started by this run.
- Deletes `local.properties` only if `control-gamenative build` scaffolded it during this run.
- Removes `/tmp/gamenative-verify-$GAMENATIVE_VERIFY_RUN_ID/`.
- **Never deletes `GAMENATIVE_VERIFY_EVIDENCE_DIR`**, printing the surviving evidence directory path at exit.

## Helpers

- [`.agents/skills/verify-gamenative/scripts/control-gamenative`](./scripts/control-gamenative) is the main verification script. The `--variant` flag defaults to `legacy`. Pass `modern`, `legacyXr`, or `modernXr` only when checking a shared-module break in an unmaintained flavor.
  - `control-gamenative doctor [--device <serial>] [--variant legacy|modern|legacyXr|modernXr] [--apk <path>] [--require-device]`
  - `control-gamenative build [--variant legacy|modern|legacyXr|modernXr] [--google-maven-mirror] [-- <gradle-args>]`
  - `control-gamenative launch [--device <serial>] [--avd <name>] [--variant legacy|modern|legacyXr|modernXr] [--apk <path>] [--no-clear] [--keep-permission-prompt]`
  - `control-gamenative mock-server start|status|stop [--port 8787] [--mode sync|async] [--scenario auto|suggestion|files_request|patch|component|error] [--api-key <key>] [--reverse-device <serial>]`
  - `control-gamenative layout [--device <serial>] [--out <path>] [--find <label>] [--index <n>] [--coords]`
  - `control-gamenative tap [--device <serial>] (--label <text_or_desc> [--index <n>] | --coords <x> <y>)`
  - `control-gamenative type [--device <serial>] --text <value> [--submit]`
  - `control-gamenative key [--device <serial>] <KEYCODE>`
  - `control-gamenative swipe [--device <serial>] <x1> <y1> <x2> <y2> [duration_ms]`
  - `control-gamenative screenshot [--device <serial>] --out <path> [--annotate]`
  - `control-gamenative evidence [--device <serial>] --feature <id> --step <name> [--host-only] [--variant legacy|modern|legacyXr|modernXr]`
  - `control-gamenative cleanup [--device <serial>] [--keep-app-data]`
- [`.agents/skills/verify-gamenative/scripts/layout-query.py`](./scripts/layout-query.py) — Executable normalizer and label resolver used by `control-gamenative layout` and `tap`; accepts either `android layout` JSON or `uiautomator dump` XML on stdin or `--input <file>` and returns normalized JSON or `<x> <y>` coordinates for `--find <query> --coords`.

## Verification status on creation host

> [!IMPORTANT]
> This skill was generated and partially proven on a headless Linux cloud VM **without `/dev/kvm` and without a connected physical Android device**.
>
> - **Proven end to end on the creation host.** The initial proof ran before the default switched to `legacy` and used `control-gamenative build --variant modern --google-maven-mirror` (real APK assembly and `aapt2 dump badging` verification of `app.gamenative`, `MainActivityAliasDefault`, `application-debuggable`, and `arm64-v8a`), submodule checks, `control-gamenative doctor`, `control-gamenative mock-server start|status|stop` with live HTTP `/v1/health` and `/v1/handoff` checks, `layout-query.py` JSON and XML parsing, `control-gamenative evidence --host-only`, and `control-gamenative cleanup` (verified scratch state and scaffolded `local.properties` removal while evidence survived). The `legacy` flavor is now the default and has not been re-run on the creation host.
> - **Unverified until run on a KVM-capable host or physical Android device.** `control-gamenative launch` (emulator boot, `android install`, `am start`, `pm clear`, and `POST_NOTIFICATIONS` grant), live on-device `layout`, `tap`, `type`, and `screenshot` drives across the 5 feature recipes in `features/`, and `run-as app.gamenative` on-device file inspection.

Keep the feature map honest as GameNative changes by running `/maintain-verification-skill`.
