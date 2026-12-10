"""wiki-connect MCP 서버(mbta-bridge.py --wiki-mcp)와 /claude 연결 시험.
실행: python3 -m unittest discover -s tests/bridge -v
- 실제로 자식 프로세스를 띄워 stdio 로 JSON-RPC 를 주고받음 (Claude Code 가 하는 방식 그대로)
- /claude 요청에 wiki_mcp 가 있을 때만 --mcp-config 와 허용 도구가 명령에 들어감
"""
import http.server
import importlib.util
import json
import os
import subprocess
import sys
import tempfile
import threading
import unittest
import urllib.request

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
SCRIPT = os.path.abspath(os.path.join(ROOT, "scripts", "mbta-bridge.py"))
spec = importlib.util.spec_from_file_location("mbta_bridge_mcp", SCRIPT)
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)


class WikiMcpServer(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.db = os.path.join(self.tmp.name, "k.db")
        bridge.KNOWLEDGE_DB = self.db
        os.environ["MBTA_VAULT"] = os.path.join(self.tmp.name, "vault")
        bridge.record_knowledge("n1", "배터리 절전", "배터리 절전 모드 핸드오프 개선했습니다", files=["Power.kt"], tags="전력", project="MbtA")
        bridge.record_knowledge("n2", "다른 화면", "화면 회전 확인 [[배터리 절전]]", files=["Power.kt"], project="MbtA")
        env = dict(os.environ, MBTA_KNOWLEDGE_DB=self.db, MBTA_VAULT=os.environ["MBTA_VAULT"])
        self.proc = subprocess.Popen([sys.executable, SCRIPT, "--wiki-mcp"], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                     stderr=subprocess.DEVNULL, text=True, encoding="utf-8", env=env)

    def tearDown(self):
        self.proc.stdin.close()
        self.proc.wait(timeout=10)
        self.proc.stdout.close()
        os.environ.pop("MBTA_VAULT", None)
        self.tmp.cleanup()

    def rpc(self, method, params=None, mid=1):
        self.proc.stdin.write(json.dumps({"jsonrpc": "2.0", "id": mid, "method": method, "params": params or {}}) + "\n")
        self.proc.stdin.flush()
        return json.loads(self.proc.stdout.readline())

    def test_초기화와_도구_목록(self):
        r = self.rpc("initialize", {"protocolVersion": "2025-03-26", "capabilities": {}, "clientInfo": {"name": "t", "version": "1"}})
        self.assertEqual(r["result"]["protocolVersion"], "2025-03-26")
        self.assertEqual(r["result"]["serverInfo"]["name"], "mbta_wiki")
        self.assertIn("tools", r["result"]["capabilities"])
        # 알림에는 응답하지 않으므로 바로 다음 요청의 응답이 와야 함
        self.proc.stdin.write(json.dumps({"jsonrpc": "2.0", "method": "notifications/initialized"}) + "\n")
        tools = self.rpc("tools/list", mid=2)["result"]["tools"]
        self.assertEqual([t["name"] for t in tools], ["wiki_search", "wiki_read", "wiki_write"])
        self.assertEqual(tools[0]["inputSchema"]["required"], ["query"])
        # plan 권한 모드에서도 쓰이려면 읽기 전용 표시가 있어야 함 (없으면 Claude Code 가 도구를 막음)
        self.assertTrue(all(t["annotations"]["readOnlyHint"] for t in tools[:2]))
        self.assertNotIn("annotations", tools[2])  # 쓰기 도구는 읽기 전용 표시를 달지 않음
        self.assertEqual(self.rpc("ping", mid=3)["result"], {})

    def test_검색은_id와_요약을_주고_읽기는_링크와_관련_노트를_준다(self):
        found = self.rpc("tools/call", {"name": "wiki_search", "arguments": {"query": "배터리가"}})["result"]
        text = found["content"][0]["text"]
        self.assertFalse(found["isError"])
        self.assertIn("[n1] 배터리 절전", text)
        self.assertIn("핸드오프", text)
        note = self.rpc("tools/call", {"name": "wiki_read", "arguments": {"id": "n1"}}, mid=2)["result"]["content"][0]["text"]
        self.assertIn("# 배터리 절전", note)
        self.assertIn("백링크: [n2] 다른 화면", note)
        self.assertIn("관련 노트: [n2]", note)

    def test_없는_것과_잘못된_요청을_알려준다(self):
        self.assertEqual(self.rpc("tools/call", {"name": "wiki_search", "arguments": {"query": "없는말"}})["result"]["content"][0]["text"], "일치하는 기록이 없습니다.")
        self.assertEqual(self.rpc("tools/call", {"name": "wiki_read", "arguments": {"id": "zzz"}}, mid=2)["result"]["content"][0]["text"], "노트를 찾을 수 없습니다.")
        self.assertIn("비어", self.rpc("tools/call", {"name": "wiki_search", "arguments": {}}, mid=3)["result"]["content"][0]["text"])
        self.assertEqual(self.rpc("tools/call", {"name": "nope", "arguments": {}}, mid=4)["error"]["code"], -32602)
        self.assertEqual(self.rpc("resources/list", mid=5)["error"]["code"], -32601)

    def test_깨진_줄이_와도_서버는_계속_동작한다(self):
        self.proc.stdin.write("이건 JSON 이 아님\n")
        self.proc.stdin.flush()
        self.assertEqual(json.loads(self.proc.stdout.readline())["error"]["code"], -32700)
        self.assertEqual(self.rpc("ping", mid=9)["result"], {})


class ClaudeCommand(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        bridge.JOBS_FILE = os.path.join(self.tmp.name, "jobs.json")
        bridge.DISPATCH_LOG = os.path.join(os.path.dirname(os.path.join(self.tmp.name, "jobs.json")), 'dispatch.log')
        bridge.KNOWLEDGE_DB = os.path.join(self.tmp.name, "k.db")
        os.environ["MBTA_VAULT"] = os.path.join(self.tmp.name, "vault")
        self.cmds = []

        def fake_run_cli(cmd, cwd=None, timeout=1800, progress_key="", stream_mode=False, session_key="", stdin_text=None):
            self.cmds.append(cmd)
            return subprocess.CompletedProcess(cmd, 0, json.dumps({"type": "result", "result": "답", "session_id": "c1", "usage": {}}), "")

        self.orig = bridge.run_cli
        bridge.run_cli = fake_run_cli
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        bridge.run_cli = self.orig
        os.environ.pop("MBTA_VAULT", None)
        self.tmp.cleanup()

    def claude(self, **extra):
        body = dict({"prompt": "안녕", "mbta_session_id": "s1"}, **extra)
        req = urllib.request.Request(f"http://127.0.0.1:{self.server.server_address[1]}/claude", data=json.dumps(body).encode(),
                                     headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(req, timeout=10) as r:
            r.read()
        return self.cmds[-1]

    def test_wiki_mcp_가_있으면_MCP_설정과_허용_도구를_붙인다(self):
        cmd = self.claude(wiki_mcp=True, permission_mode="plan")
        cfg = json.loads(cmd[cmd.index("--mcp-config") + 1])
        server = cfg["mcpServers"]["mbta_wiki"]
        self.assertEqual(server["command"], sys.executable)
        self.assertEqual(server["args"], [SCRIPT, "--wiki-mcp"])
        i = cmd.index("--allowedTools")
        self.assertEqual(cmd[i + 1:i + 4], ["mcp__mbta_wiki__wiki_search", "mcp__mbta_wiki__wiki_read", "mcp__mbta_wiki__wiki_write"])
        self.assertTrue(cmd[i + 4].startswith("--"), "가변 인자 뒤에는 옵션이 와야 프롬프트가 도구 이름으로 먹히지 않음")
        self.assertEqual(cmd[2], "안녕")  # 프롬프트는 맨 앞 위치 그대로

    def test_없으면_붙이지_않는다(self):
        cmd = self.claude()
        self.assertNotIn("--mcp-config", cmd)
        self.assertNotIn("--allowedTools", cmd)

    def test_no_ship_이면_커밋_푸시_빌드를_막고_규칙을_알린다(self):
        cmd = self.claude(no_ship=True, skip_permissions=True)
        i = cmd.index("--disallowedTools")
        tools = cmd[i + 1:cmd.index("--dangerously-skip-permissions")]
        self.assertIn("Bash(git commit:*)", tools)
        self.assertIn("Bash(git push:*)", tools)
        self.assertIn("Bash(gh workflow:*)", tools)
        self.assertIn("오케 서브 규칙", cmd[cmd.index("--append-system-prompt") + 1])
        self.assertEqual(cmd[2], "안녕")

    def test_no_ship_이_없으면_막지_않는다(self):
        self.assertNotIn("--disallowedTools", self.claude(skip_permissions=True))


if __name__ == "__main__":
    unittest.main()
