# GameNative BYO AI Agent Mock Server

Zero-dependency Python 3 development mock server implementing the [BYO Cloud AI Agent v1 API](../../docs/AI_AGENT_API.md).

## Quickstart

```bash
python3 tools/ai-agent-mock-server/server.py --host 0.0.0.0 --port 8787
```

Then configure GameNative on Android under **Settings → AI Help Server**:

- **Android Emulator**: `http://10.0.2.2:8787`
- **Physical Device (USB)**:
  ```bash
  adb reverse tcp:8787 tcp:8787
  ```
  and set Base URL to `http://127.0.0.1:8787`
- **Physical Device (LAN Wi-Fi)**: `http://<computer-ip>:8787`
- **Debug sysprop override**:
  ```bash
  adb shell setprop debug.gamenative.ai_server_url http://127.0.0.1:8787
  ```

## CLI Flags

| Flag | Default | Description |
|---|---|---|
| `--host` | `127.0.0.1` | Bind host (`0.0.0.0` to allow LAN/emulator connections) |
| `--port` | `8787` | Listening port |
| `--mode` | `async` | `async` (`202` + job polling) or `sync` (`200` immediate reply) |
| `--delay` | `1.5` | Seconds per async stage (`queued` → `analysing` → optional `building`) |
| `--api-key` | *(none)* | Require `Authorization: Bearer <api-key>` on every endpoint |
| `--scenario` | `auto` | `auto`, `suggestion`, `files_request`, `patch`, `component`, or `error` |

## Auto Mode Triggers

In `--scenario auto`, the mock agent reacts to the handoff type and keywords:

- **Initial report / logs** → Markdown analysis + downloadable `mock_analysis.txt` attachment + `suggestion` card (`DXVK_HUD=fps`).
- **`files` or `list`** → `files_request` card (folder listing of `.` plus optional `crash.log`).
- **`patch` or `registry`** → Safe `regmerge` patch card under `HKCU\Software\GameNativeMock`.
- **`component`** → Mock Turnip `.zip` artifact served from `/v1/artifacts/` with matching SHA-256 checksum.
- **`error` or `fail`** → Simulated retryable job failure.
- **Ask for a custom fix (`fix_request`)** → Goes through `building` stage and returns a mock `regmerge` fix card.

## Running Tests

```bash
python3 -m unittest discover -s tools/ai-agent-mock-server -v
```
