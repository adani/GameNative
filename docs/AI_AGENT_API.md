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
                     └─────────────┬─────────────┘
                                   │
                                   ▼
                     ┌───────────────────────────┐
                     │      Cloud AI Agent       │
                     │  (log analysis, tool use, │
                     │   patch/component builds) │
                     └───────────────────────────┘
```

All conversation history, message IDs, progress state, and retry context are persisted locally on the device under `filesDir/ai_help/conversations/<id>.json`. The server may be stateless or stateful as desired — each `/v1/handoff` request includes recent conversation history, game info, device info, and any report metadata.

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
2. **`application/json`** (used when no files are attached): the `payload` JSON object directly.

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
    "name": "Example Game"
  },
  "device": {
    "name": "Example Device",
    "model": "SM-S928B",
    "manufacturer": "samsung",
    "soc": "Snapdragon 8 Gen 3",
    "gpu": "Adreno 750",
    "android_version": "15"
  },
  "message": {
    "text": "Game crashes right after the logo screen."
  },
  "report": {
    "gameName": "Example Game",
    "appId": "STEAM_12345",
    "configs": {},
    "issueText": "Game crashes right after the logo screen."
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
