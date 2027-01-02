#!/usr/bin/env python3
"""Zero-dependency development mock server for the GameNative BYO Cloud AI Agent v1 API.

Uses only Python 3 stdlib (no deprecated ``cgi`` module).
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass, field
from datetime import datetime, timezone
from email import policy
from email.parser import BytesParser
import gzip
import hashlib
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import io
import json
import re
import threading
import time
from typing import Any
from urllib.parse import urlparse
import uuid
import zipfile

API_VERSION = 1
SERVICE_NAME = "gamenative-ai-agent-mock"
SERVICE_VERSION = "1.0.0"

CAPABILITIES = [
    "handoff",
    "async_jobs",
    "files_upload",
    "patches",
    "components",
    "listings",
    "registry",
]

ACK_TURN_TYPES = {"outcome", "patch_outcome", "component_outcome"}
ALLOWED_MULTIPART_PARTS: dict[str, tuple[str, bool]] = {
    "log": ("log.gz", True),
    "perf": ("perf.json", False),
    "logcat": ("logcat.gz", True),
    "cpu_profile": ("cpu_profile.json", False),
    "exit_trace": ("exit_trace.txt", False),
    "container_log": ("container_log.gz", True),
    "game_log": ("game_log.gz", True),
    "dxvk_log": ("dxvk_log.gz", True),
    "game_files": ("game_files.json.gz", True),
}
JOB_PATH_RE = re.compile(r"^/v1/jobs/([A-Za-z0-9._-]+)$")
JOB_CANCEL_RE = re.compile(r"^/v1/jobs/([A-Za-z0-9._-]+)/cancel$")
FILE_BLOB_RE = re.compile(r"^/v1/files/blob/([A-Za-z0-9._-]+)$")
ARTIFACT_RE = re.compile(r"^/v1/artifacts/([A-Za-z0-9._-]+)$")


def utc_now_iso(ts: float | None = None) -> str:
    return datetime.fromtimestamp(ts if ts is not None else time.time(), tz=timezone.utc).strftime(
        "%Y-%m-%dT%H:%M:%SZ"
    )


def build_mock_component_zip(version_name: str) -> bytes:
    """Create a deterministic, valid mock Adrenotools zip artifact."""
    buf = io.BytesIO()
    meta = json.dumps(
        {
            "schemaVersion": 1,
            "name": version_name,
            "description": "Mock Turnip driver generated for GameNative BYO AI development",
            "author": "GameNative Mock Agent",
            "driverVersion": "mock-1.0.0",
            "minApi": 28,
            "libraryName": "libvulkan_freedreno_mock.so",
        },
        indent=2,
        sort_keys=True,
    ).encode("utf-8")
    with zipfile.ZipFile(buf, mode="w", compression=zipfile.ZIP_DEFLATED) as zf:
        info = zipfile.ZipInfo("meta.json", date_time=(2026, 1, 1, 0, 0, 0))
        zf.writestr(info, meta)
        so_info = zipfile.ZipInfo("libvulkan_freedreno_mock.so", date_time=(2026, 1, 1, 0, 0, 0))
        zf.writestr(so_info, b"MOCK-ADRENOTOOLS-DRIVER-PLACEHOLDER")
    return buf.getvalue()


def parse_multipart(content_type: str, body: bytes) -> dict[str, tuple[str | None, bytes]]:
    """Parse multipart/form-data bytes without relying on the removed cgi module."""
    raw = f"Content-Type: {content_type}\r\nMIME-Version: 1.0\r\n\r\n".encode("latin-1") + body
    msg = BytesParser(policy=policy.default).parsebytes(raw)
    if not msg.is_multipart():
        raise ValueError("Expected multipart/form-data payload")
    parts: dict[str, tuple[str | None, bytes]] = {}
    for part in msg.iter_parts():
        name = part.get_param("name", header="Content-Disposition")
        if not name:
            continue
        filename = part.get_filename()
        payload = part.get_payload(decode=True) or b""
        parts[name] = (filename, payload)
    return parts


def count_gzip_lines(data: bytes) -> int | None:
    try:
        text = gzip.decompress(data).decode("utf-8", errors="replace")
        return len(text.splitlines())
    except OSError:
        return None


def summarize_part(name: str, data: bytes) -> str:
    filename, is_gzip = ALLOWED_MULTIPART_PARTS[name]
    if name == "game_files":
        try:
            inventory = json.loads(gzip.decompress(data).decode("utf-8"))
            if isinstance(inventory, dict):
                total = inventory.get("total_files")
                if not isinstance(total, int) or isinstance(total, bool):
                    files = inventory.get("files")
                    total = len(files) if isinstance(files, list) else 0
                source = str(inventory.get("source") or "unknown")
                return f"{total} files ({source}) in `{filename}`"
        except (OSError, ValueError, json.JSONDecodeError):
            pass
    if is_gzip:
        lines = count_gzip_lines(data)
        if lines is not None:
            return f"{lines} lines in `{filename}`"
    return f"{len(data)} bytes in `{filename}`"


def format_context_sections(
    game: dict[str, Any],
    device: dict[str, Any],
    container: dict[str, Any],
    report: dict[str, Any],
) -> list[tuple[str, str]]:
    sections: list[tuple[str, str]] = []

    def join_fields(src: dict[str, Any], keys: tuple[str, ...]) -> list[str]:
        return [f"{k}={src[k]}" for k in keys if src.get(k) not in (None, "")]

    game_items = join_fields(
        game,
        ("store", "store_app_id", "version", "build_id", "branch", "executable", "launch_args"),
    )
    if game_items:
        sections.append(("Game context", ", ".join(game_items)))

    device_items = join_fields(device, ("api_level", "ram_mb", "abi", "gpu_driver", "vulkan_version"))
    display = device.get("display")
    if isinstance(display, dict):
        w, h, hz = display.get("width"), display.get("height"), display.get("refresh_hz")
        if w and h:
            disp = f"{w}x{h}" + (f"@{hz}Hz" if hz else "")
            device_items.append(f"display={disp}")
        elif hz:
            device_items.append(f"display={hz}Hz")
    if device_items:
        sections.append(("Device context", ", ".join(device_items)))

    container_items = join_fields(
        container,
        (
            "wine_version",
            "emulator",
            "emulator_version",
            "graphics_driver",
            "graphics_driver_version",
            "dx_wrapper",
            "dx_wrapper_version",
            "vkd3d_version",
            "screen_size",
        ),
    )
    if container_items:
        sections.append(("Container", ", ".join(container_items)))

    report_items = join_fields(report, ("intent",))
    for key in ("goals", "symptoms", "attached"):
        vals = report.get(key)
        if isinstance(vals, list) and vals:
            report_items.append(f"{key}={','.join(str(v) for v in vals)}")
    if report_items:
        sections.append(("Report context", ", ".join(report_items)))

    return sections


@dataclass
class MockArtifact:
    artifact_id: str
    filename: str
    content_type: str
    data: bytes

    @property
    def sha256(self) -> str:
        return hashlib.sha256(self.data).hexdigest()


@dataclass
class MockUploadSlot:
    file_id: str
    conversation_id: str
    request_id: str
    path: str
    expected_size: int
    expected_sha256: str
    data: bytes | None = None
    actual_sha256: str | None = None


@dataclass
class MockJob:
    job_id: str
    turn_type: str
    created_at: float
    delay_per_stage: float
    final_reply: dict[str, Any] | None = None
    final_error: dict[str, Any] | None = None
    cancelled: bool = False
    is_build: bool = False
    needs_cpu_run: bool = False
    detail_hint: str = "Analyzing game logs and configuration"
    stages: list[str] = field(default_factory=list)

    def __post_init__(self) -> None:
        if not self.stages:
            if self.is_build:
                self.stages = ["queued", "analysing", "building"]
            else:
                self.stages = ["queued", "analysing"]

    def snapshot(self, now: float | None = None) -> dict[str, Any]:
        ts = now if now is not None else time.time()
        started_iso = utc_now_iso(self.created_at)
        updated_iso = utc_now_iso(ts)
        if self.cancelled:
            return {
                "job_id": self.job_id,
                "status": "failed",
                "progress": {
                    "stage": "failed",
                    "started_at": started_iso,
                    "updated_at": updated_iso,
                    "detail": "Cancelled by client",
                },
                "error": {
                    "code": "cancelled",
                    "message": "Job cancelled by client",
                    "retryable": True,
                },
            }

        elapsed = max(0.0, ts - self.created_at)
        step = max(0.0, self.delay_per_stage)
        stage_index = int(elapsed // step) if step > 0 else len(self.stages)
        if stage_index < len(self.stages):
            stage = self.stages[stage_index]
            remaining = max(1, int((len(self.stages) * step) - elapsed + 0.999))
            detail = {
                "queued": "Waiting for an available mock agent worker",
                "analysing": self.detail_hint,
                "building": "Building a mock custom fix for your device",
            }.get(stage, "Processing")
            return {
                "job_id": self.job_id,
                "status": stage,
                "progress": {
                    "stage": stage,
                    "position": 0 if stage == "queued" else None,
                    "eta_seconds": remaining,
                    "started_at": started_iso,
                    "updated_at": updated_iso,
                    "detail": detail,
                },
                "poll_after_ms": 1500,
                "reply": None,
                "replies": None,
                "error": None,
            }

        if self.final_error is not None:
            return {
                "job_id": self.job_id,
                "status": "failed",
                "progress": {
                    "stage": "failed",
                    "started_at": started_iso,
                    "updated_at": updated_iso,
                    "detail": self.final_error.get("message", "Mock failure"),
                },
                "error": self.final_error,
            }

        return {
            "job_id": self.job_id,
            "status": "completed",
            "progress": {
                "stage": "answered",
                "started_at": started_iso,
                "updated_at": updated_iso,
                "detail": "Analysis complete",
            },
            "reply": self.final_reply,
            "replies": [self.final_reply] if self.final_reply is not None else [],
            "needs_cpu_run": self.needs_cpu_run,
            "error": None,
        }


class MockAgentState:
    def __init__(self, mode: str = "async", delay: float = 1.5, api_key: str | None = None, scenario: str = "auto") -> None:
        self.mode = mode
        self.delay = delay
        self.api_key = api_key or None
        self.scenario = scenario
        self.lock = threading.Lock()
        self.jobs: dict[str, MockJob] = {}
        self.uploads: dict[str, MockUploadSlot] = {}
        self.artifacts: dict[str, MockArtifact] = {}

    def register_artifact(self, artifact_id: str, filename: str, content_type: str, data: bytes) -> MockArtifact:
        artifact = MockArtifact(artifact_id=artifact_id, filename=filename, content_type=content_type, data=data)
        with self.lock:
            self.artifacts[artifact_id] = artifact
        return artifact

    def build_suggestion_reply(
        self,
        game_name: str,
        gpu: str,
        parts: dict[str, tuple[str | None, bytes]],
        configs: dict[str, Any] | None,
        issue_text: str | None,
        context_sections: list[tuple[str, str]] | None = None,
        intent: str = "",
    ) -> dict[str, Any]:
        log_note = summarize_part("log", parts["log"][1]) if "log" in parts else "no gzipped Wine log attached"
        extra_part_notes = [
            summarize_part(name, parts[name][1])
            for name in ALLOWED_MULTIPART_PARTS
            if name != "log" and name in parts
        ]
        config_keys = ", ".join(sorted(configs.keys())[:6]) if isinstance(configs, dict) and configs else "none"
        sections = context_sections or []
        is_optimize = intent == "optimize"

        if is_optimize:
            heading = f"### Mock optimization analysis for **{game_name}**"
            recommendation = (
                "Recommendation: enable DXVK_HUD=fps and run a 60s verification capture "
                "with perf and container_log to evaluate frame pacing."
            )
            summary_line = (
                "I prepared an optimization suggestion (`DXVK_HUD=fps`) with a 60-second "
                "`perf` + `container_log` rerun so you can measure FPS and frame pacing. "
            )
            why_text = "Measure live FPS and frame pacing during the optimization rerun"
            run_params: dict[str, Any] = {
                "attach": ["perf", "container_log"],
                "minSeconds": 60,
                "instruction": "Play a representative scene for 60 seconds to capture perf telemetry and container logs.",
            }
        else:
            heading = f"### Mock analysis for **{game_name}**"
            recommendation = "Recommendation: enable DXVK_HUD=fps to observe frame pacing on the next run."
            summary_line = "I prepared a safe diagnostic suggestion (`DXVK_HUD=fps`) so you can verify frame pacing. "
            why_text = "Display live FPS and frame pacing during the mock diagnostic run"
            run_params = {
                "minSeconds": 30,
                "instruction": "Launch the game and watch the FPS counter for 30 seconds.",
            }

        artifact_lines = [
            f"Mock AI Analysis for {game_name}",
            f"GPU: {gpu}",
            f"Log: {log_note}",
        ]
        reply_bullets = [
            f"- Detected GPU: `{gpu}`",
            f"- Wine log: {log_note}",
        ]
        if extra_part_notes:
            joined_parts = ", ".join(extra_part_notes)
            artifact_lines.append(f"Additional attachments: {joined_parts}")
            reply_bullets.append(f"- Additional attachments: {joined_parts}")
        for label, value in sections:
            artifact_lines.append(f"{label}: {value}")
            reply_bullets.append(f"- {label}: `{value}`")
        artifact_lines.extend(
            [
                f"Config keys seen: {config_keys}",
                f"Issue: {issue_text or '(not specified)'}",
                recommendation,
            ]
        )
        reply_bullets.append(f"- Config keys inspected: `{config_keys}`")

        analysis_body = ("\n".join(artifact_lines) + "\n").encode("utf-8")
        artifact_id = f"analysis-{uuid.uuid4().hex[:8]}.txt"
        artifact = self.register_artifact(artifact_id, "mock_analysis.txt", "text/plain; charset=utf-8", analysis_body)
        return {
            "text": (
                f"{heading}\n\n"
                + "\n".join(reply_bullets)
                + "\n\n"
                + summary_line
                + "Try replying with `files`, `patch`, `component`, or `error` to test other card types."
            ),
            "author_name": "Mock Cloud Agent",
            "attachments": [
                {
                    "filename": artifact.filename,
                    "size": len(artifact.data),
                    "url": f"/v1/artifacts/{artifact.artifact_id}",
                }
            ],
            "suggestion": {
                "v": 1,
                "changes": [
                    {
                        "key": "envVars",
                        "name": "DXVK_HUD",
                        "op": "set",
                        "from": None,
                        "to": "fps",
                        "why": why_text,
                    }
                ],
                "rerun": True,
                "run": run_params,
            },
        }

    def build_files_request_reply(self, game_name: str) -> dict[str, Any]:
        req_id = f"req-{uuid.uuid4().hex[:12]}"
        return {
            "text": (
                f"To inspect **{game_name}** further, please send the top-level install folder listing "
                "(and optionally a `crash.log` if present)."
            ),
            "author_name": "Mock Cloud Agent",
            "files_request": {
                "v": 1,
                "requestId": req_id,
                "note": "Mock file request: send folder listing so the agent can verify files.",
                "files": [
                    {
                        "path": ".",
                        "list": True,
                        "depth": 1,
                        "why": "Inspect top-level game files and DLLs",
                    },
                    {
                        "path": "crash.log",
                        "maxBytes": 10 * 1024 * 1024,
                        "why": "Optional crash log if generated by the game",
                    },
                ],
            },
        }

    def build_patch_reply(self, game_name: str, summary: str | None = None) -> dict[str, Any]:
        patch_id = f"patch-{uuid.uuid4().hex[:12]}"
        return {
            "text": (
                f"I generated a safe mock **registry patch** for **{game_name}** under "
                "`HKCU\\Software\\GameNativeMock`. You can apply it and restore it anytime."
            ),
            "author_name": "Mock Cloud Agent",
            "patch": {
                "v": 1,
                "patchsetId": patch_id,
                "summary": summary or "Write safe mock diagnostic values to HKCU\\Software\\GameNativeMock",
                "rerun": True,
                "ops": [
                    {
                        "op": "regmerge",
                        "hive": "HKCU",
                        "key": "Software\\GameNativeMock",
                        "values": [
                            {"name": "DiagnosticsEnabled", "type": "dword", "data": "1"},
                            {"name": "Mode", "type": "string", "data": "mock-safe"},
                        ],
                    }
                ],
            },
        }

    def build_component_reply(self, game_name: str) -> dict[str, Any]:
        version_name = "turnip-mock-1.0.0"
        artifact_id = f"{version_name}.zip"
        payload = build_mock_component_zip(version_name)
        artifact = self.register_artifact(artifact_id, artifact_id, "application/zip", payload)
        comp_id = f"comp-{uuid.uuid4().hex[:12]}"
        return {
            "text": (
                f"I built a mock **Turnip** component package for **{game_name}** (`{version_name}`) "
                "with a matching SHA-256 checksum served from `/v1/artifacts/`."
            ),
            "author_name": "Mock Cloud Agent",
            "component": {
                "v": 1,
                "componentId": comp_id,
                "summary": "Mock Turnip driver artifact for BYO server development",
                "component": {
                    "type": "turnip",
                    "packageFormat": "adrenotools-zip",
                    "versionName": version_name,
                    "artifactKey": f"artifacts/{artifact_id}",
                    "artifactUrl": f"/v1/artifacts/{artifact_id}",
                    "sha256": artifact.sha256,
                    "size": len(artifact.data),
                    "source": {
                        "repo": "GameNative/mesa-turnip-mock",
                        "ref": "main",
                    },
                },
                "apply": {
                    "key": "graphicsDriverConfig.version",
                    "value": version_name,
                },
                "rerun": True,
            },
        }

    def plan_reply(
        self,
        payload: dict[str, Any],
        parts: dict[str, tuple[str | None, bytes]],
    ) -> tuple[dict[str, Any] | None, dict[str, Any] | None, bool, str]:
        turn_type = str(payload.get("turn_type") or "message")
        game = payload.get("game") if isinstance(payload.get("game"), dict) else {}
        device = payload.get("device") if isinstance(payload.get("device"), dict) else {}
        container = payload.get("container") if isinstance(payload.get("container"), dict) else {}
        report = payload.get("report") if isinstance(payload.get("report"), dict) else {}
        message = payload.get("message") if isinstance(payload.get("message"), dict) else {}
        message_text = str(message.get("text") or "")
        history = payload.get("history") or []
        game_name = str(game.get("name") or report.get("gameName") or "your game")
        gpu = str(device.get("gpu") or report.get("gpuName") or "Unknown GPU")
        configs = report.get("configs")
        intent = str(report.get("intent") or "").strip().lower()
        context_sections = format_context_sections(game, device, container, report)

        scenario = self.scenario
        lower = message_text.lower()

        if scenario == "error" or (scenario == "auto" and ("error" in lower or "fail" in lower)):
            return (
                None,
                {
                    "code": "mock_agent_error",
                    "message": "Simulated cloud agent failure triggered for testing.",
                    "retryable": True,
                },
                False,
                "Running mock agent (will simulate failure)",
            )

        if turn_type == "fix_request":
            return (
                self.build_patch_reply(game_name, summary="Mock custom fix registry tweak"),
                None,
                True,
                "Preparing a mock custom fix",
            )

        if turn_type == "listing":
            listings = (payload.get("files_context") or {}).get("listings") or []
            total = sum(len(item.get("entries") or []) for item in listings)
            paths = ", ".join(str(item.get("path")) for item in listings) or "."
            reply = {
                "text": (
                    f"Received folder listing for `{paths}` (**{total}** entries) in **{game_name}**. "
                    "Reply with `patch` or `component` to test applying a fix."
                ),
                "author_name": "Mock Cloud Agent",
            }
            return reply, None, False, "Inspecting uploaded folder listing"

        if turn_type == "files_uploaded":
            uploaded = (payload.get("files_context") or {}).get("uploaded_files") or []
            names = ", ".join(f"`{item.get('path')}`" for item in uploaded) or "none"
            reply = {
                "text": (
                    f"Received {len(uploaded)} uploaded file(s) ({names}) for **{game_name}**. "
                    "Everything verified against the SHA-256 checksums."
                ),
                "author_name": "Mock Cloud Agent",
            }
            return reply, None, False, "Inspecting uploaded files"

        if scenario == "files_request" or (scenario == "auto" and ("files" in lower or "list" in lower)):
            return self.build_files_request_reply(game_name), None, False, "Checking which files are needed"

        if scenario == "patch" or (scenario == "auto" and ("patch" in lower or "registry" in lower)):
            return self.build_patch_reply(game_name), None, False, "Drafting a mock registry patch"

        if scenario == "component" or (scenario == "auto" and "component" in lower):
            return self.build_component_reply(game_name), None, True, "Packaging a mock Turnip component"

        if scenario == "suggestion" or turn_type in {"report", "logs"}:
            detail_hint = (
                "Analyzing performance telemetry and container configuration"
                if intent == "optimize"
                else "Reading Wine logs and device telemetry"
            )
            return (
                self.build_suggestion_reply(
                    game_name,
                    gpu,
                    parts,
                    configs,
                    report.get("issueText") or message_text,
                    context_sections=context_sections,
                    intent=intent,
                ),
                None,
                False,
                detail_hint,
            )

        reply = {
            "text": (
                f"Mock agent received your message for **{game_name}** "
                f"(history messages: {len(history)}).\n\n"
                f"You said: _{message_text or '(empty)'}_\n\n"
                "Trigger keywords in `auto` mode:\n"
                "- `files` or `list` → folder/file request card\n"
                "- `patch` or `registry` → safe `regmerge` patch card\n"
                "- `component` → mock Turnip zip component card\n"
                "- `error` or `fail` → retryable job failure"
            ),
            "author_name": "Mock Cloud Agent",
        }
        return reply, None, False, "Generating mock reply"


class AiAgentHandler(BaseHTTPRequestHandler):
    state: MockAgentState

    def log_message(self, format: str, *args: Any) -> None:
        print(f"[ai-mock] {self.address_string()} - {format % args}")

    def _send_json(self, status: int, data: dict[str, Any]) -> None:
        body = json.dumps(data).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _send_error(self, status: int, code: str, message: str, retryable: bool = False) -> None:
        self._send_json(status, {"error": {"code": code, "message": message, "retryable": retryable}})

    def _check_auth(self) -> bool:
        expected = self.state.api_key
        if not expected:
            return True
        auth = self.headers.get("Authorization", "")
        if auth == f"Bearer {expected}":
            return True
        self._send_error(HTTPStatus.UNAUTHORIZED, "unauthorized", "Missing or invalid Bearer API key")
        return False

    def _read_body(self) -> bytes:
        raw_len = self.headers.get("Content-Length")
        if raw_len is not None:
            length = int(raw_len)
            return self.rfile.read(length) if length > 0 else b""
        return b""

    def do_GET(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path

        if not self._check_auth():
            return

        if path == "/v1/health":
            self._send_json(
                HTTPStatus.OK,
                {
                    "ok": True,
                    "service": SERVICE_NAME,
                    "version": SERVICE_VERSION,
                    "agent": f"mock ({self.state.mode}, {self.state.scenario})",
                    "capabilities": CAPABILITIES,
                },
            )
            return

        job_match = JOB_PATH_RE.match(path)
        if job_match:
            job_id = job_match.group(1)
            with self.state.lock:
                job = self.state.jobs.get(job_id)
            if job is None:
                self._send_error(HTTPStatus.NOT_FOUND, "job_not_found", f"Unknown job id: {job_id}")
                return
            self._send_json(HTTPStatus.OK, job.snapshot())
            return

        art_match = ARTIFACT_RE.match(path)
        if art_match:
            artifact_id = art_match.group(1)
            with self.state.lock:
                artifact = self.state.artifacts.get(artifact_id)
            if artifact is None:
                self._send_error(HTTPStatus.NOT_FOUND, "artifact_not_found", f"Unknown artifact: {artifact_id}")
                return
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", artifact.content_type)
            self.send_header("Content-Length", str(len(artifact.data)))
            self.send_header("Content-Disposition", f'attachment; filename="{artifact.filename}"')
            self.send_header("X-Sha256", artifact.sha256)
            self.end_headers()
            self.wfile.write(artifact.data)
            return

        self._send_error(HTTPStatus.NOT_FOUND, "not_found", f"Unknown route: {path}")

    def do_POST(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path

        if not self._check_auth():
            return

        if path == "/v1/handoff":
            self._handle_handoff()
            return

        if path == "/v1/files/begin":
            self._handle_files_begin()
            return

        cancel_match = JOB_CANCEL_RE.match(path)
        if cancel_match:
            job_id = cancel_match.group(1)
            with self.state.lock:
                job = self.state.jobs.get(job_id)
                if job is not None:
                    job.cancelled = True
            if job is None:
                self._send_error(HTTPStatus.NOT_FOUND, "job_not_found", f"Unknown job id: {job_id}")
                return
            self._send_json(HTTPStatus.OK, {"job_id": job_id, "cancelled": True})
            return

        self._send_error(HTTPStatus.NOT_FOUND, "not_found", f"Unknown route: {path}")

    def do_PUT(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path

        if not self._check_auth():
            return

        blob_match = FILE_BLOB_RE.match(path)
        if not blob_match:
            self._send_error(HTTPStatus.NOT_FOUND, "not_found", f"Unknown route: {path}")
            return

        file_id = blob_match.group(1)
        data = self._read_body()
        actual_sha = hashlib.sha256(data).hexdigest()
        header_sha = (self.headers.get("X-Sha256") or "").strip().lower()

        with self.state.lock:
            slot = self.state.uploads.get(file_id)
            if slot is None:
                self._send_error(HTTPStatus.NOT_FOUND, "upload_not_found", f"Unknown file slot: {file_id}")
                return
            if header_sha and header_sha != actual_sha:
                self._send_error(HTTPStatus.BAD_REQUEST, "sha256_mismatch", "Uploaded bytes do not match X-Sha256")
                return
            if slot.expected_sha256 and slot.expected_sha256 != actual_sha:
                self._send_error(HTTPStatus.BAD_REQUEST, "sha256_mismatch", "Uploaded bytes do not match declared sha256")
                return
            slot.data = data
            slot.actual_sha256 = actual_sha

        self._send_json(HTTPStatus.OK, {"file_id": file_id, "size": len(data), "sha256": actual_sha})

    def _handle_handoff(self) -> None:
        content_type = self.headers.get("Content-Type", "")
        raw_body = self._read_body()
        parts: dict[str, tuple[str | None, bytes]] = {}
        try:
            if content_type.lower().startswith("multipart/form-data"):
                raw_parts = parse_multipart(content_type, raw_body)
                if "payload" not in raw_parts:
                    self._send_error(HTTPStatus.BAD_REQUEST, "missing_payload", "Multipart request missing 'payload' part")
                    return
                payload = json.loads(raw_parts["payload"][1].decode("utf-8"))
                parts = {name: val for name, val in raw_parts.items() if name in ALLOWED_MULTIPART_PARTS}
            else:
                payload = json.loads(raw_body.decode("utf-8") if raw_body else "{}")
        except (ValueError, json.JSONDecodeError) as exc:
            self._send_error(HTTPStatus.BAD_REQUEST, "invalid_request", f"Malformed handoff payload: {exc}")
            return

        if not isinstance(payload, dict) or payload.get("api_version") not in (None, API_VERSION):
            self._send_error(HTTPStatus.BAD_REQUEST, "unsupported_version", "Only api_version 1 is supported")
            return

        turn_type = str(payload.get("turn_type") or "message")
        if turn_type in ACK_TURN_TYPES:
            self._send_json(HTTPStatus.OK, {"status": "acknowledged"})
            return

        reply, error, is_build, detail_hint = self.state.plan_reply(payload, parts)
        job_id = f"job-{uuid.uuid4().hex[:12]}"

        if self.state.mode == "sync":
            if error is not None:
                self._send_json(
                    HTTPStatus.OK,
                    {"job_id": job_id, "status": "failed", "error": error},
                )
            else:
                self._send_json(
                    HTTPStatus.OK,
                    {
                        "job_id": job_id,
                        "status": "completed",
                        "reply": reply,
                        "replies": [reply] if reply is not None else [],
                        "prompted": turn_type == "fix_request",
                        "needs_cpu_run": False,
                    },
                )
            return

        now = time.time()
        job = MockJob(
            job_id=job_id,
            turn_type=turn_type,
            created_at=now,
            delay_per_stage=self.state.delay,
            final_reply=reply,
            final_error=error,
            is_build=is_build,
            detail_hint=detail_hint,
        )
        with self.state.lock:
            self.state.jobs[job_id] = job
        snap = job.snapshot(now)
        snap["prompted"] = turn_type == "fix_request"
        self._send_json(HTTPStatus.ACCEPTED, snap)

    def _handle_files_begin(self) -> None:
        raw_body = self._read_body()
        try:
            body = json.loads(raw_body.decode("utf-8") if raw_body else "{}")
        except json.JSONDecodeError as exc:
            self._send_error(HTTPStatus.BAD_REQUEST, "invalid_request", f"Malformed JSON: {exc}")
            return

        if not isinstance(body, dict):
            self._send_error(HTTPStatus.BAD_REQUEST, "invalid_request", "Request body must be a JSON object")
            return

        path = str(body.get("path") or "")
        if not path:
            self._send_error(HTTPStatus.BAD_REQUEST, "missing_path", "Field 'path' is required")
            return

        raw_size = body.get("size")
        if isinstance(raw_size, bool) or not isinstance(raw_size, int) or raw_size < 1:
            self._send_error(HTTPStatus.BAD_REQUEST, "invalid_request", "Field 'size' must be an integer >= 1")
            return

        file_id = f"file-{uuid.uuid4().hex[:12]}"
        slot = MockUploadSlot(
            file_id=file_id,
            conversation_id=str(body.get("conversation_id") or ""),
            request_id=str(body.get("request_id") or ""),
            path=path,
            expected_size=raw_size,
            expected_sha256=str(body.get("sha256") or "").strip().lower(),
        )
        with self.state.lock:
            self.state.uploads[file_id] = slot

        expires_at = utc_now_iso(time.time() + 15 * 60)
        self._send_json(
            HTTPStatus.OK,
            {
                "file_id": file_id,
                "put_url": f"/v1/files/blob/{file_id}",
                "method": "PUT",
                "headers": {},
                "expires_at": expires_at,
            },
        )


def make_server(
    host: str = "127.0.0.1",
    port: int = 8787,
    mode: str = "async",
    delay: float = 1.5,
    api_key: str | None = None,
    scenario: str = "auto",
) -> ThreadingHTTPServer:
    state = MockAgentState(mode=mode, delay=delay, api_key=api_key, scenario=scenario)
    handler_cls = type("BoundAiAgentHandler", (AiAgentHandler,), {"state": state})
    return ThreadingHTTPServer((host, port), handler_cls)


def main() -> None:
    parser = argparse.ArgumentParser(description="GameNative BYO Cloud AI Agent v1 mock server")
    parser.add_argument("--host", default="127.0.0.1", help="Bind address (default: 127.0.0.1)")
    parser.add_argument("--port", type=int, default=8787, help="Port to listen on (default: 8787)")
    parser.add_argument("--mode", choices=("async", "sync"), default="async", help="Response mode (default: async)")
    parser.add_argument("--delay", type=float, default=1.5, help="Seconds per async stage (default: 1.5)")
    parser.add_argument("--api-key", default=None, help="Optional Bearer API key required on all routes")
    parser.add_argument(
        "--scenario",
        choices=("auto", "suggestion", "files_request", "patch", "component", "error"),
        default="auto",
        help="Response scenario (default: auto)",
    )
    args = parser.parse_args()

    server = make_server(
        host=args.host,
        port=args.port,
        mode=args.mode,
        delay=args.delay,
        api_key=args.api_key,
        scenario=args.scenario,
    )
    print(
        f"Listening on http://{args.host}:{server.server_port} "
        f"(mode={args.mode}, delay={args.delay}s, scenario={args.scenario}, auth={'on' if args.api_key else 'off'})"
    )
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nShutting down mock server.")
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
