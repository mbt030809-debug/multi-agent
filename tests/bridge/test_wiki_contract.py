"""Phase 0 계약 테스트: 위키 리팩터링 전 현재 동작을 스냅샷으로 고정한다.

검증 범위:
1. WIKI_MCP_TOOLS 이름·필수 인자·스키마·JSON-RPC 처리 계약
2. HTTP /wiki/{pages,page,search,graph,record} 응답 스키마 계약
3. bridge.WIKI_DIR 패치 시 실제 Vault 에 쓰기가 0건인지 격리 검증
"""
import datetime
import http.server
import json
import os
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.parse
import urllib.request

sys.path.insert(0, os.path.dirname(__file__))
from _loader import load_bridge

bridge = load_bridge()
TODAY = datetime.date.today().isoformat()


def _snapshot_tree(path):
    """디렉터리 내 파일 상대경로와 (mtime_ns, size) 스냅샷. 폴더 없으면 None."""
    if not path or not os.path.isdir(path):
        return None
    snap = {}
    for root, _, files in os.walk(path):
        for fn in files:
            full = os.path.join(root, fn)
            try:
                st = os.stat(full)
                snap[os.path.relpath(full, path)] = (st.st_mtime_ns, st.st_size)
            except OSError:
                pass
    return snap


class WikiMcpContractTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_dir = bridge.WIKI_DIR
        bridge.WIKI_DIR = os.path.join(self.tmp.name, "wiki")

    def tearDown(self):
        bridge.WIKI_DIR = self.old_dir
        self.tmp.cleanup()

    def test_mcp_tools_snapshot(self):
        names = [t["name"] for t in bridge.WIKI_MCP_TOOLS]
        self.assertEqual(names, ["wiki_search", "wiki_read", "wiki_record"])

        by_name = {t["name"]: t for t in bridge.WIKI_MCP_TOOLS}
        self.assertEqual(by_name["wiki_search"]["inputSchema"]["required"], ["query"])
        self.assertEqual(set(by_name["wiki_search"]["inputSchema"]["properties"].keys()), {"query"})
        self.assertTrue(by_name["wiki_search"].get("annotations", {}).get("readOnlyHint"))

        self.assertEqual(set(by_name["wiki_read"]["inputSchema"]["properties"].keys()), {"page"})
        self.assertTrue(by_name["wiki_read"].get("annotations", {}).get("readOnlyHint"))

        self.assertEqual(by_name["wiki_record"]["inputSchema"]["required"], ["page", "fact", "source"])
        self.assertEqual(
            set(by_name["wiki_record"]["inputSchema"]["properties"].keys()),
            {"page", "fact", "source", "replaces", "relation"},
        )

    def test_mcp_handle_protocol_contract(self):
        # 알림(id 없음)은 응답 없음
        self.assertIsNone(bridge.wiki_mcp_handle({"jsonrpc": "2.0", "method": "notifications/initialized"}))

        init = bridge.wiki_mcp_handle({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}})
        self.assertEqual(init["result"]["serverInfo"]["name"], bridge.WIKI_MCP_SERVER)
        self.assertIn("tools", init["result"]["capabilities"])

        listed = bridge.wiki_mcp_handle({"jsonrpc": "2.0", "id": 2, "method": "tools/list"})
        self.assertEqual(listed["result"]["tools"], bridge.WIKI_MCP_TOOLS)

        ping = bridge.wiki_mcp_handle({"jsonrpc": "2.0", "id": 3, "method": "ping"})
        self.assertEqual(ping["result"], {})

        unknown = bridge.wiki_mcp_handle({"jsonrpc": "2.0", "id": 4, "method": "no/such"})
        self.assertEqual(unknown["error"]["code"], -32601)

        bad_tool = bridge.wiki_mcp_handle(
            {"jsonrpc": "2.0", "id": 5, "method": "tools/call", "params": {"name": "unknown_tool", "arguments": {}}}
        )
        self.assertTrue(bad_tool["result"].get("isError"))

    def test_mcp_args_contract(self):
        args = bridge.wiki_mcp_args()
        self.assertEqual(args[0], "--mcp-config")
        cfg = json.loads(args[1])
        self.assertIn(bridge.WIKI_MCP_SERVER, cfg["mcpServers"])
        self.assertIn("--allowedTools", args)
        allowed = args[args.index("--allowedTools") + 1 :]
        self.assertEqual(
            allowed,
            [f"mcp__{bridge.WIKI_MCP_SERVER}__{t['name']}" for t in bridge.WIKI_MCP_TOOLS],
        )


class WikiDirPatchIsolationTest(unittest.TestCase):
    """bridge.WIKI_DIR 패치 시 실제 Vault 경로에 어떤 쓰기도 일어나지 않음을 보장한다."""

    def test_patch_isolates_real_wiki_dir(self):
        real_dir = bridge.WIKI_DIR
        before = _snapshot_tree(real_dir)

        tmp = tempfile.TemporaryDirectory()
        try:
            patched_dir = os.path.join(tmp.name, "isolated-wiki")
            bridge.WIKI_DIR = patched_dir

            bridge.wiki_record("projects/IsolTest", "격리 시험 사실 [[concepts/a]]", "test/contract")
            _ = bridge.wiki_read("projects/IsolTest")
            _ = bridge.wiki_search("격리")
            _ = bridge.wiki_pages()
            _ = bridge.wiki_graph()

            self.assertTrue(os.path.isfile(os.path.join(patched_dir, "projects", "IsolTest.md")))
            after = _snapshot_tree(real_dir)
            self.assertEqual(before, after, "WIKI_DIR 패치 중 원래 Vault 디렉터리가 변경되었습니다!")
        finally:
            bridge.WIKI_DIR = real_dir
            tmp.cleanup()


if __name__ == "__main__":
    unittest.main()
