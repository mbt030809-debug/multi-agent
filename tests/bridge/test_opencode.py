"""OpenCode 브릿지 보조 함수 시험

실행: python3 -m unittest tests/bridge/test_opencode.py
"""
import importlib.util
import json
import os
import sqlite3
import tempfile
import unittest

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
_spec = importlib.util.spec_from_file_location("mbta_bridge_opencode", os.path.join(ROOT, "scripts", "mbta-bridge.py"))
bridge = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(bridge)


class OpenCodeParseTest(unittest.TestCase):
    def test_stream_text_and_tokens(self):
        lines = [
            {"type": "step_start", "sessionID": "ses_1"},
            {"type": "text", "sessionID": "ses_1", "part": {"type": "text", "text": "첫 문단"}},
            {"type": "tool_use", "sessionID": "ses_1", "part": {"type": "tool", "tool": "shell"}},
            {"type": "step_finish", "sessionID": "ses_1", "part": {"type": "step-finish", "tokens": {"input": 100, "output": 3}}},
            {"type": "text", "sessionID": "ses_1", "part": {"type": "text", "text": "둘째 문단"}},
            {"type": "step_finish", "sessionID": "ses_1", "part": {"type": "step-finish", "tokens": {"input": 120, "output": 4}}},
        ]
        parsed = bridge.parse_opencode_stream("\n".join(json.dumps(x) for x in lines))
        self.assertEqual(parsed["response"], "첫 문단\n둘째 문단")
        self.assertEqual(parsed["session_id"], "ses_1")
        self.assertEqual(parsed["input_tokens"], 120)
        self.assertEqual(parsed["output_tokens"], 7)

    def test_models_are_one_per_line(self):
        text = "opencode/big-pickle\nopencode/deepseek-v4.1-flash-free\n\n# 주석\n"
        self.assertEqual(
            bridge.parse_opencode_models(text),
            ["opencode/big-pickle", "opencode/deepseek-v4.1-flash-free"],
        )


class OpenCodeDbTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db = os.path.join(self.tmp.name, "opencode.db")
        con = sqlite3.connect(self.db)
        con.execute(
            "CREATE TABLE session_v2 (id TEXT, parent_id TEXT, directory TEXT, title TEXT, "
            "time_updated INTEGER, time_archived INTEGER)"
        )
        con.execute(
            "CREATE TABLE session_message (id TEXT, session_id TEXT, type TEXT, seq INTEGER, data TEXT)"
        )
        con.execute(
            "INSERT INTO session_v2 VALUES ('ses_old', NULL, '/tmp/a', '예전 대화', 1000, 0)"
        )
        con.execute(
            "INSERT INTO session_v2 VALUES ('ses_new', NULL, '/tmp/b', '새 대화', 2000, 0)"
        )
        con.execute(
            "INSERT INTO session_v2 VALUES ('ses_hidden', NULL, '/tmp/c', '보관됨', 3000, 1)"
        )
        con.execute(
            "INSERT INTO session_v2 VALUES ('ses_child', 'ses_new', '/tmp/b', '자식', 4000, 0)"
        )
        con.execute(
            "INSERT INTO session_message VALUES ('m1', 'ses_new', 'user', 1, ?)",
            (json.dumps({"text": "질문"}, ensure_ascii=False),),
        )
        con.execute(
            "INSERT INTO session_message VALUES ('m2', 'ses_new', 'assistant', 2, ?)",
            (json.dumps({"content": [
                {"type": "reasoning", "text": "생각"},
                {"type": "text", "text": "답변"},
            ]}, ensure_ascii=False),),
        )
        con.commit()
        con.close()

    def tearDown(self):
        self.tmp.cleanup()

    def test_sessions_are_top_level_and_not_archived(self):
        items = bridge.list_opencode_sessions(limit=10, db_path=self.db)
        self.assertEqual([x["id"] for x in items], ["ses_new", "ses_old"])
        self.assertEqual(items[0]["title"], "새 대화")
        self.assertEqual(items[0]["kind"], "opencode")
        self.assertEqual(items[0]["updatedAt"], 2000)

    def test_messages_skip_reasoning(self):
        msgs = bridge.load_opencode_messages("ses_new", db_path=self.db)
        self.assertEqual(msgs, [{"role": "user", "content": "질문"}, {"role": "assistant", "content": "답변"}])

    def test_user_prompt_hides_bridge_rules(self):
        con = sqlite3.connect(self.db)
        con.execute(
            "INSERT INTO session_message VALUES ('m3', 'ses_new', 'user', 3, ?)",
            (json.dumps({"text": "규칙\n\n[MBTA_USER_PROMPT]\n진짜 질문"}, ensure_ascii=False),),
        )
        con.commit()
        con.close()
        msgs = bridge.load_opencode_messages("ses_new", db_path=self.db)
        self.assertEqual(msgs[-1], {"role": "user", "content": "진짜 질문"})

    def test_session_directory(self):
        self.assertEqual(bridge.opencode_session_directory("ses_new", db_path=self.db), "/tmp/b")
        self.assertEqual(bridge.opencode_session_directory("ses_none", db_path=self.db), "")


if __name__ == "__main__":
    unittest.main()
