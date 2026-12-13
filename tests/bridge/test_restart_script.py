"""앱이 Termux 로 보내는 mbta-bridge.sh 의 버전 판단 시험 (가짜 브릿지로, 실제 브릿지·8765 포트는 건드리지 않음).

- status: 떠 있는 버전과 디스크 스크립트 버전을 출력만 함
- 디스크 스크립트가 더 새로우면 /health 가 알려준 pid 의 프로세스만 끄고 새 스크립트로 다시 켬
- 이미 최신이면 그대로 둠 (진행 중인 작업을 끊지 않음)
- update: 저장소를 원격 main 으로 받고 브릿지가 바뀌었으면 다시 켬. 로컬 변경이 있으면 그대로, 새 브릿지가 안 켜지면 되돌림
"""
import json
import os
import signal
import socket
import subprocess
import sys
import tempfile
import time
import unittest
import urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
SCRIPT = os.path.join(ROOT, "app", "src", "main", "assets", "mbta-bridge.sh")

FAKE = '''BRIDGE_VERSION = %d
import http.server, json, os
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        b = json.dumps({"status": "ok", "version": BRIDGE_VERSION, "pid": os.getpid()}).encode()
        self.send_response(200); self.send_header("Content-Type", "application/json"); self.end_headers(); self.wfile.write(b)
    def log_message(self, *a): pass
http.server.HTTPServer(("127.0.0.1", int(os.environ["MBTA_BRIDGE_PORT"])), H).serve_forever()
'''


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


class BridgeCase(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.port = free_port()
        self.env = dict(os.environ, MBTA_BRIDGE_PORT=str(self.port), HOME=self.tmp.name)
        self.procs = []

    def tearDown(self):
        pid = self.health_pid()
        if pid:
            try:
                os.kill(pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
        for p in self.procs:
            try:
                p.kill()
            except Exception:
                pass
        self.tmp.cleanup()

    def write_disk(self, version):
        path = os.path.join(self.tmp.name, "mbta-bridge.py")
        open(path, "w").write(FAKE % version)
        self.env["MBTA_BRIDGE_PY"] = path
        return path

    def start_running(self, version):
        path = os.path.join(self.tmp.name, "running-mbta-bridge.py")
        open(path, "w").write(FAKE % version)
        p = subprocess.Popen([sys.executable, path], env=self.env)
        self.procs.append(p)
        for _ in range(50):
            if self.health():
                return p
            time.sleep(0.1)
        self.fail("가짜 브릿지가 켜지지 않음")

    def health(self):
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{self.port}/health", timeout=1) as r:
                return json.loads(r.read())
        except Exception:
            return None

    def health_pid(self):
        h = self.health()
        return h.get("pid") if h else None

    def run_script(self, *args):
        return subprocess.run(["bash", SCRIPT, *args], env=self.env, capture_output=True, text=True, timeout=60)


class RestartScript(BridgeCase):
    def test_status_reports_both_versions_without_changing_anything(self):
        self.write_disk(12)
        p = self.start_running(11)
        r = self.run_script("status")
        self.assertEqual(r.stdout.strip(), "running=11 disk=12", r.stderr)
        self.assertIsNone(p.poll())
        self.assertEqual(self.health()["version"], 11)

    def test_status_when_not_running(self):
        self.write_disk(12)
        r = self.run_script("status")
        self.assertEqual(r.stdout.strip(), "running=0 disk=12", r.stderr)

    def test_up_to_date_bridge_is_left_alone(self):
        self.write_disk(11)
        p = self.start_running(11)
        pid = self.health_pid()
        r = self.run_script()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(self.health_pid(), pid)
        self.assertIsNone(p.poll())

    def test_newer_disk_script_replaces_running_bridge(self):
        self.write_disk(12)
        p = self.start_running(11)
        old_pid = self.health_pid()
        r = self.run_script()
        self.assertEqual(r.returncode, 0, r.stderr)
        h = self.health()
        self.assertEqual(h["version"], 12)
        self.assertNotEqual(h["pid"], old_pid)
        p.wait(timeout=5)  # 옛 프로세스는 끝남

    def test_restart_argument_restarts_even_when_up_to_date(self):
        # 설정의 재실행 버튼: 최신이어도 항상 끄고 다시 켬 (인자 없이 부르면 그대로 둠)
        self.write_disk(11)
        p = self.start_running(11)
        old_pid = self.health_pid()
        r = self.run_script("restart")
        self.assertEqual(r.returncode, 0, r.stderr)
        h = self.health()
        self.assertEqual(h["version"], 11)
        self.assertNotEqual(h["pid"], old_pid)
        p.wait(timeout=5)

    def test_restart_argument_starts_a_stopped_bridge(self):
        self.write_disk(11)
        r = self.run_script("restart")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(self.health()["version"], 11)


class UpdateScript(BridgeCase):
    """가짜 원격(origin)과 ~/MbtA 클론으로 update 인자를 시험"""

    def setUp(self):
        super().setUp()
        self.env.update(GIT_AUTHOR_NAME="t", GIT_AUTHOR_EMAIL="t@t", GIT_COMMITTER_NAME="t", GIT_COMMITTER_EMAIL="t@t")
        self.origin = os.path.join(self.tmp.name, "origin.git")
        self.work = os.path.join(self.tmp.name, "work")
        self.repo = os.path.join(self.tmp.name, "MbtA")
        self.git(self.tmp.name, "init", "-q", "--bare", "-b", "main", self.origin)
        self.git(self.tmp.name, "clone", "-q", self.origin, self.work)
        self.git(self.work, "checkout", "-q", "-b", "main")
        self.push_bridge(11)
        self.git(self.tmp.name, "clone", "-q", self.origin, self.repo)

    def git(self, cwd, *args):
        return subprocess.run(["git", *args], cwd=cwd, env=self.env, check=True, capture_output=True, text=True).stdout.strip()

    def push_bridge(self, version, body=None):
        os.makedirs(os.path.join(self.work, "scripts"), exist_ok=True)
        open(os.path.join(self.work, "scripts", "mbta-bridge.py"), "w").write(body or FAKE % version)
        self.git(self.work, "add", "-A")
        self.git(self.work, "commit", "-q", "-m", f"v{version}")
        self.git(self.work, "push", "-q", "origin", "main")

    def start_repo_bridge(self):
        r = self.run_script()
        self.assertEqual(r.returncode, 0, r.stderr)
        return self.health_pid()

    def test_update_pulls_main_and_restarts(self):
        old_pid = self.start_repo_bridge()
        self.push_bridge(12)
        r = self.run_script("update")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("update: 브릿지 v11 → v12", r.stdout)
        h = self.health()
        self.assertEqual(h["version"], 12)
        self.assertNotEqual(h["pid"], old_pid)
        self.assertEqual(self.git(self.repo, "rev-parse", "HEAD"), self.git(self.work, "rev-parse", "HEAD"))

    def test_update_when_latest_keeps_running_bridge(self):
        pid = self.start_repo_bridge()
        r = self.run_script("update")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("최신", r.stdout)
        self.assertEqual(self.health_pid(), pid)

    def test_update_moves_other_branch_to_main_and_keeps_branch(self):
        self.git(self.repo, "checkout", "-q", "-b", "old-branch")
        open(os.path.join(self.repo, "note.txt"), "w").write("x")
        self.git(self.repo, "add", "note.txt")
        self.git(self.repo, "commit", "-q", "-m", "branch only")
        branch_head = self.git(self.repo, "rev-parse", "HEAD")
        self.start_repo_bridge()
        self.push_bridge(12)
        r = self.run_script("update")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("old-branch → main", r.stdout)
        self.assertEqual(self.git(self.repo, "symbolic-ref", "--short", "HEAD"), "main")
        self.assertEqual(self.git(self.repo, "rev-parse", "old-branch"), branch_head)
        self.assertEqual(self.health()["version"], 12)

    def test_update_refuses_with_local_changes(self):
        pid = self.start_repo_bridge()
        head = self.git(self.repo, "rev-parse", "HEAD")
        open(os.path.join(self.repo, "scripts", "mbta-bridge.py"), "a").write("\n# 내 수정\n")
        self.push_bridge(12)
        r = self.run_script("update")
        self.assertEqual(r.returncode, 15, r.stderr)
        self.assertIn("로컬 변경", r.stderr)
        self.assertEqual(self.git(self.repo, "rev-parse", "HEAD"), head)
        self.assertEqual(self.health_pid(), pid)

    def test_broken_new_bridge_rolls_back(self):
        self.start_repo_bridge()
        head = self.git(self.repo, "rev-parse", "HEAD")
        self.push_bridge(12, body="BRIDGE_VERSION = 12\nraise SystemExit(1)\n")
        r = self.run_script("update")
        self.assertEqual(r.returncode, 12, r.stderr)
        self.assertIn("이전 버전으로 되돌렸습니다", r.stderr)
        self.assertEqual(self.git(self.repo, "rev-parse", "HEAD"), head)
        self.assertEqual(self.health()["version"], 11)


if __name__ == "__main__":
    unittest.main()
