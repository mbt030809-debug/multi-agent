import importlib.util
import json
import os
import tempfile
import threading
import unittest
import urllib.request
from http.server import ThreadingHTTPServer

BRIDGE_PATH = os.path.abspath(os.path.join(os.path.dirname(__file__), "../../scripts/mbta-bridge.py"))
_spec = importlib.util.spec_from_file_location("mbta_bridge_spill_test", BRIDGE_PATH)
bridge = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(bridge)


class AgySpillTests(unittest.TestCase):
    def test_oversized_prompt_is_spilled_to_txt_file(self):
        big = "가" * 25000  # 75,000 bytes > 60,000
        self.assertTrue(bridge.prompt_too_big_for_argv(big))
        with tempfile.TemporaryDirectory() as tmp:
            short_prompt, fpath = bridge.build_spilled_prompt(big, prefix="agy_prompt", upload_dir=tmp)
            self.assertFalse(bridge.prompt_too_big_for_argv(short_prompt))
            self.assertTrue(os.path.exists(fpath))
            self.assertTrue(fpath.endswith(".txt"))
            self.assertIn(fpath, short_prompt)
            with open(fpath, encoding="utf-8") as f:
                self.assertEqual(f.read(), big)

    def test_session_messages_resolves_cli_sid_from_mbta_session_id(self):
        orig_load_sessions = bridge.load_sessions
        orig_load_claude = bridge.load_claude_messages
        try:
            bridge.load_sessions = lambda: {"claude:sess_old": "cli-mapped-42"}
            bridge.load_claude_messages = lambda sid: [{"role": "assistant", "content": f"loaded:{sid}"}]
            srv = ThreadingHTTPServer(("127.0.0.1", 0), bridge.BridgeHandler)
            port = srv.server_address[1]
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()
            try:
                with urllib.request.urlopen(
                    f"http://127.0.0.1:{port}/session_messages?kind=claude&id=&mbta_session_id=sess_old"
                ) as resp:
                    body = json.loads(resp.read().decode("utf-8"))
                self.assertEqual(body["cli_session_id"], "cli-mapped-42")
                self.assertEqual(body["messages"], [{"role": "assistant", "content": "loaded:cli-mapped-42"}])
            finally:
                srv.shutdown()
                srv.server_close()
        finally:
            bridge.load_sessions = orig_load_sessions
            bridge.load_claude_messages = orig_load_claude

    def test_fetch_commands_scans_project_skills_instantly_with_builtins(self):
        with tempfile.TemporaryDirectory() as tmp:
            sdir = os.path.join(tmp, ".claude", "skills", "my-custom-skill")
            os.makedirs(sdir, exist_ok=True)
            with open(os.path.join(sdir, "SKILL.md"), "w", encoding="utf-8") as f:
                f.write("---\nname: my-custom-skill\ndescription: 프로젝트 스킬\n---\n")
            agy_cmds = bridge.fetch_commands("agy", cwd=tmp)
            claude_cmds = bridge.fetch_commands("claude", cwd=tmp)
            agy_names = {c["command"] for c in agy_cmds}
            claude_names = {c["command"] for c in claude_cmds}
            self.assertIn("/compact", agy_names)
            self.assertIn("/my-custom-skill", agy_names)
            self.assertIn("/compact", claude_names)
            self.assertIn("/my-custom-skill", claude_names)

    def test_global_rules_read_picks_newest_and_write_syncs_both(self):
        with tempfile.TemporaryDirectory() as tmp:
            claude_md = os.path.join(tmp, "CLAUDE.md")
            gemini_md = os.path.join(tmp, "GEMINI.md")
            paths = [claude_md, gemini_md]
            w = bridge.write_global_rules("# 공통 규칙\n- 규칙 A", paths=paths)
            self.assertTrue(w["ok"])
            with open(claude_md, encoding="utf-8") as f:
                c_txt = f.read()
            with open(gemini_md, encoding="utf-8") as f:
                g_txt = f.read()
            self.assertTrue(c_txt.startswith("# 공통 규칙"))
            self.assertTrue(g_txt.startswith("---\ntrigger: always_on"))
            self.assertIn("# 공통 규칙", g_txt)
            # AI 가 CLAUDE.md 를 직접 수정하면 최신 수정본을 읽어 반환
            with open(claude_md, "w", encoding="utf-8") as f:
                f.write("# 공통 규칙\n- 규칙 B (AI 수정)\n")
            os.utime(claude_md, (os.path.getmtime(gemini_md) + 10, os.path.getmtime(gemini_md) + 10))
            r = bridge.read_global_rules(paths=paths)
            self.assertIn("규칙 B (AI 수정)", r["rules"])


if __name__ == "__main__":
    unittest.main()
