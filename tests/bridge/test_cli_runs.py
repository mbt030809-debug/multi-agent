"""브릿지 CLI 실행 경로 시험 (가짜 claude 실행 파일 또는 가짜 run_cli 사용).

실행: python3 -m unittest discover -s tests/bridge -v
2026-12-13 브리지 점검에서 나온 문제들:
- 작업 결과가 실제 CLI 대화 ID 대신 mbta 세션 ID 를 돌려줘 앱이 그것을 cliSessionId 로 저장함
- 브릿지가 자기 기록을 앱의 cli_session_id 보다 먼저 써서, 앱이 비운(압축·지우기) 대화를 다시 이어 붙임. 새 대화를 시작할 방법이 없음
- is_error 인 result 줄을 정상 답으로 돌려줌, 시간 초과 글에 '시간 초과' 가 없음, dict 가 아닌 줄에 응답 없이 끊김
- 세션 ID 없이 온 요청(오케 v2 워커·라우터)은 취소·시간 초과·프로세스 그룹 정리가 안 됨
- CLI 를 띄우기 전에 온 /cancel 이 무시됨, Popen 실패 뒤 실행 상태가 남음
- /git/* 명령 시간 초과 시 응답 없이 끊김
"""
import http.server
import importlib.util
import json
import os
import re
import stat
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from unittest import mock

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
spec = importlib.util.spec_from_file_location("mbta_bridge_cli_runs", os.path.join(ROOT, "scripts", "mbta-bridge.py"))
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)

FAKE_CLAUDE = r'''#!%PY%
import json, os, subprocess, sys, time
args = sys.argv[1:]
prompt = args[args.index("-p") + 1] if "-p" in args else sys.stdin.read()
open(os.environ["FAKE_LOG"], "a").write(json.dumps({"pid": os.getpid(), "args": args}) + "\n")
print(json.dumps({"type": "system", "subtype": "init", "session_id": "real-cli-sid"}), flush=True)
if prompt == "ERR":
    print(json.dumps({"type": "result", "subtype": "success", "is_error": True, "result": "API Error: 529 overloaded", "session_id": "real-cli-sid"}), flush=True)
    sys.exit(0)
if prompt == "ERR_EXEC":
    print(json.dumps({"type": "result", "subtype": "error_during_execution", "session_id": "real-cli-sid"}), flush=True)
    sys.exit(0)
if prompt == "NUM":
    print("123", flush=True)
    print("[1, 2]", flush=True)
if prompt.startswith("SPAWN:"):
    child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"])
    open(prompt[6:], "w").write(str(child.pid))
    time.sleep(60)
if prompt.startswith("SLEEP:"):
    time.sleep(float(prompt[6:]))
print(json.dumps({"type": "result", "subtype": "success", "result": "echo:" + prompt[:20], "session_id": "real-cli-sid", "usage": {}}), flush=True)
'''


def post(port, path, body):
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=json.dumps(body).encode(),
                                 headers={"Content-Type": "application/json"}, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read())


def get(port, path):
    with urllib.request.urlopen(f"http://127.0.0.1:{port}{path}", timeout=20) as r:
        return json.loads(r.read())


def alive(pid):
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    # 좀비(부모가 아직 거두지 않음)는 죽은 것으로 봄
    try:
        with open(f"/proc/{pid}/stat") as fh:
            return fh.read().split(")")[-1].split()[0] != "Z"
    except OSError:
        return False


class BridgeServer(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        bridge.JOBS_FILE = os.path.join(self.tmp.name, "jobs.json")
        bridge.DISPATCH_LOG = os.path.join(self.tmp.name, "dispatch.log")
        self.old_session_file = bridge.SESSION_FILE
        bridge.SESSION_FILE = os.path.join(self.tmp.name, "sessions.json")
        bridge.JOBS_MAP.clear()
        bridge.JOBS_BY_REQ.clear()
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        bridge.SESSION_FILE = self.old_session_file
        self.tmp.cleanup()

    def wait(self, req, timeout=20):
        end = time.time() + timeout
        while time.time() < end:
            s = get(self.port, f"/job_status?request_id={req}")
            if s.get("status") in ("done", "error"):
                return s
            time.sleep(0.1)
        self.fail(f"작업이 끝나지 않음: {req}")


class FakeRunCli(BridgeServer):
    """run_cli 를 가짜로 바꿔 명령 인자와 결과만 봄"""

    def setUp(self):
        super().setUp()
        self.cmds = []

        def fake_run_cli(cmd, cwd=None, timeout=1800, progress_key="", stream_mode=False, session_key="", **_):
            self.cmds.append(cmd)
            if cmd[0] == "opencode":
                out = json.dumps({"type": "text", "sessionID": "ses_real", "part": {"type": "text", "text": "답"}})
            else:
                out = json.dumps({"type": "result", "result": "답", "session_id": "real-cli-sid", "conversation_id": "real-cli-sid", "usage": {}})
            return subprocess.CompletedProcess(cmd, 0, out, "")

        self.orig = bridge.run_cli
        bridge.run_cli = fake_run_cli

    def tearDown(self):
        bridge.run_cli = self.orig
        super().tearDown()

    def resume_arg(self, cmd):
        flag = "--session" if cmd[0] == "opencode" else "--resume"
        return cmd[cmd.index(flag) + 1] if flag in cmd else ""

    def test_작업_결과는_실제_CLI_대화_ID_를_cli_session_id_로_준다(self):
        for ep, want in (("/claude", "real-cli-sid"), ("/agy", "real-cli-sid"), ("/opencode", "ses_real")):
            req = "req" + ep.replace("/", "_")
            code, _ = post(self.port, "/start_job", {"endpoint": ep, "prompt": "안녕", "request_id": req, "mbta_session_id": "sess_" + ep[1:]})
            self.assertEqual(code, 200)
            st = self.wait(req)
            self.assertEqual(st["status"], "done", st)
            self.assertEqual(st["cli_session_id"], want, ep)
            self.assertEqual(st["session_id"], "sess_" + ep[1:])  # 취소·중복 판정용 mbta ID 는 그대로

    def test_앱이_보낸_cli_session_id_가_브릿지_기록보다_우선(self):
        for ep in ("/claude", "/agy", "/opencode"):
            kind = ep[1:]
            bridge.save_sessions({f"{kind}:s1": "old-huge"})
            post(self.port, ep, {"prompt": "x", "mbta_session_id": "s1", "cli_session_id": "app-sid"})
            self.assertEqual(self.resume_arg(self.cmds[-1]), "app-sid", ep)

    def test_앱이_아무것도_안_보내면_브릿지_기록으로_이어감(self):
        for ep in ("/claude", "/agy", "/opencode"):
            kind = ep[1:]
            bridge.save_sessions({f"{kind}:s1": "mapped"})
            post(self.port, ep, {"prompt": "x", "mbta_session_id": "s1"})
            self.assertEqual(self.resume_arg(self.cmds[-1]), "mapped", ep)

    def test_앱이_예전_버그로_저장한_mbta_ID_는_무시하고_기록으로_이어감(self):
        bridge.save_sessions({"claude:s1": "mapped"})
        post(self.port, "/claude", {"prompt": "x", "mbta_session_id": "s1", "cli_session_id": "s1"})
        self.assertEqual(self.resume_arg(self.cmds[-1]), "mapped")

    def test_new_conversation_이면_기록을_지우고_이어가지_않는다(self):
        for ep in ("/claude", "/agy", "/opencode"):
            kind = ep[1:]
            bridge.save_sessions({f"{kind}:s1": "old-huge", "other:s2": "keep"})
            post(self.port, ep, {"prompt": "x", "mbta_session_id": "s1", "cli_session_id": "stale", "new_conversation": True})
            self.assertEqual(self.resume_arg(self.cmds[-1]), "", ep)
            sessions = bridge.load_sessions()
            self.assertEqual(sessions.get("other:s2"), "keep")
            # 새 대화의 ID 가 다시 저장될 수는 있지만 예전 대화로 돌아가면 안 됨
            self.assertNotEqual(sessions.get(f"{kind}:s1"), "old-huge", ep)

    def test_세션_ID_없는_요청도_앱의_cli_session_id_로_이어감(self):
        post(self.port, "/claude", {"prompt": "x", "cli_session_id": "worker-sid"})
        self.assertEqual(self.resume_arg(self.cmds[-1]), "worker-sid")


class RealRunCli(BridgeServer):
    """진짜 run_cli 로 가짜 claude 를 실행"""

    def setUp(self):
        super().setUp()
        fb = os.path.join(self.tmp.name, "bin")
        os.makedirs(fb)
        p = os.path.join(fb, "claude")
        with open(p, "w") as fh:
            fh.write(FAKE_CLAUDE.replace("%PY%", sys.executable))
        os.chmod(p, os.stat(p).st_mode | stat.S_IEXEC)
        self.log = os.path.join(self.tmp.name, "fake.log")
        open(self.log, "w").close()
        self.old_env = (os.environ.get("PATH"), os.environ.get("FAKE_LOG"))
        os.environ["PATH"] = fb + os.pathsep + os.environ["PATH"]
        os.environ["FAKE_LOG"] = self.log

    def tearDown(self):
        for key in list(bridge.ACTIVE_PROCS):
            bridge._kill_proc_group(bridge.ACTIVE_PROCS[key])
        os.environ["PATH"] = self.old_env[0]
        if self.old_env[1] is None:
            os.environ.pop("FAKE_LOG", None)
        else:
            os.environ["FAKE_LOG"] = self.old_env[1]
        super().tearDown()

    def runs(self):
        return [json.loads(l) for l in open(self.log) if l.strip()]

    def test_is_error_결과는_오류로_돌려준다(self):
        code, body = post(self.port, "/claude", {"prompt": "ERR", "mbta_session_id": "s_err"})
        self.assertEqual(code, 500, body)
        self.assertIn("API Error: 529 overloaded", body["error"])
        self.assertNotIn('"type"', body["error"])  # 날것의 JSON 이 아님

    def test_result_없는_error_during_execution_도_오류(self):
        post(self.port, "/start_job", {"endpoint": "/claude", "prompt": "ERR_EXEC", "request_id": "r_exec", "mbta_session_id": "s_exec"})
        st = self.wait("r_exec")
        self.assertEqual(st["status"], "error", st)
        self.assertIn("error_during_execution", st["error"])

    def test_dict_가_아닌_줄이_있어도_응답한다(self):
        code, body = post(self.port, "/claude", {"prompt": "NUM", "mbta_session_id": "s_num"})
        self.assertEqual(code, 200, body)
        self.assertEqual(body["response"], "echo:NUM")

    def test_시간_초과는_분명한_오류_글로(self):
        res = bridge.run_cli(["claude", "-p", "SLEEP:20", "--output-format", "stream-json"], timeout=1, progress_key="s_to", stream_mode=True)
        self.assertNotEqual(res.returncode, 0)
        self.assertIn("시간 초과", res.stderr)
        self.assertNotIn("s_to", bridge.ACTIVE_PROCS)

    def test_세션_ID_없는_요청도_request_id_로_취소되고_손자_프로세스까지_정리(self):
        pidfile = os.path.join(self.tmp.name, "child.pid")
        post(self.port, "/start_job", {"endpoint": "/claude", "prompt": "SPAWN:" + pidfile, "request_id": "r_worker"})
        end = time.time() + 10
        while not os.path.exists(pidfile) or not open(pidfile).read():
            self.assertLess(time.time(), end, "가짜 CLI 가 시작되지 않음")
            time.sleep(0.1)
        child = int(open(pidfile).read())
        self.assertIn("r_worker", bridge.ACTIVE_PROCS)  # 진행·취소 키로 잡혀 있음
        _, body = post(self.port, "/cancel", {"session_id": "r_worker"})
        self.assertTrue(body["cancelled"])
        st = self.wait("r_worker", 10)
        self.assertEqual(st["status"], "error")
        self.assertIn("cancel", st["error"].lower())
        time.sleep(0.5)
        self.assertFalse(alive(self.runs()[0]["pid"]))
        self.assertFalse(alive(child))

    def test_CLI_를_띄우기_전에_온_취소면_실행하지_않는다(self):
        bridge.register_job("r_pre", "s_pre")
        bridge.cancel_session_jobs("s_pre")
        res = bridge.run_cli(["claude", "-p", "SLEEP:5"], progress_key="s_pre", stream_mode=True, request_id="r_pre")
        self.assertNotEqual(res.returncode, 0)
        self.assertIn("cancel", res.stderr)
        self.assertEqual(self.runs(), [])
        self.assertNotIn("s_pre", bridge.ACTIVE_PROCS)

    def test_Popen_사이에_온_취소면_바로_끝낸다(self):
        bridge.register_job("r_mid", "s_mid")
        orig_popen = subprocess.Popen

        def popen_then_cancel(*a, **kw):
            proc = orig_popen(*a, **kw)
            bridge.cancel_session_jobs("s_mid")  # /cancel 이 도착했지만 잡을 프로세스가 아직 등록 전
            return proc

        with mock.patch.object(bridge.subprocess, "Popen", popen_then_cancel):
            t0 = time.time()
            res = bridge.run_cli(["claude", "-p", "SLEEP:20"], progress_key="s_mid", stream_mode=True, request_id="r_mid")
        self.assertLess(time.time() - t0, 5)
        self.assertIn("cancel", res.stderr)
        self.assertNotIn("s_mid", bridge.ACTIVE_PROCS)
        self.assertNotIn("s_mid", bridge.PROGRESS_MAP)

    def test_실행_파일이_없으면_실행_상태가_남지_않는다(self):
        with self.assertRaises(OSError):
            bridge.run_cli(["mbta-no-such-cli-xyz"], progress_key="s_none", stream_mode=True)
        self.assertNotIn("s_none", bridge.PROGRESS_MAP)
        self.assertNotIn("s_none", bridge.ACTIVE_STARTED)
        os.environ["PATH"] = os.path.join(self.tmp.name, "empty")  # agy 도 없는 상태
        try:
            code, body = post(self.port, "/agy", {"prompt": "x", "mbta_session_id": "s_none"})
        finally:
            os.environ["PATH"] = os.path.join(self.tmp.name, "bin") + os.pathsep + self.old_env[0]
        self.assertEqual(code, 500)
        self.assertIn("agy", body["error"])
        self.assertNotIn("s_none", bridge.PROGRESS_MAP)


class GitTimeout(BridgeServer):
    def test_git_명령_시간_초과는_오류_JSON_으로_답한다(self):
        def slow(cmd, *a, **kw):
            raise subprocess.TimeoutExpired(cmd, kw.get("timeout", 15))

        with mock.patch.object(bridge.subprocess, "run", slow):
            code, body = post(self.port, "/git/commit", {"cwd": self.tmp.name, "message": "m"})
            self.assertEqual(code, 200)
            self.assertFalse(body["ok"])
            self.assertIn("시간 초과", body["output"])
            code, body = post(self.port, "/git/status", {"cwd": self.tmp.name})
            self.assertEqual(code, 200)
            self.assertIn("시간 초과", body["error"])


class TimeoutMatchesApp(unittest.TestCase):
    def test_CLI_시간_한도는_앱의_최대_대기와_같다(self):
        src = open(os.path.join(ROOT, "app/src/main/java/com/mbta/app/network/AiApiClient.kt"), encoding="utf-8").read()
        m = re.search(r"BRIDGE_MAX_WAIT_MS\s*=\s*(\d+)L\s*\*\s*(\d+)L\s*\*\s*(\d+)L", src)
        self.assertIsNotNone(m)
        app_ms = int(m.group(1)) * int(m.group(2)) * int(m.group(3))
        self.assertEqual(bridge.CLI_TIMEOUT_SEC * 1000, app_ms)


if __name__ == "__main__":
    unittest.main()
