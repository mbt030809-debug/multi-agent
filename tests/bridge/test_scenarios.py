"""실제 프로세스 실행·취소·연속 전송 시나리오 시험 (가짜 claude 실행 파일을 PATH 앞에 둠, run_cli 는 진짜).

실행: python3 -m unittest discover -s tests/bridge -v
"""
import http.server
import importlib.util
import json
import os
import stat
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

FAKE_CLAUDE = r'''#!%PY%
import json, os, sys, time
args = sys.argv[1:]
prompt = None
if "-p" in args:
    i = args.index("-p")
    if i + 1 < len(args) and not args[i + 1].startswith("--"):
        prompt = args[i + 1]
if prompt is None:
    prompt = sys.stdin.read()
open(os.environ["FAKE_LOG"], "a").write(json.dumps({"pid": os.getpid(), "len": len(prompt), "head": prompt[:30]}) + "\n")
if prompt.startswith("SLEEP:"):
    time.sleep(float(prompt[6:].split()[0]))
print(json.dumps({"type": "result", "subtype": "success", "result": "echo:%d:%s" % (len(prompt), prompt[:12]), "session_id": "fake-sid", "usage": {}}), flush=True)
'''


def post(port, path, body):
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=json.dumps(body).encode(),
                                 headers={"Content-Type": "application/json"}, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read())


def get(port, path):
    with urllib.request.urlopen(f"http://127.0.0.1:{port}{path}", timeout=20) as r:
        return json.loads(r.read())


class Scenarios(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)  # 기록 스레드가 끝난 뒤 쓰는 파일 때문
        fb = os.path.join(self.tmp.name, "bin")
        os.makedirs(fb)
        p = os.path.join(fb, "claude")
        open(p, "w").write(FAKE_CLAUDE.replace("%PY%", sys.executable))
        os.chmod(p, os.stat(p).st_mode | stat.S_IEXEC)
        self.log = os.path.join(self.tmp.name, "fake.log")
        open(self.log, "w").close()
        self.old_env = (os.environ.get("PATH"), os.environ.get("FAKE_LOG"))
        os.environ["PATH"] = fb + os.pathsep + os.environ["PATH"]
        os.environ["FAKE_LOG"] = self.log
        bridge.JOBS_FILE = os.path.join(self.tmp.name, "jobs.json")
        bridge.DISPATCH_LOG = os.path.join(os.path.dirname(os.path.join(self.tmp.name, "jobs.json")), 'dispatch.log')
        bridge.KNOWLEDGE_DB = os.path.join(self.tmp.name, "knowledge.db")  # 실제 지식 DB·위키 폴더를 건드리지 않음
        os.environ["MBTA_VAULT"] = os.path.join(self.tmp.name, "vault")
        bridge.SESSIONS_FILE = os.path.join(self.tmp.name, "sessions.json") if hasattr(bridge, "SESSIONS_FILE") else None
        bridge.JOBS_MAP.clear()
        bridge.JOBS_BY_REQ.clear()
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        for sid in list(bridge.ACTIVE_PROCS):
            try:
                bridge.ACTIVE_PROCS[sid].kill()
            except Exception:
                pass
        self.server.shutdown()
        self.server.server_close()
        os.environ["PATH"] = self.old_env[0]
        os.environ.pop("MBTA_VAULT", None)
        if self.old_env[1] is None:
            os.environ.pop("FAKE_LOG", None)
        else:
            os.environ["FAKE_LOG"] = self.old_env[1]
        self.tmp.cleanup()

    def start(self, session, req, prompt):
        return post(self.port, "/start_job", {"endpoint": "/claude", "prompt": prompt, "mbta_session_id": session, "request_id": req})

    def wait(self, req, timeout=15):
        end = time.time() + timeout
        while time.time() < end:
            s = get(self.port, f"/job_status?request_id={req}")
            if s.get("status") in ("done", "error"):
                return s
            time.sleep(0.1)
        self.fail(f"작업이 끝나지 않음: {req}")

    def runs(self):
        return [json.loads(l) for l in open(self.log) if l.strip()]

    def test_huge_prompt_is_delivered_whole(self):
        # 한글 약 10만 자(≈300KB): 인자로 넘기면 OS 한도(≈128KB)를 넘어 실행 자체가 실패함
        big = "가" * 100_000
        code, _ = self.start("s_big", "req_big", big)
        self.assertEqual(code, 200)
        s = self.wait("req_big")
        self.assertEqual(s["status"], "done", s)
        self.assertTrue(s["response"].startswith("echo:100000:"), s["response"][:60])

    def test_cancel_then_send_new_runs_new_job_untouched(self):
        self.start("s_c", "req_old", "SLEEP:30")
        time.sleep(0.8)
        old_pid = self.runs()[0]["pid"]
        post(self.port, "/cancel", {"session_id": "s_c"})
        old = self.wait("req_old", 5)
        self.assertEqual(old["status"], "error")
        self.assertIn("cancel", old["error"].lower())
        code, _ = self.start("s_c", "req_new", "hello new")
        self.assertEqual(code, 200)
        new = self.wait("req_new")
        self.assertEqual(new["status"], "done", new)
        self.assertTrue(new["response"].startswith("echo:9:hello new"))
        time.sleep(0.3)
        with self.assertRaises(ProcessLookupError):
            os.kill(old_pid, 0)  # 취소된 프로세스는 실제로 끝났어야 함

    def test_second_send_while_running_is_busy_then_runs_after(self):
        self.start("s_q", "req_a", "SLEEP:1.5")
        time.sleep(0.5)
        code, body = self.start("s_q", "req_b", "second")
        self.assertEqual(code, 409, body)
        self.wait("req_a")
        code, _ = self.start("s_q", "req_b", "second")
        self.assertEqual(code, 200)
        self.assertEqual(self.wait("req_b")["status"], "done")
        self.assertEqual(len(self.runs()), 2)

    def test_duplicate_request_during_run_starts_one_process(self):
        self.start("s_d", "req_d", "SLEEP:1")
        time.sleep(0.4)
        code, body = self.start("s_d", "req_d", "SLEEP:1")
        self.assertEqual(code, 200)
        self.assertTrue(body.get("duplicate"))
        self.wait("req_d")
        self.assertEqual(len(self.runs()), 1)

    def test_many_sessions_in_parallel_do_not_mix_up(self):
        for i in range(8):
            self.start(f"s_p{i}", f"req_p{i}", f"SLEEP:0.5 job{i}")
        for i in range(8):
            s = self.wait(f"req_p{i}", 20)
            self.assertEqual(s["status"], "done", s)
            self.assertIn(f"echo:", s["response"])
        self.assertEqual(len(self.runs()), 8)

    def test_state_is_clean_after_jobs_finish(self):
        self.start("s_x", "req_x", "quick")
        self.wait("req_x")
        time.sleep(0.5)
        self.assertNotIn("s_x", bridge.ACTIVE_STARTED)
        self.assertNotIn("s_x", bridge.ACTIVE_PROCS)


if __name__ == "__main__":
    unittest.main()
