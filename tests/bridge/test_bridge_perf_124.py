"""브리지 1·2·4번 속도 개선 검증 테스트:
1) HTTP/1.1 Keep-Alive, Content-Length, socket timeout(20~30s), send_error/download Connection: close
2) /start_job 내부 직접 호출(127.0.0.1 self-POST 제거) 및 예외 시 finish_job 보장으로 409 busy 고착 방지
3) final_result 수신 즉시 반환 + 독립 reaper 스레드 비동기 정리(동일 세션 ≤200ms drain) + 단일 jobs writer 스레드·dirty event·flush
"""
import http.client
import http.server
import importlib.util
import json
import os
import stat
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.parse
import urllib.request
from unittest import mock

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
spec = importlib.util.spec_from_file_location("mbta_bridge_perf124", os.path.join(ROOT, "scripts", "mbta-bridge.py"))
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


class KeepAliveHttp11Test(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        bridge.JOBS_FILE = os.path.join(self.tmp.name, "jobs.json")
        bridge.DISPATCH_LOG = os.path.join(self.tmp.name, "dispatch.log")
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
        self.server.daemon_threads = True
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.tmp.cleanup()

    def test_protocol_version_and_timeout_range(self):
        self.assertEqual(bridge.BridgeHandler.protocol_version, "HTTP/1.1")
        self.assertGreaterEqual(bridge.BridgeHandler.timeout, 20)
        self.assertLessEqual(bridge.BridgeHandler.timeout, 30)

    def test_keep_alive_reuses_single_tcp_connection(self):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            conn.request("GET", "/health")
            r1 = conn.getresponse()
            body1 = r1.read()
            self.assertEqual(r1.version, 11)
            self.assertEqual(r1.status, 200)
            self.assertEqual(r1.getheader("Content-Length"), str(len(body1)))
            self.assertEqual((r1.getheader("Connection") or "").lower(), "keep-alive")
            self.assertIn("timeout=", (r1.getheader("Keep-Alive") or "").lower())
            fd1 = conn.sock.fileno()

            conn.request("GET", "/health")
            r2 = conn.getresponse()
            body2 = r2.read()
            self.assertEqual(r2.status, 200)
            self.assertEqual(r2.getheader("Content-Length"), str(len(body2)))
            self.assertEqual(conn.sock.fileno(), fd1, "같은 TCP 소켓이 재사용되지 않음")
        finally:
            conn.close()

    def test_send_error_forces_connection_close(self):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            conn.request("PUT", "/health")
            r = conn.getresponse()
            r.read()
            self.assertEqual(r.status, 501)
            self.assertEqual((r.getheader("Connection") or "").lower(), "close")
        finally:
            conn.close()

    def test_download_forces_connection_close(self):
        sample = os.path.join(self.tmp.name, "sample.txt")
        with open(sample, "wb") as f:
            f.write(b"hello-download")
        with mock.patch.object(bridge, "safe_download_path", return_value=sample):
            conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
            try:
                conn.request("GET", "/download?path=" + urllib.parse.quote(sample))
                r = conn.getresponse()
                data = r.read()
                self.assertEqual(r.status, 200)
                self.assertEqual(data, b"hello-download")
                self.assertEqual((r.getheader("Connection") or "").lower(), "close")
            finally:
                conn.close()

    def test_post_bad_content_length_forces_connection_close(self):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            conn.request("POST", "/cancel", body=b"{}", headers={"Content-Length": "not-a-number"})
            r = conn.getresponse()
            r.read()
            self.assertEqual(r.status, 400)
            self.assertEqual((r.getheader("Connection") or "").lower(), "close")
        finally:
            conn.close()


class StartJobDirectDispatchTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        bridge.JOBS_FILE = os.path.join(self.tmp.name, "jobs.json")
        bridge.DISPATCH_LOG = os.path.join(self.tmp.name, "dispatch.log")
        bridge.JOBS_MAP.clear()
        bridge.JOBS_BY_REQ.clear()
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
        self.server.daemon_threads = True
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.tmp.cleanup()

    def _post(self, path, body):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            payload = json.dumps(body).encode("utf-8")
            conn.request("POST", path, body=payload, headers={"Content-Type": "application/json", "Connection": "close"})
            r = conn.getresponse()
            return r.status, json.loads(r.read().decode("utf-8"))
        finally:
            conn.close()

    def _get(self, path):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            conn.request("GET", path, headers={"Connection": "close"})
            r = conn.getresponse()
            return r.status, json.loads(r.read().decode("utf-8"))
        finally:
            conn.close()

    def test_start_job_calls_internal_dispatch_without_loopback_http(self):
        def fake_run_cli(cmd, **_):
            out = json.dumps({"type": "result", "result": "direct-ok", "session_id": "cli_direct", "usage": {}})
            return subprocess.CompletedProcess(cmd, 0, out, "")

        def forbid_urlopen(*_a, **_kw):
            raise AssertionError("loopback HTTP self-POST must not be called")

        with mock.patch.object(bridge, "run_cli", side_effect=fake_run_cli), \
             mock.patch.object(urllib.request, "urlopen", side_effect=forbid_urlopen):
            code, info = self._post("/start_job", {
                "endpoint": "/claude", "prompt": "안녕", "request_id": "req_direct", "mbta_session_id": "s_direct"
            })
            self.assertEqual(code, 200)
            end = time.time() + 5
            st = {}
            while time.time() < end:
                _, st = self._get("/job_status?request_id=req_direct")
                if st.get("status") == "done":
                    break
                time.sleep(0.02)
            self.assertEqual(st.get("status"), "done")
            self.assertEqual(st.get("response"), "direct-ok")
            self.assertEqual(st.get("cli_session_id"), "cli_direct")

    def test_start_job_exception_still_finishes_job_and_avoids_409_busy_stuck(self):
        with mock.patch.object(bridge, "_dispatch_cli_endpoint", side_effect=RuntimeError("unexpected crash")):
            code, _ = self._post("/start_job", {
                "endpoint": "/claude", "prompt": "안녕", "request_id": "req_crash", "mbta_session_id": "s_crash"
            })
            self.assertEqual(code, 200)
            end = time.time() + 5
            st = {}
            while time.time() < end:
                _, st = self._get("/job_status?request_id=req_crash")
                if st.get("status") == "error":
                    break
                time.sleep(0.02)
            self.assertEqual(st.get("status"), "error")
            self.assertIn("unexpected crash", st.get("error", ""))

        # 같은 세션의 다음 요청이 409 busy 로 고착되지 않아야 함
        with mock.patch.object(bridge, "_dispatch_cli_endpoint", return_value=(200, {"response": "recovered", "session_id": "s2"})):
            code2, _ = self._post("/start_job", {
                "endpoint": "/claude", "prompt": "재시도", "request_id": "req_recover", "mbta_session_id": "s_crash"
            })
            self.assertEqual(code2, 200)


class AsyncReaperAndJobsWriterTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        bridge.JOBS_FILE = os.path.join(self.tmp.name, "jobs.json")
        bridge.DISPATCH_LOG = os.path.join(self.tmp.name, "dispatch.log")
        bridge.JOBS_MAP.clear()
        bridge.JOBS_BY_REQ.clear()

    def tearDown(self):
        self.tmp.cleanup()

    def test_final_result_returns_immediately_while_reaper_cleans_slow_exit(self):
        script = os.path.join(self.tmp.name, "slow_exit.py")
        pidfile = os.path.join(self.tmp.name, "slow.pid")
        with open(script, "w", encoding="utf-8") as f:
            f.write(
                "import json, os, sys, time\n"
                f"open({pidfile!r}, 'w').write(str(os.getpid()))\n"
                "print(json.dumps({'type': 'result', 'subtype': 'success', 'result': 'fast-answer', 'session_id': 'sid1'}), flush=True)\n"
                "time.sleep(5)\n"
            )
        t0 = time.monotonic()
        res = bridge.run_cli([sys.executable, script], progress_key="pk_fast", stream_mode=True, session_key="claude:s_fast")
        elapsed = time.monotonic() - t0
        self.assertEqual(res.returncode, 0)
        self.assertIn("fast-answer", res.stdout)
        self.assertLess(elapsed, 0.8, f"final_result 후 즉시 반환되지 않음: {elapsed:.2f}s")
        self.assertNotIn("pk_fast", bridge.ACTIVE_PROCS)

        # 독립 reaper 스레드가 백그라운드에서 프로세스를 정리하는지 확인
        with open(pidfile, encoding="utf-8") as pf:
            pid = int(pf.read())
        deadline = time.time() + 3.0
        still_alive = True
        while time.time() < deadline:
            try:
                os.kill(pid, 0)
                with open(f"/proc/{pid}/stat") as fh:
                    if fh.read().split(")")[-1].split()[0] == "Z":
                        still_alive = False
                        break
            except OSError:
                still_alive = False
                break
            time.sleep(0.05)
        self.assertFalse(still_alive, "reaper 스레드가 지연 종료 프로세스를 정리하지 못함")

    def test_same_session_drain_waits_at_most_200ms(self):
        ev = threading.Event()
        key = "claude:s_drain_cap"
        with bridge._REAPER_LOCK:
            bridge._REAPER_EVENTS[key] = ev
        try:
            t0 = time.monotonic()
            bridge._drain_session_reaper(key)
            elapsed = time.monotonic() - t0
            self.assertGreaterEqual(elapsed, 0.15)
            self.assertLess(elapsed, 0.45)
        finally:
            ev.set()
            with bridge._REAPER_LOCK:
                bridge._REAPER_EVENTS.pop(key, None)

    def test_single_jobs_writer_serializes_and_flushes(self):
        bridge.JOBS_MAP["j1"] = {"status": "done", "request_id": "r1", "session_id": "s1", "response": "ok1"}
        with bridge.JOBS_LOCK:
            bridge._jobs_save_locked()
        t1 = bridge._JOBS_WRITER_THREAD
        self.assertIsNotNone(t1)
        bridge.JOBS_MAP["j2"] = {"status": "done", "request_id": "r2", "session_id": "s2", "response": "ok2"}
        with bridge.JOBS_LOCK:
            bridge._jobs_save_locked()
        self.assertIs(bridge._JOBS_WRITER_THREAD, t1, "단일 전용 writer 스레드가 재사용되지 않음")
        bridge._flush_jobs_writer(timeout=2.0)
        with open(bridge.JOBS_FILE, "r", encoding="utf-8") as f:
            saved = json.load(f)
        self.assertIn("j1", saved)
        self.assertIn("j2", saved)
        self.assertEqual(saved["j2"]["response"], "ok2")


if __name__ == "__main__":
    unittest.main()
