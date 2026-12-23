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
        log_lines: int | None,
        configs: dict[str, Any] | None,
        issue_text: str | None,
    ) -> dict[str, Any]:
        log_note = f"{log_lines} lines in `log.gz`" if log_lines is not None else "no gzipped Wine log attached"
        config_keys = ", ".join(sorted(configs.keys())[:6]) if isinstance(configs, dict) and configs else "none"
        analysis_body = (
            f"Mock AI Analysis for {game_name}\n"
            f"GPU: {gpu}\n"
            f"Log: {log_note}\n"
            f"Config keys seen: {config_keys}\n"
            f"Issue: {issue_text or '(not specified)'}\n"
            "Recommendation: enable DXVK_HUD=fps to observe frame pacing on the next run.\n"
        ).encode("utf-8")
        artifact_id = f"analysis-{uuid.uuid4().hex[:8]}.txt"
        artifact = self.register_artifact(artifact_id, "mock_analysis.txt", "text/plain; charset=utf-8", analysis_body)
        return {
            "text": (
                f"### Mock analysis for **{game_name}**\n\n"
                f"- Detected GPU: `{gpu}`\n"
                f"- Wine log: {log_note}\n"
                f"- Config keys inspected: `{config_keys}`\n\n"
                "I prepared a safe diagnostic suggestion (`DXVK_HUD=fps`) so you can verify frame pacing. "
                "Try replying with `files`, `patch`, `component`, or `error` to test other card types."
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
                        "why": "Display live FPS and frame pacing during the mock diagnostic run",
                    }
                ],
                "rerun": True,
                "run": {
                    "minSeconds": 30,
                    "instruction": "Launch the game and watch the FPS counter for 30 seconds.",
                },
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
        game = payload.get("game") or {}
        device = payload.get("device") or {}
        report = payload.get("report") or {}
        message_text = str((payload.get("message") or {}).get("text") or "")
        history = payload.get("history") or []
        game_name = str(game.get("name") or report.get("gameName") or "your game")
        gpu = str(device.get("gpu") or report.get("gpuName") or "Unknown GPU")
        configs = report.get("configs") if isinstance(report, dict) else None
        log_lines = count_gzip_lines(parts["log"][1]) if "log" in parts else None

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
            return (
                self.build_suggestion_reply(game_name, gpu, log_lines, configs, report.get("issueText") or message_text),
                None,
                False,
                "Reading Wine logs and device telemetry",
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
                parts = parse_multipart(content_type, raw_body)
                if "payload" not in parts:
                    self._send_error(HTTPStatus.BAD_REQUEST, "missing_payload", "Multipart request missing 'payload' part")
                    return
                payload = json.loads(parts["payload"][1].decode("utf-8"))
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

        path = str(body.get("path") or "")
        if not path:
            self._send_error(HTTPStatus.BAD_REQUEST, "missing_path", "Field 'path' is required")
            return

        file_id = f"file-{uuid.uuid4().hex[:12]}"
        slot = MockUploadSlot(
            file_id=file_id,
            conversation_id=str(body.get("conversation_id") or ""),
            request_id=str(body.get("request_id") or ""),
            path=path,
            expected_size=int(body.get("size") or 0),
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
