#!/usr/bin/env python3
"""Unit tests for the GameNative BYO Cloud AI Agent v1 mock server."""

from __future__ import annotations

import gzip
import hashlib
import json
import os
import sys
import threading
import time
import unittest
from urllib import error, request
import zipfile
import io

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import server as mock_server  # noqa: E402


class MockServerBaseTest(unittest.TestCase):
    def start_server(self, **kwargs):
        httpd = mock_server.make_server(host="127.0.0.1", port=0, **kwargs)
        port = httpd.server_port
        thread = threading.Thread(target=httpd.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(httpd.server_close)
        self.addCleanup(httpd.shutdown)
        return f"http://127.0.0.1:{port}"

    def http_json(self, method: str, url: str, body=None, headers=None):
        req_headers = dict(headers or {})
        data = None
        if body is not None:
            data = json.dumps(body).encode("utf-8")
            req_headers.setdefault("Content-Type", "application/json")
        req = request.Request(url, data=data, headers=req_headers, method=method)
        try:
            with request.urlopen(req, timeout=5) as resp:
                return resp.status, json.loads(resp.read().decode("utf-8"))
        except error.HTTPError as exc:
            return exc.code, json.loads(exc.read().decode("utf-8"))

    def http_multipart(
        self,
        url: str,
        payload: dict,
        log_bytes: bytes | None = None,
        extra_parts: dict[str, tuple[str, str, bytes]] | None = None,
        headers=None,
    ):
        boundary = "----GameNativeTestBoundary"
        chunks = [
            f"--{boundary}\r\n".encode(),
            b'Content-Disposition: form-data; name="payload"\r\n',
            b"Content-Type: application/json\r\n\r\n",
            json.dumps(payload).encode("utf-8"),
            b"\r\n",
        ]
        all_parts: dict[str, tuple[str, str, bytes]] = {}
        if log_bytes is not None:
            all_parts["log"] = ("log.gz", "application/gzip", log_bytes)
        if extra_parts:
            all_parts.update(extra_parts)
        for name, (filename, content_type, data) in all_parts.items():
            chunks.extend(
                [
                    f"--{boundary}\r\n".encode(),
                    f'Content-Disposition: form-data; name="{name}"; filename="{filename}"\r\n'.encode(),
                    f"Content-Type: {content_type}\r\n\r\n".encode(),
                    data,
                    b"\r\n",
                ]
            )
        chunks.append(f"--{boundary}--\r\n".encode())
        body = b"".join(chunks)
        req_headers = dict(headers or {})
        req_headers["Content-Type"] = f"multipart/form-data; boundary={boundary}"
        req = request.Request(url, data=body, headers=req_headers, method="POST")
        with request.urlopen(req, timeout=5) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))


class AiAgentMockServerTest(MockServerBaseTest):
    def test_health_and_optional_auth(self):
        base = self.start_server(api_key="secret-token")
        code, body = self.http_json("GET", f"{base}/v1/health")
        self.assertEqual(code, 401)
        self.assertEqual(body["error"]["code"], "unauthorized")

        code, body = self.http_json("GET", f"{base}/v1/health", headers={"Authorization": "Bearer secret-token"})
        self.assertEqual(code, 200)
        self.assertTrue(body["ok"])
        self.assertIn("handoff", body["capabilities"])

    def test_multipart_report_async_poll_and_attachment(self):
        base = self.start_server(mode="async", delay=0.05)
        log_gz = gzip.compress(b"line 1\nline 2\nline 3\n")
        payload = {
            "api_version": 1,
            "conversation_id": "conv-1",
            "turn_id": "turn-1",
            "turn_type": "report",
            "game": {"app_id": "STEAM_42", "name": "Test Game"},
            "device": {"gpu": "Adreno 750"},
            "report": {"configs": {"dxwrapper": "dxvk"}, "issueText": "Crashes at launch"},
            "history": [],
        }
        code, body = self.http_multipart(f"{base}/v1/handoff", payload, log_bytes=log_gz)
        self.assertEqual(code, 202)
        job_id = body["job_id"]
        self.assertIn(body["status"], ("queued", "analysing"))

        result = None
        for _ in range(25):
            status, job = self.http_json("GET", f"{base}/v1/jobs/{job_id}")
            self.assertEqual(status, 200)
            if job["status"] == "completed":
                result = job
                break
            time.sleep(0.03)

        self.assertIsNotNone(result)
        reply = result["reply"]
        self.assertIn("3 lines in `log.gz`", reply["text"])
        self.assertEqual(reply["suggestion"]["v"], 1)
        self.assertEqual(reply["suggestion"]["changes"][0]["name"], "DXVK_HUD")

        att_url = reply["attachments"][0]["url"]
        with request.urlopen(f"{base}{att_url}", timeout=5) as resp:
            self.assertEqual(resp.status, 200)
            text = resp.read().decode("utf-8")
        self.assertIn("Test Game", text)
        self.assertIn("3 lines in `log.gz`", text)

    def test_sync_mode_triggers_all_card_types(self):
        base = self.start_server(mode="sync")

        def send_msg(text: str, turn_type: str = "message"):
            return self.http_json(
                "POST",
                f"{base}/v1/handoff",
                {
                    "api_version": 1,
                    "conversation_id": "conv-2",
                    "turn_id": "t",
                    "turn_type": turn_type,
                    "game": {"app_id": "STEAM_1", "name": "Demo"},
                    "message": {"text": text},
                    "history": [],
                },
            )

        code, body = send_msg("send files please")
        self.assertEqual(code, 200)
        self.assertEqual(body["reply"]["files_request"]["v"], 1)

        code, body = send_msg("give me a patch")
        self.assertEqual(code, 200)
        self.assertEqual(body["reply"]["patch"]["ops"][0]["op"], "regmerge")

        code, body = send_msg("need component build")
        self.assertEqual(code, 200)
        comp = body["reply"]["component"]
        self.assertEqual(comp["component"]["type"], "turnip")
        art_url = comp["component"]["artifactUrl"]
        with request.urlopen(f"{base}{art_url}", timeout=5) as resp:
            data = resp.read()
        self.assertEqual(len(data), comp["component"]["size"])
        self.assertEqual(hashlib.sha256(data).hexdigest(), comp["component"]["sha256"])
        with zipfile.ZipFile(io.BytesIO(data)) as zf:
            self.assertIn("meta.json", zf.namelist())

        code, body = send_msg("", turn_type="fix_request")
        self.assertEqual(code, 200)
        self.assertTrue(body["prompted"])
        self.assertEqual(body["reply"]["patch"]["ops"][0]["op"], "regmerge")

        code, body = send_msg("", turn_type="outcome")
        self.assertEqual(code, 200)
        self.assertEqual(body["status"], "acknowledged")

    def test_error_scenario_and_cancel(self):
        base = self.start_server(mode="async", delay=1.0, scenario="auto")
        code, body = self.http_json(
            "POST",
            f"{base}/v1/handoff",
            {
                "api_version": 1,
                "conversation_id": "conv-3",
                "turn_id": "t3",
                "turn_type": "message",
                "message": {"text": "trigger cancel"},
                "history": [],
            },
        )
        self.assertEqual(code, 202)
        job_id = body["job_id"]
        c_code, c_body = self.http_json("POST", f"{base}/v1/jobs/{job_id}/cancel")
        self.assertEqual(c_code, 200)
        self.assertTrue(c_body["cancelled"])
        _, job = self.http_json("GET", f"{base}/v1/jobs/{job_id}")
        self.assertEqual(job["status"], "failed")
        self.assertEqual(job["error"]["code"], "cancelled")

        err_base = self.start_server(mode="sync", scenario="error")
        code, body = self.http_json(
            "POST",
            f"{err_base}/v1/handoff",
            {
                "api_version": 1,
                "conversation_id": "conv-4",
                "turn_id": "t4",
                "turn_type": "message",
                "message": {"text": "hello"},
                "history": [],
            },
        )
        self.assertEqual(code, 200)
        self.assertEqual(body["status"], "failed")
        self.assertTrue(body["error"]["retryable"])

    def test_file_upload_sha256_verification(self):
        base = self.start_server(mode="sync")
        content = b"sample crash dump bytes"
        sha = hashlib.sha256(content).hexdigest()
        code, slot = self.http_json(
            "POST",
            f"{base}/v1/files/begin",
            {
                "conversation_id": "conv-5",
                "request_id": "req-1",
                "path": "crash.dmp",
                "size": len(content),
                "sha256": sha,
            },
        )
        self.assertEqual(code, 200)
        put_url = f"{base}{slot['put_url']}"

        bad_req = request.Request(put_url, data=b"wrong", headers={"X-Sha256": sha}, method="PUT")
        with self.assertRaises(error.HTTPError) as ctx:
            request.urlopen(bad_req, timeout=5)
        self.assertEqual(ctx.exception.code, 400)

        good_req = request.Request(put_url, data=content, headers={"X-Sha256": sha}, method="PUT")
        with request.urlopen(good_req, timeout=5) as resp:
            self.assertEqual(resp.status, 200)
            info = json.loads(resp.read().decode("utf-8"))
        self.assertEqual(info["sha256"], sha)
        self.assertEqual(info["size"], len(content))

    def test_multipart_extended_parts_and_context_fields(self):
        base = self.start_server(mode="async", delay=0.05)
        log_gz = gzip.compress(b"wine 1\nwine 2\n")
        container_gz = gzip.compress(b"boot 1\nboot 2\nboot 3\n")
        game_gz = gzip.compress(b"player line 1\n")
        dxvk_gz = gzip.compress(b"dxvk 1\ndxvk 2\ndxvk 3\ndxvk 4\n")
        perf_bytes = b'{"avg_fps": 42}'
        payload = {
            "api_version": 1,
            "conversation_id": "conv-ext",
            "turn_id": "turn-ext",
            "turn_type": "report",
            "game": {
                "app_id": "STEAM_12345",
                "name": "Extended Game",
                "store": "steam",
                "store_app_id": "12345",
                "version": "1.0.7",
                "build_id": "14820311",
                "branch": "public",
                "executable": "Bin/Game.exe",
                "launch_args": "-dx11",
            },
            "device": {
                "gpu": "Adreno 750",
                "api_level": 35,
                "ram_mb": 12288,
                "abi": "arm64-v8a",
                "gpu_driver": "Qualcomm 0800.32",
                "vulkan_version": "1.3.284",
                "display": {"width": 3120, "height": 1440, "refresh_hz": 120},
            },
            "container": {
                "wine_version": "proton-9.0-arm64ec",
                "emulator": "fexcore",
                "emulator_version": "2412",
                "graphics_driver": "turnip",
                "graphics_driver_version": "turnip-25.0.0",
                "dx_wrapper": "dxvk",
                "dx_wrapper_version": "dxvk-2.4.1",
                "vkd3d_version": "vkd3d-proton-2.13",
                "screen_size": "1280x720",
            },
            "report": {
                "configs": {"dxwrapper": "dxvk"},
                "issueText": "Crashes after logo",
                "intent": "fix",
                "goals": ["stability"],
                "symptoms": ["crash_on_start"],
                "attached": ["log", "container_log", "game_log", "dxvk_log", "perf"],
            },
            "history": [],
        }
        code, body = self.http_multipart(
            f"{base}/v1/handoff",
            payload,
            log_bytes=log_gz,
            extra_parts={
                "container_log": ("container_log.gz", "application/gzip", container_gz),
                "game_log": ("game_log.gz", "application/gzip", game_gz),
                "dxvk_log": ("dxvk_log.gz", "application/gzip", dxvk_gz),
                "perf": ("perf.json", "application/json", perf_bytes),
                "unknown_part": ("ignored.txt", "text/plain", b"ignore me"),
            },
        )
        self.assertEqual(code, 202)
        job_id = body["job_id"]

        result = None
        for _ in range(25):
            status, job = self.http_json("GET", f"{base}/v1/jobs/{job_id}")
            self.assertEqual(status, 200)
            if job["status"] == "completed":
                result = job
                break
            time.sleep(0.03)

        self.assertIsNotNone(result)
        self.assertIn("needs_cpu_run", result)
        self.assertIs(result["needs_cpu_run"], False)

        reply = result["reply"]
        att_url = reply["attachments"][0]["url"]
        with request.urlopen(f"{base}{att_url}", timeout=5) as resp:
            artifact_text = resp.read().decode("utf-8")

        expected_tokens = [
            "2 lines in `log.gz`",
            "3 lines in `container_log.gz`",
            "1 lines in `game_log.gz`",
            "4 lines in `dxvk_log.gz`",
            f"{len(perf_bytes)} bytes in `perf.json`",
            "store=steam",
            "store_app_id=12345",
            "version=1.0.7",
            "build_id=14820311",
            "branch=public",
            "executable=Bin/Game.exe",
            "launch_args=-dx11",
            "api_level=35",
            "ram_mb=12288",
            "abi=arm64-v8a",
            "gpu_driver=Qualcomm 0800.32",
            "vulkan_version=1.3.284",
            "display=3120x1440@120Hz",
            "wine_version=proton-9.0-arm64ec",
            "emulator=fexcore",
            "emulator_version=2412",
            "graphics_driver=turnip",
            "graphics_driver_version=turnip-25.0.0",
            "dx_wrapper=dxvk",
            "dx_wrapper_version=dxvk-2.4.1",
            "vkd3d_version=vkd3d-proton-2.13",
            "screen_size=1280x720",
            "intent=fix",
            "goals=stability",
            "symptoms=crash_on_start",
            "attached=log,container_log,game_log,dxvk_log,perf",
        ]
        for token in expected_tokens:
            self.assertIn(token, reply["text"])
            self.assertIn(token, artifact_text)
        self.assertNotIn("unknown_part", reply["text"])
        self.assertNotIn("ignored.txt", artifact_text)

    def test_optimize_intent_report_suggestion(self):
        base = self.start_server(mode="sync")
        perf_bytes = b'{"avg_fps": 38, "p99_ms": 41}'
        container_gz = gzip.compress(b"fexcore boot\ndriver loaded\n")
        payload = {
            "api_version": 1,
            "conversation_id": "conv-opt",
            "turn_id": "turn-opt",
            "turn_type": "report",
            "game": {"app_id": "STEAM_99", "name": "Perf Game"},
            "device": {"gpu": "Adreno 750"},
            "report": {
                "configs": {"dxwrapper": "dxvk"},
                "issueText": "Frame pacing drops in towns",
                "intent": "optimize",
                "goals": ["performance", "frame_pacing"],
                "symptoms": ["stutter"],
                "attached": ["perf", "container_log"],
            },
            "history": [],
        }
        code, body = self.http_multipart(
            f"{base}/v1/handoff",
            payload,
            extra_parts={
                "perf": ("perf.json", "application/json", perf_bytes),
                "container_log": ("container_log.gz", "application/gzip", container_gz),
            },
        )
        self.assertEqual(code, 200)
        reply = body["reply"]
        suggestion = reply["suggestion"]
        self.assertEqual(suggestion["v"], 1)
        self.assertTrue(suggestion["rerun"])
        self.assertEqual(suggestion["changes"][0]["name"], "DXVK_HUD")
        self.assertEqual(suggestion["run"]["minSeconds"], 60)
        self.assertIn("perf", suggestion["run"]["attach"])
        self.assertIn("container_log", suggestion["run"]["attach"])
        self.assertIn("optimization", reply["text"].lower())
        self.assertIn("2 lines in `container_log.gz`", reply["text"])
        self.assertIn(f"{len(perf_bytes)} bytes in `perf.json`", reply["text"])

    def test_files_begin_rejects_invalid_size(self):
        base = self.start_server(mode="sync")
        for bad_size in (0, -5, None, True, "10"):
            req_body = {
                "conversation_id": "conv-size",
                "request_id": "req-size",
                "path": "crash.dmp",
                "sha256": "0" * 64,
            }
            if bad_size is not None:
                req_body["size"] = bad_size
            code, body = self.http_json("POST", f"{base}/v1/files/begin", req_body)
            self.assertEqual(code, 400, f"expected 400 for size={bad_size!r}")
            self.assertEqual(body["error"]["code"], "invalid_request")

    def test_multipart_game_files_inventory_summary(self):
        base = self.start_server(mode="sync")
        inventory_json = json.dumps(
            {
                "source": "steam_manifest",
                "store": "steam",
                "app_id": "1245620",
                "build_id": "14820311",
                "branch": "public",
                "total_files": 2,
                "truncated": False,
                "depots": [{"depot_id": "1245621", "manifest_gid": "123456789", "file_count": 2}],
                "files": [
                    {"path": "Game/eldenring.exe", "size": 95123456, "depot_id": "1245621", "flags": 1},
                    {"path": "Game/oo2core_6_win64.dll", "size": 1024000, "depot_id": "1245621"},
                ],
            }
        ).encode("utf-8")
        game_files_gz = gzip.compress(inventory_json)
        payload = {
            "api_version": 1,
            "conversation_id": "conv-inv",
            "turn_id": "turn-inv",
            "turn_type": "report",
            "game": {
                "app_id": "STEAM_1245620",
                "name": "ELDEN RING",
                "store": "steam",
                "store_app_id": "1245620",
                "install_dir": "ELDEN RING",
                "exe_arch": "x64",
            },
            "device": {"gpu": "Adreno 750"},
            "report": {"configs": {"dxwrapper": "dxvk"}, "attached": ["game_files"]},
            "history": [],
        }
        code, body = self.http_multipart(
            f"{base}/v1/handoff",
            payload,
            extra_parts={"game_files": ("game_files.json.gz", "application/gzip", game_files_gz)},
        )
        self.assertEqual(code, 200)
        reply_text = body["reply"]["text"]
        self.assertIn("2 files (steam_manifest) in `game_files.json.gz`", reply_text)


if __name__ == "__main__":
    unittest.main()
