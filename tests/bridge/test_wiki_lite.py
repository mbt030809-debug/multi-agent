"""가벼운 위키 시험: 출처 필수, 바뀐 사실은 종료일로 남김, 현재 사실 우선 검색, MCP 서버, claude 인자.

실행: python3 -m unittest discover -s tests/bridge -v
"""
import datetime
import http.server
import importlib.util
import json
import os
import stat
import subprocess
import sys
import tempfile
import threading
import unittest
import urllib.request

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
BRIDGE_PY = os.path.join(ROOT, "scripts", "mbta-bridge.py")
spec = importlib.util.spec_from_file_location("mbta_bridge", BRIDGE_PY)
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)

TODAY = datetime.date.today().isoformat()

FAKE_CLAUDE = r'''#!%PY%
import json, os, sys
open(os.environ["FAKE_ARGV"], "w").write(json.dumps(sys.argv[1:]))
print(json.dumps({"type": "result", "subtype": "success", "result": "ok", "session_id": "fake-sid", "usage": {}}), flush=True)
'''


class WikiLite(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_dir = bridge.WIKI_DIR
        bridge.WIKI_DIR = os.path.join(self.tmp.name, "wiki")

    def tearDown(self):
        bridge.WIKI_DIR = self.old_dir
        self.tmp.cleanup()

    def page(self, name):
        with open(os.path.join(bridge.WIKI_DIR, name + ".md"), encoding="utf-8") as fh:
            return fh.read()

    def test_출처_없으면_기록_안_함(self):
        with self.assertRaises(ValueError):
            bridge.wiki_record("브리지", "포트는 8765", " ")
        self.assertFalse(os.path.exists(os.path.join(bridge.WIKI_DIR, "브리지.md")))

    def test_기록하면_제목과_출처_시작일이_남음(self):
        bridge.wiki_record("브리지", "포트는 8765", "scripts/mbta-bridge.py")
        self.assertEqual(self.page("브리지"), f"# 브리지\n\n- [f1] 포트는 8765 | 출처: scripts/mbta-bridge.py | {TODAY}~\n")

    def test_바뀐_사실은_지우지_않고_종료일과_대체_id(self):
        bridge.wiki_record("브리지", "버전 34", "커밋 8bce545")
        bridge.wiki_record("브리지", "버전 35", "커밋 abc", replaces="f1")
        lines = self.page("브리지").splitlines()
        self.assertIn(f"- [f1] ~~버전 34~~ | 출처: 커밋 8bce545 | {TODAY}~{TODAY} | 대체: f2", lines)
        self.assertIn(f"- [f2] 버전 35 | 출처: 커밋 abc | {TODAY}~", lines)
        with self.assertRaises(ValueError):  # 이미 끝난 사실은 다시 끝낼 수 없음
            bridge.wiki_record("브리지", "버전 36", "커밋 def", replaces="f1")
        with self.assertRaises(ValueError):  # 없는 id
            bridge.wiki_record("브리지", "버전 36", "커밋 def", replaces="f9")

    def test_줄_형식을_깨는_글자는_걷음(self):
        bridge.wiki_record("a", "x | y\n~~z~~", "출처|1")
        self.assertIn(f"- [f1] x / y z | 출처: 출처/1 | {TODAY}~", self.page("a"))
        bridge.wiki_record("a", "다음", "s")
        self.assertIn("[f2] 다음", self.page("a"))  # 걷은 줄도 사실로 읽혀 번호가 이어짐

    def test_사용자가_쓴_다른_줄은_그대로(self):
        os.makedirs(bridge.WIKI_DIR)
        with open(os.path.join(bridge.WIKI_DIR, "메모.md"), "w", encoding="utf-8") as fh:
            fh.write("# 메모\n\n직접 쓴 글 [[브리지]]\n")
        bridge.wiki_record("메모", "새 사실", "대화")
        self.assertTrue(self.page("메모").startswith("# 메모\n\n직접 쓴 글 [[브리지]]\n- [f1] 새 사실"))

    def test_폴더_밖으로_못_나감(self):
        bridge.wiki_record("a/../b", "x", "s")
        self.assertEqual(os.listdir(bridge.WIKI_DIR), ["a .. b.md"])
        for bad in ("", "..", "../../밖", ".hidden", "///"):
            with self.assertRaises(ValueError):
                bridge.wiki_record(bad, "x", "s")

    def test_검색은_현재_사실_먼저(self):
        bridge.wiki_record("브리지", "포트 8000", "옛 문서")
        bridge.wiki_record("브리지", "포트 8765", "코드", replaces="f1")
        bridge.wiki_record("앱", "포트 설정 없음", "코드")
        out = bridge.wiki_search("포트").splitlines()
        self.assertEqual(len(out), 3)
        self.assertIn("~~포트 8000~~", out[-1])
        self.assertEqual(bridge.wiki_search("없는말"), "일치하는 사실이 없습니다")

    def test_읽기와_목록(self):
        self.assertEqual(bridge.wiki_read(), "위키가 비어 있습니다")
        bridge.wiki_record("브리지", "x", "s")
        self.assertIn("[f1] x", bridge.wiki_read("브리지"))
        self.assertEqual(bridge.wiki_read("없음"), "'없음' 페이지가 없습니다. 페이지: 브리지")

    def test_mcp_서버(self):
        env = dict(os.environ, MBTA_WIKI=bridge.WIKI_DIR)
        reqs = [
            {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18"}},
            {"jsonrpc": "2.0", "method": "notifications/initialized"},
            {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
            {"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "wiki_record", "arguments": {"page": "p", "fact": "f", "source": ""}}},
            {"jsonrpc": "2.0", "id": 4, "method": "tools/call", "params": {"name": "wiki_record", "arguments": {"page": "p", "fact": "f", "source": "s"}}},
            {"jsonrpc": "2.0", "id": 5, "method": "tools/call", "params": {"name": "wiki_search", "arguments": {"query": "f"}}},
        ]
        p = subprocess.run([sys.executable, BRIDGE_PY, "--wiki-mcp"], input="\n".join(json.dumps(r) for r in reqs) + "\n",
                           capture_output=True, text=True, env=env, timeout=20)
        out = [json.loads(l) for l in p.stdout.splitlines()]
        self.assertEqual([o["id"] for o in out], [1, 2, 3, 4, 5])  # 알림에는 답하지 않음
        self.assertEqual(out[0]["result"]["serverInfo"]["name"], "mbta_wiki")
        self.assertEqual([t["name"] for t in out[1]["result"]["tools"]], ["wiki_search", "wiki_read", "wiki_record"])
        self.assertTrue(out[2]["result"]["isError"])
        self.assertEqual(out[3]["result"]["content"][0]["text"], "p 에 f1 기록")
        self.assertIn("p | [f1] f | 출처: s", out[4]["result"]["content"][0]["text"])


class ClaudeArgs(unittest.TestCase):
    def test_claude_호출에_위키_도구가_항상_붙음(self):
        with tempfile.TemporaryDirectory() as tmp:
            fb = os.path.join(tmp, "bin")
            os.makedirs(fb)
            exe = os.path.join(fb, "claude")
            open(exe, "w").write(FAKE_CLAUDE.replace("%PY%", sys.executable))
            os.chmod(exe, os.stat(exe).st_mode | stat.S_IEXEC)
            argv_log = os.path.join(tmp, "argv.json")
            old_path = os.environ["PATH"]
            os.environ["PATH"] = fb + os.pathsep + old_path
            os.environ["FAKE_ARGV"] = argv_log
            server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                port = server.server_address[1]
                req = urllib.request.Request(f"http://127.0.0.1:{port}/claude", data=json.dumps({"prompt": "hi", "skip_permissions": True}).encode(),
                                             headers={"Content-Type": "application/json"}, method="POST")
                with urllib.request.urlopen(req, timeout=20) as r:
                    self.assertEqual(json.loads(r.read())["response"], "ok")
                with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=20) as r:
                    self.assertEqual(json.loads(r.read()).get("version"), 36)
            finally:
                server.shutdown()
                server.server_close()
                os.environ["PATH"] = old_path
                os.environ.pop("FAKE_ARGV", None)
            with open(argv_log) as fh:
                argv = json.load(fh)
            cfg = json.loads(argv[argv.index("--mcp-config") + 1])
            self.assertEqual(cfg["mcpServers"]["mbta_wiki"]["args"][-1], "--wiki-mcp")
            i = argv.index("--allowedTools")
            self.assertEqual(argv[i + 1:i + 4], ["mcp__mbta_wiki__wiki_search", "mcp__mbta_wiki__wiki_read", "mcp__mbta_wiki__wiki_record"])
            self.assertEqual(argv[i + 4], "--dangerously-skip-permissions")


if __name__ == "__main__":
    unittest.main()
