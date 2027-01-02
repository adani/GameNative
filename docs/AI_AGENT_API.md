# GameNative BYO Cloud AI Agent API (v1)

This document specifies the HTTP API between GameNative's **local-first AI Help** interface on Android and a user-hosted ("bring your own") server that runs or relays to a cloud AI agent.

There are **no user accounts, registration flows, subscriptions, paywalls, or Play Integrity requirements** in this interface. The user simply configures their server's Base URL (and an optional Bearer API key) inside **Settings → AI Help Server**.

---

## Architecture

```text
┌────────────────────────────────────────────────────────────────┐
│                     Android APK (Local-First)                  │
│                                                                │
│  ┌──────────────────┐   ┌──────────────────┐   ┌────────────┐ │
│  │ AI Help UI       │   │ LocalSupport     │   │ Local      │ │
│  │ (SupportScreen,  │◄─►│ Repository &     │◄─►│ Game Tools │ │
│  │  Chat, Dialogs)  │   │ LocalSupportStore│   │ (Patches,  │ │
│  └──────────────────┘   │ (filesDir JSON)  │   │  Comps,    │ │
│                         └────────┬─────────┘   │  Listings) │ │
│                                  │             └────────────┘ │
│                    ┌─────────────▼─────────────┐              │
│                    │     AiAgentTransport      │              │
│                    │  • HttpAiAgentTransport   │              │
│                    │  • LocalMockAiAgent...    │              │
│                    └─────────────┬─────────────┘              │
└──────────────────────────────────┼─────────────────────────────┘
                                   │ HTTP(S) /v1/*
                                   ▼
                     ┌───────────────────────────┐
                     │     BYO Server (yours)    │
                     │   • Queue / Async jobs    │
                     │   • Artifact & blob store │
                     │   • Card validation       │
                     └─────────────┬─────────────┘
                                   │ AgentBackend interface
                                   ▼
          ┌──────────────┬─────────┴────┬──────────────┬──────────────┐
          │ Claude Code  │ Codex CLI    │ OpenCode     │ Antigravity  │ …any CLI / API
          │ adapter      │ adapter      │ adapter      │ adapter      │
          └──────────────┴──────────────┴──────────────┴──────────────┘
```

The agent behind the server is **pluggable**. The server owns the HTTP contract, the job queue, storage and card validation. The actual analysis is done by a swappable `AgentBackend` (Claude Code, Codex, OpenCode, Antigravity, or anything else). See `docs/AGENT_BACKENDS.md` in the `gamenative-agent-server` repository.

All conversation history, message IDs, progress state, and retry context are persisted locally on the device under `filesDir/ai_help/conversations/<id>.json`. The server may be stateless or stateful as desired — each `/v1/handoff` request includes recent conversation history, game info, device info, and any report metadata.

---

## Primary Workflow: Fix & Optimize Game Config

The server's main job is **fixing and optimizing a game's container config** (Wine/Proton, Box64/FEXCore, graphics driver, DXVK/VKD3D, env vars, Windows components). Every other capability (files, patches, components) supports that loop.

`report.intent` tells the agent what the user wants:

| `intent` | Meaning | Typical `goals` |
|---|---|---|
| `fix` | The game is broken (won't start, crashes, black screen, missing audio, controller problems, and so on). | `stability` |
| `optimize` | The game works, but the user wants it to run better. | `performance`, `frame_pacing`, `battery`, `thermals`, `quality` |
| `diagnose` | Explain what is happening without changing anything yet. | — |

If `intent` is missing, the agent works it out from `issueText`.

### Call sequence

```mermaid
sequenceDiagram
    participant APK
    participant Server
    participant Agent as AgentBackend
    APK->>Server: GET /v1/health (Test connection)
    APK->>Server: POST /v1/handoff turn_type=report (context + configs + logs)
    Server-->>APK: 202 {job_id, poll_after_ms}
    Server->>Agent: run(job workspace)
    loop until completed / failed
        APK->>Server: GET /v1/jobs/{job_id}
    end
    Agent-->>Server: reply.json (validated cards)
    Server-->>APK: completed + reply (suggestion card)
    opt Agent needs more evidence
        Note over APK,Server: files_request → listing / files/begin + PUT → files_uploaded
    end
    Note over APK: User applies suggestion and plays (run.minSeconds)
    APK->>Server: POST /v1/handoff turn_type=logs (new perf/log from rerun)
    Server-->>APK: refined suggestion, or "looks good"
    APK->>Server: POST /v1/handoff turn_type=outcome (solved true/false)
    Server-->>APK: 200 {status: acknowledged}
```

### Steps

1. **`GET /v1/health`**: run once from Settings → **Test connection**.
2. **`POST /v1/handoff`, `turn_type: "report"`**: multipart with:
   - `payload`, containing `game`, `device`, `container`, `report.configs` (a full snapshot of the current container config), `report.intent`/`goals`/`issueText`.
   - Log parts chosen by the [capture policy](#capture-policy).
3. **Poll `GET /v1/jobs/{job_id}`**, only when the response was `202`. A `200` response already contains the reply.
4. **Reply with a `suggestion` card.** It holds config `changes` (each with a `why`). To verify the change, it should also set `rerun: true` and a `run` block (`minSeconds`, `instruction`, debug `env`/`winedebug`, extra `attach`).
5. **Escalate only when needed**:
   - Ask for evidence with a `files_request` card. The APK answers with a `listing` turn or a `files_uploaded` turn.
   - Replace a file or merge registry values with a `patch` card. The APK reports back with a `patch_outcome` turn.
   - Install a different driver/DXVK/Proton/etc. with a `component` card. The APK reports back with a `component_outcome` turn.
6. **Verification rerun → `turn_type: "logs"`**: the APK sends the new `perf`/`log`/`container_log` captured with the suggested config. For `optimize`, the agent compares the new `perf.json` with the previous run's (average FPS, 1% lows, frame-time variance, thermals) and then refines or confirms.
7. **`turn_type: "outcome"`**: the user taps **It worked** or **Still broken**. The server acknowledges. A server may store a `solved: true` outcome, together with the game, version, device and container, as a known-good config for future requests.

> [!TIP]
> The rule is "the smallest change that works". Prefer one `suggestion` with a few env/config changes and a verification rerun. Use a `patch` or `component` card only after config changes have been tried or ruled out by the evidence.

---

## Authentication & Common Headers

- **No registration required**: servers may run completely open on a trusted LAN / VPN / tailnet.
- **Optional Bearer API key**: if the user enters an API key in Settings, the APK sends:
  ```http
  Authorization: Bearer <api-key>
  ```
  The key is sent **only to same-origin requests** matching the configured Base URL (`scheme`, `host`, `port`). It is never sent to third-party presigned upload/download hosts.
- **Feature advertisement**: on handoff and health requests, the APK sends:
  ```http
  X-GN-Features: patches,components,fixes,registry,listing,components2
  ```
- **Error response envelope** (for `4xx` / `5xx`):
  ```json
  {
    "error": {
      "code": "invalid_request",
      "message": "Human-readable description",
      "retryable": false
    }
  }
  ```

---

## Endpoints

All paths are relative to the user-configured Base URL (trailing `/` trimmed), e.g. `https://ai.example.com` or `http://10.0.2.2:8787`.

### 1. `GET /v1/health`

Verifies connectivity and inspects server capabilities. Used by **Test Connection** in Settings.

**Response `200 OK`:**
```json
{
  "ok": true,
  "service": "gamenative-ai-agent",
  "version": "1.0.0",
  "agent": "my-cloud-agent",
  "capabilities": [
    "handoff",
    "async_jobs",
    "files_upload",
    "patches",
    "components",
    "listings",
    "registry"
  ]
}
```

### 2. `POST /v1/handoff`

Hands off user messages, debug reports, logs, folder listings, uploaded-file confirmations, custom-fix requests, or feedback outcomes to the cloud AI agent.

Supports **two content types**:
1. **`multipart/form-data`** (used when attaching debug report files):
   - `payload` (required): JSON string (`application/json`) matching the payload schema below.
   - `log` (optional): `log.gz` (`application/gzip`) — Wine / guest debug log.
   - `perf` (optional): `perf.json` (`application/json`) — session performance telemetry.
   - `logcat` (optional): `logcat.gz` (`application/gzip`) — Android logcat capture.
   - `cpu_profile` (optional): `cpu_profile.json` (`application/json`) — CPU profile sample.
   - `exit_trace` (optional): `exit_trace.txt` (`text/plain`) — Android hard-exit trace.
   - `container_log` (optional, *extension*): `container_log.gz` (`application/gzip`) — GameNative container / launcher log (container boot, Box64/FEXCore, driver and DX wrapper loading).
   - `game_log` (optional, *extension*): `game_log.gz` (`application/gzip`) — the game's own log(s) (for example `Player.log`, `output_log.txt`, crash logs). If there are several files, gzip them as a tar archive.
   - `dxvk_log` (optional, *extension*): `dxvk_log.gz` (`application/gzip`) — DXVK / VKD3D-Proton logs (`*_d3d11.log`, `*_dxgi.log`, `vkd3d-proton.log`).
   - `game_files` (optional, *extension*): `game_files.json.gz` (`application/gzip` or `application/json`) — client-supplied game file inventory (`GameFileInventory` JSON, e.g. from local depot manifests or install directory scan). Persisted per conversation on the server so follow-up turns inherit it without re-uploading.
2. **`application/json`** (used when no files are attached): the `payload` JSON object directly.

> [!NOTE]
> Fields and parts marked *extension* are **optional, additive v1 fields**. Servers must accept payloads without them, and older APKs simply don't send them. See [Context Capture](#context-capture) for when the APK should include each one.

**`payload` schema:**
```json
{
  "api_version": 1,
  "conversation_id": "uuid",
  "turn_id": "uuid",
  "turn_type": "report",
  "client": {
    "app_version": "1.4.2",
    "features": ["patches", "components", "fixes", "registry", "listing", "components2"]
  },
  "game": {
    "app_id": "STEAM_12345",
    "name": "Example Game",
    "store": "steam",
    "store_app_id": "12345",
    "version": "1.0.7",
    "build_id": "14820311",
    "branch": "public",
    "language": "english",
    "executable": "Bin/Game.exe",
    "launch_args": "-dx11",
    "install_size": 52428800000,
    "dlc": [
      { "id": "12346", "name": "Example Expansion", "installed": true, "enabled": true }
    ],
    "install_dir": "ExampleGame",
    "developers": ["Example Studio"],
    "publishers": ["Example Publisher"],
    "release_date": "2024-05-01",
    "os_list": ["windows"],
    "exe_arch": "x64",
    "controller_support": "full",
    "launch_options": [
      { "id": "0", "description": "Play", "executable": "Bin/Game.exe", "arguments": "-dx11", "working_dir": "Bin", "type": "default", "os_list": "windows", "os_arch": "64" }
    ],
    "depots": [
      { "depot_id": "12346", "manifest_gid": "1925130620768035844", "size": 52428800000, "download": 49000000000, "os_list": "windows", "os_arch": "64", "installed": true }
    ],
    "install_scripts": ["_CommonRedist/vcredist/installscript.vdf"],
    "prerequisites": ["vcrun2022", "DirectX Jun 2010"],
    "cloud_saves": {
      "save_paths": [
        { "root": "WinAppDataLocal", "path": "ExampleGame/Saved", "pattern": "*.sav", "os_list": "windows", "recursive": true }
      ]
    },
    "drm_hints": ["third_party_cd_key"],
    "detected_tech": {
      "engines": ["Unreal"],
      "anti_cheats": ["EasyAntiCheat"],
      "sdks": ["DLSS"],
      "launchers": [],
      "emulators": [],
      "bitness": 64
    }
  },
  "device": {
    "name": "Example Device",
    "model": "SM-S928B",
    "manufacturer": "samsung",
    "soc": "Snapdragon 8 Gen 3",
    "gpu": "Adreno 750",
    "android_version": "15",
    "api_level": 35,
    "ram_mb": 12288,
    "abi": "arm64-v8a",
    "gpu_driver": "Qualcomm 0800.32",
    "vulkan_version": "1.3.284",
    "display": { "width": 3120, "height": 1440, "refresh_hz": 120 }
  },
  "container": {
    "id": "container-3",
    "wine_version": "proton-9.0-arm64ec",
    "emulator": "fexcore",
    "emulator_version": "2412",
    "graphics_driver": "turnip",
    "graphics_driver_version": "turnip-25.0.0",
    "dx_wrapper": "dxvk",
    "dx_wrapper_version": "dxvk-2.4.1",
    "vkd3d_version": "vkd3d-proton-2.13",
    "screen_size": "1280x720"
  },
  "message": {
    "text": "Game crashes right after the logo screen."
  },
  "report": {
    "gameName": "Example Game",
    "appId": "STEAM_12345",
    "configs": {},
    "issueText": "Game crashes right after the logo screen.",
    "intent": "fix",
    "goals": ["stability"],
    "symptoms": ["crash_on_start"],
    "attached": ["log", "container_log", "perf"]
  },
  "history": [
    {
      "id": 1,
      "role": "user",
      "text": "Game crashes right after the logo screen.",
      "created_at": "2026-12-23T09:00:00Z",
      "is_report": true
    }
  ],
  "files_context": {
    "request_id": "req-uuid",
    "uploaded_files": [
      {
        "file_id": "file-uuid",
        "path": "crash.dmp",
        "size": 1024,
        "sha256": "..."
      }
    ],
    "listings": [
      {
        "path": ".",
        "truncated": false,
        "entries": [
          { "name": "game.exe", "size": 123456, "dir": false, "mtime": 1700000000000 }
        ]
      }
    ]
  },
  "feedback": {
    "kind": "outcome",
    "solved": true,
    "note": null,
    "target_id": null,
    "status": null,
    "detail": null
  }
}
```

**`turn_type` values:**

| `turn_type` | Purpose | Expects reply? |
|---|---|---|
| `report` | Initial debug report + logs | Yes (`200` or `202`) |
| `logs` | Follow-up logs attached to an existing conversation | Yes (`200` or `202`) |
| `message` | User text message | Yes (`200` or `202`) |
| `listing` | Directory listing sent in response to a `files_request` | Yes (`200` or `202`) |
| `files_uploaded` | Notification that requested files finished uploading via `/v1/files/begin` | Yes (`200` or `202`) |
| `fix_request` | User tapped "Ask for a custom fix" | Yes (`200` or `202`; may return `needs_cpu_run: true`) |
| `outcome` | User tapped "It worked" / "Still broken" | Ack (`200`) |
| `patch_outcome` | APK applied/restored/failed a patch card | Ack (`200`) |
| `component_outcome` | APK installed/restored/failed a component card | Ack (`200`) |

**Response `200 OK` (synchronous completion or acknowledgement):**
```json
{
  "job_id": "job-123",
  "status": "completed",
  "reply": {
    "text": "I reviewed your logs...",
    "author_name": "Cloud Agent",
    "suggestion": { ... },
    "files_request": null,
    "patch": null,
    "component": null,
    "attachments": []
  },
  "replies": [],
  "prompted": false,
  "needs_cpu_run": false
}
```
For `outcome`, `patch_outcome`, and `component_outcome`, return `"status": "acknowledged"`.

**Response `202 Accepted` (asynchronous job):**
```json
{
  "job_id": "job-123",
  "status": "queued",
  "progress": {
    "stage": "queued",
    "position": 0,
    "eta_seconds": 30,
    "started_at": "2026-12-23T09:00:00Z",
    "updated_at": "2026-12-23T09:00:00Z",
    "detail": "Queued for analysis"
  },
  "poll_after_ms": 2000,
  "prompted": true
}
```

### 3. `GET /v1/jobs/{job_id}`

Polls the state of an async job returned by `POST /v1/handoff`. The APK clamps `poll_after_ms` between `1500` ms and `15000` ms.

**Response `200 OK`:**
```json
{
  "job_id": "job-123",
  "status": "analysing",
  "progress": {
    "stage": "analysing",
    "position": null,
    "eta_seconds": 15,
    "started_at": "2026-12-23T09:00:00Z",
    "updated_at": "2026-12-23T09:00:03Z",
    "detail": "Reading Wine log and GPU telemetry"
  },
  "poll_after_ms": 2000,
  "reply": null,
  "replies": null,
  "error": null
}
```

Valid `status` values: `queued`, `analysing`, `building`, `completed`, `failed`.

On `status: "failed"`:
```json
{
  "job_id": "job-123",
  "status": "failed",
  "progress": {
    "stage": "failed",
    "started_at": "2026-12-23T09:00:00Z",
    "updated_at": "2026-12-23T09:00:05Z",
    "detail": "Agent timed out"
  },
  "error": {
    "code": "agent_error",
    "message": "Agent timed out while reading logs",
    "retryable": true
  }
}
```

### 4. `POST /v1/jobs/{job_id}/cancel`

Best-effort cancellation of an in-flight job. Returns `200 OK` or `204 No Content`.

### 5. `POST /v1/files/begin` (and blob upload)

Negotiates an upload target for a file requested via a `files_request` card.

**Request body:**
```json
{
  "conversation_id": "uuid",
  "request_id": "req-uuid",
  "path": "crash.dmp",
  "size": 4096,
  "sha256": "0123456789abcdef..."
}
```

**Response `200 OK`:**
```json
{
  "file_id": "file-uuid",
  "put_url": "/v1/files/blob/file-uuid",
  "method": "PUT",
  "headers": {},
  "expires_at": "2026-12-23T09:15:00Z"
}
```

- `put_url` may be a **relative path** (resolved against the configured BYO Base URL), a **same-origin `http://` URL**, or any **`https://` presigned URL** (e.g. S3/R2/GCS).
- The APK uploads the raw file bytes with `PUT` (or `method`) and includes `X-Sha256: <sha256>` plus any returned `headers`. `Authorization: Bearer` is added only when same-origin.
- After all files in a card finish uploading, the APK calls `POST /v1/handoff` with `turn_type: "files_uploaded"` and `files_context.uploaded_files`.

### 6. `GET /v1/artifacts/{artifact_id}`

Serves attachments, patch replacement files, or custom component packages (`.zip`/`.wcp`).

- Relative `/v1/artifacts/...` URLs are resolved against the configured BYO Base URL.
- For `patch` and `component` cards, the APK verifies both `size` and lowercase hex `sha256` before applying anything.
- For HTTP security: external `http://` artifact URLs are rejected. Plain `http://` is permitted **only** when the origin (`scheme`, `host`, `port`) matches the user's configured BYO server Base URL.

---

## Reply Object & Action Card Schemas

Each `ReplyObject` contains:
- `text` (string, markdown supported)
- `author_name` (string, optional — defaults to UI label)
- `attachments` (optional array of `{ filename, size?, url? }`)
- `suggestion` (optional, see below)
- `files_request` (optional, see below)
- `patch` (optional, see below)
- `component` (optional, see below)

All action cards are strictly validated on-device by the existing parsers:

### `suggestion` (`SupportSuggestion`)
```json
{
  "v": 1,
  "changes": [
    {
      "key": "envVars",
      "name": "DXVK_HUD",
      "op": "set",
      "from": null,
      "to": "fps",
      "why": "Verify frame pacing and GPU load"
    }
  ],
  "rerun": true,
  "run": {
    "winedebug": ["+d3d"],
    "env": { "DXVK_LOG_LEVEL": "info" },
    "attach": ["wrapper_diag"],
    "minSeconds": 60,
    "instruction": "Play through the intro scene."
  }
}
```
Validation:
- `v` must be `1`.
- Up to `20` changes; no duplicate `(key, name)`.
- `envVars` rejects `WINEDEBUG`; `op` is `"set"` or `"unset"`.
- Sub-keys allowed only on `dxwrapperConfig`, `wincomponents` (values `"0"`/`"1"`), and `graphicsDriverConfig`.
- `run.attach` values: `wrapper_diag` (existing), plus the *extension* capture names `log`, `container_log`, `game_log`, `dxvk_log`, `perf`, `logcat`, `cpu_profile`. APK builds that don't recognise an extension value should ignore it rather than reject the whole card.

### `files_request` (`SupportFilesRequest`)
```json
{
  "v": 1,
  "requestId": "req-1",
  "note": "Share the install folder listing so I can verify game files.",
  "files": [
    {
      "path": ".",
      "list": true,
      "depth": 1,
      "why": "Inspect top-level files and DLLs"
    },
    {
      "path": "crash.log",
      "maxBytes": 10485760,
      "why": "Check game-side crash trace"
    }
  ]
}
```
Validation:
- `v` must be `1`; `requestId` matches `^[A-Za-z0-9-]{1,64}$`.
- Max `8` items, max `6` listings, `depth` in `1..2`.
- Relative paths only (no `..`, no empty segments, no control chars); `"."` allowed only when `list: true`.

### `patch` (`SupportPatch`)
Supports both file replacement (`"op": "replace"`) and Wine registry merges (`"op": "regmerge"`):
```json
{
  "v": 1,
  "patchsetId": "patch-1",
  "summary": "Write safe diagnostic registry setting",
  "rerun": true,
  "ops": [
    {
      "op": "regmerge",
      "hive": "HKCU",
      "key": "Software\\GameNativeMock",
      "values": [
        { "name": "DiagnosticsEnabled", "type": "dword", "data": "1" },
        { "name": "Mode", "type": "string", "data": "safe" }
      ]
    }
  ]
}
```
For `"op": "replace"`:
- Requires `path`, `originalSha256` (64 hex), `sha256` (64 hex), `size`, and `artifactUrl` (`https://` or relative/same-origin to BYO Base URL).
- Paths starting with `%WINEPREFIX%` or `%STEAM%` are rejected.
For `"op": "regmerge"`:
- `hive`: `"HKCU"` (`Software\...`, `Control Panel\...`) or `"HKLM"` (`Software\...`).
- Value types: `"string"`, `"dword"` (1–8 hex), `"qword"` (1–16 hex), `"binary"` (even hex), or `{"name": "...", "delete": true}`.

### `component` (`SupportComponent`)
```json
{
  "v": 1,
  "componentId": "comp-1",
  "summary": "Mock Turnip driver build",
  "component": {
    "type": "turnip",
    "packageFormat": "adrenotools-zip",
    "versionName": "turnip-mock-1.0.0",
    "artifactKey": "artifacts/turnip-mock-1.0.0.zip",
    "artifactUrl": "/v1/artifacts/turnip-mock-1.0.0.zip",
    "sha256": "<64-char-sha256>",
    "size": 1234,
    "source": {
      "repo": "example/mesa-turnip",
      "ref": "main"
    }
  },
  "apply": {
    "key": "graphicsDriverConfig.version",
    "value": "turnip-mock-1.0.0"
  },
  "rerun": true
}
```
Supported `(type, packageFormat, apply.key)` tuples:
- `turnip` / `adrenotools-zip` / `graphicsDriverConfig.version`
- `wrapper` / `content-package` / `graphicsDriver`
- `fexcore` / `content-package` / `fexcoreVersion`
- `box64` / `content-package` / `box64Version`
- `dxvk` / `content-package` / `dxwrapperConfig.version`
- `vkd3d` / `content-package` / `dxwrapperConfig.vkd3dVersion`
- `proton` / `content-package` / `wineVersion`
- `lsfg` / `lsfg-layer-zip` / `lsfgLayerVersion`

---

## Context Capture

Good config advice depends on knowing exactly *what* is running *where*. This section lists every context field and log source, and says when the APK should send each one.

### Context fields (extensions)

| Object | Field | Example | Notes |
|---|---|---|---|
| `game` | `store` | `steam` | `steam`, `gog`, `epic`, `amazon`, `ea`, `ubisoft`, `custom` (non-store/imported exe). |
| `game` | `store_app_id` | `12345` | The store's native ID. (`app_id` keeps the GameNative-prefixed form.) |
| `game` | `version` | `1.0.7` | Human-readable game version if known (from the store manifest or the exe's version resource). |
| `game` | `build_id` | `14820311` | Steam build ID / GOG build / Epic build version. Identifies the exact build. |
| `game` | `branch` | `public` | Store beta branch, if any. |
| `game` | `language` | `english` | Installed language. |
| `game` | `executable`, `launch_args` | `Bin/Game.exe`, `-dx11` | Path relative to the install folder, plus any user launch options. |
| `game` | `install_size` | `52428800000` | In bytes. |
| `game` | `dlc[]` | `{id,name,installed,enabled}` | Owned DLC and whether each is installed/enabled. Matters for crashes and missing content. |
| `game` | `install_dir` | `ExampleGame` | Store install folder name only (never an absolute Android host path). |
| `game` | `developers[]`, `publishers[]`, `release_date` | `["Studio"]`, `2024-05-01` | Local store metadata. |
| `game` | `os_list[]`, `exe_arch`, `controller_support` | `["windows"]`, `x64`, `full` | Supported OSes, PE binary arch (`x64`, `x86`, `arm64`, `arm64ec`), and controller support. |
| `game` | `launch_options[]` | `[{id,description,executable,arguments,working_dir,type,os_list,os_arch}]` | Store-defined launch options (static arguments only, never runtime auth tokens). |
| `game` | `depots[]` | `[{depot_id,manifest_gid,size,download,os_list,os_arch,language,dlc_app_id,depot_from_app,shared_install,installed}]` | Installed or available depots/packages from local store manifests. |
| `game` | `install_scripts[]`, `prerequisites[]` | `["vcrun2022"]` | Install scripts and required redistributables/prerequisites (mapped to GameNative `win_component_hint`). |
| `game` | `cloud_saves` | `{save_paths:[{root,path,pattern,os_list,recursive}]}` | Cloud save path rules known to the client. |
| `game` | `drm_hints[]` | `["third_party_cd_key"]` | Non-secret DRM or third-party launcher requirement hints. |
| `game` | `detected_tech` | `{engines,anti_cheats,sdks,launchers,emulators,bitness}` | Lightweight client-side detection hints merged into `get_game_tech_stack`. |
| `device` | `api_level`, `ram_mb`, `abi` | `35`, `12288`, `arm64-v8a` | Extra detail alongside `android_version`. |
| `device` | `gpu_driver`, `vulkan_version` | `Qualcomm 0800.32`, `1.3.284` | The system Vulkan driver, as reported by the device. |
| `device` | `display` | `{width,height,refresh_hz}` | Native panel size and refresh rate. |
| `container` | `wine_version`, `emulator`(+`_version`), `graphics_driver`(+`_version`), `dx_wrapper`(+`_version`), `vkd3d_version`, `screen_size` | see payload example | A summary of the runtime that was *actually used* for the run. The full editable config stays in `report.configs`. |
| `report` | `configs` | `{...}` | The full container config snapshot. It uses the same keys that `suggestion.changes[].key` targets (`envVars`, `dxwrapperConfig`, `graphicsDriverConfig`, `wincomponents`, …). |
| `report` | `intent`, `goals[]`, `symptoms[]` | `optimize`, `["performance"]`, `["stutter"]` | See [Primary Workflow](#primary-workflow-fix--optimize-game-config). Suggested `symptoms`: `crash_on_start`, `crash_ingame`, `black_screen`, `hang`, `stutter`, `low_fps`, `graphics_glitch`, `no_audio`, `controller`, `launcher`, `online`. |
| `report` | `attached[]` | `["log","perf","game_files"]` | The names of the multipart parts included in this turn, so the server can tell "not captured" apart from "empty". |

Unknown values should be **left out** rather than sent as empty strings. Servers must handle any of these fields being absent.

### Log & inventory sources

| Multipart part | Content | Produced by |
|---|---|---|
| `log` | Wine / guest debug log (`WINEDEBUG` channels) | Wine/Proton |
| `container_log` *(ext)* | Container boot, Box64/FEXCore, driver and DX wrapper loading, launcher output | GameNative container runtime |
| `game_log` *(ext)* | The game's own logs and crash files (`Player.log`, `output_log.txt`, `*.dmp` metadata, engine logs) | The game |
| `dxvk_log` *(ext)* | DXVK / VKD3D-Proton logs | DX wrapper |
| `game_files` *(ext)* | `GameFileInventory` JSON (`game_files.json.gz`): relative game file paths/sizes (and optional depot summaries) from local manifests or install directory scan. Persisted per conversation. | GameNative |
| `perf` | Session telemetry: FPS, frame times, CPU/GPU load, temperatures, throttling | GameNative |
| `cpu_profile` | CPU profile sample | GameNative (on request, `needs_cpu_run`) |
| `logcat` | Android logcat | Android |
| `exit_trace` | Hard-exit trace | Android |

**`game_files` (`GameFileInventory`) schema:**
```json
{
  "source": "steam_manifest",
  "store": "steam",
  "app_id": "1245620",
  "build_id": "22984413",
  "branch": "public",
  "total_files": 2,
  "truncated": false,
  "depots": [
    { "depot_id": "1245621", "manifest_gid": "1925130620768035844", "file_count": 2 }
  ],
  "files": [
    { "path": "Game/eldenring.exe", "size": 95123456, "depot_id": "1245621" },
    { "path": "Game/d3d12core.dll", "size": 3145728, "depot_id": "1245621" }
  ]
}
```

All logs are gzipped. The APK should cap each part (suggested: 8 MiB compressed) and keep the **tail** when truncating, because the failure is usually at the end.

### Capture policy

The goal is to send enough evidence to act on the first turn, without uploading everything every time.

| Situation | Always | By default | Only on request |
|---|---|---|---|
| Any `report` | `game`, `device`, `container`, `report.configs`, `intent` | — | — |
| `intent: fix`: crash / won't start | | `log`, `container_log`, `exit_trace`, `game_log` (if found) | `logcat`, `dxvk_log`, specific files |
| `intent: fix`: graphics glitch / black screen | | `log`, `container_log`, `dxvk_log` | `game_log`, files |
| `intent: optimize` | | `perf` (from a run of at least 60 s), `container_log` | `cpu_profile`, `dxvk_log`, `log` |
| Verification rerun (`logs` turn) | | Everything listed in the previous `suggestion.run.attach`, plus `perf` | — |

"Only on request" means the agent asks for it in one of two ways:
- **Next run:** `suggestion.run` with `rerun: true` and `attach` (for example `["dxvk_log","logcat"]`), plus debug `env`/`winedebug`, makes the APK capture these on the next run.
- **Existing files:** a `files_request` card fetches files that are already on the device (game crash dumps, config `.ini` files, save-adjacent logs) through `listing` / `files/begin`.

> [!IMPORTANT]
> Privacy: logs can contain user names, paths, and account IDs. The APK should show the user which parts are attached before sending. Servers should not keep raw logs longer than a job needs, unless the operator has configured otherwise.

---

## Local Development Guide

1. Start the bundled zero-dependency mock server:
   ```bash
   python3 tools/ai-agent-mock-server/server.py --host 0.0.0.0 --port 8787
   ```
2. Point the APK at your mock server in **Settings → AI Help Server**:
   - **Android emulator**: `http://10.0.2.2:8787`
   - **Physical device over USB**: run `adb reverse tcp:8787 tcp:8787`, then use `http://127.0.0.1:8787`
   - **Physical device over Wi-Fi/LAN**: `http://<your-computer-lan-ip>:8787`
   - **Debug system property override** (optional): `adb shell setprop debug.gamenative.ai_server_url http://127.0.0.1:8787`
   - **Build-time default** (optional): `-PAI_SERVER_BASE_URL=https://ai.example.com`
   - **Offline on-device dev**: toggle **Built-in mock agent** in Settings (no server required).
3. For production deployments, expose your server over `https://` and optionally enable `--api-key` / Bearer token verification.
