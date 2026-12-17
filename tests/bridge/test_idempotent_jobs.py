"""브릿지 작업 등록의 멱등성 시험 (실제 claude/agy 를 실행하지 않고 run_cli 를 가짜로 바꿈).

실행: python3 -m unittest discover -s tests/bridge -v
- 같은 request_id 는 새 작업을 만들지 않고 기존 작업을 돌려줌 (응답 유실 뒤 재시도로 같은 글이 두 번 실행되던 문제)
- 같은 세션에서 이미 실행 중이면 409(busy), 취소 직후에는 막지 않음
- 끝난 작업은 디스크에 보존되어 브릿지를 다시 시작해도 request_id 로 답을 받아 갈 수 있음
"""
import http.server
import importlib.util
import json
import os
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
spec = importlib.util.spec_from_file_location("mbta_bridge", os.path.join(ROOT, "scripts", "mbta-bridge.py"))
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


def post(port, path, body):
    req = urllib.request.Request(
        f"http://127.0.0.1:{port}{path}", data=json.dumps(body).encode(),
        headers={"Content-Type": "application/json"}, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read())


def get(port, path):
    with urllib.request.urlopen(f"http://127.0.0.1:{port}{path}", timeout=10) as r:
        return json.loads(r.read())


class BridgeJobs(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)  # 기록 스레드가 끝난 뒤 쓰는 파일 때문
        bridge.JOBS_FILE = os.path.join(self.tmp.name, "jobs.json")
        bridge.DISPATCH_LOG = os.path.join(os.path.dirname(os.path.join(self.tmp.name, "jobs.json")), 'dispatch.log')
        bridge.JOBS_MAP.clear()
        bridge.JOBS_BY_REQ.clear()
        self.gate = threading.Event()
        self.runs = []

        def fake_run_cli(cmd, cwd=None, timeout=1800, progress_key="", stream_mode=False, session_key="", **_):
            self.runs.append(cmd)
            self.gate.wait(10)
            out = json.dumps({"type": "result", "result": "답:" + cmd[2], "session_id": "cli1", "usage": {}})
            return subprocess.CompletedProcess(cmd, 0, out, "")

        self.orig_run_cli = bridge.run_cli
        bridge.run_cli = fake_run_cli
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        self.gate.set()
        self.server.shutdown()
        self.server.server_close()
        bridge.run_cli = self.orig_run_cli
        self.tmp.cleanup()

    def start(self, request_id, session="sess_a", prompt="안녕"):
        return post(self.port, "/start_job", {
            "endpoint": "/claude", "prompt": prompt, "request_id": request_id, "mbta_session_id": session})

    def wait_status(self, query, want, secs=5):
        end = time.time() + secs
        while time.time() < end:
            st = get(self.port, "/job_status?" + query)
            if st.get("status") == want:
                return st
            time.sleep(0.05)
        self.fail(f"{query} 가 {want} 가 되지 않음: {st}")

    def test_same_request_id_runs_once(self):
        code1, a = self.start("req_1")
        code2, b = self.start("req_1")
        self.assertEqual((code1, code2), (200, 200))
        self.assertEqual(a["job_id"], b["job_id"])
        self.assertTrue(b["duplicate"])
        self.assertEqual(a["request_id"], "req_1")
        self.gate.set()
        st = self.wait_status("request_id=req_1", "done")
        self.assertEqual(st["response"], "답:안녕")
        self.assertEqual(len(self.runs), 1, "같은 글이 두 번 실행됨")

    def test_resend_after_finished_returns_existing_result_not_rerun(self):
        self.gate.set()
        self.start("req_2")
        self.wait_status("request_id=req_2", "done")
        code, again = self.start("req_2")
        self.assertEqual(code, 200)
        self.assertTrue(again["duplicate"])
        self.assertEqual(get(self.port, "/job_status?request_id=req_2")["status"], "done")
        self.assertEqual(len(self.runs), 1)

    def test_FETCHED_줄은_앱이_끝난_답을_처음_가져갈_때_한_번만_남는다(self):
        self.gate.set()
        self.start("req_f")
        self.wait_status("request_id=req_f", "done")
        get(self.port, "/job_status?request_id=req_f")
        get(self.port, "/job_status?request_id=req_f")
        with open(bridge.DISPATCH_LOG, encoding="utf-8") as f:
            lines = [l for l in f.read().splitlines() if " FETCHED " in l and "req=req_f" in l]
        self.assertEqual(len(lines), 1)
        self.assertIn("END 후", lines[0])

    def test_other_request_in_running_session_is_busy(self):
        _, a = self.start("req_3")
        code, b = self.start("req_4")
        self.assertEqual(code, 409)
        self.assertEqual(b["error"], "busy")
        self.assertEqual(b["job_id"], a["job_id"])
        # 다른 세션은 막지 않음
        code, _ = self.start("req_5", session="sess_b")
        self.assertEqual(code, 200)

    def test_cancel_frees_session_immediately(self):
        self.start("req_6")
        post(self.port, "/cancel", {"session_id": "sess_a"})
        st = get(self.port, "/job_status?request_id=req_6")
        self.assertEqual(st["status"], "error")
        self.assertIn("cancelled", st["error"])
        code, _ = self.start("req_7")
        self.assertEqual(code, 200)
        # 취소된 작업의 늦은 결과가 취소 기록을 덮어쓰지 않음
        self.gate.set()
        time.sleep(0.3)
        self.assertEqual(get(self.port, "/job_status?request_id=req_6")["status"], "error")

    def test_unknown_request_is_job_not_found(self):
        st = get(self.port, "/job_status?request_id=nope")
        self.assertEqual(st["status"], "error")
        self.assertIn("job not found", st["error"])

    def test_old_app_without_request_id_still_works(self):
        code, info = post(self.port, "/start_job", {"endpoint": "/claude", "prompt": "구앱", "mbta_session_id": "s"})
        self.assertEqual(code, 200)
        self.gate.set()
        self.wait_status("job_id=" + info["job_id"], "done")

    def test_finished_jobs_survive_bridge_restart(self):
        self.gate.set()
        self.start("req_8")
        self.wait_status("request_id=req_8", "done")
        bridge.JOBS_MAP.clear()
        bridge.JOBS_BY_REQ.clear()
        bridge._jobs_load()
        st = get(self.port, "/job_status?request_id=req_8")
        self.assertEqual((st["status"], st["response"]), ("done", "답:안녕"))

    def test_older_process_does_not_clear_newer_process_state(self):
        key = "sess_own"
        old, new = object(), object()
        with bridge.PROGRESS_LOCK:
            bridge.ACTIVE_PROCS[key] = new
            bridge.ACTIVE_STARTED[key] = 123.0
            bridge.PROGRESS_MAP[key] = ["새 프로세스 진행"]
        bridge.release_run_state(key, old)
        self.assertIs(bridge.ACTIVE_PROCS.get(key), new)
        self.assertEqual(bridge.ACTIVE_STARTED.get(key), 123.0)
        self.assertEqual(bridge.PROGRESS_MAP.get(key), ["새 프로세스 진행"])
        # 자기 프로세스가 끝나면 정리
        bridge.release_run_state(key, new)
        self.assertNotIn(key, bridge.ACTIVE_PROCS)
        self.assertNotIn(key, bridge.ACTIVE_STARTED)
        self.assertNotIn(key, bridge.PROGRESS_MAP)

    def test_state_is_cleared_when_cancel_already_removed_owner(self):
        key = "sess_cancel"
        with bridge.PROGRESS_LOCK:
            bridge.ACTIVE_STARTED[key] = 5.0
            bridge.PROGRESS_MAP[key] = ["남은 줄"]
        bridge.release_run_state(key, object())
        self.assertNotIn(key, bridge.ACTIVE_STARTED)
        self.assertNotIn(key, bridge.PROGRESS_MAP)


class BlankDoneTest(unittest.TestCase):
    def test_글_없이_끝난_작업은_빈_응답과_empty_표시로_내려간다(self):
        bridge.JOBS_MAP["job_blank"] = {"started_at": time.time(), "request_id": "r", "session_id": "s"}
        bridge.finish_job("job_blank", {"status": "done", "response": ""})
        self.assertEqual(bridge.JOBS_MAP["job_blank"]["response"], "")
        self.assertIs(bridge.JOBS_MAP["job_blank"].get("empty"), True)
        bridge.JOBS_MAP.pop("job_blank", None)

    def test_내용이_있는_응답에는_empty가_없거나_false다(self):
        bridge.JOBS_MAP["job_text"] = {"started_at": time.time(), "request_id": "r", "session_id": "s"}
        bridge.finish_job("job_text", {"status": "done", "response": "안녕"})
        self.assertEqual(bridge.JOBS_MAP["job_text"]["response"], "안녕")
        self.assertFalse(bridge.JOBS_MAP["job_text"].get("empty", False))
        bridge.JOBS_MAP.pop("job_text", None)


if __name__ == "__main__":
    unittest.main()
