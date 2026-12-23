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

    def http_multipart(self, url: str, payload: dict, log_bytes: bytes | None = None, headers=None):
        boundary = "----GameNativeTestBoundary"
        chunks = [
            f"--{boundary}\r\n".encode(),
            b'Content-Disposition: form-data; name="payload"\r\n',
            b"Content-Type: application/json\r\n\r\n",
            json.dumps(payload).encode("utf-8"),
            b"\r\n",
        ]
        if log_bytes is not None:
            chunks.extend(
                [
                    f"--{boundary}\r\n".encode(),
                    b'Content-Disposition: form-data; name="log"; filename="log.gz"\r\n',
                    b"Content-Type: application/gzip\r\n\r\n",
                    log_bytes,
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


if __name__ == "__main__":
    unittest.main()
