"""브리지 프롬프트 주입 분리 플래그(disable_ask_and_wiki) 및 no_ship 도구 차단 테스트."""
import importlib.util
import json
import os
import subprocess
import unittest
from unittest import mock

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "../.."))
_spec = importlib.util.spec_from_file_location(
    "mbta_bridge_prompt_flags_test",
    os.path.join(ROOT, "scripts/mbta-bridge.py"),
)
bridge = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(bridge)


def _claude_ok_proc(result_text='{"status":"done"}'):
    payload = json.dumps({"result": result_text, "usage": {}, "session_id": "s1"}, ensure_ascii=False)
    return subprocess.CompletedProcess(["claude"], 0, payload, "")


def _agy_ok_proc(result_text='{"status":"done"}'):
    payload = json.dumps({"result": result_text, "usage": {}, "session_id": "a1"}, ensure_ascii=False)
    return subprocess.CompletedProcess(["agy"], 0, payload, "")


def _opencode_ok_proc(result_text='{"status":"done"}'):
    line = json.dumps({"type": "text", "sessionID": "o1", "part": {"type": "text", "text": result_text}}, ensure_ascii=False)
    return subprocess.CompletedProcess(["opencode"], 0, line + "\n", "")


class PromptInjectionFlagsTest(unittest.TestCase):
    def test_claude_default_keeps_ask_wiki_and_disallowed_tools_without_v1_rule(self):
        captured = {}

        def fake_run_cli(cmd, **kwargs):
            captured["cmd"] = list(cmd)
            with bridge.ASK_LOCK:
                bridge.ASK_CAPTURE[kwargs["progress_key"]] = {"question": "선택?", "options": ["A", "B"]}
            return _claude_ok_proc("본문")

        with mock.patch.object(bridge, "run_cli", side_effect=fake_run_cli), \
             mock.patch.object(bridge, "wiki_mcp_args", return_value=["--mcp-config", "/tmp/wiki.json"]):
            code, body = bridge._dispatch_cli_endpoint("/claude", {
                "prompt": "hello",
                "system_prompt": "extra",
                "no_ship": True,
                "request_id": "req-claude-default",
            })

        self.assertEqual(code, 200)
        cmd = captured["cmd"]
        self.assertIn("--append-system-prompt", cmd)
        sys_prompt = cmd[cmd.index("--append-system-prompt") + 1]
        self.assertIn(bridge.ASK_SYSTEM_PROMPT, sys_prompt)
        self.assertIn("extra", sys_prompt)
        self.assertNotIn("[오케 서브 규칙]", sys_prompt)
        self.assertIn("--mcp-config", cmd)
        self.assertIn("--disallowedTools", cmd)
        for tool in bridge.NO_SHIP_TOOLS:
            self.assertIn(tool, cmd)
        self.assertIn("<<ASK>>", body["response"])

    def test_claude_no_ship_keeps_disallowed_tools_with_v2_worker_prompt(self):
        captured = {}

        def fake_run_cli(cmd, **kwargs):
            captured["cmd"] = list(cmd)
            return _claude_ok_proc('{"status":"done"}')

        with mock.patch.object(bridge, "run_cli", side_effect=fake_run_cli), \
             mock.patch.object(bridge, "wiki_mcp_args", return_value=["--mcp-config", "/tmp/wiki.json"]):
            code, _ = bridge._dispatch_cli_endpoint("/claude", {
                "prompt": "hello",
                "system_prompt": "v2-worker",
                "no_ship": True,
                "request_id": "req-claude-no-text",
            })

        self.assertEqual(code, 200)
        cmd = captured["cmd"]
        sys_prompt = cmd[cmd.index("--append-system-prompt") + 1]
        self.assertNotIn("[오케 서브 규칙]", sys_prompt)
        self.assertIn("v2-worker", sys_prompt)
        self.assertIn("--disallowedTools", cmd)
        for tool in bridge.NO_SHIP_TOOLS:
            self.assertIn(tool, cmd)

    def test_claude_disable_ask_and_wiki_omits_ask_prompt_wiki_mcp_and_ask_tag(self):
        captured = {}

        def fake_run_cli(cmd, **kwargs):
            captured["cmd"] = list(cmd)
            with bridge.ASK_LOCK:
                bridge.ASK_CAPTURE[kwargs["progress_key"]] = {"question": "선택?", "options": ["A", "B"]}
            return _claude_ok_proc('{"status":"done"}')

        with mock.patch.object(bridge, "run_cli", side_effect=fake_run_cli), \
             mock.patch.object(bridge, "wiki_mcp_args", return_value=["--mcp-config", "/tmp/wiki.json"]) as m_wiki:
            code, body = bridge._dispatch_cli_endpoint("/claude", {
                "prompt": "hello",
                "system_prompt": "v2-main",
                "no_ship": True,
                "disable_ask_and_wiki": True,
                "request_id": "req-claude-clean",
            })

        self.assertEqual(code, 200)
        cmd = captured["cmd"]
        self.assertIn("--append-system-prompt", cmd)
        sys_prompt = cmd[cmd.index("--append-system-prompt") + 1]
        self.assertEqual(sys_prompt, "v2-main")
        self.assertNotIn(bridge.ASK_SYSTEM_PROMPT, sys_prompt)
        self.assertNotIn("[오케 서브 규칙]", sys_prompt)
        self.assertNotIn("--mcp-config", cmd)
        m_wiki.assert_not_called()
        self.assertIn("--disallowedTools", cmd)
        self.assertEqual(body["response"], '{"status":"done"}')
        self.assertNotIn("<<ASK>>", body["response"])

    def test_claude_omits_append_system_prompt_flag_when_empty(self):
        captured = {}

        def fake_run_cli(cmd, **kwargs):
            captured["cmd"] = list(cmd)
            return _claude_ok_proc("ok")

        with mock.patch.object(bridge, "run_cli", side_effect=fake_run_cli):
            code, _ = bridge._dispatch_cli_endpoint("/claude", {
                "prompt": "hello",
                "disable_ask_and_wiki": True,
                "request_id": "req-claude-empty-sys",
            })

        self.assertEqual(code, 200)
        self.assertNotIn("--append-system-prompt", captured["cmd"])

    def test_agy_does_not_inject_v1_no_ship_rule(self):
        captured = {}

        def fake_run_cli(cmd, **kwargs):
            captured["cmd"] = list(cmd)
            return _agy_ok_proc("ok")

        with mock.patch.object(bridge, "run_cli", side_effect=fake_run_cli):
            code1, _ = bridge._dispatch_cli_endpoint("/agy", {
                "prompt": "hello",
                "no_ship": True,
                "request_id": "req-agy-1",
            })
            prompt1 = captured["cmd"][captured["cmd"].index("-p") + 1]

            code2, _ = bridge._dispatch_cli_endpoint("/agy", {
                "prompt": "hello",
                "system_prompt": "v2-sys",
                "no_ship": True,
                "request_id": "req-agy-2",
            })
            prompt2 = captured["cmd"][captured["cmd"].index("-p") + 1]

        self.assertEqual(code1, 200)
        self.assertEqual(prompt1, "hello")
        self.assertEqual(code2, 200)
        self.assertEqual(prompt2, "v2-sys\n\nhello")

    def test_opencode_flags_control_ask_without_v1_no_ship_rule(self):
        captured = {}

        def fake_run_cli(cmd, **kwargs):
            captured["cmd"] = list(cmd)
            return _opencode_ok_proc("ok")

        with mock.patch.object(bridge, "run_cli", side_effect=fake_run_cli):
            code1, _ = bridge._dispatch_cli_endpoint("/opencode", {
                "prompt": "hello",
                "no_ship": True,
                "request_id": "req-oc-1",
            })
            p1 = captured["cmd"][4]

            code2, _ = bridge._dispatch_cli_endpoint("/opencode", {
                "prompt": "hello",
                "no_ship": True,
                "disable_ask_and_wiki": True,
                "request_id": "req-oc-2",
            })
            p2 = captured["cmd"][4]

            code3, _ = bridge._dispatch_cli_endpoint("/opencode", {
                "prompt": "hello",
                "system_prompt": "v2-sys",
                "no_ship": True,
                "disable_ask_and_wiki": True,
                "request_id": "req-oc-3",
            })
            p3 = captured["cmd"][4]

        self.assertEqual(code1, 200)
        self.assertIn(bridge.OPENCODE_ASK_RULE, p1)
        self.assertNotIn("[오케 서브 규칙]", p1)
        self.assertIn(bridge.OPENCODE_PROMPT_MARKER, p1)

        self.assertEqual(code2, 200)
        self.assertEqual(p2, "hello")
        self.assertNotIn(bridge.OPENCODE_ASK_RULE, p2)

        self.assertEqual(code3, 200)
        self.assertEqual(p3, "v2-sys" + bridge.OPENCODE_PROMPT_MARKER + "hello")
        self.assertNotIn(bridge.OPENCODE_ASK_RULE, p3)


if __name__ == "__main__":
    unittest.main()
